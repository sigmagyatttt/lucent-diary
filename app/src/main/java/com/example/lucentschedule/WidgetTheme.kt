package com.example.lucentschedule

import android.app.WallpaperManager
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.os.Build
import androidx.annotation.ColorInt
import androidx.annotation.DrawableRes
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils

enum class WidgetStyleMode(val key: String, val label: String) {
    WALLPAPER_AUTO("wallpaper_auto", "Авто (обои)"),
    WALLPAPER_RED("wallpaper_red", "Обои + Red"),
    LUCENT_DARK("lucent_dark", "Lucent Dark");

    companion object {
        fun fromKey(raw: String?): WidgetStyleMode =
            entries.firstOrNull { it.key == raw } ?: WALLPAPER_AUTO
    }
}

data class WidgetPalette(
    @param:DrawableRes val cardBackgroundRes: Int,
    @param:ColorInt val primaryText: Int,
    @param:ColorInt val secondaryText: Int,
    @param:ColorInt val mutedText: Int,
    @param:ColorInt val nextLabelText: Int,
    @param:ColorInt val nextSummaryText: Int,
    @param:ColorInt val activeAccent: Int,
    @param:ColorInt val inactiveAccent: Int,
    @param:ColorInt val ringTrackActive: Int,
    @param:ColorInt val ringTrackInactive: Int,
    @param:ColorInt val ringArcInactive: Int,
    val isDarkSurface: Boolean
)

object WidgetThemePrefs {

    private const val PREFS_NAME = "lucent_widget_theme"
    private const val KEY_MODE = "widget_style_mode"

    fun getMode(context: Context): WidgetStyleMode {
        val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return WidgetStyleMode.fromKey(sp.getString(KEY_MODE, null))
    }

    fun setMode(context: Context, mode: WidgetStyleMode) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_MODE, mode.key)
            .apply()
    }

    fun resolvePalette(context: Context): WidgetPalette {
        val appContext = context.applicationContext
        val mode = getMode(appContext)
        val systemNight = isSystemNightMode(appContext)
        val isDark = mode == WidgetStyleMode.LUCENT_DARK ||
            Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            systemNight

        if (mode == WidgetStyleMode.LUCENT_DARK) {
            return WidgetPalette(
                cardBackgroundRes = R.drawable.bg_lucent_card_dark,
                primaryText = Color.parseColor("#F5FFFFFF"),
                secondaryText = Color.parseColor("#B3FFFFFF"),
                mutedText = Color.parseColor("#8CFFFFFF"),
                nextLabelText = Color.parseColor("#80FFFFFF"),
                nextSummaryText = Color.parseColor("#E6FFFFFF"),
                activeAccent = Color.parseColor("#E04E3A"),
                inactiveAccent = Color.parseColor("#B3FFFFFF"),
                ringTrackActive = Color.parseColor("#2BFFFFFF"),
                ringTrackInactive = Color.parseColor("#1FFFFFFF"),
                ringArcInactive = Color.parseColor("#80FFFFFF"),
                isDarkSurface = true
            )
        }

        val primaryText = ContextCompat.getColor(appContext, R.color.lucent_widget_text_primary)
        val secondaryText = ContextCompat.getColor(appContext, R.color.lucent_widget_text_secondary)
        val mutedText = ContextCompat.getColor(appContext, R.color.lucent_widget_text_muted)
        val nextLabel = ContextCompat.getColor(appContext, R.color.lucent_widget_text_next_label)
        val nextSummary = ContextCompat.getColor(appContext, R.color.lucent_widget_text_next_summary)

        val accent = when (mode) {
            WidgetStyleMode.WALLPAPER_RED -> if (isDark) {
                Color.parseColor("#E04E3A")
            } else {
                Color.parseColor("#C93D2B")
            }

            WidgetStyleMode.WALLPAPER_AUTO -> resolveWallpaperAccent(appContext, isDark)
            WidgetStyleMode.LUCENT_DARK -> Color.parseColor("#E04E3A")
        }

        val trackActive = if (isDark) {
            ColorUtils.setAlphaComponent(primaryText, 0x2B)
        } else {
            ColorUtils.setAlphaComponent(primaryText, 0x22)
        }
        val trackInactive = if (isDark) {
            ColorUtils.setAlphaComponent(primaryText, 0x1F)
        } else {
            ColorUtils.setAlphaComponent(primaryText, 0x18)
        }
        val arcInactive = ColorUtils.setAlphaComponent(primaryText, 0x7A)

        return WidgetPalette(
            cardBackgroundRes = R.drawable.bg_lucent_card,
            primaryText = primaryText,
            secondaryText = secondaryText,
            mutedText = mutedText,
            nextLabelText = nextLabel,
            nextSummaryText = nextSummary,
            activeAccent = accent,
            inactiveAccent = secondaryText,
            ringTrackActive = trackActive,
            ringTrackInactive = trackInactive,
            ringArcInactive = arcInactive,
            isDarkSurface = isDark
        )
    }

    private fun isSystemNightMode(context: Context): Boolean {
        val uiMode = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        return uiMode == Configuration.UI_MODE_NIGHT_YES
    }

    @ColorInt
    private fun resolveWallpaperAccent(context: Context, isDark: Boolean): Int {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val resId = if (isDark) {
                android.R.color.system_accent1_200
            } else {
                android.R.color.system_accent1_600
            }
            val raw = runCatching { ContextCompat.getColor(context, resId) }.getOrNull()
            if (raw != null) {
                return tuneAccentContrast(raw, isDark)
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            val wpColor = runCatching {
                val wm = WallpaperManager.getInstance(context)
                val colors = wm.getWallpaperColors(WallpaperManager.FLAG_SYSTEM)
                colors?.secondaryColor?.toArgb() ?: colors?.primaryColor?.toArgb()
            }.getOrNull()
            if (wpColor != null) {
                return tuneAccentContrast(wpColor, isDark)
            }
        }

        return if (isDark) Color.parseColor("#E04E3A") else Color.parseColor("#C93D2B")
    }

    /**
     * Подправляет яркость/насыщенность цвета обоев, чтобы дуга прогресса и подпись урока
     * всегда уверенно читались на полупрозрачном стекле (и в тёмной, и в светлой теме).
     */
    @ColorInt
    internal fun tuneAccentContrast(@ColorInt color: Int, isDarkSurface: Boolean): Int {
        val hsl = FloatArray(3)
        ColorUtils.colorToHSL(color, hsl)
        // Если обои почти монохромные, сохраняем спокойный оттенок с хорошей яркостью
        hsl[1] = if (hsl[1] < 0.08f) hsl[1] else hsl[1].coerceIn(0.32f, 0.88f)
        hsl[2] = if (isDarkSurface) {
            hsl[2].coerceIn(0.62f, 0.80f)
        } else {
            hsl[2].coerceIn(0.34f, 0.50f)
        }
        return ColorUtils.HSLToColor(hsl) or (0xFF shl 24)
    }
}
