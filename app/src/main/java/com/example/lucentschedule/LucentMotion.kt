package com.example.lucentschedule

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ArgbEvaluator
import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import android.widget.ImageView
import android.widget.TextView

/**
 * Единый слой GPU-анимаций Lucent с уважением к системному Reduced Motion.
 * Все переходы прерываемые, используют единые кривые Nothing OS и автоматически
 * отменяются при detach View, чтобы исключить утечки памяти.
 */
object LucentMotion {

    val EASE_OUT_UI = PathInterpolator(0.23f, 1f, 0.32f, 1f)
    val EASE_DRAWER = PathInterpolator(0.32f, 0.72f, 0f, 1f)
    val EASE_IN_OUT = PathInterpolator(0.77f, 0f, 0.175f, 1f)
    val EASE_ICON = PathInterpolator(0.2f, 0f, 0f, 1f)

    private const val TAG_SPIN_ANIM = 0x7A4C0001
    private const val TAG_PULSE_ANIM = 0x7A4C0002
    private const val TAG_DRAWER_ANIM = 0x7A4C0003
    private const val TAG_AVG_ANIM = 0x7A4C0004
    private const val TAG_PRESS_BOUND = 0x7A4C0005

    val isMotionEnabled: Boolean
        get() = ValueAnimator.areAnimatorsEnabled()

    @SuppressLint("ClickableViewAccessibility")
    fun attachPressScale(view: View) {
        if (view.getTag(TAG_PRESS_BOUND) == true) return
        view.setTag(TAG_PRESS_BOUND, true)
        view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit
            override fun onViewDetachedFromWindow(v: View) {
                v.animate().cancel()
                v.scaleX = 1f
                v.scaleY = 1f
            }
        })
        view.setOnTouchListener { v, event ->
            if (!isMotionEnabled) return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (!v.isEnabled) return@setOnTouchListener false
                    v.animate().cancel()
                    v.animate()
                        .scaleX(0.96f)
                        .scaleY(0.96f)
                        .setDuration(110L)
                        .setInterpolator(EASE_OUT_UI)
                        .start()
                }

                MotionEvent.ACTION_UP,
                MotionEvent.ACTION_CANCEL -> {
                    // Всегда возвращаем 1f, даже если кнопка стала disabled во время тапа
                    v.animate().cancel()
                    v.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(150L)
                        .setInterpolator(EASE_OUT_UI)
                        .start()
                }
            }
            false
        }
    }

    /**
     * Быстрый направленный микро-переход для вкладок и переключения дней (150мс, без двойного стека).
     */
    fun animateContentSwap(view: View, direction: Int = 0) {
        view.animate().cancel()
        if (!isMotionEnabled) {
            view.alpha = 1f
            view.translationX = 0f
            view.translationY = 0f
            return
        }
        val dp = view.resources.displayMetrics.density
        val shiftX = when {
            direction > 0 -> 8f * dp
            direction < 0 -> -8f * dp
            else -> 0f
        }
        val shiftY = if (direction == 0) 6f * dp else 0f
        view.alpha = 0f
        view.translationX = shiftX
        view.translationY = shiftY
        view.animate()
            .alpha(1f)
            .translationX(0f)
            .translationY(0f)
            .setDuration(150L)
            .setInterpolator(EASE_OUT_UI)
            .start()
    }

    /**
     * Прицельная прерываемая шторка ДЗ внутри карточки урока (без ChangeBounds по всему списку).
     */
    fun animateLessonDrawer(drawer: ViewGroup, chevron: ImageView, expanded: Boolean) {
        (drawer.getTag(TAG_DRAWER_ANIM) as? ValueAnimator)?.cancel()
        drawer.setTag(TAG_DRAWER_ANIM, null)
        drawer.animate().cancel()
        animateChevron(chevron, expanded, animate = true)

        if (!isMotionEnabled) {
            drawer.visibility = if (expanded) View.VISIBLE else View.GONE
            drawer.alpha = 1f
            drawer.translationY = 0f
            drawer.layoutParams = drawer.layoutParams.apply {
                height = ViewGroup.LayoutParams.WRAP_CONTENT
            }
            return
        }

        val dp = drawer.resources.displayMetrics.density
        val parentWidth = (drawer.parent as? View)?.let { p ->
            (p.width - p.paddingLeft - p.paddingRight).coerceAtLeast(1)
        } ?: drawer.resources.displayMetrics.widthPixels

        if (expanded) {
            val startH = if (drawer.visibility == View.VISIBLE && drawer.height > 0) drawer.height else 0
            drawer.visibility = View.VISIBLE
            drawer.measure(
                View.MeasureSpec.makeMeasureSpec(parentWidth, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            )
            val targetH = drawer.measuredHeight.coerceAtLeast(1)
            drawer.layoutParams = drawer.layoutParams.apply { height = startH }
            drawer.alpha = 0f
            drawer.translationY = -6f * dp
            drawer.animate()
                .alpha(1f)
                .translationY(0f)
                .setStartDelay(25L)
                .setDuration(190L)
                .setInterpolator(EASE_OUT_UI)
                .start()

            val anim = ValueAnimator.ofInt(startH, targetH).apply {
                duration = 220L
                interpolator = EASE_DRAWER
                addUpdateListener { va ->
                    val h = va.animatedValue as Int
                    val lp = drawer.layoutParams
                    if (lp.height != h) {
                        lp.height = h
                        drawer.requestLayout()
                    }
                }
                addListener(object : AnimatorListenerAdapter() {
                    private var cancelled = false
                    override fun onAnimationCancel(animation: Animator) {
                        cancelled = true
                    }
                    override fun onAnimationEnd(animation: Animator) {
                        if (drawer.getTag(TAG_DRAWER_ANIM) === animation) {
                            drawer.setTag(TAG_DRAWER_ANIM, null)
                        }
                        if (!cancelled) {
                            drawer.layoutParams = drawer.layoutParams.apply {
                                height = ViewGroup.LayoutParams.WRAP_CONTENT
                            }
                        }
                    }
                })
            }
            attachCancelOnDetach(drawer, TAG_DRAWER_ANIM, anim)
            anim.start()
        } else {
            val startH = drawer.height
            if (startH <= 0 || drawer.visibility != View.VISIBLE) {
                drawer.visibility = View.GONE
                return
            }
            drawer.animate()
                .alpha(0f)
                .translationY(-6f * dp)
                .setDuration(120L)
                .setInterpolator(EASE_OUT_UI)
                .start()

            val anim = ValueAnimator.ofInt(startH, 0).apply {
                duration = 150L
                interpolator = EASE_OUT_UI
                addUpdateListener { va ->
                    val h = va.animatedValue as Int
                    val lp = drawer.layoutParams
                    if (lp.height != h) {
                        lp.height = h
                        drawer.requestLayout()
                    }
                }
                addListener(object : AnimatorListenerAdapter() {
                    private var cancelled = false
                    override fun onAnimationCancel(animation: Animator) {
                        cancelled = true
                    }
                    override fun onAnimationEnd(animation: Animator) {
                        if (drawer.getTag(TAG_DRAWER_ANIM) === animation) {
                            drawer.setTag(TAG_DRAWER_ANIM, null)
                        }
                        if (!cancelled) {
                            drawer.visibility = View.GONE
                            drawer.alpha = 1f
                            drawer.translationY = 0f
                            drawer.layoutParams = drawer.layoutParams.apply {
                                height = ViewGroup.LayoutParams.WRAP_CONTENT
                            }
                        }
                    }
                })
            }
            attachCancelOnDetach(drawer, TAG_DRAWER_ANIM, anim)
            anim.start()
        }
    }

    fun animateChevron(chevron: ImageView, expanded: Boolean, animate: Boolean = true) {
        val target = if (expanded) 180f else 0f
        chevron.animate().cancel()
        if (!animate || !isMotionEnabled) {
            chevron.rotation = target
            return
        }
        chevron.animate()
            .rotation(target)
            .setDuration(if (expanded) 200L else 150L)
            .setInterpolator(EASE_DRAWER)
            .start()
    }

    fun animateIconCrossFade(outIcon: View, inIcon: View) {
        outIcon.animate().cancel()
        inIcon.animate().cancel()
        if (!isMotionEnabled) {
            outIcon.alpha = 0f
            outIcon.scaleX = 1f
            outIcon.scaleY = 1f
            inIcon.alpha = 1f
            inIcon.scaleX = 1f
            inIcon.scaleY = 1f
            return
        }
        outIcon.animate()
            .alpha(0f)
            .scaleX(0.25f)
            .scaleY(0.25f)
            .setDuration(180L)
            .setInterpolator(EASE_ICON)
            .start()
        inIcon.alpha = 0f
        inIcon.scaleX = 0.25f
        inIcon.scaleY = 0.25f
        inIcon.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(220L)
            .setInterpolator(EASE_ICON)
            .start()
    }

    fun animateBarSweep(barContainer: ViewGroup) {
        if (!isMotionEnabled) return
        val count = minOf(barContainer.childCount, 4)
        for (i in 0 until count) {
            val seg = barContainer.getChildAt(i) ?: continue
            seg.animate().cancel()
            seg.pivotX = 0f
            seg.scaleX = 0f
            seg.animate()
                .scaleX(1f)
                .setStartDelay(i * 35L)
                .setDuration(240L)
                .setInterpolator(EASE_OUT_UI)
                .start()
        }
    }

    fun animateRollingAverage(
        textView: TextView,
        fromAvg: Double,
        toAvg: Double,
        fromColor: Int,
        toColor: Int,
        formatter: (Double) -> String
    ) {
        (textView.getTag(TAG_AVG_ANIM) as? ValueAnimator)?.cancel()
        textView.setTag(TAG_AVG_ANIM, null)
        if (!isMotionEnabled || kotlin.math.abs(fromAvg - toAvg) < 0.001) {
            textView.text = formatter(toAvg)
            textView.setTextColor(toColor)
            return
        }
        val evaluator = ArgbEvaluator()
        val anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 180L
            interpolator = EASE_OUT_UI
            addUpdateListener { va ->
                val f = va.animatedFraction
                val cur = fromAvg + (toAvg - fromAvg) * f
                textView.text = formatter(cur)
                textView.setTextColor(evaluator.evaluate(f, fromColor, toColor) as Int)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (textView.getTag(TAG_AVG_ANIM) === animation) {
                        textView.setTag(TAG_AVG_ANIM, null)
                    }
                    textView.text = formatter(toAvg)
                    textView.setTextColor(toColor)
                }
            })
        }
        attachCancelOnDetach(textView, TAG_AVG_ANIM, anim)
        anim.start()
    }

    fun animateScaleXProgress(barFill: View, fraction: Float) {
        val target = fraction.coerceIn(0f, 1f)
        barFill.pivotX = 0f
        barFill.animate().cancel()
        if (!isMotionEnabled) {
            barFill.scaleX = target
            return
        }
        barFill.animate()
            .scaleX(target)
            .setDuration(140L)
            .setInterpolator(LinearInterpolator())
            .start()
    }

    fun animateBannerReveal(banner: View) {
        banner.animate().cancel()
        if (!isMotionEnabled) {
            banner.alpha = 1f
            banner.translationY = 0f
            banner.scaleX = 1f
            banner.scaleY = 1f
            return
        }
        val dp = banner.resources.displayMetrics.density
        banner.alpha = 0f
        banner.translationY = -8f * dp
        banner.scaleX = 0.97f
        banner.scaleY = 0.97f
        banner.animate()
            .alpha(1f)
            .translationY(0f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(220L)
            .setInterpolator(EASE_OUT_UI)
            .start()
    }

    fun animateWidgetPreviewSettle(host: View, ringView: View?) {
        host.animate().cancel()
        ringView?.animate()?.cancel()
        if (!isMotionEnabled) {
            host.alpha = 1f
            host.scaleX = 1f
            host.scaleY = 1f
            ringView?.apply {
                rotation = 0f
                alpha = 1f
            }
            return
        }
        host.scaleX = 0.97f
        host.scaleY = 0.97f
        host.alpha = 0.88f
        host.animate()
            .scaleX(1f)
            .scaleY(1f)
            .alpha(1f)
            .setDuration(180L)
            .setInterpolator(EASE_OUT_UI)
            .start()
        ringView?.apply {
            rotation = -10f
            alpha = 0.65f
            animate()
                .rotation(0f)
                .alpha(1f)
                .setDuration(200L)
                .setInterpolator(EASE_OUT_UI)
                .start()
        }
    }

    fun animateSheetContentEntrance(content: View) {
        content.animate().cancel()
        if (!isMotionEnabled) {
            content.alpha = 1f
            content.translationY = 0f
            return
        }
        val dp = content.resources.displayMetrics.density
        content.alpha = 0f
        content.translationY = 12f * dp
        content.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(210L)
            .setInterpolator(EASE_DRAWER)
            .start()
    }

    fun animatePillEnter(pill: View) {
        pill.animate().cancel()
        if (!isMotionEnabled) {
            pill.alpha = 1f
            pill.scaleX = 1f
            pill.scaleY = 1f
            pill.translationX = 0f
            return
        }
        val dp = pill.resources.displayMetrics.density
        pill.alpha = 0f
        pill.scaleX = 0.90f
        pill.scaleY = 0.90f
        pill.translationX = 6f * dp
        pill.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .translationX(0f)
            .setDuration(160L)
            .setInterpolator(EASE_OUT_UI)
            .start()
    }

    fun animatePillExit(pill: View, onEnd: () -> Unit) {
        pill.animate().cancel()
        if (!isMotionEnabled) {
            onEnd()
            return
        }
        pill.animate()
            .alpha(0f)
            .scaleX(0.90f)
            .scaleY(0.90f)
            .setDuration(120L)
            .setInterpolator(EASE_OUT_UI)
            .withEndAction(onEnd)
            .start()
    }

    fun setSyncSpin(icon: ImageView, spinning: Boolean) {
        val existing = icon.getTag(TAG_SPIN_ANIM) as? ObjectAnimator
        if (!spinning || !isMotionEnabled) {
            existing?.cancel()
            icon.setTag(TAG_SPIN_ANIM, null)
            icon.rotation = 0f
            return
        }
        if (existing != null && existing.isRunning) return
        val anim = ObjectAnimator.ofFloat(icon, View.ROTATION, 0f, 360f).apply {
            duration = 900L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
        }
        attachCancelOnDetach(icon, TAG_SPIN_ANIM, anim)
        anim.start()
    }

    fun setPulseDot(dot: View, pulsing: Boolean) {
        val existing = dot.getTag(TAG_PULSE_ANIM) as? ObjectAnimator
        if (!pulsing || !isMotionEnabled) {
            existing?.cancel()
            dot.setTag(TAG_PULSE_ANIM, null)
            dot.alpha = 1f
            dot.scaleX = 1f
            dot.scaleY = 1f
            return
        }
        if (existing != null && existing.isRunning) return
        val anim = ObjectAnimator.ofPropertyValuesHolder(
            dot,
            PropertyValuesHolder.ofFloat(View.ALPHA, 1f, 0.35f),
            PropertyValuesHolder.ofFloat(View.SCALE_X, 1f, 1.18f),
            PropertyValuesHolder.ofFloat(View.SCALE_Y, 1f, 1.18f)
        ).apply {
            duration = 750L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            interpolator = EASE_IN_OUT
        }
        attachCancelOnDetach(dot, TAG_PULSE_ANIM, anim)
        anim.start()
    }

    private fun attachCancelOnDetach(view: View, tagKey: Int, anim: Animator) {
        view.setTag(tagKey, anim)
        view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit
            override fun onViewDetachedFromWindow(v: View) {
                if (v.getTag(tagKey) === anim) {
                    anim.cancel()
                    v.setTag(tagKey, null)
                }
                v.removeOnAttachStateChangeListener(this)
            }
        })
    }
}
