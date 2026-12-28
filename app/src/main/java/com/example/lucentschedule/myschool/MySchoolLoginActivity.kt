package com.example.lucentschedule.myschool

import android.annotation.SuppressLint
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.example.lucentschedule.LucentMotion
import com.example.lucentschedule.R
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Экран безопасного входа в «Мою школу» (Госуслуги ЕПГУ / Московская область / Москва МЭШ).
 * Пароль вводится только на официальной странице портала; после извлечения токена
 * cookies и данные WebView немедленно очищаются.
 */
class MySchoolLoginActivity : AppCompatActivity() {

    private lateinit var store: MySchoolStore
    private lateinit var region: MySchoolRegion
    private lateinit var statusView: TextView
    private lateinit var progressBar: ProgressBar
    private var webView: WebView? = null
    private var webContainer: FrameLayout? = null

    private val stateUuid: String = UUID.randomUUID().toString()
    private val executor: ExecutorService = Executors.newSingleThreadExecutor()
    private val cookieHandler = Handler(Looper.getMainLooper())
    private val cookiePoller = object : Runnable {
        override fun run() {
            if (!destroyed && !authDone && !region.isEpgu) {
                checkPortalCookies()
                if (!authDone) {
                    cookieHandler.postDelayed(this, 1500L)
                }
            }
        }
    }

    @Volatile
    private var pendingEpgu: JSONObject? = null

    @Volatile
    private var authInFlight: Boolean = false

    @Volatile
    private var authDone: Boolean = false

    @Volatile
    private var destroyed: Boolean = false

    private var activeToast: Toast? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )

        store = MySchoolStore(applicationContext)
        region = store.region()

        clearBrowserData(null)

        val dp = resources.displayMetrics.density
        val minTouchPx = (48 * dp).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#090A0D"))
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val safe = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            v.setPadding(safe.left, safe.top, safe.right, safe.bottom)
            insets
        }

        // Верхняя панель в стиле Lucent Dark
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((14 * dp).toInt(), (10 * dp).toInt(), (14 * dp).toInt(), (8 * dp).toInt())
        }

        val btnBack = ImageView(this).apply {
            setImageResource(R.drawable.ic_back)
            setColorFilter(Color.WHITE)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            contentDescription = "Назад"
            setBackgroundResource(R.drawable.bg_lucent_icon_btn_ripple)
            isClickable = true
            isFocusable = true
            setPadding((12 * dp).toInt(), (12 * dp).toInt(), (12 * dp).toInt(), (12 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(minTouchPx, minTouchPx)
            setOnClickListener { v ->
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                finish()
            }
        }
        LucentMotion.attachPressScale(btnBack)

        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((12 * dp).toInt(), 0, (10 * dp).toInt(), 0)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val tvTitle = TextView(this).apply {
            text = "Вход в «Мою школу»"
            textSize = 17f
            setTextColor(Color.WHITE)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        val tvRegion = TextView(this).apply {
            text = region.title
            textSize = 11.5f
            setTextColor(Color.parseColor("#8CE6EAF0"))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        titleCol.addView(tvTitle)
        titleCol.addView(tvRegion)

        val btnSite = TextView(this).apply {
            text = "САЙТ"
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor("#CCFFFFFF"))
            gravity = Gravity.CENTER
            minHeight = minTouchPx
            setPadding((14 * dp).toInt(), 0, (14 * dp).toInt(), 0)
            setBackgroundResource(R.drawable.bg_lucent_subcard_ripple)
            isClickable = true
            isFocusable = true
            setOnClickListener { v ->
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                runCatching {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(region.siteUrl)))
                }
            }
        }

        topBar.addView(btnBack)
        topBar.addView(titleCol)
        topBar.addView(btnSite)
        root.addView(topBar)

        statusView = TextView(this).apply {
            text = "Пароль вводится только на официальной странице"
            textSize = 12f
            setTextColor(Color.parseColor("#8CE6EAF0"))
            setPadding((16 * dp).toInt(), 0, (16 * dp).toInt(), (8 * dp).toInt())
        }
        root.addView(statusView)

        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = false
            max = 100
            progressTintList = ColorStateList.valueOf(Color.parseColor("#E04E3A"))
            progressBackgroundTintList = ColorStateList.valueOf(Color.parseColor("#22FFFFFF"))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (3 * dp).toInt()
            )
        }
        root.addView(progressBar)

        val container = FrameLayout(this).apply {
            setBackgroundResource(R.drawable.bg_lucent_subcard)
            clipToOutline = true
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            ).apply {
                val m = (12 * dp).toInt()
                setMargins(m, (8 * dp).toInt(), m, m)
            }
        }
        webContainer = container

        val wv = WebView(this).apply {
            setBackgroundColor(Color.WHITE)
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                allowFileAccess = false
                allowContentAccess = false
                setSupportMultipleWindows(false)
                javaScriptCanOpenWindowsAutomatically = false
            }
            val cm = CookieManager.getInstance()
            cm.setAcceptCookie(true)
            cm.setAcceptThirdPartyCookies(this, true)

            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    progressBar.progress = newProgress
                    progressBar.visibility = if (newProgress in 1..99) View.VISIBLE else View.INVISIBLE
                }
            }

            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?
                ): Boolean {
                    val uri = request?.url ?: return false
                    return handleInterceptedUri(uri)
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    if (!region.isEpgu) {
                        checkPortalCookies()
                    }
                }
            }
        }
        webView = wv
        container.addView(
            wv,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        root.addView(container)
        setContentView(root)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                val cur = webView
                if (cur != null && cur.canGoBack()) {
                    cur.goBack()
                } else {
                    finish()
                }
            }
        })

        if (region.isEpgu) {
            startEpguLogin()
        } else {
            val url = if (region.isMoscow) {
                region.loginUrl
            } else {
                "${region.loginUrl}&state=${Uri.encode(stateUuid)}"
            }
            wv.loadUrl(url)
            cookieHandler.postDelayed(cookiePoller, 1500L)
        }
    }

    private fun startEpguLogin() {
        statusView.text = "Готовлю вход через Госуслуги…"
        progressBar.isIndeterminate = true
        progressBar.visibility = View.VISIBLE
        executor.execute {
            try {
                val pending = MySchoolEpguClient.beginAuth()
                pendingEpgu = pending
                val authUrl = pending.getString("url")
                runOnUiThread {
                    if (destroyed || isFinishing) return@runOnUiThread
                    progressBar.isIndeterminate = false
                    statusView.text = "Войдите в свой аккаунт Госуслуг"
                    webView?.loadUrl(authUrl)
                }
            } catch (t: Throwable) {
                val msg = MySchoolHttp.friendlyError(t)
                runOnUiThread {
                    if (destroyed || isFinishing) return@runOnUiThread
                    progressBar.isIndeterminate = false
                    progressBar.visibility = View.INVISIBLE
                    statusView.text = msg
                    showSafeToast(msg)
                }
            }
        }
    }

    private fun handleInterceptedUri(uri: Uri): Boolean {
        val scheme = uri.scheme?.lowercase().orEmpty()
        if (scheme == "http" || scheme == "https") {
            if (!region.isEpgu) {
                checkPortalCookies()
            }
            return false
        }

        if (authDone || authInFlight) return true

        if (region.isEpgu) {
            if (!uri.toString().startsWith(MySchoolEpguClient.REDIRECT_SCHEME_URI, ignoreCase = true)) {
                return true
            }
            val pend = pendingEpgu ?: return true
            authInFlight = true
            statusView.text = "Получаю доступ к дневнику…"
            progressBar.isIndeterminate = true
            progressBar.visibility = View.VISIBLE
            executor.execute {
                try {
                    val session = MySchoolEpguClient.finishAuth(pend, uri)
                    runOnUiThread {
                        if (!destroyed && !isFinishing) {
                            finishWithSession(session.toString(), null, null)
                        }
                    }
                } catch (t: Throwable) {
                    authInFlight = false
                    val msg = MySchoolHttp.friendlyError(t)
                    runOnUiThread {
                        if (destroyed || isFinishing) return@runOnUiThread
                        progressBar.isIndeterminate = false
                        progressBar.visibility = View.INVISIBLE
                        statusView.text = msg
                        showSafeToast(msg)
                    }
                }
            }
            return true
        }

        val code = uri.getQueryParameter("code")
        if (!code.isNullOrEmpty()) {
            authInFlight = true
            val retState = uri.getQueryParameter("state") ?: stateUuid
            statusView.text = "Получаю доступ к дневнику…"
            progressBar.isIndeterminate = true
            progressBar.visibility = View.VISIBLE
            executor.execute {
                try {
                    val obj = MySchoolMesClient.exchangeCode(region, code, retState)
                    val tok = MySchoolMesClient.pickToken(obj)
                        ?: throw MySchoolBadAnswer("Сервер не вернул токен доступа")
                    val rt = MySchoolMesClient.pickRefresh(obj)
                    runOnUiThread {
                        if (!destroyed && !isFinishing) {
                            finishWithSession(tok, rt, null)
                        }
                    }
                } catch (t: Throwable) {
                    authInFlight = false
                    val msg = MySchoolHttp.friendlyError(t)
                    runOnUiThread {
                        if (destroyed || isFinishing) return@runOnUiThread
                        progressBar.isIndeterminate = false
                        progressBar.visibility = View.INVISIBLE
                        statusView.text = msg
                        showSafeToast(msg)
                    }
                }
            }
            return true
        }

        val directToken = uri.getQueryParameter("token")
        if (!directToken.isNullOrEmpty() && MySchoolMesClient.looksValidJwt(directToken)) {
            finishWithSession(directToken, null, null)
            return true
        }

        return true
    }

    private fun checkPortalCookies() {
        if (authDone || region.isEpgu) return
        val cm = CookieManager.getInstance()
        var foundToken: String? = null
        var profileHint: String? = null

        for (host in region.cookieHosts) {
            val raw = cm.getCookie(host) ?: continue
            for (part in raw.split(';')) {
                val eq = part.indexOf('=')
                if (eq <= 0) continue
                val name = part.substring(0, eq).trim()
                val value = part.substring(eq + 1).trim()
                when (name) {
                    "aupd_token", "auth_token", "mes_session" -> {
                        if (foundToken == null && MySchoolMesClient.looksValidJwt(value)) {
                            foundToken = value
                        }
                    }

                    "profile_id" -> {
                        if (profileHint == null && value.isNotEmpty()) {
                            profileHint = value
                        }
                    }
                }
            }
        }

        if (foundToken != null) {
            finishWithSession(foundToken, null, profileHint)
        }
    }

    private fun finishWithSession(token: String, refreshToken: String?, profileIdHint: String?) {
        if (authDone) return
        authDone = true
        store.saveSession(token, refreshToken, profileIdHint, isNewLogin = true)
        clearBrowserData(webView)
        setResult(RESULT_OK)
        finish()
    }

    private fun clearBrowserData(wv: WebView?) {
        runCatching {
            val cm = CookieManager.getInstance()
            cm.removeAllCookies(null)
            cm.flush()
            WebStorage.getInstance().deleteAllData()
            wv?.clearCache(true)
            wv?.clearFormData()
        }
    }

    private fun showSafeToast(message: String) {
        activeToast?.cancel()
        activeToast = Toast.makeText(applicationContext, message, Toast.LENGTH_LONG).also { it.show() }
    }

    override fun onDestroy() {
        destroyed = true
        activeToast?.cancel()
        activeToast = null
        cookieHandler.removeCallbacksAndMessages(null)
        executor.shutdownNow()
        webView?.let { wv ->
            webContainer?.removeView(wv)
            wv.stopLoading()
            wv.webChromeClient = null
            wv.webViewClient = WebViewClient()
            wv.loadUrl("about:blank")
            wv.clearHistory()
            wv.removeAllViews()
            wv.destroy()
        }
        webView = null
        webContainer = null
        super.onDestroy()
    }
}
