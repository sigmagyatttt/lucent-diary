package com.example.lucentschedule

import com.example.lucentschedule.myschool.DisplayLesson
import com.example.lucentschedule.myschool.HomeworkItem
import com.example.lucentschedule.myschool.LessonMarkBadge
import com.example.lucentschedule.myschool.MaterialLink
import com.example.lucentschedule.myschool.MySchoolAutoSync
import com.example.lucentschedule.myschool.MySchoolBadAnswer
import com.example.lucentschedule.myschool.MySchoolEpguClient
import com.example.lucentschedule.myschool.MySchoolFormatters
import com.example.lucentschedule.myschool.MySchoolHttp
import com.example.lucentschedule.myschool.MySchoolHttpError
import com.example.lucentschedule.myschool.MySchoolMesClient
import com.example.lucentschedule.myschool.MySchoolRepo
import com.example.lucentschedule.myschool.SyncedLesson
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.time.LocalDate
import java.time.LocalTime

class MySchoolSyncTest {

    @Test
    fun epguWeekIntervalId_usesZeroPaddedWeekAndYear() {
        val d = LocalDate.of(2026, 1, 7)
        val id = MySchoolEpguClient.weekIntervalId(d)
        assertEquals(6, id.length)
        assertTrue(id.endsWith("2026"))
        assertTrue(id.startsWith("0"))
    }

    @Test
    fun epguParseSchedule_mergesHomeworkMarksDistantAndCancelled() {
        val dm = mapOf(
            "student_lessons" to JSONArray()
                .put(
                    JSONObject()
                        .put("lesson_id", "L1")
                        .put("start_datetime", "2026-12-07 14:40:00")
                        .put("end_datetime", "2026-12-07 15:15:00")
                        .put("subject_name", "Алгебра")
                        .put("room", "302")
                        .put("firstname", "Иван")
                        .put("patronymic", "Петрович")
                        .put("active", true)
                )
                .put(
                    JSONObject()
                        .put("lesson_id", "L2")
                        .put("start_datetime", "2026-12-07 15:25:00")
                        .put("end_datetime", "2026-12-07 16:00:00")
                        .put("subject_name", "Физика")
                        .put("room", "-")
                        .put("is_distant", true)
                        .put("active", false)
                ),
            "student_homeworks_materials" to JSONArray()
                .put(
                    JSONObject()
                        .put("ready_lesson_id", "L1")
                        .put("description", "№ 145, 146")
                ),
            "student_marks" to JSONArray()
                .put(
                    JSONObject()
                        .put("lesson_id", "L1")
                        .put("mark_value1", "5")
                        .put("weight", "2.0")
                )
        )

        val arr = MySchoolEpguClient.parseSchedule(
            dm,
            studentId = "S1",
            from = LocalDate.of(2026, 12, 7),
            to = LocalDate.of(2026, 12, 13)
        )
        assertEquals(2, arr.length())

        val first = arr.getJSONObject(0)
        assertEquals("Алгебра", first.getString("subject"))
        assertEquals("14:40", first.getString("start"))
        assertEquals("15:15", first.getString("end"))
        assertEquals("№ 145, 146", first.getString("hw"))
        assertEquals("Иван Петрович", first.getString("teacher"))
        assertFalse(first.getBoolean("cancelled"))
        assertEquals(1, first.getJSONArray("marks").length())
        assertEquals("5", first.getJSONArray("marks").getJSONObject(0).getString("value"))
        assertEquals(2, first.getJSONArray("marks").getJSONObject(0).getInt("weight"))

        val second = arr.getJSONObject(1)
        assertEquals("дистанционно", second.getString("room"))
        assertTrue(second.getBoolean("cancelled"))
    }

    @Test
    fun epguParseMarks_computesWeightedAverageAndHandlesStudentTestFallback() {
        val profile = JSONObject()
            .put("epguStudentId", "ST-42")
            .put(
                "periods",
                MySchoolEpguClient.normalizePeriods(
                    JSONArray().put(
                        JSONObject()
                            .put("period_id", "P2")
                            .put("period_num", "2")
                            .put("period_type_descrioption", "четверть")
                            .put("period_start_date", "2026-11-01")
                            .put("period_end_date", "2026-12-30")
                    )
                )
            )

        val dm = mapOf(
            "student_marks" to JSONArray()
                .put(
                    JSONObject()
                        .put("subject_name", "Информатика")
                        .put("period_id", "P2")
                        .put("mark_date", "2026-12-03")
                        .put("mark_value1", "5")
                        .put("weight", "2")
                        .put("work_name", "Контрольная")
                )
                .put(
                    JSONObject()
                        .put("subject_name", "Информатика")
                        .put("period_id", "P2")
                        .put("mark_date", "2026-12-05")
                        .put(
                            "students_test",
                            JSONArray().put(
                                JSONObject()
                                    .put("student_id", "ST-42")
                                    .put("mark_value1", "4")
                            )
                        )
                        .put("weight", "1")
                ),
            "student_pmarks" to JSONArray()
                .put(
                    JSONObject()
                        .put("subject_name", "Информатика")
                        .put("period_id", "P2")
                        .put("fact", "5")
                ),
            "student_ymarks" to JSONArray()
                .put(
                    JSONObject()
                        .put("subject_name", "Информатика")
                        .put("final_fact", "5")
                )
        )

        val res = MySchoolEpguClient.parseMarks(profile, dm, LocalDate.of(2026, 12, 6))
        assertEquals(1, res.length())
        val subj = res.getJSONObject(0)
        assertEquals("Информатика", subj.getString("subject"))
        assertEquals("2 четверть", subj.getString("period"))
        // (5*2 + 4*1) / 3 = 4.666... -> 4,67
        assertEquals("4,67", subj.getString("average"))
        assertEquals("5", subj.getString("periodMark"))
        assertEquals("5", subj.getString("yearMark"))
    }

    @Test
    fun epguParseHomeworkItem_extractsBothMaterialsAndAdditionalContent() {
        val raw = JSONObject()
            .put("subject_name", "История")
            .put("description", "Прочитать §12")
            .put("plan_ready_date", "2026-12-10T00:00:00")
            .put("create_datetime", "2026-12-06T12:00:00")
            .put("homeworks_id", "987654321")
            .put(
                "materials",
                JSONArray().put(JSONObject().put("name", "Презентация").put("link", "https://example.ru/a.pdf"))
            )
            .put(
                "additional_content",
                JSONArray().put(JSONObject().put("material_name", "Тест").put("material_url", "https://example.ru/test"))
            )

        val parsed = MySchoolEpguClient.parseHomeworkItem(raw)
        assertEquals("2026-12-10", parsed.getString("due"))
        assertEquals(987654321L, parsed.getLong("id"))
        assertEquals(2, parsed.getJSONArray("links").length())
    }

    @Test
    fun mesComputeRowLimit_sumsDigitsOfProfileAndStudent() {
        assertEquals("6", MySchoolMesClient.computeRowLimit(123L, 0L))
        assertEquals("21", MySchoolMesClient.computeRowLimit(123L, 456L))
        assertEquals("", MySchoolMesClient.computeRowLimit(0L, 456L))
    }

    @Test
    fun mesNormaliseEvents_parsesReplacementAndMarks() {
        val events = JSONArray().put(
            JSONObject()
                .put("start_at", "2026-12-08T13:45:00+03:00")
                .put("finish_at", "2026-12-08T14:25:00+03:00")
                .put("subject_name", "Геометрия")
                .put("source", "PLAN")
                .put("room_number", "302")
                .put("replaced", true)
                .put("cancelled", false)
                .put("homework", JSONObject().put("descriptions", JSONArray().put("Задача 7")))
                .put("marks", JSONArray().put(JSONObject().put("value", "5").put("weight", 1)))
        )

        val normalized = MySchoolMesClient.normaliseEvents(events)
        assertEquals(1, normalized.length())
        val item = normalized.getJSONObject(0)
        assertEquals("2026-12-08", item.getString("date"))
        assertEquals("13:45", item.getString("start"))
        assertEquals("14:25", item.getString("end"))
        assertTrue(item.getBoolean("replaced"))
        assertEquals("Задача 7", item.getString("hw"))
    }

    @Test
    fun resolveSyncedDay_skipsCancelledLessonsFromWidgetActiveList() {
        val synced = listOf(
            SyncedLesson("2026-12-07", "14:00", "14:30", "Алгебра", "302", "", cancelled = false),
            SyncedLesson("2026-12-07", "14:40", "15:15", "Физика", "218", "", cancelled = true),
            SyncedLesson("2026-12-07", "15:25", "16:00", "Информатика", "217", "", cancelled = false)
        )

        val resolved = MySchoolRepo.resolveSyncedDay(synced)
        assertEquals(3, resolved.displayLessons.size)
        assertEquals(2, resolved.activeLessons.size)
        assertEquals("Алгебра", resolved.activeLessons[0].title)
        assertEquals("Информатика", resolved.activeLessons[1].title)
        assertEquals("Урок 2", resolved.activeLessons[1].tag)
    }

    @Test
    fun resolveSyncedDay_fillsDashAndEmptyRoomsBySubjectWhileKeepingExplicitRooms() {
        val synced = listOf(
            SyncedLesson("2026-12-07", "14:00", "14:30", "Разговор о важном", "-", ""),
            SyncedLesson("2026-12-07", "14:40", "15:15", "Алгебра и начала математического анализа", "-", ""),
            SyncedLesson("2026-12-07", "15:25", "16:00", "Физическая культура", "", ""),
            SyncedLesson("2026-12-07", "16:10", "16:45", "Информатика 7 гр", "-", ""),
            SyncedLesson("2026-12-07", "16:55", "17:30", "Физика 7-9", "405", ""),
            SyncedLesson("2026-12-07", "17:40", "18:15", "Биология 5-9", "дистанционно", "")
        )

        val resolved = MySchoolRepo.resolveSyncedDay(synced)
        assertEquals("116", resolved.activeLessons[0].room)
        assertEquals("302", resolved.activeLessons[1].room)
        assertEquals("209", resolved.activeLessons[2].room)
        assertEquals("217", resolved.activeLessons[3].room)
        assertEquals("405", resolved.activeLessons[4].room)
        assertEquals("дистанционно", resolved.activeLessons[5].room)
    }

    @Test
    fun autoSyncComputeNewMarks_detectsNewAndDuplicateMarksWithoutInitialSpam() {
        val initialMarks = JSONArray().put(
            JSONObject()
                .put("subject", "Алгебра")
                .put(
                    "marks",
                    JSONArray().put(
                        JSONObject().put("date", "2026-12-07").put("value", "5").put("weight", 1)
                    )
                )
        )

        // Первичная синхронизация: база создаётся, но уведомления не спамят
        val (baseline, firstAlerts) = MySchoolAutoSync.computeNewMarks(initialMarks, emptyMap(), emitAlerts = false)
        assertTrue(firstAlerts.isEmpty())
        assertEquals(1, baseline.size)

        // Добавилась ещё одна точно такая же «5» в тот же день + новая «4»
        val updatedMarks = JSONArray().put(
            JSONObject()
                .put("subject", "Алгебра")
                .put(
                    "marks",
                    JSONArray()
                        .put(JSONObject().put("date", "2026-12-07").put("value", "5").put("weight", 1))
                        .put(JSONObject().put("date", "2026-12-07").put("value", "5").put("weight", 1))
                        .put(JSONObject().put("date", "2026-12-07").put("value", "4").put("weight", 2))
                )
        )

        val (_, secondAlerts) = MySchoolAutoSync.computeNewMarks(updatedMarks, baseline, emitAlerts = true)
        assertEquals(2, secondAlerts.size)
        assertTrue(secondAlerts.any { it.value == "5" && it.weight == 1 })
        assertTrue(secondAlerts.any { it.value == "4" && it.weight == 2 })
    }

    @Test
    fun httpMaskSecrets_redactsTokensCodesAndCookies() {
        val raw = "GET https://esia.gosuslugi.ru/cb?fat_code=SECRET123&state=ok Bearer eyJhbGciOi.abc.def {\"access_token\":\"MYTOK\"}"
        val masked = MySchoolHttp.maskSecrets(raw)
        assertFalse(masked.contains("SECRET123"))
        assertFalse(masked.contains("eyJhbGciOi"))
        assertFalse(masked.contains("MYTOK"))
    }

    @Test
    fun homeworkEffectivelyDone_marksPastDueAutomatically() {
        val today = LocalDate.of(2026, 12, 6)
        assertTrue(MySchoolFormatters.isHomeworkEffectivelyDone("2026-12-05", serverDone = false, today = today))
        assertFalse(MySchoolFormatters.isHomeworkEffectivelyDone("2026-12-06", serverDone = false, today = today))
        assertTrue(MySchoolFormatters.isHomeworkEffectivelyDone("2026-12-08", serverDone = true, today = today))
    }

    @Test
    fun attachHomeworkToLessons_mergesDateAndFgosSubjectHomeworkAndLinksWithoutDuplicates() {
        val targetDate = LocalDate.of(2026, 12, 8)
        val lessons = listOf(
            DisplayLesson(
                lesson = Lesson(1, "Алгебра", "302", LocalTime.of(13, 45), LocalTime.of(14, 25)),
                homework = "№ 120"
            ),
            DisplayLesson(
                lesson = Lesson(2, "Физкультура", "209", LocalTime.of(14, 35), LocalTime.of(15, 15))
            ),
            DisplayLesson(
                lesson = Lesson(3, "Английский язык", "110", LocalTime.of(15, 25), LocalTime.of(16, 5))
            )
        )
        val homework = listOf(
            // Дублирующий текст по Алгебре + ссылка
            HomeworkItem(
                id = 1L,
                subject = "Алгебра",
                text = "№ 120",
                due = "2026-12-08",
                assigned = "2026-12-07",
                done = false,
                links = listOf(MaterialLink("Учебник", "https://example.ru/alg.pdf"))
            ),
            // ФГОС-алиас для Физкультуры на нужную дату
            HomeworkItem(
                id = 2L,
                subject = "Физическая культура",
                text = "Принести спортивную форму",
                due = "2026-12-08",
                assigned = "2026-12-07",
                done = false
            ),
            // ФГОС-алиас для Английского с двумя ссылками (одна повторяется)
            HomeworkItem(
                id = 3L,
                subject = "Иностранный язык (английский)",
                text = "WB p. 14 ex. 2",
                due = "2026-12-08",
                assigned = "2026-12-06",
                done = false,
                links = listOf(
                    MaterialLink("Аудио", "https://example.ru/track1.mp3"),
                    MaterialLink("Аудио дубль", "https://example.ru/track1.mp3")
                )
            ),
            // ДЗ на другой день — не должно попасть на 8 декабря
            HomeworkItem(
                id = 4L,
                subject = "Алгебра",
                text = "ДЗ на завтра",
                due = "2026-12-09",
                assigned = "2026-12-08",
                done = false
            )
        )

        val enriched = MySchoolRepo.attachHomeworkToLessons(targetDate, lessons, homework)

        assertEquals("№ 120", enriched[0].homework)
        assertEquals(1, enriched[0].homeworkLinks.size)
        assertEquals("https://example.ru/alg.pdf", enriched[0].homeworkLinks[0].url)

        assertEquals("Принести спортивную форму", enriched[1].homework)

        assertEquals("WB p. 14 ex. 2", enriched[2].homework)
        assertEquals(1, enriched[2].homeworkLinks.size)
        assertEquals("Аудио", enriched[2].homeworkLinks[0].title)
    }

    @Test
    fun errorClassification_distinguishesServerErrorsFromOfflineConnectivity() {
        val badAnswer: Throwable = MySchoolBadAnswer("data_status=error")
        val httpError: Throwable = MySchoolHttpError(500, "err")
        val timeout: Throwable = SocketTimeoutException("read timed out")
        val offline: Throwable = UnknownHostException("www.gosuslugi.ru")

        assertFalse(badAnswer is IOException)
        assertFalse(httpError is IOException)
        assertFalse(MySchoolHttp.isConnectivityError(badAnswer))
        assertFalse(MySchoolHttp.isConnectivityError(httpError))
        assertFalse(MySchoolHttp.isConnectivityError(timeout))
        assertTrue(MySchoolHttp.isConnectivityError(offline))
        assertEquals("data_status=error", MySchoolHttp.friendlyError(badAnswer))
    }

    @Test
    fun enrichManualLessons_preservesTeachersMarksAndInlineHwFromSyncedSchedule() {
        val manual = listOf(
            Lesson(1, "Физика 7-9", "218", LocalTime.of(14, 0), LocalTime.of(14, 30)),
            Lesson(2, "Химия", "318", LocalTime.of(14, 40), LocalTime.of(15, 15))
        )
        val syncedToday = listOf(
            SyncedLesson(
                date = "2026-12-07",
                start = "16:55",
                end = "17:30",
                subject = "Физика 7-9",
                room = "-",
                teacher = "Иван Петрович",
                homework = "§21",
                marks = listOf(LessonMarkBadge("5", 1))
            )
        )
        val syncedWeek = listOf(
            SyncedLesson(
                date = "2026-12-09",
                start = "15:25",
                end = "16:05",
                subject = "Химия 8-9",
                room = "-",
                teacher = "Ольга Сергеевна"
            )
        )

        val enriched = MySchoolRepo.enrichManualLessons(manual, syncedToday, syncedWeek)
        assertEquals("Иван Петрович", enriched[0].teacher)
        assertEquals("§21", enriched[0].homework)
        assertEquals(1, enriched[0].marks.size)
        assertEquals("Ольга Сергеевна", enriched[1].teacher)
    }

    @Test
    fun parseSubjectMarksArray_mergesDuplicateFgosSubjectsAndRecomputesAverage() {
        fun markJson(value: String, date: String, weight: Int = 1): JSONObject =
            JSONObject().put("value", value).put("date", date).put("weight", weight)

        fun subjJson(
            name: String,
            average: String,
            marks: List<JSONObject>,
            period: String = "II четверть",
            periodMark: String = ""
        ): JSONObject {
            val arr = JSONArray()
            marks.forEach { arr.put(it) }
            return JSONObject()
                .put("subject", name)
                .put("average", average)
                .put("period", period)
                .put("periodMark", periodMark)
                .put("marks", arr)
                .put("allMarks", arr)
        }

        val raw = JSONArray()
            .put(subjJson("Алгебра", "4,00", listOf(markJson("4", "2026-11-10"))))
            .put(subjJson("Алгебра и начала математического анализа", "3,00", listOf(markJson("3", "2026-11-20"))))
            .put(subjJson("География", "5,00", listOf(markJson("5", "2026-11-12"))))
            .put(subjJson("География 5-9", "3,00", listOf(markJson("3", "2026-11-18"))))
            .put(subjJson("Литература", "3,00", listOf(markJson("3", "2026-11-05"))))
            .put(
                subjJson(
                    "Литература 5-9",
                    "3,25",
                    listOf(
                        markJson("4", "2026-11-08"),
                        markJson("3", "2026-11-11"),
                        markJson("3", "2026-11-15"),
                        markJson("3", "2026-11-19")
                    ),
                    periodMark = "3"
                )
            )
            // Нестандартный предмет вне словаря алиасов — должен склеиться по суффиксу классов
            .put(subjJson("Астрономия", "5,00", listOf(markJson("5", "2026-11-02"))))
            .put(subjJson("Астрономия 10-11", "4,00", listOf(markJson("4", "2026-11-14"))))
            // Разные предметы — НЕ должны склеиваться
            .put(subjJson("Геометрия 7-9", "5,00", listOf(markJson("5", "2026-11-10"))))
            .put(subjJson("Вероятность и статистика", "3,67", listOf(markJson("4", "2026-11-10"))))
            .put(subjJson("Родная литература", "5,00", listOf(markJson("5", "2026-11-10"))))
            .put(subjJson("Физика 7-9", "3,75", listOf(markJson("4", "2026-11-10"))))
            .put(subjJson("Физическая культура 5-9", "3,00", listOf(markJson("3", "2026-11-10"))))
            .put(subjJson("Англ. яз. 1гр.", "5,00", listOf(markJson("5", "2026-11-10"))))
            .put(subjJson("Немецкий язык 5-9", "4,00", listOf(markJson("4", "2026-11-10"))))

        val parsed = MySchoolFormatters.parseSubjectMarksArray(raw)
        assertEquals(11, parsed.size)

        val byName = parsed.associateBy { it.subject }

        val alg = byName["Алгебра"]!!
        assertEquals("3,50", alg.average)
        assertEquals(listOf("4", "3"), alg.marks.map { it.value })
        assertTrue(alg.marks.all { it.subject == "Алгебра" })

        val geo = byName["География"]!!
        assertEquals("4,00", geo.average)
        assertEquals(listOf("5", "3"), geo.marks.map { it.value })

        val lit = byName["Литература"]!!
        assertEquals("3,20", lit.average)
        assertEquals(listOf("3", "4", "3", "3", "3"), lit.marks.map { it.value })
        assertEquals("3", lit.periodMark)

        val astro = byName["Астрономия"]!!
        assertEquals("4,50", astro.average)
        assertEquals(2, astro.marks.size)

        // Непересекающиеся предметы сохранили исходные названия
        assertTrue(byName.containsKey("Геометрия 7-9"))
        assertTrue(byName.containsKey("Вероятность и статистика"))
        assertTrue(byName.containsKey("Родная литература"))
        assertTrue(byName.containsKey("Физика 7-9"))
        assertTrue(byName.containsKey("Физическая культура 5-9"))
        assertTrue(byName.containsKey("Англ. яз. 1гр."))
        assertTrue(byName.containsKey("Немецкий язык 5-9"))
    }

    @Test
    fun resolveSyncedDay_deduplicatesOverlappingLessonsWhileKeepingConsecutiveDoubleLessons() {
        val syncedFriday = listOf(
            SyncedLesson("2026-12-11", "13:45", "14:25", "ОБЗР", "-", "Иван Иванович"),
            // Дубликат в один и тот же временной слот (короткое + ФГОС-название)
            SyncedLesson("2026-12-11", "14:35", "15:15", "Алгебра", "-", "", homework = "№ 240"),
            SyncedLesson(
                "2026-12-11",
                "14:35",
                "15:15",
                "Алгебра и начала математического анализа",
                "302",
                "Мария Петровна",
                marks = listOf(LessonMarkBadge("5", 1))
            ),
            // Отменённый призрак в тот же слот — не должен выводиться вторым уроком
            SyncedLesson("2026-12-11", "14:35", "15:15", "Алгебра", "-", "", cancelled = true),
            // Настоящий второй урок подряд в другой слот (спаренная химия) — должен сохраниться!
            SyncedLesson("2026-12-11", "15:25", "16:05", "Химия 8-9", "-", "Ольга Сергеевна"),
            SyncedLesson("2026-12-11", "16:15", "16:55", "Химия 8-9", "-", "Ольга Сергеевна")
        )

        val resolved = MySchoolRepo.resolveSyncedDay(syncedFriday)
        assertEquals(4, resolved.displayLessons.size)
        assertEquals(4, resolved.activeLessons.size)

        val alg = resolved.displayLessons[1]
        assertEquals("Алгебра", alg.lesson.title)
        assertEquals("302", alg.lesson.room)
        assertEquals("Мария Петровна", alg.teacher)
        assertEquals("№ 240", alg.homework)
        assertEquals(1, alg.marks.size)
        assertFalse(alg.cancelled)

        // Обе последовательные химии сохранились
        assertEquals("Химия 8-9", resolved.displayLessons[2].lesson.title)
        assertEquals("Химия 8-9", resolved.displayLessons[3].lesson.title)
    }

    @Test
    fun parseSubjectMarksArray_deduplicatesMirroredMarksAcrossAliasesWhileKeepingRealDoubles() {
        fun markJson(
            value: String,
            date: String,
            period: String,
            weight: Int = 1,
            form: String = "",
            comment: String = ""
        ): JSONObject = JSONObject()
            .put("value", value)
            .put("date", date)
            .put("period", period)
            .put("weight", weight)
            .put("form", form)
            .put("comment", comment)

        fun subjJson(
            name: String,
            marks: List<JSONObject>,
            allMarks: List<JSONObject>
        ): JSONObject = JSONObject()
            .put("subject", name)
            .put("period", "II четверть")
            .put("marks", JSONArray().apply { marks.forEach { put(it) } })
            .put("allMarks", JSONArray().apply { allMarks.forEach { put(it) } })

        // Реальный сценарий со скрина: старые оценки (сен–ноя) продублированы в обоих алиасах,
        // а свежие оценки (9 дек и 14 дек) + двойная пятёрка 15 дек есть только в одном.
        val algMarks = listOf(
            markJson("4", "2026-11-11", "II четверть"),
            markJson("3", "2026-11-25", "II четверть"),
            markJson("3", "2026-12-09", "II четверть", form = "Контрольная работа"),
            markJson("5", "2026-12-14", "II четверть"),
            // Две настоящие пятёрки за один день в одном предмете — обе должны сохраниться!
            markJson("5", "2026-12-15", "II четверть"),
            markJson("5", "2026-12-15", "II четверть")
        )
        val algAllMarks = listOf(
            markJson("5", "2026-09-16", "I четверть"),
            markJson("5", "2026-10-12", "I четверть"),
            markJson("5", "2026-10-14", "I четверть")
        ) + algMarks

        val fgosMarks = listOf(
            // Та же «4» за 11 ноя, но с заполненной формой — метаданные должны подтянуться!
            markJson("4", "2026-11-11", "II четверть", form = "Самостоятельная работа"),
            markJson("3", "2026-11-25", "II четверть"),
            // Зеркало одной из двух пятёрок 15 дек — не должно создать третью!
            markJson("5", "2026-12-15", "II четверть")
        )
        val fgosAllMarks = listOf(
            markJson("5", "2026-09-16", "I четверть"),
            markJson("5", "2026-10-12", "I четверть"),
            markJson("5", "2026-10-14", "I четверть")
        ) + fgosMarks

        val raw = JSONArray()
            .put(subjJson("Алгебра", algMarks, algAllMarks))
            .put(subjJson("Алгебра и начала математического анализа", fgosMarks, fgosAllMarks))

        val parsed = MySchoolFormatters.parseSubjectMarksArray(raw)
        assertEquals(1, parsed.size)
        val alg = parsed[0]
        assertEquals("Алгебра", alg.subject)
        // II четверть: 4 (11 ноя), 3 (25 ноя), 3 (9 дек), 5 (14 дек), 5 (15 дек), 5 (15 дек) -> 6 оценок
        assertEquals(6, alg.marks.size)
        // (4 + 3 + 3 + 5 + 5 + 5) / 6 = 25 / 6 = 4,17
        assertEquals("4,17", alg.average)
        // Всего с I четвертью: 3 + 6 = 9 (а не 15!)
        assertEquals(9, alg.allMarks.size)
        // Метаданные из второго алиаса перенеслись на оценку 11 ноя
        val nov11 = alg.marks.first { it.date == "2026-11-11" }
        assertEquals("Самостоятельная работа", nov11.form)
        // Обе настоящие пятёрки за 15 дек сохранились, третьей нет
        assertEquals(2, alg.marks.count { it.date == "2026-12-15" && it.value == "5" })
    }

    @Test
    fun epguDatamartMerger_handlesCrossIdDeletesUpdatesAndIdlessBlockRepeats() {
        val merger = MySchoolEpguClient.DatamartMerger()

        // Блок 1 (неделя 46):
        // - M1 с object_id=O1 (потом удалится по одному object_id)
        // - M2 с object_id=O2 (потом обновится новым marks_id=M2_NEW при том же object_id=O2)
        // - две оценки без ID в одном блоке (обе настоящие)
        // - неактивная запись active=false (должна быть отброшена)
        val block1 = JSONObject()
            .put("obj_type", "student_marks")
            .put(
                "data",
                JSONArray()
                    .put(
                        JSONObject()
                            .put("marks_id", "M1")
                            .put("object_id", "O1")
                            .put("subject_name", "Алгебра")
                            .put("mark_date", "2026-11-11")
                            .put("mark_value1", "3")
                    )
                    .put(
                        JSONObject()
                            .put("marks_id", "M2")
                            .put("object_id", "O2")
                            .put("subject_name", "Алгебра")
                            .put("mark_date", "2026-11-12")
                            .put("mark_value1", "4")
                    )
                    .put(
                        JSONObject()
                            .put("subject_name", "Физика")
                            .put("mark_date", "2026-11-13")
                            .put("mark_value1", "5")
                    )
                    .put(
                        JSONObject()
                            .put("subject_name", "Физика")
                            .put("mark_date", "2026-11-13")
                            .put("mark_value1", "5")
                    )
                    .put(
                        JSONObject()
                            .put("marks_id", "M_INACTIVE")
                            .put("subject_name", "Алгебра")
                            .put("mark_date", "2026-11-14")
                            .put("mark_value1", "2")
                            .put("active", false)
                    )
            )

        // Блок 2 (неделя 47):
        // - delete только с object_id=O1 -> обязан удалить M1!
        // - update с новым marks_id=M2_NEW и тем же object_id=O2 -> обязан заменить M2, не дублируя!
        // - повторная доставка одной оценки без ID по Физике -> должна схлопнуться с #0!
        val block2 = JSONObject()
            .put("obj_type", "student_marks")
            .put(
                "data",
                JSONArray()
                    .put(
                        JSONObject()
                            .put("object_id", "O1")
                            .put("obj_action", "delete")
                    )
                    .put(
                        JSONObject()
                            .put("marks_id", "M2_NEW")
                            .put("object_id", "O2")
                            .put("subject_name", "Алгебра")
                            .put("mark_date", "2026-11-12")
                            .put("mark_value1", "5")
                    )
                    .put(
                        JSONObject()
                            .put("subject_name", "Физика")
                            .put("mark_date", "2026-11-13")
                            .put("mark_value1", "5")
                    )
            )

        merger.ingestBlock(block1, 0)
        merger.ingestBlock(block2, 1)

        val marks = merger.toMap()["student_marks"]!!
        // Остались: обновлённая M2_NEW («5» по Алгебре) + 2 настоящие «5» по Физике = 3 записи
        assertEquals(3, marks.length())
        val values = (0 until marks.length()).map { i ->
            val o = marks.getJSONObject(i)
            "${o.optString("subject_name")}:${o.optString("mark_value1")}"
        }
        assertEquals(listOf("Алгебра:5", "Физика:5", "Физика:5"), values)
    }

    @Test
    fun epguDeduplicateRawMarks_removesSameLessonWorkAndSameTimestampDuplicates() {
        val raw = JSONArray()
            .put(
                JSONObject()
                    .put("marks_id", "A1")
                    .put("lesson_id", "L10")
                    .put("work_id", "W1")
                    .put("subject_name", "Алгебра")
                    .put("mark_date", "2026-11-25")
                    .put("mark_value1", "3")
            )
            // Дубликат той же ячейки (lesson_id + work_id) с другим marks_id
            .put(
                JSONObject()
                    .put("marks_id", "A2")
                    .put("lesson_id", "L10")
                    .put("work_id", "W1")
                    .put("subject_name", "Алгебра")
                    .put("mark_date", "2026-11-25")
                    .put("mark_value1", "3")
            )
            // Ре-импорт с одинаковым create_datetime в другую секунду не попадает, а в ту же — схлопывается
            .put(
                JSONObject()
                    .put("marks_id", "B1")
                    .put("subject_name", "География")
                    .put("mark_date", "2026-11-20")
                    .put("mark_value1", "5")
                    .put("create_datetime", "2026-11-20T15:10:02")
            )
            .put(
                JSONObject()
                    .put("marks_id", "B2")
                    .put("subject_name", "География 5-9")
                    .put("mark_date", "2026-11-20")
                    .put("mark_value1", "5")
                    .put("create_datetime", "2026-11-20T15:10:02")
            )

        val cleaned = MySchoolEpguClient.deduplicateRawMarks(raw, studentId = "S1")
        assertEquals(2, cleaned.length())
        assertEquals("A1", cleaned.getJSONObject(0).getString("marks_id"))
        assertEquals("B1", cleaned.getJSONObject(1).getString("marks_id"))
    }

    @Test
    fun schoolBreakPeriodSelection_picksMostRecentEndedQuarterInsteadOfFutureQ4() {
        val winterBreak = LocalDate.of(2027, 1, 4)

        val epguPeriods = JSONArray()
            .put(JSONObject().put("id", "Q1").put("title", "1 четверть").put("start", "2026-09-01").put("end", "2026-10-25"))
            .put(JSONObject().put("id", "Q2").put("title", "2 четверть").put("start", "2026-11-05").put("end", "2026-12-29"))
            .put(JSONObject().put("id", "Q3").put("title", "3 четверть").put("start", "2027-01-11").put("end", "2027-03-20"))
            .put(JSONObject().put("id", "Q4").put("title", "4 четверть").put("start", "2027-04-01").put("end", "2027-05-25"))

        val epguPicked = MySchoolEpguClient.currentPeriod(epguPeriods, JSONArray(), "S1", winterBreak)
        assertEquals("Q2", epguPicked?.optString("id"))

        val mesPayload = JSONArray().put(
            JSONObject()
                .put("subject_name", "Алгебра")
                .put("average", "4.50")
                .put(
                    "periods",
                    JSONArray()
                        .put(JSONObject().put("title", "1 четверть").put("start", "2026-09-01").put("end", "2026-10-25").put("marks", JSONArray()))
                        .put(JSONObject().put("title", "2 четверть").put("start", "2026-11-05").put("end", "2026-12-29").put("value", "5").put("marks", JSONArray()))
                        .put(JSONObject().put("title", "4 четверть").put("start", "2027-04-01").put("end", "2027-05-25").put("marks", JSONArray()))
                )
        )
        val mesParsed = MySchoolMesClient.parseSubjectMarksPayload(mesPayload, winterBreak)
        assertEquals("2 четверть", mesParsed.getJSONObject(0).getString("period"))
        assertEquals("5", mesParsed.getJSONObject(0).getString("periodMark"))
    }

    @Test
    fun attachHomeworkToLessons_doesNotCrossMatchFirstAndSecondForeignLanguages() {
        val targetDate = LocalDate.of(2026, 12, 8)
        val lessons = listOf(
            DisplayLesson(Lesson(1, "Иностранный язык", "110", LocalTime.of(14, 0), LocalTime.of(14, 40))),
            DisplayLesson(Lesson(2, "Второй иностранный язык", "112", LocalTime.of(14, 50), LocalTime.of(15, 30)))
        )
        val homework = listOf(
            HomeworkItem(
                id = 10L,
                subject = "Второй иностранный язык",
                text = "Немецкий: стр. 12",
                due = "2026-12-08",
                assigned = "2026-12-07",
                done = false
            )
        )

        val enriched = MySchoolRepo.attachHomeworkToLessons(targetDate, lessons, homework)
        assertEquals("", enriched[0].homework)
        assertEquals("Немецкий: стр. 12", enriched[1].homework)
    }
}
