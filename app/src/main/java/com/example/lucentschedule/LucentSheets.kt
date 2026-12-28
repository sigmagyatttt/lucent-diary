package com.example.lucentschedule

import android.app.Dialog
import android.app.TimePickerDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputFilter
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.example.lucentschedule.myschool.MySchoolFormatters
import com.example.lucentschedule.myschool.MySchoolRegion
import com.example.lucentschedule.myschool.SubjectMarks
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import java.time.LocalDate
import java.time.LocalTime

/**
 * Кастомные нижние шторки (BottomSheetDialog) в фирменном стиле Nothing OS 5.0 Lucent Dark.
 */
object LucentSheets {

    data class SheetActionRow(
        val title: String,
        val subtitle: String = "",
        val badge: String = "",
        val selected: Boolean = false,
        val danger: Boolean = false,
        val onClick: () -> Unit
    )

    fun showLessonEditor(
        context: Context,
        targetDate: LocalDate,
        existing: Lesson?,
        defaultStart: LocalTime,
        defaultEnd: LocalTime,
        onSave: (title: String, room: String, start: LocalTime, end: LocalTime) -> Unit,
        onDelete: (() -> Unit)?,
        registerDialog: (Dialog) -> Unit
    ) {
        val dp = context.resources.displayMetrics.density
        val sheet = createBaseSheet(context)
        val body = buildSheetContainer(
            context = context,
            eyebrow = if (existing != null) "ЗАМЕНА · ${ScheduleRepository.shortDateRu(targetDate).uppercase()}" else "НОВЫЙ УРОК · ${ScheduleRepository.shortDateRu(targetDate).uppercase()}",
            title = if (existing != null) "Редактировать урок" else "Добавить урок",
            onClose = { sheet.dismiss() }
        )

        val scrollContent = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }

        val etTitle = makeLucentField(
            context = context,
            hintText = "Например, Физика",
            initialValue = existing?.title.orEmpty(),
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES,
            imeAction = EditorInfo.IME_ACTION_NEXT,
            dp = dp,
            maxLength = 80
        )
        val etRoom = makeLucentField(
            context = context,
            hintText = "Например, 218",
            initialValue = existing?.room.orEmpty(),
            inputType = InputType.TYPE_CLASS_TEXT,
            imeAction = EditorInfo.IME_ACTION_NEXT,
            dp = dp,
            maxLength = 32
        )
        val etStart = makeLucentField(
            context = context,
            hintText = "14:40",
            initialValue = defaultStart.format(ScheduleRepository.timeFmt),
            inputType = InputType.TYPE_CLASS_DATETIME or InputType.TYPE_DATETIME_VARIATION_TIME,
            imeAction = EditorInfo.IME_ACTION_NEXT,
            monospace = true,
            dp = dp,
            maxLength = 5
        )
        val etEnd = makeLucentField(
            context = context,
            hintText = "15:15",
            initialValue = defaultEnd.format(ScheduleRepository.timeFmt),
            inputType = InputType.TYPE_CLASS_DATETIME or InputType.TYPE_DATETIME_VARIATION_TIME,
            imeAction = EditorInfo.IME_ACTION_DONE,
            monospace = true,
            dp = dp,
            maxLength = 5
        )

        scrollContent.addView(makeFieldLabel(context, "ПРЕДМЕТ", dp))
        scrollContent.addView(etTitle)

        scrollContent.addView(makeFieldLabel(context, "КАБИНЕТ", dp, topMarginDp = 12))
        scrollContent.addView(etRoom)

        val timeRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (12 * dp).toInt()
            }
        }

        var activeTimePicker: Dialog? = null

        fun makeTimeColumn(label: String, editText: EditText, fallback: LocalTime, addStartGap: Boolean): LinearLayout {
            return LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (addStartGap) marginStart = (10 * dp).toInt()
                }
                addView(makeFieldLabel(context, label, dp, topMarginDp = 0))
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setAddStatesFromChildren(true)
                    setBackgroundResource(R.drawable.bg_lucent_input)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    )
                }
                editText.background = null
                editText.setPadding(
                    (14 * dp).toInt(),
                    (12 * dp).toInt(),
                    (4 * dp).toInt(),
                    (12 * dp).toInt()
                )
                row.addView(
                    editText,
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                )
                val pickBtn = ImageView(context).apply {
                    setImageResource(R.drawable.ic_clock)
                    setColorFilter(Color.parseColor("#B3E6EAF0"))
                    scaleType = ImageView.ScaleType.CENTER_INSIDE
                    contentDescription = "Выбрать время"
                    isClickable = true
                    isFocusable = true
                    setPadding((11 * dp).toInt(), (11 * dp).toInt(), (11 * dp).toInt(), (11 * dp).toInt())
                    layoutParams = LinearLayout.LayoutParams(
                        (44 * dp).toInt(),
                        (44 * dp).toInt()
                    ).apply {
                        marginEnd = (2 * dp).toInt()
                    }
                    setOnClickListener { v ->
                        v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        val cur = parseTimeOrNull(editText.text.toString().trim()) ?: fallback
                        runCatching { activeTimePicker?.dismiss() }
                        val picker = TimePickerDialog(
                            context,
                            android.R.style.Theme_DeviceDefault_Dialog_Alert,
                            { _, hourOfDay, minute ->
                                val picked = LocalTime.of(hourOfDay, minute)
                                editText.setText(picked.format(ScheduleRepository.timeFmt))
                                editText.error = null
                            },
                            cur.hour,
                            cur.minute,
                            true
                        )
                        activeTimePicker = picker
                        registerDialog(picker)
                        picker.show()
                    }
                }
                row.addView(pickBtn)
                addView(row)
            }
        }

        timeRow.addView(makeTimeColumn("НАЧАЛО", etStart, defaultStart, addStartGap = false))
        timeRow.addView(makeTimeColumn("КОНЕЦ", etEnd, defaultEnd, addStartGap = true))
        scrollContent.addView(timeRow)

        val infoNote = TextView(context).apply {
            text = "Изменение действует только на ${ScheduleRepository.shortDateRu(targetDate)}. На следующей неделе снова подтянется основное или синхронизированное расписание."
            textSize = 12f
            setLineSpacing(0f, 1.25f)
            setTextColor(Color.parseColor("#8CE6EAF0"))
            setBackgroundResource(R.drawable.bg_lucent_tray)
            setPadding((12 * dp).toInt(), (10 * dp).toInt(), (12 * dp).toInt(), (10 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (14 * dp).toInt()
            }
        }
        scrollContent.addView(infoNote)

        val trySave: () -> Unit = {
            val title = etTitle.text.toString().trim()
            val room = etRoom.text.toString().trim()
            val start = parseTimeOrNull(etStart.text.toString().trim())
            val end = parseTimeOrNull(etEnd.text.toString().trim())
            when {
                title.isEmpty() -> {
                    etTitle.error = "Введите предмет"
                    etTitle.requestFocus()
                }
                start == null -> {
                    etStart.error = "ЧЧ:ММ"
                    etStart.requestFocus()
                }
                end == null || !end.isAfter(start) -> {
                    etEnd.error = "Позже начала"
                    etEnd.requestFocus()
                }
                else -> {
                    sheet.dismiss()
                    onSave(title, room, start, end)
                }
            }
        }

        etEnd.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                trySave()
                true
            } else {
                false
            }
        }

        val btnSave = makePrimaryButton(context, "СОХРАНИТЬ ИЗМЕНЕНИЯ", dp) { v ->
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            trySave()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (18 * dp).toInt()
            }
        }
        scrollContent.addView(btnSave)

        if (onDelete != null) {
            val btnDelete = makeDangerButton(context, "УДАЛИТЬ УРОК", dp) { v ->
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                sheet.dismiss()
                onDelete()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = (8 * dp).toInt()
                }
            }
            scrollContent.addView(btnDelete)
        }

        val scroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            addView(scrollContent)
        }
        body.addView(scroll)
        attachAndShow(sheet, body, registerDialog)
    }

    fun showActionList(
        context: Context,
        eyebrow: String,
        title: String,
        rows: List<SheetActionRow>,
        registerDialog: (Dialog) -> Unit
    ) {
        val dp = context.resources.displayMetrics.density
        val sheet = createBaseSheet(context)
        val body = buildSheetContainer(context, eyebrow, title) { sheet.dismiss() }

        val list = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }

        rows.forEachIndexed { idx, row ->
            val card = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isClickable = true
                isFocusable = true
                minimumHeight = (56 * dp).toInt()
                setBackgroundResource(
                    when {
                        row.danger -> R.drawable.bg_lucent_danger_ripple
                        row.selected -> R.drawable.bg_lucent_card_expanded
                        else -> R.drawable.bg_lucent_subcard_ripple
                    }
                )
                setPadding((14 * dp).toInt(), (12 * dp).toInt(), (14 * dp).toInt(), (12 * dp).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    if (idx > 0) topMargin = (8 * dp).toInt()
                }
                setOnClickListener { v ->
                    v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    sheet.dismiss()
                    row.onClick()
                }
            }
            LucentMotion.attachPressScale(card)

            val textCol = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            textCol.addView(TextView(context).apply {
                text = row.title
                textSize = 14.5f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(if (row.danger) Color.parseColor("#FFFF6B5B") else Color.WHITE)
            })
            if (row.subtitle.isNotEmpty()) {
                textCol.addView(TextView(context).apply {
                    text = row.subtitle
                    textSize = 12f
                    setLineSpacing(0f, 1.2f)
                    setTextColor(Color.parseColor("#8CE6EAF0"))
                    setPadding(0, (3 * dp).toInt(), 0, 0)
                })
            }
            card.addView(textCol)

            if (row.badge.isNotEmpty()) {
                card.addView(TextView(context).apply {
                    text = row.badge
                    typeface = Typeface.MONOSPACE
                    textSize = 10.5f
                    setTextColor(Color.parseColor("#B3E6EAF0"))
                    setPadding((10 * dp).toInt(), 0, 0, 0)
                })
            }

            if (row.selected) {
                card.addView(ImageView(context).apply {
                    setImageResource(R.drawable.ic_check_circle)
                    setColorFilter(Color.parseColor("#FFFF6B5B"))
                    layoutParams = LinearLayout.LayoutParams((20 * dp).toInt(), (20 * dp).toInt()).apply {
                        marginStart = (10 * dp).toInt()
                    }
                })
            }

            list.addView(card)
        }

        val scroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            addView(list)
        }
        body.addView(scroll)
        attachAndShow(sheet, body, registerDialog)
    }

    fun showSubjectMarksDetail(
        context: Context,
        subj: SubjectMarks,
        markPillFactory: (value: String, weight: Int) -> TextView,
        avgColor: Int,
        avgColorProvider: (Double) -> Int = { avgColor },
        registerDialog: (Dialog) -> Unit
    ) {
        val dp = context.resources.displayMetrics.density
        val sheet = createBaseSheet(context)
        val eyebrow = buildString {
            append(if (subj.period.isNotEmpty()) subj.period.uppercase() else "ОЦЕНКИ ПО ПРЕДМЕТУ")
            if (subj.periodMark.isNotEmpty()) append(" · ИТОГ ${subj.periodMark}")
            if (subj.yearMark.isNotEmpty()) append(" · ГОД ${subj.yearMark}")
        }
        val body = buildSheetContainer(
            context = context,
            eyebrow = eyebrow,
            title = subj.subject,
            trailingBadge = subj.average.takeIf { it.isNotEmpty() },
            trailingBadgeColor = avgColor,
            onClose = { sheet.dismiss() }
        )

        val currentPeriodMarks = subj.marks.ifEmpty { subj.allMarks }
        val allEntries = subj.allMarks.ifEmpty { subj.marks }.sortedByDescending { it.date }
        var showCalculator = false

        // Сегментированный переключатель: ОЦЕНКИ | КАЛЬКУЛЯТОР
        val modeTray = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundResource(R.drawable.bg_lucent_tray)
            setPadding((5 * dp).toInt(), (5 * dp).toInt(), (5 * dp).toInt(), (5 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (12 * dp).toInt()
            }
        }
        val tabMarksBtn = TextView(context).apply {
            text = if (allEntries.isNotEmpty()) "ОЦЕНКИ · ${allEntries.size}" else "ОЦЕНКИ"
            typeface = Typeface.MONOSPACE
            fontFeatureSettings = "tnum"
            textSize = 10.5f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER
            minHeight = (44 * dp).toInt()
            setPadding((6 * dp).toInt(), 0, (6 * dp).toInt(), 0)
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val tabCalcBtn = TextView(context).apply {
            text = "КАЛЬКУЛЯТОР"
            typeface = Typeface.MONOSPACE
            textSize = 10.5f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER
            minHeight = (44 * dp).toInt()
            setPadding((6 * dp).toInt(), 0, (6 * dp).toInt(), 0)
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = (4 * dp).toInt()
            }
        }
        modeTray.addView(tabMarksBtn)
        modeTray.addView(tabCalcBtn)
        body.addView(modeTray)

        // ===== ПАНЕЛЬ 1: ИСТОРИЯ ОЦЕНОК =====
        val historyList = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        if (allEntries.isEmpty()) {
            historyList.addView(TextView(context).apply {
                text = "Нет подробных записей оценок."
                textSize = 13.5f
                setTextColor(Color.parseColor("#8CE6EAF0"))
                setPadding((4 * dp).toInt(), (8 * dp).toInt(), (4 * dp).toInt(), (8 * dp).toInt())
            })
        } else {
            allEntries.forEachIndexed { idx, m ->
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setBackgroundResource(R.drawable.bg_lucent_subcard)
                    setPadding((12 * dp).toInt(), (10 * dp).toInt(), (14 * dp).toInt(), (10 * dp).toInt())
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        if (idx > 0) topMargin = (7 * dp).toInt()
                    }
                }
                row.addView(markPillFactory(m.value, m.weight))
                val info = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginStart = (10 * dp).toInt()
                    }
                }
                val parsed = MySchoolFormatters.parseDate(m.date)
                val topLine = listOfNotNull(
                    parsed?.let { MySchoolFormatters.shortDate(it) } ?: m.date.take(10).takeIf { it.isNotEmpty() },
                    m.period.takeIf { it.isNotEmpty() }
                ).joinToString(" · ")
                info.addView(TextView(context).apply {
                    text = topLine.ifEmpty { "Оценка" }
                    textSize = 13f
                    setTextColor(Color.WHITE)
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                })
                val bottomLine = listOfNotNull(
                    m.form.takeIf { it.isNotEmpty() },
                    m.comment.takeIf { it.isNotEmpty() }
                ).joinToString(" — ")
                if (bottomLine.isNotEmpty()) {
                    info.addView(TextView(context).apply {
                        text = bottomLine
                        textSize = 12f
                        setLineSpacing(0f, 1.2f)
                        setTextColor(Color.parseColor("#99E6EAF0"))
                        setPadding(0, (2 * dp).toInt(), 0, 0)
                    })
                }
                row.addView(info)
                historyList.addView(row)
            }
        }

        // ===== ПАНЕЛЬ 2: КАЛЬКУЛЯТОР ОЦЕНОК =====
        val calcPanel = buildGradeCalculatorPanel(
            context = context,
            baseMarks = currentPeriodMarks,
            markPillFactory = markPillFactory,
            avgColorProvider = avgColorProvider,
            dp = dp
        )

        val contentRoot = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(historyList)
            addView(calcPanel)
        }

        fun applyMode(animate: Boolean) {
            tabMarksBtn.setBackgroundResource(
                if (!showCalculator) R.drawable.bg_lucent_segment_active else R.drawable.bg_lucent_segment_idle
            )
            tabMarksBtn.setTextColor(if (!showCalculator) Color.WHITE else Color.parseColor("#8CE6EAF0"))
            tabCalcBtn.setBackgroundResource(
                if (showCalculator) R.drawable.bg_lucent_segment_active else R.drawable.bg_lucent_segment_idle
            )
            tabCalcBtn.setTextColor(if (showCalculator) Color.WHITE else Color.parseColor("#8CE6EAF0"))

            historyList.visibility = if (showCalculator) View.GONE else View.VISIBLE
            calcPanel.visibility = if (showCalculator) View.VISIBLE else View.GONE
            if (animate) {
                LucentMotion.animateContentSwap(
                    if (showCalculator) calcPanel else historyList,
                    direction = if (showCalculator) 1 else -1
                )
            }
        }

        tabMarksBtn.setOnClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            if (showCalculator) {
                showCalculator = false
                applyMode(animate = true)
            }
        }
        tabCalcBtn.setOnClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            if (!showCalculator) {
                showCalculator = true
                applyMode(animate = true)
            }
        }
        applyMode(animate = false)

        val maxHeight = (context.resources.displayMetrics.heightPixels * 0.62f).toInt()
        val scroll = MaxHeightScrollView(context, maxHeight).apply {
            isVerticalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            addView(contentRoot)
        }
        body.addView(scroll)
        attachAndShow(sheet, body, registerDialog)
    }

    private fun buildGradeCalculatorPanel(
        context: Context,
        baseMarks: List<com.example.lucentschedule.myschool.MarkEntry>,
        markPillFactory: (value: String, weight: Int) -> TextView,
        avgColorProvider: (Double) -> Int,
        dp: Float
    ): LinearLayout {
        val prefs = context.applicationContext.getSharedPreferences("lucent_grade_calc", Context.MODE_PRIVATE)
        val initialSummary = GradeCalculator.evaluate(baseMarks, emptyList())
        var targetGrade = if (initialSummary.baseAverage >= 3.50 || initialSummary.baseCount == 0) 5 else 4
        var thresholdOffset = prefs.getFloat("threshold_offset", 0.50f).toDouble().coerceIn(0.50, 0.75)
        var selectedWeight = 1
        val simulated = mutableListOf<GradeCalculator.SimulatedMark>()

        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }

        // 1. Карточка результата прогноза
        val resultCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_lucent_subcard)
            setPadding((14 * dp).toInt(), (13 * dp).toInt(), (14 * dp).toInt(), (13 * dp).toInt())
        }

        val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val leftInfo = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val tvCalcEyebrow = TextView(context).apply {
            typeface = Typeface.MONOSPACE
            textSize = 9.5f
            letterSpacing = 0.09f
            setTextColor(Color.parseColor("#8CE6EAF0"))
        }
        val tvCalcCounts = TextView(context).apply {
            textSize = 12f
            setTextColor(Color.parseColor("#A6E6EAF0"))
            setPadding(0, (3 * dp).toInt(), 0, 0)
        }
        leftInfo.addView(tvCalcEyebrow)
        leftInfo.addView(tvCalcCounts)
        topRow.addView(leftInfo)

        val rightScore = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.END
        }
        val tvProjectedAvg = TextView(context).apply {
            typeface = Typeface.MONOSPACE
            fontFeatureSettings = "tnum"
            textSize = 24f
            maxLines = 1
            setTypeface(typeface, Typeface.BOLD)
        }
        val tvDelta = TextView(context).apply {
            typeface = Typeface.MONOSPACE
            fontFeatureSettings = "tnum"
            textSize = 10.5f
            maxLines = 1
            visibility = View.GONE
        }
        rightScore.addView(tvProjectedAvg)
        rightScore.addView(tvDelta)
        topRow.addView(rightScore)
        resultCard.addView(topRow)

        val tvGoalHint = TextView(context).apply {
            textSize = 12.5f
            setLineSpacing(0f, 1.25f)
            setBackgroundResource(R.drawable.bg_lucent_tray)
            setPadding((11 * dp).toInt(), (9 * dp).toInt(), (11 * dp).toInt(), (9 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (10 * dp).toInt()
            }
        }
        resultCard.addView(tvGoalHint)
        panel.addView(resultCard)

        // 2. Выбор цели (4 / 5) и порога округления (,50 / ,60 / ,65)
        val goalScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            isFillViewport = true
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (12 * dp).toInt()
            }
        }
        val goalRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val targetTray = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundResource(R.drawable.bg_lucent_tray)
            setPadding((5 * dp).toInt(), (5 * dp).toInt(), (5 * dp).toInt(), (5 * dp).toInt())
        }
        val targetButtons = LinkedHashMap<Int, TextView>()
        listOf(4, 5).forEachIndexed { idx, grade ->
            val btn = TextView(context).apply {
                text = "НА $grade"
                typeface = Typeface.MONOSPACE
                textSize = 10f
                maxLines = 1
                gravity = Gravity.CENTER
                minHeight = (44 * dp).toInt()
                setPadding((11 * dp).toInt(), 0, (11 * dp).toInt(), 0)
                isClickable = true
                isFocusable = true
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    if (idx > 0) marginStart = (3 * dp).toInt()
                }
            }
            targetButtons[grade] = btn
            targetTray.addView(btn)
        }
        goalRow.addView(targetTray)

        val spacer = View(context).apply {
            minimumWidth = (8 * dp).toInt()
            layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
        }
        goalRow.addView(spacer)

        val thrTray = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundResource(R.drawable.bg_lucent_tray)
            setPadding((5 * dp).toInt(), (5 * dp).toInt(), (5 * dp).toInt(), (5 * dp).toInt())
        }
        val thresholds = listOf(0.50 to ",50", 0.60 to ",60", 0.65 to ",65")
        val thrButtons = LinkedHashMap<Double, TextView>()
        thresholds.forEachIndexed { idx, (offset, label) ->
            val btn = TextView(context).apply {
                text = label
                typeface = Typeface.MONOSPACE
                fontFeatureSettings = "tnum"
                textSize = 10f
                maxLines = 1
                gravity = Gravity.CENTER
                minHeight = (44 * dp).toInt()
                setPadding((9 * dp).toInt(), 0, (9 * dp).toInt(), 0)
                isClickable = true
                isFocusable = true
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    if (idx > 0) marginStart = (3 * dp).toInt()
                }
            }
            thrButtons[offset] = btn
            thrTray.addView(btn)
        }
        goalRow.addView(thrTray)
        goalScroll.addView(goalRow)
        panel.addView(goalScroll)

        // 3. Выбор веса новой оценки (×1 / ×2 / ×3)
        val weightHeader = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (14 * dp).toInt()
                bottomMargin = (8 * dp).toInt()
            }
        }
        weightHeader.addView(TextView(context).apply {
            text = "ДОБАВИТЬ В ПРОГНОЗ"
            typeface = Typeface.MONOSPACE
            textSize = 10f
            letterSpacing = 0.09f
            setTextColor(Color.parseColor("#8CE6EAF0"))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        val weightTray = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundResource(R.drawable.bg_lucent_tray)
            setPadding((5 * dp).toInt(), (5 * dp).toInt(), (5 * dp).toInt(), (5 * dp).toInt())
        }
        val weightButtons = LinkedHashMap<Int, TextView>()
        listOf(1, 2, 3).forEachIndexed { idx, w ->
            val btn = TextView(context).apply {
                text = "×$w"
                typeface = Typeface.MONOSPACE
                textSize = 10f
                gravity = Gravity.CENTER
                minHeight = (44 * dp).toInt()
                setPadding((10 * dp).toInt(), 0, (10 * dp).toInt(), 0)
                isClickable = true
                isFocusable = true
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    if (idx > 0) marginStart = (3 * dp).toInt()
                }
            }
            weightButtons[w] = btn
            weightTray.addView(btn)
        }
        weightHeader.addView(weightTray)
        panel.addView(weightHeader)

        // 4. Кнопки добавления оценок: +5, +4, +3, +2
        val addRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
        }

        // 5. Контейнер добавленных гипотетических оценок
        val simSection = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (14 * dp).toInt()
            }
        }
        val simHeaderRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val tvSimHeader = TextView(context).apply {
            text = "В ПРОГНОЗЕ (ТАП — УБРАТЬ)"
            typeface = Typeface.MONOSPACE
            textSize = 9.5f
            letterSpacing = 0.08f
            setTextColor(Color.parseColor("#8CE6EAF0"))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val btnClearSim = TextView(context).apply {
            text = "ОЧИСТИТЬ"
            typeface = Typeface.MONOSPACE
            textSize = 10f
            setTextColor(Color.parseColor("#FFFF6B5B"))
            setBackgroundResource(R.drawable.bg_lucent_danger_ripple)
            isClickable = true
            isFocusable = true
            gravity = Gravity.CENTER
            minHeight = (44 * dp).toInt()
            setPadding((12 * dp).toInt(), 0, (12 * dp).toInt(), 0)
        }
        LucentMotion.attachPressScale(btnClearSim)
        simHeaderRow.addView(tvSimHeader)
        simHeaderRow.addView(btnClearSim)
        simSection.addView(simHeaderRow)

        val simScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            setPadding(0, (8 * dp).toInt(), 0, 0)
        }
        val simPillsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        simScroll.addView(simPillsRow)
        simSection.addView(simScroll)

        var displayedAvg = initialSummary.projectedAverage
        var displayedColor = if (initialSummary.totalWeight > 0) avgColorProvider(displayedAvg) else Color.WHITE
        var prevReached = false
        var initialized = false

        fun refreshCalculatorSummary() {
            val summary = GradeCalculator.evaluate(baseMarks, simulated)
            tvCalcEyebrow.text = if (simulated.isEmpty()) {
                "ТЕКУЩИЙ СРЕДНИЙ БАЛЛ"
            } else {
                "ПРОГНОЗ · +${simulated.size}"
            }
            tvCalcCounts.text = if (simulated.isEmpty()) {
                "Реальных оценок: ${summary.baseCount}"
            } else {
                val baseText = MySchoolFormatters.formatAvg(summary.baseAverage)
                "Было $baseText (${summary.baseCount}) + ${simulated.size} в прогнозе"
            }
            val nextAvg = summary.projectedAverage
            val nextColor = if (summary.totalWeight > 0) avgColorProvider(nextAvg) else Color.WHITE
            if (!initialized) {
                tvProjectedAvg.text = MySchoolFormatters.formatAvg(nextAvg)
                tvProjectedAvg.setTextColor(nextColor)
            } else {
                LucentMotion.animateRollingAverage(
                    textView = tvProjectedAvg,
                    fromAvg = displayedAvg,
                    toAvg = nextAvg,
                    fromColor = displayedColor,
                    toColor = nextColor,
                    formatter = { MySchoolFormatters.formatAvg(it) }
                )
            }
            displayedAvg = nextAvg
            displayedColor = nextColor

            val delta = summary.delta
            if (simulated.isNotEmpty() && summary.baseCount > 0 && kotlin.math.abs(delta) >= 0.005) {
                val sign = if (delta > 0) "+" else "−"
                val absFmt = MySchoolFormatters.formatAvg(kotlin.math.abs(delta))
                tvDelta.text = "$sign$absFmt"
                tvDelta.setTextColor(
                    if (delta > 0) Color.parseColor("#FF34C759") else Color.parseColor("#FFFF6B5B")
                )
                tvDelta.visibility = View.VISIBLE
            } else {
                tvDelta.visibility = View.GONE
            }

            val goalText = GradeCalculator.formatGoalRecommendation(summary, targetGrade, thresholdOffset)
            tvGoalHint.text = goalText
            val reached = summary.totalWeight > 0 &&
                summary.projectedAverage + 1e-9 >= ((targetGrade - 1) + thresholdOffset)
            tvGoalHint.setTextColor(
                if (reached) Color.parseColor("#FF34C759") else Color.parseColor("#D9E6EAF0")
            )
            if (initialized && reached && !prevReached && LucentMotion.isMotionEnabled) {
                tvGoalHint.animate().cancel()
                tvGoalHint.scaleX = 0.985f
                tvGoalHint.scaleY = 0.985f
                tvGoalHint.animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(180L)
                    .setInterpolator(LucentMotion.EASE_OUT_UI)
                    .start()
            }
            prevReached = reached

            targetButtons.forEach { (grade, btn) ->
                val active = grade == targetGrade
                btn.setBackgroundResource(
                    if (active) R.drawable.bg_lucent_segment_active else R.drawable.bg_lucent_segment_idle
                )
                btn.setTextColor(if (active) Color.WHITE else Color.parseColor("#8CE6EAF0"))
            }
            thrButtons.forEach { (off, btn) ->
                val active = kotlin.math.abs(off - thresholdOffset) < 0.005
                btn.setBackgroundResource(
                    if (active) R.drawable.bg_lucent_segment_active else R.drawable.bg_lucent_segment_idle
                )
                btn.setTextColor(if (active) Color.WHITE else Color.parseColor("#8CE6EAF0"))
            }
            weightButtons.forEach { (w, btn) ->
                val active = w == selectedWeight
                btn.setBackgroundResource(
                    if (active) R.drawable.bg_lucent_segment_active else R.drawable.bg_lucent_segment_idle
                )
                btn.setTextColor(if (active) Color.WHITE else Color.parseColor("#8CE6EAF0"))
            }

            simSection.visibility = if (simulated.isEmpty()) View.GONE else View.VISIBLE
            initialized = true
        }

        fun appendSimulatedPill(sim: GradeCalculator.SimulatedMark) {
            var removing = false
            val pill = markPillFactory(sim.value.toString(), sim.weight).apply {
                isClickable = true
                isFocusable = true
                setOnClickListener { v ->
                    if (removing) return@setOnClickListener
                    removing = true
                    v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    val idx = simulated.indexOfFirst { it === sim }
                    if (idx >= 0) {
                        simulated.removeAt(idx)
                        refreshCalculatorSummary()
                    }
                    LucentMotion.animatePillExit(v) {
                        simPillsRow.removeView(v)
                    }
                }
            }
            LucentMotion.attachPressScale(pill)
            simPillsRow.addView(pill)
            LucentMotion.animatePillEnter(pill)
            simScroll.post { simScroll.fullScroll(View.FOCUS_RIGHT) }
        }

        targetButtons.forEach { (grade, btn) ->
            btn.setOnClickListener { v ->
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                targetGrade = grade
                refreshCalculatorSummary()
            }
        }
        thrButtons.forEach { (off, btn) ->
            btn.setOnClickListener { v ->
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                thresholdOffset = off
                prefs.edit().putFloat("threshold_offset", off.toFloat()).apply()
                refreshCalculatorSummary()
            }
        }
        weightButtons.forEach { (w, btn) ->
            btn.setOnClickListener { v ->
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                selectedWeight = w
                refreshCalculatorSummary()
            }
        }
        btnClearSim.setOnClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            simulated.clear()
            simPillsRow.removeAllViews()
            refreshCalculatorSummary()
        }

        val gradeDefs = listOf(
            5 to Color.parseColor("#FF34C759"),
            4 to Color.parseColor("#FF4DA3FF"),
            3 to Color.parseColor("#FFFFB340"),
            2 to Color.parseColor("#FFFF6B5B")
        )
        gradeDefs.forEachIndexed { idx, (grade, color) ->
            val bg = GradientDrawable().apply {
                cornerRadius = 14f * dp
                setColor((color and 0x00FFFFFF) or 0x22000000)
                setStroke((1 * dp).toInt().coerceAtLeast(1), (color and 0x00FFFFFF) or 0x66000000)
            }
            val btn = TextView(context).apply {
                text = "+$grade"
                typeface = Typeface.MONOSPACE
                textSize = 15.5f
                setTypeface(typeface, Typeface.BOLD)
                gravity = Gravity.CENTER
                minHeight = (48 * dp).toInt()
                setTextColor(color)
                background = bg
                isClickable = true
                isFocusable = true
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f
                ).apply {
                    if (idx > 0) marginStart = (7 * dp).toInt()
                }
                setOnClickListener { v ->
                    v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    if (simulated.size < 30) {
                        val sim = GradeCalculator.SimulatedMark(grade, selectedWeight)
                        simulated.add(sim)
                        refreshCalculatorSummary()
                        appendSimulatedPill(sim)
                    }
                }
            }
            LucentMotion.attachPressScale(btn)
            addRow.addView(btn)
        }
        panel.addView(addRow)
        panel.addView(simSection)

        refreshCalculatorSummary()
        return panel
    }

    fun showUpdateSheet(
        context: Context,
        release: UpdateRelease,
        currentVersion: String,
        onStartDownload: (
            cancelled: AtomicBoolean,
            onProgress: (percent: Int, downloaded: Long, total: Long) -> Unit,
            onComplete: (Result<File>) -> Unit
        ) -> Unit,
        onInstallApk: (File) -> Unit,
        onOpenGitHub: (String) -> Unit,
        registerDialog: (Dialog) -> Unit
    ) {
        val dp = context.resources.displayMetrics.density
        val sheet = createBaseSheet(context)
        val sizeBadge = AppUpdater.formatBytes(release.apkSizeBytes).takeIf { it.isNotEmpty() }
        val body = buildSheetContainer(
            context = context,
            eyebrow = "GITHUB RELEASES · v$currentVersion → ${release.tagName}",
            title = release.title.ifBlank { "Обновление ${release.tagName}" },
            trailingBadge = sizeBadge,
            trailingBadgeColor = Color.parseColor("#FF34C759"),
            accentEyebrow = true,
            onClose = { sheet.dismiss() }
        )

        val contentCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }

        val notesText = release.changelog.ifBlank { "Новые улучшения и исправления ошибок." }
        val maxNotesHeight = (220 * dp).toInt()
        val notesScroll = MaxHeightScrollView(context, maxNotesHeight).apply {
            setBackgroundResource(R.drawable.bg_lucent_tray)
            setPadding((14 * dp).toInt(), (12 * dp).toInt(), (14 * dp).toInt(), (12 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            addView(TextView(context).apply {
                text = notesText
                textSize = 13f
                setLineSpacing(0f, 1.3f)
                setTextColor(Color.parseColor("#D9E6EAF0"))
            })
        }
        contentCol.addView(notesScroll)

        val progressBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (14 * dp).toInt()
            }
        }
        val tvProgressLabel = TextView(context).apply {
            text = "Подготовка загрузки…"
            typeface = Typeface.MONOSPACE
            fontFeatureSettings = "tnum"
            textSize = 10.5f
            setTextColor(Color.parseColor("#B3E6EAF0"))
        }
        // Кастомный GPU-трек прогресса (scaleX вместо width layout thrashing)
        val barTrack = FrameLayout(context).apply {
            background = GradientDrawable().apply {
                cornerRadius = 999f * dp
                setColor(Color.parseColor("#24FFFFFF"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (6 * dp).toInt()
            ).apply {
                topMargin = (7 * dp).toInt()
            }
        }
        val barFill = View(context).apply {
            background = GradientDrawable().apply {
                cornerRadius = 999f * dp
                setColor(Color.parseColor("#FFE04E3A"))
            }
            pivotX = 0f
            scaleX = 0f
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        barTrack.addView(barFill)
        progressBox.addView(tvProgressLabel)
        progressBox.addView(barTrack)
        contentCol.addView(progressBox)

        var downloadedApk: File? = null
        var downloading = false
        var activeCancel: AtomicBoolean? = null

        val btnPrimary = makePrimaryButton(context, "СКАЧАТЬ И УСТАНОВИТЬ", dp) { }.apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (16 * dp).toInt()
            }
        }

        fun updateProgressBar(pct: Int, downloaded: Long, total: Long) {
            progressBox.visibility = View.VISIBLE
            val safePct = pct.coerceIn(0, 100)
            val dlLabel = AppUpdater.formatBytes(downloaded).ifEmpty { "0,00 МБ" }
            val detail = if (total > 0L) {
                "Загрузка APK: $safePct% ($dlLabel / ${AppUpdater.formatBytes(total)})"
            } else {
                "Загрузка APK: $dlLabel"
            }
            tvProgressLabel.text = detail
            tvProgressLabel.setTextColor(Color.parseColor("#B3E6EAF0"))
            val fraction = if (pct < 0) 0.35f else safePct / 100f
            LucentMotion.animateScaleXProgress(barFill, fraction)
        }

        btnPrimary.setOnClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            val ready = downloadedApk
            if (ready != null && ready.exists()) {
                onInstallApk(ready)
                return@setOnClickListener
            }
            if (downloading) return@setOnClickListener
            downloading = true
            val cancelFlag = AtomicBoolean(false)
            activeCancel = cancelFlag
            btnPrimary.isEnabled = false
            btnPrimary.alpha = 0.65f
            btnPrimary.text = "ЗАГРУЗКА…"
            updateProgressBar(0, 0L, release.apkSizeBytes)

            onStartDownload(
                cancelFlag,
                { pct, dl, tot ->
                    if (!cancelFlag.get() && sheet.isShowing) {
                        updateProgressBar(pct, dl, tot)
                    }
                },
                { result ->
                    downloading = false
                    if (cancelFlag.get() || !sheet.isShowing) return@onStartDownload
                    btnPrimary.isEnabled = true
                    btnPrimary.alpha = 1f
                    result.onSuccess { apkFile ->
                        downloadedApk = apkFile
                        LucentMotion.animateScaleXProgress(barFill, 1f)
                        btnPrimary.text = "УСТАНОВИТЬ APK"
                        tvProgressLabel.text = "Готово — запускаю установщик Android"
                        tvProgressLabel.setTextColor(Color.parseColor("#FF34C759"))
                        onInstallApk(apkFile)
                    }.onFailure { err ->
                        btnPrimary.text = "ПОВТОРИТЬ ЗАГРУЗКУ"
                        tvProgressLabel.text = err.message ?: "Ошибка загрузки"
                        tvProgressLabel.setTextColor(Color.parseColor("#FFFF6B5B"))
                    }
                }
            )
        }
        contentCol.addView(btnPrimary)

        val btnGitHub = TextView(context).apply {
            text = "ОТКРЫТЬ РЕЛИЗ НА GITHUB"
            typeface = Typeface.MONOSPACE
            textSize = 11f
            gravity = Gravity.CENTER
            minHeight = (46 * dp).toInt()
            setTextColor(Color.parseColor("#B3E6EAF0"))
            setBackgroundResource(R.drawable.bg_lucent_subcard_ripple)
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (8 * dp).toInt()
            }
            setOnClickListener { v ->
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                onOpenGitHub(release.htmlUrl)
            }
        }
        LucentMotion.attachPressScale(btnGitHub)
        contentCol.addView(btnGitHub)

        body.addView(ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            addView(contentCol)
        })

        attachAndShow(sheet, body) { dlg ->
            registerDialog(dlg)
            dlg.setOnCancelListener { activeCancel?.set(true) }
            body.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) = Unit
                override fun onViewDetachedFromWindow(v: View) {
                    activeCancel?.set(true)
                }
            })
        }
    }

    fun showDebugLog(
        context: Context,
        logText: String,
        onCopied: () -> Unit,
        registerDialog: (Dialog) -> Unit
    ) {
        val dp = context.resources.displayMetrics.density
        val sheet = createBaseSheet(context)
        val body = buildSheetContainer(
            context = context,
            eyebrow = "ДИАГНОСТИКА · ТОКЕНЫ СКРЫТЫ",
            title = "Лог синхронизации",
            onClose = { sheet.dismiss() }
        )

        val contentCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }

        val logCard = ScrollView(context).apply {
            setBackgroundResource(R.drawable.bg_lucent_tray)
            setPadding((12 * dp).toInt(), (10 * dp).toInt(), (12 * dp).toInt(), (10 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (260 * dp).toInt()
            )
            addView(TextView(context).apply {
                text = logText
                typeface = Typeface.MONOSPACE
                textSize = 10.5f
                setLineSpacing(0f, 1.25f)
                setTextColor(Color.parseColor("#CCE6EAF0"))
                setTextIsSelectable(true)
            })
        }
        contentCol.addView(logCard)

        val btnCopy = makePrimaryButton(context, "СКОПИРОВАТЬ ЛОГ", dp) { v ->
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.setPrimaryClip(ClipData.newPlainText("MySchool Debug Log", logText))
            sheet.dismiss()
            onCopied()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (14 * dp).toInt()
            }
        }
        contentCol.addView(btnCopy)
        body.addView(ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            addView(contentCol)
        })
        attachAndShow(sheet, body, registerDialog)
    }

    fun showConfirmDanger(
        context: Context,
        eyebrow: String,
        title: String,
        message: String,
        confirmLabel: String,
        onConfirm: () -> Unit,
        registerDialog: (Dialog) -> Unit
    ) {
        val dp = context.resources.displayMetrics.density
        val sheet = createBaseSheet(context)
        val body = buildSheetContainer(
            context = context,
            eyebrow = eyebrow,
            title = title,
            accentEyebrow = true,
            onClose = { sheet.dismiss() }
        )

        val contentCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }

        contentCol.addView(TextView(context).apply {
            text = message
            textSize = 13.5f
            setLineSpacing(0f, 1.3f)
            setTextColor(Color.parseColor("#B3E6EAF0"))
        })

        contentCol.addView(
            makePrimaryButton(context, confirmLabel, dp) { v ->
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                sheet.dismiss()
                onConfirm()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = (18 * dp).toInt()
                }
            }
        )

        val btnCancel = TextView(context).apply {
            text = "ОТМЕНА"
            typeface = Typeface.MONOSPACE
            textSize = 11.5f
            gravity = Gravity.CENTER
            minHeight = (48 * dp).toInt()
            setTextColor(Color.parseColor("#B3E6EAF0"))
            setBackgroundResource(R.drawable.bg_lucent_subcard_ripple)
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (8 * dp).toInt()
            }
            setOnClickListener { v ->
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                sheet.dismiss()
            }
        }
        LucentMotion.attachPressScale(btnCancel)
        contentCol.addView(btnCancel)
        body.addView(ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            addView(contentCol)
        })
        attachAndShow(sheet, body, registerDialog)
    }

    fun buildRegionRows(
        current: MySchoolRegion,
        onSelect: (MySchoolRegion) -> Unit
    ): List<SheetActionRow> = MySchoolRegion.entries.map { region ->
        val sub = when (region) {
            MySchoolRegion.GOSUSLUGI -> "ФГИС «Моя школа» через ЕПГУ · все регионы РФ"
            MySchoolRegion.MOSREG -> "Региональный школьный портал Московской области"
            MySchoolRegion.MOSCOW -> "Московская электронная школа (МЭШ)"
        }
        SheetActionRow(
            title = region.shortTitle,
            subtitle = sub,
            selected = region == current,
            onClick = { onSelect(region) }
        )
    }

    fun buildWidgetStyleRows(
        current: WidgetStyleMode,
        onSelect: (WidgetStyleMode) -> Unit
    ): List<SheetActionRow> = WidgetStyleMode.entries.map { mode ->
        val sub = when (mode) {
            WidgetStyleMode.WALLPAPER_AUTO -> "Стекло и акцент автоматически подстраиваются под обои и тему Nothing OS 5"
            WidgetStyleMode.WALLPAPER_RED -> "Стекло подстраивается под обои, акцент — фирменный Nothing Red"
            WidgetStyleMode.LUCENT_DARK -> "Всегда тёмное дымчатое стекло с акцентом Nothing Red"
        }
        SheetActionRow(
            title = mode.label,
            subtitle = sub,
            selected = mode == current,
            onClick = { onSelect(mode) }
        )
    }

    private class MaxHeightScrollView(
        context: Context,
        private val maxHeightPx: Int
    ) : ScrollView(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val mode = MeasureSpec.getMode(heightMeasureSpec)
            val size = MeasureSpec.getSize(heightMeasureSpec)
            val effectiveMax = if (mode == MeasureSpec.UNSPECIFIED) maxHeightPx else minOf(size, maxHeightPx)
            super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(effectiveMax, MeasureSpec.AT_MOST))
        }
    }

    private fun createBaseSheet(context: Context): BottomSheetDialog =
        BottomSheetDialog(context, R.style.Theme_LucentBottomSheet)

    private fun buildSheetContainer(
        context: Context,
        eyebrow: String,
        title: String,
        trailingBadge: String? = null,
        trailingBadgeColor: Int = Color.WHITE,
        accentEyebrow: Boolean = false,
        onClose: () -> Unit
    ): LinearLayout {
        val dp = context.resources.displayMetrics.density
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_lucent_sheet)
            setPadding((20 * dp).toInt(), (10 * dp).toInt(), (20 * dp).toInt(), (20 * dp).toInt())
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        // Верхняя ручка-индикатор свайпа
        val handle = View(context).apply {
            background = GradientDrawable().apply {
                cornerRadius = 999f * dp
                setColor(Color.parseColor("#38FFFFFF"))
            }
            layoutParams = LinearLayout.LayoutParams((38 * dp).toInt(), (4 * dp).toInt()).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = (14 * dp).toInt()
            }
        }
        root.addView(handle)

        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (16 * dp).toInt()
            }
        }

        val titleCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleCol.addView(TextView(context).apply {
            text = eyebrow
            typeface = Typeface.MONOSPACE
            textSize = 10f
            letterSpacing = 0.10f
            setTextColor(Color.parseColor(if (accentEyebrow) "#FFFF6B5B" else "#8CE6EAF0"))
        })
        titleCol.addView(TextView(context).apply {
            text = title
            textSize = 19.5f
            letterSpacing = -0.02f
            setLineSpacing(0f, 1.15f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(Color.WHITE)
            setPadding(0, (2 * dp).toInt(), 0, 0)
        })
        headerRow.addView(titleCol)

        if (!trailingBadge.isNullOrEmpty()) {
            headerRow.addView(TextView(context).apply {
                text = trailingBadge
                typeface = Typeface.MONOSPACE
                fontFeatureSettings = "tnum"
                textSize = if (trailingBadge.length > 5) 13f else 18f
                maxLines = 1
                setTextColor(trailingBadgeColor)
                setPadding((10 * dp).toInt(), (6 * dp).toInt(), (10 * dp).toInt(), 0)
            })
        }

        val closeBtn = ImageView(context).apply {
            setImageResource(R.drawable.ic_close)
            setColorFilter(Color.parseColor("#B3FFFFFF"))
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            contentDescription = "Закрыть"
            setBackgroundResource(R.drawable.bg_lucent_icon_btn_ripple)
            isClickable = true
            isFocusable = true
            setPadding((12 * dp).toInt(), (12 * dp).toInt(), (12 * dp).toInt(), (12 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams((44 * dp).toInt(), (44 * dp).toInt()).apply {
                topMargin = (2 * dp).toInt()
            }
            setOnClickListener { v ->
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                onClose()
            }
        }
        LucentMotion.attachPressScale(closeBtn)
        headerRow.addView(closeBtn)
        root.addView(headerRow)
        return root
    }

    private fun attachAndShow(
        sheet: BottomSheetDialog,
        content: LinearLayout,
        registerDialog: (Dialog) -> Unit
    ) {
        val dp = content.resources.displayMetrics.density
        val baseBottom = (20 * dp).toInt()
        ViewCompat.setOnApplyWindowInsetsListener(content) { v, insets ->
            val safe = insets.getInsets(
                WindowInsetsCompat.Type.navigationBars() or WindowInsetsCompat.Type.ime()
            )
            v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, baseBottom + safe.bottom)
            insets
        }
        sheet.setContentView(content)
        sheet.setOnShowListener {
            val container = sheet.findViewById<FrameLayout>(com.google.android.material.R.id.design_bottom_sheet)
            if (container != null) {
                container.setBackgroundColor(Color.TRANSPARENT)
                val behavior = BottomSheetBehavior.from(container)
                behavior.state = BottomSheetBehavior.STATE_EXPANDED
                behavior.skipCollapsed = true
            }
            LucentMotion.animateSheetContentEntrance(content)
        }
        registerDialog(sheet)
        sheet.show()
    }

    private fun makeFieldLabel(
        context: Context,
        label: String,
        dp: Float,
        topMarginDp: Int = 0
    ): TextView = TextView(context).apply {
        text = label
        typeface = Typeface.MONOSPACE
        textSize = 10f
        letterSpacing = 0.09f
        setTextColor(Color.parseColor("#8CE6EAF0"))
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            topMargin = (topMarginDp * dp).toInt()
            bottomMargin = (6 * dp).toInt()
        }
    }

    private fun makeLucentField(
        context: Context,
        hintText: String,
        initialValue: String,
        inputType: Int,
        imeAction: Int,
        dp: Float,
        monospace: Boolean = false,
        maxLength: Int = 0
    ): EditText = EditText(context).apply {
        hint = hintText
        setText(initialValue)
        this.inputType = inputType
        this.imeOptions = imeAction
        if (maxLength > 0) {
            filters = arrayOf(InputFilter.LengthFilter(maxLength))
        }
        isSingleLine = true
        textSize = 15.5f
        if (monospace) typeface = Typeface.MONOSPACE
        minHeight = (50 * dp).toInt()
        setTextColor(Color.WHITE)
        setHintTextColor(Color.parseColor("#8CE6EAF0"))
        setBackgroundResource(R.drawable.bg_lucent_input)
        setPadding((14 * dp).toInt(), (12 * dp).toInt(), (14 * dp).toInt(), (12 * dp).toInt())
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
    }

    private fun makePrimaryButton(
        context: Context,
        label: String,
        dp: Float,
        onClick: (View) -> Unit
    ): TextView = TextView(context).apply {
        text = label
        typeface = Typeface.MONOSPACE
        textSize = 11.5f
        letterSpacing = 0.06f
        setTypeface(typeface, Typeface.BOLD)
        gravity = Gravity.CENTER
        minHeight = (50 * dp).toInt()
        setPadding((16 * dp).toInt(), (12 * dp).toInt(), (16 * dp).toInt(), (12 * dp).toInt())
        setTextColor(Color.WHITE)
        setBackgroundResource(R.drawable.bg_lucent_button_ripple)
        isClickable = true
        isFocusable = true
        setOnClickListener(onClick)
        LucentMotion.attachPressScale(this)
    }

    private fun makeDangerButton(
        context: Context,
        label: String,
        dp: Float,
        onClick: (View) -> Unit
    ): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        minimumHeight = (48 * dp).toInt()
        setPadding((14 * dp).toInt(), (10 * dp).toInt(), (16 * dp).toInt(), (10 * dp).toInt())
        setBackgroundResource(R.drawable.bg_lucent_danger_ripple)
        isClickable = true
        isFocusable = true
        addView(ImageView(context).apply {
            setImageResource(R.drawable.ic_trash)
            setColorFilter(Color.parseColor("#FFFF6B5B"))
            layoutParams = LinearLayout.LayoutParams((17 * dp).toInt(), (17 * dp).toInt()).apply {
                marginEnd = (8 * dp).toInt()
            }
        })
        addView(TextView(context).apply {
            text = label
            typeface = Typeface.MONOSPACE
            textSize = 11f
            letterSpacing = 0.05f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor("#FFFF6B5B"))
        })
        setOnClickListener(onClick)
        LucentMotion.attachPressScale(this)
    }

    internal fun parseTimeOrNull(raw: String): LocalTime? {
        val cleaned = raw.replace('.', ':').trim()
        val parts = cleaned.split(':')
        if (parts.size != 2) return null
        val h = parts[0].toIntOrNull() ?: return null
        val m = parts[1].toIntOrNull() ?: return null
        if (h !in 0..23 || m !in 0..59) return null
        return LocalTime.of(h, m)
    }
}
