package com.example.lucentschedule

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.transition.ChangeBounds
import android.transition.Fade
import android.transition.TransitionManager
import android.transition.TransitionSet
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import android.widget.ImageView

/**
 * Единый слой GPU-анимаций Lucent с уважением к системному Reduced Motion.
 * Используются только композиторные свойства (alpha, translationY, scale, rotation)
 * и контролируемый ChangeBounds для плавного раскрытия карточек ДЗ.
 */
object LucentMotion {

    private val EASE_OUT_EXPO = PathInterpolator(0.22f, 1f, 0.36f, 1f)
    private val EASE_DRAWER = PathInterpolator(0.32f, 0.72f, 0f, 1f)
    private const val TAG_SPIN_ANIM = 0x7A4C0001

    val isMotionEnabled: Boolean
        get() = ValueAnimator.areAnimatorsEnabled()

    @SuppressLint("ClickableViewAccessibility")
    fun attachPressScale(view: View) {
        view.setOnTouchListener { v, event ->
            if (!isMotionEnabled || !v.isEnabled) return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.animate().cancel()
                    v.animate()
                        .scaleX(0.96f)
                        .scaleY(0.96f)
                        .setDuration(110L)
                        .setInterpolator(EASE_OUT_EXPO)
                        .start()
                }

                MotionEvent.ACTION_UP,
                MotionEvent.ACTION_CANCEL -> {
                    v.animate().cancel()
                    v.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(150L)
                        .setInterpolator(EASE_OUT_EXPO)
                        .start()
                }
            }
            false
        }
    }

    fun beginDrawerTransition(container: ViewGroup) {
        TransitionManager.endTransitions(container)
        if (!isMotionEnabled) return
        val transition = TransitionSet().apply {
            ordering = TransitionSet.ORDERING_TOGETHER
            addTransition(
                ChangeBounds().apply {
                    duration = 230L
                    interpolator = EASE_DRAWER
                }
            )
            addTransition(
                Fade(Fade.IN).apply {
                    duration = 180L
                    startDelay = 35L
                    interpolator = EASE_OUT_EXPO
                }
            )
            addTransition(
                Fade(Fade.OUT).apply {
                    duration = 120L
                    interpolator = EASE_OUT_EXPO
                }
            )
        }
        TransitionManager.beginDelayedTransition(container, transition)
    }

    fun animateListEntrance(container: ViewGroup) {
        if (!isMotionEnabled) return
        val dp = container.resources.displayMetrics.density
        val count = minOf(container.childCount, 6)
        for (i in 0 until count) {
            val child = container.getChildAt(i) ?: continue
            val targetAlpha = child.alpha
            child.animate().cancel()
            child.alpha = 0f
            child.translationY = 8f * dp
            child.animate()
                .alpha(targetAlpha)
                .translationY(0f)
                .setStartDelay(i * 26L)
                .setDuration(220L)
                .setInterpolator(EASE_OUT_EXPO)
                .start()
        }
    }

    fun animateSectionReveal(view: View) {
        if (!isMotionEnabled) {
            view.alpha = 1f
            view.translationY = 0f
            return
        }
        val dp = view.resources.displayMetrics.density
        view.animate().cancel()
        view.alpha = 0f
        view.translationY = 6f * dp
        view.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(190L)
            .setInterpolator(EASE_OUT_EXPO)
            .start()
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
            .setDuration(200L)
            .setInterpolator(EASE_DRAWER)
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
            start()
        }
        icon.setTag(TAG_SPIN_ANIM, anim)
    }
}
