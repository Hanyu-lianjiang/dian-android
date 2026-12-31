package fr.kdns.weiyun.dormmonitor

import android.app.Instrumentation
import android.appwidget.AppWidgetManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.RemoteViews
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Native RemoteViews rendering with isolated presentation fixtures, no network. */
internal fun Instrumentation.verifyWidgetPalettes() {
        try {
            val directory = File(targetContext.getExternalFilesDir(null), "widget-verification").apply { mkdirs() }
            val prefs = targetContext.getSharedPreferences("appearance", 0)
            val original = Appearance.read(prefs)
            val checks = JSONArray()
            try {
                runOnMainSync {
                    val themes = paletteOptions.map { it.id to "477582" } +
                        listOf("FFFFFF", "000000", "FFFF00", "00FF00", "FF00FF").map { "custom" to it }
                    for ((palette, custom) in themes) for (mode in listOf("light", "dark", "black")) {
                        Appearance(mode = if (mode == "black") "dark" else mode, palette = palette, custom = custom, black = mode == "black").save(prefs)
                        for ((style, label) in listOf(WidgetAppearance.NORMAL to "正常", WidgetAppearance.WARNING to "电量偏低", WidgetAppearance.ERROR to "稍后重试", WidgetAppearance.LOADING to "正在同步")) {
                            val id = 99201
                            val remote = RemoteViews(targetContext.packageName, R.layout.widget_dorm_electric)
                            WidgetAppearance.apply(targetContext, remote, id, style)
                            remote.setTextViewText(R.id.widget_location, "塔影下L2号楼 · L2-505")
                            WidgetAppearance.setReading(targetContext, remote, if (style == WidgetAppearance.WARNING) 18.20 else 143.07)
                            remote.setTextViewText(R.id.widget_status, label)
                            remote.setTextViewText(R.id.widget_updated, "数据 16:29 · 同步 16:32")
                            val root = remote.apply(targetContext, FrameLayout(targetContext))
                            fun bounds(view: View) = Rect(0, 0, view.width, view.height).apply {
                                (root as ViewGroup).offsetDescendantRectToMyCoords(view, this)
                            }
                            val density = targetContext.resources.displayMetrics.density
                            val width = (320 * density).toInt()
                            val height = (200 * density).toInt()
                            root.measure(android.view.View.MeasureSpec.makeMeasureSpec(width, android.view.View.MeasureSpec.EXACTLY), android.view.View.MeasureSpec.makeMeasureSpec(height, android.view.View.MeasureSpec.EXACTLY))
                            root.layout(0, 0, width, height)
                            val colors = WidgetAppearance.swatch(targetContext, style)
                            val status = root.findViewById<TextView>(R.id.widget_status)
                            check(status.currentTextColor == colors.foreground)
                            check(ColorUtils.calculateContrast(colors.foreground, colors.container) >= 4.5)
                            val pill = root.findViewById<ImageView>(R.id.widget_status_background)
                            fun renderedColor(image: ImageView): Int {
                                val sample = Bitmap.createBitmap(image.width, image.height, Bitmap.Config.ARGB_8888)
                                image.draw(Canvas(sample))
                                val color = sample.getPixel(image.width / 2, image.height / 2)
                                sample.recycle()
                                return color
                            }
                            val renderedPill = renderedColor(pill)
                            val dot = root.findViewById<ImageView>(R.id.widget_status_dot)
                            check(bounds(pill).contains(bounds(dot)) && bounds(pill).contains(bounds(status)))
                            check(renderedColor(dot) == colors.foreground)
                            check(renderedPill == colors.container) { "Pill tint $palette $mode $style: ${Integer.toHexString(renderedPill)} expected ${Integer.toHexString(colors.container)} (${pill.width}x${pill.height})" }
                            val background = root.findViewById<ImageView>(R.id.widget_background_tint)
                            val cardColor = renderedColor(background)
                            val pillContrast = maxOf(ColorUtils.calculateContrast(colors.container, cardColor), ColorUtils.calculateContrast(cardColor, colors.container))
                            check(pillContrast <= 1.35) { "Pill too prominent: $palette $mode $style $pillContrast" }
                            check(status.width > 0 && pill.width > 0 && pill.height > 0)
                            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                            root.draw(Canvas(bitmap))
                            val name = "$palette-$custom-$mode-$style"
                            File(directory, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                            bitmap.recycle()
                            checks.put(JSONObject().put("theme", "$palette-$custom-$mode").put("state", style).put("labelContrast", ColorUtils.calculateContrast(colors.foreground, colors.container)).put("pillCardContrast", pillContrast))

                            // Reapplying a different palette must recolor both roles without
                            // rewriting content or forgetting the low/error presentation.
                            Appearance(mode = if (mode == "light") "dark" else "light", palette = "rose").save(prefs)
                            val patch = RemoteViews(targetContext.packageName, R.layout.widget_dorm_electric)
                            WidgetAppearance.recolor(targetContext, patch, id)
                            patch.reapply(targetContext, root)
                            check(status.text.toString() == label)
                            check(root.findViewById<TextView>(R.id.widget_remaining).text.toString() == if (style == WidgetAppearance.WARNING) "18.20\u00a0度" else "143.07\u00a0度")
                            check(status.currentTextColor == WidgetAppearance.swatch(targetContext, style).foreground)
                            check(root.findViewById<TextView>(R.id.widget_remaining).currentTextColor == WidgetAppearance.swatch(targetContext, if (style == WidgetAppearance.LOADING) WidgetAppearance.NORMAL else style).foreground)
                            if (palette == "mist" && mode == "light" && style == WidgetAppearance.WARNING) {
                                // A failed refresh must only replace the badge. A later theme
                                // change should still distinguish the retained low reading.
                                val value = root.findViewById<TextView>(R.id.widget_remaining)
                                val updated = root.findViewById<TextView>(R.id.widget_updated)
                                val previousColor = value.currentTextColor
                                val failure = RemoteViews(targetContext.packageName, R.layout.widget_dorm_electric)
                                failure.setTextViewText(R.id.widget_status, "同步失败")
                                WidgetAppearance.updateBadge(targetContext, failure, id, WidgetAppearance.ERROR)
                                failure.reapply(targetContext, root)
                                check(value.text.toString() == "18.20\u00a0度" && value.currentTextColor == previousColor)
                                check(updated.text.toString() == "数据 16:29 · 同步 16:32")
                                check(status.text.toString() == "同步失败")
                                val tinted = RemoteViews(targetContext.packageName, R.layout.widget_dorm_electric)
                                WidgetAppearance.recolor(targetContext, tinted, id)
                                tinted.reapply(targetContext, root)
                                check(value.currentTextColor == WidgetAppearance.swatch(targetContext, WidgetAppearance.WARNING).foreground)
                                check(status.currentTextColor == WidgetAppearance.swatch(targetContext, WidgetAppearance.ERROR).foreground)
                                val minWidth = (180 * density).toInt()
                                val minHeight = (110 * density).toInt()
                                root.measure(android.view.View.MeasureSpec.makeMeasureSpec(minWidth, android.view.View.MeasureSpec.EXACTLY),
                                    android.view.View.MeasureSpec.makeMeasureSpec(minHeight, android.view.View.MeasureSpec.EXACTLY))
                                root.layout(0, 0, minWidth, minHeight)
                                val button = root.findViewById<ImageView>(R.id.widget_refresh)
                                check(value.width > 0 && value.height > 0)
                                check(button.width >= (48 * density).toInt() && button.height >= (48 * density).toInt())
                                check(updated.bottom <= minHeight)
                                // A 2x system font on a minimum-size widget must leave
                                // the reading and manual refresh affordance visible.
                                val largeText = RemoteViews(targetContext.packageName, R.layout.widget_dorm_electric)
                                WidgetAppearance.setReading(targetContext, largeText, 1288.62)
                                WidgetAppearance.fitLayout(targetContext, largeText, null, fontScale = 2f)
                                largeText.reapply(targetContext, root)
                                root.measure(android.view.View.MeasureSpec.makeMeasureSpec(minWidth, android.view.View.MeasureSpec.EXACTLY),
                                    android.view.View.MeasureSpec.makeMeasureSpec(minHeight, android.view.View.MeasureSpec.EXACTLY))
                                root.layout(0, 0, minWidth, minHeight)
                                check(value.height >= 26 * density && value.layout.lineCount == 1)
                                check(value.layout.getLineEnd(0) == value.text.length)
                                check(updated.bottom <= minHeight && updated.layout.getEllipsisCount(0) == 0)
                                check(value.text.toString() == "1288.62\u00a0度")
                                check(bounds(value).bottom <= bounds(updated).top)
                                for (label in listOf(value, updated)) {
                                    check(label.layout.getLineWidth(0) <= label.width + 1)
                                    check(!Rect.intersects(bounds(label), bounds(button)))
                                }
                                // Launchers reuse the same view when a widget grows. A short
                                // reading must not keep the previous small text size.
                                val smallSize = value.textSize
                                val expanded = RemoteViews(targetContext.packageName, R.layout.widget_dorm_electric)
                                WidgetAppearance.setReading(targetContext, expanded, 81.54)
                                WidgetAppearance.fitLayout(targetContext, expanded, Bundle().apply {
                                    putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 320)
                                    putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 200)
                                })
                                expanded.reapply(targetContext, root)
                                root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                                    View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
                                root.layout(0, 0, width, height)
                                check(value.textSize > smallSize && value.text.toString() == "81.54\u00a0度")
                                check(updated.text.toString() == "数据 16:29 · 同步 16:32")
                            }
                            Appearance(mode = if (mode == "black") "dark" else mode, palette = palette, custom = custom, black = mode == "black").save(prefs)
                        }
                    }
                    WidgetAppearance.forgetStatus(targetContext, 99201)
                }
            } finally { original.save(prefs) }
            File(directory, "checks.json").writeText(JSONObject().put("status", "passed").put("renders", checks.length()).put("checks", checks).toString(2))
            finish(0, Bundle().apply { putString("result", "${checks.length()} native widget renders, tonal consistency, text contrast and theme-reapply checks passed") })
        } catch (error: Throwable) { finish(1, Bundle().apply { putString("error", error.toString()) }) }
}
