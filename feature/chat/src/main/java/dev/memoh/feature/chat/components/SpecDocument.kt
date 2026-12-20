package dev.memoh.feature.chat.components

import java.text.NumberFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Currency
import java.util.Locale
import kotlinx.serialization.json.*

internal fun JsonElement?.scalar() = (this as? JsonPrimitive)?.contentOrNull.orEmpty()
internal fun JsonObject.field(name: String) = this[name].scalar()
internal fun JsonObject.array(name: String) = (this[name] as? JsonArray).orEmpty()
internal fun JsonObject.objects(name: String) = array(name).filterIsInstance<JsonObject>()
internal fun JsonElement?.number() = scalar().toDoubleOrNull()?.takeIf(Double::isFinite)
internal val emptyProps = JsonObject(emptyMap())

internal data class SpecDocument(val root: String, val elements: JsonObject, val state: JsonObject)

private val supported = setOf("Stack", "Grid", "Card", "Separator", "Text", "Metric", "Badge", "Callout",
    "Progress", "BarList", "SegmentedBar", "StatusList", "Steps", "Table", "Chart", "Svg", "Tabs",
    "Accordion", "Button", "Segmented", "Slider", "Input", "Select", "Switch")

private fun pointer(path: String): List<String> {
    val keys = path.removePrefix("/").split('/').map { it.replace("~1", "/").replace("~0", "~") }
    require(keys.size <= 24 && keys.all { it.isNotEmpty() && it != "__proto__" && it != "constructor" && it != "prototype" })
    return keys
}

private fun JsonElement.child(key: String): JsonElement? = when (this) {
    is JsonObject -> this[key]
    is JsonArray -> key.toIntOrNull()?.let { getOrNull(it) }
    else -> null
}

private fun JsonElement.patch(keys: List<String>, index: Int, op: String, value: JsonElement): JsonElement {
    val key = keys[index]
    val leaf = index == keys.lastIndex
    val next = if (leaf) value else (child(key) ?: emptyProps).patch(keys, index + 1, op, value)
    return when (this) {
        is JsonObject -> JsonObject(if (leaf && op == "remove") this - key else this + (key to next))
        is JsonArray -> JsonArray(toMutableList().apply {
            val i = if (key == "-") size else key.toInt()
            when {
                leaf && op == "add" -> add(i, next)
                leaf && op == "remove" -> removeAt(i)
                else -> set(i, next)
            }
        })
        else -> error("Invalid patch target")
    }
}

// Reject pathological nesting before the JSON reader or data class equality traverses it.
private fun shallowJson(line: String): Boolean {
    var depth = 0
    var quoted = false
    var escaped = false
    for (ch in line) {
        when {
            escaped -> escaped = false
            quoted && ch == '\\' -> escaped = true
            ch == '"' -> quoted = !quoted
            quoted -> continue
            ch == '[' || ch == '{' -> if (++depth > 48) return false
            ch == ']' || ch == '}' -> depth--
        }
    }
    return true
}

internal fun JsonObject.withinDisplayLimits(type: String): Boolean {
    if (array("items").size > 80 || array("options").size > 40 || array("series").size > 8 ||
        array("columns").size > 16 || array("rows").size > 80) return false
    return when (type) {
        "Accordion" -> objects("items").let { items -> items.distinctBy { it.field("value") }.size == items.size }
        "Chart" -> objects("series").all { it.array("data").size <= 80 }
        "BarList" -> objects("items").all { it.array("values").size <= 8 }
        else -> true
    }
}

// Parse only completed lines and keep the previous immutable tree between streaming revisions.
internal class SpecCompiler {
    private var prefix = ""
    private var tree = emptyProps
    private var patches = 0

    fun update(source: String, streaming: Boolean): SpecDocument? {
        if (source.length > 196_608) return null
        if (!source.startsWith(prefix)) {
            prefix = ""
            tree = emptyProps
            patches = 0
        }
        var nextTree = tree
        var nextCount = patches
        var offset = prefix.length
        while (offset < source.length) {
            val end = source.indexOf('\n', offset).let { if (it < 0) source.length else it }
            val line = source.substring(offset, end).trim()
            if (line.isNotEmpty() && !line.startsWith("//")) {
                val result = runCatching {
                    require(nextCount < 512 && shallowJson(line))
                    val patch = Json.parseToJsonElement(line).jsonObject
                    val path = patch.field("path")
                    require(path.startsWith('/'))
                    val keys = pointer(path)
                    require(keys.first() in listOf("root", "state", "elements"))
                    val op = patch.field("op")
                    require(op == "add" || op == "replace" || op == "remove")
                    val value = if (op == "remove") JsonNull else requireNotNull(patch["value"])
                    nextTree.patch(keys, 0, op, value).jsonObject
                }
                if (result.isFailure) {
                    // CommonMark can synthesize a newline for a partial final line.
                    if (streaming && end >= source.lastIndex) break
                    return null
                }
                nextTree = result.getOrThrow()
                nextCount++
            }
            offset = (end + 1).coerceAtMost(source.length)
        }
        // Advance the cursor and its tree together. A malformed revision cannot
        // leave partially applied patches behind for an unrelated next block.
        tree = nextTree
        patches = nextCount
        prefix = source.substring(0, offset)
        val nodes = tree["elements"] as? JsonObject ?: return null
        val root = tree.field("root").ifBlank { nodes.keys.singleOrNull().orEmpty() }
        if (root !in nodes || nodes.size > 160) return null
        // Cap expanded work too. A tiny graph can reference a subtree exponentially often.
        val ancestors = mutableSetOf<String>()
        var edges = 0
        var cells = 0
        var diagrams = 0
        fun valid(key: String, depth: Int): Boolean {
            if (depth > 16 || ++edges > 256) return false
            val node = nodes[key] as? JsonObject ?: return streaming
            val type = node.field("type")
            if (!ancestors.add(key) || type !in supported) return false
            val props = node["props"] as? JsonObject ?: emptyProps
            if (!props.withinDisplayLimits(type)) return false
            if (type == "Svg" && ++diagrams > 4) return false
            cells += props.array("items").size + props.array("rows").size * props.array("columns").size
            if (cells > 1_600) return false
            val slots = node["slots"] as? JsonObject
            val validChildren = node.array("children").all { valid(it.scalar(), depth + 1) } &&
                slots.orEmpty().values.all { group ->
                    group is JsonArray && group.all { valid(it.scalar(), depth + 1) }
                }
            ancestors.remove(key)
            return validChildren
        }
        if (!valid(root, 0)) return null
        return SpecDocument(root, nodes, tree["state"] as? JsonObject ?: emptyProps)
    }
}

private val templateToken = Regex("""\$\{([^}]+)\}|\{\{([^}]+)\}\}""")
private fun JsonObject.lookup(path: String): JsonElement? = runCatching {
    pointer(path.trim().removePrefix("/state/")).fold<String, JsonElement?>(this) { node, key -> node?.child(key) }
}.getOrNull()

internal fun JsonObject.withValue(path: String, value: JsonElement): JsonObject =
    runCatching { patch(pointer(path), 0, "replace", value).jsonObject }.getOrDefault(this)

internal class SpecValues(private val state: JsonObject) {
    private fun template(text: String, used: MutableSet<String>? = null): String {
        val out = StringBuilder()
        var start = 0
        for (match in templateToken.findAll(text)) {
            val path = match.groupValues[1].ifEmpty { match.groupValues[2] }.trim()
            used?.add(path.removePrefix("/"))
            out.append(text, start, match.range.first).append(state.lookup(path).scalar())
            if (out.length > 16_384) return ""
            start = match.range.last + 1
        }
        return out.append(text, start, text.length).toString()
    }

    fun prompt(params: JsonObject): String {
        val used = mutableSetOf<String>()
        val message = template(params.field("prompt"), used).trim()
        val paths = params.array("statePaths").map { it.scalar().removePrefix("/") }
            .ifEmpty { if (params.field("includeState") == "true") state.keys.toList() else emptyList() }
        return buildString {
            append(message)
            for (path in paths) {
                if (length > 16_384) break
                val value = state.lookup(path).scalar()
                if (used.add(path) && value.isNotEmpty()) append("\n- $path: $value")
            }
        }.trim().take(16_384).takeUnless { it.startsWith("/") }.orEmpty()
    }

    private fun compare(op: String, a: JsonElement, b: JsonElement): Boolean {
        if (op == "eq" || op == "neq") return (a == b || a.number() != null && a.number() == b.number() &&
            (a as? JsonPrimitive)?.isString == (b as? JsonPrimitive)?.isString) == (op == "eq")
        val left = a.number() ?: return false
        val right = b.number() ?: return false
        return when (op) {
            "lt" -> left < right
            "lte" -> left <= right
            "gt" -> left > right
            "gte" -> left >= right
            else -> false
        }
    }

    fun visible(rule: JsonElement?, depth: Int = 0): Boolean {
        if (depth > 24) return false
        if (rule !is JsonObject) return rule == null || rule.scalar() == "true"
        val result = when {
            "\$and" in rule -> rule.array("\$and").all { visible(it, depth + 1) }
            "\$or" in rule -> rule.array("\$or").any { visible(it, depth + 1) }
            else -> {
                val op = rule.keys.firstOrNull { it in comparisons }
                val value = resolve(rule, depth + 1)
                if (op != null) compare(op, value, resolve(rule[op], depth + 1))
                else value.scalar().let { it.isNotEmpty() && it != "false" && it != "0" }
            }
        }
        return result != (rule.field("not") == "true")
    }

    fun resolve(value: JsonElement?, depth: Int = 0): JsonElement {
        if (depth > 24 || value == null) return JsonNull
        if (value is JsonArray) return JsonArray(value.map { resolve(it, depth + 1) })
        if (value !is JsonObject) return value
        fun arg(name: String) = resolve(value[name], depth + 1)
        return when {
            "\$state" in value || "\$bindState" in value ->
                state.lookup((value["\$state"] ?: value["\$bindState"]).scalar()) ?: JsonNull
            "\$template" in value -> JsonPrimitive(template(value.field("\$template")))
            "\$concat" in value -> JsonPrimitive(buildString {
                for (item in value.array("\$concat")) {
                    if (length > 16_384) break
                    append(resolve(item, depth + 1).scalar())
                }
            })
            "\$cond" in value -> arg(if (visible(value["\$cond"], depth + 1)) "\$then" else "\$else")
            "\$cmp" in value -> {
                val ok = compare(value.field("\$cmp"), arg("a"), arg("b"))
                if ("\$then" in value || "\$else" in value) arg(if (ok) "\$then" else "\$else") else JsonPrimitive(ok)
            }
            "\$math" in value -> {
                val a = arg("a").number() ?: return JsonNull
                val b = arg("b").number() ?: Double.NaN
                val n = when (value.field("\$math")) {
                    "add" -> a + b
                    "subtract" -> a - b
                    "multiply" -> a * b
                    "divide" -> a / b
                    "mod" -> a % b
                    "min" -> minOf(a,b)
                    "max" -> maxOf(a,b)
                    "abs" -> kotlin.math.abs(a)
                    "round" -> kotlin.math.floor(a + 0.5)
                    "floor" -> kotlin.math.floor(a)
                    "ceil" -> kotlin.math.ceil(a)
                    else -> return JsonNull
                }
                if (!n.isFinite()) JsonNull else if (n == n.toLong().toDouble()) JsonPrimitive(n.toLong()) else JsonPrimitive(n)
            }
            "\$format" in value -> {
                val raw = arg("value")
                val locale = value.field("locale").takeIf { it.isNotBlank() }?.let(Locale::forLanguageTag) ?: Locale.getDefault()
                if (value.field("\$format") == "date") {
                    return runCatching {
                        val date = raw.number()?.let { Instant.ofEpochMilli(it.toLong()).atZone(ZoneId.systemDefault()).toLocalDate() }
                            ?: LocalDate.parse(raw.scalar().substringBefore('T'))
                        JsonPrimitive(DateTimeFormatter.ofLocalizedDate(FormatStyle.SHORT).withLocale(locale).format(date))
                    }.getOrDefault(raw)
                }
                val number = raw.number() ?: return JsonNull
                val options = value["options"] as? JsonObject ?: emptyProps
                val formatter = when (value.field("\$format")) {
                    "currency" -> NumberFormat.getCurrencyInstance(locale).apply {
                        val code = value.field("currency").ifBlank { options.field("currency") }
                        runCatching { Currency.getInstance(when (code) {
                            "RMB", "¥", "元", "￥" -> "CNY"
                            "$" -> "USD"
                            else -> code
                        }) }.getOrNull()?.let { currency = it }
                    }
                    "percent" -> NumberFormat.getPercentInstance(locale)
                    "number" -> NumberFormat.getNumberInstance(locale)
                    else -> return arg("value")
                }
                options["maximumFractionDigits"].number()?.let { formatter.maximumFractionDigits = it.toInt().coerceIn(0,10) }
                options["minimumFractionDigits"].number()?.let { formatter.minimumFractionDigits = it.toInt().coerceIn(0,10) }
                JsonPrimitive(formatter.format(number))
            }
            else -> JsonObject(value.mapValues { resolve(it.value, depth + 1) })
        }
    }

    private companion object {
        val comparisons = setOf("eq", "neq", "lt", "lte", "gt", "gte")
    }
}
