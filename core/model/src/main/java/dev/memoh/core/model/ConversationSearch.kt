package dev.memoh.core.model

data class ConversationMatch(val turnKey: String, val messageIndex: Int?, val label: String, val snippet: String)
data class ConversationSummary(val count: Int, val last: ConversationMatch)

private val whitespace = Regex("\\s+")

private fun match(turn: UITurn, index: Int?, source: String, offset: Int, length: Int): ConversationMatch {
    val label = if (turn.isUser) "我" else if (turn.isAssistant) "助手" else "消息"
    val from = (offset - 35).coerceAtLeast(0)
    val to = (offset + length + 65).coerceAtMost(source.length)
    val excerpt = source.substring(from, to).replace(whitespace, " ").trim()
    return ConversationMatch(turn.listKey, index, label,
        (if (from > 0) "…" else "") + excerpt + if (to < source.length) "…" else "")
}

/** A body and its attachments contribute at most one match, in display order. */
private inline fun scan(
    turns: List<UITurn>, term: String, crossinline found: (UITurn, Int?, String, Int) -> Unit,
) {
    if (term.isEmpty()) return
    for (turn in turns) {
        val messages = turn.safeMessages
        for (index in -1 until messages.size) {
            val message = messages.getOrNull(index)
            val body = message?.content ?: turn.text
            val offset = body?.indexOf(term, ignoreCase = true) ?: -1
            if (offset >= 0) {
                found(turn, index.takeIf { it >= 0 }, body!!, offset)
                continue
            }
            val attachments = if (message == null) turn.attachments else message.attachments
            for (file in attachments ?: continue) {
                val source = if (file.name == null) file.path ?: continue
                    else if (file.path == null) file.name else "${file.name} ${file.path}"
                val hit = source.indexOf(term, ignoreCase = true)
                if (hit >= 0) {
                    found(turn, index.takeIf { it >= 0 }, source, hit)
                    break
                }
            }
        }
    }
}

/** Search locally available message text and attachment names; no remote history is implied. */
fun searchTurns(turns: List<UITurn>, query: String): List<ConversationMatch> {
    val term = query.trim()
    return buildList {
        scan(turns, term) { turn, index, source, offset -> add(match(turn, index, source, offset, term.length)) }
    }
}

/** The offline list displays only the last snippet, even for very common queries. */
fun summarizeTurns(turns: List<UITurn>, query: String): ConversationSummary? {
    val term = query.trim()
    var count = 0
    var last: UITurn? = null
    var index: Int? = null
    var source = ""
    var offset = 0
    scan(turns, term) { turn, messageIndex, text, start ->
        count++
        last = turn
        index = messageIndex
        source = text
        offset = start
    }
    return last?.let { ConversationSummary(count, match(it, index, source, offset, term.length)) }
}
