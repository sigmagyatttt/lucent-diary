package com.example.lucentschedule

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.Dialog
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.Chronometer
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.TextViewCompat
import com.example.lucentschedule.myschool.DisplayLesson
import com.example.lucentschedule.myschool.HomeworkItem
import com.example.lucentschedule.myschool.LessonSource
import com.example.lucentschedule.myschool.MarkEntry
import com.example.lucentschedule.myschool.MySchoolAutoSync
import com.example.lucentschedule.myschool.MySchoolFormatters
import com.example.lucentschedule.myschool.MySchoolLoginActivity
import com.example.lucentschedule.myschool.MySchoolRepo
import com.example.lucentschedule.myschool.MySchoolStore
import com.example.lucentschedule.myschool.SubjectMarks
import com.example.lucentschedule.myschool.SyncResult
import org.json.JSONObject
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private val baseWeekDays = listOf(
        DayOfWeek.MONDAY,
        DayOfWeek.TUESDAY,
        DayOfWeek.WEDNESDAY,
        DayOfWeek.THURSDAY,
        DayOfWeek.FRIDAY
    )

    private lateinit var store: MySchoolStore
    private val syncExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val updateExecutor: ExecutorService = Executors.newSingleThreadExecutor()

    private var availableUpdate: UpdateRelease? = null
    private var isCheckingUpdate: Boolean = false
    private var pendingInstallApk: java.io.File? = null
    private var cachedJsonMemory: JSONObject? = null
    private var cacheMemoryLoaded: Boolean = false

    private var selectedTab: Int = TAB_SCHEDULE
    private var selectedWeekMonday: LocalDate = MySchoolRepo.defaultTargetMonday()
    private var selectedDay: DayOfWeek = LocalDate.now().dayOfWeek.let {
        if (it in baseWeekDays) it else DayOfWeek.MONDAY
    }
    private var marksByDate: Boolean = false
    private var showAllHomework: Boolean = false
    private val expandedLessonKeys = HashSet<String>()

    private var isSyncing: Boolean = false
    private var lastSyncStatusLine: String? = null
    private var sessionExpiredBanner: Boolean = false
    private var lastAttemptedWeekMonday: LocalDate? = null

    private var activeToast: Toast? = null
    private val managedDialogs = mutableListOf<Dialog>()
    private var activeLongPressRunnable: Runnable? = null
    private var mySchoolDotDrawable: GradientDrawable? = null
    private var openHwTabView: TextView? = null

    private var lastRingProgress: Int = -1
    private var lastRingActive: Boolean? = null
    private var lastRingAccent: Int = 0
    private var lastRingDark: Boolean? = null

    private val uiHandler = Handler(Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() {
            if (!isFinishing && !isDestroyed) {
                val state = bindWidgetPreview(loadCacheIfLoggedIn())
                val delayMs = if (state.remainingMillis != null) 1_000L else 15_000L
                uiHandler.postDelayed(this, delayMs)
            }
        }
    }

    private val loginLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK && store.isLoggedIn()) {
            invalidateMemoryCache()
            sessionExpiredBanner = false
            MySchoolAutoSync.ensureChannel(applicationContext)
            MySchoolAutoSync.scheduleIfLoggedIn(applicationContext)
            maybeAskNotifications()
            renderMySchoolCard()
            triggerFullSync(userInitiated = true)
        }
    }

    private val notifPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ -> }

    private val installPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        val apk = pendingInstallApk
        if (apk != null && apk.exists() && packageManager.canRequestPackageInstalls()) {
            pendingInstallApk = null
            launchApkInstaller(apk)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = MySchoolStore(applicationContext)

        if (savedInstanceState != null) {
            selectedTab = savedInstanceState.getInt(KEY_TAB, TAB_SCHEDULE)
            savedInstanceState.getString(KEY_WEEK_MONDAY)?.let { raw ->
                runCatching { LocalDate.parse(raw) }.getOrNull()?.let { selectedWeekMonday = it }
            }
            savedInstanceState.getString(KEY_SELECTED_DAY)?.let { name ->
                runCatching { DayOfWeek.valueOf(name) }.getOrNull()?.let { selectedDay = it }
            }
            marksByDate = savedInstanceState.getBoolean(KEY_MARKS_BY_DATE, false)
            showAllHomework = savedInstanceState.getBoolean(KEY_SHOW_ALL_HW, false)
            savedInstanceState.getStringArrayList(KEY_EXPANDED_LESSONS)?.let {
                expandedLessonKeys.addAll(it)
            }
            savedInstanceState.getString(KEY_PENDING_INSTALL_APK)?.let { path ->
                val f = java.io.File(path)
                if (f.exists()) pendingInstallApk = f
            }
        } else {
            val extraTab = intent.getIntExtra(EXTRA_OPEN_TAB, -1)
            if (extraTab in TAB_SCHEDULE..TAB_HOMEWORK) {
                selectedTab = extraTab
            }
        }

        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )
        setContentView(R.layout.activity_main)

        val rootCanvas = findViewById<View>(R.id.root_canvas)
        val scroll = findViewById<ScrollView>(R.id.main)
        val basePadding = (20 * resources.displayMetrics.density).toInt()
        ViewCompat.setOnApplyWindowInsetsListener(rootCanvas) { _, insets ->
            val safe = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val lp = scroll.layoutParams as? FrameLayout.LayoutParams
            if (lp != null && lp.topMargin != safe.top) {
                lp.topMargin = safe.top
                scroll.layoutParams = lp
            }
            scroll.setPadding(
                safe.left,
                0,
                safe.right,
                safe.bottom + basePadding
            )
            insets
        }

        setupListeners()
        ScheduleOverridesStore.pruneExpired(applicationContext)
        MySchoolAutoSync.ensureChannel(applicationContext)
        if (store.isLoggedIn()) {
            MySchoolAutoSync.scheduleIfLoggedIn(applicationContext)
        }

        renderAll(animateContent = false)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val extraTab = intent.getIntExtra(EXTRA_OPEN_TAB, -1)
        if (extraTab in TAB_SCHEDULE..TAB_HOMEWORK) {
            val prevTab = selectedTab
            selectedTab = extraTab
            val cache = loadCacheIfLoggedIn()
            renderSectionTabs(cache)
            renderActiveSection(cache, animate = true, direction = extraTab - prevTab)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(KEY_TAB, selectedTab)
        outState.putString(KEY_WEEK_MONDAY, selectedWeekMonday.toString())
        outState.putString(KEY_SELECTED_DAY, selectedDay.name)
        outState.putBoolean(KEY_MARKS_BY_DATE, marksByDate)
        outState.putBoolean(KEY_SHOW_ALL_HW, showAllHomework)
        outState.putStringArrayList(KEY_EXPANDED_LESSONS, ArrayList(expandedLessonKeys))
        pendingInstallApk?.absolutePath?.let { outState.putString(KEY_PENDING_INSTALL_APK, it) }
    }

    override fun onResume() {
        super.onResume()
        invalidateMemoryCache()
        ScheduleOverridesStore.pruneExpired(applicationContext)
        updateExactAlarmBanner()
        ScheduleWidgetProvider.refreshAllWidgets(applicationContext)
        val state = renderAll(animateContent = false)
        uiHandler.removeCallbacks(ticker)
        val delayMs = if (state.remainingMillis != null) 1_000L else 15_000L
        uiHandler.postDelayed(ticker, delayMs)

        if (store.isLoggedIn() && !isSyncing) {
            val cache = loadCacheIfLoggedIn()
            val missingWeek = cache == null || !MySchoolRepo.hasWeekInCache(cache, selectedWeekMonday)
            val elapsed = System.currentTimeMillis() - store.lastSyncTryMillis()
            if ((missingWeek && elapsed > 10_000L) || elapsed > 60_000L) {
                triggerFullSync(userInitiated = false)
            }
        }

        availableUpdate = AppUpdater.getCachedAvailableUpdate(applicationContext)
        renderUpdateBanner()
        if (!isCheckingUpdate && AppUpdater.shouldAutoCheck(applicationContext)) {
            checkForAppUpdates(userInitiated = false)
        }
    }

    override fun onPause() {
        super.onPause()
        uiHandler.removeCallbacks(ticker)
        activeLongPressRunnable?.let { uiHandler.removeCallbacks(it) }
        activeLongPressRunnable = null
        findViewById<ImageView?>(R.id.iv_refresh_icon)?.let { LucentMotion.setSyncSpin(it, false) }
        findViewById<View?>(R.id.view_myschool_dot)?.let { LucentMotion.setPulseDot(it, false) }
        cancelContainerAnimations(findViewById(R.id.lessons_container))
        findViewById<FrameLayout?>(R.id.preview_widget_host)
            ?.findViewById<Chronometer?>(R.id.chrono_ring_value)
            ?.stop()
    }

    override fun onDestroy() {
        uiHandler.removeCallbacksAndMessages(null)
        activeLongPressRunnable = null
        syncExecutor.shutdownNow()
        updateExecutor.shutdownNow()
        dismissAllDialogs()
        activeToast?.cancel()
        activeToast = null
        findViewById<ImageView?>(R.id.iv_refresh_icon)?.let { LucentMotion.setSyncSpin(it, false) }
        findViewById<View?>(R.id.view_myschool_dot)?.let { LucentMotion.setPulseDot(it, false) }
        cancelContainerAnimations(findViewById(R.id.lessons_container))
        mySchoolDotDrawable = null
        openHwTabView = null
        lastRingProgress = -1
        lastRingActive = null
        lastRingAccent = 0
        lastRingDark = null
        findViewById<FrameLayout?>(R.id.preview_widget_host)
            ?.findViewById<ImageView?>(R.id.iv_ring)
            ?.setImageDrawable(null)
        super.onDestroy()
    }

    private fun cancelContainerAnimations(container: LinearLayout?) {
        container ?: return
        for (i in 0 until container.childCount) {
            container.getChildAt(i)?.animate()?.cancel()
        }
    }

    private fun setupListeners() {
        val btnMenu = findViewById<View>(R.id.btn_menu)
        LucentMotion.attachPressScale(btnMenu)
        btnMenu.setOnClickListener { view ->
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            showSettingsSheet()
        }

        val bannerUpdate = findViewById<View>(R.id.banner_update)
        LucentMotion.attachPressScale(bannerUpdate)
        bannerUpdate.setOnClickListener { view ->
            view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            availableUpdate?.let { showUpdateSheet(it) }
        }

        val btnPin = findViewById<View>(R.id.btn_pin_widget)
        LucentMotion.attachPressScale(btnPin)
        btnPin.setOnClickListener { view ->
            view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            pinWidget()
        }

        val btnRefresh = findViewById<View>(R.id.btn_refresh_widget)
        LucentMotion.attachPressScale(btnRefresh)
        btnRefresh.setOnClickListener { view ->
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            ScheduleWidgetProvider.refreshAllWidgets(applicationContext)
            bindWidgetPreview(animateSettle = true)
            if (store.isLoggedIn()) {
                triggerFullSync(userInitiated = true)
            } else {
                showToast("Виджет обновлён", Toast.LENGTH_SHORT)
            }
        }

        val previewHost = findViewById<View>(R.id.preview_widget_host)
        LucentMotion.attachPressScale(previewHost)
        previewHost.setOnClickListener { view ->
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            ScheduleWidgetProvider.refreshAllWidgets(applicationContext)
            bindWidgetPreview(animateSettle = true)
            showToast("Виджет обновлён", Toast.LENGTH_SHORT)
        }

        val btnRegion = findViewById<View>(R.id.btn_region_pick)
        LucentMotion.attachPressScale(btnRegion)
        btnRegion.setOnClickListener { view ->
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            showRegionPickerSheet()
        }

        val btnPrimary = findViewById<View>(R.id.btn_myschool_primary)
        LucentMotion.attachPressScale(btnPrimary)
        btnPrimary.setOnClickListener { view ->
            view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            if (!store.isLoggedIn() || sessionExpiredBanner) {
                openLogin()
            } else {
                triggerFullSync(userInitiated = true)
            }
        }

        val btnSecondary = findViewById<View>(R.id.btn_myschool_secondary)
        LucentMotion.attachPressScale(btnSecondary)
        btnSecondary.setOnClickListener { view ->
            view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            confirmLogout()
        }

        val btnPrev = findViewById<View>(R.id.btn_week_prev)
        LucentMotion.attachPressScale(btnPrev)
        btnPrev.setOnClickListener { view ->
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            selectedWeekMonday = selectedWeekMonday.minusWeeks(1)
            lastAttemptedWeekMonday = null
            onWeekChanged(direction = -1)
        }

        val btnNext = findViewById<View>(R.id.btn_week_next)
        LucentMotion.attachPressScale(btnNext)
        btnNext.setOnClickListener { view ->
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            selectedWeekMonday = selectedWeekMonday.plusWeeks(1)
            lastAttemptedWeekMonday = null
            onWeekChanged(direction = 1)
        }

        val tvWeekRange = findViewById<View>(R.id.tv_week_range)
        LucentMotion.attachPressScale(tvWeekRange)
        tvWeekRange.setOnClickListener { view ->
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            val today = LocalDate.now()
            selectedWeekMonday = MySchoolRepo.defaultTargetMonday(today)
            selectedDay = if (today.dayOfWeek in baseWeekDays) today.dayOfWeek else DayOfWeek.MONDAY
            lastAttemptedWeekMonday = null
            onWeekChanged(direction = 0)
        }

        val btnAdd = findViewById<View>(R.id.btn_add_lesson)
        LucentMotion.attachPressScale(btnAdd)
        btnAdd.setOnClickListener { view ->
            view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            showLessonEditorSheet(selectedDate(), editIndex = null)
        }

        val btnShiftSecond = findViewById<View>(R.id.btn_shift_second)
        LucentMotion.attachPressScale(btnShiftSecond)
        btnShiftSecond.setOnClickListener { view ->
            view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            val date = selectedDate()
            val current = ScheduleOverridesStore.getLessonsForDate(applicationContext, date)
            if (current.isEmpty()) return@setOnClickListener
            val shifted = ScheduleRepository.shiftLessonsToNextSlot(current)
            if (shifted == current) {
                showToast("Нельзя сдвинуть позже конца дня", Toast.LENGTH_SHORT)
                return@setOnClickListener
            }
            ScheduleOverridesStore.saveOverride(
                applicationContext,
                date,
                shifted,
                preserveLessonNumbers = true
            )
            expandedLessonKeys.clear()
            val firstStart = shifted.first().start.format(ScheduleRepository.timeFmt)
            onScheduleEdited("Сдвинуто на слот вперёд (начало в $firstStart)")
        }

        val btnReset = findViewById<View>(R.id.btn_reset_day)
        LucentMotion.attachPressScale(btnReset)
        btnReset.setOnClickListener { view ->
            view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            val date = selectedDate()
            ScheduleOverridesStore.clearOverride(applicationContext, date)
            expandedLessonKeys.clear()
            onScheduleEdited("Возвращено расписание на ${ScheduleRepository.shortDateRu(date)}")
        }

        findViewById<View>(R.id.btn_marks_mode_subjects).setOnClickListener { view ->
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            if (marksByDate) {
                marksByDate = false
                renderMarksSection(loadCacheIfLoggedIn(), animateSwap = true, animateBar = true, direction = -1)
            }
        }

        findViewById<View>(R.id.btn_marks_mode_dates).setOnClickListener { view ->
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            if (!marksByDate) {
                marksByDate = true
                renderMarksSection(loadCacheIfLoggedIn(), animateSwap = true, animateBar = false, direction = 1)
            }
        }

        findViewById<View>(R.id.btn_hw_filter_active).setOnClickListener { view ->
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            if (showAllHomework) {
                showAllHomework = false
                renderHomeworkSection(loadCacheIfLoggedIn(), animateSwap = true, direction = -1)
            }
        }

        findViewById<View>(R.id.btn_hw_filter_all).setOnClickListener { view ->
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            if (!showAllHomework) {
                showAllHomework = true
                renderHomeworkSection(loadCacheIfLoggedIn(), animateSwap = true, direction = 1)
            }
        }
    }

    private fun selectedDate(): LocalDate =
        selectedWeekMonday.plusDays((selectedDay.value - DayOfWeek.MONDAY.value).toLong())

    private fun invalidateMemoryCache() {
        cachedJsonMemory = null
        cacheMemoryLoaded = false
    }

    private fun loadCacheIfLoggedIn(): JSONObject? {
        if (!store.isLoggedIn()) {
            invalidateMemoryCache()
            return null
        }
        if (!cacheMemoryLoaded) {
            cachedJsonMemory = store.cache()
            cacheMemoryLoaded = true
        }
        return cachedJsonMemory
    }

    private fun onWeekChanged(direction: Int = 0) {
        expandedLessonKeys.clear()
        val cache = loadCacheIfLoggedIn()
        renderScheduleSection(cache, animateSwap = true, direction = direction)
        if (cache != null && !isSyncing && !MySchoolRepo.hasWeekInCache(cache, selectedWeekMonday)) {
            triggerWeekSync(selectedWeekMonday)
        }
    }

    private fun renderAll(animateContent: Boolean = false): WidgetUiState {
        val cache = loadCacheIfLoggedIn()
        renderHeader()
        renderMySchoolCard()
        renderSectionTabs(cache)
        renderActiveSection(cache, animate = animateContent)
        return bindWidgetPreview(cache)
    }

    private fun renderHeader() {
        val today = LocalDate.now()
        findViewById<TextView>(R.id.tv_eyebrow).text =
            "${ScheduleRepository.fullDayName(today.dayOfWeek).uppercase()} · ${ScheduleRepository.shortDateRu(today).uppercase()}"

        val tvTitle = findViewById<TextView>(R.id.tv_app_title)
        val profile = if (store.isLoggedIn()) MySchoolFormatters.parseProfile(store.profile()) else null
        tvTitle.text = when {
            profile != null && profile.className.isNotEmpty() -> {
                val first = profile.name.substringBefore(' ').trim()
                if (first.isNotEmpty()) "$first · ${profile.className}" else profile.className
            }

            profile != null && profile.name.isNotEmpty() -> profile.name
            else -> "Lucent Дневник"
        }
    }

    private fun renderMySchoolCard() {
        val region = store.region()
        val loggedIn = store.isLoggedIn()
        val profile = if (loggedIn) MySchoolFormatters.parseProfile(store.profile()) else null

        val dot = findViewById<View>(R.id.view_myschool_dot)
        val title = findViewById<TextView>(R.id.tv_myschool_title)
        val sub = findViewById<TextView>(R.id.tv_myschool_subtitle)
        val regionLabel = findViewById<TextView>(R.id.tv_region_label)
        val primaryBtn = findViewById<TextView>(R.id.btn_myschool_primary)
        val secondaryBtn = findViewById<TextView>(R.id.btn_myschool_secondary)
        val refreshIcon = findViewById<ImageView>(R.id.iv_refresh_icon)

        regionLabel.text = region.shortTitle
        LucentMotion.setSyncSpin(refreshIcon, isSyncing)

        val dotDrawable = mySchoolDotDrawable ?: GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            mySchoolDotDrawable = this
            dot.background = this
        }
        fun setDotColor(colorHex: String) {
            dotDrawable.setColor(Color.parseColor(colorHex))
        }

        if (!loggedIn) {
            setDotColor("#70E6EAF0")
            LucentMotion.setPulseDot(dot, false)
            title.text = "Моя школа · не подключено"
            sub.text = "Подключите дневник — расписание, замены, оценки и ДЗ подтянутся сами"
            sub.setTextColor(Color.parseColor("#8CE6EAF0"))
            sub.isClickable = false
            sub.setOnClickListener(null)
            primaryBtn.text = if (region.isEpgu) "ВОЙТИ ЧЕРЕЗ ГОСУСЛУГИ" else "ВОЙТИ В ДНЕВНИК"
            secondaryBtn.visibility = View.GONE
            return
        }

        secondaryBtn.visibility = View.VISIBLE
        if (sessionExpiredBanner) {
            setDotColor("#FFFF6B5B")
            LucentMotion.setPulseDot(dot, false)
            title.text = "Сессия «Моей школы» истекла"
            sub.text = "Нажмите «Войти снова», чтобы возобновить синхронизацию"
            sub.setTextColor(Color.parseColor("#FFFF8A7A"))
            sub.isClickable = false
            sub.setOnClickListener(null)
            primaryBtn.text = "ВОЙТИ СНОВА"
            return
        }

        val hasError = !isSyncing && !lastSyncStatusLine.isNullOrEmpty()
        setDotColor(
            when {
                isSyncing -> "#FFFFB340"
                hasError -> "#FFFF6B5B"
                else -> "#FF34C759"
            }
        )
        LucentMotion.setPulseDot(dot, isSyncing)
        title.text = buildString {
            append("Моя школа")
            if (profile != null && profile.name.isNotEmpty()) {
                append(" · ")
                append(profile.name)
            }
        }

        val lastOk = store.lastSyncOkMillis()
        val timeText = if (lastOk > 0L) {
            val fmt = DateTimeFormatter.ofPattern("HH:mm")
            val hhmm = Instant.ofEpochMilli(lastOk).atZone(ZoneId.systemDefault()).format(fmt)
            "Обновлено в $hhmm · авто каждые 30 мин"
        } else {
            "Автосинхронизация каждые 30 мин"
        }

        sub.text = when {
            isSyncing -> "Синхронизация с «Моей школой»…"
            hasError -> "$lastSyncStatusLine\nНажмите сюда, чтобы открыть лог диагностики"
            else -> timeText
        }
        sub.setTextColor(
            if (hasError) Color.parseColor("#FFFF8A7A") else Color.parseColor("#8CE6EAF0")
        )
        sub.isClickable = hasError
        sub.setOnClickListener(
            if (hasError) {
                View.OnClickListener { v ->
                    v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    showDebugLogSheet()
                }
            } else {
                null
            }
        )
        primaryBtn.text = if (isSyncing) "ОБНОВЛЯЮ…" else "СИНХРОНИЗИРОВАТЬ"
    }

    private fun renderSectionTabs(cachedJson: JSONObject?) {
        val container = findViewById<LinearLayout>(R.id.section_tabs_container)
        container.removeAllViews()
        openHwTabView = null
        val dp = resources.displayMetrics.density

        val hwList = if (cachedJson != null) {
            MySchoolFormatters.parseHomeworkArray(
                cachedJson.optJSONArray("homework"),
                store.getHomeworkDoneOverrides()
            )
        } else {
            emptyList()
        }
        val openHwCount = hwList.count { !it.done }
        val hwTitle = if (openHwCount > 0) "ДЗ · $openHwCount" else "ДЗ"

        val tabs = listOf(
            TAB_SCHEDULE to "РАСПИСАНИЕ",
            TAB_MARKS to "ОЦЕНКИ",
            TAB_HOMEWORK to hwTitle
        )

        tabs.forEachIndexed { idx, (tabId, label) ->
            val selected = selectedTab == tabId
            val view = TextView(this).apply {
                text = label
                typeface = Typeface.MONOSPACE
                fontFeatureSettings = "tnum"
                textSize = 10.5f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                if (selected) setTypeface(typeface, Typeface.BOLD)
                gravity = Gravity.CENTER
                minHeight = (44 * dp).toInt()
                setPadding((6 * dp).toInt(), 0, (6 * dp).toInt(), 0)
                isClickable = true
                isFocusable = true
                setTextColor(if (selected) Color.WHITE else Color.parseColor("#8CE6EAF0"))
                setBackgroundResource(
                    if (selected) R.drawable.bg_lucent_segment_active else R.drawable.bg_lucent_segment_idle
                )
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f
                ).apply {
                    if (idx > 0) marginStart = (4 * dp).toInt()
                }
                setOnClickListener { v ->
                    v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    if (selectedTab != tabId) {
                        val prevTab = selectedTab
                        selectedTab = tabId
                        val freshCache = loadCacheIfLoggedIn()
                        renderSectionTabs(freshCache)
                        renderActiveSection(freshCache, animate = true, direction = tabId - prevTab)
                    }
                }
            }
            if (tabId == TAB_HOMEWORK) {
                openHwTabView = view
            }
            container.addView(view)
        }
    }

    private fun renderActiveSection(cachedJson: JSONObject?, animate: Boolean, direction: Int = 0) {
        val scheduleView = findViewById<View>(R.id.section_schedule)
        val marksView = findViewById<View>(R.id.section_marks)
        val hwView = findViewById<View>(R.id.section_homework)

        scheduleView.visibility = if (selectedTab == TAB_SCHEDULE) View.VISIBLE else View.GONE
        marksView.visibility = if (selectedTab == TAB_MARKS) View.VISIBLE else View.GONE
        hwView.visibility = if (selectedTab == TAB_HOMEWORK) View.VISIBLE else View.GONE

        when (selectedTab) {
            TAB_SCHEDULE -> {
                renderScheduleSection(cachedJson, animateSwap = false)
                if (animate) LucentMotion.animateContentSwap(scheduleView, direction)
            }

            TAB_MARKS -> {
                renderMarksSection(cachedJson, animateSwap = false, animateBar = animate)
                if (animate) LucentMotion.animateContentSwap(marksView, direction)
            }

            TAB_HOMEWORK -> {
                renderHomeworkSection(cachedJson, animateSwap = false)
                if (animate) LucentMotion.animateContentSwap(hwView, direction)
            }
        }
    }

    private fun renderScheduleSection(cachedJson: JSONObject?, animateSwap: Boolean, direction: Int = 0) {
        findViewById<TextView>(R.id.tv_week_range).text =
            MySchoolFormatters.weekRangeLabel(selectedWeekMonday)

        val saturdayDate = selectedWeekMonday.plusDays(5)
        val hasSaturday = MySchoolRepo.resolveDaySchedule(
            applicationContext,
            saturdayDate,
            cachedJson,
            includeHomework = false
        ).displayLessons.isNotEmpty() || ScheduleOverridesStore.hasOverride(applicationContext, saturdayDate)

        val daysToShow = if (hasSaturday || selectedDay == DayOfWeek.SATURDAY) {
            baseWeekDays + DayOfWeek.SATURDAY
        } else {
            baseWeekDays
        }
        if (selectedDay !in daysToShow) {
            selectedDay = DayOfWeek.MONDAY
        }

        renderDayTabs(daysToShow)
        renderLessonsForSelectedDate(cachedJson, animateSwap = animateSwap, direction = direction)
    }

    private fun renderDayTabs(days: List<DayOfWeek>) {
        val container = findViewById<LinearLayout>(R.id.day_tabs_container)
        container.removeAllViews()
        val dp = resources.displayMetrics.density
        val today = LocalDate.now()

        days.forEachIndexed { index, day ->
            val date = selectedWeekMonday.plusDays((day.value - DayOfWeek.MONDAY.value).toLong())
            val isSelected = day == selectedDay
            val isToday = date == today
            val hasOverride = ScheduleOverridesStore.hasOverride(applicationContext, date)
            val label = buildString {
                append(ScheduleRepository.shortDayName(day))
                if (hasOverride) append("•")
                else if (isToday) append("·")
            }

            val tab = TextView(this).apply {
                text = label
                typeface = Typeface.MONOSPACE
                textSize = 11f
                maxLines = 1
                if (isSelected) setTypeface(typeface, Typeface.BOLD)
                gravity = Gravity.CENTER
                minHeight = (44 * dp).toInt()
                setPadding((2 * dp).toInt(), 0, (2 * dp).toInt(), 0)
                isClickable = true
                isFocusable = true
                TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(
                    this,
                    8,
                    11,
                    1,
                    TypedValue.COMPLEX_UNIT_SP
                )
                setTextColor(
                    when {
                        isSelected -> Color.WHITE
                        hasOverride -> Color.parseColor("#FFFF6B5B")
                        isToday -> Color.parseColor("#E6FFFFFF")
                        else -> Color.parseColor("#8CE6EAF0")
                    }
                )
                setBackgroundResource(
                    if (isSelected) R.drawable.bg_lucent_segment_active else R.drawable.bg_lucent_segment_idle
                )
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    1f
                ).apply {
                    if (index > 0) marginStart = (4 * dp).toInt()
                }
                setOnClickListener { view ->
                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    if (selectedDay != day) {
                        val prevDay = selectedDay
                        selectedDay = day
                        expandedLessonKeys.clear()
                        renderScheduleSection(
                            loadCacheIfLoggedIn(),
                            animateSwap = true,
                            direction = day.value - prevDay.value
                        )
                    }
                }
            }
            container.addView(tab)
        }
    }

    private fun renderLessonsForSelectedDate(
        cachedJson: JSONObject?,
        animateSwap: Boolean,
        direction: Int = 0
    ) {
        activeLongPressRunnable?.let { uiHandler.removeCallbacks(it) }
        activeLongPressRunnable = null

        val targetDate = selectedDate()
        val resolved = MySchoolRepo.resolveDaySchedule(applicationContext, targetDate, cachedJson)
        val isOverridden = resolved.source == LessonSource.MANUAL_OVERRIDE

        val statusView = findViewById<TextView>(R.id.tv_selected_date_status)
        val dateText = "${ScheduleRepository.fullDayName(targetDate.dayOfWeek)}, ${ScheduleRepository.shortDateRu(targetDate)}"
        when (resolved.source) {
            LessonSource.MANUAL_OVERRIDE -> {
                statusView.text = "$dateText · замена"
                statusView.setTextColor(Color.parseColor("#FFFF6B5B"))
            }

            LessonSource.MY_SCHOOL -> {
                statusView.text = "$dateText · Моя школа"
                statusView.setTextColor(Color.parseColor("#FF34C759"))
            }

            LessonSource.MY_SCHOOL_PENDING -> {
                statusView.text = if (isSyncing) "$dateText · синхронизация…" else "$dateText · не загружено"
                statusView.setTextColor(
                    if (isSyncing) Color.parseColor("#FFFFB340") else Color.parseColor("#8CE6EAF0")
                )
            }

            LessonSource.NOT_LOGGED_IN -> {
                statusView.text = "$dateText · Моя школа"
                statusView.setTextColor(Color.parseColor("#8CE6EAF0"))
            }
        }
        findViewById<View>(R.id.btn_shift_second).visibility =
            if (resolved.activeLessons.isNotEmpty()) View.VISIBLE else View.GONE
        findViewById<View>(R.id.btn_reset_day).visibility = if (isOverridden) View.VISIBLE else View.GONE

        val container = findViewById<LinearLayout>(R.id.lessons_container)
        cancelContainerAnimations(container)
        container.clipChildren = false
        container.clipToPadding = false
        container.removeAllViews()
        val dp = resources.displayMetrics.density

        if (resolved.displayLessons.isEmpty()) {
            val emptyCard = buildEmptyPromptCard(
                when {
                    isOverridden -> "Уроков нет на ${ScheduleRepository.shortDateRu(targetDate)}. Нажми «СБРОС», чтобы вернуть расписание из «Моей школы»."
                    resolved.source == LessonSource.MY_SCHOOL -> "На ${ScheduleRepository.shortDateRu(targetDate)} уроков в «Моей школе» нет."
                    resolved.source == LessonSource.MY_SCHOOL_PENDING -> if (isSyncing) {
                        "Загружаю расписание из «Моей школы»…"
                    } else {
                        "Расписание на эту неделю ещё не загружено. Нажмите «СИНХРОНИЗИРОВАТЬ» выше."
                    }
                    else -> "Войдите в «Мою школу», чтобы загрузить ваше расписание, кабинеты, оценки и ДЗ."
                },
                dp
            )
            container.addView(emptyCard)
            if (animateSwap) LucentMotion.animateContentSwap(container, direction)
            return
        }

        val activeLessons = resolved.activeLessons
        val draggableCards = mutableListOf<LessonCardHandle>()
        val hasCancelledInterleaved = resolved.displayLessons.any { it.cancelled }

        var nextActiveIdx = 0
        resolved.displayLessons.forEachIndexed { idx, item ->
            val editIndex = if (item.cancelled) null else nextActiveIdx++
            val expandKey = "$targetDate|${item.lesson.start}|${item.lesson.title}|$idx"
            val handle = buildLessonCard(
                item = item,
                targetDate = targetDate,
                isOverridden = isOverridden,
                editIndex = editIndex,
                expandKey = expandKey,
                dp = dp
            )
            container.addView(handle.root)
            if (editIndex != null) {
                draggableCards.add(handle)
            }
        }

        if (draggableCards.size >= 2) {
            attachLessonDragReorder(
                scrollView = findViewById(R.id.main),
                cards = draggableCards,
                activeLessons = activeLessons,
                targetDate = targetDate,
                isOverridden = isOverridden,
                hasCancelledInterleaved = hasCancelledInterleaved,
                dp = dp
            )
        }

        if (animateSwap) {
            LucentMotion.animateContentSwap(container, direction)
        }
    }

    private data class LessonCardHandle(
        val root: LinearLayout,
        val tagView: TextView,
        val timeView: TextView,
        val expandKey: String,
        val originalTagText: String,
        val originalTagColor: Int,
        val originalTimeText: String
    )

    @SuppressLint("ClickableViewAccessibility")
    private fun attachLessonDragReorder(
        scrollView: ScrollView,
        cards: List<LessonCardHandle>,
        activeLessons: List<Lesson>,
        targetDate: LocalDate,
        isOverridden: Boolean,
        hasCancelledInterleaved: Boolean,
        dp: Float
    ) {
        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        val longPressTimeout = ViewConfiguration.getLongPressTimeout().toLong().coerceIn(280L, 420L)
        val timeSlots = activeLessons.map { it.start to it.end }
        val baseLessonNum = activeLessons.firstOrNull()?.number?.coerceAtLeast(1) ?: 1
        val cardGapPx = (10 * dp).toInt()
        val edgeZonePx = 72f * dp
        val edgeStepPx = (10 * dp).toInt().coerceAtLeast(4)

        var dragging = false
        var dragOrigIndex = -1
        var dragCurrentSlot = -1
        var anchorRawY = 0f
        var downRawX = 0f
        var downRawY = 0f
        var order = IntArray(cards.size) { it }
        var slotTops = IntArray(cards.size)
        var slotHeights = IntArray(cards.size)

        fun computeTargetTop(pos: Int): Int {
            if (hasCancelledInterleaved) {
                return slotTops[pos]
            }
            var y = slotTops[0]
            for (p in 0 until pos) {
                y += slotHeights[order[p]] + cardGapPx
            }
            return y
        }

        fun updateVisualSlots(animateOthers: Boolean) {
            for (pos in order.indices) {
                val origIdx = order[pos]
                val handle = cards[origIdx]
                val (slotStart, slotEnd) = timeSlots[pos]
                handle.tagView.text = "Урок ${baseLessonNum + pos}"
                handle.timeView.text = "${slotStart.format(ScheduleRepository.timeFmt)}\n${slotEnd.format(ScheduleRepository.timeFmt)}"
                handle.tagView.setTextColor(
                    if (origIdx == dragOrigIndex || isOverridden) {
                        Color.parseColor("#FFFF6B5B")
                    } else {
                        Color.parseColor("#8CE6EAF0")
                    }
                )
                if (origIdx != dragOrigIndex) {
                    val targetTy = (computeTargetTop(pos) - slotTops[origIdx]).toFloat()
                    if (animateOthers && LucentMotion.isMotionEnabled) {
                        handle.root.animate()
                            .translationY(targetTy)
                            .setDuration(140L)
                            .setInterpolator(LucentMotion.EASE_OUT_UI)
                            .start()
                    } else {
                        handle.root.translationY = targetTy
                    }
                }
            }
        }

        fun cancelPendingLongPress() {
            activeLongPressRunnable?.let { uiHandler.removeCallbacks(it) }
            activeLongPressRunnable = null
        }

        fun finishDrag(commit: Boolean) {
            if (!dragging) return
            val startIdx = dragOrigIndex
            val endSlot = dragCurrentSlot
            dragging = false
            dragOrigIndex = -1
            dragCurrentSlot = -1
            scrollView.requestDisallowInterceptTouchEvent(false)

            cards.forEach { handle ->
                handle.root.animate().cancel()
                handle.root.elevation = 0f
                handle.root.translationZ = 0f
                handle.root.scaleX = 1f
                handle.root.scaleY = 1f
                handle.root.alpha = 1f
                val isExp = expandedLessonKeys.contains(handle.expandKey)
                handle.root.setBackgroundResource(
                    if (isExp) R.drawable.bg_lucent_card_expanded else R.drawable.bg_lucent_subcard_ripple
                )
            }

            if (commit && startIdx >= 0 && endSlot >= 0 && endSlot != startIdx) {
                cards.forEach { it.root.translationY = 0f }
                expandedLessonKeys.clear()
                val reordered = ScheduleRepository.moveLessonPreservingTimeSlots(
                    activeLessons,
                    startIdx,
                    endSlot
                )
                ScheduleOverridesStore.saveOverride(
                    applicationContext,
                    targetDate,
                    reordered,
                    preserveLessonNumbers = baseLessonNum > 1
                )
                onScheduleEdited("Порядок уроков обновлён на ${ScheduleRepository.shortDateRu(targetDate)}")
            } else {
                cards.forEach { handle ->
                    handle.tagView.text = handle.originalTagText
                    handle.tagView.setTextColor(handle.originalTagColor)
                    handle.timeView.text = handle.originalTimeText
                    if (LucentMotion.isMotionEnabled) {
                        handle.root.animate()
                            .translationY(0f)
                            .setDuration(150L)
                            .setInterpolator(LucentMotion.EASE_OUT_UI)
                            .start()
                    } else {
                        handle.root.translationY = 0f
                    }
                }
            }
        }

        cards.forEachIndexed { origIdx, handle ->
            handle.root.setOnTouchListener { view, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        if (dragging) return@setOnTouchListener false
                        cancelPendingLongPress()
                        downRawX = event.rawX
                        downRawY = event.rawY
                        view.isPressed = true

                        val runnable = Runnable {
                            if (isFinishing || isDestroyed || !view.isAttachedToWindow) return@Runnable
                            activeLongPressRunnable = null
                            dragging = true
                            dragOrigIndex = origIdx
                            dragCurrentSlot = origIdx
                            anchorRawY = downRawY
                            order = IntArray(cards.size) { it }
                            slotTops = IntArray(cards.size) { i -> cards[i].root.top }
                            slotHeights = IntArray(cards.size) { i -> cards[i].root.height }

                            view.isPressed = false
                            scrollView.requestDisallowInterceptTouchEvent(true)
                            view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                            view.elevation = 14f * dp
                            view.translationZ = 10f * dp
                            view.setBackgroundResource(R.drawable.bg_lucent_card_dragging)
                            if (LucentMotion.isMotionEnabled) {
                                view.animate()
                                    .scaleX(1.025f)
                                    .scaleY(1.025f)
                                    .alpha(0.96f)
                                    .setDuration(120L)
                                    .setInterpolator(LucentMotion.EASE_OUT_UI)
                                    .start()
                            }
                            updateVisualSlots(animateOthers = false)
                        }
                        activeLongPressRunnable = runnable
                        uiHandler.postDelayed(runnable, longPressTimeout)
                        true
                    }

                    MotionEvent.ACTION_MOVE -> {
                        if (!dragging) {
                            val dx = kotlin.math.abs(event.rawX - downRawX)
                            val dy = kotlin.math.abs(event.rawY - downRawY)
                            if (dx > touchSlop || dy > touchSlop) {
                                cancelPendingLongPress()
                                view.isPressed = false
                            }
                            return@setOnTouchListener false
                        }

                        if (dragOrigIndex != origIdx) return@setOnTouchListener false

                        val scrollLoc = IntArray(2)
                        scrollView.getLocationOnScreen(scrollLoc)
                        val relY = event.rawY - scrollLoc[1]
                        val prevScrollY = scrollView.scrollY
                        if (relY < edgeZonePx && prevScrollY > 0) {
                            scrollView.scrollBy(0, -edgeStepPx)
                        } else if (relY > scrollView.height - edgeZonePx) {
                            scrollView.scrollBy(0, edgeStepPx)
                        }
                        val actualScrolled = scrollView.scrollY - prevScrollY
                        if (actualScrolled != 0) {
                            anchorRawY -= actualScrolled
                        }

                        val ty = event.rawY - anchorRawY
                        view.translationY = ty
                        val dragCenterY = slotTops[origIdx] + slotHeights[origIdx] / 2f + ty

                        var swapped = false
                        while (dragCurrentSlot > 0) {
                            val aboveTop = computeTargetTop(dragCurrentSlot - 1)
                            val aboveCenter = aboveTop + slotHeights[order[dragCurrentSlot - 1]] / 2f
                            if (dragCenterY < aboveCenter) {
                                val tmp = order[dragCurrentSlot]
                                order[dragCurrentSlot] = order[dragCurrentSlot - 1]
                                order[dragCurrentSlot - 1] = tmp
                                dragCurrentSlot--
                                swapped = true
                            } else {
                                break
                            }
                        }
                        while (dragCurrentSlot < order.lastIndex) {
                            val belowTop = computeTargetTop(dragCurrentSlot + 1)
                            val belowCenter = belowTop + slotHeights[order[dragCurrentSlot + 1]] / 2f
                            if (dragCenterY > belowCenter) {
                                val tmp = order[dragCurrentSlot]
                                order[dragCurrentSlot] = order[dragCurrentSlot + 1]
                                order[dragCurrentSlot + 1] = tmp
                                dragCurrentSlot++
                                swapped = true
                            } else {
                                break
                            }
                        }
                        if (swapped) {
                            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            updateVisualSlots(animateOthers = true)
                        }
                        true
                    }

                    MotionEvent.ACTION_UP -> {
                        cancelPendingLongPress()
                        if (dragging && dragOrigIndex == origIdx) {
                            finishDrag(commit = true)
                        } else if (view.isPressed) {
                            view.isPressed = false
                            view.performClick()
                        }
                        true
                    }

                    MotionEvent.ACTION_CANCEL -> {
                        cancelPendingLongPress()
                        view.isPressed = false
                        if (dragging && dragOrigIndex == origIdx) {
                            finishDrag(commit = false)
                        }
                        true
                    }

                    else -> false
                }
            }
        }
    }

    private fun buildLessonCard(
        item: DisplayLesson,
        targetDate: LocalDate,
        isOverridden: Boolean,
        editIndex: Int?,
        expandKey: String,
        dp: Float
    ): LessonCardHandle {
        val lesson = item.lesson
        val hasHomework = item.homework.isNotBlank() || item.homeworkLinks.isNotEmpty()
        var isExpanded = expandedLessonKeys.contains(expandKey)

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            isFocusable = true
            setBackgroundResource(
                if (isExpanded) R.drawable.bg_lucent_card_expanded else R.drawable.bg_lucent_subcard_ripple
            )
            setPadding((14 * dp).toInt(), (12 * dp).toInt(), (10 * dp).toInt(), (12 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (10 * dp).toInt()
            }
        }

        // Верхняя строка карточки: время | предмет + кабинет + метка ДЗ | шеврон + кнопка редактирования
        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = (44 * dp).toInt()
        }

        val timeCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            minimumWidth = (56 * dp).toInt()
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val tagText = when {
            item.cancelled -> "ОТМЕНЁН"
            item.replaced -> "${lesson.tag} · ЗАМЕНА"
            else -> lesson.tag
        }
        val tagColor = when {
            item.cancelled || isOverridden || item.replaced -> Color.parseColor("#FFFF6B5B")
            else -> Color.parseColor("#8CE6EAF0")
        }
        val tagView = TextView(this).apply {
            text = tagText
            typeface = Typeface.MONOSPACE
            textSize = 9.5f
            maxLines = 1
            setTextColor(tagColor)
        }

        val timeText = "${lesson.start.format(ScheduleRepository.timeFmt)}\n${lesson.end.format(ScheduleRepository.timeFmt)}"
        val timeView = TextView(this).apply {
            text = timeText
            typeface = Typeface.MONOSPACE
            fontFeatureSettings = "tnum"
            textSize = 11.5f
            maxLines = 2
            setLineSpacing(0f, 1.08f)
            setTextColor(if (item.cancelled) Color.parseColor("#8CE6EAF0") else Color.WHITE)
            setPadding(0, (3 * dp).toInt(), 0, 0)
        }
        timeCol.addView(tagView)
        timeCol.addView(timeView)

        val infoCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f
            ).apply {
                marginStart = (10 * dp).toInt()
                marginEnd = (6 * dp).toInt()
            }
        }

        val titleView = TextView(this).apply {
            text = lesson.title
            textSize = 15f
            setTextColor(if (item.cancelled) Color.parseColor("#8CE6EAF0") else Color.WHITE)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            if (item.cancelled) {
                paintFlags = paintFlags or Paint.STRIKE_THRU_TEXT_FLAG
            }
        }
        infoCol.addView(titleView)

        val metaRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (3 * dp).toInt(), 0, 0)
        }

        val roomLabel = when {
            lesson.room.isBlank() -> "без кабинета"
            lesson.room.contains("дистанц", ignoreCase = true) -> lesson.room
            else -> "каб. ${lesson.room}"
        }
        metaRow.addView(TextView(this).apply {
            text = roomLabel
            typeface = Typeface.MONOSPACE
            textSize = 10.5f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(Color.parseColor("#8CE6EAF0"))
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f
            )
        })

        if (hasHomework) {
            metaRow.addView(TextView(this).apply {
                text = "ДЗ"
                typeface = Typeface.MONOSPACE
                textSize = 9.5f
                maxLines = 1
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(Color.parseColor("#FFFF6B5B"))
                background = GradientDrawable().apply {
                    cornerRadius = 999f * dp
                    setColor(Color.parseColor("#24E04E3A"))
                    setStroke((0.8f * dp).toInt().coerceAtLeast(1), Color.parseColor("#5CE04E3A"))
                }
                setPadding((7 * dp).toInt(), (1.5f * dp).toInt(), (7 * dp).toInt(), (1.5f * dp).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginStart = (7 * dp).toInt()
                }
            })
        }
        infoCol.addView(metaRow)

        if (item.marks.isNotEmpty()) {
            val marksScroll = HorizontalScrollView(this).apply {
                isHorizontalScrollBarEnabled = false
                setPadding(0, (6 * dp).toInt(), 0, 0)
            }
            val marksRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            item.marks.forEach { badge ->
                marksRow.addView(buildMarkPill(badge.value, badge.weight, dp, compact = true))
            }
            marksScroll.addView(marksRow)
            infoCol.addView(marksScroll)
        }

        // Индикатор раскрытия шторки с ДЗ (статический сдвиг цвета + поворот шеврона)
        val chevron = ImageView(this).apply {
            setImageResource(R.drawable.ic_chevron_down)
            setColorFilter(
                if (isExpanded) Color.parseColor("#FFFF6B5B")
                else if (hasHomework) Color.parseColor("#B3FFFFFF")
                else Color.parseColor("#59FFFFFF")
            )
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            contentDescription = null
            layoutParams = LinearLayout.LayoutParams((18 * dp).toInt(), (18 * dp).toInt()).apply {
                marginEnd = (6 * dp).toInt()
            }
        }
        LucentMotion.animateChevron(chevron, isExpanded, animate = false)

        topRow.addView(timeCol)
        topRow.addView(infoCol)
        topRow.addView(chevron)

        // Отдельная кнопка редактирования (44×44dp): ТОЛЬКО она открывает меню редактирования урока
        if (editIndex != null) {
            val btnEdit = ImageView(this).apply {
                setImageResource(R.drawable.ic_edit)
                setColorFilter(Color.parseColor("#CCFFFFFF"))
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                contentDescription = "Редактировать урок ${lesson.title}"
                setBackgroundResource(R.drawable.bg_lucent_icon_btn_ripple)
                isClickable = true
                isFocusable = true
                setPadding((12 * dp).toInt(), (12 * dp).toInt(), (12 * dp).toInt(), (12 * dp).toInt())
                layoutParams = LinearLayout.LayoutParams((44 * dp).toInt(), (44 * dp).toInt())
                setOnClickListener { v ->
                    v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    showLessonEditorSheet(targetDate, editIndex = editIndex)
                }
            }
            LucentMotion.attachPressScale(btnEdit)
            topRow.addView(btnEdit)
        }

        card.addView(topRow)

        // Раскрываемая шторка с домашним заданием, материалами и преподавателем
        val drawer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = if (isExpanded) View.VISIBLE else View.GONE
            setPadding(0, (10 * dp).toInt(), (4 * dp).toInt(), (2 * dp).toInt())
        }

        drawer.addView(View(this).apply {
            setBackgroundColor(Color.parseColor("#1DFFFFFF"))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (0.8f * dp).toInt().coerceAtLeast(1)
            ).apply {
                bottomMargin = (10 * dp).toInt()
            }
        })

        val hwHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        hwHeader.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_book_open)
            setColorFilter(if (hasHomework) Color.parseColor("#FFFF6B5B") else Color.parseColor("#8CE6EAF0"))
            layoutParams = LinearLayout.LayoutParams((14 * dp).toInt(), (14 * dp).toInt()).apply {
                marginEnd = (6 * dp).toInt()
            }
        })
        hwHeader.addView(TextView(this).apply {
            text = "ДОМАШНЕЕ ЗАДАНИЕ"
            typeface = Typeface.MONOSPACE
            textSize = 9.5f
            letterSpacing = 0.09f
            setTextColor(if (hasHomework) Color.parseColor("#FFFF6B5B") else Color.parseColor("#8CE6EAF0"))
        })
        drawer.addView(hwHeader)

        drawer.addView(TextView(this).apply {
            text = item.homework.ifBlank {
                if (item.homeworkLinks.isNotEmpty()) "Прикреплены материалы к уроку:" else "Домашнее задание не задано"
            }
            textSize = 13.5f
            setLineSpacing(0f, 1.32f)
            setTextColor(
                if (item.homework.isNotBlank()) Color.parseColor("#E6F2F5FA")
                else Color.parseColor("#8CE6EAF0")
            )
            setPadding(0, (6 * dp).toInt(), 0, 0)
        })

        if (item.homeworkLinks.isNotEmpty()) {
            val linksCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, (8 * dp).toInt(), 0, 0)
            }
            item.homeworkLinks.forEach { link ->
                linksCol.addView(buildMaterialLinkPill(link.title, link.url, dp))
            }
            drawer.addView(linksCol)
        }

        if (item.teacher.isNotBlank()) {
            drawer.addView(TextView(this).apply {
                text = "Преподаватель · ${item.teacher}"
                typeface = Typeface.MONOSPACE
                textSize = 10.5f
                setTextColor(Color.parseColor("#8CE6EAF0"))
                setPadding(0, (9 * dp).toInt(), 0, 0)
            })
        }

        card.addView(drawer)

        // Нажатие на саму карточку плавно раскрывает/сворачивает менюшку с ДЗ
        card.setOnClickListener { view ->
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            isExpanded = !isExpanded
            if (isExpanded) {
                expandedLessonKeys.add(expandKey)
            } else {
                expandedLessonKeys.remove(expandKey)
            }
            card.setBackgroundResource(
                if (isExpanded) R.drawable.bg_lucent_card_expanded else R.drawable.bg_lucent_subcard_ripple
            )
            chevron.setColorFilter(
                if (isExpanded) Color.parseColor("#FFFF6B5B")
                else if (hasHomework) Color.parseColor("#B3FFFFFF")
                else Color.parseColor("#59FFFFFF")
            )
            LucentMotion.animateLessonDrawer(drawer, chevron, isExpanded)
        }

        return LessonCardHandle(
            root = card,
            tagView = tagView,
            timeView = timeView,
            expandKey = expandKey,
            originalTagText = tagText,
            originalTagColor = tagColor,
            originalTimeText = timeText
        )
    }

    private fun buildMaterialLinkPill(title: String, url: String, dp: Float): View {
        val pill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = (44 * dp).toInt()
            isClickable = true
            isFocusable = true
            setBackgroundResource(R.drawable.bg_lucent_pill_ripple)
            setPadding((10 * dp).toInt(), (8 * dp).toInt(), (12 * dp).toInt(), (8 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (5 * dp).toInt()
            }
            setOnClickListener { v ->
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                openSafeHttpUrl(url)
            }
        }
        pill.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_open_external)
            setColorFilter(Color.parseColor("#FF4DA3FF"))
            layoutParams = LinearLayout.LayoutParams((14 * dp).toInt(), (14 * dp).toInt()).apply {
                marginEnd = (6 * dp).toInt()
            }
        })
        pill.addView(TextView(this).apply {
            text = title
            typeface = Typeface.MONOSPACE
            textSize = 11f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.MIDDLE
            setTextColor(Color.parseColor("#FF6BB5FF"))
        })
        LucentMotion.attachPressScale(pill)
        return pill
    }

    private fun renderMarksSection(
        cachedJson: JSONObject?,
        animateSwap: Boolean,
        animateBar: Boolean = false,
        direction: Int = 0
    ) {
        val btnSubj = findViewById<TextView>(R.id.btn_marks_mode_subjects)
        val btnDates = findViewById<TextView>(R.id.btn_marks_mode_dates)
        btnSubj.setBackgroundResource(
            if (!marksByDate) R.drawable.bg_lucent_segment_active else R.drawable.bg_lucent_segment_idle
        )
        btnSubj.setTextColor(if (!marksByDate) Color.WHITE else Color.parseColor("#8CE6EAF0"))
        btnDates.setBackgroundResource(
            if (marksByDate) R.drawable.bg_lucent_segment_active else R.drawable.bg_lucent_segment_idle
        )
        btnDates.setTextColor(if (marksByDate) Color.WHITE else Color.parseColor("#8CE6EAF0"))

        val container = findViewById<LinearLayout>(R.id.marks_container)
        container.removeAllViews()
        val dp = resources.displayMetrics.density

        val subjects = MySchoolFormatters.parseSubjectMarksArray(cachedJson?.optJSONArray("marks"))
        val summaryView = findViewById<TextView>(R.id.tv_marks_summary)

        if (subjects.isEmpty()) {
            summaryView.text = "Оценки"
            container.addView(
                buildEmptyPromptCard(
                    if (store.isLoggedIn()) {
                        "Оценок пока нет. Нажмите «СИНХРОНИЗИРОВАТЬ», чтобы загрузить данные из «Моей школы»."
                    } else {
                        "Войдите в «Мою школу», чтобы видеть оценки, средний балл и получать уведомления о новых оценках."
                    },
                    dp
                )
            )
            if (animateSwap) LucentMotion.animateContentSwap(container, direction)
            return
        }

        val avgs = subjects.mapNotNull { MySchoolFormatters.parseAvg(it.average).takeIf { v -> v > 0.0 } }
        val overallGpaVal = if (avgs.isNotEmpty()) avgs.average() else 0.0
        val overallGpa = if (overallGpaVal > 0.0) MySchoolFormatters.formatAvg(overallGpaVal) else "—"
        val periodLabel = subjects.firstOrNull { it.period.isNotEmpty() }?.period.orEmpty()
        summaryView.text = if (periodLabel.isNotEmpty()) periodLabel else "Оценки"

        // Сводная карточка среднего балла с визуальным распределением оценок
        container.addView(buildMarksHeroCard(subjects, overallGpa, overallGpaVal, dp, animateBar))

        if (!marksByDate) {
            subjects.forEach { subj ->
                container.addView(buildSubjectMarksCard(subj, dp))
            }
        } else {
            val allEntries = subjects
                .flatMap { it.allMarks.ifEmpty { it.marks } }
                .sortedByDescending { it.date }

            if (allEntries.isEmpty()) {
                container.addView(buildEmptyPromptCard("Оценок с датами пока нет.", dp))
                if (animateSwap) LucentMotion.animateContentSwap(container, direction)
                return
            }

            val grouped = allEntries.groupBy { it.date.take(10) }
            val today = LocalDate.now()
            grouped.forEach { (dateKey, entries) ->
                val parsed = MySchoolFormatters.parseDate(dateKey)
                val header = TextView(this).apply {
                    text = if (parsed != null) MySchoolFormatters.dayTitle(parsed, today) else dateKey.ifEmpty { "Без даты" }
                    typeface = Typeface.MONOSPACE
                    textSize = 10.5f
                    letterSpacing = 0.05f
                    setTextColor(Color.parseColor("#8CE6EAF0"))
                    setPadding((4 * dp).toInt(), (10 * dp).toInt(), 0, (6 * dp).toInt())
                }
                container.addView(header)
                entries.forEach { entry ->
                    container.addView(buildDateMarkCard(entry, dp))
                }
            }
        }

        if (animateSwap) {
            LucentMotion.animateContentSwap(container, direction)
        }
    }

    private fun buildMarksHeroCard(
        subjects: List<SubjectMarks>,
        overallGpa: String,
        overallGpaVal: Double,
        dp: Float,
        animateBar: Boolean
    ): View {
        val currentMarks = subjects.flatMap { it.marks.ifEmpty { it.allMarks } }
        var c5 = 0
        var c4 = 0
        var c3 = 0
        var c2 = 0
        currentMarks.forEach { m ->
            when (MySchoolFormatters.numericMark(m.value)) {
                5 -> c5++
                4 -> c4++
                3 -> c3++
                2, 1 -> c2++
            }
        }
        val total = c5 + c4 + c3 + c2

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_lucent_subcard)
            setPadding((16 * dp).toInt(), (14 * dp).toInt(), (16 * dp).toInt(), (14 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (10 * dp).toInt()
            }
        }

        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val leftCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        leftCol.addView(TextView(this).apply {
            text = "ОБЩИЙ СРЕДНИЙ БАЛЛ"
            typeface = Typeface.MONOSPACE
            textSize = 9.5f
            letterSpacing = 0.10f
            setTextColor(Color.parseColor("#8CE6EAF0"))
        })
        leftCol.addView(TextView(this).apply {
            text = "${subjects.size} предм. · ${MySchoolFormatters.pluralMarks(total)}"
            textSize = 12f
            fontFeatureSettings = "tnum"
            setTextColor(Color.parseColor("#A6E6EAF0"))
            setPadding(0, (3 * dp).toInt(), 0, 0)
        })
        topRow.addView(leftCol)

        topRow.addView(TextView(this).apply {
            text = overallGpa
            typeface = Typeface.MONOSPACE
            fontFeatureSettings = "tnum"
            textSize = 26f
            maxLines = 1
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(avgColor(overallGpaVal))
        })
        card.addView(topRow)

        if (total > 0) {
            val bar = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    (7 * dp).toInt()
                ).apply {
                    topMargin = (12 * dp).toInt()
                }
            }
            val segments = listOf(
                c5 to Color.parseColor("#FF34C759"),
                c4 to Color.parseColor("#FF4DA3FF"),
                c3 to Color.parseColor("#FFFFB340"),
                c2 to Color.parseColor("#FFE04E3A")
            ).filter { it.first > 0 }

            segments.forEachIndexed { idx, (count, color) ->
                bar.addView(View(this).apply {
                    background = GradientDrawable().apply {
                        cornerRadius = 999f * dp
                        setColor(color)
                    }
                    layoutParams = LinearLayout.LayoutParams(
                        0,
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        count.toFloat()
                    ).apply {
                        if (idx > 0) marginStart = (3 * dp).toInt()
                    }
                })
            }
            card.addView(bar)
            if (animateBar) {
                LucentMotion.animateBarSweep(bar)
            }

            val legendScroll = HorizontalScrollView(this).apply {
                isHorizontalScrollBarEnabled = false
                setPadding(0, (8 * dp).toInt(), 0, 0)
            }
            val legend = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            listOf(
                Triple("5", c5, "#FF34C759"),
                Triple("4", c4, "#FF4DA3FF"),
                Triple("3", c3, "#FFFFB340"),
                Triple("2", c2, "#FFFF6B5B")
            ).filter { it.second > 0 }.forEachIndexed { idx, (grade, count, hex) ->
                legend.addView(TextView(this).apply {
                    text = "$grade×$count"
                    typeface = Typeface.MONOSPACE
                    fontFeatureSettings = "tnum"
                    textSize = 10.5f
                    maxLines = 1
                    setTextColor(Color.parseColor(hex))
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        if (idx > 0) marginStart = (12 * dp).toInt()
                    }
                })
            }
            legendScroll.addView(legend)
            card.addView(legendScroll)
        }

        card.addView(TextView(this).apply {
            text = "Тап по предмету — оценки и калькулятор"
            textSize = 11f
            setTextColor(Color.parseColor("#8CE6EAF0"))
            setPadding(0, (8 * dp).toInt(), 0, 0)
        })

        return card
    }

    private fun buildSubjectMarksCard(subj: SubjectMarks, dp: Float): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_lucent_subcard_ripple)
            isClickable = true
            isFocusable = true
            setPadding((14 * dp).toInt(), (13 * dp).toInt(), (14 * dp).toInt(), (13 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (9 * dp).toInt()
            }
            setOnClickListener { view ->
                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                showSubjectMarksDetailSheet(subj)
            }
        }
        LucentMotion.attachPressScale(card)

        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val title = TextView(this).apply {
            text = subj.subject
            textSize = 15f
            setTextColor(Color.WHITE)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        topRow.addView(title)

        val avgVal = MySchoolFormatters.parseAvg(subj.average)
        if (subj.average.isNotEmpty()) {
            val avgView = TextView(this).apply {
                text = subj.average
                typeface = Typeface.MONOSPACE
                fontFeatureSettings = "tnum"
                textSize = 14.5f
                maxLines = 1
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(avgColor(avgVal))
                setPadding((8 * dp).toInt(), 0, 0, 0)
            }
            topRow.addView(avgView)
        }
        card.addView(topRow)

        if (subj.periodMark.isNotEmpty() || subj.yearMark.isNotEmpty()) {
            val meta = buildString {
                if (subj.periodMark.isNotEmpty()) append("Период: ${subj.periodMark}")
                if (subj.yearMark.isNotEmpty()) {
                    if (isNotEmpty()) append(" · ")
                    append("Год: ${subj.yearMark}")
                }
            }
            card.addView(TextView(this).apply {
                text = meta
                typeface = Typeface.MONOSPACE
                textSize = 10.5f
                setTextColor(Color.parseColor("#8CE6EAF0"))
                setPadding(0, (3 * dp).toInt(), 0, 0)
            })
        }

        val marksToShow = subj.marks.ifEmpty { subj.allMarks }
        if (marksToShow.isNotEmpty()) {
            val scroll = HorizontalScrollView(this).apply {
                isHorizontalScrollBarEnabled = false
                setPadding(0, (9 * dp).toInt(), 0, 0)
            }
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            marksToShow.forEach { m ->
                row.addView(buildMarkPill(m.value, m.weight, dp, compact = false))
            }
            scroll.addView(row)
            card.addView(scroll)
        }

        return card
    }

    private fun buildDateMarkCard(entry: MarkEntry, dp: Float): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.bg_lucent_subcard)
            setPadding((14 * dp).toInt(), (11 * dp).toInt(), (14 * dp).toInt(), (11 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (8 * dp).toInt()
            }
        }

        card.addView(buildMarkPill(entry.value, entry.weight, dp, compact = false))

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = (10 * dp).toInt()
            }
        }
        col.addView(TextView(this).apply {
            text = entry.subject
            textSize = 14.5f
            setTextColor(Color.WHITE)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        })
        val detail = listOfNotNull(
            entry.form.takeIf { it.isNotEmpty() },
            entry.comment.takeIf { it.isNotEmpty() }
        ).joinToString(" · ")
        if (detail.isNotEmpty()) {
            col.addView(TextView(this).apply {
                text = detail
                textSize = 11.5f
                setTextColor(Color.parseColor("#8CE6EAF0"))
                setPadding(0, (2 * dp).toInt(), 0, 0)
            })
        }
        card.addView(col)
        return card
    }

    private fun buildMarkPill(value: String, weight: Int, dp: Float, compact: Boolean): TextView {
        val n = MySchoolFormatters.numericMark(value)
        val color = markColor(n)
        val bg = GradientDrawable().apply {
            cornerRadius = (if (compact) 8f else 10f) * dp
            setColor((color and 0x00FFFFFF) or 0x26000000)
            setStroke((1 * dp).toInt().coerceAtLeast(1), (color and 0x00FFFFFF) or 0x55000000)
        }
        val label = if (weight > 1) "$value×$weight" else value
        return TextView(this).apply {
            text = label
            typeface = Typeface.MONOSPACE
            textSize = if (compact) 11f else 12.5f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextColor(color)
            background = bg
            setPadding(
                ((if (compact) 7 else 9) * dp).toInt(),
                ((if (compact) 2 else 4) * dp).toInt(),
                ((if (compact) 7 else 9) * dp).toInt(),
                ((if (compact) 2 else 4) * dp).toInt()
            )
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = (6 * dp).toInt()
            }
        }
    }

    private fun renderHomeworkSection(
        cachedJson: JSONObject?,
        animateSwap: Boolean,
        direction: Int = 0
    ) {
        val btnActive = findViewById<TextView>(R.id.btn_hw_filter_active)
        val btnAll = findViewById<TextView>(R.id.btn_hw_filter_all)
        btnActive.setBackgroundResource(
            if (!showAllHomework) R.drawable.bg_lucent_segment_active else R.drawable.bg_lucent_segment_idle
        )
        btnActive.setTextColor(if (!showAllHomework) Color.WHITE else Color.parseColor("#8CE6EAF0"))
        btnAll.setBackgroundResource(
            if (showAllHomework) R.drawable.bg_lucent_segment_active else R.drawable.bg_lucent_segment_idle
        )
        btnAll.setTextColor(if (showAllHomework) Color.WHITE else Color.parseColor("#8CE6EAF0"))

        val container = findViewById<LinearLayout>(R.id.homework_container)
        container.removeAllViews()
        val dp = resources.displayMetrics.density
        val today = LocalDate.now()

        val allHw = MySchoolFormatters.parseHomeworkArray(
            cachedJson?.optJSONArray("homework"),
            store.getHomeworkDoneOverrides(),
            today
        )
        var openCount = allHw.count { !it.done }
        val totalCount = allHw.size
        val summaryView = findViewById<TextView>(R.id.tv_hw_summary)
        summaryView.text =
            if (totalCount == 0) "Домашние задания" else "Осталось: $openCount из $totalCount"

        if (allHw.isEmpty()) {
            container.addView(
                buildEmptyPromptCard(
                    if (store.isLoggedIn()) {
                        "Домашних заданий пока нет. Нажмите «СИНХРОНИЗИРОВАТЬ», чтобы проверить обновления."
                    } else {
                        "Войдите в «Мою школу», чтобы видеть домашние задания и отмечать выполненные."
                    },
                    dp
                )
            )
            if (animateSwap) LucentMotion.animateContentSwap(container, direction)
            return
        }

        val visible = if (showAllHomework) {
            allHw
        } else {
            allHw.filter { hw ->
                val due = MySchoolFormatters.parseDate(hw.due)
                !hw.done || (due != null && !due.isBefore(today))
            }
        }

        if (visible.isEmpty()) {
            container.addView(
                buildEmptyPromptCard("Все актуальные задания выполнены! Нажмите «ВСЕ», чтобы посмотреть прошлые.", dp)
            )
            if (animateSwap) LucentMotion.animateContentSwap(container, direction)
            return
        }

        visible.groupBy { it.due.take(10) }.forEach { (dueKey, items) ->
            val parsed = MySchoolFormatters.parseDate(dueKey)
            val header = TextView(this).apply {
                text = if (parsed != null) MySchoolFormatters.dayTitle(parsed, today) else dueKey.ifEmpty { "Без срока" }
                typeface = Typeface.MONOSPACE
                textSize = 10.5f
                letterSpacing = 0.05f
                setTextColor(
                    if (parsed != null && (parsed == today || parsed == today.plusDays(1))) {
                        Color.parseColor("#FFFF6B5B")
                    } else {
                        Color.parseColor("#8CE6EAF0")
                    }
                )
                setPadding((4 * dp).toInt(), (10 * dp).toInt(), 0, (6 * dp).toInt())
            }
            container.addView(header)
            items.forEach { hw ->
                container.addView(buildHomeworkCard(hw, dp) { nowDone ->
                    openCount = (openCount + if (nowDone) -1 else 1).coerceIn(0, totalCount)
                    summaryView.text = "Осталось: $openCount из $totalCount"
                    openHwTabView?.text = if (openCount > 0) "ДЗ · $openCount" else "ДЗ"
                })
            }
        }

        if (animateSwap) {
            LucentMotion.animateContentSwap(container, direction)
        }
    }

    private fun buildHomeworkCard(
        hw: HomeworkItem,
        dp: Float,
        onToggled: (nowDone: Boolean) -> Unit
    ): View {
        val hwKey = MySchoolFormatters.homeworkKey(hw.id, hw.subject, hw.due, hw.text)
        val minTouchPx = (44 * dp).toInt()
        val iconPadPx = (11 * dp).toInt()
        var isDone = hw.done

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
            setBackgroundResource(R.drawable.bg_lucent_subcard)
            setPadding((10 * dp).toInt(), (11 * dp).toInt(), (14 * dp).toInt(), (12 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (10 * dp).toInt()
            }
        }

        val iconUnchecked = ImageView(this).apply {
            setImageResource(R.drawable.ic_circle_outline)
            setColorFilter(Color.parseColor("#8CE6EAF0"))
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            alpha = if (isDone) 0f else 1f
            setPadding(iconPadPx, iconPadPx, iconPadPx, iconPadPx)
            layoutParams = FrameLayout.LayoutParams(minTouchPx, minTouchPx)
        }
        val iconChecked = ImageView(this).apply {
            setImageResource(R.drawable.ic_check_circle)
            setColorFilter(Color.parseColor("#FF34C759"))
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            alpha = if (isDone) 1f else 0f
            setPadding(iconPadPx, iconPadPx, iconPadPx, iconPadPx)
            layoutParams = FrameLayout.LayoutParams(minTouchPx, minTouchPx)
        }

        val checkBtn = FrameLayout(this).apply {
            contentDescription = if (isDone) "Отметить невыполненным" else "Отметить выполненным"
            setBackgroundResource(R.drawable.bg_lucent_icon_btn_ripple)
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(minTouchPx, minTouchPx)
            addView(iconUnchecked)
            addView(iconChecked)
        }
        LucentMotion.attachPressScale(checkBtn)

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = (11 * dp).toInt()
                topMargin = (2 * dp).toInt()
            }
        }

        val subjectView = TextView(this).apply {
            text = hw.subject
            textSize = 14.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        val bodyView = TextView(this).apply {
            text = hw.text.ifBlank { "Без описания" }
            textSize = 13f
            setLineSpacing(0f, 1.3f)
            setPadding(0, (4 * dp).toInt(), 0, 0)
        }

        fun applyDoneTextStyle(done: Boolean) {
            subjectView.setTextColor(if (done) Color.parseColor("#8CE6EAF0") else Color.WHITE)
            bodyView.setTextColor(if (done) Color.parseColor("#8CE6EAF0") else Color.parseColor("#CCE6EAF0"))
            subjectView.paintFlags = if (done) {
                subjectView.paintFlags or Paint.STRIKE_THRU_TEXT_FLAG
            } else {
                subjectView.paintFlags and Paint.STRIKE_THRU_TEXT_FLAG.inv()
            }
            bodyView.paintFlags = if (done) {
                bodyView.paintFlags or Paint.STRIKE_THRU_TEXT_FLAG
            } else {
                bodyView.paintFlags and Paint.STRIKE_THRU_TEXT_FLAG.inv()
            }
            checkBtn.contentDescription = if (done) "Отметить невыполненным" else "Отметить выполненным"
        }
        applyDoneTextStyle(isDone)

        checkBtn.setOnClickListener { view ->
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            isDone = !isDone
            store.setHomeworkDone(hwKey, isDone)
            LucentMotion.animateIconCrossFade(
                outIcon = if (isDone) iconUnchecked else iconChecked,
                inIcon = if (isDone) iconChecked else iconUnchecked
            )
            applyDoneTextStyle(isDone)
            onToggled(isDone)
        }

        col.addView(subjectView)
        col.addView(bodyView)

        if (hw.links.isNotEmpty()) {
            val linksCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, (6 * dp).toInt(), 0, 0)
            }
            hw.links.forEach { link ->
                linksCol.addView(buildMaterialLinkPill(link.title, link.url, dp))
            }
            col.addView(linksCol)
        }

        card.addView(checkBtn)
        card.addView(col)
        return card
    }

    private fun buildEmptyPromptCard(message: String, dp: Float): View =
        TextView(this).apply {
            text = message
            setLineSpacing(0f, 1.3f)
            setBackgroundResource(R.drawable.bg_lucent_subcard)
            setPadding((16 * dp).toInt(), (16 * dp).toInt(), (16 * dp).toInt(), (16 * dp).toInt())
            setTextColor(Color.parseColor("#99E6EAF0"))
            textSize = 13f
        }

    private fun openSafeHttpUrl(rawUrl: String) {
        val uri = runCatching { Uri.parse(rawUrl) }.getOrNull() ?: return
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") {
            showToast("Небезопасная ссылка отклонена", Toast.LENGTH_SHORT)
            return
        }
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, uri)) }
            .onFailure { showToast("Не удалось открыть ссылку", Toast.LENGTH_SHORT) }
    }

    private fun openLogin() {
        loginLauncher.launch(Intent(this, MySchoolLoginActivity::class.java))
    }

    private fun triggerFullSync(userInitiated: Boolean) {
        if (isSyncing) return
        isSyncing = true
        lastSyncStatusLine = null
        renderMySchoolCard()

        val targetMonday = selectedWeekMonday
        syncExecutor.execute {
            val result = MySchoolAutoSync.runSync(
                context = applicationContext,
                targetWeekMonday = targetMonday,
                onScheduleReady = {
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed) {
                            invalidateMemoryCache()
                            renderAll(animateContent = false)
                        }
                    }
                }
            )
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                isSyncing = false
                invalidateMemoryCache()
                handleSyncResult(result, userInitiated)
                if (!result.sessionExpired && !result.offline) {
                    maybeAutoSyncPendingWeek()
                }
            }
        }
    }

    private fun triggerWeekSync(weekMonday: LocalDate) {
        if (isSyncing) return
        isSyncing = true
        lastAttemptedWeekMonday = weekMonday
        renderMySchoolCard()

        syncExecutor.execute {
            val result = MySchoolRepo.refreshWeek(applicationContext, weekMonday)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                isSyncing = false
                invalidateMemoryCache()
                if (result.sessionExpired) {
                    sessionExpiredBanner = true
                } else if (result.error != null) {
                    lastSyncStatusLine = result.error
                }
                ScheduleWidgetProvider.refreshAllWidgets(applicationContext)
                renderAll(animateContent = false)
                if (!result.sessionExpired && result.error == null) {
                    maybeAutoSyncPendingWeek()
                }
            }
        }
    }

    private fun maybeAutoSyncPendingWeek() {
        if (isSyncing || !store.isLoggedIn() || sessionExpiredBanner) return
        val cache = loadCacheIfLoggedIn() ?: return
        if (!MySchoolRepo.hasWeekInCache(cache, selectedWeekMonday) &&
            lastAttemptedWeekMonday != selectedWeekMonday
        ) {
            triggerWeekSync(selectedWeekMonday)
        }
    }

    private fun handleSyncResult(result: SyncResult, userInitiated: Boolean) {
        when {
            result.sessionExpired -> {
                sessionExpiredBanner = true
                lastSyncStatusLine = "Сессия истекла — войдите снова"
                if (userInitiated) showToast("Сессия истекла — войдите снова", Toast.LENGTH_LONG)
            }

            result.offline -> {
                lastSyncStatusLine = "Нет интернета · показан оффлайн-кэш"
                if (userInitiated) showToast("Нет интернета — показаны сохранённые данные", Toast.LENGTH_SHORT)
            }

            result.error != null -> {
                lastSyncStatusLine = result.error
                if (userInitiated) showToast(result.error, Toast.LENGTH_LONG)
            }

            else -> {
                sessionExpiredBanner = false
                lastSyncStatusLine = null
                if (userInitiated) {
                    val msg = if (result.newMarksCount > 0) {
                        "Синхронизировано · новых оценок: ${result.newMarksCount}"
                    } else {
                        "Данные «Моей школы» и виджет обновлены"
                    }
                    showToast(msg, Toast.LENGTH_SHORT)
                }
            }
        }
        renderAll(animateContent = false)
    }

    private fun maybeAskNotifications() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        if (store.wasNotificationsAsked()) return
        store.setNotificationsAsked()
        notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun showRegionPickerSheet() {
        dismissAllDialogs()
        val rows = LucentSheets.buildRegionRows(store.region()) { picked ->
            if (picked != store.region()) {
                store.logout()
                invalidateMemoryCache()
                store.setRegion(picked)
                MySchoolAutoSync.cancel(applicationContext)
                sessionExpiredBanner = false
                lastSyncStatusLine = null
                expandedLessonKeys.clear()
                ScheduleWidgetProvider.refreshAllWidgets(applicationContext)
                renderAll(animateContent = false)
                showToast("Выбран регион: ${picked.shortTitle}", Toast.LENGTH_SHORT)
            }
        }
        LucentSheets.showActionList(
            context = this,
            eyebrow = "ПОДКЛЮЧЕНИЕ ДНЕВНИКА",
            title = "Регион «Моей школы»",
            rows = rows,
            registerDialog = ::trackDialog
        )
    }

    private fun showSettingsSheet() {
        dismissAllDialogs()
        val rows = mutableListOf(
            LucentSheets.SheetActionRow(
                title = "Регион «Моей школы»",
                subtitle = "Переключить портал входа (Госуслуги, МО, Москва)",
                badge = store.region().shortTitle,
                onClick = { showRegionPickerSheet() }
            ),
            LucentSheets.SheetActionRow(
                title = "Стиль виджета 2×2",
                subtitle = "Авто-адаптация под обои Nothing OS 5 или Lucent Dark",
                badge = WidgetThemePrefs.getMode(applicationContext).label,
                onClick = { showWidgetStyleSheet() }
            ),
            LucentSheets.SheetActionRow(
                title = "Лог синхронизации",
                subtitle = "Диагностика запросов с автоматическим скрытием токенов",
                onClick = { showDebugLogSheet() }
            ),
            LucentSheets.SheetActionRow(
                title = if (availableUpdate != null) {
                    "Доступно обновление ${availableUpdate?.tagName}"
                } else {
                    "Проверить обновления"
                },
                subtitle = "GitHub Releases · ${AppUpdater.GITHUB_OWNER}/${AppUpdater.GITHUB_REPO}",
                badge = if (availableUpdate != null) "НОВАЯ" else "v${AppUpdater.currentVersionName(applicationContext)}",
                selected = availableUpdate != null,
                onClick = {
                    val ready = availableUpdate
                    if (ready != null) {
                        showUpdateSheet(ready)
                    } else {
                        checkForAppUpdates(userInitiated = true)
                    }
                }
            )
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            rows.add(
                LucentSheets.SheetActionRow(
                    title = "Уведомления об оценках",
                    subtitle = "Запросить разрешение на пуш-уведомления о новых оценках",
                    onClick = { notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }
                )
            )
        }
        if (store.isLoggedIn()) {
            rows.add(
                LucentSheets.SheetActionRow(
                    title = "Выйти из «Моей школы»",
                    subtitle = "Удалить сохранённую сессию и локальный кэш дневника",
                    danger = true,
                    onClick = { confirmLogout() }
                )
            )
        }
        LucentSheets.showActionList(
            context = this,
            eyebrow = "LUCENT ДНЕВНИК · v${AppUpdater.currentVersionName(applicationContext)}",
            title = "Настройки",
            rows = rows,
            registerDialog = ::trackDialog
        )
    }

    private fun renderUpdateBanner() {
        val banner = findViewById<View>(R.id.banner_update)
        val release = availableUpdate
        if (release == null) {
            banner.visibility = View.GONE
            return
        }
        val wasVisible = banner.visibility == View.VISIBLE
        val titleView = findViewById<TextView>(R.id.tv_update_banner_title)
        val sizeStr = AppUpdater.formatBytes(release.apkSizeBytes)
        titleView.text = if (sizeStr.isNotEmpty()) {
            "${release.tagName} · $sizeStr"
        } else {
            release.title.ifBlank { release.tagName }
        }
        banner.visibility = View.VISIBLE
        if (!wasVisible) {
            LucentMotion.animateBannerReveal(banner)
        }
    }

    private fun checkForAppUpdates(userInitiated: Boolean) {
        if (isCheckingUpdate) {
            if (userInitiated) showToast("Проверка обновлений уже идёт…", Toast.LENGTH_SHORT)
            return
        }
        isCheckingUpdate = true
        if (userInitiated) {
            showToast("Проверяю обновления на GitHub…", Toast.LENGTH_SHORT)
        }
        val appContext = applicationContext
        runCatching {
            updateExecutor.execute {
                val res = AppUpdater.checkForUpdate(appContext)
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    isCheckingUpdate = false
                    when (res) {
                        is UpdateCheckResult.Available -> {
                            availableUpdate = res.release
                            renderUpdateBanner()
                            if (userInitiated) {
                                showUpdateSheet(res.release)
                            }
                        }

                        is UpdateCheckResult.UpToDate -> {
                            availableUpdate = null
                            renderUpdateBanner()
                            if (userInitiated) {
                                showToast("Установлена последняя версия v${res.currentVersion}", Toast.LENGTH_SHORT)
                            }
                        }

                        is UpdateCheckResult.Error -> {
                            if (userInitiated) {
                                showToast(res.message, Toast.LENGTH_LONG)
                            }
                        }
                    }
                }
            }
        }.onFailure {
            isCheckingUpdate = false
        }
    }

    private fun showUpdateSheet(release: UpdateRelease) {
        dismissAllDialogs()
        val appContext = applicationContext
        LucentSheets.showUpdateSheet(
            context = this,
            release = release,
            currentVersion = AppUpdater.currentVersionName(appContext),
            onStartDownload = { cancelled, onProgress, onComplete ->
                runCatching {
                    updateExecutor.execute {
                        val result = runCatching {
                            AppUpdater.downloadApk(appContext, release, cancelled) { pct, dl, tot ->
                                runOnUiThread {
                                    if (!isFinishing && !isDestroyed) {
                                        onProgress(pct, dl, tot)
                                    }
                                }
                            }
                        }
                        runOnUiThread {
                            if (!isFinishing && !isDestroyed) {
                                onComplete(result)
                            }
                        }
                    }
                }.onFailure { err ->
                    onComplete(Result.failure(err))
                }
            },
            onInstallApk = { apkFile -> requestOrInstallApk(apkFile) },
            onOpenGitHub = { url -> openSafeHttpUrl(url) },
            registerDialog = ::trackDialog
        )
    }

    private fun requestOrInstallApk(apkFile: java.io.File) {
        if (!packageManager.canRequestPackageInstalls()) {
            pendingInstallApk = apkFile
            showToast("Разрешите установку обновлений из Lucent Дневник", Toast.LENGTH_LONG)
            val intent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:$packageName")
            )
            runCatching { installPermissionLauncher.launch(intent) }
                .onFailure {
                    showToast("Откройте Настройки → Установка неизвестных приложений", Toast.LENGTH_LONG)
                }
            return
        }
        launchApkInstaller(apkFile)
    }

    private fun launchApkInstaller(apkFile: java.io.File) {
        runCatching {
            startActivity(AppUpdater.buildInstallIntent(applicationContext, apkFile))
        }.onFailure {
            showToast("Не удалось запустить установщик APK", Toast.LENGTH_LONG)
        }
    }

    private fun showWidgetStyleSheet() {
        dismissAllDialogs()
        val rows = LucentSheets.buildWidgetStyleRows(WidgetThemePrefs.getMode(applicationContext)) { mode ->
            WidgetThemePrefs.setMode(applicationContext, mode)
            ScheduleWidgetProvider.refreshAllWidgets(applicationContext)
            bindWidgetPreview(animateSettle = true)
        }
        LucentSheets.showActionList(
            context = this,
            eyebrow = "NOTHING OS 5.0 // WIDGET",
            title = "Стиль виджета 2×2",
            rows = rows,
            registerDialog = ::trackDialog
        )
    }

    private fun showDebugLogSheet() {
        dismissAllDialogs()
        val logText = store.debugLog().ifBlank { "Лог пуст — выполните синхронизацию с «Моей школой»." }
        LucentSheets.showDebugLog(
            context = this,
            logText = logText,
            onCopied = { showToast("Лог скопирован", Toast.LENGTH_SHORT) },
            registerDialog = ::trackDialog
        )
    }

    private fun showSubjectMarksDetailSheet(subj: SubjectMarks) {
        dismissAllDialogs()
        val dp = resources.displayMetrics.density
        LucentSheets.showSubjectMarksDetail(
            context = this,
            subj = subj,
            markPillFactory = { v, w -> buildMarkPill(v, w, dp, compact = false) },
            avgColor = avgColor(MySchoolFormatters.parseAvg(subj.average)),
            avgColorProvider = ::avgColor,
            registerDialog = ::trackDialog
        )
    }

    private fun confirmLogout() {
        dismissAllDialogs()
        LucentSheets.showConfirmDanger(
            context = this,
            eyebrow = "МОЯ ШКОЛА",
            title = "Выйти из аккаунта?",
            message = "Сохранённая сессия и оффлайн-кэш расписания, оценок и ДЗ будут удалены. Для показа расписания потребуется снова войти в «Мою школу».",
            confirmLabel = "ВЫЙТИ ИЗ АККАУНТА",
            onConfirm = {
                store.logout()
                invalidateMemoryCache()
                MySchoolAutoSync.cancel(applicationContext)
                sessionExpiredBanner = false
                lastSyncStatusLine = null
                expandedLessonKeys.clear()
                ScheduleWidgetProvider.refreshAllWidgets(applicationContext)
                renderAll(animateContent = false)
                showToast("Выход выполнен", Toast.LENGTH_SHORT)
            },
            registerDialog = ::trackDialog
        )
    }

    private fun showLessonEditorSheet(targetDate: LocalDate, editIndex: Int?) {
        dismissAllDialogs()
        val currentLessons = ScheduleOverridesStore
            .getLessonsForDate(applicationContext, targetDate)
            .toMutableList()
        val existing = editIndex?.let { currentLessons.getOrNull(it) }

        val lastEnd = currentLessons.lastOrNull()?.end ?: LocalTime.of(13, 45)
        val defaultStart = existing?.start ?: if (lastEnd.isAfter(LocalTime.of(22, 50))) {
            LocalTime.of(19, 5)
        } else {
            lastEnd.plusMinutes(10)
        }
        val defaultEnd = existing?.end ?: if (defaultStart.isAfter(LocalTime.of(23, 18))) {
            LocalTime.of(23, 59)
        } else {
            defaultStart.plusMinutes(40)
        }

        val deleteCallback: (() -> Unit)? = if (editIndex != null && existing != null) {
            {
                currentLessons.removeAt(editIndex)
                val keepNumbers = (currentLessons.firstOrNull()?.number ?: 1) > 1
                ScheduleOverridesStore.saveOverride(
                    applicationContext,
                    targetDate,
                    currentLessons,
                    preserveLessonNumbers = keepNumbers
                )
                expandedLessonKeys.clear()
                onScheduleEdited("Урок убран на ${ScheduleRepository.shortDateRu(targetDate)}")
            }
        } else {
            null
        }

        LucentSheets.showLessonEditor(
            context = this,
            targetDate = targetDate,
            existing = existing,
            defaultStart = defaultStart,
            defaultEnd = defaultEnd,
            onSave = { title, room, start, end ->
                val resolvedRoom = ScheduleRepository.resolveRoom(room, title)
                val existingMinNum = currentLessons.minOfOrNull { it.number }?.coerceAtLeast(1) ?: 1
                val updated = Lesson(
                    number = existing?.number ?: existingMinNum,
                    title = title,
                    room = resolvedRoom,
                    start = start,
                    end = end
                )
                if (editIndex != null && editIndex in currentLessons.indices) {
                    currentLessons[editIndex] = updated
                } else {
                    currentLessons.add(updated)
                }
                val keepNumbers = existingMinNum > 1
                ScheduleOverridesStore.saveOverride(
                    applicationContext,
                    targetDate,
                    currentLessons,
                    preserveLessonNumbers = keepNumbers
                )
                onScheduleEdited("Сохранено только на ${ScheduleRepository.shortDateRu(targetDate)}")
            },
            onDelete = deleteCallback,
            registerDialog = ::trackDialog
        )
    }

    private fun showToast(message: String, duration: Int) {
        activeToast?.cancel()
        activeToast = Toast.makeText(applicationContext, message, duration).also { it.show() }
    }

    private fun trackDialog(dialog: Dialog) {
        managedDialogs.add(dialog)
        dialog.setOnDismissListener {
            managedDialogs.remove(dialog)
        }
    }

    private fun dismissAllDialogs() {
        val snapshot = managedDialogs.toList()
        managedDialogs.clear()
        snapshot.forEach { dlg ->
            dlg.setOnDismissListener(null)
            runCatching { dlg.dismiss() }
        }
    }

    private fun onScheduleEdited(toastMessage: String) {
        ScheduleWidgetProvider.refreshAllWidgets(applicationContext)
        val cache = loadCacheIfLoggedIn()
        renderScheduleSection(cache, animateSwap = false)
        bindWidgetPreview(cache)
        showToast(toastMessage, Toast.LENGTH_SHORT)
    }

    private fun bindWidgetPreview(
        cachedJson: JSONObject? = null,
        animateSettle: Boolean = false
    ): WidgetUiState {
        val effectiveCache = cachedJson ?: loadCacheIfLoggedIn()
        val state = if (effectiveCache != null) {
            MySchoolRepo.getCurrentWidgetState(applicationContext, cachedJson = effectiveCache)
        } else {
            ScheduleOverridesStore.getCurrentState(applicationContext)
        }
        val palette = WidgetThemePrefs.resolvePalette(applicationContext)
        val host = findViewById<FrameLayout>(R.id.preview_widget_host)

        host.findViewById<View>(R.id.widget_root).setBackgroundResource(palette.cardBackgroundRes)
        host.findViewById<TextView>(R.id.tv_day).apply {
            text = state.dayTitle.uppercase()
            setTextColor(palette.mutedText)
        }
        host.findViewById<TextView>(R.id.tv_meta_prefix).apply {
            text = state.metaPrefix
            setTextColor(palette.secondaryText)
        }
        host.findViewById<TextView>(R.id.tv_meta_highlight).apply {
            text = state.metaHighlight
            setTextColor(if (state.isActive) palette.activeAccent else palette.inactiveAccent)
        }
        host.findViewById<TextView>(R.id.tv_subject).apply {
            text = state.mainTitle
            setTextColor(palette.primaryText)
        }

        val ringView = host.findViewById<ImageView>(R.id.iv_ring)
        if (state.ringProgress != lastRingProgress ||
            state.isActive != lastRingActive ||
            palette.activeAccent != lastRingAccent ||
            palette.isDarkSurface != lastRingDark
        ) {
            lastRingProgress = state.ringProgress
            lastRingActive = state.isActive
            lastRingAccent = palette.activeAccent
            lastRingDark = palette.isDarkSurface
            ringView.setImageBitmap(
                RingBitmapRenderer.render(state.ringProgress, state.isActive, palette)
            )
        }

        val tvRing = host.findViewById<TextView>(R.id.tv_ring_value)
        val chrono = host.findViewById<Chronometer>(R.id.chrono_ring_value)
        chrono.stop()
        chrono.visibility = View.GONE
        chrono.base = SystemClock.elapsedRealtime()
        tvRing.visibility = View.VISIBLE
        tvRing.setTextSize(TypedValue.COMPLEX_UNIT_DIP, if (state.ringText.contains('\n')) 10.5f else 14f)
        tvRing.text = state.ringText
        tvRing.setTextColor(palette.primaryText)

        host.findViewById<TextView>(R.id.tv_next_label).apply {
            text = state.nextLabel
            setTextColor(palette.nextLabelText)
        }
        host.findViewById<TextView>(R.id.tv_next_summary).apply {
            text = state.nextSummary
            setTextColor(palette.nextSummaryText)
        }
        if (animateSettle) {
            LucentMotion.animateWidgetPreviewSettle(host, ringView)
        }
        return state
    }

    private fun updateExactAlarmBanner() {
        val banner = findViewById<TextView>(R.id.btn_exact_alarm)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val alarmManager = applicationContext.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            if (!alarmManager.canScheduleExactAlarms()) {
                banner.visibility = View.VISIBLE
                LucentMotion.attachPressScale(banner)
                banner.setOnClickListener { view ->
                    view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    val exactIntent = Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
                        data = Uri.fromParts("package", packageName, null)
                    }
                    runCatching { startActivity(exactIntent) }.onFailure {
                        val fallback = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                            data = Uri.fromParts("package", packageName, null)
                        }
                        runCatching { startActivity(fallback) }.onFailure {
                            showToast(
                                "Откройте Настройки → Приложения → Lucent Дневник → Будильники и напоминания",
                                Toast.LENGTH_LONG
                            )
                        }
                    }
                }
                return
            }
        }
        banner.visibility = View.GONE
    }

    private fun pinWidget() {
        val appWidgetManager = AppWidgetManager.getInstance(applicationContext)
        val provider = ComponentName(applicationContext, ScheduleWidgetProvider::class.java)
        if (appWidgetManager.isRequestPinAppWidgetSupported) {
            appWidgetManager.requestPinAppWidget(provider, null, null)
        } else {
            showToast(
                "Удерживайте пустое место на рабочем столе → Виджеты → Lucent Расписание",
                Toast.LENGTH_LONG
            )
        }
    }

    private fun markColor(mark: Int): Int = when (mark) {
        5 -> Color.parseColor("#FF34C759")
        4 -> Color.parseColor("#FF4DA3FF")
        3 -> Color.parseColor("#FFFFB340")
        2, 1 -> Color.parseColor("#FFFF6B5B")
        else -> Color.parseColor("#CCFFFFFF")
    }

    private fun avgColor(avg: Double): Int = when {
        avg >= 4.5 -> Color.parseColor("#FF34C759")
        avg >= 3.5 -> Color.parseColor("#FF4DA3FF")
        avg >= 2.5 -> Color.parseColor("#FFFFB340")
        avg > 0.0 -> Color.parseColor("#FFFF6B5B")
        else -> Color.parseColor("#8CE6EAF0")
    }

    companion object {
        const val EXTRA_OPEN_TAB = "open_tab"
        const val TAB_SCHEDULE = 0
        const val TAB_MARKS = 1
        const val TAB_HOMEWORK = 2

        private const val KEY_TAB = "selected_tab"
        private const val KEY_WEEK_MONDAY = "selected_week_monday"
        private const val KEY_SELECTED_DAY = "selected_day"
        private const val KEY_MARKS_BY_DATE = "marks_by_date"
        private const val KEY_SHOW_ALL_HW = "show_all_hw"
        private const val KEY_EXPANDED_LESSONS = "expanded_lessons"
        private const val KEY_PENDING_INSTALL_APK = "pending_install_apk"
    }
}
