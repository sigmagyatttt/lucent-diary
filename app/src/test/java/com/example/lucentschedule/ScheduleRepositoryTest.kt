package com.example.lucentschedule

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

class ScheduleRepositoryTest {

    @Test
    fun mondayActiveLesson5_isPhysics218() {
        val state = ScheduleRepository.getCurrentState(LocalDateTime.of(2026, 11, 30, 17, 18))
        assertEquals("Понедельник", state.dayTitle)
        assertEquals("каб. 218 · ", state.metaPrefix)
        assertEquals("Урок 5", state.metaHighlight)
        assertEquals("Физика", state.mainTitle)
        assertEquals("12", state.ringText)
        assertEquals(65, state.ringProgress)
        assertEquals("Далее:", state.nextLabel)
        assertEquals("История (313)", state.nextSummary)
        assertTrue(state.isActive)
        assertNull(state.secondsRemaining)
    }

    @Test
    fun mondayLast45SecondsOfLesson_switchesToSecondsMode() {
        val state = ScheduleRepository.getCurrentState(LocalDateTime.of(2026, 11, 30, 17, 29, 15))
        assertEquals("Физика", state.mainTitle)
        assertEquals("45с", state.ringText)
        assertEquals(45L, state.secondsRemaining)
        assertTrue(state.isActive)
    }

    @Test
    fun mondayBreakAfterHistory1818_showsSecondsModeInLastMinute() {
        val state = ScheduleRepository.getCurrentState(LocalDateTime.of(2026, 11, 30, 18, 19, 15))
        assertEquals("Перемена", state.mainTitle)
        assertEquals("45с", state.ringText)
        assertEquals(45L, state.secondsRemaining)
        assertEquals("Информ. (217)", state.nextSummary)
    }

    @Test
    fun wednesdayLesson4_isEnglish110() {
        val state = ScheduleRepository.getCurrentState(LocalDateTime.of(2026, 12, 2, 16, 30))
        assertEquals("Среда", state.dayTitle)
        assertEquals("Урок 4", state.metaHighlight)
        assertEquals("Английский язык", state.mainTitle)
        assertEquals("25", state.ringText)
        assertEquals("Рус. яз. (206)", state.nextSummary)
    }

    @Test
    fun thursdayLesson4_isPE209() {
        val state = ScheduleRepository.getCurrentState(LocalDateTime.of(2026, 12, 3, 16, 0))
        assertEquals("Четверг", state.dayTitle)
        assertEquals("Перемена", state.mainTitle)
        assertEquals("5", state.ringText)
        assertEquals(50, state.ringProgress)
        assertEquals("Физ-ра (209)", state.nextSummary)
    }

    @Test
    fun tuesdayLastLessonActive_showsRemainingAndEnd() {
        val state = ScheduleRepository.getCurrentState(LocalDateTime.of(2026, 12, 1, 18, 45))
        assertEquals("Вторник", state.dayTitle)
        assertEquals("Урок 7", state.metaHighlight)
        assertEquals("Английский язык", state.mainTitle)
        assertEquals("15", state.ringText)
        assertEquals(57, state.ringProgress)
        assertEquals("Финал:", state.nextLabel)
        assertEquals("Конец в 19:00", state.nextSummary)
        assertTrue(state.isActive)
    }

    @Test
    fun tuesdayAfterSchool_showsHoursAndNextDayFirstLesson() {
        val state = ScheduleRepository.getCurrentState(LocalDateTime.of(2026, 12, 1, 20, 45))
        assertEquals("Вторник", state.dayTitle)
        assertEquals("завтра в ", state.metaPrefix)
        assertEquals("13:45", state.metaHighlight)
        assertEquals("Уроки всё", state.mainTitle)
        assertEquals("17ч", state.ringText)
        assertEquals(0, state.ringProgress)
        assertEquals("Далее (Ср):", state.nextLabel)
        assertEquals("Алгебра (302)", state.nextSummary)
        assertFalse(state.isActive)
        assertNull(state.secondsRemaining)
    }

    @Test
    fun saturdayWeekend_showsDaysInRing() {
        val state = ScheduleRepository.getCurrentState(LocalDateTime.of(2026, 12, 5, 14, 0))
        assertEquals("Суббота", state.dayTitle)
        assertEquals("Выходные", state.mainTitle)
        assertEquals("2д", state.ringText)
        assertEquals(0, state.ringProgress)
        assertEquals("Далее (Пн):", state.nextLabel)
        assertEquals("РоВ (116)", state.nextSummary)
        assertFalse(state.isActive)
    }

    @Test
    fun razgovoryOVazhnom_rendersAsRoVOnlyOnWidgetWhileKeepingFullAppTitle() {
        val variants = listOf(
            "Разговор о важном",
            "Разговоры о важном",
            "Внеурочное занятие: Разговоры о важном"
        )
        val monday = LocalDate.of(2026, 12, 7)

        for (rawTitle in variants) {
            val lesson = Lesson(1, rawTitle, "116", LocalTime.of(14, 0), LocalTime.of(14, 30))
            // В приложении отображается полное исходное название без изменений
            assertEquals(rawTitle, lesson.title)

            val resolver: (LocalDate) -> List<Lesson> = { date ->
                if (date == monday) listOf(lesson) else emptyList()
            }

            // Во время урока на виджете выводится «РоВ»
            val activeState = ScheduleRepository.getCurrentState(
                LocalDateTime.of(monday, LocalTime.of(14, 12)),
                resolver
            )
            assertEquals("РоВ", activeState.mainTitle)

            // Перед уроком в блоке «Далее:» на виджете также выводится «РоВ (116)»
            val beforeState = ScheduleRepository.getCurrentState(
                LocalDateTime.of(monday, LocalTime.of(13, 45)),
                resolver
            )
            assertEquals("РоВ (116)", beforeState.nextSummary)
        }
    }

    @Test
    fun temporaryDateOverride_appliesOnlyToThatDateAndResetsNextWeek() {
        val overriddenMonday = LocalDate.of(2026, 12, 7)
        val nextWeekMonday = LocalDate.of(2026, 12, 14)

        val customMonday = ScheduleRepository.baseLessonsFor(DayOfWeek.MONDAY).map {
            if (it.number == 5) it.copy(title = "Химия", room = "318") else it
        }
        val overrides = mapOf(overriddenMonday to customMonday)
        val resolver: (LocalDate) -> List<Lesson> = { date ->
            overrides[date] ?: ScheduleRepository.baseLessonsFor(date.dayOfWeek)
        }

        val stateThisWeek = ScheduleRepository.getCurrentState(
            LocalDateTime.of(overriddenMonday, LocalTime.of(17, 10)),
            resolver
        )
        assertEquals("Химия", stateThisWeek.mainTitle)
        assertEquals("каб. 318 · ", stateThisWeek.metaPrefix)

        val stateNextWeek = ScheduleRepository.getCurrentState(
            LocalDateTime.of(nextWeekMonday, LocalTime.of(17, 10)),
            resolver
        )
        assertEquals("Физика", stateNextWeek.mainTitle)
        assertEquals("каб. 218 · ", stateNextWeek.metaPrefix)
    }

    @Test
    fun temporaryEmptyOverride_skipsCancelledDayToNextSchoolDay() {
        val cancelledMonday = LocalDate.of(2026, 12, 7)
        val overrides = mapOf(cancelledMonday to emptyList<Lesson>())
        val resolver: (LocalDate) -> List<Lesson> = { date ->
            overrides[date] ?: ScheduleRepository.baseLessonsFor(date.dayOfWeek)
        }

        val state = ScheduleRepository.getCurrentState(
            LocalDateTime.of(cancelledMonday, LocalTime.of(15, 0)),
            resolver
        )
        assertFalse(state.isActive)
        assertEquals("Далее (Вт):", state.nextLabel)
        assertEquals("Рус. яз. (206)", state.nextSummary)
    }

    @Test
    fun overrideCodec_roundTripsAndNormalizesLessons() {
        val rawLessons = listOf(
            Lesson(9, "История", "313", LocalTime.of(17, 40), LocalTime.of(18, 15)),
            Lesson(3, "Алгебра\t(замена)", "302", LocalTime.of(14, 40), LocalTime.of(15, 15))
        )
        val normalized = ScheduleOverridesStore.normalizeLessons(rawLessons)
        assertEquals(listOf(1, 2), normalized.map { it.number })
        assertEquals(listOf("Урок 1", "Урок 2"), normalized.map { it.tag })

        val encoded = ScheduleOverridesStore.encodeLessons(normalized)
        val decoded = ScheduleOverridesStore.decodeLessons(encoded)
        assertEquals(normalized, decoded)

        val emptyDecoded = ScheduleOverridesStore.decodeLessons(
            ScheduleOverridesStore.encodeLessons(emptyList())
        )
        assertEquals(emptyList<Lesson>(), emptyDecoded)
    }

    @Test
    fun parseTimeOrNull_acceptsValidTimesAndRejectsInvalidInputs() {
        val valid = listOf(
            "08:05" to LocalTime.of(8, 5),
            "14.30" to LocalTime.of(14, 30),
            " 23:59 " to LocalTime.of(23, 59),
            "0:00" to LocalTime.of(0, 0)
        )
        for ((input, expected) in valid) {
            assertEquals(expected, LucentSheets.parseTimeOrNull(input))
        }

        val invalid = listOf("", "24:00", "14:60", "-1:10", "14:30:00", "abc")
        for (bad in invalid) {
            assertNull(LucentSheets.parseTimeOrNull(bad))
        }
    }

    @Test
    fun subSecondLastMinute_preservesExactMillisWithoutEarlyDrift() {
        // 17:29:50.900 -> 9_100 ms until 17:30:00.000
        val state = ScheduleRepository.getCurrentState(LocalDateTime.of(2026, 11, 30, 17, 29, 50, 900_000_000))
        assertEquals(9_100L, state.remainingMillis)
        assertEquals(10L, state.secondsRemaining)
        assertEquals("10с", state.ringText)
    }

    @Test
    fun decodeLessons_ignoresMalformedInvertedRange() {
        val malformed = "1\t16:00\t15:00\t302\tАлгебра\n2\t16:10\t16:45\t316\tБиология"
        val decoded = ScheduleOverridesStore.decodeLessons(malformed)
        assertEquals(listOf("Биология"), decoded?.map { it.title })
    }

    @Test
    fun moveLessonPreservingTimeSlots_swapsSubjectsAndKeepsBellTimes() {
        val monday = ScheduleRepository.baseLessonsFor(DayOfWeek.MONDAY)
        // Перетаскиваем 5-й урок (Физика, каб. 218, 16:55-17:30) на 2-е место (14:40-15:15)
        val reordered = ScheduleRepository.moveLessonPreservingTimeSlots(monday, fromIndex = 4, toIndex = 1)

        assertEquals(monday.size, reordered.size)
        // Временные слоты всех уроков остались в исходном порядке звонков
        assertEquals(monday.map { it.start to it.end }, reordered.map { it.start to it.end })
        // На 2-м месте теперь Физика (218) со временем 14:40-15:15 и тегом Урок 2
        assertEquals("Физика", reordered[1].title)
        assertEquals("218", reordered[1].room)
        assertEquals(LocalTime.of(14, 40), reordered[1].start)
        assertEquals(LocalTime.of(15, 15), reordered[1].end)
        assertEquals("Урок 2", reordered[1].tag)
        // Прежний 2-й урок (Алгебра) сдвинулся на 3-е место со временем 15:25-16:00
        assertEquals("Алгебра", reordered[2].title)
        assertEquals(LocalTime.of(15, 25), reordered[2].start)
        assertEquals("Урок 3", reordered[2].tag)
    }

    @Test
    fun resolveRoom_replacesDashPlaceholdersWithSubjectRoomsAndKeepsExplicitRooms() {
        val screenshotCases = listOf(
            Triple("-", "Разговор о важном", "116"),
            Triple("-", "Алгебра и начала математического анализа", "302"),
            Triple("-", "Литература", "206"),
            Triple("-", "Биология 5-9", "316"),
            Triple("-", "Физика 7-9", "218"),
            Triple("-", "История 5-9", "313"),
            Triple("-", "Информатика 7 гр", "217"),
            Triple("—", "Физическая культура", "209"),
            Triple("н/д", "Иностранный язык (английский)", "110"),
            Triple("0", "Основы безопасности и защиты Родины", "315"),
            Triple("", "Технология", "308 / 116"),
            Triple("", "Теория вероятностей и статистика", "302"),
            Triple("405", "Физика 7-9", "405"),
            Triple("-", "Астрономия", "")
        )
        for ((rawRoom, subject, expected) in screenshotCases) {
            assertEquals("subject=$subject raw=$rawRoom", expected, ScheduleRepository.resolveRoom(rawRoom, subject))
        }
    }

    @Test
    fun shiftLessonsToNextSlot_movesAllLessonsForwardWithoutDeletingFirst() {
        val friday = ScheduleRepository.baseLessonsFor(DayOfWeek.FRIDAY)
        val shifted = ScheduleRepository.shiftLessonsToNextSlot(friday)

        // Ни один предмет не удалён — количество уроков сохранилось
        assertEquals(friday.size, shifted.size)
        // Первый предмет (ОБЗР) перешёл на время прежнего 2-го урока (14:35-15:15) и стал «Урок 2»
        assertEquals("ОБЗР", shifted[0].title)
        assertEquals(2, shifted[0].number)
        assertEquals("Урок 2", shifted[0].tag)
        assertEquals(LocalTime.of(14, 35), shifted[0].start)
        assertEquals(LocalTime.of(15, 15), shifted[0].end)

        // Прежний 2-й (Алгебра) перешёл на время прежнего 3-го (15:25-16:05) и стал «Урок 3»
        assertEquals("Алгебра", shifted[1].title)
        assertEquals(3, shifted[1].number)
        assertEquals(LocalTime.of(15, 25), shifted[1].start)
        assertEquals(LocalTime.of(16, 5), shifted[1].end)

        // Последний предмет (Английский язык) получил слот после 19:00 (+5 мин перемена, 35 мин урок)
        val last = shifted.last()
        assertEquals("Английский язык", last.title)
        assertEquals(8, last.number)
        assertEquals("Урок 8", last.tag)
        assertEquals(LocalTime.of(19, 5), last.start)
        assertEquals(LocalTime.of(19, 40), last.end)

        // При сохранении с preserveLessonNumbers=true нумерация Урок 2..8 сохраняется
        val normalized = ScheduleOverridesStore.normalizeLessons(shifted, preserveLessonNumbers = true)
        assertEquals(listOf(2, 3, 4, 5, 6, 7, 8), normalized.map { it.number })
    }

    @Test
    fun gradeCalculator_computesWeightedProjectionNeededMarksAndBuffer() {
        val existing = listOf(
            com.example.lucentschedule.myschool.MarkEntry("Алгебра", "4", 1, "2026-11-10", "", "", false, "II четверть"),
            com.example.lucentschedule.myschool.MarkEntry("Алгебра", "3", 1, "2026-11-20", "", "", false, "II четверть")
        )
        // Базовый средний: (4 + 3) / 2 = 3.50
        val base = GradeCalculator.evaluate(existing, emptyList())
        assertEquals(3.50, base.baseAverage, 1e-6)
        assertEquals(3.50, base.projectedAverage, 1e-6)

        // Сколько пятёрок (×1) нужно до 4.50? (7 + 5n) / (2 + n) >= 4.5 -> 0.5n >= 2.0 -> n = 4
        assertEquals(4, GradeCalculator.marksNeededToReach(base.totalWeightedSum, base.totalWeight, 4.50, 5, 1))
        // С весом ×2: (7 + 10n) / (2 + 2n) >= 4.5 -> n = 2
        assertEquals(2, GradeCalculator.marksNeededToReach(base.totalWeightedSum, base.totalWeight, 4.50, 5, 2))

        // После добавления двух пятёрок ×2: (7 + 20) / 6 = 4.50 -> цель 4.50 достигнута!
        val withTwoFivesX2 = GradeCalculator.evaluate(
            existing,
            listOf(
                GradeCalculator.SimulatedMark(5, 2),
                GradeCalculator.SimulatedMark(5, 2)
            )
        )
        assertEquals(4.50, withTwoFivesX2.projectedAverage, 1e-6)
        assertEquals(1.00, withTwoFivesX2.delta, 1e-6)
        assertEquals(0, GradeCalculator.marksNeededToReach(withTwoFivesX2.totalWeightedSum, withTwoFivesX2.totalWeight, 4.50, 5, 1))
        assertEquals(0, GradeCalculator.safeBufferCount(withTwoFivesX2.totalWeightedSum, withTwoFivesX2.totalWeight, 4.50, 4, 1))

        // При среднем 5.00 из трёх пятёрок до порога 4.50 можно получить до трёх четвёрок (×1): (15 + 12)/6 = 4.50
        assertEquals(3, GradeCalculator.safeBufferCount(15.0, 3, 4.50, 4, 1))

        val rec = GradeCalculator.formatGoalRecommendation(base, targetGrade = 5, thresholdOffset = 0.50)
        assertTrue(rec.contains("4 пятёрки"))
        assertTrue(rec.contains("2 пятёрки"))
    }

    @Test
    fun appUpdater_comparesSemverRcAndValidatesReleaseJsonAndDownloadUrls() {
        assertTrue(AppUpdater.isRemoteNewer("1.0.0-rc7", "v1.0.0-rc8"))
        assertTrue(AppUpdater.isRemoteNewer("1.0.0-rc9", "v1.0.0-rc10"))
        assertTrue(AppUpdater.isRemoteNewer("1.0.0-rc7", "v1.0.0"))
        assertTrue(AppUpdater.isRemoteNewer("1.0.0", "v1.0.1"))
        assertFalse(AppUpdater.isRemoteNewer("1.0.0-rc7", "v1.0.0-rc7"))
        assertFalse(AppUpdater.isRemoteNewer("1.0.0-rc7", "v1.0.0-rc6"))
        assertFalse(AppUpdater.isRemoteNewer("1.0.0", "v1.0.0-rc9"))

        assertTrue(AppUpdater.isAllowedDownloadUrl("https://github.com/sigmagyatttt/lucent-diary/releases/download/v1.0.0-rc8/app-release.apk"))
        assertTrue(AppUpdater.isAllowedDownloadUrl("https://objects.githubusercontent.com/github-production-release-asset/app-release.apk"))
        assertFalse(AppUpdater.isAllowedDownloadUrl("http://github.com/sigmagyatttt/lucent-diary/releases/download/v1.0.0-rc8/app-release.apk"))
        assertFalse(AppUpdater.isAllowedDownloadUrl("https://evil.example.com/app-release.apk"))

        val releases = org.json.JSONArray()
            .put(
                org.json.JSONObject()
                    .put("tag_name", "v1.0.0-rc9")
                    .put("draft", true)
                    .put(
                        "assets",
                        org.json.JSONArray().put(
                            org.json.JSONObject()
                                .put("name", "app-release.apk")
                                .put("browser_download_url", "https://github.com/sigmagyatttt/lucent-diary/releases/download/v1.0.0-rc9/app-release.apk")
                        )
                    )
            )
            .put(
                org.json.JSONObject()
                    .put("tag_name", "v1.0.0-rc8")
                    .put("name", "Lucent Дневник v1.0.0-rc8")
                    .put("body", "• Автообновления")
                    .put("html_url", "https://github.com/sigmagyatttt/lucent-diary/releases/tag/v1.0.0-rc8")
                    .put("draft", false)
                    .put("prerelease", true)
                    .put(
                        "assets",
                        org.json.JSONArray()
                            .put(
                                org.json.JSONObject()
                                    .put("name", "app-debug.apk")
                                    .put("size", 6000000L)
                                    .put("browser_download_url", "https://github.com/sigmagyatttt/lucent-diary/releases/download/v1.0.0-rc8/app-debug.apk")
                            )
                            .put(
                                org.json.JSONObject()
                                    .put("name", "app-release.apk")
                                    .put("size", 2700000L)
                                    .put("browser_download_url", "https://github.com/sigmagyatttt/lucent-diary/releases/download/v1.0.0-rc8/app-release.apk")
                            )
                    )
            )
            .put(
                org.json.JSONObject()
                    .put("tag_name", "v1.0.0-rc7")
                    .put("draft", false)
                    .put(
                        "assets",
                        org.json.JSONArray().put(
                            org.json.JSONObject()
                                .put("name", "app-release.apk")
                                .put("size", 2600000L)
                                .put("browser_download_url", "https://github.com/sigmagyatttt/lucent-diary/releases/download/v1.0.0-rc7/app-release.apk")
                        )
                    )
            )

        val best = AppUpdater.pickBestReleaseFromJson(releases)
        assertEquals("v1.0.0-rc8", best?.tagName)
        assertTrue(best?.apkUrl?.endsWith("app-release.apk") == true)
        assertEquals(2700000L, best?.apkSizeBytes)
    }

    @Test
    fun formatWidgetRoomPrefix_omitsKabPrefixForDistantLessons() {
        assertEquals("каб. 302 · ", ScheduleRepository.formatWidgetRoomPrefix("302"))
        assertEquals("дистанционно · ", ScheduleRepository.formatWidgetRoomPrefix("дистанционно"))
        assertEquals("308 / 116 · дистанционно · ", ScheduleRepository.formatWidgetRoomPrefix("308 / 116 · дистанционно"))
        assertEquals("", ScheduleRepository.formatWidgetRoomPrefix("  "))
    }

    @Test
    fun shiftLessonsToNextSlot_doesNotCollapseWhenAlreadyAtEndOfDay() {
        val lateLessons = listOf(
            Lesson(1, "Физика", "218", LocalTime.of(23, 20), LocalTime.of(23, 55))
        )
        val shifted = ScheduleRepository.shiftLessonsToNextSlot(lateLessons)
        assertEquals(lateLessons, shifted)
    }

    @Test
    fun widgetCoordinator_computeNextTickMillis_usesHourlyCadenceWhenInactive() {
        val cal = java.util.Calendar.getInstance().apply {
            set(2026, java.util.Calendar.DECEMBER, 17, 22, 17, 30)
            set(java.util.Calendar.MILLISECOND, 0)
        }
        val nowMs = cal.timeInMillis

        // Неактивный режим (вечер/выходные): следующее пробуждение — ровно в 23:00 (+100 мс)
        val idleNext = ScheduleWidgetCoordinator.computeNextTickMillis(nowMs, remainingMillis = null, isActive = false)
        val idleDiffMin = (idleNext - nowMs) / 60_000L
        assertEquals(42L, idleDiffMin)

        // Активный режим (идёт урок): следующее пробуждение — ровно через ~30 сек (в 22:18)
        val activeNext = ScheduleWidgetCoordinator.computeNextTickMillis(nowMs, remainingMillis = null, isActive = true)
        assertTrue(activeNext - nowMs in 29_000L..31_000L)

        // Последняя минута урока: <= 10 сек
        val secNext = ScheduleWidgetCoordinator.computeNextTickMillis(nowMs, remainingMillis = 6_000L, isActive = true)
        assertTrue(secNext - nowMs in 6_000L..6_500L)
    }

    @Test
    fun pluralMarks_andCrLfEscape_behaveCorrectly() {
        assertEquals("0 оценок", com.example.lucentschedule.myschool.MySchoolFormatters.pluralMarks(0))
        assertEquals("1 оценка", com.example.lucentschedule.myschool.MySchoolFormatters.pluralMarks(1))
        assertEquals("2 оценки", com.example.lucentschedule.myschool.MySchoolFormatters.pluralMarks(2))
        assertEquals("4 оценки", com.example.lucentschedule.myschool.MySchoolFormatters.pluralMarks(4))
        assertEquals("5 оценок", com.example.lucentschedule.myschool.MySchoolFormatters.pluralMarks(5))
        assertEquals("11 оценок", com.example.lucentschedule.myschool.MySchoolFormatters.pluralMarks(11))
        assertEquals("14 оценок", com.example.lucentschedule.myschool.MySchoolFormatters.pluralMarks(14))
        assertEquals("21 оценка", com.example.lucentschedule.myschool.MySchoolFormatters.pluralMarks(21))
        assertEquals("22 оценки", com.example.lucentschedule.myschool.MySchoolFormatters.pluralMarks(22))

        val encoded = ScheduleOverridesStore.encodeLessons(
            listOf(Lesson(1, "Физика\r\n7-9", "218\r", LocalTime.of(14, 0), LocalTime.of(14, 40)))
        )
        assertFalse(encoded.contains("\r"))
        val decoded = ScheduleOverridesStore.decodeLessons(encoded)!!
        assertEquals("Физика\n7-9", decoded[0].title)
        assertEquals("218", decoded[0].room)
    }

    @Test
    fun widgetRing_showsHoursAndMinutesBeforeSchoolAndAfterSchool() {
        // 11:54 в четверг до 14:00 (2ч 06м = 126 мин)
        val beforeSchool = ScheduleRepository.getCurrentState(LocalDateTime.of(2026, 12, 3, 11, 54))
        assertEquals("До уроков", beforeSchool.mainTitle)
        assertEquals("2ч\n6м", beforeSchool.ringText)
        assertTrue(beforeSchool.isActive)
        assertTrue(beforeSchool.needsMinuteTicks)

        // Ровно 2 часа -> «2ч» без лишних «0м»
        val exactTwoHours = ScheduleRepository.getCurrentState(LocalDateTime.of(2026, 12, 3, 12, 0))
        assertEquals("2ч", exactTwoHours.ringText)
        assertTrue(exactTwoHours.needsMinuteTicks)

        // 4ч 59м (< 5ч) -> с минутами; 5ч 05м (>= 5ч) -> только часы и почасовой тик
        val underFive = ScheduleRepository.getCurrentState(LocalDateTime.of(2026, 12, 3, 9, 1))
        assertEquals("4ч\n59м", underFive.ringText)
        assertTrue(underFive.needsMinuteTicks)

        val overFive = ScheduleRepository.getCurrentState(LocalDateTime.of(2026, 12, 3, 8, 55))
        assertEquals("5ч", overFive.ringText)
        assertFalse(overFive.needsMinuteTicks)

        // После уроков: вторник 21:00 -> среда 13:45 (16ч 45м >= 5ч) -> только часы
        val evening = ScheduleRepository.getCurrentState(LocalDateTime.of(2026, 12, 1, 21, 0))
        assertEquals("Уроки всё", evening.mainTitle)
        assertEquals("16ч", evening.ringText)
        assertFalse(evening.isActive)
        assertFalse(evening.needsMinuteTicks)

        // Выходные (>= 48ч): «2д» и почасовое обновление для экономии заряда
        val weekend = ScheduleRepository.getCurrentState(LocalDateTime.of(2026, 12, 5, 14, 0))
        assertEquals("2д", weekend.ringText)
        assertFalse(weekend.needsMinuteTicks)
    }

    @Test
    fun normalizeLessons_preserveLessonNumbers_usesMinNumberWhenLaterLessonMovedEarlier() {
        val lessons = listOf(
            Lesson(2, "Алгебра", "302", LocalTime.of(14, 35), LocalTime.of(15, 15)),
            Lesson(3, "Физика", "218", LocalTime.of(15, 25), LocalTime.of(16, 5)),
            // Урок 8 перенесли на более раннее время 13:45 — база должна остаться 2, а не прыгнуть на 8
            Lesson(8, "История", "313", LocalTime.of(13, 45), LocalTime.of(14, 25))
        )
        val normalized = ScheduleOverridesStore.normalizeLessons(lessons, preserveLessonNumbers = true)
        assertEquals(listOf("История", "Алгебра", "Физика"), normalized.map { it.title })
        assertEquals(listOf(2, 3, 4), normalized.map { it.number })
    }

    @Test
    fun gradeCalculator_returnsNullWhenNeededMarksExceedCap() {
        // При очень большом объёме двоек достичь 4.9999 пятёрками потребует > 999 оценок
        val impossible = GradeCalculator.marksNeededToReach(
            currentWeightedSum = 2000.0,
            currentTotalWeight = 1000,
            targetAvg = 4.999,
            gradeValue = 5,
            markWeight = 1
        )
        assertNull(impossible)
    }
}
