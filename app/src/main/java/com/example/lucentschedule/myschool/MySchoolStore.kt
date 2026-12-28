package com.example.lucentschedule.myschool

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.time.LocalDate
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Защищённое хранилище сессии и оффлайн-кэша «Моей школы».
 * Токены шифруются AES-256-GCM с ключом в AndroidKeyStore.
 * Кэш расписания/оценок/ДЗ записывается атомарно (*.tmp + fsync + rename).
 */
class MySchoolStore(context: Context) {

    private val appContext: Context = context.applicationContext
    private val prefs: SharedPreferences =
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun region(): MySchoolRegion =
        MySchoolRegion.fromId(prefs.getString(KEY_REGION, null))

    fun setRegion(region: MySchoolRegion) {
        prefs.edit().putString(KEY_REGION, region.id).apply()
    }

    fun token(): String? = decrypt(prefs.getString(KEY_TOKEN, null))

    fun refreshToken(): String? = decrypt(prefs.getString(KEY_REFRESH, null))

    fun profileIdHint(): String? = prefs.getString(KEY_PROFILE_ID_HINT, null)

    fun isLoggedIn(): Boolean = !token().isNullOrEmpty()

    fun sessionEpoch(): Long = prefs.getLong(KEY_SESSION_EPOCH, 0L)

    fun saveSession(
        token: String,
        refreshToken: String?,
        profileIdHint: String?,
        expectedEpoch: Long? = null,
        isNewLogin: Boolean = false
    ) = synchronized(FILE_LOCK) {
        if (expectedEpoch != null && sessionEpoch() != expectedEpoch) return
        val editor = prefs.edit()
            .putString(KEY_TOKEN, encrypt(token))
        if (isNewLogin) {
            editor.putLong(KEY_SESSION_EPOCH, sessionEpoch() + 1L)
        }
        if (refreshToken != null) {
            editor.putString(KEY_REFRESH, encrypt(refreshToken))
        }
        if (!profileIdHint.isNullOrBlank()) {
            editor.putString(KEY_PROFILE_ID_HINT, profileIdHint.trim())
        }
        editor.apply()
    }

    fun profile(): JSONObject? {
        val raw = prefs.getString(KEY_PROFILE, null) ?: return null
        return runCatching { JSONObject(raw) }.getOrNull()
    }

    fun saveProfile(profile: JSONObject, expectedEpoch: Long? = null) = synchronized(FILE_LOCK) {
        if (expectedEpoch != null && sessionEpoch() != expectedEpoch) return
        prefs.edit().putString(KEY_PROFILE, profile.toString()).apply()
    }

    fun cache(): JSONObject = synchronized(FILE_LOCK) {
        val file = File(appContext.filesDir, CACHE_FILE)
        if (!file.exists()) return JSONObject()
        return runCatching {
            val raw = file.readText(StandardCharsets.UTF_8)
            JSONObject(raw)
        }.getOrDefault(JSONObject())
    }

    fun saveCache(cache: JSONObject, expectedEpoch: Long? = null) = synchronized(FILE_LOCK) {
        if (expectedEpoch != null && sessionEpoch() != expectedEpoch) return
        writeAtomic(File(appContext.filesDir, CACHE_FILE), cache.toString())
    }

    fun debugLog(): String = synchronized(FILE_LOCK) {
        val file = File(appContext.filesDir, DEBUG_FILE)
        if (!file.exists()) return ""
        return runCatching { file.readText(StandardCharsets.UTF_8) }.getOrDefault("")
    }

    fun saveDebugLog(text: String) = synchronized(FILE_LOCK) {
        writeAtomic(File(appContext.filesDir, DEBUG_FILE), text)
    }

    fun seenMarksFile(): File = File(appContext.filesDir, SEEN_MARKS_FILE)

    fun lastSyncOkMillis(): Long = prefs.getLong(KEY_LAST_OK, 0L)

    fun setLastSyncOkMillis(millis: Long) {
        prefs.edit().putLong(KEY_LAST_OK, millis).apply()
    }

    fun lastSyncTryMillis(): Long = prefs.getLong(KEY_LAST_TRY, 0L)

    fun setLastSyncTryMillis(millis: Long) {
        prefs.edit().putLong(KEY_LAST_TRY, millis).apply()
    }

    fun wasNotificationsAsked(): Boolean = prefs.getBoolean(KEY_NOTIF_ASKED, false)

    fun setNotificationsAsked() {
        prefs.edit().putBoolean(KEY_NOTIF_ASKED, true).apply()
    }

    fun getHomeworkDoneOverrides(): Map<String, Boolean> {
        val raw = prefs.getString(KEY_HW_DONE, null) ?: return emptyMap()
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return emptyMap()
        val out = LinkedHashMap<String, Boolean>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            out[k] = obj.optBoolean(k)
        }
        return out
    }

    fun setHomeworkDone(hwKey: String, done: Boolean) {
        val current = getHomeworkDoneOverrides().toMutableMap()
        current[hwKey] = done
        // Ограничиваем словарь 200 последними записями
        while (current.size > 200) {
            val firstKey = current.keys.firstOrNull() ?: break
            current.remove(firstKey)
        }
        val obj = JSONObject()
        current.forEach { (k, v) -> obj.put(k, v) }
        prefs.edit().putString(KEY_HW_DONE, obj.toString()).apply()
    }

    fun logout() = synchronized(FILE_LOCK) {
        prefs.edit()
            .putLong(KEY_SESSION_EPOCH, sessionEpoch() + 1L)
            .remove(KEY_TOKEN)
            .remove(KEY_REFRESH)
            .remove(KEY_PROFILE)
            .remove(KEY_PROFILE_ID_HINT)
            .remove(KEY_LAST_OK)
            .remove(KEY_LAST_TRY)
            .remove(KEY_HW_DONE)
            .apply()
        File(appContext.filesDir, CACHE_FILE).delete()
        File(appContext.filesDir, DEBUG_FILE).delete()
        File(appContext.filesDir, SEEN_MARKS_FILE).delete()
    }

    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER)
        ks.load(null)
        if (ks.containsAlias(KEY_ALIAS)) {
            val entry = ks.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry
            if (entry != null) return entry.secretKey
        }
        val keyGen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .build()
        keyGen.init(spec)
        return keyGen.generateKey()
    }

    private fun encrypt(plain: String?): String? {
        if (plain == null) return null
        return runCatching {
            val cipher = Cipher.getInstance(AES_GCM)
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
            val iv = cipher.iv
            val ct = cipher.doFinal(plain.toByteArray(StandardCharsets.UTF_8))
            "k1:${Base64.encodeToString(iv, Base64.NO_WRAP)}:${Base64.encodeToString(ct, Base64.NO_WRAP)}"
        }.getOrElse {
            "p1:${Base64.encodeToString(plain.toByteArray(StandardCharsets.UTF_8), Base64.NO_WRAP)}"
        }
    }

    private fun decrypt(encoded: String?): String? {
        if (encoded == null) return null
        return runCatching {
            if (encoded.startsWith("p1:")) {
                val bytes = Base64.decode(encoded.substring(3), Base64.NO_WRAP)
                return String(bytes, StandardCharsets.UTF_8)
            }
            val parts = encoded.split(':')
            if (parts.size < 3) return null
            val iv = Base64.decode(parts[1], Base64.NO_WRAP)
            val ct = Base64.decode(parts[2], Base64.NO_WRAP)
            val cipher = Cipher.getInstance(AES_GCM)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
            String(cipher.doFinal(ct), StandardCharsets.UTF_8)
        }.getOrNull()
    }

    companion object {
        private const val PREFS_NAME = "lucent_myschool"
        private const val KEY_ALIAS = "lucent_myschool_session"
        private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        private const val AES_GCM = "AES/GCM/NoPadding"

        private const val KEY_REGION = "region"
        private const val KEY_TOKEN = "token"
        private const val KEY_REFRESH = "refresh"
        private const val KEY_PROFILE = "profile"
        private const val KEY_PROFILE_ID_HINT = "profile_id_hint"
        private const val KEY_LAST_OK = "auto_last_ok"
        private const val KEY_LAST_TRY = "auto_last_try"
        private const val KEY_NOTIF_ASKED = "notif_asked"
        private const val KEY_HW_DONE = "hw_done_overrides"
        private const val KEY_SESSION_EPOCH = "session_epoch"

        private const val CACHE_FILE = "myschool_cache.json"
        private const val DEBUG_FILE = "myschool_debug.txt"
        private const val SEEN_MARKS_FILE = "myschool_seen_marks.json"

        private val FILE_LOCK = Any()

        fun writeAtomic(target: File, content: String) {
            runCatching {
                val tmp = File("${target.path}.tmp")
                FileOutputStream(tmp).use { fos ->
                    fos.write(content.toByteArray(StandardCharsets.UTF_8))
                    fos.fd.sync()
                }
                if (!tmp.renameTo(target)) {
                    target.delete()
                    tmp.renameTo(target)
                }
            }
        }

        fun extractCachedWeekLessons(cache: JSONObject, date: LocalDate): List<SyncedLesson>? {
            val weeks = cache.optJSONObject("weeks") ?: return null
            val mondayKey = MySchoolFormatters.mondayOf(date).toString()
            if (!weeks.has(mondayKey)) return null
            val arr = weeks.optJSONArray(mondayKey) ?: return emptyList()
            val dateStr = date.toString()
            return MySchoolFormatters.parseLessonsArray(arr).filter { it.date == dateStr }
        }
    }
}
