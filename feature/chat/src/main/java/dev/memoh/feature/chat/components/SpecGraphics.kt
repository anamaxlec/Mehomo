package dev.memoh.feature.chat.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.*
import kotlin.math.abs

private val svgStart = Regex("<svg(?:\\s[^>]*)?>", RegexOption.IGNORE_CASE)
private val namespace = Regex("""\sxmlns\s*=""")
private val hasViewBox = Regex("""\sviewBox\s*=""")
private val svgVar = Regex("""var\(--([a-z-]+)\)""")
private val viewBoxNumbers = Regex("""[-+0-9.,\s]+""")

/** Apply Memoh's theme tokens before the existing isolated SVG preview sanitizes the markup. */
@Composable
internal fun themedSvg(source: String, viewBox: String): String {
    val colors = MaterialTheme.colorScheme
    return remember(source, viewBox, colors) {
        fun Color.hex() = "#%06x".format(toArgb() and 0xffffff)
        val body = svgVar.replace(source) {
            when (it.groupValues[1]) {
                "foreground" -> colors.onSurface.hex()
                "muted-foreground" -> colors.onSurfaceVariant.hex()
                "background" -> colors.surface.hex()
                "border", "border-hairline" -> colors.outline.hex()
                "accent-red", "accent-rose" -> colors.error.hex()
                "accent-green", "accent-emerald", "accent-teal" -> "#269d85"
                "accent-orange", "accent-amber" -> "#dd9235"
                "accent-purple", "accent-violet" -> colors.tertiary.hex()
                else -> colors.primary.hex()
            }
        }.trim()
        val box = viewBox.takeIf { viewBoxNumbers.matches(it) && it.length < 96 } ?: "0 0 640 360"
        val wrapped = if (svgStart.containsMatchIn(body)) body else "<svg>$body</svg>"
        val tag = svgStart.find(wrapped) ?: return@remember wrapped
        // DOMParser(image/svg+xml) treats an unqualified <svg> as an ordinary XML element.
        val attributes = buildString {
            if (!namespace.containsMatchIn(tag.value)) append(""" xmlns="http://www.w3.org/2000/svg" """)
            if (!hasViewBox.containsMatchIn(tag.value)) append(""" viewBox="$box" """)
        }
        val pos = tag.range.first + 4
        val svg = wrapped.replaceRange(pos, pos, attributes)
        val start = tag.range.last + attributes.length
        val marker = """<defs><marker id="arrow" viewBox="0 0 10 10" refX="9" refY="5" markerWidth="6" markerHeight="6" orient="auto-start-reverse"><path d="M0 0L10 5L0 10Z" fill="${colors.onSurfaceVariant.hex()}"/></marker></defs>"""
        if ("url(#arrow)" in svg && "id=\"arrow\"" !in svg) svg.replaceRange(start + 1, start + 1, marker) else svg
    }
}

@Composable
internal fun SpecTable(p: JsonObject) {
    val columns = p.objects("columns")
    val rows = p.objects("rows")
    Column(Modifier.horizontalScroll(rememberScrollState())) {
        fun cell(row: JsonObject, column: JsonObject) = row.field(column.field("key"))
        val summary = p["summary"] as? JsonObject
        for (row in listOf<JsonObject?>(null) + rows + listOfNotNull(summary)) {
            Row {
                columns.forEach { col ->
                    Text(if (row == null) col.field("label") else cell(row, col),
                        Modifier.width(132.dp).padding(8.dp),
                        style = if (row == null || row === summary) MaterialTheme.typography.titleSmall else MaterialTheme.typography.bodyMedium,
                        textAlign = when (col.field("align")) {
                            "right" -> TextAlign.End
                            "center" -> TextAlign.Center
                            else -> TextAlign.Start
                        })
                }
            }
            HorizontalDivider(Modifier.width((columns.size * 132).dp))
        }
    }
}

/** Each sign has its own baseline in a stacked series. */
internal fun stackedEnds(values: List<Double>): List<Double> {
    var positive = 0.0
    var negative = 0.0
    return values.map { n ->
        if (n >= 0) { positive += n; positive } else { negative += n; negative }
    }
}

@Composable
internal fun SpecChart(type: String, p: JsonObject) {
    val colors = MaterialTheme.colorScheme
    val palette = listOf(colors.primary, colors.tertiary, Color(0xFF269D85), Color(0xFFDD9235), colors.error, colors.secondary)
    val series = p.objects("series")
    val items = p.objects("items").let { rows ->
        fun rank(row: JsonObject) = row["value"].number() ?: row.array("values").sumOf { it.number() ?: 0.0 }
        when (p.field("sort")) {
            "asc" -> rows.sortedBy(::rank)
            "desc" -> rows.sortedByDescending(::rank)
            else -> rows
        }
    }
    val chart = type == "Chart"
    val split = type == "SegmentedBar" || p.field("type") == "pie"
    val horizontal = type == "BarList" || p.field("type") == "bar" && p.field("orientation") == "horizontal"
    val stacked = chart && !split && p.field("stacked") == "true"
    val categories = p.array("xAxis")
    val count = if (chart) (series.maxOfOrNull { it.array("data").size } ?: 0) else items.size
    if (count == 0) return
    val values = List(count) { i ->
        if (chart) series.map { it.array("data").getOrNull(i) }
        else items[i].array("values").ifEmpty { listOf(items[i]["value"]) }
    }
    val numbers = values.map { row -> row.map { it.number() ?: 0.0 } }
    val ends = if (stacked) numbers.map(::stackedEnds) else numbers
    val min = minOf(0.0, ends.minOf { it.min() }, p["yAxisMin"].number() ?: 0.0)
    val max = maxOf(0.0, ends.maxOf { it.max() }, p["max"].number() ?: p["yAxisMax"].number() ?: 0.0)
    val span = max - min
    val total = maxOf(numbers.sumOf { it.first().coerceAtLeast(0.0) }, p["total"].number() ?: 0.0)
    val unit = p.field("unit")
    fun color(i: Int) = palette[i % palette.size]
    val labelStyle = MaterialTheme.typography.bodySmall
    if (!split && series.isNotEmpty()) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            series.forEachIndexed { i, s -> Text("● " + s.field("name"), color = color(i), style = labelStyle) }
        }
    }
    if ((!horizontal || split) && span > 0 && span.isFinite() && total.isFinite()) {
        val height = when {
            p.field("type") == "pie" -> 160.dp
            split -> 16.dp
            p.field("height") == "sm" -> 108.dp
            p.field("height") == "lg" -> 240.dp
            else -> 160.dp
        }
        Canvas(Modifier.fillMaxWidth().height(height)) {
            val w = size.width
            val h = size.height
            fun unit(n: Double) = ((n - min) / span).toFloat()
            if (split) {
                if (total <= 0) return@Canvas
                var start = 0f
                numbers.forEachIndexed { i, row ->
                    val part = (row.first().coerceAtLeast(0.0) / total).toFloat()
                    if (p.field("type") == "pie") {
                        val side = minOf(w, h)
                        drawArc(color(i), start * 360 - 90, part * 360, true, Offset((w-side)/2,0f), Size(side,side))
                    } else drawRect(color(i), Offset(w * start,0f), Size(w * part,h))
                    start += part
                }
            } else if (chart && p.field("type") in listOf("line", "area")) {
                series.indices.forEach { index ->
                    val path = Path()
                    ends.forEachIndexed { i, row ->
                        val x = (i + .5f) * w / count
                        val y = (1f - unit(row[index])) * h
                        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                        drawCircle(color(index), 3.dp.toPx(), Offset(x,y))
                    }
                    drawPath(path, color(index), style = androidx.compose.ui.graphics.drawscope.Stroke(2.dp.toPx()))
                    if (p.field("type") == "area") {
                        for (i in ends.indices.reversed()) {
                            val base = ends[i][index] - numbers[i][index]
                            path.lineTo((i + .5f) * w / count, (1f - unit(base)) * h)
                        }
                        path.close()
                        drawPath(path, color(index).copy(alpha = .14f))
                    }
                }
            } else {
                numbers.forEachIndexed { i, row ->
                    row.forEachIndexed { j, n ->
                        val width = if (stacked) .8f else .8f / row.size
                        val start = (i + .1f + if (stacked) 0f else j * width) / count
                        val top = ends[i][j] - minOf(n, 0.0)
                        val length = (abs(n) / span).toFloat()
                        drawRect(color(j), Offset(w * start, h * (1f - unit(top))), Size(w * width / count, h * length))
                    }
                }
            }
        }
    }
    numbers.indices.forEach { i ->
        val item = items.getOrNull(i)
        val label = if (chart) categories.getOrNull(i).scalar() else item?.field("label").orEmpty()
        val display = values[i].mapIndexed { j, n ->
            item?.array("valueLabels")?.getOrNull(j).scalar().ifBlank {
                item?.field("valueLabel").orEmpty().ifBlank {
                    when {
                        n.scalar().isBlank() -> "—"
                        unit in listOf("$", "¥", "￥", "€", "£") -> unit + n.scalar()
                        else -> n.scalar() + unit
                    }
                }
            }
        }.joinToString(" / ")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (split) Text("●", color = color(i), style = labelStyle)
            Text(label.ifBlank { (i + 1).toString() }, Modifier.weight(1f), style = labelStyle)
            Text(display, Modifier.widthIn(max = 180.dp), style = labelStyle)
            if (type == "SegmentedBar" && p.field("showPercent") != "false" && total > 0 && total.isFinite()) {
                val share = numbers[i].first().coerceAtLeast(0.0) / total
                Text("%.1f%%".format(share * 100), style = labelStyle, color = colors.onSurfaceVariant)
            }
        }
        if (horizontal && !split && span > 0 && span.isFinite()) {
            val row = numbers[i]
            val bands = if (stacked) 1 else row.size
            Canvas(Modifier.fillMaxWidth().height((bands * 10).dp)) {
                val band = size.height / bands
                row.forEachIndexed { j, n ->
                    val left = ends[i][j] - maxOf(n, 0.0)
                    val x = ((left - min) / span).toFloat() * size.width
                    val length = (abs(n) / span).toFloat() * size.width
                    drawRect(color(j), Offset(x, if (stacked) 0f else j * band), Size(length, band * .8f))
                }
            }
        }
        item?.field("sub")?.takeIf { it.isNotBlank() }?.let { Text(it, style = labelStyle) }
    }
}
