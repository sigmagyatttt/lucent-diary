package com.example.lucentschedule

import java.time.DayOfWeek
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

data class Lesson(
    val number: Int,
    val title: String,
    val room: String,
    val start: LocalTime,
    val end: LocalTime,
    val tag: String = "Урок $number"
) {
    val widgetTitle: String
        get() {
            val norm = title.trim().lowercase().replace('ё', 'е').replace('—', '-').replace('–', '-')
            return if (norm.contains("разговор") && norm.contains("важн")) "РоВ" else title
        }

    val shortTitle: String
        get() {
            val norm = title.trim().lowercase().replace('ё', 'е').replace('—', '-').replace('–', '-')
            return when {
                norm.contains("разговор") && norm.contains("важн") -> "РоВ"
                norm.startsWith("вероятность") || norm.contains("вероятност") -> "Вер. и стат."
                norm.contains("проектн") || norm == "опиид" -> "ОПиИД"
                norm.contains("горизонт") || norm.contains("профмин") -> "Профмин."
                norm.startsWith("труд") || norm.startsWith("технолог") -> "Труд"
                norm.contains("избранные вопросы матем") -> "Избр. матем."
                norm.startsWith("алгебр") -> "Алгебра"
                norm.startsWith("геометр") -> "Геометрия"
                norm.contains("английск") || norm.startsWith("иностранный язык") -> "Англ. яз."
                norm.startsWith("русский") -> "Рус. яз."
                norm.startsWith("физкульт") || norm.startsWith("физическая культ") -> "Физ-ра"
                norm.startsWith("литератур") -> "Лит-ра"
                norm.startsWith("информатик") -> "Информ."
                norm.startsWith("основы безопасности") || norm == "обзр" || norm == "обж" -> "ОБЗР"
                norm.startsWith("история") -> "История"
                norm.startsWith("биолог") -> "Биология"
                norm.startsWith("физик") && !norm.startsWith("физическ") -> "Физика"
                norm.startsWith("географ") -> "География"
                norm.startsWith("хими") -> "Химия"
                norm.startsWith("музык") -> "Музыка"
                else -> title
            }
        }
}

data class WidgetUiState(
    val dayTitle: String,
    val metaPrefix: String,
    val metaHighlight: String,
    val mainTitle: String,
    val ringText: String,
    val ringProgress: Int,
    val nextLabel: String,
    val nextSummary: String,
    val isActive: Boolean,
    val secondsRemaining: Long? = null,
    val remainingMillis: Long? = null,
    val needsMinuteTicks: Boolean = isActive
)

object ScheduleRepository {

    val timeFmt: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

    // Основное расписание II смены (8Г, 1-я подгруппа / 7 гр. инф.)
    val schedule: Map<DayOfWeek, List<Lesson>> = mapOf(
        DayOfWeek.MONDAY to listOf(
            Lesson(1, "Разговор о важном", "116", LocalTime.of(14, 0), LocalTime.of(14, 30)),
            Lesson(2, "Алгебра", "302", LocalTime.of(14, 40), LocalTime.of(15, 15)),
            Lesson(3, "Литература", "206", LocalTime.of(15, 25), LocalTime.of(16, 0)),
            Lesson(4, "Биология", "316", LocalTime.of(16, 10), LocalTime.of(16, 45)),
            Lesson(5, "Физика", "218", LocalTime.of(16, 55), LocalTime.of(17, 30)),
            Lesson(6, "История", "313", LocalTime.of(17, 40), LocalTime.of(18, 18)),
            Lesson(7, "Информатика", "217", LocalTime.of(18, 20), LocalTime.of(18, 55))
        ),
        DayOfWeek.TUESDAY to listOf(
            Lesson(1, "Русский язык", "206", LocalTime.of(13, 45), LocalTime.of(14, 25)),
            Lesson(2, "Геометрия", "302", LocalTime.of(14, 35), LocalTime.of(15, 15)),
            Lesson(3, "Вероятность и статистика", "302", LocalTime.of(15, 25), LocalTime.of(16, 5)),
            Lesson(4, "География", "311", LocalTime.of(16, 15), LocalTime.of(16, 55)),
            Lesson(5, "История", "313", LocalTime.of(17, 5), LocalTime.of(17, 40)),
            Lesson(6, "Физика", "218", LocalTime.of(17, 45), LocalTime.of(18, 20)),
            Lesson(7, "Английский язык", "110", LocalTime.of(18, 25), LocalTime.of(19, 0))
        ),
        DayOfWeek.WEDNESDAY to listOf(
            Lesson(1, "Алгебра", "302", LocalTime.of(13, 45), LocalTime.of(14, 25)),
            Lesson(2, "Физкультура", "209", LocalTime.of(14, 35), LocalTime.of(15, 15)),
            Lesson(3, "Химия", "318", LocalTime.of(15, 25), LocalTime.of(16, 5)),
            Lesson(4, "Английский язык", "110", LocalTime.of(16, 15), LocalTime.of(16, 55)),
            Lesson(5, "Русский язык", "206", LocalTime.of(17, 5), LocalTime.of(17, 40)),
            Lesson(6, "Литература", "206", LocalTime.of(17, 45), LocalTime.of(18, 20)),
            Lesson(7, "Проектная деятельность", "313", LocalTime.of(18, 25), LocalTime.of(19, 0))
        ),
        DayOfWeek.THURSDAY to listOf(
            Lesson(1, "Россия — мои горизонты", "116", LocalTime.of(14, 0), LocalTime.of(14, 20)),
            Lesson(2, "Русский язык", "206", LocalTime.of(14, 25), LocalTime.of(15, 5)),
            Lesson(3, "Геометрия", "302", LocalTime.of(15, 15), LocalTime.of(15, 55)),
            Lesson(4, "Физкультура", "209", LocalTime.of(16, 5), LocalTime.of(16, 45)),
            Lesson(5, "Биология", "316", LocalTime.of(16, 55), LocalTime.of(17, 35)),
            Lesson(6, "Труд (технология)", "308 / 116", LocalTime.of(17, 45), LocalTime.of(18, 20)),
            Lesson(7, "История", "313", LocalTime.of(18, 25), LocalTime.of(19, 0))
        ),
        DayOfWeek.FRIDAY to listOf(
            Lesson(1, "ОБЗР", "315", LocalTime.of(13, 45), LocalTime.of(14, 25)),
            Lesson(2, "Алгебра", "302", LocalTime.of(14, 35), LocalTime.of(15, 15)),
            Lesson(3, "Избранные вопросы математики", "302", LocalTime.of(15, 25), LocalTime.of(16, 5)),
            Lesson(4, "Музыка", "115", LocalTime.of(16, 15), LocalTime.of(16, 55)),
            Lesson(5, "География", "311", LocalTime.of(17, 5), LocalTime.of(17, 40)),
            Lesson(6, "Химия", "318", LocalTime.of(17, 45), LocalTime.of(18, 20)),
            Lesson(7, "Английский язык", "110", LocalTime.of(18, 25), LocalTime.of(19, 0))
        )
    )

    fun baseLessonsFor(day: DayOfWeek): List<Lesson> = schedule[day].orEmpty()

    /**
     * Проверяет, является ли значение кабинета из «Моей школы» пустым или заглушкой
     * вроде «-», «—», «н/д», «нет», «0» и т.п.
     */
    fun isPlaceholderRoom(raw: String?): Boolean {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return true
        val lower = trimmed.lowercase()
        if (lower in setOf(
                "-", "—", "–", "−", "--", "---",
                "null", "none", "n/a", "н/д", "нет", "0", "?",
                "каб", "каб.", "без кабинета"
            )
        ) {
            return true
        }
        return trimmed.none { it.isLetterOrDigit() }
    }

    /**
     * Возвращает реальный кабинет из «Моей школы», если он указан,
     * иначе подбирает кабинет по названию предмета.
     */
    fun resolveRoom(rawRoom: String?, subject: String): String {
        val trimmed = rawRoom?.trim().orEmpty()
        if (!isPlaceholderRoom(trimmed)) {
            return trimmed
        }
        return defaultRoomForSubject(subject)
    }

    /**
     * Подбирает номер кабинета по названию урока,
     * если «Моя школа» не прислала кабинет или прислала заглушку вроде «-».
     */
    fun defaultRoomForSubject(subject: String): String {
        val norm = subject.trim().lowercase()
            .replace('ё', 'е')
            .replace('—', '-')
            .replace('–', '-')
        if (norm.isEmpty()) return ""

        // Сначала ищем точное совпадение в справочнике предметов
        for (lessons in schedule.values) {
            for (lesson in lessons) {
                val baseNorm = lesson.title.trim().lowercase()
                    .replace('ё', 'е')
                    .replace('—', '-')
                    .replace('–', '-')
                if (baseNorm == norm && lesson.room.isNotBlank()) {
                    return lesson.room
                }
            }
        }

        // Затем сопоставляем с полными названиями ФГОС / группами из «Моей школы»
        return when {
            norm.contains("разговор") && norm.contains("важн") -> "116"
            norm.contains("горизонт") || norm.contains("профмин") -> "116"
            norm.startsWith("алгебр") || norm.startsWith("геометр") ||
                norm.contains("вероятност") || norm.startsWith("математик") ||
                norm.contains("вопросы матем") -> "302"
            norm.startsWith("русск") || norm.startsWith("литератур") -> "206"
            norm.startsWith("биолог") -> "316"
            norm.startsWith("физик") && !norm.startsWith("физическ") -> "218"
            norm.startsWith("истор") || norm.contains("проектн") || norm == "опиид" -> "313"
            norm.startsWith("информатик") -> "217"
            norm.startsWith("географ") -> "311"
            norm.contains("английск") || norm.startsWith("иностранный язык") -> "110"
            norm.startsWith("физкульт") || norm.startsWith("физическ") -> "209"
            norm.startsWith("хими") -> "318"
            norm.startsWith("труд") || norm.startsWith("технолог") -> "308 / 116"
            norm == "обзр" || norm == "обж" || norm.startsWith("основы безопасности") -> "315"
            norm.startsWith("музык") -> "115"
            else -> ""
        }
    }

    /**
     * Переставляет урок с позиции [fromIndex] на позицию [toIndex],
     * сохраняя расписание звонков (временные слоты start/end остаются на своих позициях).
     */
    fun moveLessonPreservingTimeSlots(
        lessons: List<Lesson>,
        fromIndex: Int,
        toIndex: Int
    ): List<Lesson> {
        if (lessons.size < 2) return lessons
        if (fromIndex !in lessons.indices || toIndex !in lessons.indices || fromIndex == toIndex) {
            return lessons
        }
        val sorted = lessons.sortedBy { it.start }
        val baseNum = sorted.first().number.coerceAtLeast(1)
        val timeSlots = sorted.map { it.start to it.end }
        val reordered = sorted.toMutableList()
        val moved = reordered.removeAt(fromIndex)
        reordered.add(toIndex, moved)

        return reordered.mapIndexed { idx, lesson ->
            val (slotStart, slotEnd) = timeSlots[idx]
            val num = baseNum + idx
            lesson.copy(
                number = num,
                start = slotStart,
                end = slotEnd,
                tag = "Урок $num"
            )
        }
    }

    /**
     * Сдвигает ВСЕ уроки дня на один временной слот вперёд («ко второму уроку»):
     * первый предмет НЕ удаляется, а переходит на время второго урока, второй — на время третьего и т.д.,
     * а последний урок получает следующий слот звонков после прежнего последнего урока.
     */
    fun shiftLessonsToNextSlot(lessons: List<Lesson>): List<Lesson> {
        if (lessons.isEmpty()) return lessons
        val sorted = lessons.sortedBy { it.start }
        val last = sorted.last()
        val lastDurationMin = Duration.between(last.start, last.end).toMinutes().coerceIn(20L, 60L)
        val lastBreakMin = if (sorted.size >= 2) {
            val prev = sorted[sorted.size - 2]
            Duration.between(prev.end, last.start).toMinutes().coerceIn(5L, 20L)
        } else {
            10L
        }
        val extraStart = safeAddMinutes(last.end, lastBreakMin)
        val extraEnd = safeAddMinutes(extraStart, lastDurationMin)
        if (!extraEnd.isAfter(extraStart)) {
            return sorted
        }
        val extraSlot = extraStart to extraEnd

        return sorted.mapIndexed { idx, lesson ->
            val (nextStart, nextEnd) = if (idx + 1 < sorted.size) {
                sorted[idx + 1].start to sorted[idx + 1].end
            } else {
                extraSlot
            }
            val nextNum = lesson.number.coerceAtLeast(1) + 1
            lesson.copy(
                number = nextNum,
                start = nextStart,
                end = nextEnd,
                tag = "Урок $nextNum"
            )
        }
    }

    private fun safeAddMinutes(time: LocalTime, minutes: Long): LocalTime {
        val totalMin = (time.hour * 60L + time.minute + minutes).coerceAtMost(23L * 60L + 59L)
        return LocalTime.of((totalMin / 60L).toInt(), (totalMin % 60L).toInt())
    }

    fun getCurrentState(
        now: LocalDateTime = LocalDateTime.now(),
        lessonsForDate: (LocalDate) -> List<Lesson> = { baseLessonsFor(it.dayOfWeek) },
        emptyTitle: String = "Свободно",
        emptyMetaHighlight: String = "Моя школа",
        emptyNextSummary: String = "Нет уроков"
    ): WidgetUiState {
        val today = now.toLocalDate()
        val currentTime = now.toLocalTime()
        val todayLessons = lessonsForDate(today).sortedBy { it.start }
        val dayName = fullDayName(now.dayOfWeek)

        val currentIndex = todayLessons.indexOfFirst {
            !currentTime.isBefore(it.start) && currentTime.isBefore(it.end)
        }
        val currentLesson = if (currentIndex >= 0) todayLessons[currentIndex] else null
        val nextIndex = todayLessons.indexOfFirst { currentTime.isBefore(it.start) }
        val nextToday = if (nextIndex >= 0) todayLessons[nextIndex] else null

        if (currentLesson != null) {
            val startDt = LocalDateTime.of(today, currentLesson.start)
            val endDt = LocalDateTime.of(today, currentLesson.end)
            val totalMillis = Duration.between(now, endDt).toMillis().coerceAtLeast(1L)
            val totalSeconds = ((totalMillis + 999L) / 1000L).coerceAtLeast(1L)
            val secondsMode = if (totalMillis <= 60_000L) totalSeconds else null
            val millisMode = if (totalMillis <= 60_000L) totalMillis else null
            val remainingMin = ((totalSeconds + 59) / 60).coerceAtLeast(1)
            val progress = computeProgressPercent(now, startDt, endDt)

            val nextSummary = if (nextToday != null) {
                formatLessonSummary(nextToday)
            } else {
                "Конец в ${currentLesson.end.format(timeFmt)}"
            }
            val nextLabel = if (nextToday != null) "Далее:" else "Финал:"

            return WidgetUiState(
                dayTitle = dayName,
                metaPrefix = formatWidgetRoomPrefix(currentLesson.room),
                metaHighlight = currentLesson.tag,
                mainTitle = currentLesson.widgetTitle,
                ringText = if (secondsMode != null) "${secondsMode}с" else remainingMin.toString(),
                ringProgress = progress,
                nextLabel = nextLabel,
                nextSummary = nextSummary,
                isActive = true,
                secondsRemaining = secondsMode,
                remainingMillis = millisMode
            )
        }

        if (nextToday != null) {
            val targetDt = LocalDateTime.of(today, nextToday.start)
            val totalMillis = Duration.between(now, targetDt).toMillis().coerceAtLeast(1L)
            val totalSeconds = ((totalMillis + 999L) / 1000L).coerceAtLeast(1L)
            val secondsMode = if (totalMillis <= 60_000L) totalSeconds else null
            val millisMode = if (totalMillis <= 60_000L) totalMillis else null
            val minutesLeft = ((totalSeconds + 59) / 60).coerceAtLeast(1)
            val isBeforeSchool = nextIndex == 0

            val ringText: String
            val ringProgress: Int
            if (secondsMode != null) {
                ringText = "${secondsMode}с"
                ringProgress = if (isBeforeSchool) {
                    (((60L - secondsMode) * 100L) / 60L).toInt()
                } else {
                    val prevLesson = todayLessons[nextIndex - 1]
                    computeProgressPercent(now, LocalDateTime.of(today, prevLesson.end), targetDt)
                }
            } else if (isBeforeSchool && minutesLeft >= 60L) {
                ringText = formatHoursMinutesRing(minutesLeft)
                ringProgress = 0
            } else if (isBeforeSchool) {
                ringText = minutesLeft.toString()
                ringProgress = (((60L - minutesLeft.coerceAtMost(60L)) * 100L) / 60L).toInt()
            } else {
                val prevLesson = todayLessons[nextIndex - 1]
                ringText = if (minutesLeft >= 60L) {
                    formatHoursMinutesRing(minutesLeft)
                } else {
                    minutesLeft.toString()
                }
                ringProgress = computeProgressPercent(now, LocalDateTime.of(today, prevLesson.end), targetDt)
            }

            return WidgetUiState(
                dayTitle = dayName,
                metaPrefix = if (isBeforeSchool) "начало в " else "перемена · ",
                metaHighlight = if (isBeforeSchool) nextToday.start.format(timeFmt) else nextToday.tag,
                mainTitle = if (isBeforeSchool) "До уроков" else "Перемена",
                ringText = ringText,
                ringProgress = ringProgress,
                nextLabel = "Далее:",
                nextSummary = formatLessonSummary(nextToday),
                isActive = true,
                secondsRemaining = secondsMode,
                remainingMillis = millisMode,
                needsMinuteTicks = !isBeforeSchool || minutesLeft < 5L * 60L
            )
        }

        val nextDay = findNextSchoolDayLessons(today, lessonsForDate)
        if (nextDay != null) {
            val (nextDate, lessons) = nextDay
            val daysAhead = ChronoUnit.DAYS.between(today, nextDate)
            val firstLesson = lessons.first()
            val targetDt = LocalDateTime.of(nextDate, firstLesson.start)
            val totalMinutes = ((Duration.between(now, targetDt).seconds.coerceAtLeast(0) + 59) / 60).coerceAtLeast(1)
            val hours = totalMinutes / 60
            val ringText = when {
                hours >= 48 -> "${hours / 24}д"
                hours >= 1 -> formatHoursMinutesRing(totalMinutes)
                else -> "${totalMinutes}м"
            }
            val nextDayShort = shortDayName(nextDate.dayOfWeek)
            val whenText = if (daysAhead == 1L) "завтра" else nextDayShort.lowercase()

            return WidgetUiState(
                dayTitle = dayName,
                metaPrefix = "$whenText в ",
                metaHighlight = firstLesson.start.format(timeFmt),
                mainTitle = if (todayLessons.isNotEmpty() && daysAhead == 1L) "Уроки всё" else "Выходные",
                ringText = ringText,
                ringProgress = 0,
                nextLabel = "Далее ($nextDayShort):",
                nextSummary = formatLessonSummary(firstLesson),
                isActive = false,
                secondsRemaining = null,
                needsMinuteTicks = totalMinutes < 5L * 60L
            )
        }

        return WidgetUiState(
            dayTitle = dayName,
            metaPrefix = "",
            metaHighlight = emptyMetaHighlight,
            mainTitle = emptyTitle,
            ringText = "—",
            ringProgress = 0,
            nextLabel = "Далее:",
            nextSummary = emptyNextSummary,
            isActive = false
        )
    }

    internal fun formatHoursMinutesRing(totalMinutes: Long): String {
        val safe = totalMinutes.coerceAtLeast(1L)
        val hours = safe / 60L
        val mins = safe % 60L
        return when {
            hours <= 0L -> "${mins}м"
            hours >= 5L || mins == 0L -> "${hours}ч"
            else -> "${hours}ч\n${mins}м"
        }
    }

    internal fun formatWidgetRoomPrefix(room: String): String {
        val trimmed = room.trim()
        if (trimmed.isEmpty()) return ""
        return if (trimmed.contains("дистанц", ignoreCase = true)) {
            "$trimmed · "
        } else {
            "каб. $trimmed · "
        }
    }

    private fun formatLessonSummary(lesson: Lesson): String =
        if (lesson.room.isNotBlank()) "${lesson.shortTitle} (${lesson.room})" else lesson.shortTitle

    private fun findNextSchoolDayLessons(
        fromDate: LocalDate,
        lessonsForDate: (LocalDate) -> List<Lesson>
    ): Pair<LocalDate, List<Lesson>>? {
        for (daysAhead in 1L..14L) {
            val nextDate = fromDate.plusDays(daysAhead)
            val lessons = lessonsForDate(nextDate).sortedBy { it.start }
            if (lessons.isNotEmpty()) return nextDate to lessons
        }
        return null
    }

    private fun computeProgressPercent(
        now: LocalDateTime,
        start: LocalDateTime,
        end: LocalDateTime
    ): Int {
        val total = Duration.between(start, end).seconds.coerceAtLeast(1)
        val elapsed = Duration.between(start, now).seconds.coerceIn(0, total)
        return ((elapsed * 100) / total).toInt().coerceIn(0, 100)
    }

    fun shortDayName(day: DayOfWeek): String = when (day) {
        DayOfWeek.MONDAY -> "Пн"
        DayOfWeek.TUESDAY -> "Вт"
        DayOfWeek.WEDNESDAY -> "Ср"
        DayOfWeek.THURSDAY -> "Чт"
        DayOfWeek.FRIDAY -> "Пт"
        DayOfWeek.SATURDAY -> "Сб"
        DayOfWeek.SUNDAY -> "Вс"
    }

    fun fullDayName(day: DayOfWeek): String = when (day) {
        DayOfWeek.MONDAY -> "Понедельник"
        DayOfWeek.TUESDAY -> "Вторник"
        DayOfWeek.WEDNESDAY -> "Среда"
        DayOfWeek.THURSDAY -> "Четверг"
        DayOfWeek.FRIDAY -> "Пятница"
        DayOfWeek.SATURDAY -> "Суббота"
        DayOfWeek.SUNDAY -> "Воскресенье"
    }

    fun shortDateRu(date: LocalDate): String {
        val month = when (date.monthValue) {
            1 -> "янв"
            2 -> "фев"
            3 -> "мар"
            4 -> "апр"
            5 -> "мая"
            6 -> "июн"
            7 -> "июл"
            8 -> "авг"
            9 -> "сен"
            10 -> "окт"
            11 -> "ноя"
            else -> "дек"
        }
        return "${date.dayOfMonth} $month"
    }
}
