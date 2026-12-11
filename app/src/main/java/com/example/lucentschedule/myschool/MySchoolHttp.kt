package com.example.lucentschedule.myschool

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.URLEncoder
import java.net.UnknownHostException
import java.nio.charset.StandardCharsets
import javax.net.ssl.SSLException

class MySchoolHttpError(val code: Int, val body: String) :
    Exception("HTTP $code")

class MySchoolBadAnswer(message: String) : Exception(message)

object MySchoolHttp {

    private const val MAX_LOG_LINES = 80
    private val logBuffer = ArrayDeque<String>(MAX_LOG_LINES)
    private val secretPatterns = listOf(
        Regex("""("?(?:access_token|refresh_token|accessToken|refreshToken|sessionId|acc|rt|sp|secret|client_secret)"?\s*[:=]\s*"?)([^"&,\s}]+)""", RegexOption.IGNORE_CASE),
        Regex("""((?:fat_code|code|aupd_token|auth_token|mes_session|sp_session|acc_t)=)([^&;\s]+)""", RegexOption.IGNORE_CASE),
        Regex("""(Bearer\s+)([A-Za-z0-9._\-]+)""", RegexOption.IGNORE_CASE)
    )

    @Synchronized
    fun clearLog() {
        logBuffer.clear()
    }

    @Synchronized
    fun log(method: String, url: String, code: Int, body: String?) {
        val safeUrl = maskSecrets(url)
        val preview = maskSecrets(body.orEmpty().replace('\n', ' ').take(220))
        val line = "$method $safeUrl -> $code | $preview"
        if (logBuffer.size >= MAX_LOG_LINES) {
            logBuffer.removeFirst()
        }
        logBuffer.addLast(line)
    }

    @Synchronized
    fun debugLog(): String = logBuffer.joinToString("\n")

    internal fun maskSecrets(raw: String): String {
        var result = raw
        for (regex in secretPatterns) {
            result = regex.replace(result) { match ->
                "${match.groupValues[1]}***"
            }
        }
        return result
    }

    fun urlEncode(value: String): String =
        URLEncoder.encode(value, StandardCharsets.UTF_8.name())

    fun parseJson(raw: String?): Any? {
        if (raw.isNullOrBlank()) return null
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        return runCatching { JSONTokener(trimmed).nextValue() }.getOrNull()
    }

    fun asObject(value: Any?): JSONObject =
        value as? JSONObject ?: JSONObject()

    fun asList(value: Any?, vararg keys: String): JSONArray {
        if (value is JSONArray) return value
        if (value is JSONObject) {
            for (k in keys) {
                value.optJSONArray(k)?.let { return it }
            }
        }
        return JSONArray()
    }

    fun decodeJwtPayload(token: String?): JSONObject {
        if (token.isNullOrBlank()) return JSONObject()
        val parts = token.split('.')
        if (parts.size < 2) return JSONObject()
        return runCatching {
            val decoded = Base64.decode(parts[1], Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
            JSONObject(String(decoded, StandardCharsets.UTF_8))
        }.getOrDefault(JSONObject())
    }

    fun isConnectivityError(t: Throwable): Boolean =
        t is UnknownHostException || t is ConnectException || t is NoRouteToHostException

    fun friendlyError(t: Throwable): String = when (t) {
        is MySchoolBadAnswer -> t.message ?: "Неожиданный ответ сервера"
        is MySchoolHttpError -> when (t.code) {
            401, 403 -> "Сессия истекла (HTTP ${t.code}) — войдите заново"
            404 -> "Данные не найдены на сервере (HTTP 404)"
            429 -> "Слишком много запросов (HTTP 429) — подождите минуту"
            in 500..599 -> "Сервер «Моей школы» временно недоступен (HTTP ${t.code})"
            else -> "Ошибка сервера (HTTP ${t.code})"
        }
        is SocketTimeoutException -> "Сервер не ответил вовремя (таймаут)"
        is SSLException -> "Ошибка защищённого соединения (SSL)"
        is IOException -> "Нет сети или сервер недоступен"
        else -> "Ошибка: ${t.javaClass.simpleName}${t.message?.let { " — $it" }.orEmpty()}"
    }
}
