package com.persona.android.ui.components

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.persona.android.model.ParsedWidget
import com.persona.android.ui.theme.LocalLumina
import kotlinx.serialization.json.*
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val WIDGET_PALETTE = listOf(
    Color(0xFF6EE7FF),
    Color(0xFFC084FC),
    Color(0xFFFFB86B),
    Color(0xFF34D399),
    Color(0xFFF472B6),
    Color(0xFFFDE047)
)

private val prettyJson = Json { prettyPrint = true }

/**
 * Native Compose renderer for Persona's inline ```widget blocks (all 8 WebUI types):
 * stats (with sparklines), line, bar, donut, timeline, table (sortable), entities (interactive switches),
 * confirm (Approve/Cancel), plus a `{ }` raw JSON spec inspector toggle and streaming shimmer card.
 */
@Composable
fun InlineWidgetCard(
    widget: ParsedWidget,
    onActionMessage: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val lu = LocalLumina.current

    if (widget.type == MessageParser.LOADING_WIDGET_TYPE) {
        LoadingWidgetCard(title = widget.title, modifier = modifier)
        return
    }

    val widgetId = remember(widget.raw) { resolveWidgetId(widget.raw) }
    var showRawSpec by remember(widgetId) { mutableStateOf(false) }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = lu.card,
        border = BorderStroke(1.dp, lu.borderStrong)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = widget.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = lu.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (widget.source.isNotBlank()) {
                    Text(
                        text = widget.source,
                        style = MaterialTheme.typography.labelMedium,
                        color = lu.muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = if (showRawSpec) lu.accent.copy(alpha = 0.22f) else Color(0x12FFFFFF),
                    border = BorderStroke(1.dp, if (showRawSpec) lu.accent.copy(alpha = 0.6f) else lu.border),
                    modifier = Modifier.clickable { showRawSpec = !showRawSpec }
                ) {
                    Text(
                        text = "{ }",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.5.sp,
                        color = if (showRawSpec) lu.accent else lu.muted,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }
            Spacer(Modifier.height(10.dp))

            when (widget.type.lowercase(Locale.US)) {
                "stats" -> StatsWidgetBody(widget.raw)
                "bar" -> BarWidgetBody(widget.raw)
                "donut" -> DonutWidgetBody(widget.raw)
                "line" -> LineWidgetBody(widget.raw)
                "timeline" -> TimelineWidgetBody(widget.raw)
                "table" -> TableWidgetBody(widget.raw)
                "entities" -> EntitiesWidgetBody(widgetId, widget.raw, onActionMessage)
                "confirm" -> ConfirmWidgetBody(widgetId, widget.raw, onActionMessage)
                else -> {
                    Text(
                        text = formatRawSpec(widget.raw),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        color = lu.soft,
                        modifier = Modifier.horizontalScroll(rememberScrollState())
                    )
                }
            }

            if (showRawSpec) {
                Spacer(Modifier.height(10.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0x9906060B))
                        .border(1.dp, lu.border, RoundedCornerShape(8.dp))
                        .horizontalScroll(rememberScrollState())
                        .padding(10.dp)
                ) {
                    Text(
                        text = formatRawSpec(widget.raw),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        lineHeight = 15.5.sp,
                        color = lu.soft
                    )
                }
            }
        }
    }
}

@Composable
private fun LoadingWidgetCard(
    title: String,
    modifier: Modifier = Modifier
) {
    val lu = LocalLumina.current
    val transition = rememberInfiniteTransition(label = "widgetShimmer")
    val pulse by transition.animateFloat(
        initialValue = 0.25f,
        targetValue = 0.65f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 850),
            repeatMode = RepeatMode.Reverse
        ),
        label = "shimmerAlpha"
    )

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = lu.card,
        border = BorderStroke(1.dp, lu.accentCyan.copy(alpha = 0.32f))
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                CircularProgressIndicator(
                    strokeWidth = 1.8.dp,
                    color = lu.accentCyan,
                    modifier = Modifier.size(14.dp)
                )
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = lu.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth(0.75f)
                    .height(12.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color.White.copy(alpha = pulse * 0.14f))
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(42.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color.White.copy(alpha = pulse * 0.10f))
            )
        }
    }
}

@Composable
private fun StatsWidgetBody(raw: JsonObject) {
    val lu = LocalLumina.current
    val items = (raw["items"] as? JsonArray)?.take(8) ?: return
    if (items.isEmpty()) return
    val rows = items.chunked(2)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        rows.forEach { rowItems ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                rowItems.forEach { el ->
                    val obj = el as? JsonObject ?: return@forEach
                    val label = obj["label"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val value = obj["value"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val unit = obj["unit"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val sub = obj["sub"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val tone = obj["tone"]?.jsonPrimitive?.contentOrNull
                    val sparkColor = parseHexColor(obj["color"]?.jsonPrimitive?.contentOrNull, WIDGET_PALETTE[0])
                    val spark = (obj["spark"] as? JsonArray)
                        ?.take(500)
                        ?.mapNotNull { (it as? JsonPrimitive)?.doubleOrNull?.takeIf(Double::isFinite) }
                        ?.takeIf { it.size > 1 }
                    val toneColor = when (tone) {
                        "ok" -> lu.success
                        "warn" -> lu.warn
                        "bad" -> lu.danger
                        "cool" -> lu.accentCyan
                        "warm" -> lu.accentWarm
                        else -> lu.text
                    }
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(lu.elevated)
                            .border(1.dp, lu.border, RoundedCornerShape(10.dp))
                            .padding(10.dp)
                    ) {
                        Text(label, fontSize = 11.sp, color = lu.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Spacer(Modifier.height(4.dp))
                        Row(verticalAlignment = Alignment.Bottom) {
                            Text(value, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = toneColor, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (unit.isNotBlank()) {
                                Spacer(Modifier.width(3.dp))
                                Text(unit, fontSize = 12.sp, color = lu.muted, modifier = Modifier.padding(bottom = 2.dp))
                            }
                        }
                        if (sub.isNotBlank()) {
                            Spacer(Modifier.height(2.dp))
                            Text(sub, fontSize = 11.sp, color = lu.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (spark != null) {
                            Spacer(Modifier.height(6.dp))
                            SparklineCanvas(data = spark, color = sparkColor)
                        }
                    }
                }
                if (rowItems.size == 1) {
                    Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun SparklineCanvas(data: List<Double>, color: Color) {
    if (data.size < 2) return
    val min = data.minOrNull() ?: 0.0
    val max = data.maxOrNull() ?: 1.0
    val span = (max - min).takeIf { it > 1e-9 } ?: 1.0
    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(24.dp)
    ) {
        val padY = 2.dp.toPx()
        val usableH = (size.height - padY * 2f).coerceAtLeast(1f)
        val stepX = size.width / (data.size - 1).coerceAtLeast(1)
        val path = Path()
        data.forEachIndexed { idx, v ->
            val x = idx * stepX
            val norm = ((v - min) / span).toFloat().coerceIn(0f, 1f)
            val y = size.height - padY - norm * usableH
            if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(
            path = path,
            color = color,
            style = Stroke(width = 1.6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
    }
}

@Composable
private fun BarWidgetBody(raw: JsonObject) {
    val lu = LocalLumina.current
    val items = (raw["items"] as? JsonArray)?.take(24) ?: return
    val totalNote = raw["total"]?.jsonPrimitive?.contentOrNull.orEmpty()
    val parsed = items.mapIndexedNotNull { idx, el ->
        val obj = el as? JsonObject ?: return@mapIndexedNotNull null
        val label = obj["label"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val value = obj["value"]?.jsonPrimitive?.doubleOrNull?.takeIf { it.isFinite() && it >= 0.0 } ?: return@mapIndexedNotNull null
        val barColor = parseHexColor(obj["color"]?.jsonPrimitive?.contentOrNull, WIDGET_PALETTE[idx % WIDGET_PALETTE.size])
        Triple(label, value, barColor)
    }
    if (parsed.isEmpty()) return
    val maxVal = (parsed.maxOfOrNull { it.second } ?: 1.0).coerceAtLeast(0.001)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        parsed.forEach { (label, value, barColor) ->
            Column {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(label, fontSize = 12.sp, color = lu.soft, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    Spacer(Modifier.width(8.dp))
                    Text(formatNumber(value), fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = lu.text)
                }
                Spacer(Modifier.height(4.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(7.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(lu.elevated)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth((value / maxVal).toFloat().coerceIn(0.02f, 1f))
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(4.dp))
                            .background(barColor)
                    )
                }
            }
        }
        if (totalNote.isNotBlank()) {
            Text(totalNote, fontSize = 11.sp, color = lu.muted)
        }
    }
}

@Composable
private fun DonutWidgetBody(raw: JsonObject) {
    val lu = LocalLumina.current
    val items = (raw["items"] as? JsonArray)?.take(24) ?: return
    val centerLabel = raw["centerLabel"]?.jsonPrimitive?.contentOrNull.orEmpty()
    val parsed = items.mapIndexedNotNull { idx, el ->
        val obj = el as? JsonObject ?: return@mapIndexedNotNull null
        val label = obj["label"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val value = obj["value"]?.jsonPrimitive?.doubleOrNull?.takeIf { it.isFinite() && it >= 0.0 } ?: return@mapIndexedNotNull null
        val sliceColor = parseHexColor(obj["color"]?.jsonPrimitive?.contentOrNull, WIDGET_PALETTE[idx % WIDGET_PALETTE.size])
        Triple(label, value, sliceColor)
    }
    val total = parsed.sumOf { it.second }
    if (parsed.isEmpty() || total <= 0.0) return
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Box(modifier = Modifier.size(96.dp), contentAlignment = Alignment.Center) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val strokeW = 14.dp.toPx()
                drawArc(
                    color = Color(0x0DFFFFFF),
                    startAngle = 0f,
                    sweepAngle = 360f,
                    useCenter = false,
                    style = Stroke(width = strokeW, cap = StrokeCap.Butt)
                )
                var startAngle = -90f
                val sliceGap = if (parsed.size > 1) 1.2f else 0f
                parsed.forEach { (_, value, sliceColor) ->
                    val sweep = ((value / total) * 360.0).toFloat()
                    if (sweep > 0.2f) {
                        drawArc(
                            color = sliceColor,
                            startAngle = startAngle,
                            sweepAngle = (sweep - sliceGap).coerceAtLeast(0.5f),
                            useCenter = false,
                            style = Stroke(width = strokeW, cap = StrokeCap.Butt)
                        )
                    }
                    startAngle += sweep
                }
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(formatNumber(total), fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = lu.text)
                Text(centerLabel.ifBlank { "total" }, fontSize = 9.5.sp, color = lu.muted, maxLines = 1)
            }
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            parsed.forEach { (label, value, sliceColor) ->
                val pct = ((value / total) * 100.0).toInt()
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(sliceColor)
                    )
                    Text(label, fontSize = 12.sp, color = lu.soft, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(formatNumber(value), fontSize = 11.5.sp, fontFamily = FontFamily.Monospace, color = lu.text)
                    Text("$pct%", fontSize = 10.5.sp, color = lu.muted)
                }
            }
        }
    }
}

@Composable
private fun LineWidgetBody(raw: JsonObject) {
    val lu = LocalLumina.current
    val seriesArr = (raw["series"] as? JsonArray)?.take(8) ?: return
    val labels = (raw["labels"] as? JsonArray)?.take(500)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList()
    val unit = raw["unit"]?.jsonPrimitive?.contentOrNull.orEmpty()
    val parsedSeries = seriesArr.mapIndexedNotNull { idx, el ->
        val obj = el as? JsonObject ?: return@mapIndexedNotNull null
        val name = obj["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val data = (obj["data"] as? JsonArray)
            ?.take(500)
            ?.mapNotNull { (it as? JsonPrimitive)?.doubleOrNull?.takeIf(Double::isFinite) }
            ?: emptyList()
        val col = parseHexColor(obj["color"]?.jsonPrimitive?.contentOrNull, WIDGET_PALETTE[idx % WIDGET_PALETTE.size])
        if (data.isEmpty()) null else Triple(name, data, col)
    }
    if (parsedSeries.isEmpty()) return
    val allVals = parsedSeries.flatMap { it.second }
    val minV = allVals.minOrNull() ?: 0.0
    val maxV = allVals.maxOrNull() ?: 1.0
    val span = (maxV - minV).takeIf { it > 1e-9 } ?: 1.0

    Column {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(124.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(lu.elevated)
                .padding(10.dp)
        ) {
            // Subtle horizontal guide lines
            for (g in 0..3) {
                val y = size.height * (g / 3f)
                drawLine(
                    color = Color(0x14FFFFFF),
                    start = Offset(0f, y),
                    end = Offset(size.width, y),
                    strokeWidth = 1f
                )
            }
            parsedSeries.forEach { (_, data, col) ->
                if (data.size == 1) {
                    val y = size.height * 0.5f
                    drawCircle(color = col, radius = 3.dp.toPx(), center = Offset(size.width * 0.5f, y))
                } else {
                    val path = Path()
                    val stepX = size.width / (data.size - 1)
                    data.forEachIndexed { i, v ->
                        val x = i * stepX
                        val norm = ((v - minV) / span).toFloat().coerceIn(0f, 1f)
                        val y = size.height - norm * size.height
                        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                    }
                    drawPath(
                        path = path,
                        color = col,
                        style = Stroke(width = 2.2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                    )
                }
            }
        }
        if (labels.size >= 2) {
            Spacer(Modifier.height(4.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(labels.first(), fontSize = 10.sp, fontFamily = FontFamily.Monospace, color = lu.muted, maxLines = 1)
                if (labels.size >= 3) {
                    Text(labels[labels.size / 2], fontSize = 10.sp, fontFamily = FontFamily.Monospace, color = lu.muted, maxLines = 1)
                }
                Text(labels.last(), fontSize = 10.sp, fontFamily = FontFamily.Monospace, color = lu.muted, maxLines = 1)
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            parsedSeries.forEach { (name, data, col) ->
                val latest = data.lastOrNull()?.let { "${formatNumber(it)}$unit" }.orEmpty()
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    Box(Modifier.size(8.dp).clip(RoundedCornerShape(4.dp)).background(col))
                    Text(name, fontSize = 11.sp, color = lu.soft)
                    if (latest.isNotBlank()) {
                        Text(latest, fontSize = 11.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Medium, color = lu.text)
                    }
                }
            }
        }
    }
}

private data class TimelineSeg(
    val state: String,
    val fromMs: Long,
    val toMs: Long,
    val color: Color
)

private data class TimelineTick(
    val atMs: Long,
    val label: String
)

@Composable
private fun TimelineWidgetBody(raw: JsonObject) {
    val lu = LocalLumina.current
    val startMs = parseEpochMs(raw["start"]?.jsonPrimitive?.contentOrNull) ?: return
    val endMs = parseEpochMs(raw["end"]?.jsonPrimitive?.contentOrNull) ?: return
    if (endMs <= startMs) return
    val span = (endMs - startMs).toDouble()

    val tzZone = raw["tz"]?.jsonPrimitive?.contentOrNull?.let { tzId ->
        runCatching { ZoneId.of(tzId) }.getOrNull()
    } ?: ZoneId.systemDefault()
    val clockFmt = remember(tzZone) {
        DateTimeFormatter.ofPattern("HH:mm").withZone(tzZone)
    }

    val colorMap = linkedMapOf<String, Color>()
    (raw["colors"] as? JsonObject)?.entries?.take(24)?.forEach { (k, v) ->
        val hex = (v as? JsonPrimitive)?.contentOrNull
        if (hex != null) {
            colorMap[k] = parseHexColor(hex, WIDGET_PALETTE[colorMap.size % WIDGET_PALETTE.size])
        }
    }

    val segments = (raw["segments"] as? JsonArray)?.take(200)?.mapIndexedNotNull { idx, el ->
        val obj = el as? JsonObject ?: return@mapIndexedNotNull null
        val state = obj["state"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val from = parseEpochMs(obj["from"]?.jsonPrimitive?.contentOrNull) ?: return@mapIndexedNotNull null
        val to = obj["to"]?.jsonPrimitive?.contentOrNull?.let { parseEpochMs(it) } ?: endMs
        val clampedFrom = from.coerceIn(startMs, endMs)
        val clampedTo = to.coerceIn(startMs, endMs)
        if (clampedTo <= clampedFrom) return@mapIndexedNotNull null
        val col = colorMap[state] ?: WIDGET_PALETTE[idx % WIDGET_PALETTE.size].also {
            if (state.isNotBlank() && state !in colorMap) colorMap[state] = it
        }
        TimelineSeg(state = state, fromMs = clampedFrom, toMs = clampedTo, color = col)
    }.orEmpty()
    if (segments.isEmpty()) return

    val ticks = (raw["ticks"] as? JsonArray)?.take(24)?.mapNotNull { el ->
        val obj = el as? JsonObject ?: return@mapNotNull null
        val at = parseEpochMs(obj["at"]?.jsonPrimitive?.contentOrNull) ?: return@mapNotNull null
        val label = obj["label"]?.jsonPrimitive?.contentOrNull.orEmpty()
        TimelineTick(atMs = at.coerceIn(startMs, endMs), label = label)
    }.orEmpty()

    var selectedIdx by remember(raw) { mutableStateOf<Int?>(null) }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // Horizontal segmented timeline bar
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .height(30.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(lu.elevated)
                .border(1.dp, lu.border, RoundedCornerShape(8.dp))
        ) {
            val totalW = maxWidth
            segments.forEachIndexed { idx, seg ->
                val leftFrac = ((seg.fromMs - startMs) / span).toFloat().coerceIn(0f, 1f)
                val widthFrac = ((seg.toMs - seg.fromMs) / span).toFloat().coerceIn(0.005f, 1f - leftFrac)
                val segW = totalW * widthFrac
                val isSelected = selectedIdx == idx
                Box(
                    modifier = Modifier
                        .offset(x = totalW * leftFrac)
                        .width(segW)
                        .fillMaxHeight()
                        .background(seg.color.copy(alpha = if (isSelected) 0.98f else 0.80f))
                        .clickable { selectedIdx = if (isSelected) null else idx },
                    contentAlignment = Alignment.Center
                ) {
                    if (segW >= 42.dp && seg.state.isNotBlank()) {
                        Text(
                            text = seg.state,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color(0xFF0A0A10),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 4.dp)
                        )
                    }
                }
            }
        }

        // Time axis ticks
        if (ticks.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                ticks.forEach { tk ->
                    Text(
                        text = tk.label.ifBlank { clockFmt.format(Instant.ofEpochMilli(tk.atMs)) },
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        color = lu.muted,
                        maxLines = 1
                    )
                }
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(clockFmt.format(Instant.ofEpochMilli(startMs)), fontSize = 10.sp, fontFamily = FontFamily.Monospace, color = lu.muted)
                Text(clockFmt.format(Instant.ofEpochMilli(endMs)), fontSize = 10.sp, fontFamily = FontFamily.Monospace, color = lu.muted)
            }
        }

        // Selected segment detail pill (tap any segment to inspect exact clock window)
        selectedIdx?.let { idx ->
            segments.getOrNull(idx)?.let { seg ->
                val rangeText = "${clockFmt.format(Instant.ofEpochMilli(seg.fromMs))}–${clockFmt.format(Instant.ofEpochMilli(seg.toMs))}"
                Text(
                    text = "${seg.state} · $rangeText",
                    fontSize = 11.5.sp,
                    fontFamily = FontFamily.Monospace,
                    color = lu.soft
                )
            }
        }

        // Legend keys
        if (colorMap.isNotEmpty()) {
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                colorMap.forEach { (stateName, col) ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        Box(Modifier.size(8.dp).clip(RoundedCornerShape(2.dp)).background(col))
                        Text(stateName, fontSize = 11.sp, color = lu.soft)
                    }
                }
            }
        }
    }
}

@Composable
private fun TableWidgetBody(raw: JsonObject) {
    val lu = LocalLumina.current
    val cols = (raw["columns"] as? JsonArray)?.take(12)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: return
    if (cols.isEmpty()) return
    val baseRows = (raw["rows"] as? JsonArray)?.take(200)?.mapNotNull { rowEl ->
        val arr = rowEl as? JsonArray ?: return@mapNotNull null
        cols.indices.map { c -> (arr.getOrNull(c) as? JsonPrimitive)?.contentOrNull.orEmpty() }
    } ?: emptyList()

    var sortCol by remember(raw) { mutableStateOf<Int?>(null) }
    var sortAsc by remember(raw) { mutableStateOf(true) }

    val rows = remember(baseRows, sortCol, sortAsc) {
        val sc = sortCol ?: return@remember baseRows
        val numeric = baseRows.isNotEmpty() && baseRows.all {
            it.getOrNull(sc)?.toDoubleOrNull()?.isFinite() == true
        }
        val sorted = if (numeric) {
            baseRows.sortedBy { it.getOrNull(sc)?.toDoubleOrNull() ?: 0.0 }
        } else {
            baseRows.sortedBy { it.getOrNull(sc).orEmpty().lowercase(Locale.US) }
        }
        if (sortAsc) sorted else sorted.reversed()
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
    ) {
        Row(
            modifier = Modifier
                .background(lu.elevated)
                .padding(vertical = 6.dp, horizontal = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            cols.forEachIndexed { idx, col ->
                val arrow = when {
                    sortCol != idx -> ""
                    sortAsc -> " ↑"
                    else -> " ↓"
                }
                Text(
                    text = col + arrow,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (sortCol == idx) lu.accent else lu.muted,
                    modifier = Modifier
                        .widthIn(min = 72.dp, max = 200.dp)
                        .clickable {
                            if (sortCol == idx) sortAsc = !sortAsc
                            else {
                                sortCol = idx
                                sortAsc = true
                            }
                        }
                )
            }
        }
        rows.take(60).forEach { row ->
            HorizontalDivider(color = lu.border)
            Row(
                modifier = Modifier.padding(vertical = 7.dp, horizontal = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                row.forEachIndexed { cIdx, cell ->
                    Text(
                        text = cell,
                        fontSize = 12.sp,
                        fontWeight = if (cIdx == 0) FontWeight.Medium else FontWeight.Normal,
                        color = if (cIdx == 0) Color.White else lu.text,
                        modifier = Modifier.widthIn(min = 72.dp, max = 200.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun EntitiesWidgetBody(
    widgetId: String,
    raw: JsonObject,
    onActionMessage: (String) -> Unit
) {
    val lu = LocalLumina.current
    val items = (raw["items"] as? JsonArray)?.take(24) ?: return
    val note = raw["note"]?.jsonPrimitive?.contentOrNull.orEmpty()
    var statusText by remember(widgetId) { mutableStateOf<String?>(null) }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items.forEachIndexed { idx, el ->
            val obj = el as? JsonObject ?: return@forEachIndexed
            val name = obj["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val entity = obj["entity"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val kind = obj["kind"]?.jsonPrimitive?.contentOrNull
            val initialOn = obj["state"]?.jsonPrimitive?.contentOrNull.equals("on", ignoreCase = true)
            val sub = obj["sub"]?.jsonPrimitive?.contentOrNull.orEmpty()
            var checked by remember(widgetId, entity, idx, initialOn) { mutableStateOf(initialOn) }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(lu.elevated)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = if (kind == "fan") "✣" else "◐",
                    fontSize = 15.sp,
                    color = if (checked) lu.accentCyan else lu.muted
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = name.ifBlank { entity },
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        color = lu.text,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = sub.ifBlank { entity },
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        color = lu.muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Switch(
                    checked = checked,
                    onCheckedChange = { next ->
                        checked = next
                        val target = if (next) "on" else "off"
                        val displayName = name.ifBlank { entity }
                        statusText = "Asked Persona to turn $target $displayName…"
                        // Matches widgets.js actionText(): `[widget:entity#<id>] Turn <on|off> <name> (<entity>)`
                        onActionMessage("[widget:entity#$widgetId] Turn $target $displayName ($entity)")
                    }
                )
            }
        }
        if (note.isNotBlank()) {
            Text(note, fontSize = 11.sp, color = lu.muted)
        }
        statusText?.let { st ->
            Text(st, fontSize = 11.sp, color = lu.accentCyan)
        }
    }
}

@Composable
private fun ConfirmWidgetBody(
    widgetId: String,
    raw: JsonObject,
    onActionMessage: (String) -> Unit
) {
    val lu = LocalLumina.current
    val text = raw["text"]?.jsonPrimitive?.contentOrNull.orEmpty()
    val items = (raw["items"] as? JsonArray)?.take(24)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList()
    val okLabel = raw["ok"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: "Do it"
    val cancelLabel = raw["cancel"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: "Cancel"
    var decision by remember(widgetId) { mutableStateOf<String?>(null) }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (text.isNotBlank()) Text(text, fontSize = 13.5.sp, color = lu.soft)
        items.forEach { line ->
            Text("• $line", fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = lu.text)
        }
        if (decision == null) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = {
                        // Matches widgets.js: cancel settles locally without sending an action turn
                        decision = "no"
                    }
                ) {
                    Text(cancelLabel, color = lu.soft)
                }
                Button(
                    onClick = {
                        decision = "yes"
                        val itemSuffix = if (items.isNotEmpty()) " Go ahead with: ${items.joinToString("; ")}" else ""
                        // Matches widgets.js actionText(): `[widget:confirm#<id>] Approved: <text><items>`
                        onActionMessage("[widget:confirm#$widgetId] Approved: $text$itemSuffix")
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = lu.accent, contentColor = Color.Black)
                ) {
                    Text(okLabel)
                }
            }
        } else {
            Text(
                text = if (decision == "yes") "Approved." else "Cancelled. Nothing changed.",
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = if (decision == "yes") lu.success else lu.muted
            )
        }
    }
}

private val WIDGET_ID_RE = Regex("^[A-Za-z0-9_-]{1,48}$")

private fun resolveWidgetId(raw: JsonObject): String {
    val given = raw["id"]?.jsonPrimitive?.contentOrNull
    if (given != null && WIDGET_ID_RE.matches(given)) return given
    val serialized = raw.toString()
    var h = 5381L
    for (ch in serialized) {
        h = (((h shl 5) + h) + ch.code) and 0xFFFFFFFFL
    }
    return "w" + h.toString(36)
}

private fun formatRawSpec(raw: JsonObject): String {
    return runCatching { prettyJson.encodeToString(JsonObject.serializer(), raw) }
        .getOrElse { raw.toString() }
}

private fun parseHexColor(hex: String?, fallback: Color): Color {
    val clean = hex?.trim()?.removePrefix("#") ?: return fallback
    return runCatching {
        val argb = when (clean.length) {
            3 -> {
                val r = clean[0].toString().repeat(2).toInt(16)
                val g = clean[1].toString().repeat(2).toInt(16)
                val b = clean[2].toString().repeat(2).toInt(16)
                (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
            4 -> {
                val r = clean[0].toString().repeat(2).toInt(16)
                val g = clean[1].toString().repeat(2).toInt(16)
                val b = clean[2].toString().repeat(2).toInt(16)
                val a = clean[3].toString().repeat(2).toInt(16)
                (a shl 24) or (r shl 16) or (g shl 8) or b
            }
            6 -> (0xFFL shl 24) or clean.toLong(16)
            8 -> {
                val rgba = clean.toLong(16)
                val r = (rgba shr 24) and 0xFF
                val g = (rgba shr 16) and 0xFF
                val b = (rgba shr 8) and 0xFF
                val a = rgba and 0xFF
                (a shl 24) or (r shl 16) or (g shl 8) or b
            }
            else -> return fallback
        }
        Color(argb.toInt())
    }.getOrDefault(fallback)
}

private fun parseEpochMs(raw: String?): Long? {
    val s = raw?.trim().orEmpty()
    if (s.isEmpty()) return null
    s.toLongOrNull()?.let { num ->
        return if (num in 1_000_000_000L..9_999_999_999L) num * 1000L else num
    }
    return runCatching { Instant.parse(s).toEpochMilli() }.getOrNull()
        ?: runCatching { OffsetDateTime.parse(s).toInstant().toEpochMilli() }.getOrNull()
}

private fun formatNumber(v: Double): String {
    if (!v.isFinite()) return "–"
    return if (v % 1.0 == 0.0) v.toLong().toString() else String.format(Locale.US, "%.2f", v).trimEnd('0').trimEnd('.')
}
