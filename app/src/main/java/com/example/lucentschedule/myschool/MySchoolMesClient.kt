package com.example.lucentschedule.myschool

import com.example.lucentschedule.ScheduleRepository
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.time.DayOfWeek
import java.time.LocalDate
import java.util.Locale

/**
 * Клиент региональных порталов «Моя школа» (Московская область) и МЭШ (Москва).
 */
class MySchoolMesClient(
    private val store: MySchoolStore,
    private val region: MySchoolRegion
) : MySchoolSource {

    private val sessionEpoch: Long = store.sessionEpoch()
    private var token: String = store.token().orEmpty()

    override fun profile(): JSONObject {
        var profileId = store.profileIdHint()?.trim()?.toLongOrNull() ?: 0L
        if (profileId <= 0L) {
            try {
                val res = MySchoolHttp.parseJson(
                    get("/api/ej/acl/v1/mod-acl/users/profile_info", webHeaders(0L))
                )
                val profiles = MySchoolHttp.asList(res, "profiles")
                for (i in 0 until profiles.length()) {
                    val p = profiles.optJSONObject(i) ?: continue
                    val type = MySchoolFormatters.str(p, "type").lowercase(Locale.ROOT)
                    if (type.contains("student")) {
                        profileId = p.optLong("id", 0L)
                        break
                    }
                }
                if (profileId <= 0L && profiles.length() > 0) {
                    profileId = profiles.optJSONObject(0)?.optLong("id", 0L) ?: 0L
                }
            } catch (e: MySchoolHttpError) {
                if (e.code == 401 || e.code == 403) throw e
            } catch (_: Exception) {
                // Фолбэк к JWT prf
            }
        }

        val jwt = MySchoolHttp.decodeJwtPayload(token)
        if (profileId <= 0L) {
            profileId = jwt.optLong("prf", 0L)
        }

        var rawProfile: JSONObject? = null
        try {
            val res = MySchoolHttp.parseJson(
                get("/api/family/mobile/v1/profile", mobileHeaders(profileId, 0L))
            )
            val obj = MySchoolHttp.asObject(res)
            if (obj.optJSONArray("children") != null || obj.optJSONObject("profile") != null) {
                rawProfile = obj
            }
        } catch (e: MySchoolHttpError) {
            if (e.code == 401 || e.code == 403) throw e
        } catch (_: Exception) {
            // Фолбэк к web/v1/profile
        }

        if (rawProfile == null) {
            val res = MySchoolHttp.parseJson(
                get("/api/family/web/v1/profile", webHeaders(profileId))
            )
            val obj = MySchoolHttp.asObject(res)
            if (obj.optJSONArray("children") != null || obj.optJSONObject("profile") != null) {
                rawProfile = obj
            }
        }

        val root = rawProfile ?: throw MySchoolBadAnswer(
            "Не удалось найти профиль ученика в ответе сервера — проверьте, что вход выполнен учеником"
        )

        val profObj = root.optJSONObject("profile")
        val childObj = root.optJSONArray("children")?.optJSONObject(0)
        if (profileId <= 0L && profObj != null) {
            profileId = profObj.optLong("id", 0L)
        }
        val studentId = childObj?.optLong("id", 0L)?.takeIf { it > 0L }
            ?: profObj?.optLong("id", 0L)
            ?: profileId

        val personObj = childObj ?: profObj ?: JSONObject()
        val fullName = "${MySchoolFormatters.str(personObj, "first_name")} ${MySchoolFormatters.str(personObj, "last_name")}".trim()

        var personGuid = MySchoolFormatters.str(childObj, "contingent_guid")
        if (personGuid.isEmpty()) {
            for (key in listOf("contingent_guid", "person_id", "person_guid", "msh")) {
                val cand = jwt.optString(key, "")
                if (cand.length >= 30) {
                    personGuid = cand
                    break
                }
            }
        }

        val schoolObj = childObj?.optJSONObject("school")
        val schoolName = MySchoolFormatters.str(schoolObj, "short_name")
            .ifEmpty { MySchoolFormatters.str(schoolObj, "name") }

        val out = JSONObject()
            .put("epgu", false)
            .put("profileId", profileId)
            .put("studentId", studentId)
            .put("personGuid", personGuid)
            .put("name", fullName)
            .put("className", MySchoolFormatters.str(childObj, "class_name"))
            .put("school", schoolName)

        store.saveProfile(out, expectedEpoch = sessionEpoch)
        return out
    }

    override fun schedule(profile: JSONObject, from: LocalDate, to: LocalDate): JSONArray {
        val personGuid = profile.optString("personGuid", "")
        val profileId = profile.optLong("profileId", 0L)
        val studentId = profile.optLong("studentId", 0L)

        if (personGuid.isNotEmpty()) {
            try {
                val path = buildString {
                    append("/api/eventcalendar/v1/api/events?person_ids=")
                    append(MySchoolHttp.urlEncode(personGuid))
                    append("&begin_date=")
                    append(from)
                    append("&end_date=")
                    append(to)
                    append("&expand=")
                    append(MySchoolHttp.urlEncode("homework,marks"))
                    append("&source_types=")
                    append(MySchoolHttp.urlEncode("PLAN,AE,EC,EVENTS,AFISHA,ORGANIZER,OLYMPIAD,PROF"))
                }
                val headers = webHeaders(profileId).apply {
                    put("x-mes-role", "student")
                    put("Cookie", "auth_token=$token; student_id=$studentId")
                }
                val res = MySchoolHttp.parseJson(get(path, headers))
                val events = MySchoolHttp.asList(res, "response")
                return normaliseEvents(events)
            } catch (e: MySchoolHttpError) {
                if (e.code == 401 || e.code == 403) throw e
            } catch (_: Exception) {
                // Переходим к по-дневному фолбэку
            }
        }

        val combined = JSONArray()
        var d = from
        while (!d.isAfter(to)) {
            if (d.dayOfWeek != DayOfWeek.SUNDAY) {
                try {
                    val path = "/api/family/web/v1/schedule?student_id=$studentId&date=$d"
                    val res = MySchoolHttp.parseJson(get(path, webHeaders(profileId)))
                    val activities = MySchoolHttp.asList(res, "activities")
                    val dayItems = parseDayActivities(d, activities)
                    for (i in 0 until dayItems.length()) {
                        combined.put(dayItems.getJSONObject(i))
                    }
                } catch (e: MySchoolHttpError) {
                    if (e.code == 401 || e.code == 403) throw e
                }
            }
            d = d.plusDays(1)
        }
        return sortByStart(combined)
    }

    override fun homework(profile: JSONObject, from: LocalDate, to: LocalDate): JSONArray {
        val studentId = profile.optLong("studentId", 0L)
        val profileId = profile.optLong("profileId", 0L)
        val path = "/api/family/web/v1/homeworks?from=$from&to=$to&student_id=$studentId"
        val res = MySchoolHttp.parseJson(get(path, webHeaders(profileId)))
        val payload = MySchoolHttp.asList(res, "payload")
        return parseHomeworkPayload(payload)
    }

    override fun marks(profile: JSONObject): JSONArray {
        val studentId = profile.optLong("studentId", 0L)
        val profileId = profile.optLong("profileId", 0L)
        val path = "/api/family/web/v1/subject_marks?student_id=$studentId"
        val res = MySchoolHttp.parseJson(get(path, webHeaders(profileId)))
        val payload = MySchoolHttp.asList(res, "payload")
        return parseSubjectMarksPayload(payload, LocalDate.now())
    }

    private fun get(path: String, headers: Map<String, String>): String {
        val url = "${region.apiBase}$path"
        return try {
            rawHttp("GET", url, headers, null)
        } catch (e: MySchoolHttpError) {
            if ((e.code == 401 || e.code == 403) && tryRefresh()) {
                val updated = LinkedHashMap(headers)
                updated["Authorization"] = "Bearer $token"
                if (updated.containsKey("Auth-Token")) {
                    updated["Auth-Token"] = token
                }
                updated["Cookie"]?.let { rawCookie ->
                    if (rawCookie.contains("auth_token=")) {
                        updated["Cookie"] = rawCookie.replace(Regex("auth_token=[^;]*"), "auth_token=$token")
                    }
                }
                rawHttp("GET", url, updated, null)
            } else {
                throw e
            }
        }
    }

    private fun tryRefresh(): Boolean {
        val rt = store.refreshToken()
        if (rt.isNullOrEmpty()) return false
        return try {
            val body = "refresh_token=${MySchoolHttp.urlEncode(rt)}"
            val raw = rawHttp("POST", "${region.apiBase}/v3/token/refresh", baseHeaders(null), body)
            val parsed = runCatching {
                val obj = JSONObject(raw)
                obj.optJSONObject("user_authentication_for_mobile_response") ?: obj
            }.getOrElse {
                JSONObject().put("token", raw.replace("\"", "").trim())
            }
            val newTok = pickToken(parsed) ?: return false
            if (newTok.split('.').size != 3) return false
            token = newTok
            val newRt = pickRefresh(parsed) ?: rt
            store.saveSession(newTok, newRt, null, expectedEpoch = sessionEpoch)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun webHeaders(profileId: Long): MutableMap<String, String> {
        val map = baseHeaders(token)
        map["Auth-Token"] = token
        map["X-mes-subsystem"] = "familyweb"
        map["Profile-Type"] = "student"
        if (profileId > 0L) {
            map["Profile-Id"] = profileId.toString()
        }
        return map
    }

    private fun mobileHeaders(profileId: Long, studentId: Long): MutableMap<String, String> {
        val map = baseHeaders(token)
        map["x-mes-subsystem"] = "familymp"
        map["client-type"] = "diary-mobile"
        map["Accept-Language"] = "ru"
        if (profileId > 0L) {
            map["Profile-Id"] = profileId.toString()
        }
        if (region.isMoscow) {
            map["X-Mes-RoleId"] = "1"
        }
        map["x-row-limit"] = computeRowLimit(profileId, studentId)
        return map
    }

    companion object {
        private const val WEB_UA =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36"

        fun baseHeaders(token: String?): MutableMap<String, String> {
            val map = LinkedHashMap<String, String>()
            map["Accept"] = "application/json, text/plain, */*"
            map["User-Agent"] = WEB_UA
            if (!token.isNullOrEmpty()) {
                map["Authorization"] = "Bearer $token"
            }
            return map
        }

        internal fun computeRowLimit(profileId: Long, studentId: Long): String {
            if (profileId <= 0L) return ""
            val combined = "$profileId${if (studentId > 0L) studentId.toString() else ""}"
            var sum = 0
            for (c in combined) {
                if (c.isDigit()) sum += (c - '0')
            }
            return sum.toString()
        }

        fun exchangeCode(region: MySchoolRegion, code: String, state: String?): JSONObject {
            val statePart = if (!state.isNullOrEmpty()) {
                "&state=${MySchoolHttp.urlEncode(state)}"
            } else {
                ""
            }
            val url = "${region.apiBase}/v3/auth/token?code=${MySchoolHttp.urlEncode(code)}$statePart"
            val raw = rawHttp("GET", url, baseHeaders(null), null)
            val obj = MySchoolHttp.asObject(MySchoolHttp.parseJson(raw))
            return obj.optJSONObject("user_authentication_for_mobile_response") ?: obj
        }

        fun pickToken(obj: JSONObject): String? {
            for (k in listOf("access_token", "auth_token", "mesh_access_token", "token")) {
                val v = obj.optString(k, "")
                if (v.isNotEmpty()) return v
            }
            return null
        }

        fun pickRefresh(obj: JSONObject): String? {
            for (k in listOf("refresh_token", "refreshToken", "mesh_refresh_token")) {
                val v = obj.optString(k, "")
                if (v.isNotEmpty()) return v
            }
            return null
        }

        fun looksValidJwt(token: String?): Boolean {
            if (token.isNullOrBlank()) return false
            if (token.split('.').size != 3) return false
            val payload = MySchoolHttp.decodeJwtPayload(token)
            val exp = payload.optLong("exp", 0L)
            return exp == 0L || exp * 1000L > System.currentTimeMillis()
        }

        fun rawHttp(
            method: String,
            url: String,
            headers: Map<String, String>,
            body: String?
        ): String {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 20_000
                requestMethod = method
                instanceFollowRedirects = true
                headers.forEach { (k, v) -> setRequestProperty(k, v) }
            }
            try {
                if (body != null) {
                    conn.doOutput = true
                    conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                    conn.outputStream.use { os ->
                        os.write(body.toByteArray(StandardCharsets.UTF_8))
                    }
                }
                val code = conn.responseCode
                val stream = if (code >= 400) conn.errorStream else conn.inputStream
                val respBody = stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }.orEmpty()
                MySchoolHttp.log(method, url, code, respBody)
                if (code !in 200..299) {
                    throw MySchoolHttpError(code, respBody)
                }
                return respBody
            } finally {
                conn.disconnect()
            }
        }

        internal fun teacherName(obj: JSONObject?): String {
            if (obj == null) return ""
            val firstMid = "${MySchoolFormatters.str(obj, "first_name")} ${MySchoolFormatters.str(obj, "middle_name")}".trim()
            return firstMid.ifEmpty { MySchoolFormatters.str(obj, "last_name") }
        }

        internal fun normaliseEvents(events: JSONArray): JSONArray {
            val out = JSONArray()
            for (i in 0 until events.length()) {
                val ev = events.optJSONObject(i) ?: continue
                val startAt = MySchoolFormatters.str(ev, "start_at")
                val date = if (startAt.length >= 10) startAt.substring(0, 10) else ""
                val subjectName = MySchoolFormatters.str(ev, "subject_name")
                val source = MySchoolFormatters.str(ev, "source")
                val isLesson = subjectName.isNotEmpty() ||
                    source == "PLAN" || source == "AE" || source == "EC" || source.isEmpty()
                val title = subjectName.ifEmpty {
                    MySchoolFormatters.str(ev, "title").ifEmpty { "Событие" }
                }
                val room = listOf("room_number", "room_name", "room", "cabinet")
                    .firstNotNullOfOrNull { key ->
                        MySchoolFormatters.str(ev, key).trim().takeIf { !ScheduleRepository.isPlaceholderRoom(it) }
                    }.orEmpty()

                val hwSb = StringBuilder()
                val descs = ev.optJSONObject("homework")?.optJSONArray("descriptions")
                if (descs != null) {
                    for (j in 0 until descs.length()) {
                        val s = descs.optString(j, "")
                        if (s.isNotEmpty()) {
                            if (hwSb.isNotEmpty()) hwSb.append('\n')
                            hwSb.append(s)
                        }
                    }
                }

                val marksOut = JSONArray()
                val marksArr = ev.optJSONArray("marks")
                if (marksArr != null) {
                    for (j in 0 until marksArr.length()) {
                        val m = marksArr.optJSONObject(j) ?: continue
                        val mv = MySchoolFormatters.str(m, "value")
                        if (mv.isNotEmpty()) {
                            marksOut.put(
                                JSONObject()
                                    .put("value", mv)
                                    .put("weight", m.optInt("weight", 1).coerceAtLeast(1))
                            )
                        }
                    }
                }

                out.put(
                    JSONObject()
                        .put("date", date)
                        .put("start", MySchoolFormatters.hhmm(startAt))
                        .put("end", MySchoolFormatters.hhmm(MySchoolFormatters.str(ev, "finish_at")))
                        .put("subject", title)
                        .put("lesson", isLesson)
                        .put("room", room)
                        .put("cancelled", ev.optBoolean("cancelled", false))
                        .put("replaced", ev.optBoolean("replaced", false))
                        .put("teacher", teacherName(ev.optJSONObject("teacher")))
                        .put("hw", hwSb.toString())
                        .put("marks", marksOut)
                )
            }
            return sortByStart(out)
        }

        internal fun parseDayActivities(date: LocalDate, activities: JSONArray): JSONArray {
            val out = JSONArray()
            for (i in 0 until activities.length()) {
                val act = activities.optJSONObject(i) ?: continue
                val lessonObj = act.optJSONObject("lesson") ?: continue
                val subject = MySchoolFormatters.str(lessonObj, "subject_name").ifEmpty { "Урок" }
                val cancelled = "Y" == lessonObj.optString("is_cancelled") ||
                    lessonObj.optBoolean("is_cancelled", false)
                val rawRoom = MySchoolFormatters.str(act, "room_number").trim()
                val room = if (ScheduleRepository.isPlaceholderRoom(rawRoom)) "" else rawRoom
                out.put(
                    JSONObject()
                        .put("date", date.toString())
                        .put("start", MySchoolFormatters.hhmm(MySchoolFormatters.str(act, "begin_time")))
                        .put("end", MySchoolFormatters.hhmm(MySchoolFormatters.str(act, "end_time")))
                        .put("subject", subject)
                        .put("room", room)
                        .put("teacher", teacherName(lessonObj.optJSONObject("teacher")))
                        .put("lesson", true)
                        .put("cancelled", cancelled)
                        .put("replaced", false)
                        .put("hw", "")
                        .put("marks", JSONArray())
                )
            }
            return out
        }

        internal fun parseHomeworkPayload(payload: JSONArray): JSONArray {
            val out = JSONArray()
            for (i in 0 until payload.length()) {
                val item = payload.optJSONObject(i) ?: continue
                val text = MySchoolFormatters.str(item, "description")
                    .ifEmpty { MySchoolFormatters.str(item, "homework") }
                val dateStr = MySchoolFormatters.str(item, "date")
                val due = if (dateStr.length >= 10) dateStr.substring(0, 10) else dateStr
                val assignedStr = MySchoolFormatters.str(item, "date_assigned_on")
                val assigned = if (assignedStr.length >= 10) assignedStr.substring(0, 10) else ""
                val id = item.optLong("homework_entry_id", item.optLong("homework_id", 0L))

                val links = JSONArray()
                val mats = item.optJSONArray("materials")
                if (mats != null) {
                    for (j in 0 until mats.length()) {
                        val m = mats.optJSONObject(j) ?: continue
                        val urls = m.optJSONArray("urls")
                        if (urls != null && urls.length() > 0) {
                            val firstUrl = urls.optJSONObject(0)
                            val urlStr = MySchoolFormatters.str(firstUrl, "url")
                            if (urlStr.isNotEmpty()) {
                                val title = MySchoolFormatters.str(m, "title").ifEmpty { "Материал" }
                                links.put(JSONObject().put("title", title).put("url", urlStr))
                            }
                        }
                    }
                }

                out.put(
                    JSONObject()
                        .put("subject", MySchoolFormatters.str(item, "subject_name").ifEmpty { "Предмет" })
                        .put("text", text)
                        .put("due", due)
                        .put("assigned", assigned)
                        .put("done", item.optBoolean("is_done", false))
                        .put("id", id)
                        .put("links", links)
                )
            }
            return out
        }

        internal fun parseSubjectMarksPayload(payload: JSONArray, today: LocalDate): JSONArray {
            val out = JSONArray()
            for (i in 0 until payload.length()) {
                val s = payload.optJSONObject(i) ?: continue
                val subj = JSONObject()
                    .put("subject", MySchoolFormatters.str(s, "subject_name").ifEmpty { "Предмет" })
                    .put("average", MySchoolFormatters.str(s, "average"))
                    .put("yearMark", MySchoolFormatters.str(s, "year_mark"))
                    .put("dynamic", MySchoolFormatters.str(s, "dynamic"))

                val periods = s.optJSONArray("periods")
                val allMarks = JSONArray()
                val seenAllMarkIds = HashSet<String>()
                var activePeriod: JSONObject? = null
                var mostRecentEnded: JSONObject? = null
                var mostRecentEndDate: LocalDate? = null
                var earliestUpcoming: JSONObject? = null
                var earliestStartDate: LocalDate? = null
                if (periods != null) {
                    for (j in 0 until periods.length()) {
                        val p = periods.optJSONObject(j) ?: continue
                        val start = MySchoolFormatters.parseDate(MySchoolFormatters.str(p, "start"))
                        val end = MySchoolFormatters.parseDate(MySchoolFormatters.str(p, "end"))
                        if (start != null && end != null) {
                            when {
                                !today.isBefore(start) && !today.isAfter(end) -> activePeriod = p
                                end.isBefore(today) -> if (mostRecentEndDate == null || end.isAfter(mostRecentEndDate)) {
                                    mostRecentEndDate = end
                                    mostRecentEnded = p
                                }
                                start.isAfter(today) -> if (earliestStartDate == null || start.isBefore(earliestStartDate)) {
                                    earliestStartDate = start
                                    earliestUpcoming = p
                                }
                            }
                        }
                        val pTitle = MySchoolFormatters.str(p, "title")
                        val pMarks = p.optJSONArray("marks")
                        if (pMarks != null) {
                            for (k in 0 until pMarks.length()) {
                                val m = pMarks.optJSONObject(k) ?: continue
                                val mid = MySchoolFormatters.str(m, "id").trim()
                                if (mid.isNotEmpty() && !seenAllMarkIds.add(mid)) continue
                                allMarks.put(normalizeMark(m, pTitle))
                            }
                        }
                    }
                    if (activePeriod == null && periods.length() > 0) {
                        activePeriod = mostRecentEnded ?: earliestUpcoming ?: periods.optJSONObject(periods.length() - 1)
                    }
                }

                val activeTitle = MySchoolFormatters.str(activePeriod, "title")
                subj.put("period", activeTitle)
                subj.put("periodMark", MySchoolFormatters.str(activePeriod, "value"))

                val currentMarks = JSONArray()
                val seenCurrentMarkIds = HashSet<String>()
                val activeMarksArr = activePeriod?.optJSONArray("marks")
                if (activeMarksArr != null) {
                    for (k in 0 until activeMarksArr.length()) {
                        val m = activeMarksArr.optJSONObject(k) ?: continue
                        val mid = MySchoolFormatters.str(m, "id").trim()
                        if (mid.isNotEmpty() && !seenCurrentMarkIds.add(mid)) continue
                        currentMarks.put(normalizeMark(m, activeTitle))
                    }
                }
                subj.put("marks", currentMarks)
                subj.put("allMarks", allMarks)
                out.put(subj)
            }
            return out
        }

        private fun normalizeMark(m: JSONObject, periodTitle: String): JSONObject =
            JSONObject()
                .put("value", MySchoolFormatters.str(m, "value"))
                .put("weight", m.optInt("weight", 1).coerceAtLeast(1))
                .put("date", MySchoolFormatters.str(m, "date"))
                .put("form", MySchoolFormatters.str(m, "control_form_name"))
                .put("comment", MySchoolFormatters.str(m, "comment"))
                .put("exam", m.optBoolean("is_exam", false))
                .put("period", periodTitle)

        private fun sortByStart(arr: JSONArray): JSONArray {
            val list = ArrayList<JSONObject>(arr.length())
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let { list.add(it) }
            }
            list.sortWith(compareBy<JSONObject> { it.optString("date") }.thenBy { it.optString("start") })
            return JSONArray().apply { list.forEach { put(it) } }
        }
    }
}
