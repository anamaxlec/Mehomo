package dev.memoh.feature.chat.components

import android.content.ClipData
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import dev.memoh.core.markdown.MemohMarkdown
import dev.memoh.core.markdown.RichContent
import dev.memoh.core.markdown.RichFormat
import dev.memoh.core.markdown.WorkspaceLink
import dev.memoh.core.markdown.classifyWorkspaceLink
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import kotlin.math.roundToInt

/** The chat host stages a follow-up in the composer. A spec cannot send it. */
val LocalSpecPrompt = staticCompositionLocalOf<((String) -> Unit)?> { null }

@Composable
internal fun InlineSpec(source: String, streaming: Boolean) {
    val latest by rememberUpdatedState(source to streaming)
    var result by remember { mutableStateOf<Pair<String, SpecDocument?>?>(null) }
    LaunchedEffect(Unit) {
        val compiler = SpecCompiler()
        snapshotFlow { latest }.conflate().collect { (text, partial) ->
            val parsed = withContext(Dispatchers.Default) { compiler.update(text, partial) }
            result = text to parsed
        }
    }
    val doc = result?.takeIf { source.startsWith(it.first.trimEnd('\n')) }?.second
    if (doc == null) {
        if (streaming || result?.first != source) LinearProgressIndicator(Modifier.fillMaxWidth())
        else MemohMarkdown.Code(source, "spec")
        return
    }
    key(doc.root) {
        val edits = remember { mutableStateMapOf<String, JsonElement>() }
        val values = SpecValues(edits.entries.fold(doc.state) { state, edit -> state.withValue(edit.key, edit.value) })
        val panel = SpecPanel(doc, values) { path, value -> edits[path] = value }
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            panel.Element(doc.root)
            if (!streaming) {
                var showSource by remember { mutableStateOf(false) }
                TextButton({ showSource = !showSource }, Modifier.align(Alignment.End)) {
                    Text(if (showSource) "收起源码" else "查看源码")
                }
                if (showSource) MemohMarkdown.Code(source, "spec")
            }
        }
    }
}

private class SpecPanel(
    val doc: SpecDocument, val values: SpecValues, val edit: (String, JsonElement) -> Unit,
) {
    @Composable
    fun Element(id: String) {
        val node = doc.elements[id] as? JsonObject ?: return
        if (!values.visible(node["visible"])) return
        val type = node.field("type")
        val props = node["props"] as? JsonObject ?: emptyProps
        val p = values.resolve(props) as? JsonObject ?: return
        if (!p.withinDisplayLimits(type)) {
            Caption("此组件内容过多，请查看源码")
            return
        }
        val children = node.array("children")
        val slots = node["slots"] as? JsonObject ?: emptyProps
        val gap = when (p.field("gap")) { "sm" -> 6.dp; "lg" -> 18.dp; else -> 10.dp }
        val label = p.field("label")
        val title = p.field("title")
        val text = p.field("text")
        val value = p.field("value")
        val typography = MaterialTheme.typography
        val colors = MaterialTheme.colorScheme
        val items = p.objects("items")
        val binding = (props[if (type == "Switch") "checked" else "value"] as? JsonObject)?.field("\$bindState").orEmpty()
        val change: (JsonElement) -> Unit = { if (binding.isNotBlank()) edit(binding, it) }

        Column(if (type == "Badge") Modifier else Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(gap)) {
            if (type != "Card" && type != "Callout") {
                if (title.isNotBlank()) Text(title, style = typography.titleMedium)
                Caption(p.field("subtitle"))
            }
            when (type) {
                "Stack" -> if (p.field("direction") == "horizontal") {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(gap)) {
                        children.forEach { child -> Element(child.scalar()) }
                    }
                } else children.forEach { Element(it.scalar()) }
                "Grid" -> BoxWithConstraints(Modifier.fillMaxWidth()) {
                    val count = (p.field("columns").toIntOrNull() ?: 2).coerceIn(1, (maxWidth.value / 150).toInt().coerceIn(1, 4))
                    Column(verticalArrangement = Arrangement.spacedBy(gap)) {
                        children.chunked(count).forEach { group ->
                            Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                                group.forEach { child -> Box(Modifier.weight(1f)) { Element(child.scalar()) } }
                                repeat(count - group.size) { Spacer(Modifier.weight(1f)) }
                            }
                        }
                    }
                }
                "Callout", "Card" -> Surface(
                    shape = MaterialTheme.shapes.large,
                    color = when (p.field("tone")) {
                        "destructive" -> colors.errorContainer
                        "warning" -> colors.tertiaryContainer
                        else -> if (type == "Card") colors.surfaceContainerLow else colors.secondaryContainer
                    },
                ) {
                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(gap)) {
                        if (title.isNotBlank()) Text(title, style = typography.titleMedium)
                        Caption(p.field("badge"))
                        p.field("description").takeIf { it.isNotBlank() }?.let { Text(it, style = typography.bodyMedium) }
                        children.forEach { Element(it.scalar()) }
                        slots.array("footer").forEach { Element(it.scalar()) }
                    }
                }
                "Separator" -> HorizontalDivider()
                "Text" -> Text(text, style = when (p.field("variant")) {
                    "heading" -> typography.headlineSmall
                    "subheading" -> typography.titleMedium
                    "caption" -> typography.bodySmall
                    "mono" -> typography.bodyMedium.copy(fontFamily = FontFamily.Monospace)
                    else -> typography.bodyLarge
                }, color = if (p.field("muted") == "true") colors.onSurfaceVariant else colors.onSurface)
                "Badge" -> Surface(shape = MaterialTheme.shapes.extraLarge, color = colors.secondaryContainer) {
                    Text(label, Modifier.padding(horizontal = 10.dp, vertical = 4.dp), style = typography.labelMedium)
                }
                "Metric" -> {
                    Caption(label)
                    Text(value.ifBlank { "—" }, style = typography.headlineSmall,
                        color = if (p.field("status") == "error") colors.error else colors.primary)
                    Caption(p.field("sub"))
                }
                "Progress" -> {
                    val n = p["value"].number() ?: 0.0
                    Text(listOf(label, p.field("valueLabel").ifBlank { "$value%" }).joinToString("  "))
                    LinearProgressIndicator(progress = { (n / 100).toFloat().coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                }
                "Steps", "StatusList" -> items.forEachIndexed { i, item ->
                    val status = item.field("status")
                    val marker = if (type == "Steps") (i + 1).toString() else when (status) {
                        "ok" -> "✓"; "warn" -> "!"; "error" -> "×"; else -> "•"
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(marker, color = if (status == "error") colors.error else colors.primary)
                        Column(Modifier.weight(1f)) {
                            Text(item.field("title").ifEmpty { item.field("label") }, style = typography.titleSmall)
                            Caption(listOf("description","sub","meta").map { item.field(it) }.filter(String::isNotBlank).joinToString(" · "))
                        }
                        Text(item.field("value").ifEmpty { item.field("badge") }, Modifier.widthIn(max = 140.dp))
                    }
                }
                "Svg" -> {
                    val code = p.field("code")
                    if (code.isNotBlank()) RichContent(RichFormat.Svg, themedSvg(code, p.field("viewBox")))
                    Caption(p.objects("legend").joinToString(" · ") { it.field("label") })
                    Caption(p.field("caption"))
                }
                "Table" -> SpecTable(p)
                "Chart", "BarList", "SegmentedBar" -> SpecChart(type, p)
                "Accordion" -> {
                    var expanded by remember(id) {
                        mutableStateOf((p.array("defaultValue").map { it.scalar() } + p.field("defaultValue")).toSet())
                    }
                    items.forEach { item ->
                        val name = item.field("value")
                        TextButton({
                            expanded = if (name in expanded) expanded - name
                                else if (p.field("type") == "multiple") expanded + name else setOf(name)
                        }) { Text((if (name in expanded) "−  " else "+  ") + item.field("title")) }
                        if (name in expanded) {
                            if (item.field("content").isNotBlank()) Text(item.field("content"))
                            slots.array(name).forEach { Element(it.scalar()) }
                        }
                    }
                }
                "Tabs", "Segmented", "Select" -> {
                    Caption(label)
                    val choices = if (type == "Tabs") items else p.objects("options")
                    val initial = value.ifEmpty { p.field("defaultValue").ifBlank { choices.firstOrNull()?.field("value").orEmpty() } }
                    var local by remember(id, initial) { mutableStateOf(initial) }
                    val selected = if (binding.isEmpty()) local else initial
                    if (type == "Select") {
                        var open by remember(id) { mutableStateOf(false) }
                        Box {
                            OutlinedButton({ open = true }, enabled = choices.isNotEmpty()) {
                                Text(choices.firstOrNull { it.field("value") == selected }?.field("label")
                                    ?: p.field("placeholder").ifBlank { "请选择" })
                                Icon(Icons.Filled.ArrowDropDown, contentDescription = null)
                            }
                            DropdownMenu(open, { open = false }) {
                                choices.forEach { choice ->
                                    DropdownMenuItem(text = { Text(choice.field("label")) }, onClick = {
                                        local = choice.field("value")
                                        change(JsonPrimitive(local))
                                        open = false
                                    })
                                }
                            }
                        }
                    } else Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        choices.forEach { item ->
                            val key = item.field("value")
                            FilterChip(selected == key, { local = key; change(JsonPrimitive(key)) },
                                label = { Text(item.field("label")) })
                        }
                    }
                    key(selected) { slots.array(selected).forEach { Element(it.scalar()) } }
                }
                "Switch" -> {
                    var local by remember(id, p.field("checked")) { mutableStateOf(p.field("checked") == "true") }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(label, Modifier.weight(1f))
                        Switch(local, { local = it; change(JsonPrimitive(it)) })
                    }
                    Caption(p.field("description"))
                }
                "Input" -> {
                    val numeric = p.field("type") == "number"
                    var local by remember(id) { mutableStateOf(value) }
                    LaunchedEffect(value) { if (binding.isNotEmpty() && (!numeric || local.toDoubleOrNull() != value.toDoubleOrNull())) local = value }
                    OutlinedTextField(local, { input ->
                        local = input.take(4096)
                        change(if (numeric) local.toDoubleOrNull()?.takeIf(Double::isFinite)?.let(::JsonPrimitive) ?: JsonNull
                            else JsonPrimitive(local))
                    }, Modifier.fillMaxWidth(), label = { Text(label) }, placeholder = { Text(p.field("placeholder")) }, singleLine = true)
                }
                "Slider" -> {
                    val min = (p["min"].number() ?: 0.0).toFloat()
                    val max = (p["max"].number() ?: 100.0).toFloat()
                    if (min < max && (max - min).isFinite()) {
                        val step = (p["step"].number() ?: 1.0).toFloat().takeIf { it > 0 && it.isFinite() } ?: 1f
                        var local by remember(id, value) { mutableFloatStateOf((value.toFloatOrNull()?.takeIf(Float::isFinite) ?: min).coerceIn(min,max)) }
                        Text("$label  " + local.toString().removeSuffix(".0") + " " + p.field("unit"))
                        val intervals = (max - min) / step
                        Slider(local, { f ->
                            local = if (intervals.isFinite()) (min + kotlin.math.round((f - min) / step) * step).coerceIn(min, max) else f
                            change(JsonPrimitive(local))
                        }, valueRange = min..max, steps = if (intervals in 1f..101f) intervals.roundToInt() - 1 else 0)
                    }
                }
                "Button" -> ActionButton(node, p, values, edit)
            }
            Caption(p.field("help"))
            Caption(p.field("footnote"))
        }
    }
}

@Composable
private fun Caption(text: String) {
    if (text.isNotBlank()) Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun ActionButton(node: JsonObject, props: JsonObject, values: SpecValues, edit: (String, JsonElement) -> Unit) {
    val press = (node["on"] as? JsonObject)?.get("press") as? JsonObject ?: emptyProps
    val action = press.field("action")
    val params = press["params"] as? JsonObject ?: emptyProps
    val clipboard = LocalClipboard.current
    val uri = LocalUriHandler.current
    val scope = rememberCoroutineScope()
    val stage = LocalSpecPrompt.current
    var feedback by remember { mutableStateOf("") }
    val target = params.field("url").takeIf { it.startsWith("https://", true) || it.startsWith("http://", true) }
        ?.let { classifyWorkspaceLink(it) as? WorkspaceLink.External }
    val prompt = if (action == "sendPrompt") values.prompt(params) else ""
    val enabled = when (action) {
        "openUrl" -> target != null
        "copyText" -> "text" in params
        "sendPrompt" -> stage != null && prompt.isNotBlank()
        "setState" -> params.field("statePath").startsWith("/") && "value" in params
        else -> false
    }
    FilledTonalButton(onClick = {
        when (action) {
            "setState" -> edit(params.field("statePath"), values.resolve(params["value"]))
            "copyText" -> scope.launch {
                val text = values.resolve(params["text"]).scalar()
                clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("Memoh", text)))
                feedback = "已复制"
            }
            "openUrl" -> runCatching { uri.openUri(requireNotNull(target).url) }.onFailure { feedback = "无法打开链接" }
            "sendPrompt" -> {
                stage?.invoke(prompt)
                feedback = "已填入输入框"
            }
        }
    }, enabled = enabled && props.field("disabled") != "true") { Text(props.field("label")) }
    Caption(feedback)
}
