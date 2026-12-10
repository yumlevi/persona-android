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
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.persona.android.model.ParsedWidget
import com.persona.android.ui.theme.LocalLumina
import kotlinx.serialization.json.*

/**
 * Native Compose renderer for Persona's inline ```widget blocks:
 * stats, bar, donut, line, table, entities (with interactive toggles!), confirm (with OK/Cancel),
 * plus a smooth shimmer placeholder while a widget block is still streaming in.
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

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = lu.card,
        border = BorderStroke(1.dp, lu.borderStrong)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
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
                        maxLines = 1
                    )
                }
            }
            Spacer(Modifier.height(10.dp))

            when (widget.type.lowercase()) {
                "stats" -> StatsWidgetBody(widget.raw)
                "bar" -> BarWidgetBody(widget.raw)
                "donut" -> DonutWidgetBody(widget.raw)
                "line" -> LineWidgetBody(widget.raw)
                "table" -> TableWidgetBody(widget.raw)
                "entities" -> EntitiesWidgetBody(widget.raw, onActionMessage)
                "confirm" -> ConfirmWidgetBody(widget.raw, onActionMessage)
                else -> {
                    Text(
                        text = widget.raw.toString(),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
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
    val items = raw["items"] as? JsonArray ?: return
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
                            Text(value, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = toneColor)
                            if (unit.isNotBlank()) {
                                Spacer(Modifier.width(3.dp))
                                Text(unit, fontSize = 12.sp, color = lu.muted, modifier = Modifier.padding(bottom = 2.dp))
                            }
                        }
                        if (sub.isNotBlank()) {
                            Spacer(Modifier.height(2.dp))
                            Text(sub, fontSize = 11.sp, color = lu.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
private fun BarWidgetBody(raw: JsonObject) {
    val lu = LocalLumina.current
    val items = raw["items"] as? JsonArray ?: return
    val parsed = items.mapNotNull { el ->
        val obj = el as? JsonObject ?: return@mapNotNull null
        val label = obj["label"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val value = obj["value"]?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
        label to value
    }
    val maxVal = (parsed.maxOfOrNull { it.second } ?: 1.0).coerceAtLeast(0.001)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        parsed.forEach { (label, value) ->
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
                            .background(lu.accent)
                    )
                }
            }
        }
    }
}

@Composable
private fun DonutWidgetBody(raw: JsonObject) {
    val lu = LocalLumina.current
    val items = raw["items"] as? JsonArray ?: return
    val centerLabel = raw["centerLabel"]?.jsonPrimitive?.contentOrNull.orEmpty()
    val colors = listOf(lu.accent, lu.accentCyan, lu.accentWarm, lu.success, lu.warn, lu.danger)
    val parsed = items.mapNotNull { el ->
        val obj = el as? JsonObject ?: return@mapNotNull null
        val label = obj["label"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val value = obj["value"]?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
        label to value.coerceAtLeast(0.0)
    }
    val total = parsed.sumOf { it.second }.coerceAtLeast(0.001)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Box(modifier = Modifier.size(96.dp), contentAlignment = Alignment.Center) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                var startAngle = -90f
                parsed.forEachIndexed { idx, (_, value) ->
                    val sweep = ((value / total) * 360.0).toFloat()
                    drawArc(
                        color = colors[idx % colors.size],
                        startAngle = startAngle,
                        sweepAngle = sweep,
                        useCenter = false,
                        style = Stroke(width = 16.dp.toPx(), cap = StrokeCap.Butt)
                    )
                    startAngle += sweep
                }
            }
            if (centerLabel.isNotBlank()) {
                Text(centerLabel, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = lu.text)
            }
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            parsed.forEachIndexed { idx, (label, value) ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(colors[idx % colors.size])
                    )
                    Text(label, fontSize = 12.sp, color = lu.soft, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(formatNumber(value), fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = lu.text)
                }
            }
        }
    }
}

@Composable
private fun LineWidgetBody(raw: JsonObject) {
    val lu = LocalLumina.current
    val seriesArr = raw["series"] as? JsonArray ?: return
    val colors = listOf(lu.accentCyan, lu.accent, lu.accentWarm, lu.success)
    val parsedSeries = seriesArr.mapNotNull { el ->
        val obj = el as? JsonObject ?: return@mapNotNull null
        val name = obj["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val data = (obj["data"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.doubleOrNull } ?: emptyList()
        if (data.isEmpty()) null else name to data
    }
    if (parsedSeries.isEmpty()) return
    val allVals = parsedSeries.flatMap { it.second }
    val minV = allVals.minOrNull() ?: 0.0
    val maxV = allVals.maxOrNull() ?: 1.0
    val span = (maxV - minV).coerceAtLeast(0.001)

    Column {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(120.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(lu.elevated)
                .padding(10.dp)
        ) {
            parsedSeries.forEachIndexed { sIdx, (_, data) ->
                val path = Path()
                val stepX = if (data.size > 1) size.width / (data.size - 1) else size.width
                data.forEachIndexed { i, v ->
                    val x = i * stepX
                    val y = size.height - (((v - minV) / span).toFloat() * size.height)
                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                drawPath(
                    path = path,
                    color = colors[sIdx % colors.size],
                    style = Stroke(width = 2.2.dp.toPx(), cap = StrokeCap.Round)
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            parsedSeries.forEachIndexed { idx, (name, _) ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    Box(Modifier.size(8.dp).clip(RoundedCornerShape(4.dp)).background(colors[idx % colors.size]))
                    Text(name, fontSize = 11.sp, color = lu.soft)
                }
            }
        }
    }
}

@Composable
private fun TableWidgetBody(raw: JsonObject) {
    val lu = LocalLumina.current
    val cols = (raw["columns"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: return
    val rows = (raw["rows"] as? JsonArray)?.mapNotNull { rowEl ->
        (rowEl as? JsonArray)?.map { (it as? JsonPrimitive)?.contentOrNull.orEmpty() }
    } ?: emptyList()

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
            cols.forEach { col ->
                Text(col, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = lu.muted, modifier = Modifier.widthIn(min = 72.dp))
            }
        }
        rows.take(40).forEach { row ->
            HorizontalDivider(color = lu.border)
            Row(
                modifier = Modifier.padding(vertical = 7.dp, horizontal = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                row.forEach { cell ->
                    Text(cell, fontSize = 12.sp, color = lu.text, modifier = Modifier.widthIn(min = 72.dp))
                }
            }
        }
    }
}

@Composable
private fun EntitiesWidgetBody(raw: JsonObject, onActionMessage: (String) -> Unit) {
    val lu = LocalLumina.current
    val items = raw["items"] as? JsonArray ?: return
    val note = raw["note"]?.jsonPrimitive?.contentOrNull.orEmpty()
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items.forEach { el ->
            val obj = el as? JsonObject ?: return@forEach
            val name = obj["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val entity = obj["entity"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val initialOn = obj["state"]?.jsonPrimitive?.contentOrNull.equals("on", ignoreCase = true)
            val sub = obj["sub"]?.jsonPrimitive?.contentOrNull.orEmpty()
            var checked by remember(entity, initialOn) { mutableStateOf(initialOn) }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(lu.elevated)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(name, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = lu.text)
                    Text(
                        text = sub.ifBlank { entity },
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        color = lu.muted
                    )
                }
                Switch(
                    checked = checked,
                    onCheckedChange = { next ->
                        checked = next
                        val target = if (next) "on" else "off"
                        onActionMessage("[widget:entity#$entity] toggle $entity $target")
                    }
                )
            }
        }
        if (note.isNotBlank()) {
            Text(note, fontSize = 11.sp, color = lu.muted)
        }
    }
}

@Composable
private fun ConfirmWidgetBody(raw: JsonObject, onActionMessage: (String) -> Unit) {
    val lu = LocalLumina.current
    val text = raw["text"]?.jsonPrimitive?.contentOrNull.orEmpty()
    val items = (raw["items"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList()
    val okLabel = raw["ok"]?.jsonPrimitive?.contentOrNull ?: "Confirm"
    val cancelLabel = raw["cancel"]?.jsonPrimitive?.contentOrNull ?: "Cancel"
    var acted by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (text.isNotBlank()) Text(text, fontSize = 13.sp, color = lu.soft)
        items.forEach { line ->
            Text("• $line", fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = lu.text)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                enabled = !acted,
                onClick = {
                    acted = true
                    onActionMessage("[widget:confirm#action] confirm")
                },
                colors = ButtonDefaults.buttonColors(containerColor = lu.accent, contentColor = Color.Black)
            ) {
                Text(okLabel)
            }
            OutlinedButton(
                enabled = !acted,
                onClick = {
                    acted = true
                    onActionMessage("[widget:confirm#action] cancel")
                }
            ) {
                Text(cancelLabel, color = lu.soft)
            }
        }
    }
}

private fun formatNumber(v: Double): String {
    return if (v % 1.0 == 0.0) v.toLong().toString() else String.format("%.2f", v)
}
