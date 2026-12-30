package fr.kdns.weiyun.dormmonitor

import android.graphics.Paint
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.abs
import kotlin.math.max

@Composable fun TrendChart(points: List<TrendPoint>, compact: Boolean = false) {
    val data = remember(points) { normalizedTrendPoints(points) }
    if (data.isEmpty()) { Text("暂无历史采样", color = MaterialTheme.colorScheme.onSurfaceVariant); return }
    var cursor by remember { mutableStateOf<Long?>(null) }
    val selected = trendCursorIndex(data, cursor)
    fun select(index: Int) {
        cursor = data.getOrNull(index)?.timestamp?.takeUnless { index == data.lastIndex }
    }
    val line = MaterialTheme.colorScheme.primary
    val grid = MaterialTheme.colorScheme.outlineVariant
    val label = MaterialTheme.colorScheme.onSurfaceVariant
    val firstTime = data.first().timestamp
    val lastTime = data.last().timestamp
    val timeSpan = (lastTime - firstTime).coerceAtLeast(1L)
    val bounds = remember(data) {
        val minimum = data.minOf { it.remaining }; val maximum = data.maxOf { it.remaining }
        val padding = max((maximum - minimum) * .12, .04)
        (if (minimum >= 0) (minimum - padding).coerceAtLeast(0.0) else minimum - padding) to (maximum + padding)
    }
    val low = bounds.first; val high = bounds.second
    val format = remember(firstTime, lastTime) { DateTimeFormatter.ofPattern(if (lastTime - firstTime >= 86400000L) "MM-dd HH:mm" else "HH:mm:ss").withZone(ZoneId.of("Asia/Shanghai")) }
    val valueFormat = remember { DateTimeFormatter.ofPattern("MM-dd HH:mm:ss").withZone(ZoneId.of("Asia/Shanghai")) }
    val sampleCount = remember(data) { if (compact) 0 else data.sumOf { it.samples } }
    val density = LocalDensity.current
    val paint = remember(density, label) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = label.toArgb()
            textSize = with(density) { 11.sp.toPx() }
        }
    }
    val gridLabels = remember(low, high, compact) {
        if (compact) emptyList() else (0..4).map { decimal(low + (high - low) * it / 4) }
    }
    val left = remember(gridLabels, paint, density) {
        with(density) { if (compact) 4.dp.toPx() else gridLabels.maxOf { paint.measureText(it) } + 10.dp.toPx() }
    }
    val active = data[selected]
    val reading = if (compact) "" else "${valueFormat.format(Instant.ofEpochMilli(active.timestamp))} · ${decimal(active.remaining)} 度"
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (!compact) Text("剩余电量（度）", style = MaterialTheme.typography.labelMedium, color = label)
        val interaction = if (compact) Modifier else Modifier.semantics {
            contentDescription = "电量趋势，$reading"
            customActions = buildList {
                if (selected > 0) add(CustomAccessibilityAction("上一个采样点") { select(selected - 1); true })
                if (selected < data.lastIndex) add(CustomAccessibilityAction("下一个采样点") { select(selected + 1); true })
            }
        }.pointerInput(data, left) {
            detectTapGestures { position ->
                val width = (size.width - left - 12.dp.toPx()).coerceAtLeast(1f)
                val target = firstTime + (((position.x - left) / width).coerceIn(0f, 1f) * timeSpan).toLong()
                select(data.indices.minByOrNull { abs(data[it].timestamp - target) } ?: 0)
            }
        }
        Box(Modifier.fillMaxWidth().height(if (compact) 76.dp else 210.dp).then(interaction).drawWithCache {
            val right = size.width - if (compact) 4.dp.toPx() else 12.dp.toPx()
            val top = 10.dp.toPx(); val bottom = size.height - if (compact) 8.dp.toPx() else 32.dp.toPx()
            val plotWidth = (right - left).coerceAtLeast(1f)
            fun x(point: TrendPoint) = if (data.size == 1) left + plotWidth / 2 else left + ((point.timestamp - firstTime).toDouble() / timeSpan * plotWidth).toFloat()
            fun y(value: Double) = bottom - ((value - low) / (high - low) * (bottom - top)).toFloat()
            val vertices = data.map { Offset(x(it), y(it.remaining)) }
            val path = Path().apply {
                moveTo(vertices.first().x, vertices.first().y)
                for (index in 1 until vertices.size) lineTo(vertices[index].x, vertices[index].y)
            }
            val stroke = Stroke(width = (if (compact) 1.25.dp else 1.5.dp).toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
            val gridLines = (0..4).map { index -> y(low + (high - low) * index / 4) to gridLabels.getOrNull(index) }
            val labels = buildList {
                if (!compact) {
                    fun time(index: Int) = format.format(Instant.ofEpochMilli(data[index].timestamp))
                    if (data.size == 1) add(Triple(vertices.first().x, time(0), Paint.Align.CENTER))
                    else {
                        val start = time(0)
                        val end = time(data.lastIndex)
                        val space = 8.dp.toPx()
                        val startRight = left + paint.measureText(start) + space
                        val endLeft = right - paint.measureText(end) - space
                        if (startRight <= endLeft) {
                            add(Triple(left, start, Paint.Align.LEFT))
                            val mid = data.lastIndex / 2
                            val cx = vertices[mid].x
                            val halfWidth = paint.measureText(time(mid)) / 2
                            if (cx - halfWidth >= startRight && cx + halfWidth <= endLeft) {
                                add(Triple(cx, time(mid), Paint.Align.CENTER))
                            }
                        }
                        add(Triple(right, end, Paint.Align.RIGHT))
                    }
                }
            }
            onDrawBehind {
                gridLines.forEach { (py, text) ->
                    drawLine(grid.copy(alpha = .45f), Offset(left, py), Offset(right, py), .5.dp.toPx())
                    if (text != null) {
                        paint.textAlign = Paint.Align.RIGHT
                        drawContext.canvas.nativeCanvas.drawText(text, left - 8.dp.toPx(), py + 3.dp.toPx(), paint)
                    }
                }
                if (data.size > 1) drawPath(path, line, style = stroke)
                if (!compact) {
                    if (plotWidth / data.size > 5.dp.toPx()) vertices.forEach { drawCircle(line, 1.dp.toPx(), it) }
                    labels.forEach { (px, text, align) -> paint.textAlign = align; drawContext.canvas.nativeCanvas.drawText(text, px, size.height - 8.dp.toPx(), paint) }
                }
                val marker = vertices[selected]
                if (!compact) drawLine(line.copy(alpha = .22f), Offset(marker.x, top), Offset(marker.x, bottom), .75.dp.toPx())
                drawCircle(line, if (compact) 2.5.dp.toPx() else 3.5.dp.toPx(), marker)
            }
        })
        if (!compact) {
            Text(reading, style = MaterialTheme.typography.bodyMedium)
            Text("$sampleCount 条采样 · ${data.size} 个绘图点", style = MaterialTheme.typography.bodySmall, color = label)
        }
    }
}
