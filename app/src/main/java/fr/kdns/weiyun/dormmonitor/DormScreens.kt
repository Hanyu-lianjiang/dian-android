package fr.kdns.weiyun.dormmonitor

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.automirrored.outlined.ShowChart
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable private fun SyncButton(refreshing: Boolean, enabled: Boolean, label: String, refresh: () -> Unit) {
    IconButton(onClick = refresh, enabled = enabled && !refreshing) {
        if (refreshing) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
        else Icon(Icons.Outlined.Refresh, label, tint = MaterialTheme.colorScheme.primary)
    }
}

@Composable private fun SyncError(message: String, hasData: Boolean, enabled: Boolean, retry: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(shape = MaterialTheme.shapes.large, color = colors.errorContainer, contentColor = colors.onErrorContainer) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(message, style = MaterialTheme.typography.bodyMedium)
                Text(if (hasData) "显示上次数据，将自动重试" else "将自动重试", style = MaterialTheme.typography.bodySmall)
            }
            TextButton(onClick = retry, enabled = enabled, colors = ButtonDefaults.textButtonColors(contentColor = colors.onErrorContainer)) {
                Text("重试")
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun HomePage(vm: MonitorModel, list: LazyListState, bottomInset: Dp = 0.dp) {
    val p = LocalAppearance.current
    // Background revalidation uses the small header indicator, not the pull overlay.
    var pulled by remember { mutableStateOf(false) }
    LaunchedEffect(vm.homeRefreshing) { if (!vm.homeRefreshing) pulled = false }
    PullToRefreshBox(
        isRefreshing = pulled && vm.homeRefreshing,
        onRefresh = { if (!vm.busy && !vm.homeRefreshing) { pulled = true; vm.refresh() } },
        modifier = Modifier.fillMaxSize()
    ) {
        LazyColumn(modifier = Modifier.fillMaxSize(), state = list, verticalArrangement = Arrangement.spacedBy(if (p.compact) 12.dp else 20.dp), contentPadding = PaddingValues(bottom = 24.dp + bottomInset)) {
            item(key = "heading") {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        val sync = if (vm.homeSyncedAt == 0L) "" else " · 同步 ${syncTime(vm.homeSyncedAt)}"
                        val summary = if (vm.homeSyncedAt == 0L) {
                            if (vm.homeError.isEmpty()) "正在读取宿舍…" else "等待同步"
                        } else "已关注 ${vm.dorms.size} 间$sync"
                        PageHeading("我的宿舍", summary)
                    }
                    SyncButton(vm.homeRefreshing, !vm.busy, "刷新宿舍", vm::refresh)
                    IconButton(onClick = vm::choose, enabled = !vm.busy && vm.canImport) { Icon(Icons.Outlined.AddCircleOutline, "添加宿舍", tint = MaterialTheme.colorScheme.primary) }
                }
            }
            if (vm.homeError.isNotEmpty()) item(key = "sync-error") {
                SyncError(vm.homeError, vm.dorms.isNotEmpty(), !vm.homeRefreshing && !vm.busy, vm::refresh)
            }
            if (vm.dorms.isEmpty() && vm.homeSyncedAt > 0 && vm.homeError.isEmpty()) item(key = "empty") {
                AppCard(tonal = true) {
                    IconTile(Icons.Outlined.Cottage, 80)
                    Spacer(Modifier.height(8.dp))
                    Text("让电量，一目了然", style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onPrimaryContainer)
                    Text(if (vm.canImport) "选择校区、楼栋与房间，添加你的宿舍。" else "当前账号暂不能添加宿舍，请联系管理员。", color = MaterialTheme.colorScheme.onPrimaryContainer, style = MaterialTheme.typography.bodyMedium)
                    AppButton("添加宿舍", vm::choose, Modifier.fillMaxWidth(), enabled = !vm.busy && vm.canImport, primary = true, icon = Icons.Outlined.Add)
                }
            }
            items(vm.dorms, key = { "dorm:" + it.optString("id") }, contentType = { "dorm" }) { d ->
                AppCard(onClick = { if (!vm.busy) vm.detail(d) }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconTile(Icons.Outlined.Cottage, if (p.compact) 40 else 48)
                        Spacer(Modifier.width(14.dp))
                        Text(d.optString("title", "宿舍"), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                        StatusBadge(dormDisplayStatus(d))
                    }
                    if (dormLocation(d).isNotEmpty()) Text(dormLocation(d), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    EnergyValue(d)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Outlined.Timeline, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("24小时 ${decimal(d.optDouble("delta24h", Double.NaN))} 度", Modifier.padding(start = 6.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (p.miniTrend) TrendChart(vm.overviewPoints[d.optString("id")].orEmpty(), compact = true)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("数据 ${formatTime(d.optString("fetchedAt"))}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                        Icon(Icons.AutoMirrored.Outlined.ArrowForward, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }
    }
}

@Composable private fun EnergyValue(d: JSONObject) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("剩余电量", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
        Row(verticalAlignment = Alignment.Bottom) {
            val value = if (d.isNull("remaining")) "--" else decimal(d.optDouble("remaining"))
            val typography = MaterialTheme.typography.displayMedium
            BasicText(value, Modifier.weight(1f, fill = false), maxLines = 1,
                style = typography.copy(fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.primary),
                autoSize = TextAutoSize.StepBased(minFontSize = 16.sp, maxFontSize = typography.fontSize, stepSize = 1.sp))
            Text(" 度", Modifier.padding(bottom = 8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.titleMedium)
        }
    }
}

@Composable internal fun DetailPage(vm: MonitorModel, remove: () -> Unit) {
    val d = vm.selected
    if (d == null) { if (vm.detailError.isNotEmpty()) Text(vm.detailError, color = MaterialTheme.colorScheme.error); return }
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(20.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.LocationOn, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
            Text(dormLocation(d).ifBlank { "宿舍详情" }, Modifier.weight(1f).padding(horizontal = 8.dp),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            SyncButton(vm.detailRefreshing, !vm.busy, "刷新详情", vm::refresh)
        }
        if (vm.detailError.isNotEmpty()) {
            SyncError(vm.detailError, true, !vm.detailRefreshing && !vm.busy, vm::refresh)
        }
        AppCard(tonal = true) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) { IconTile(Icons.Outlined.ElectricBolt, 48); Spacer(Modifier.weight(1f)); StatusBadge(dormDisplayStatus(d)) }
            EnergyValue(d)
            Text("24小时变化 ${decimal(d.optDouble("delta24h", Double.NaN))} 度", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
        }
        AppCard {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Metric(Icons.Outlined.Speed, "电表总用电量", "${decimal(d.optDouble("meterTotal", Double.NaN))} 度", Modifier.weight(1f))
                Metric(Icons.Outlined.History, "历史采样", "${if (d.has("sampleCount")) d.optLong("sampleCount").toString() else "--"} 条", Modifier.weight(1f))
            }
            val synced = if (vm.detailSyncedAt == 0L) "--:--" else syncTime(vm.detailSyncedAt)
            Text("数据 ${formatTime(d.optString("fetchedAt"))} · 同步 $synced",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.AutoMirrored.Outlined.ShowChart, null, tint = MaterialTheme.colorScheme.primary)
                Text("电量趋势", Modifier.padding(start = 10.dp), style = MaterialTheme.typography.titleLarge)
            }
            TrendRangeSelector(vm.detailRange) { range -> vm.detail(d, range) }
            key(d.optString("id")) {
                TrendHistory(vm.detailRange, vm.detailPoints, vm.detailRefreshing)
            }
        }
        AppButton("移除宿舍", remove, Modifier.fillMaxWidth(), enabled = !vm.busy, icon = Icons.Outlined.RemoveCircleOutline)
        Spacer(Modifier.height(24.dp))
    }
}

@Composable private fun TrendHistory(range: TrendRange, points: List<TrendPoint>, refreshing: Boolean) {
    val density = LocalDensity.current
    var chartHeight by remember(density) { mutableIntStateOf(0) }
    AppCard {
        Text(range.caption, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (points.isEmpty() && refreshing) {
            // Keep the scroll position at the bottom while a new range is loading.
            val height = with(density) { chartHeight.toDp() }
            Box(Modifier.fillMaxWidth().heightIn(min = height), contentAlignment = Alignment.Center) {
                Text("正在加载趋势…", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            Box(Modifier.onSizeChanged { chartHeight = it.height }) {
                key(range) { TrendChart(points) }
            }
        }
    }
}

@Composable internal fun TrendRangeSelector(selected: TrendRange, onSelect: (TrendRange) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val style = MaterialTheme.typography.labelLarge
    val measurer = rememberTextMeasurer()
    val labelWidth = remember(measurer, style) {
        val bold = style.copy(fontWeight = FontWeight.SemiBold)
        TrendRange.entries.maxOf { measurer.measure(it.label, style = bold).size.width }
    }
    val minWidth = with(LocalDensity.current) { maxOf(48.dp.roundToPx(), labelWidth + 12.dp.roundToPx()) }
    BoxWithConstraints(Modifier.fillMaxWidth().background(colors.surfaceContainer, RoundedCornerShape(18.dp))) {
        // Use two equal rows when larger system text cannot fit across the screen.
        val columns = if (constraints.maxWidth / 4 >= minWidth) 4 else 2
        Column(Modifier.selectableGroup()) {
            TrendRange.entries.chunked(columns).forEach { ranges ->
                Row(Modifier.fillMaxWidth()) {
                    ranges.forEach { range ->
                        val active = selected == range
                        Box(
                            Modifier.weight(1f)
                                .clip(RoundedCornerShape(16.dp))
                                .selectable(selected = active, role = Role.Tab, onClick = { onSelect(range) })
                                .padding(4.dp)
                                .background(if (active) colors.primary else Color.Transparent, RoundedCornerShape(14.dp))
                                .heightIn(min = 40.dp)
                                .padding(horizontal = 2.dp, vertical = 4.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(range.label, style = style, maxLines = 1,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                color = if (active) colors.onPrimary else colors.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}

@Composable private fun Metric(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, value: String, modifier: Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(icon, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.primary)
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium)
    }
}

@Composable internal fun StatusBadge(value: String) {
    val colors = MaterialTheme.colorScheme
    val warning = if (LocalDormDark.current) Color(0xFFEDC070) else Color(0xFF805312)
    val (text, color) = when (value) {
        "ok" -> "正常" to colors.primary
        "low" -> "电量偏低" to warning
        "stale" -> "数据过期" to warning
        "needs_rebind" -> "学校授权失效" to colors.error
        "not_configured" -> "未配置" to warning
        "starting" -> "查询中" to colors.secondary
        else -> "状态未知" to warning
    }
    Surface(shape = CircleShape, color = color.copy(alpha = .10f)) {
        Text(text, Modifier.padding(horizontal = 10.dp, vertical = 6.dp), color = color, style = MaterialTheme.typography.labelMedium)
    }
}
private val shanghai = ZoneId.of("Asia/Shanghai")
private val dataFormat = DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(shanghai)
private val syncFormat = DateTimeFormatter.ofPattern("HH:mm").withZone(shanghai)
private fun syncTime(ms: Long) = syncFormat.format(Instant.ofEpochMilli(ms))
internal fun formatTime(value: String) = try { dataFormat.format(Instant.parse(value)) } catch (_: Exception) { "--" }
