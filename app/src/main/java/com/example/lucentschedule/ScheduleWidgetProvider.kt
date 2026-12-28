package com.example.lucentschedule

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import com.example.lucentschedule.myschool.MySchoolAutoSync
import java.util.Calendar

class ScheduleWidgetProvider : AppWidgetProvider() {

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        val state = ScheduleOverridesStore.getCurrentState(context)
        ScheduleWidgetCoordinator.scheduleNextTick(context, state.remainingMillis, state.needsMinuteTicks)
    }

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        val appContext = context.applicationContext
        val state = ScheduleOverridesStore.getCurrentState(appContext)
        val palette = WidgetThemePrefs.resolvePalette(appContext)
        val styleMode = WidgetThemePrefs.getMode(appContext)
        val ringBitmap = RingBitmapRenderer.render(state.ringProgress, state.isActive, palette)
        for (appWidgetId in appWidgetIds) {
            ScheduleWidgetCoordinator.updateWidget(
                appContext,
                appWidgetManager,
                appWidgetId,
                state,
                palette,
                styleMode,
                ringBitmap
            )
        }
        ScheduleWidgetCoordinator.scheduleNextTick(appContext, state.remainingMillis, state.needsMinuteTicks)
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle
    ) {
        super.onAppWidgetOptionsChanged(context, appWidgetManager, appWidgetId, newOptions)
        ScheduleWidgetCoordinator.updateWidget(context, appWidgetManager, appWidgetId)
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED -> {
                MySchoolAutoSync.scheduleIfLoggedIn(context.applicationContext)
                refreshAllWidgets(context)
            }

            ACTION_TICK,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            Intent.ACTION_DATE_CHANGED,
            AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED -> {
                refreshAllWidgets(context)
            }
        }
    }

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        ScheduleWidgetCoordinator.cancelTickAlarm(context)
    }

    companion object {
        const val ACTION_TICK = "com.example.lucentschedule.ACTION_TICK"

        fun refreshAllWidgets(context: Context) {
            ScheduleWidgetCoordinator.refreshAllWidgets(context)
        }
    }
}

object RingBitmapRenderer {

    private const val SIZE_PX = 144
    private const val STROKE_PX = 13f

    fun render(progress: Int, isActive: Boolean, palette: WidgetPalette): Bitmap {
        val bitmap = Bitmap.createBitmap(SIZE_PX, SIZE_PX, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val pad = STROKE_PX / 2f + 2f
        val rect = RectF(pad, pad, SIZE_PX - pad, SIZE_PX - pad)

        val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = STROKE_PX
            color = if (isActive) palette.ringTrackActive else palette.ringTrackInactive
        }
        canvas.drawArc(rect, 0f, 360f, false, trackPaint)

        val clamped = progress.coerceIn(0, 100)
        if (clamped > 0) {
            val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = STROKE_PX
                strokeCap = Paint.Cap.ROUND
                color = if (isActive) palette.activeAccent else palette.ringArcInactive
            }
            val sweep = 360f * clamped / 100f
            canvas.drawArc(rect, -90f, sweep, false, arcPaint)
        }

        return bitmap
    }
}

object ScheduleWidgetCoordinator {

    fun refreshAllWidgets(context: Context) {
        val appContext = context.applicationContext
        val manager = AppWidgetManager.getInstance(appContext)
        val ids = manager.getAppWidgetIds(ComponentName(appContext, ScheduleWidgetProvider::class.java))
        if (ids.isEmpty()) {
            cancelTickAlarm(appContext)
            return
        }

        val state = ScheduleOverridesStore.getCurrentState(appContext)
        val palette = WidgetThemePrefs.resolvePalette(appContext)
        val styleMode = WidgetThemePrefs.getMode(appContext)
        val ringBitmap = RingBitmapRenderer.render(state.ringProgress, state.isActive, palette)
        for (id in ids) {
            updateWidget(appContext, manager, id, state, palette, styleMode, ringBitmap)
        }
        scheduleNextTick(appContext, state.remainingMillis, state.needsMinuteTicks)
    }

    fun updateWidget(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        state: WidgetUiState = ScheduleOverridesStore.getCurrentState(context),
        palette: WidgetPalette = WidgetThemePrefs.resolvePalette(context),
        styleMode: WidgetStyleMode = WidgetThemePrefs.getMode(context),
        ringBitmap: Bitmap = RingBitmapRenderer.render(state.ringProgress, state.isActive, palette)
    ) {
        val appContext = context.applicationContext
        val views = RemoteViews(appContext.packageName, R.layout.widget_schedule_2x2)

        // Фон: адаптивное стекло под обои (API 31+) или фиксированный Lucent Dark
        views.setInt(R.id.widget_root, "setBackgroundResource", palette.cardBackgroundRes)

        // На API 31+ в адаптивных режимах оставляем XML @color/lucent_widget_text_* для мгновенного
        // подхвата смены обоев и светлой/тёмной темы лаунчером; в фиксированном Lucent Dark красим явно.
        if (styleMode == WidgetStyleMode.LUCENT_DARK || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            views.setTextColor(R.id.tv_day, palette.mutedText)
            views.setTextColor(R.id.tv_meta_prefix, palette.secondaryText)
            views.setTextColor(R.id.tv_subject, palette.primaryText)
            views.setTextColor(R.id.tv_ring_value, palette.primaryText)
            views.setTextColor(R.id.chrono_ring_value, palette.primaryText)
            views.setTextColor(R.id.tv_next_label, palette.nextLabelText)
            views.setTextColor(R.id.tv_next_summary, palette.nextSummaryText)
        }

        views.setTextViewText(R.id.tv_day, state.dayTitle.uppercase())
        views.setTextViewText(R.id.tv_meta_prefix, state.metaPrefix)
        views.setTextViewText(R.id.tv_meta_highlight, state.metaHighlight)
        views.setTextColor(
            R.id.tv_meta_highlight,
            if (state.isActive) palette.activeAccent else palette.inactiveAccent
        )
        views.setTextViewText(R.id.tv_subject, state.mainTitle)
        views.setImageViewBitmap(R.id.iv_ring, ringBitmap)

        val remMs = state.remainingMillis
        if (remMs != null) {
            val base = SystemClock.elapsedRealtime() + remMs
            views.setViewVisibility(R.id.tv_ring_value, View.GONE)
            views.setViewVisibility(R.id.chrono_ring_value, View.VISIBLE)
            views.setChronometerCountDown(R.id.chrono_ring_value, true)
            views.setChronometer(R.id.chrono_ring_value, base, null, true)
        } else {
            views.setChronometer(R.id.chrono_ring_value, SystemClock.elapsedRealtime(), null, false)
            views.setViewVisibility(R.id.chrono_ring_value, View.GONE)
            views.setViewVisibility(R.id.tv_ring_value, View.VISIBLE)
            val ringSizeDp = if (state.ringText.contains('\n')) 10.5f else 14f
            views.setTextViewTextSize(R.id.tv_ring_value, TypedValue.COMPLEX_UNIT_DIP, ringSizeDp)
            views.setTextViewText(R.id.tv_ring_value, state.ringText)
        }

        views.setTextViewText(R.id.tv_next_label, state.nextLabel)
        views.setTextViewText(R.id.tv_next_summary, state.nextSummary)

        val openAppIntent = Intent(appContext, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(MainActivity.EXTRA_OPEN_TAB, MainActivity.TAB_SCHEDULE)
        }
        val openAppPendingIntent = PendingIntent.getActivity(
            appContext,
            1001,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        views.setOnClickPendingIntent(R.id.widget_root, openAppPendingIntent)

        appWidgetManager.updateAppWidget(appWidgetId, views)
    }

    fun cancelTickAlarm(context: Context) {
        val appContext = context.applicationContext
        val alarmManager = appContext.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        alarmManager.cancel(getTickPendingIntent(appContext))
    }

    fun scheduleNextTick(
        context: Context,
        remainingMillis: Long? = null,
        isActive: Boolean = true
    ) {
        val appContext = context.applicationContext
        val alarmManager = appContext.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val pendingIntent = getTickPendingIntent(appContext)

        val nowMs = System.currentTimeMillis()
        val triggerAtMillis = computeNextTickMillis(nowMs, remainingMillis, isActive)

        val canUseExact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            alarmManager.canScheduleExactAlarms()

        try {
            if (canUseExact) {
                alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC, triggerAtMillis, pendingIntent)
            } else {
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC, triggerAtMillis, pendingIntent)
            }
        } catch (_: SecurityException) {
            alarmManager.setAndAllowWhileIdle(AlarmManager.RTC, triggerAtMillis, pendingIntent)
        }
    }

    internal fun computeNextTickMillis(
        nowMs: Long,
        remainingMillis: Long?,
        isActive: Boolean
    ): Long {
        if (remainingMillis != null) {
            val delayMs = if (remainingMillis <= 10_000L) {
                remainingMillis + 150L
            } else {
                10_000L
            }
            return nowMs + delayMs.coerceAtLeast(1_000L)
        }
        if (!isActive) {
            // Вне учебного времени (вечер/ночь/выходные) обновляемся на границе ближайшего часа
            // вместо пробуждения CPU каждую минуту — экономит заряд и вовремя переходит в «До уроков» в 00:00.
            return Calendar.getInstance().apply {
                timeInMillis = nowMs
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
                add(Calendar.HOUR_OF_DAY, 1)
            }.timeInMillis + 100L
        }
        return Calendar.getInstance().apply {
            timeInMillis = nowMs
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            add(Calendar.MINUTE, 1)
        }.timeInMillis + 100L
    }

    private fun getTickPendingIntent(appContext: Context): PendingIntent {
        val intent = Intent(appContext, ScheduleWidgetProvider::class.java).apply {
            action = ScheduleWidgetProvider.ACTION_TICK
        }
        return PendingIntent.getBroadcast(
            appContext,
            1002,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}
