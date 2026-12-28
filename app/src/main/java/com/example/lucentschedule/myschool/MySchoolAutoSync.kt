package com.example.lucentschedule.myschool

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.example.lucentschedule.MainActivity
import com.example.lucentschedule.R
import com.example.lucentschedule.ScheduleWidgetProvider
import org.json.JSONArray
import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

data class NewMarkAlert(
    val subject: String,
    val value: String,
    val weight: Int,
    val date: String,
    val form: String,
    val comment: String
)

object MySchoolAutoSync {

    const val CHANNEL_MARKS = "myschool_marks"
    private const val JOB_ID = 51230
    private const val PERIOD_MS = 30L * 60L * 1000L // 30 минут
    private const val MAX_NOTIFICATIONS_PER_SYNC = 12

    private val syncLock = Any()

    fun ensureChannel(context: Context) {
        val nm = context.applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            ?: return
        if (nm.getNotificationChannel(CHANNEL_MARKS) != null) return
        val channel = NotificationChannel(
            CHANNEL_MARKS,
            "Новые оценки",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = "Уведомление, когда в «Моей школе» появляется новая оценка"
        }
        nm.createNotificationChannel(channel)
    }

    fun scheduleIfLoggedIn(context: Context) {
        val appContext = context.applicationContext
        if (!MySchoolStore(appContext).isLoggedIn()) {
            cancel(appContext)
            return
        }
        val scheduler = appContext.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler
            ?: return
        val existing = scheduler.getPendingJob(JOB_ID)
        if (existing != null && existing.intervalMillis == PERIOD_MS && existing.isPersisted) {
            return
        }
        val info = JobInfo.Builder(
            JOB_ID,
            ComponentName(appContext, MySchoolSyncJob::class.java)
        )
            .setPeriodic(PERIOD_MS)
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setPersisted(true)
            .build()
        runCatching { scheduler.schedule(info) }
    }

    fun cancel(context: Context) {
        val scheduler = context.applicationContext.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler
            ?: return
        scheduler.cancel(JOB_ID)
    }

    fun runSync(
        context: Context,
        targetWeekMonday: java.time.LocalDate? = null,
        onScheduleReady: (() -> Unit)? = null
    ): SyncResult {
        val appContext = context.applicationContext
        synchronized(syncLock) {
            val store = MySchoolStore(appContext)
            if (!store.isLoggedIn()) {
                return SyncResult(error = "Войдите в «Мою школу»")
            }
            val epoch = store.sessionEpoch()
            store.setLastSyncTryMillis(System.currentTimeMillis())

            val monday = targetWeekMonday ?: MySchoolRepo.defaultTargetMonday()
            val result = MySchoolRepo.refresh(appContext, monday, onScheduleReady)
            if (store.sessionEpoch() != epoch) {
                return SyncResult()
            }
            if (result.sessionExpired || result.offline) {
                return result
            }

            val cache = store.cache()
            val marksArr = cache.optJSONArray("marks")
            val newAlerts = if (marksArr != null && store.sessionEpoch() == epoch) {
                detectAndPersistNewMarks(store, marksArr, epoch)
            } else {
                emptyList()
            }

            if (newAlerts.isNotEmpty() && store.sessionEpoch() == epoch) {
                postMarkNotifications(appContext, newAlerts)
            }

            if (result.error == null && store.sessionEpoch() == epoch) {
                store.setLastSyncOkMillis(System.currentTimeMillis())
            }

            // Мгновенно обновляем 2×2 виджет свежим расписанием из «Моей школы»
            ScheduleWidgetProvider.refreshAllWidgets(appContext)
            return result.copy(newMarksCount = newAlerts.size)
        }
    }

    private fun detectAndPersistNewMarks(
        store: MySchoolStore,
        marksArr: JSONArray,
        expectedEpoch: Long
    ): List<NewMarkAlert> {
        val seenFile = store.seenMarksFile()
        val hadBaseline = seenFile.exists()
        val prevCounts = if (hadBaseline) {
            runCatching {
                val root = JSONObject(seenFile.readText(StandardCharsets.UTF_8))
                val seenObj = root.optJSONObject("seen") ?: JSONObject()
                val map = HashMap<String, Int>()
                val keys = seenObj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    map[k] = seenObj.optInt(k, 0)
                }
                map
            }.getOrDefault(emptyMap())
        } else {
            emptyMap()
        }

        val (newCounts, rawAlerts) = computeNewMarks(marksArr, prevCounts, emitAlerts = hadBaseline)
        if (newCounts.isEmpty() && prevCounts.isNotEmpty()) {
            return emptyList()
        }
        if (store.sessionEpoch() != expectedEpoch) return emptyList()

        val seenJson = JSONObject()
        newCounts.forEach { (k, v) -> seenJson.put(k, v) }
        val payload = JSONObject()
            .put("seen", seenJson)
            .put("updatedAt", System.currentTimeMillis())
        MySchoolStore.writeAtomic(seenFile, payload.toString())

        // Не шлём двойной пуш, если новая оценка продублирована сразу в двух ФГОС-алиасах
        val seenAlertKey = HashSet<String>()
        return rawAlerts.filter { a ->
            val subjKey = MySchoolFormatters.subjectMergeKey(a.subject).ifEmpty { a.subject }
            seenAlertKey.add("$subjKey|${a.date.take(10)}|${a.value}|${a.weight}")
        }
    }

    internal fun markFingerprint(subject: String, mark: JSONObject): String =
        "$subject|${mark.optString("date")}|${mark.optString("value")}|${mark.optInt("weight", 1)}|${mark.optString("form")}|${mark.optString("comment")}"

    internal fun computeNewMarks(
        marksArr: JSONArray,
        previousCounts: Map<String, Int>,
        emitAlerts: Boolean
    ): Pair<Map<String, Int>, List<NewMarkAlert>> {
        val currentCounts = LinkedHashMap<String, Int>()
        val sampleByKey = LinkedHashMap<String, NewMarkAlert>()

        for (i in 0 until marksArr.length()) {
            val subjObj = marksArr.optJSONObject(i) ?: continue
            val subject = subjObj.optString("subject")
            val mArr = subjObj.optJSONArray("marks") ?: continue
            for (j in 0 until mArr.length()) {
                val m = mArr.optJSONObject(j) ?: continue
                val value = m.optString("value")
                if (value.isEmpty()) continue
                val key = markFingerprint(subject, m)
                currentCounts[key] = (currentCounts[key] ?: 0) + 1
                sampleByKey[key] = NewMarkAlert(
                    subject = subject,
                    value = value,
                    weight = m.optInt("weight", 1).coerceAtLeast(1),
                    date = m.optString("date"),
                    form = m.optString("form"),
                    comment = m.optString("comment")
                )
            }
        }

        if (!emitAlerts) {
            return currentCounts to emptyList()
        }

        val alerts = mutableListOf<NewMarkAlert>()
        for ((key, count) in currentCounts) {
            val prev = previousCounts[key] ?: 0
            val diff = count - prev
            if (diff > 0) {
                val sample = sampleByKey[key] ?: continue
                repeat(diff) { alerts.add(sample) }
            }
        }
        return currentCounts to alerts
    }

    private fun postMarkNotifications(context: Context, alerts: List<NewMarkAlert>) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }

        ensureChannel(context)
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            ?: return

        val launchIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(MainActivity.EXTRA_OPEN_TAB, MainActivity.TAB_MARKS)
        }
        val pi = PendingIntent.getActivity(
            context,
            2001,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        alerts.take(MAX_NOTIFICATIONS_PER_SYNC).forEachIndexed { idx, alert ->
            val subtitle = buildString {
                append("Новая оценка")
                val parsedDate = MySchoolFormatters.parseDate(alert.date)
                if (parsedDate != null) {
                    append(" · ")
                    append(MySchoolFormatters.shortDate(parsedDate))
                }
                if (alert.weight > 1) {
                    append(" · ×")
                    append(alert.weight)
                }
                if (alert.form.isNotEmpty()) {
                    append(" · ")
                    append(alert.form)
                }
            }
            val bigText = if (alert.comment.isNotEmpty()) {
                "$subtitle\n${alert.comment}"
            } else {
                subtitle
            }

            val notification = Notification.Builder(context, CHANNEL_MARKS)
                .setSmallIcon(R.drawable.ic_notif_lucent)
                .setContentTitle("${alert.value} — ${alert.subject}")
                .setContentText(subtitle)
                .setStyle(Notification.BigTextStyle().bigText(bigText))
                .setAutoCancel(true)
                .setGroup(CHANNEL_MARKS)
                .setContentIntent(pi)
                .build()

            val notifId = ("${alert.subject}|${alert.date}|${alert.value}|$idx|${System.nanoTime()}").hashCode()
            nm.notify(notifId, notification)
        }
    }
}

class MySchoolSyncJob : JobService() {

    @Volatile
    private var executor: ExecutorService? = null

    @Volatile
    private var stopped: Boolean = false

    override fun onStartJob(params: JobParameters?): Boolean {
        val jobParams = params ?: return false
        stopped = false
        val appContext = applicationContext
        executor?.shutdownNow()
        val exec = Executors.newSingleThreadExecutor().also { executor = it }
        exec.execute {
            try {
                MySchoolAutoSync.runSync(appContext)
            } finally {
                if (!stopped) {
                    jobFinished(jobParams, false)
                }
                exec.shutdown()
                if (executor === exec) {
                    executor = null
                }
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean {
        stopped = true
        executor?.shutdownNow()
        executor = null
        return false
    }
}
