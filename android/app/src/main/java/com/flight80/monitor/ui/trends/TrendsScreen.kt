package com.flight80.monitor.ui.trends

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.ShowChart
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.flight80.monitor.alerts.VitalMetric
import com.flight80.monitor.data.local.HistoryTimeRangePreset
import com.flight80.monitor.data.local.VitalsMetricSummary
import com.flight80.monitor.data.local.VitalsSampleRecord
import com.flight80.monitor.data.local.VitalsStatisticsCalculator
import com.flight80.monitor.ui.camera.CameraUiState
import com.flight80.monitor.ui.theme.Flight80Colors
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.max
import kotlin.math.min

@Composable
fun TrendsScreen(
    uiState: CameraUiState,
    onSelectPreset: (HistoryTimeRangePreset) -> Unit,
    onSetCustomRange: (Long, Long) -> Unit,
    onRefreshHistory: () -> Unit,
    onUpdateRetentionDays: (Int) -> Unit,
    onPruneOldNow: () -> Unit,
    onClearHistoryNow: () -> Unit,
) {
    val stats = uiState.historyStats
    val tzLabel = remember {
        val tz = TimeZone.getDefault()
        "${tz.id} (${tz.getDisplayName(false, TimeZone.SHORT, Locale.getDefault())})"
    }
    val rangeDateFmt = remember { SimpleDateFormat("MMM d HH:mm", Locale.getDefault()) }
    var customStartHoursAgo by rememberSaveable { mutableIntStateOf(6) }
    var customEndHoursAgo by rememberSaveable { mutableIntStateOf(0) }
    var confirmClear by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // 1. Time Window & Timezone Card
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(containerColor = Flight80Colors.Surface),
            border = BorderStroke(1.dp, Flight80Colors.Border),
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(Icons.Outlined.ShowChart, contentDescription = null, tint = Flight80Colors.Primary)
                        Text(
                            text = "SpO2 & Pulse Trends",
                            style = MaterialTheme.typography.titleMedium,
                            color = Flight80Colors.TextPrimary,
                        )
                    }
                    IconButton(onClick = onRefreshHistory) {
                        Icon(Icons.Outlined.Refresh, contentDescription = "Refresh trends", tint = Flight80Colors.Primary)
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    HistoryTimeRangePreset.entries.forEach { preset ->
                        val selected = uiState.selectedHistoryPreset == preset
                        Surface(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { onSelectPreset(preset) },
                            shape = RoundedCornerShape(8.dp),
                            color = if (selected) {
                                Flight80Colors.Primary.copy(alpha = 0.16f)
                            } else {
                                Flight80Colors.SurfaceElevated
                            },
                            border = BorderStroke(
                                1.dp,
                                if (selected) Flight80Colors.Primary else Flight80Colors.Border,
                            ),
                        ) {
                            Text(
                                text = preset.label,
                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                                color = if (selected) Flight80Colors.Primary else Flight80Colors.TextPrimary,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                            )
                        }
                    }
                }

                if (uiState.selectedHistoryPreset == HistoryTimeRangePreset.CUSTOM) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(10.dp),
                        color = Flight80Colors.SurfaceElevated,
                        border = BorderStroke(1.dp, Flight80Colors.Border),
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = "Custom Relative Window (hours before now)",
                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                                color = Flight80Colors.TextPrimary,
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                HourStepper(
                                    label = "Start",
                                    hoursAgo = customStartHoursAgo,
                                    onDecrease = {
                                        customStartHoursAgo = (customStartHoursAgo - 1).coerceAtLeast(customEndHoursAgo + 1)
                                    },
                                    onIncrease = {
                                        customStartHoursAgo = (customStartHoursAgo + 1).coerceAtMost(24 * 30)
                                    },
                                )
                                HourStepper(
                                    label = "End",
                                    hoursAgo = customEndHoursAgo,
                                    onDecrease = {
                                        customEndHoursAgo = (customEndHoursAgo - 1).coerceAtLeast(0)
                                    },
                                    onIncrease = {
                                        customEndHoursAgo = (customEndHoursAgo + 1).coerceAtMost(customStartHoursAgo - 1)
                                    },
                                )
                                OutlinedButton(
                                    onClick = {
                                        val now = System.currentTimeMillis()
                                        val start = now - customStartHoursAgo * 3_600_000L
                                        val end = now - customEndHoursAgo * 3_600_000L
                                        onSetCustomRange(start, end)
                                    },
                                ) {
                                    Text("Apply")
                                }
                            }
                        }
                    }
                }

                Text(
                    text = if (stats != null) {
                        "Range: ${rangeDateFmt.format(Date(stats.rangeStartMs))} – ${rangeDateFmt.format(Date(stats.rangeEndMs))} • $tzLabel"
                    } else {
                        "Timezone: $tzLabel"
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = Flight80Colors.TextMuted,
                )
                Text(
                    text = "Local database samples: ${uiState.totalStoredSamplesCount} total (${stats?.totalStoredSamplesInWindow ?: 0} in window). Missing/invalid frames are omitted rather than zero-filled.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Flight80Colors.TextMuted,
                )
            }
        }

        // 2. Summary Statistics (SpO2 & Pulse)
        if (stats != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                MetricSummaryCard(
                    summary = stats.spo2Summary,
                    unit = "%",
                    accentColor = Flight80Colors.Connected,
                    thresholdHint = uiState.immediateThresholds.spo2WarningBelow?.let { "< $it%" }
                        ?: uiState.sustainedRules.spo2Rule.takeIf { it.enabled }?.thresholdValue?.let { "< $it%" },
                    modifier = Modifier.weight(1f),
                )
                MetricSummaryCard(
                    summary = stats.pulseSummary,
                    unit = "bpm",
                    accentColor = Flight80Colors.Primary,
                    thresholdHint = buildString {
                        uiState.immediateThresholds.pulseLowBelow?.let { append("<$it ") }
                        uiState.immediateThresholds.pulseHighAbove?.let { append(">$it") }
                    }.trim().ifBlank { null },
                    modifier = Modifier.weight(1f),
                )
            }
        }

        // 3. SpO2 Time-Series Graph
        val spo2Threshold = uiState.immediateThresholds.spo2WarningBelow
            ?: uiState.immediateThresholds.spo2HighPriorityBelow
            ?: uiState.sustainedRules.spo2Rule.takeIf { it.enabled }?.thresholdValue
        VitalsChartCard(
            title = "SpO2 Trend (%)",
            unit = "%",
            metric = VitalMetric.SPO2,
            samples = stats?.samples ?: emptyList(),
            rangeStartMs = stats?.rangeStartMs ?: (System.currentTimeMillis() - 3_600_000L),
            rangeEndMs = stats?.rangeEndMs ?: System.currentTimeMillis(),
            lineColor = Flight80Colors.Connected,
            fixedYMin = 70,
            fixedYMax = 100,
            thresholdLow = spo2Threshold,
            thresholdHigh = null,
            valueExtractor = { it.validSpo2 },
        )

        // 4. Pulse Rate Time-Series Graph
        VitalsChartCard(
            title = "Pulse Rate Trend (bpm)",
            unit = "bpm",
            metric = VitalMetric.PULSE,
            samples = stats?.samples ?: emptyList(),
            rangeStartMs = stats?.rangeStartMs ?: (System.currentTimeMillis() - 3_600_000L),
            rangeEndMs = stats?.rangeEndMs ?: System.currentTimeMillis(),
            lineColor = Flight80Colors.Primary,
            fixedYMin = 40,
            fixedYMax = 210,
            thresholdLow = uiState.immediateThresholds.pulseLowBelow,
            thresholdHigh = uiState.immediateThresholds.pulseHighAbove,
            valueExtractor = { it.validPulse },
        )

        // 5. History Retention & Cleanup Controls
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(containerColor = Flight80Colors.Surface),
            border = BorderStroke(1.dp, Flight80Colors.Border),
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "History Retention & Storage",
                    style = MaterialTheme.typography.titleMedium,
                    color = Flight80Colors.TextPrimary,
                )
                Text(
                    text = "Disabling SpO2 or Pulse monitoring pauses new recordings without deleting saved trend history. Only validated numeric values are kept.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Flight80Colors.TextMuted,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    listOf(3, 7, 14, 30, 90).forEach { days ->
                        val selected = uiState.historyRetentionDays == days
                        Surface(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { onUpdateRetentionDays(days) },
                            shape = RoundedCornerShape(8.dp),
                            color = if (selected) Flight80Colors.Primary.copy(alpha = 0.16f) else Flight80Colors.SurfaceElevated,
                            border = BorderStroke(1.dp, if (selected) Flight80Colors.Primary else Flight80Colors.Border),
                        ) {
                            Box(
                                modifier = Modifier.padding(vertical = 8.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = "${days}d",
                                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = if (selected) Flight80Colors.Primary else Flight80Colors.TextPrimary,
                                )
                            }
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedButton(
                        onClick = onPruneOldNow,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Prune Expired")
                    }
                    OutlinedButton(
                        onClick = {
                            if (confirmClear) {
                                onClearHistoryNow()
                                confirmClear = false
                            } else {
                                confirmClear = true
                            }
                        },
                        border = BorderStroke(1.dp, Flight80Colors.Error),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Flight80Colors.Error),
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Outlined.DeleteOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(if (confirmClear) "Tap Again to Confirm" else "Clear All")
                    }
                }
            }
        }

        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            color = Flight80Colors.SurfaceElevated,
            border = BorderStroke(1.dp, Flight80Colors.Border),
        ) {
            Row(
                modifier = Modifier.padding(12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Icon(Icons.Outlined.Info, contentDescription = null, tint = Flight80Colors.Primary, modifier = Modifier.size(18.dp))
                Text(
                    text = "Gaps in the timeline reflect periods when the camera was disconnected, OCR was unreadable/stale, or measurement was disabled. Values are never estimated or zeroed across gaps.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Flight80Colors.TextMuted,
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))
    }
}

@Composable
private fun HourStepper(
    label: String,
    hoursAgo: Int,
    onDecrease: () -> Unit,
    onIncrease: () -> Unit,
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(text = "$label (${hoursAgo}h ago)", style = MaterialTheme.typography.labelMedium, color = Flight80Colors.TextMuted)
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = onDecrease) { Text("-") }
            OutlinedButton(onClick = onIncrease) { Text("+") }
        }
    }
}

@Composable
private fun MetricSummaryCard(
    summary: VitalsMetricSummary,
    unit: String,
    accentColor: Color,
    thresholdHint: String?,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = Flight80Colors.Surface),
        border = BorderStroke(1.dp, Flight80Colors.Border),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = "${summary.metric.label} Summary",
                style = MaterialTheme.typography.titleSmall,
                color = accentColor,
            )
            StatLine("Average", summary.average?.let { String.format(Locale.US, "%.1f %s", it, unit) } ?: "--")
            StatLine(
                "Min / Max",
                if (summary.min != null && summary.max != null) "${summary.min}–${summary.max} $unit" else "--",
            )
            StatLine("Valid Samples", summary.validSampleCount.toString())
            StatLine("Data Coverage", String.format(Locale.US, "%.1f%%", summary.coveragePercent))
            HorizontalDivider(color = Flight80Colors.Border.copy(alpha = 0.7f))
            val timeOutText = when {
                thresholdHint == null && summary.secondsBelowThreshold == null && summary.secondsAboveThreshold == null ->
                    "Threshold not set"
                else -> {
                    val totalOutSec = (summary.secondsBelowThreshold ?: 0L) + (summary.secondsAboveThreshold ?: 0L)
                    formatDurationCompact(totalOutSec) + (thresholdHint?.let { " ($it)" } ?: "")
                }
            }
            StatLine("Out of Limit", timeOutText)
        }
    }
}

@Composable
private fun StatLine(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(text = label, style = MaterialTheme.typography.labelMedium, color = Flight80Colors.TextMuted)
        Text(
            text = value,
            style = MaterialTheme.typography.labelMedium.copy(
                fontWeight = FontWeight.SemiBold,
                fontFamily = FontFamily.Monospace,
            ),
            color = Flight80Colors.TextPrimary,
        )
    }
}

@Composable
private fun VitalsChartCard(
    title: String,
    unit: String,
    metric: VitalMetric,
    samples: List<VitalsSampleRecord>,
    rangeStartMs: Long,
    rangeEndMs: Long,
    lineColor: Color,
    fixedYMin: Int,
    fixedYMax: Int,
    thresholdLow: Int?,
    thresholdHigh: Int?,
    valueExtractor: (VitalsSampleRecord) -> Int?,
) {
    val timedPoints = remember(samples, metric) {
        samples.mapNotNull { sample ->
            valueExtractor(sample)?.let { v -> sample.timestampEpochMs to v }
        }.sortedBy { it.first }
    }
    val axisTimeFmt = remember(rangeEndMs - rangeStartMs) {
        val pattern = if ((rangeEndMs - rangeStartMs) > 24L * 3_600_000L) "MM/dd HH:mm" else "HH:mm"
        SimpleDateFormat(pattern, Locale.getDefault())
    }

    val minData = timedPoints.minOfOrNull { it.second }
    val maxData = timedPoints.maxOfOrNull { it.second }
    val yMin = min(fixedYMin, (minData ?: fixedYMin) - 5).coerceAtLeast(0)
    val yMax = max(fixedYMax, (maxData ?: fixedYMax) + 5)

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = Flight80Colors.Surface),
        border = BorderStroke(1.dp, Flight80Colors.Border),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(text = title, style = MaterialTheme.typography.titleMedium, color = Flight80Colors.TextPrimary)
                Text(
                    text = "${timedPoints.size} valid pts",
                    style = MaterialTheme.typography.labelMedium,
                    color = Flight80Colors.TextMuted,
                )
            }

            if (timedPoints.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(140.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Flight80Colors.SurfaceElevated),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "No validated ${metric.label} readings recorded in this time window.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Flight80Colors.TextMuted,
                    )
                }
            } else {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(168.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Column(
                        modifier = Modifier.fillMaxHeight(),
                        verticalArrangement = Arrangement.SpaceBetween,
                        horizontalAlignment = Alignment.End,
                    ) {
                        Text("$yMax", style = MaterialTheme.typography.labelMedium, color = Flight80Colors.TextMuted)
                        Text("${(yMin + yMax) / 2}", style = MaterialTheme.typography.labelMedium, color = Flight80Colors.TextMuted)
                        Text("$yMin", style = MaterialTheme.typography.labelMedium, color = Flight80Colors.TextMuted)
                    }

                    Canvas(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(10.dp))
                            .background(Flight80Colors.SurfaceElevated),
                    ) {
                        val spanMs = (rangeEndMs - rangeStartMs).coerceAtLeast(1L).toFloat()
                        val ySpan = (yMax - yMin).coerceAtLeast(1).toFloat()

                        fun xFor(ts: Long): Float =
                            (((ts - rangeStartMs).toFloat() / spanMs) * size.width).coerceIn(0f, size.width)

                        fun yFor(value: Int): Float =
                            (size.height - ((value - yMin).toFloat() / ySpan) * size.height)
                                .coerceIn(4f, size.height - 4f)

                        // Horizontal reference grid lines
                        listOf(0.25f, 0.5f, 0.75f).forEach { frac ->
                            val yLine = size.height * frac
                            drawLine(
                                color = Color(0xFF283548),
                                start = Offset(0f, yLine),
                                end = Offset(size.width, yLine),
                                strokeWidth = 1.dp.toPx(),
                            )
                        }

                        // Threshold dashed reference lines
                        val dash = PathEffect.dashPathEffect(floatArrayOf(10f, 8f))
                        thresholdLow?.let { th ->
                            val yTh = yFor(th)
                            drawLine(
                                color = Flight80Colors.Error.copy(alpha = 0.75f),
                                start = Offset(0f, yTh),
                                end = Offset(size.width, yTh),
                                strokeWidth = 1.5.dp.toPx(),
                                pathEffect = dash,
                            )
                        }
                        thresholdHigh?.let { th ->
                            val yTh = yFor(th)
                            drawLine(
                                color = Flight80Colors.Connecting.copy(alpha = 0.75f),
                                start = Offset(0f, yTh),
                                end = Offset(size.width, yTh),
                                strokeWidth = 1.5.dp.toPx(),
                                pathEffect = dash,
                            )
                        }

                        val gapBreakMs = VitalsStatisticsCalculator.DEFAULT_MAX_CONTINUITY_GAP_MS
                        // Highlight missing intervals explicitly (shaded bands)
                        val firstTs = timedPoints.first().first
                        if (firstTs - rangeStartMs > gapBreakMs) {
                            drawRect(
                                color = Color(0xFF334155).copy(alpha = 0.25f),
                                topLeft = Offset(0f, 0f),
                                size = Size(xFor(firstTs), size.height),
                            )
                        }
                        for (i in 0 until timedPoints.size - 1) {
                            val t0 = timedPoints[i].first
                            val t1 = timedPoints[i + 1].first
                            if (t1 - t0 > gapBreakMs) {
                                val gx0 = xFor(t0)
                                val gx1 = xFor(t1)
                                drawRect(
                                    color = Color(0xFF334155).copy(alpha = 0.28f),
                                    topLeft = Offset(gx0, 0f),
                                    size = Size((gx1 - gx0).coerceAtLeast(1f), size.height),
                                )
                            }
                        }

                        // Plot segmented paths breaking across gaps > gapBreakMs (NEVER interpolate gaps)
                        var currentPath: Path? = null
                        var prevTs = -1L
                        for ((ts, value) in timedPoints) {
                            val px = xFor(ts)
                            val py = yFor(value)
                            val continuous = prevTs >= 0L && (ts - prevTs) <= gapBreakMs
                            if (!continuous) {
                                currentPath?.let { path ->
                                    drawPath(
                                        path = path,
                                        color = lineColor,
                                        style = Stroke(
                                            width = 2.5.dp.toPx(),
                                            cap = StrokeCap.Round,
                                            join = StrokeJoin.Round,
                                        ),
                                    )
                                }
                                currentPath = Path().apply { moveTo(px, py) }
                            } else {
                                currentPath?.lineTo(px, py)
                            }
                            prevTs = ts
                        }
                        currentPath?.let { path ->
                            drawPath(
                                path = path,
                                color = lineColor,
                                style = Stroke(
                                    width = 2.5.dp.toPx(),
                                    cap = StrokeCap.Round,
                                    join = StrokeJoin.Round,
                                ),
                            )
                        }

                        // Draw sample dots for sparse points or small windows
                        if (timedPoints.size <= 180) {
                            for ((ts, value) in timedPoints) {
                                drawCircle(
                                    color = lineColor,
                                    radius = 2.6.dp.toPx(),
                                    center = Offset(xFor(ts), yFor(value)),
                                )
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth().padding(start = 28.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(axisTimeFmt.format(Date(rangeStartMs)), style = MaterialTheme.typography.labelMedium, color = Flight80Colors.TextMuted)
                    Text(axisTimeFmt.format(Date((rangeStartMs + rangeEndMs) / 2)), style = MaterialTheme.typography.labelMedium, color = Flight80Colors.TextMuted)
                    Text(axisTimeFmt.format(Date(rangeEndMs)), style = MaterialTheme.typography.labelMedium, color = Flight80Colors.TextMuted)
                }

                val limitNote = listOfNotNull(
                    thresholdLow?.let { "Low limit line: $it $unit" },
                    thresholdHigh?.let { "High limit line: $it $unit" },
                ).joinToString(" • ")
                if (limitNote.isNotEmpty()) {
                    Text(text = limitNote, style = MaterialTheme.typography.labelMedium, color = Flight80Colors.TextMuted)
                }
            }
        }
    }
}

private fun formatDurationCompact(seconds: Long): String {
    if (seconds < 60L) return "${seconds}s"
    val mins = seconds / 60L
    val remSec = seconds % 60L
    return if (mins < 60L) "${mins}m ${remSec}s" else "${mins / 60L}h ${mins % 60L}m"
}
