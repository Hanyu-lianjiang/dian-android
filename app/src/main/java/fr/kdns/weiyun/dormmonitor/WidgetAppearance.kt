package fr.kdns.weiyun.dormmonitor

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.util.TypedValue
import android.widget.RemoteViews
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.luminance
import androidx.core.content.edit
import androidx.core.graphics.ColorUtils
import androidx.core.text.bold
import androidx.core.text.buildSpannedString
import androidx.core.text.scale
import java.util.Locale
import kotlin.math.roundToInt

/** Recolor existing widget views without fetching or persisting monitoring data. */
object WidgetAppearance {
    const val NORMAL = "normal"
    const val WARNING = "warning"
    const val ERROR = "error"
    const val LOADING = "loading"
    private const val STATUS_STYLE = "status_style_"
    private const val VALUE_STYLE = "value_style_"

    internal data class Swatch(val foreground: Int, val container: Int)

    private fun scheme(context: Context): ColorScheme {
        val p = Appearance.read(context.getSharedPreferences("appearance", 0))
        val dark = when (p.mode) { "dark" -> true; "light" -> false; else -> context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES }
        val c = if (Build.VERSION.SDK_INT >= 31 && p.palette == "wallpaper") {
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        } else tonalScheme(paletteOptions.find { it.id == p.palette }?.color ?: Color(0xFF000000 or p.custom.toLong(16)), dark)
        return if (dark && p.black) c.copy(surfaceContainer = Color.Black) else c
    }
    internal fun swatch(context: Context, style: String) = swatch(scheme(context), style)
    private fun swatch(c: ColorScheme, style: String): Swatch {
        val dark = c.surfaceContainer.luminance() < .5f
        val accent = when (style) {
            WARNING, LOADING -> if (dark) 0xFFEDC070.toInt() else 0xFF865918.toInt()
            ERROR -> c.error.toArgb()
            else -> c.primary.toArgb()
        }
        // A subtle wash of the same state color keeps the pill part of the card.
        fun blend(from: Int, to: Int, amount: Float) = ColorUtils.setAlphaComponent(ColorUtils.blendARGB(from, to, amount), 255)
        val container = blend(c.surfaceContainer.toArgb(), accent, .09f)
        val readable = if (ColorUtils.calculateContrast(accent, container) >= 4.5) accent else {
            val target = if (dark) android.graphics.Color.WHITE else android.graphics.Color.BLACK
            var low = 0f
            var high = 1f
            repeat(16) {
                val middle = (low + high) / 2
                if (ColorUtils.calculateContrast(blend(accent, target, middle), container) >= 4.5) high = middle else low = middle
            }
            blend(accent, target, high)
        }
        return Swatch(readable, container)
    }
    @JvmStatic fun accent(context: Context) = swatch(context, NORMAL).foreground

    // RemoteViews preserves framework spans. One auto-sized line keeps the unit
    // on the number's baseline, including during a resize or a partial update.
    @JvmStatic fun setReading(context: Context, views: RemoteViews, remaining: Double?) {
        val value = remaining?.let { String.format(Locale.US, "%.2f", it) }
        val text = buildSpannedString {
            bold { append(value ?: context.getString(R.string.widget_empty)) }
            if (value != null) scale(.4f) {
                append('\u00a0')
                append(context.getString(R.string.widget_unit))
            }
        }
        views.setTextViewText(R.id.widget_remaining, text)
    }

    private fun applyLabel(views: RemoteViews, colors: Swatch) {
        views.setInt(R.id.widget_status_background, "setColorFilter", colors.container)
        views.setTextColor(R.id.widget_status, colors.foreground)
        views.setInt(R.id.widget_status_dot, "setColorFilter", colors.foreground)
    }

    /** Partial updates change just the badge. Keep a low reading highlighted. */
    @JvmStatic fun updateBadge(context: Context, views: RemoteViews, widgetId: Int, style: String) {
        applyLabel(views, swatch(context, style))
        context.getSharedPreferences(DormWidgetProvider.PREFS_NAME, 0).edit {
            putString(STATUS_STYLE + widgetId, style)
        }
    }

    @JvmStatic fun forgetStatus(context: Context, widgetId: Int) {
        context.getSharedPreferences(DormWidgetProvider.PREFS_NAME, 0).edit {
            remove(STATUS_STYLE + widgetId)
            remove(VALUE_STYLE + widgetId)
        }
    }

    @JvmStatic fun apply(context: Context, views: RemoteViews, widgetId: Int? = null, style: String = NORMAL) {
        val valueStyle = if (style == LOADING) NORMAL else style
        applyColors(views, scheme(context), style, valueStyle)
        val options = if (widgetId != null) runCatching {
            AppWidgetManager.getInstance(context).getAppWidgetOptions(widgetId)
        }.getOrNull() else null
        fitLayout(context, views, options)
        // Only presentation roles are retained, never readings or account data.
        if (widgetId != null) context.getSharedPreferences(DormWidgetProvider.PREFS_NAME, 0).edit {
            putString(STATUS_STYLE + widgetId, style)
            putString(VALUE_STYLE + widgetId, valueStyle)
        }
    }

    // Labels share the available space with the auto-sized meter reading. At
    // high font scales, unconstrained labels can reduce that entire row to 0dp.
    // Use the launcher's smaller orientation and restore sp on larger widgets.
    @JvmStatic @JvmOverloads
    fun fitLayout(context: Context, views: RemoteViews, options: Bundle?,
                  fontScale: Float = context.resources.configuration.fontScale) {
        val density = context.resources.displayMetrics.density
        val width = (options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH) ?: 0).coerceAtLeast(180)
        val height = (options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT) ?: 0).coerceAtLeast(110)
        val limit = minOf(width / 162f, height / 96f)
        fun px(dp: Int) = (dp * density).roundToInt()
        // Restore the original 18dp insets as the card grows.
        val horizontal = (14 + (width - 180) / 20).coerceAtMost(18)
        val vertical = (10 + (height - 110) / 8).coerceAtMost(18)
        views.setViewPadding(R.id.widget_content, px(horizontal), px(vertical), px(horizontal), px(vertical))
        // Align a 20dp glyph with the timestamp inside the 48dp touch target.
        val bottom = vertical - 2
        views.setViewPadding(R.id.widget_refresh, px(14), px(28 - bottom), px(14), px(bottom))

        fun label(id: Int, sp: Float, maxScale: Float = limit) {
            if (fontScale > maxScale) views.setTextViewTextSize(id, TypedValue.COMPLEX_UNIT_DIP, sp * maxScale)
            else views.setTextViewTextSize(id, TypedValue.COMPLEX_UNIT_SP, sp)
        }
        label(R.id.widget_title, 14f)
        label(R.id.widget_status, 11f)
        label(R.id.widget_location, 11f)
        // Both timestamps need 118dp at 11sp. Reserve the same end gap as the
        // reading so the text stays outside the refresh button's hit area.
        val timeWidth = width - 2 * horizontal - 34
        label(R.id.widget_updated, 11f, minOf(limit, timeWidth / 118f))
    }

    private fun applyColors(views: RemoteViews, c: ColorScheme, style: String, valueStyle: String) {
        views.setInt(R.id.widget_background_tint, "setColorFilter", c.surfaceContainer.toArgb())
        views.setInt(R.id.widget_icon, "setColorFilter", c.primary.toArgb())
        views.setTextColor(R.id.widget_title, c.onSurface.toArgb())
        listOf(R.id.widget_location, R.id.widget_updated).forEach { views.setTextColor(it, c.onSurfaceVariant.toArgb()) }
        views.setInt(R.id.widget_refresh, "setColorFilter", c.primary.toArgb())
        val badge = swatch(c, style)
        applyLabel(views, badge)
        val value = if (valueStyle == style) badge else swatch(c, valueStyle)
        views.setTextColor(R.id.widget_remaining, value.foreground)
    }

    internal fun recolor(context: Context, views: RemoteViews, widgetId: Int, colors: ColorScheme = scheme(context)) {
        val prefs = context.getSharedPreferences(DormWidgetProvider.PREFS_NAME, 0)
        applyColors(views, colors, prefs.getString(STATUS_STYLE + widgetId, NORMAL) ?: NORMAL,
            prefs.getString(VALUE_STYLE + widgetId, NORMAL) ?: NORMAL)
    }

    fun updateAll(context: Context) {
        val manager = AppWidgetManager.getInstance(context)
        val ids = manager.getAppWidgetIds(ComponentName(context, DormWidgetProvider::class.java))
        if (ids.isEmpty()) return
        val colors = scheme(context)
        ids.forEach { id ->
            val views = RemoteViews(context.packageName, R.layout.widget_dorm_electric)
            recolor(context, views, id, colors)
            manager.partiallyUpdateAppWidget(id, views)
        }
    }
}
