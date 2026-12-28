package com.example.lucentschedule

import android.content.Context
import android.content.SharedPreferences
import com.example.lucentschedule.myschool.MySchoolRepo
import java.time.LocalDate
import java.time.LocalTime

/**
 * Хранилище временных замен расписания, привязанных к конкретной календарной дате (yyyy-MM-dd).
 * На следующей неделе для новой даты замена уже не действует — автоматически подтягивается
 * актуальное расписание ученика из «Моей школы», а устаревшие даты удаляются.
 */
object ScheduleOverridesStore {

    private const val PREFS_NAME = "lucent_schedule_overrides"
    private const val KEY_PREFIX = "override_"
    private const val EMPTY_MARKER = "__EMPTY__"

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun pruneExpired(context: Context) {
        pruneExpired(prefs(context), LocalDate.now())
    }

    fun hasOverride(context: Context, date: LocalDate): Boolean =
        prefs(context).contains(keyFor(date))

    fun getOverrideOrNull(context: Context, date: LocalDate): List<Lesson>? {
        val raw = prefs(context).getString(keyFor(date), null) ?: return null
        return decodeLessons(raw)
    }

    fun getLessonsForDate(context: Context, date: LocalDate): List<Lesson> =
        MySchoolRepo.resolveDaySchedule(context.applicationContext, date, includeHomework = false).activeLessons

    fun saveOverride(
        context: Context,
        date: LocalDate,
        lessons: List<Lesson>,
        preserveLessonNumbers: Boolean = false
    ) {
        val normalized = normalizeLessons(lessons, preserveLessonNumbers)
        val sp = prefs(context)
        pruneExpired(sp, LocalDate.now())
        sp.edit()
            .putString(keyFor(date), encodeLessons(normalized))
            .apply()
    }

    fun clearOverride(context: Context, date: LocalDate) {
        val sp = prefs(context)
        pruneExpired(sp, LocalDate.now())
        sp.edit()
            .remove(keyFor(date))
            .apply()
    }

    fun getCurrentState(context: Context): WidgetUiState =
        MySchoolRepo.getCurrentWidgetState(context.applicationContext)

    internal fun normalizeLessons(
        lessons: List<Lesson>,
        preserveLessonNumbers: Boolean = false
    ): List<Lesson> {
        val sorted = lessons.sortedBy { it.start }
        val baseNum = if (preserveLessonNumbers) {
            sorted.minOfOrNull { it.number }?.coerceAtLeast(1) ?: 1
        } else {
            1
        }
        return sorted.mapIndexed { idx, lesson ->
            val num = baseNum + idx
            lesson.copy(number = num, tag = "Урок $num")
        }
    }

    internal fun encodeLessons(lessons: List<Lesson>): String {
        if (lessons.isEmpty()) return EMPTY_MARKER
        return lessons.joinToString("\n") { lesson ->
            listOf(
                lesson.number.toString(),
                lesson.start.format(ScheduleRepository.timeFmt),
                lesson.end.format(ScheduleRepository.timeFmt),
                escapeField(lesson.room),
                escapeField(lesson.title)
            ).joinToString("\t")
        }
    }

    internal fun decodeLessons(raw: String): List<Lesson>? {
        if (raw == EMPTY_MARKER) return emptyList()
        if (raw.isBlank()) return emptyList()
        return runCatching {
            raw.split('\n').mapNotNull { line ->
                if (line.isBlank()) return@mapNotNull null
                val parts = line.split('\t')
                if (parts.size < 5) return@mapNotNull null
                val number = parts[0].toInt()
                val start = LocalTime.parse(parts[1], ScheduleRepository.timeFmt)
                val end = LocalTime.parse(parts[2], ScheduleRepository.timeFmt)
                if (!end.isAfter(start)) return@mapNotNull null
                val room = unescapeField(parts[3])
                val title = unescapeField(parts[4])
                Lesson(number = number, title = title, room = room, start = start, end = end)
            }
        }.getOrNull()
    }

    private fun pruneExpired(sp: SharedPreferences, today: LocalDate) {
        val expiredKeys = sp.all.keys.filter { key ->
            if (!key.startsWith(KEY_PREFIX)) return@filter false
            val dateStr = key.removePrefix(KEY_PREFIX)
            val parsed = runCatching { LocalDate.parse(dateStr) }.getOrNull()
            parsed == null || parsed.isBefore(today)
        }
        if (expiredKeys.isNotEmpty()) {
            val editor = sp.edit()
            expiredKeys.forEach { editor.remove(it) }
            editor.apply()
        }
    }

    private fun keyFor(date: LocalDate): String = "$KEY_PREFIX$date"

    private fun escapeField(value: String): String =
        value
            .replace("\r", "")
            .replace("\\", "\\\\")
            .replace("\t", "\\t")
            .replace("\n", "\\n")

    private fun unescapeField(value: String): String {
        val out = StringBuilder(value.length)
        var i = 0
        while (i < value.length) {
            val c = value[i]
            if (c == '\\' && i + 1 < value.length) {
                when (value[i + 1]) {
                    't' -> out.append('\t')
                    'n' -> out.append('\n')
                    '\\' -> out.append('\\')
                    else -> {
                        out.append(c)
                        out.append(value[i + 1])
                    }
                }
                i += 2
            } else {
                out.append(c)
                i += 1
            }
        }
        return out.toString()
    }
}
