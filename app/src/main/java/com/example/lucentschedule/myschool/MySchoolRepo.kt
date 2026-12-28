package com.example.lucentschedule.myschool

import android.content.Context
import com.example.lucentschedule.Lesson
import com.example.lucentschedule.ScheduleOverridesStore
import com.example.lucentschedule.ScheduleRepository
import com.example.lucentschedule.ScheduleWidgetProvider
import com.example.lucentschedule.WidgetUiState
import org.json.JSONObject
import java.io.IOException
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

enum class LessonSource {
    MANUAL_OVERRIDE,
    MY_SCHOOL,
    MY_SCHOOL_PENDING,
    NOT_LOGGED_IN
}

data class DisplayLesson(
    val lesson: Lesson,
    val teacher: String = "",
    val cancelled: Boolean = false,
    val replaced: Boolean = false,
    val homework: String = "",
    val homeworkLinks: List<MaterialLink> = emptyList(),
    val marks: List<LessonMarkBadge> = emptyList()
)

data class ResolvedDaySchedule(
    val source: LessonSource,
    val activeLessons: List<Lesson>,
    val displayLessons: List<DisplayLesson>
)

object MySchoolRepo {

    private const val MAX_CACHED_WEEKS = 6

    fun refresh(
        context: Context,
        weekMonday: LocalDate = defaultTargetMonday(),
        onScheduleReady: (() -> Unit)? = null
    ): SyncResult {
        val appContext = context.applicationContext
        val store = MySchoolStore(appContext)
        val epoch = store.sessionEpoch()
        val cache = store.cache()
        MySchoolHttp.clearLog()
        val source = MySchoolSource.of(store)
        val errors = StringBuilder()

        try {
            val profile = source.profile()
            if (store.sessionEpoch() != epoch) return SyncResult()
            cache.put("profile", profile)
            store.saveCache(cache, expectedEpoch = epoch)

            val today = LocalDate.now()
            val currentMon = MySchoolFormatters.mondayOf(today)
            var connectivityFailures = 0

            // 1) Сначала загружаем расписание, чтобы оно и виджет обновились мгновенно,
            //    даже если долгие оценки/ДЗ дадут таймаут на сервере «Моей школы».
            try {
                loadWeek(source, profile, cache, weekMonday)
                if (weekMonday != currentMon) {
                    runCatching { loadWeek(source, profile, cache, currentMon) }
                }
                val nextMon = currentMon.plusWeeks(1)
                if (weekMonday != nextMon && today.dayOfWeek.value >= DayOfWeek.THURSDAY.value) {
                    runCatching { loadWeek(source, profile, cache, nextMon) }
                }
                if (store.sessionEpoch() != epoch) return SyncResult()
                cache.put("updatedAt", System.currentTimeMillis())
                store.saveCache(cache, expectedEpoch = epoch)
                ScheduleWidgetProvider.refreshAllWidgets(appContext)
                onScheduleReady?.invoke()
            } catch (e: MySchoolHttpError) {
                if (e.code == 401 || e.code == 403) throw e
                appendError(errors, "Расписание", e)
            } catch (e: IOException) {
                if (MySchoolHttp.isConnectivityError(e)) connectivityFailures++
                appendError(errors, "Расписание", e)
            } catch (t: Throwable) {
                appendError(errors, "Расписание", t)
            }

            // 2) Домашние задания
            try {
                val hw = source.homework(profile, today.minusDays(7), today.plusDays(21))
                if (store.sessionEpoch() != epoch) return SyncResult()
                cache.put("homework", hw)
                cache.put("updatedAt", System.currentTimeMillis())
                store.saveCache(cache, expectedEpoch = epoch)
            } catch (e: MySchoolHttpError) {
                if (e.code == 401 || e.code == 403) throw e
                appendError(errors, "ДЗ", e)
            } catch (e: IOException) {
                if (MySchoolHttp.isConnectivityError(e)) connectivityFailures++
                appendError(errors, "ДЗ", e)
            } catch (t: Throwable) {
                appendError(errors, "ДЗ", t)
            }

            // 3) Оценки
            try {
                val marks = source.marks(profile)
                if (store.sessionEpoch() != epoch) return SyncResult()
                cache.put("marks", marks)
                cache.put("updatedAt", System.currentTimeMillis())
                store.saveCache(cache, expectedEpoch = epoch)
            } catch (e: MySchoolHttpError) {
                if (e.code == 401 || e.code == 403) throw e
                appendError(errors, "Оценки", e)
            } catch (e: IOException) {
                if (MySchoolHttp.isConnectivityError(e)) connectivityFailures++
                appendError(errors, "Оценки", e)
            } catch (t: Throwable) {
                appendError(errors, "Оценки", t)
            }

            store.saveDebugLog(MySchoolHttp.debugLog())
            if (connectivityFailures == 3) {
                return SyncResult(offline = true)
            }
            return SyncResult(error = errors.toString().ifEmpty { null })
        } catch (e: MySchoolHttpError) {
            store.saveDebugLog(MySchoolHttp.debugLog())
            return if (e.code == 401 || e.code == 403) {
                SyncResult(sessionExpired = true)
            } else {
                SyncResult(error = MySchoolHttp.friendlyError(e))
            }
        } catch (e: IOException) {
            store.saveDebugLog(MySchoolHttp.debugLog())
            return if (MySchoolHttp.isConnectivityError(e)) {
                SyncResult(offline = true)
            } else {
                SyncResult(error = MySchoolHttp.friendlyError(e))
            }
        } catch (t: Throwable) {
            store.saveDebugLog(MySchoolHttp.debugLog())
            return SyncResult(error = MySchoolHttp.friendlyError(t))
        }
    }

    fun refreshWeek(context: Context, weekMonday: LocalDate): SyncResult {
        val store = MySchoolStore(context.applicationContext)
        val epoch = store.sessionEpoch()
        val cache = store.cache()
        MySchoolHttp.clearLog()
        val source = MySchoolSource.of(store)
        return try {
            val profile = cache.optJSONObject("profile") ?: source.profile().also {
                cache.put("profile", it)
            }
            loadWeek(source, profile, cache, weekMonday)
            if (store.sessionEpoch() != epoch) return SyncResult()
            store.saveCache(cache, expectedEpoch = epoch)
            store.saveDebugLog(MySchoolHttp.debugLog())
            SyncResult()
        } catch (e: MySchoolHttpError) {
            store.saveDebugLog(MySchoolHttp.debugLog())
            if (e.code == 401 || e.code == 403) {
                SyncResult(sessionExpired = true)
            } else {
                SyncResult(error = "Расписание: ${MySchoolHttp.friendlyError(e)}")
            }
        } catch (e: IOException) {
            store.saveDebugLog(MySchoolHttp.debugLog())
            if (MySchoolHttp.isConnectivityError(e)) {
                SyncResult(offline = true)
            } else {
                SyncResult(error = "Расписание: ${MySchoolHttp.friendlyError(e)}")
            }
        } catch (t: Throwable) {
            store.saveDebugLog(MySchoolHttp.debugLog())
            SyncResult(error = "Расписание: ${MySchoolHttp.friendlyError(t)}")
        }
    }

    fun defaultTargetMonday(today: LocalDate = LocalDate.now()): LocalDate {
        val base = if (today.dayOfWeek == DayOfWeek.SUNDAY) today.plusDays(1) else today
        return MySchoolFormatters.mondayOf(base)
    }

    private fun loadWeek(
        source: MySchoolSource,
        profile: JSONObject,
        cache: JSONObject,
        monday: LocalDate
    ) {
        val lessons = source.schedule(profile, monday, monday.plusDays(6))
        val weeks = cache.optJSONObject("weeks") ?: JSONObject()
        weeks.put(monday.toString(), lessons)
        while (weeks.length() > MAX_CACHED_WEEKS) {
            var oldest: String? = null
            val keys = weeks.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                if (oldest == null || k < oldest) oldest = k
            }
            if (oldest != null) weeks.remove(oldest) else break
        }
        cache.put("weeks", weeks)
    }

    private fun appendError(sb: StringBuilder, label: String, t: Throwable) {
        if (sb.isNotEmpty()) sb.append('\n')
        sb.append(label).append(": ").append(MySchoolHttp.friendlyError(t))
    }

    /**
     * Единый резолвер расписания на дату с приоритетом:
     * 1) Временная ручная замена на конкретную дату (ScheduleOverridesStore)
     * 2) Синхронизированное расписание конкретного ученика из «Моей школы»
     * 3) Ожидание синхронизации / не авторизован (чужое расписание никогда не подставляется)
     */
    fun resolveDaySchedule(
        context: Context,
        date: LocalDate,
        cachedJson: JSONObject? = null,
        includeHomework: Boolean = true
    ): ResolvedDaySchedule {
        val appContext = context.applicationContext
        val store = MySchoolStore(appContext)
        val loggedIn = store.isLoggedIn()
        val cache = if (loggedIn) (cachedJson ?: store.cache()) else null
        val cachedHomework = if (includeHomework && cache != null) {
            MySchoolFormatters.parseHomeworkArray(
                cache.optJSONArray("homework"),
                store.getHomeworkDoneOverrides()
            )
        } else {
            emptyList()
        }

        val manual = ScheduleOverridesStore.getOverrideOrNull(appContext, date)
        if (manual != null) {
            val cleanedManual = manual.map { lesson ->
                val resolvedRoom = ScheduleRepository.resolveRoom(lesson.room, lesson.title)
                if (resolvedRoom != lesson.room) lesson.copy(room = resolvedRoom) else lesson
            }
            val syncedForDate = if (cache != null) {
                MySchoolStore.extractCachedWeekLessons(cache, date).orEmpty()
            } else {
                emptyList()
            }
            val syncedForWeek = if (includeHomework && cache != null) {
                extractAllWeekLessons(cache, date)
            } else {
                emptyList()
            }
            val enriched = enrichManualLessons(cleanedManual, syncedForDate, syncedForWeek)
            val display = attachHomeworkToLessons(
                date,
                enriched,
                cachedHomework
            )
            return ResolvedDaySchedule(
                source = LessonSource.MANUAL_OVERRIDE,
                activeLessons = cleanedManual,
                displayLessons = display
            )
        }

        if (cache != null) {
            val syncedForDate = MySchoolStore.extractCachedWeekLessons(cache, date)
            if (syncedForDate != null) {
                val resolved = resolveSyncedDay(syncedForDate)
                return resolved.copy(
                    displayLessons = attachHomeworkToLessons(date, resolved.displayLessons, cachedHomework)
                )
            }
            return ResolvedDaySchedule(
                source = LessonSource.MY_SCHOOL_PENDING,
                activeLessons = emptyList(),
                displayLessons = emptyList()
            )
        }

        return ResolvedDaySchedule(
            source = LessonSource.NOT_LOGGED_IN,
            activeLessons = emptyList(),
            displayLessons = emptyList()
        )
    }

    internal fun enrichManualLessons(
        manual: List<Lesson>,
        syncedForDate: List<SyncedLesson>,
        syncedForWeek: List<SyncedLesson> = emptyList()
    ): List<DisplayLesson> {
        if (manual.isEmpty()) return emptyList()
        if (syncedForDate.isEmpty() && syncedForWeek.isEmpty()) {
            return manual.map { DisplayLesson(lesson = it) }
        }
        return manual.map { lesson ->
            val dayMatches = syncedForDate.filter { s ->
                s.isLesson && subjectsMatch(lesson.title, s.subject)
            }
            val teacher = dayMatches.firstOrNull { it.teacher.isNotBlank() }?.teacher
                ?: syncedForWeek.firstOrNull { s ->
                    s.isLesson && s.teacher.isNotBlank() && subjectsMatch(lesson.title, s.subject)
                }?.teacher
                .orEmpty()
            val inlineHw = dayMatches
                .map { it.homework.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .joinToString("\n\n")
            val marks = dayMatches.flatMap { it.marks }
            DisplayLesson(
                lesson = lesson,
                teacher = teacher,
                homework = inlineHw,
                marks = marks
            )
        }
    }

    private fun extractAllWeekLessons(cache: JSONObject, date: LocalDate): List<SyncedLesson> {
        val weeks = cache.optJSONObject("weeks") ?: return emptyList()
        val mondayKey = MySchoolFormatters.mondayOf(date).toString()
        val arr = weeks.optJSONArray(mondayKey) ?: return emptyList()
        return MySchoolFormatters.parseLessonsArray(arr)
    }

    internal fun attachHomeworkToLessons(
        date: LocalDate,
        displayLessons: List<DisplayLesson>,
        allHomework: List<HomeworkItem>
    ): List<DisplayLesson> {
        if (displayLessons.isEmpty() || allHomework.isEmpty()) return displayLessons
        val dateStr = date.toString()
        val dueToday = allHomework.filter { it.due.take(10) == dateStr }
        if (dueToday.isEmpty()) return displayLessons

        return displayLessons.map { item ->
            val matched = dueToday.filter { hw ->
                subjectsMatch(item.lesson.title, hw.subject)
            }
            if (matched.isEmpty()) {
                item
            } else {
                val parts = LinkedHashSet<String>()
                item.homework.trim().takeIf { it.isNotEmpty() }?.let { parts.add(it) }
                matched.forEach { hw ->
                    val trimmed = hw.text.trim()
                    if (trimmed.isNotEmpty() && parts.none { it.equals(trimmed, ignoreCase = true) || it.contains(trimmed, ignoreCase = true) }) {
                        parts.add(trimmed)
                    }
                }
                val linkMap = LinkedHashMap<String, MaterialLink>()
                item.homeworkLinks.forEach { linkMap.putIfAbsent(it.url, it) }
                matched.forEach { hw ->
                    hw.links.forEach { linkMap.putIfAbsent(it.url, it) }
                }
                item.copy(
                    homework = parts.joinToString("\n\n"),
                    homeworkLinks = linkMap.values.toList()
                )
            }
        }
    }

    private fun subjectsMatch(a: String, b: String): Boolean {
        val na = MySchoolFormatters.normalizeSubjectName(a)
        val nb = MySchoolFormatters.normalizeSubjectName(b)
        if (na.isEmpty() || nb.isEmpty()) return false
        val ca = MySchoolFormatters.canonicalSubjectKey(na)
        val cb = MySchoolFormatters.canonicalSubjectKey(nb)
        if (ca != null || cb != null) return ca == cb
        if (na == nb || na.contains(nb) || nb.contains(na)) return true
        return MySchoolFormatters.subjectMergeKey(na) == MySchoolFormatters.subjectMergeKey(nb)
    }

    internal fun resolveSyncedDay(synced: List<SyncedLesson>): ResolvedDaySchedule {
        val validDisplay = mutableListOf<DisplayLesson>()
        val activeOnly = mutableListOf<Lesson>()

        val deduped = deduplicateSyncedLessons(synced)

        var activeNum = 0
        deduped.forEachIndexed { idx, s ->
            val start = parseLocalTimeOrNull(s.start)
            val end = parseLocalTimeOrNull(s.end)
            if (start == null || end == null || !end.isAfter(start)) return@forEachIndexed
            val displayNum = if (s.cancelled) idx + 1 else ++activeNum
            val tag = if (s.cancelled) "Отменён" else "Урок $displayNum"
            val resolvedRoom = ScheduleRepository.resolveRoom(s.room, s.subject)
            val lesson = Lesson(
                number = displayNum,
                title = s.subject,
                room = resolvedRoom,
                start = start,
                end = end,
                tag = tag
            )
            validDisplay.add(
                DisplayLesson(
                    lesson = lesson,
                    teacher = s.teacher,
                    cancelled = s.cancelled,
                    replaced = s.replaced,
                    homework = s.homework,
                    marks = s.marks
                )
            )
            if (!s.cancelled) {
                activeOnly.add(lesson)
            }
        }

        return ResolvedDaySchedule(
            source = LessonSource.MY_SCHOOL,
            activeLessons = activeOnly,
            displayLessons = validDisplay
        )
    }

    /**
     * Убирает дубликаты одного и того же урока, пересекающиеся по времени
     * (например, «Алгебра» и «Алгебра и начала математического анализа» в один слот
     * или отменённая копия рядом с активной на то же время).
     * Настоящие спаренные уроки подряд (разные временные слоты без пересечения) сохраняются.
     */
    internal fun deduplicateSyncedLessons(synced: List<SyncedLesson>): List<SyncedLesson> {
        data class TimedLesson(
            val start: LocalTime,
            val end: LocalTime,
            val subjectKey: String,
            val raw: SyncedLesson
        )

        val valid = synced
            .asSequence()
            .filter { it.isLesson }
            .mapNotNull { s ->
                val st = parseLocalTimeOrNull(s.start) ?: return@mapNotNull null
                val en = parseLocalTimeOrNull(s.end) ?: return@mapNotNull null
                if (!en.isAfter(st)) return@mapNotNull null
                val key = MySchoolFormatters.subjectMergeKey(s.subject)
                    .ifEmpty { MySchoolFormatters.normalizeSubjectName(s.subject) }
                TimedLesson(st, en, key, s)
            }
            .sortedWith(compareBy<TimedLesson> { it.start }.thenBy { it.raw.cancelled })
            .toList()

        if (valid.size <= 1) return valid.map { it.raw }

        val clusters = mutableListOf<MutableList<TimedLesson>>()
        for (item in valid) {
            val match = clusters.firstOrNull { cluster ->
                cluster.any { existing ->
                    existing.subjectKey == item.subjectKey &&
                        item.start.isBefore(existing.end) &&
                        existing.start.isBefore(item.end)
                }
            }
            if (match != null) {
                match.add(item)
            } else {
                clusters.add(mutableListOf(item))
            }
        }

        return clusters.map { cluster ->
            if (cluster.size == 1) {
                cluster[0].raw
            } else {
                val activeFirst = cluster.sortedBy { it.raw.cancelled }
                val primary = activeFirst.first().raw
                val preferredSubject = MySchoolFormatters.pickPreferredSubjectTitle(
                    activeFirst.map { it.raw.subject }
                ).ifEmpty { primary.subject }
                val preferredRoom = activeFirst
                    .map { it.raw.room.trim() }
                    .firstOrNull { !ScheduleRepository.isPlaceholderRoom(it) }
                    .orEmpty()
                val preferredTeacher = activeFirst
                    .map { it.raw.teacher.trim() }
                    .firstOrNull { it.isNotEmpty() }
                    .orEmpty()
                val mergedHw = LinkedHashSet<String>()
                activeFirst.forEach { t ->
                    val hw = t.raw.homework.trim()
                    if (hw.isNotEmpty() && mergedHw.none { it.equals(hw, ignoreCase = true) }) {
                        mergedHw.add(hw)
                    }
                }
                val markLists = activeFirst.map { it.raw.marks }.filter { it.isNotEmpty() }
                val mergedMarks = when {
                    markLists.isEmpty() -> emptyList()
                    markLists.size == 1 -> markLists[0]
                    markLists.all { it == markLists[0] } -> markLists[0]
                    else -> markLists.maxBy { it.size }
                }
                primary.copy(
                    subject = preferredSubject,
                    room = preferredRoom,
                    teacher = preferredTeacher,
                    cancelled = activeFirst.all { it.raw.cancelled },
                    replaced = activeFirst.any { it.raw.replaced },
                    homework = mergedHw.joinToString("\n\n"),
                    marks = mergedMarks
                )
            }
        }
    }

    fun getCurrentWidgetState(
        context: Context,
        now: LocalDateTime = LocalDateTime.now(),
        cachedJson: JSONObject? = null
    ): WidgetUiState {
        val appContext = context.applicationContext
        ScheduleOverridesStore.pruneExpired(appContext)
        val store = MySchoolStore(appContext)
        val loggedIn = store.isLoggedIn()
        val resolvedCache = cachedJson ?: if (loggedIn) store.cache() else null
        val hasSyncedWeeks = (resolvedCache?.optJSONObject("weeks")?.length() ?: 0) > 0

        val emptyTitle: String
        val emptyNextSummary: String
        when {
            !loggedIn -> {
                emptyTitle = "Войдите"
                emptyNextSummary = "Подключите дневник"
            }

            !hasSyncedWeeks -> {
                emptyTitle = "Обновите"
                emptyNextSummary = "Загрузка расписания"
            }

            else -> {
                emptyTitle = "Свободно"
                emptyNextSummary = "Нет уроков"
            }
        }

        return ScheduleRepository.getCurrentState(
            now = now,
            lessonsForDate = { date ->
                resolveDaySchedule(appContext, date, resolvedCache, includeHomework = false).activeLessons
            },
            emptyTitle = emptyTitle,
            emptyMetaHighlight = "Моя школа",
            emptyNextSummary = emptyNextSummary
        )
    }

    fun hasWeekInCache(cache: JSONObject, monday: LocalDate): Boolean =
        cache.optJSONObject("weeks")?.has(monday.toString()) == true

    private fun parseLocalTimeOrNull(raw: String): LocalTime? {
        if (raw.length < 5) return null
        val h = raw.substring(0, 2).toIntOrNull() ?: return null
        val m = raw.substring(3, 5).toIntOrNull() ?: return null
        if (h !in 0..23 || m !in 0..59) return null
        return LocalTime.of(h, m)
    }
}
