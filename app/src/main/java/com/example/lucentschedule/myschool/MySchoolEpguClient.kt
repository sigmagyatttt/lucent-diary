package com.example.lucentschedule.myschool

import android.net.Uri
import android.os.Build
import android.util.Base64
import com.example.lucentschedule.ScheduleRepository
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.time.temporal.WeekFields
import java.util.Locale
import java.util.UUID

/**
 * Клиент ФГИС «Моя школа» через Госуслуги (ЕПГУ — все регионы РФ).
 */
class MySchoolEpguClient(
    private val store: MySchoolStore,
    private val region: MySchoolRegion
) : MySchoolSource {

    private val sessionEpoch: Long = store.sessionEpoch()
    private var ses: JSONObject = runCatching {
        JSONObject(store.token().orEmpty())
    }.getOrDefault(JSONObject())

    private var welcomeCalled: Boolean = false
    private var resolvedRegionCode: String = ""

    data class HttpResp(
        val code: Int,
        val body: String,
        val cookies: Map<String, String>
    )

    override fun profile(): JSONObject {
        var studentObj: JSONObject? = null
        var resolvedRole = "STUDENT"
        for (role in listOf("STUDENT", "PARENT")) {
            try {
                val res = call("GET", "api/myschool/v2/auth/student?role=$role", null)
                val students = MySchoolHttp.asList(res, "students")
                if (students.length() > 0) {
                    studentObj = students.optJSONObject(0)
                    resolvedRole = role
                    break
                }
            } catch (e: MySchoolHttpError) {
                if (e.code == 401 || e.code == 403) throw e
            }
        }
        val student = studentObj ?: throw MySchoolBadAnswer(
            "На Госуслугах не найден профиль ученика (STUDENT/PARENT). Проверьте, что школа подключена к «Моей школе»."
        )

        val studentId = MySchoolFormatters.str(student, "student_id")
            .ifEmpty { MySchoolFormatters.str(student, "id") }
        if (student.has("permission_mark") && !student.optBoolean("permission_mark", true)) {
            runCatching {
                val body = JSONObject()
                    .put("student_id", studentId)
                    .put("prn_mark", true)
                    .toString()
                call("POST", "api/myschool/v1/auth/prn", body)
            }
        }

        val regionCode = MySchoolFormatters.str(student, "student_region").ifEmpty { region.regionCode }
        resolvedRegionCode = regionCode
        val mdmId = MySchoolFormatters.str(student, "mdm_id")
        if ((mdmId.isEmpty() || mdmId == "0") && regionCode.isNotEmpty()) {
            welcome(studentId, regionCode)
        }

        val today = LocalDate.now()
        var schoolYear = if (today.monthValue >= 9) today.year else today.year - 1
        try {
            val yearRes = MySchoolHttp.asObject(call("GET", "api/myschool/v1/current_year", null))
            val parsedYear = yearRes.optInt("current_year", 0)
            if (parsedYear > 2000) {
                schoolYear = parsedYear
            }
        } catch (e: MySchoolHttpError) {
            if (e.code == 401 || e.code == 403) throw e
        } catch (_: Exception) {
            // Используем вычисленный учебный год
        }

        var className = ""
        var periods = JSONArray()
        try {
            val dm = datamart(studentId, listOf("student_classes" to schoolYear.toString()))
            val classes = dm["student_classes"]
            if (classes != null && classes.length() > 0) {
                val cls = classes.optJSONObject(classes.length() - 1)
                if (cls != null) {
                    val num = MySchoolFormatters.str(cls, "class_num")
                    val letter = MySchoolFormatters.str(cls, "class_letter")
                    val combined = "$num$letter".trim()
                    if (combined.isNotEmpty()) {
                        className = "$combined класс"
                    }
                    periods = normalizePeriods(cls.optJSONArray("periods"))
                }
            }
        } catch (e: MySchoolHttpError) {
            if (e.code == 401 || e.code == 403) throw e
        } catch (_: Exception) {
            // Классы и периоды могут быть временно недоступны
        }

        val fullName = "${MySchoolFormatters.str(student, "student_first_name")} ${MySchoolFormatters.str(student, "student_last_name")}".trim()
        val out = JSONObject()
            .put("epgu", true)
            .put("epguStudentId", studentId)
            .put("regionCode", regionCode)
            .put("role", resolvedRole)
            .put("name", fullName)
            .put("year", schoolYear)
            .put("className", className)
            .put("school", "")
            .put("periods", periods)

        store.saveProfile(out, expectedEpoch = sessionEpoch)
        return out
    }

    override fun schedule(profile: JSONObject, from: LocalDate, to: LocalDate): JSONArray {
        val studentId = profile.optString("epguStudentId")
        val regionCode = profile.optString("regionCode").ifEmpty { resolvedRegionCode }
        val items = mutableListOf<Pair<String, String>>()
        for (w in weekIntervals(from, to)) {
            items.add("student_lessons" to w)
            items.add("student_homeworks_materials" to w)
            items.add("student_marks" to w)
        }
        val dm = datamart(studentId, items, requiredTypes = setOf("student_lessons"), regionCode = regionCode)
        return parseSchedule(dm, studentId, from, to)
    }

    override fun homework(profile: JSONObject, from: LocalDate, to: LocalDate): JSONArray {
        val studentId = profile.optString("epguStudentId")
        val regionCode = profile.optString("regionCode").ifEmpty { resolvedRegionCode }
        val items = weekIntervals(from, to).map { "student_homeworks_materials" to it }
        val dm = datamart(
            studentId,
            items,
            requiredTypes = setOf("student_homeworks_materials"),
            regionCode = regionCode
        )
        val raw = dm["student_homeworks_materials"] ?: JSONArray()
        val out = JSONArray()
        for (i in 0 until raw.length()) {
            val obj = raw.optJSONObject(i) ?: continue
            val hw = parseHomeworkItem(obj)
            val due = MySchoolFormatters.parseDate(hw.optString("due"))
            if (due != null && (due.isBefore(from) || due.isAfter(to))) continue
            out.put(hw)
        }
        return out
    }

    override fun marks(profile: JSONObject): JSONArray {
        val studentId = profile.optString("epguStudentId")
        val regionCode = profile.optString("regionCode").ifEmpty { resolvedRegionCode }
        val today = LocalDate.now()
        val defaultYear = if (today.monthValue >= 9) today.year else today.year - 1
        val schoolYear = profile.optInt("year", defaultYear)
        val startDate = LocalDate.of(schoolYear, 9, 1)
        val items = mutableListOf<Pair<String, String>>()
        for (w in weekIntervals(startDate, today)) {
            items.add("student_marks" to w)
        }
        items.add("student_pmarks" to schoolYear.toString())
        items.add("student_ymarks" to schoolYear.toString())
        val dm = datamart(
            studentId,
            items,
            requiredTypes = setOf("student_marks"),
            regionCode = regionCode
        )
        return parseMarks(profile, dm, today)
    }

    private fun welcome(studentId: String, regionCode: String) {
        if (studentId.isEmpty() || regionCode.isEmpty()) return
        welcomeCalled = true
        val body = JSONObject()
            .put("student_id", studentId)
            .put("region", regionCode)
            .put("student_type", "school")
            .toString()
        runCatching {
            repeat(8) {
                val resp = rawAuthed("POST", "api/myschool/v1/datamart/welcome", body)
                if (resp.code != 202) return
                try {
                    Thread.sleep(2500L)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return
                }
            }
        }
    }

    private fun datamart(
        studentId: String,
        items: List<Pair<String, String>>,
        requiredTypes: Set<String> = emptySet(),
        regionCode: String = resolvedRegionCode,
        allowWelcomeRetry: Boolean = true
    ): Map<String, JSONArray> {
        if (studentId.isEmpty()) {
            throw MySchoolBadAnswer("Нет идентификатора ученика — выйдите и войдите снова")
        }
        val merger = DatamartMerger()
        val erroredTypes = LinkedHashSet<String>()
        var totalBlocks = 0
        var errorBlocks = 0

        var start = 0
        while (start < items.size) {
            val end = minOf(items.size, start + DATAMART_BATCH_SIZE)
            val payload = JSONArray()
            for (pair in items.subList(start, end)) {
                payload.put(
                    JSONObject()
                        .put("obj_type", pair.first)
                        .put("student_id", studentId)
                        .put("interval_id", pair.second)
                        .put("hash", JSONObject.NULL)
                )
            }

            var resp: HttpResp? = null
            for (attempt in 0 until DATAMART_POLL_RETRIES) {
                resp = rawAuthed("POST", "api/myschool/v1/datamart", payload.toString())
                if (resp.code != 202) break
                try {
                    Thread.sleep(DATAMART_POLL_DELAY_MS)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    break
                }
            }
            val finalResp = resp ?: throw MySchoolBadAnswer("Пустой ответ от витрины «Моей школы»")
            if (finalResp.code == 202) {
                throw MySchoolBadAnswer("«Моя школа» долго готовит данные (HTTP 202) — обновите через минуту")
            }
            if (finalResp.code !in 200..299) {
                throw MySchoolHttpError(finalResp.code, finalResp.body)
            }

            val blocks = MySchoolHttp.asList(MySchoolHttp.parseJson(finalResp.body), "data")
            for (bi in 0 until blocks.length()) {
                val block = blocks.optJSONObject(bi) ?: continue
                totalBlocks++
                val objType = MySchoolFormatters.str(block, "obj_type")
                val status = MySchoolFormatters.str(block, "data_status")
                if ("error".equals(status, ignoreCase = true)) {
                    errorBlocks++
                    if (objType.isNotEmpty()) erroredTypes.add(objType)
                    continue
                }
                merger.ingestBlock(block, bi)
            }
            start = end
        }

        if (totalBlocks > 0 && errorBlocks == totalBlocks) {
            if (allowWelcomeRetry && !welcomeCalled && regionCode.isNotEmpty()) {
                welcome(studentId, regionCode)
                return datamart(studentId, items, requiredTypes, regionCode, allowWelcomeRetry = false)
            }
            throw MySchoolBadAnswer(
                "«Моя школа» ответила data_status=error — данные региона ещё не готовы или не подключена витрина"
            )
        }
        val merged = merger.toMap()
        for (reqType in requiredTypes) {
            if (reqType in erroredTypes && (merged[reqType]?.length() ?: 0) == 0) {
                if (allowWelcomeRetry && !welcomeCalled && regionCode.isNotEmpty()) {
                    welcome(studentId, regionCode)
                    return datamart(studentId, items, requiredTypes, regionCode, allowWelcomeRetry = false)
                }
                throw MySchoolBadAnswer(
                    "«Моя школа» временно не отдала расписание (data_status=error) — попробуйте обновить через минуту"
                )
            }
        }

        return merged
    }

    private fun call(method: String, path: String, body: String?): Any? {
        val resp = rawAuthed(method, path, body)
        if (resp.code !in 200..299) {
            throw MySchoolHttpError(resp.code, resp.body)
        }
        return MySchoolHttp.parseJson(resp.body)
    }

    private fun rawAuthed(method: String, path: String, body: String?): HttpResp {
        val first = raw(method, path, body)
        if (first.code == 401 || first.code == 403) {
            if (refresh()) {
                return raw(method, path, body)
            }
        }
        return first
    }

    private fun raw(method: String, path: String, body: String?): HttpResp {
        val cookie = "u=${ses.optString("u")}; sp_session=${ses.optString("sp")}; acc_t=${ses.optString("acc")}"
        val url = "https://www.gosuslugi.ru/$path"
        val resp = http(method, url, body, if (body != null) "application/json" else null, cookie)
        var changed = false
        for ((k, v) in resp.cookies) {
            if (k == "sp_session" && v.isNotEmpty()) {
                ses.put("sp", v)
                changed = true
            } else if (k == "acc_t" && v.isNotEmpty()) {
                ses.put("acc", v)
                changed = true
            }
        }
        if (changed) {
            store.saveSession(ses.toString(), null, null, expectedEpoch = sessionEpoch)
        }
        return resp
    }

    private fun refresh(): Boolean {
        // Попытка 1: обновить сессию через createSession
        try {
            val req = JSONObject()
                .put("userId", ses.optString("u"))
                .put("accessToken", ses.optString("acc"))
                .put("entToken", ses.optString("ent"))
                .put("id", ses.optString("dev"))
                .put("name", deviceModel())
                .put("type", "Android")
                .toString()
            val resp = http(
                "POST",
                "https://www.gosuslugi.ru/auth-provider/mobile/v2/createSession",
                req,
                "application/json",
                null
            )
            val obj = MySchoolHttp.asObject(MySchoolHttp.parseJson(resp.body))
            val newSp = MySchoolFormatters.str(obj, "sessionId")
            if (newSp.isNotEmpty()) {
                ses.put("sp", newSp)
                val newAcc = MySchoolFormatters.str(obj, "accessToken")
                if (newAcc.isNotEmpty()) {
                    ses.put("acc", newAcc)
                }
                store.saveSession(ses.toString(), null, null, expectedEpoch = sessionEpoch)
                return true
            }
        } catch (_: Exception) {
            // Переходим к refresh_token
        }

        // Попытка 2: обмен refresh_token через ЕСИА
        val rt = ses.optString("rt")
        if (rt.isEmpty()) return false
        return try {
            val form = buildString {
                append("client_id=PGU&client_secret=")
                append(MySchoolHttp.urlEncode(ses.optString("sec")))
                append("&scope=")
                append(MySchoolHttp.urlEncode(ESIA_SCOPE))
                append("&state=")
                append(MySchoolHttp.urlEncode(ses.optString("st", UUID.randomUUID().toString())))
                append("&timestamp=")
                append(MySchoolHttp.urlEncode(ses.optString("tm")))
                append("&instanceId=")
                append(MySchoolHttp.urlEncode(ses.optString("ent")))
                append("&redirect_uri=")
                append(MySchoolHttp.urlEncode(REDIRECT_TUT_NICHEGO_NET))
                append("&grant_type=refresh_token&refresh_token=")
                append(MySchoolHttp.urlEncode(rt))
                append("&token_type=Bearer")
            }
            val resp = http(
                "POST",
                "https://esia.gosuslugi.ru/aas/oauth2/te",
                form,
                "application/x-www-form-urlencoded",
                null
            )
            val tokObj = MySchoolHttp.asObject(MySchoolHttp.parseJson(resp.body))
            saveTokens(ses, tokObj, rt)
            store.saveSession(ses.toString(), null, null, expectedEpoch = sessionEpoch)
            true
        } catch (_: Exception) {
            false
        }
    }

    companion object {
        private const val USER_AGENT = "mp_gosuslugi_android_school/5.3.0.486"
        private const val ESIA_SCOPE =
            "http://esia.gosuslugi.ru/usr_inf?mode=w http://esia.gosuslugi.ru/usr_sec?mode=w"
        const val REDIRECT_SCHEME_URI = "gosuslugi-school://delegatedauth"
        private const val REDIRECT_TUT_NICHEGO_NET = "https://www.gosuslugi.ru/tut-nichego-net"
        private const val PKCE_CHARS =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~"
        private const val DATAMART_BATCH_SIZE = 25
        private const val DATAMART_POLL_RETRIES = 12
        private const val DATAMART_POLL_DELAY_MS = 2500L

        fun beginAuth(): JSONObject {
            val dev = UUID.randomUUID().toString()
            val ent = buildEntToken(dev)
            val pending = JSONObject()
                .put("dev", dev)
                .put("ent", ent)

            // Прогреваем trm/ping
            runCatching {
                http(
                    "GET",
                    "https://esia.gosuslugi.ru/esia-rs/api/public/v1/trm/ping?deviceId=${Uri.encode(ent)}",
                    null,
                    null,
                    null
                )
            }

            val signBody = JSONObject()
                .put("scope", ESIA_SCOPE)
                .put("client_id", "PGU")
                .toString()
            val signResp = http(
                "POST",
                "https://www.gosuslugi.ru/auth-provider/mobile/sign",
                signBody,
                "application/json",
                null
            )
            val signObj = MySchoolHttp.asObject(MySchoolHttp.parseJson(signResp.body))
            val secret = MySchoolFormatters.str(signObj, "secret")
            val time = MySchoolFormatters.str(signObj, "time")
            val stateMarker = MySchoolFormatters.str(signObj, "stateMarker")
                .ifEmpty { UUID.randomUUID().toString() }

            if (secret.isEmpty() || time.isEmpty()) {
                throw MySchoolBadAnswer("Госуслуги не выдали подпись для входа (auth-provider/mobile/sign)")
            }

            val verifier = generatePkceVerifier()
            val challenge = pkceChallenge(verifier)
            pending
                .put("sec", secret)
                .put("tm", time)
                .put("st", stateMarker)
                .put("ver", verifier)

            val encodedTs = time.replace("+", "%2B").replace(" ", "+")
            val authUrl = buildString {
                append("https://esia.gosuslugi.ru/aas/oauth2/fc?client_id=PGU&client_secret=")
                append(Uri.encode(secret))
                append("&redirect_uri=")
                append(Uri.encode(REDIRECT_SCHEME_URI))
                append("&scope=")
                append(ESIA_SCOPE.replace(" ", "%20"))
                append("&response_type=fat_code&state=")
                append(Uri.encode(stateMarker))
                append("&timestamp=")
                append(encodedTs)
                append("&code_challenge=")
                append(Uri.encode(challenge))
                append("&code_challenge_method=S256&instanceId=")
                append(Uri.encode(ent))
            }
            pending.put("url", authUrl)
            return pending
        }

        fun finishAuth(pending: JSONObject, redirectUri: Uri): JSONObject {
            val err = redirectUri.getQueryParameter("error")
            if (!err.isNullOrEmpty()) {
                val desc = redirectUri.getQueryParameter("error_description")
                val suffix = if (!desc.isNullOrEmpty()) " ($desc)" else ""
                throw MySchoolBadAnswer("ЕСИА отказала во входе: $err$suffix")
            }

            val code = redirectUri.getQueryParameter("fat_code")
                ?: redirectUri.getQueryParameter("code")
            if (code.isNullOrEmpty()) {
                throw MySchoolBadAnswer("ЕСИА не вернула код авторизации")
            }
            val state = redirectUri.getQueryParameter("state") ?: pending.optString("st")

            val form = buildString {
                append("client_id=PGU&client_secret=")
                append(MySchoolHttp.urlEncode(pending.getString("sec")))
                append("&scope=")
                append(MySchoolHttp.urlEncode(ESIA_SCOPE))
                append("&state=")
                append(MySchoolHttp.urlEncode(state))
                append("&timestamp=")
                append(MySchoolHttp.urlEncode(pending.getString("tm")))
                append("&instanceId=")
                append(MySchoolHttp.urlEncode(pending.getString("ent")))
                append("&redirect_uri=")
                append(MySchoolHttp.urlEncode(REDIRECT_TUT_NICHEGO_NET))
                append("&fat_code=")
                append(MySchoolHttp.urlEncode(code))
                append("&grant_type=fat_code&token_type=Bearer&terminal_name=")
                append(MySchoolHttp.urlEncode(deviceModel()))
                append("&terminal_type=Android&code_verifier=")
                append(MySchoolHttp.urlEncode(pending.getString("ver")))
            }

            val tokenResp = http(
                "POST",
                "https://esia.gosuslugi.ru/aas/oauth2/te",
                form,
                "application/x-www-form-urlencoded",
                null
            )
            val tokObj = MySchoolHttp.asObject(MySchoolHttp.parseJson(tokenResp.body))
            val session = JSONObject()
                .put("dev", pending.optString("dev"))
                .put("ent", pending.optString("ent"))
                .put("sec", pending.optString("sec"))
                .put("tm", pending.optString("tm"))
                .put("st", state)
            saveTokens(session, tokObj, "")
            return session
        }

        private fun saveTokens(session: JSONObject, tokObj: JSONObject, fallbackRefresh: String) {
            val acc = MySchoolFormatters.str(tokObj, "access_token")
            if (acc.isEmpty()) {
                throw MySchoolBadAnswer("ЕСИА не вернула токен доступа")
            }
            val rt = MySchoolFormatters.str(tokObj, "refresh_token").ifEmpty { fallbackRefresh }
            var oid = MySchoolFormatters.str(tokObj, "oid")
            if (oid.isEmpty()) {
                val jwt = MySchoolHttp.decodeJwtPayload(acc)
                oid = jwt.optString("urn:esia:sbj_id", jwt.optString("sub", ""))
            }
            if (oid.isEmpty()) {
                oid = session.optString("u")
            }
            val expires = tokObj.optLong("expires_in", 3600L)

            val saveReq = JSONObject()
                .put("id", session.optString("dev"))
                .put("userId", oid)
                .put("name", deviceModel())
                .put("expires", expires)
                .put("accessToken", acc)
                .put("type", "Android")
                .put("refreshToken", rt)
                .put("entToken", session.optString("ent"))
                .toString()

            val saveResp = http(
                "POST",
                "https://www.gosuslugi.ru/auth-provider/mobile/saveToken",
                saveReq,
                "application/json",
                null
            )
            val saveObj = MySchoolHttp.asObject(MySchoolHttp.parseJson(saveResp.body))
            val sp = MySchoolFormatters.str(saveObj, "sessionId")
            if (sp.isEmpty()) {
                throw MySchoolBadAnswer("Госуслуги не создали сессию (saveToken без sessionId)")
            }
            val finalAcc = MySchoolFormatters.str(saveObj, "accessToken").ifEmpty { acc }
            session
                .put("u", oid)
                .put("sp", sp)
                .put("acc", finalAcc)
                .put("rt", rt)
        }

        private fun buildEntToken(deviceId: String): String {
            val json = JSONObject()
                .put("persistent", JSONObject().put("device_id", deviceId))
                .put("rnd_id", UUID.randomUUID().toString())
                .put("app_name", "MP_SCHOOL")
                .put("phone_model", deviceModel())
                .put("os_type", "android")
                .put("os_version", Build.VERSION.RELEASE ?: "14")
                .toString()
            return Base64.encodeToString(json.toByteArray(StandardCharsets.UTF_8), Base64.NO_WRAP)
        }

        private fun deviceModel(): String =
            Build.MODEL?.takeIf { it.isNotBlank() } ?: "Android"

        private fun generatePkceVerifier(): String {
            val rnd = SecureRandom()
            val sb = StringBuilder(43)
            repeat(43) {
                sb.append(PKCE_CHARS[rnd.nextInt(PKCE_CHARS.length)])
            }
            return sb.toString()
        }

        private fun pkceChallenge(verifier: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(verifier.toByteArray(StandardCharsets.US_ASCII))
            return Base64.encodeToString(
                digest,
                Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
            )
        }

        fun http(
            method: String,
            url: String,
            body: String?,
            contentType: String?,
            cookie: String?
        ): HttpResp {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 20_000
                readTimeout = 30_000
                requestMethod = method
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", USER_AGENT)
                setRequestProperty("Accept", "application/json")
                if (!cookie.isNullOrEmpty()) {
                    setRequestProperty("Cookie", cookie)
                }
            }
            try {
                if (body != null) {
                    conn.doOutput = true
                    conn.setRequestProperty("Content-Type", contentType ?: "application/json")
                    conn.outputStream.use { os ->
                        os.write(body.toByteArray(StandardCharsets.UTF_8))
                    }
                }
                val code = conn.responseCode
                val stream = if (code >= 400) conn.errorStream else conn.inputStream
                val respBody = stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }.orEmpty()

                val cookies = LinkedHashMap<String, String>()
                conn.headerFields?.forEach { (k, values) ->
                    if (k != null && k.equals("Set-Cookie", ignoreCase = true)) {
                        values.forEach { header ->
                            val firstPair = header.substringBefore(';').trim()
                            val eq = firstPair.indexOf('=')
                            if (eq > 0) {
                                cookies[firstPair.substring(0, eq).trim()] =
                                    firstPair.substring(eq + 1).trim()
                            }
                        }
                    }
                }
                MySchoolHttp.log(method, url, code, respBody)
                return HttpResp(code, respBody, cookies)
            } finally {
                conn.disconnect()
            }
        }

        internal fun weekIntervalId(date: LocalDate): String {
            val wf = WeekFields.of(Locale.forLanguageTag("ru-RU"))
            val week = date.get(wf.weekOfWeekBasedYear())
            val year = date.get(wf.weekBasedYear())
            val prefix = if (week < 10) "0" else ""
            return "$prefix$week$year"
        }

        internal fun weekIntervals(from: LocalDate, to: LocalDate): List<String> {
            val set = LinkedHashSet<String>()
            var d = from
            while (!d.isAfter(to)) {
                set.add(weekIntervalId(d))
                d = d.plusDays(1)
            }
            return set.toList()
        }

        internal fun parseWeight(raw: String?): Int {
            if (raw.isNullOrBlank()) return 1
            val v = raw.trim().replace(',', '.').toDoubleOrNull() ?: return 1
            return Math.round(v).toInt().coerceAtLeast(1)
        }

        internal fun markValue(obj: JSONObject, studentId: String): String {
            var v = MySchoolFormatters.str(obj, "mark_value1").trim()
            if (v.isEmpty()) {
                val tests = obj.optJSONArray("students_test")
                if (tests != null) {
                    for (i in 0 until tests.length()) {
                        val t = tests.optJSONObject(i) ?: continue
                        val sid = MySchoolFormatters.str(t, "student_id")
                        if (studentId.isEmpty() || sid == studentId) {
                            v = MySchoolFormatters.str(t, "mark_value1").trim()
                            if (v.isNotEmpty()) break
                        }
                    }
                }
            }
            if (v.isEmpty()) {
                v = MySchoolFormatters.str(obj, "mark_value2").trim()
            }
            return v
        }

        internal fun normalizePeriods(raw: JSONArray?): JSONArray {
            val out = JSONArray()
            if (raw == null) return out
            for (i in 0 until raw.length()) {
                val p = raw.optJSONObject(i) ?: continue
                val id = MySchoolFormatters.str(p, "period_id")
                if (id.isEmpty()) continue
                out.put(
                    JSONObject()
                        .put("id", id)
                        .put("title", periodTitle(p))
                        .put("start", MySchoolFormatters.str(p, "period_start_date"))
                        .put("end", MySchoolFormatters.str(p, "period_end_date"))
                )
            }
            return out
        }

        internal fun periodTitle(p: JSONObject): String {
            val pid = MySchoolFormatters.str(p, "period_id")
            val dash = pid.lastIndexOf('-')
            if (dash >= 0 && dash + 1 < pid.length) {
                val tail = pid.substring(dash + 1).trim()
                if (tail.matches(Regex(".*[А-Яа-яЁё].*"))) return tail
            }
            val num = MySchoolFormatters.str(p, "period_num")
            val typeStr = listOf(
                "period_type_code",
                "period_type_descrioption",
                "period_type_description",
                "period_type_value"
            ).firstNotNullOfOrNull { key ->
                MySchoolFormatters.str(p, key).lowercase(Locale.ROOT).takeIf { it.isNotEmpty() }
            }.orEmpty()

            return when {
                typeStr.contains("trimester") || typeStr.contains("триместр") -> "$num триместр".trim()
                typeStr.contains("quarter") || typeStr.contains("четв") -> "$num четверть".trim()
                typeStr.contains("half") || typeStr.contains("semester") || typeStr.contains("полуг") -> "$num полугодие".trim()
                typeStr.contains("modul") -> "$num модуль".trim()
                typeStr.matches(Regex(".*[а-я].*")) -> "$num $typeStr".trim()
                num.isNotEmpty() -> "Период $num"
                else -> "Период"
            }
        }

        internal fun currentPeriod(
            periods: JSONArray?,
            marks: JSONArray?,
            studentId: String,
            today: LocalDate
        ): JSONObject? {
            if (periods == null || periods.length() == 0) return null
            var best: JSONObject? = null
            var bestCount = -1
            var bestDays = -1L

            var mostRecentEnded: JSONObject? = null
            var mostRecentEndDate: LocalDate? = null
            var earliestUpcoming: JSONObject? = null
            var earliestStartDate: LocalDate? = null

            for (i in 0 until periods.length()) {
                val p = periods.optJSONObject(i) ?: continue
                val start = MySchoolFormatters.parseDate(MySchoolFormatters.str(p, "start")) ?: continue
                val end = MySchoolFormatters.parseDate(MySchoolFormatters.str(p, "end")) ?: continue
                if (end.isBefore(today)) {
                    if (mostRecentEndDate == null || end.isAfter(mostRecentEndDate)) {
                        mostRecentEndDate = end
                        mostRecentEnded = p
                    }
                    continue
                }
                if (start.isAfter(today)) {
                    if (earliestStartDate == null || start.isBefore(earliestStartDate)) {
                        earliestStartDate = start
                        earliestUpcoming = p
                    }
                    continue
                }

                val pid = MySchoolFormatters.str(p, "id")
                var count = 0
                if (marks != null && pid.isNotEmpty()) {
                    for (j in 0 until marks.length()) {
                        val m = marks.optJSONObject(j) ?: continue
                        if (pid == MySchoolFormatters.str(m, "period_id") &&
                            markValue(m, studentId).isNotEmpty()
                        ) {
                            count++
                        }
                    }
                }
                val days = ChronoUnit.DAYS.between(start, end)
                val better = best == null ||
                    count > bestCount ||
                    (count == bestCount && (bestDays < 0 || days < bestDays))
                if (better) {
                    best = p
                    bestCount = count
                    bestDays = days
                }
            }
            return best ?: mostRecentEnded ?: earliestUpcoming ?: periods.optJSONObject(periods.length() - 1)
        }

        internal fun parseSchedule(
            dm: Map<String, JSONArray>,
            studentId: String,
            from: LocalDate,
            to: LocalDate
        ): JSONArray {
            val hwByLesson = LinkedHashMap<String, StringBuilder>()
            val hwArr = dm["student_homeworks_materials"]
            if (hwArr != null) {
                for (i in 0 until hwArr.length()) {
                    val o = hwArr.optJSONObject(i) ?: continue
                    val lid = MySchoolFormatters.str(o, "ready_lesson_id")
                    val desc = MySchoolFormatters.str(o, "description")
                    if (lid.isNotEmpty() && desc.isNotEmpty()) {
                        val sb = hwByLesson.getOrPut(lid) { StringBuilder() }
                        if (sb.isNotEmpty()) sb.append('\n')
                        sb.append(desc)
                    }
                }
            }

            val marksByLesson = LinkedHashMap<String, JSONArray>()
            val marksArr = deduplicateRawMarks(dm["student_marks"], studentId)
            for (i in 0 until marksArr.length()) {
                val o = marksArr.optJSONObject(i) ?: continue
                val lid = MySchoolFormatters.str(o, "lesson_id")
                val v = markValue(o, studentId)
                if (lid.isNotEmpty() && v.isNotEmpty()) {
                    val arr = marksByLesson.getOrPut(lid) { JSONArray() }
                    arr.put(
                        JSONObject()
                            .put("value", v)
                            .put("weight", parseWeight(MySchoolFormatters.str(o, "weight")))
                    )
                }
            }

            val list = ArrayList<JSONObject>()
            val lessonsArr = dm["student_lessons"]
            if (lessonsArr != null) {
                for (i in 0 until lessonsArr.length()) {
                    val o = lessonsArr.optJSONObject(i) ?: continue
                    val startRaw = MySchoolFormatters.str(o, "start_datetime").replace(' ', 'T')
                    val d = MySchoolFormatters.parseDate(startRaw) ?: continue
                    if (d.isBefore(from) || d.isAfter(to)) continue

                    val lid = MySchoolFormatters.str(o, "lesson_id")
                    val endRaw = MySchoolFormatters.str(o, "end_datetime").replace(' ', 'T')
                    val subject = MySchoolFormatters.str(o, "subject_name").ifEmpty { "Урок" }
                    var room = listOf(
                        "room",
                        "room_number",
                        "room_name",
                        "cabinet",
                        "cabinet_name",
                        "audience",
                        "classroom"
                    ).firstNotNullOfOrNull { key ->
                        MySchoolFormatters.str(o, key).trim().takeIf { !ScheduleRepository.isPlaceholderRoom(it) }
                    }.orEmpty()
                    if (o.optBoolean("is_distant", false)) {
                        room = if (ScheduleRepository.isPlaceholderRoom(room)) "дистанционно" else "$room · дистанционно"
                    }
                    val firstPat = "${MySchoolFormatters.str(o, "firstname")} ${MySchoolFormatters.str(o, "patronymic")}".trim()
                    val teacher = firstPat.ifEmpty { MySchoolFormatters.str(o, "lastname") }
                    val cancelled = o.has("active") && !o.optBoolean("active", true)

                    list.add(
                        JSONObject()
                            .put("date", d.toString())
                            .put("start", MySchoolFormatters.hhmm(startRaw))
                            .put("end", MySchoolFormatters.hhmm(endRaw))
                            .put("subject", subject)
                            .put("room", room)
                            .put("teacher", teacher)
                            .put("lesson", true)
                            .put("cancelled", cancelled)
                            .put("replaced", false)
                            .put("hw", hwByLesson[lid]?.toString().orEmpty())
                            .put("marks", marksByLesson[lid] ?: JSONArray())
                    )
                }
            }

            list.sortWith(compareBy<JSONObject> { it.optString("date") }.thenBy { it.optString("start") })
            return JSONArray().apply { list.forEach { put(it) } }
        }

        internal fun parseHomeworkItem(raw: JSONObject): JSONObject {
            val subject = MySchoolFormatters.str(raw, "subject_name").ifEmpty { "Предмет" }
            val text = MySchoolFormatters.str(raw, "description")
            val dueRaw = MySchoolFormatters.str(raw, "plan_ready_date")
            val due = if (dueRaw.length >= 10) dueRaw.substring(0, 10) else dueRaw
            val assignedRaw = MySchoolFormatters.str(raw, "create_datetime")
            val assigned = if (assignedRaw.length >= 10) assignedRaw.substring(0, 10) else ""
            val hwIdStr = MySchoolFormatters.str(raw, "homeworks_id")
            val id = if (hwIdStr.matches(Regex("\\d{1,17}"))) {
                hwIdStr.toLong()
            } else {
                hwIdStr.hashCode().toLong()
            }

            val links = JSONArray()
            val materials = raw.optJSONArray("materials")
            if (materials != null) {
                for (i in 0 until materials.length()) {
                    val m = materials.optJSONObject(i) ?: continue
                    val link = MySchoolFormatters.str(m, "link")
                    if (link.isNotEmpty()) {
                        val name = MySchoolFormatters.str(m, "name").ifEmpty { "Файл" }
                        links.put(JSONObject().put("title", name).put("url", link))
                    }
                }
            }
            val additional = raw.optJSONArray("additional_content")
            if (additional != null) {
                for (i in 0 until additional.length()) {
                    val a = additional.optJSONObject(i) ?: continue
                    val url = MySchoolFormatters.str(a, "material_url")
                    if (url.isNotEmpty()) {
                        val name = MySchoolFormatters.str(a, "material_name").ifEmpty { "Материал" }
                        links.put(JSONObject().put("title", name).put("url", url))
                    }
                }
            }

            return JSONObject()
                .put("subject", subject)
                .put("text", text)
                .put("due", due)
                .put("assigned", assigned)
                .put("done", false)
                .put("id", id)
                .put("lessonId", MySchoolFormatters.str(raw, "ready_lesson_id"))
                .put("links", links)
        }

        internal fun parseMarks(
            profile: JSONObject,
            dm: Map<String, JSONArray>,
            today: LocalDate
        ): JSONArray {
            val studentId = profile.optString("epguStudentId")
            val periods = profile.optJSONArray("periods")
            val rawMarks = deduplicateRawMarks(dm["student_marks"], studentId)
            val curPeriod = currentPeriod(periods, rawMarks, studentId, today)
            val curPeriodId = MySchoolFormatters.str(curPeriod, "id")
            val curPeriodTitle = MySchoolFormatters.str(curPeriod, "title")

            val periodTitleById = LinkedHashMap<String, String>()
            if (periods != null) {
                for (i in 0 until periods.length()) {
                    val p = periods.optJSONObject(i) ?: continue
                    periodTitleById[MySchoolFormatters.str(p, "id")] = MySchoolFormatters.str(p, "title")
                }
            }

            val subjects = LinkedHashMap<String, JSONObject>()
            fun subjectObj(name: String): JSONObject {
                val safe = name.ifEmpty { "Предмет" }
                return subjects.getOrPut(safe) {
                    JSONObject()
                        .put("subject", safe)
                        .put("average", "")
                        .put("period", curPeriodTitle)
                        .put("periodMark", "")
                        .put("yearMark", "")
                        .put("dynamic", "")
                        .put("marks", JSONArray())
                        .put("allMarks", JSONArray())
                }
            }

            if (rawMarks != null) {
                for (i in 0 until rawMarks.length()) {
                    val m = rawMarks.optJSONObject(i) ?: continue
                    val v = markValue(m, studentId)
                    if (v.isEmpty()) continue
                    val subj = subjectObj(MySchoolFormatters.str(m, "subject_name"))
                    val pid = MySchoolFormatters.str(m, "period_id")
                    val form = MySchoolFormatters.str(m, "work_name")
                        .ifEmpty { MySchoolFormatters.str(m, "work_kind") }
                    val entry = JSONObject()
                        .put("value", v)
                        .put("weight", parseWeight(MySchoolFormatters.str(m, "weight")))
                        .put("date", MySchoolFormatters.str(m, "mark_date"))
                        .put("form", form)
                        .put("comment", MySchoolFormatters.str(m, "comment"))
                        .put("exam", false)
                        .put("period", periodTitleById[pid] ?: "")
                    subj.getJSONArray("allMarks").put(entry)
                    if (curPeriodId.isEmpty() || pid == curPeriodId || pid.isEmpty()) {
                        subj.getJSONArray("marks").put(entry)
                    }
                }
            }

            val pmarks = dm["student_pmarks"]
            if (pmarks != null) {
                for (i in 0 until pmarks.length()) {
                    val item = pmarks.optJSONObject(i) ?: continue
                    val nested = item.optJSONArray("periods")
                    if (nested != null && nested.length() > 0) {
                        for (j in 0 until nested.length()) {
                            val np = nested.optJSONObject(j) ?: continue
                            val pid = MySchoolFormatters.str(np, "period_id")
                            val fact = MySchoolFormatters.str(np, "fact")
                            val sName = MySchoolFormatters.str(np, "subject_name")
                                .ifEmpty { MySchoolFormatters.str(item, "subject_name") }
                            if (fact.isNotEmpty() && (curPeriodId.isEmpty() || pid == curPeriodId)) {
                                subjectObj(sName).put("periodMark", fact)
                            }
                        }
                    } else {
                        val pid = MySchoolFormatters.str(item, "period_id")
                        val fact = MySchoolFormatters.str(item, "fact")
                        val sName = MySchoolFormatters.str(item, "subject_name")
                        if (fact.isNotEmpty() && (curPeriodId.isEmpty() || pid == curPeriodId)) {
                            subjectObj(sName).put("periodMark", fact)
                        }
                    }
                }
            }

            val ymarks = dm["student_ymarks"]
            if (ymarks != null) {
                for (i in 0 until ymarks.length()) {
                    val item = ymarks.optJSONObject(i) ?: continue
                    val sName = MySchoolFormatters.str(item, "subject_name")
                    val ym = MySchoolFormatters.str(item, "final_fact")
                        .ifEmpty { MySchoolFormatters.str(item, "fact") }
                    if (sName.isNotEmpty() && ym.isNotEmpty()) {
                        subjectObj(sName).put("yearMark", ym)
                    }
                }
            }

            val out = JSONArray()
            for (subj in subjects.values) {
                val sortedMarks = sortMarksByDate(subj.getJSONArray("marks"))
                val sortedAll = sortMarksByDate(subj.getJSONArray("allMarks"))
                subj.put("marks", sortedMarks)
                subj.put("allMarks", sortedAll)
                val targetForAvg = if (sortedMarks.length() > 0) sortedMarks else sortedAll
                subj.put("average", MySchoolFormatters.computeWeightedAverage(targetForAvg))
                if (curPeriodTitle.isNotEmpty()) {
                    subj.put("period", curPeriodTitle)
                }
                out.put(subj)
            }
            return out
        }

        internal fun deduplicateRawMarks(rawMarks: JSONArray?, studentId: String): JSONArray {
            val out = JSONArray()
            if (rawMarks == null || rawMarks.length() == 0) return out
            val seenIds = HashSet<String>()
            val seenCellKeys = HashSet<String>()
            val seenTimestampKeys = HashSet<String>()

            for (i in 0 until rawMarks.length()) {
                val m = rawMarks.optJSONObject(i) ?: continue
                if (isDeletedMarkRecord(m)) continue
                val v = markValue(m, studentId)
                if (v.isEmpty()) continue

                val ids = extractMarkIdentityTokens(m)
                if (ids.any { it in seenIds }) continue

                val lessonId = MySchoolFormatters.str(m, "lesson_id").trim()
                val workId = listOf("work_id", "lesson_work_id", "control_form_id", "task_id")
                    .firstNotNullOfOrNull { key -> MySchoolFormatters.str(m, key).trim().takeIf { it.isNotEmpty() } }
                    .orEmpty()
                val date10 = MySchoolFormatters.str(m, "mark_date").take(10)
                val weight = parseWeight(MySchoolFormatters.str(m, "weight"))
                val form = MySchoolFormatters.str(m, "work_name")
                    .ifEmpty { MySchoolFormatters.str(m, "work_kind") }
                    .trim()
                    .lowercase(Locale.ROOT)
                val comment = MySchoolFormatters.str(m, "comment").trim().lowercase(Locale.ROOT)
                val subjKey = MySchoolFormatters.subjectMergeKey(MySchoolFormatters.str(m, "subject_name"))
                    .ifEmpty { MySchoolFormatters.normalizeSubjectName(MySchoolFormatters.str(m, "subject_name")) }
                val periodId = MySchoolFormatters.str(m, "period_id").trim()

                // Одна и та же ячейка (урок + работа) не может содержать две копии одной оценки
                val cellKey = if (lessonId.isNotEmpty() && workId.isNotEmpty()) {
                    "cell:$lessonId|$workId|$date10|$v|$weight|$form|$comment"
                } else {
                    null
                }
                if (cellKey != null && cellKey in seenCellKeys) continue

                // Ре-импорт/зеркалирование одной оценки в ту же секунду создания (create_datetime)
                val createdAt = listOf("create_datetime", "created_at", "mark_create_datetime")
                    .firstNotNullOfOrNull { key -> MySchoolFormatters.str(m, key).trim().takeIf { it.length >= 16 } }
                    .orEmpty()
                val tsKey = if (createdAt.isNotEmpty()) {
                    "ts:$subjKey|$periodId|$date10|$v|$weight|$form|$comment|$createdAt"
                } else {
                    null
                }
                if (tsKey != null && tsKey in seenTimestampKeys) continue

                ids.forEach { seenIds.add(it) }
                cellKey?.let { seenCellKeys.add(it) }
                tsKey?.let { seenTimestampKeys.add(it) }
                out.put(m)
            }
            return out
        }

        private fun isDeletedMarkRecord(rec: JSONObject): Boolean {
            if ("delete".equals(MySchoolFormatters.str(rec, "obj_action"), ignoreCase = true)) return true
            if (rec.optBoolean("deleted", false) || rec.optBoolean("is_deleted", false)) return true
            if (rec.has("active") && !rec.optBoolean("active", true)) return true
            return false
        }

        private fun extractMarkIdentityTokens(rec: JSONObject): List<String> {
            val tokens = ArrayList<String>(3)
            val mId = MySchoolFormatters.str(rec, "marks_id").trim()
                .ifEmpty { MySchoolFormatters.str(rec, "mark_id").trim() }
            if (mId.isNotEmpty()) tokens.add("m:$mId")
            val oId = MySchoolFormatters.str(rec, "object_id").trim()
            if (oId.isNotEmpty()) tokens.add("o:$oId")
            if (tokens.isEmpty()) {
                val id = MySchoolFormatters.str(rec, "id").trim()
                if (id.isNotEmpty()) tokens.add("i:$id")
            }
            return tokens
        }

        private fun sortMarksByDate(arr: JSONArray): JSONArray {
            val list = ArrayList<JSONObject>(arr.length())
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let { list.add(it) }
            }
            list.sortBy { it.optString("date") }
            return JSONArray().apply { list.forEach { put(it) } }
        }
    }

    internal class DatamartMerger {
        private class Bucket {
            val records = LinkedHashMap<String, JSONObject>()
            val aliasToCanonical = HashMap<String, String>()
            val canonicalToAliases = HashMap<String, MutableSet<String>>()

            fun removeCanonical(canonical: String) {
                records.remove(canonical)
                canonicalToAliases.remove(canonical)?.forEach { aliasToCanonical.remove(it) }
            }
        }

        private val buckets = LinkedHashMap<String, Bucket>()

        fun ingestBlock(block: JSONObject, blockIndex: Int) {
            val objType = MySchoolFormatters.str(block, "obj_type")
            val dataArr = block.optJSONArray("data") ?: return
            val bucket = buckets.getOrPut(objType) { Bucket() }
            val blockFallbackCounts = HashMap<String, Int>()
            val isMarks = objType.contains("marks") && !objType.contains("pmarks") && !objType.contains("ymarks")

            for (di in 0 until dataArr.length()) {
                val rec = dataArr.optJSONObject(di) ?: continue
                val ids = extractAliases(objType, rec, isMarks)
                val effectiveIds = if (ids.isNotEmpty()) {
                    ids
                } else {
                    listOf(fallbackKey(isMarks, rec, bucket.records.size, blockIndex, di, blockFallbackCounts))
                }

                val matchedCanonicals = LinkedHashSet<String>()
                for (alias in effectiveIds) {
                    bucket.aliasToCanonical[alias]?.let { matchedCanonicals.add(it) }
                }

                val action = MySchoolFormatters.str(rec, "obj_action")
                val isDelete = "delete".equals(action, ignoreCase = true) ||
                    (isMarks && isDeletedMarkRecord(rec))
                if (isDelete) {
                    matchedCanonicals.forEach { bucket.removeCanonical(it) }
                    continue
                }

                val canonical = matchedCanonicals.firstOrNull() ?: effectiveIds.first()
                if (matchedCanonicals.size > 1) {
                    // Если ранее запись попала под разными ключами (marks_id vs object_id), сливаем в один
                    val mergedAliases = bucket.canonicalToAliases.getOrPut(canonical) { LinkedHashSet() }
                    matchedCanonicals.drop(1).forEach { extra ->
                        bucket.records.remove(extra)
                        bucket.canonicalToAliases.remove(extra)?.forEach { a ->
                            mergedAliases.add(a)
                            bucket.aliasToCanonical[a] = canonical
                        }
                    }
                }

                bucket.records[canonical] = rec
                val aliasSet = bucket.canonicalToAliases.getOrPut(canonical) { LinkedHashSet() }
                effectiveIds.forEach { alias ->
                    aliasSet.add(alias)
                    bucket.aliasToCanonical[alias] = canonical
                }
            }
        }

        fun toMap(): Map<String, JSONArray> {
            val out = LinkedHashMap<String, JSONArray>(buckets.size)
            for ((objType, bucket) in buckets) {
                val arr = JSONArray()
                bucket.records.values.forEach { arr.put(it) }
                out[objType] = arr
            }
            return out
        }

        private fun extractAliases(objType: String, rec: JSONObject, isMarks: Boolean): List<String> {
            val out = ArrayList<String>(3)
            if (isMarks) {
                out.addAll(extractMarkIdentityTokens(rec))
                return out
            }
            val mId = MySchoolFormatters.str(rec, "marks_id").trim()
            if (mId.isNotEmpty()) out.add("m:$mId")
            if (objType.contains("lessons")) {
                val lId = MySchoolFormatters.str(rec, "lesson_id").trim()
                if (lId.isNotEmpty()) out.add("l:$lId")
            }
            val oId = MySchoolFormatters.str(rec, "object_id").trim()
            if (oId.isNotEmpty()) out.add("o:$oId")
            val hId = MySchoolFormatters.str(rec, "homeworks_id").trim()
            if (hId.isNotEmpty()) out.add("h:$hId")
            return out
        }

        private fun fallbackKey(
            isMarks: Boolean,
            rec: JSONObject,
            bucketSize: Int,
            blockIndex: Int,
            itemIndex: Int,
            blockCounts: MutableMap<String, Int>
        ): String {
            if (!isMarks) return "#${bucketSize}_${blockIndex}_${itemIndex}"
            val base = listOf(
                MySchoolFormatters.str(rec, "lesson_id").trim(),
                MySchoolFormatters.str(rec, "subject_name").trim().lowercase(Locale.ROOT),
                MySchoolFormatters.str(rec, "period_id").trim(),
                MySchoolFormatters.str(rec, "mark_date").take(10),
                MySchoolFormatters.str(rec, "mark_value1").trim(),
                MySchoolFormatters.str(rec, "mark_value2").trim(),
                rec.optJSONArray("students_test")?.toString().orEmpty(),
                MySchoolFormatters.str(rec, "weight").trim(),
                MySchoolFormatters.str(rec, "work_name").trim().lowercase(Locale.ROOT),
                MySchoolFormatters.str(rec, "work_kind").trim().lowercase(Locale.ROOT),
                MySchoolFormatters.str(rec, "comment").trim().lowercase(Locale.ROOT)
            ).joinToString("|")
            val occ = blockCounts[base] ?: 0
            blockCounts[base] = occ + 1
            return "fb:$base#$occ"
        }
    }
}
