package dev.memoh.feature.chat

import dev.memoh.core.model.UIMessage
import dev.memoh.core.model.UITurn
import dev.memoh.feature.chat.components.isCompletedQuestion
import dev.memoh.feature.chat.components.toolResult
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

internal data class AssistantRenderItem(
    val key: String,
    val messages: List<UIMessage>,
    val lastIndex: Int,
) {
    val isProcess: Boolean get() = messages.all { it.isProcessMessage }
}

private val UIMessage.isProcessMessage: Boolean
    get() = type == UIMessage.TYPE_REASONING || type == UIMessage.TYPE_TOOL && !isCompletedQuestion(this) && !isScheduleNotice

internal val UIMessage.isScheduleNotice: Boolean
    get() = type == UIMessage.TYPE_TOOL && name == "notify_user" &&
        (toolResult(this)["status"] as? JsonPrimitive)?.contentOrNull in setOf("notified", "already_notified")

/** Text and decisions keep their place; only consecutive process steps are folded together. */
internal fun assistantRenderItems(turnId: String, messages: List<UIMessage>): List<AssistantRenderItem> {
    val keys = assistantBlockKeys(turnId, messages)
    val items = mutableListOf<AssistantRenderItem>()
    var processMessages: MutableList<UIMessage>? = null
    var processKey = ""
    var processLastIndex = -1
    fun finishProcess() {
        processMessages?.let { items += AssistantRenderItem(processKey, it.toList(), processLastIndex) }
        processMessages = null
    }
    messages.forEachIndexed { index, message ->
        if (message.type == UIMessage.TYPE_STATUS && message.content.isBlank() && message.name.isNullOrBlank()) return@forEachIndexed
        if (message.isProcessMessage) {
            val group = processMessages ?: mutableListOf<UIMessage>().also {
                processMessages = it
                processKey = keys[index]
            }
            group += message
            processLastIndex = index
        } else {
            finishProcess()
            items += AssistantRenderItem(keys[index], listOf(message), index)
        }
    }
    finishProcess()
    return items
}

/** The list and search navigation share the exact same row boundaries and keys. */
internal sealed interface TranscriptRow {
    val key: String
    val turnKey: String?
    data class Message(val turn: UITurn) : TranscriptRow {
        override val turnKey = turn.listKey
        override val key = "turn-$turnKey"
    }
    data class Block(val turn: UITurn, override val turnKey: String, val item: AssistantRenderItem,
        val firstIndex: Int, val last: Boolean) : TranscriptRow {
        override val key get() = item.key
    }
    data class Actions(val turn: UITurn, override val turnKey: String, override val key: String) : TranscriptRow
    data class Pending(val pending: PendingTurn) : TranscriptRow {
        override val turnKey: String? = null
        override val key = "pending-${pending.invocationId}"
    }
}

internal fun MutableList<TranscriptRow>.addAssistantRows(turn: UITurn, key: String) {
    val turnKey = turn.listKey
    val blocks = assistantRenderItems(key, turn.safeMessages)
    var first = 0
    blocks.forEachIndexed { index, item ->
        add(TranscriptRow.Block(turn, turnKey, item, first, index == blocks.lastIndex))
        first = item.lastIndex + 1
    }
    add(TranscriptRow.Actions(turn, turnKey, "assistant-$key:actions"))
}

internal fun historyRows(history: List<UITurn>): List<TranscriptRow> = buildList {
    val keys = assistantHistoryKeys(history)
    for (turn in history) {
        if (!turn.isAssistant || turn.safeMessages.isEmpty()) add(TranscriptRow.Message(turn))
        if (turn.isAssistant) addAssistantRows(turn, keys.getValue(turn.listKey))
    }
}
