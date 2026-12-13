package com.hooker

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Explicitly armed, bounded DeepSeek diagnostic. Reads raw text only within the
 * last three direct children of the unique message-list container. It does not
 * classify senders and its output is not delivery-acceptance evidence.
 */
internal object LastMessageDumper {
    private const val DEFAULT_TARGET_PACKAGE = "com.deepseek.chat"
    private const val MESSAGE_LIST_ID = "chat_message_list"
    private const val MAX_SEARCH_NODES = 5_000
    private const val MAX_SEARCH_DEPTH = 40
    private const val MAX_TEXT_NODES_PER_MESSAGE = 500
    private const val MAX_TEXT_DEPTH = 40
    private const val MAX_CHARS_PER_MESSAGE = 8_000
    private const val MAX_TOTAL_CHARS = 20_000
    private const val MESSAGE_COUNT = 3

    private data class TextRecord(
        val path: String, val className: String, val viewId: String?,
        val screenBounds: Rect, val relativeBounds: Rect,
        val visible: Boolean, val text: String
    )
    private data class WalkState(
        val records: MutableList<TextRecord> = mutableListOf(),
        var visited: Int = 0, var failure: String = "NONE"
    )
    private data class SearchState(var visited: Int = 0, var failure: String = "NONE")

    /** Geometry is emitted only as candidate evidence. No sender role is inferred. */
    internal fun horizontalPositionCandidate(message: Rect, root: Rect): String {
        if (message.isEmpty || root.isEmpty) return "UNAVAILABLE"
        val midpoint = root.centerX()
        return when {
            message.right < midpoint -> "LEFT_OF_ROOT_CENTER"
            message.left > midpoint -> "RIGHT_OF_ROOT_CENTER"
            else -> "CROSSES_ROOT_CENTER"
        }
    }

    internal fun relativeBounds(message: Rect, node: Rect): Rect =
        Rect(node.left - message.left, node.top - message.top,
            node.right - message.left, node.bottom - message.top)

    fun dump(
        packageName: String, root: AccessibilityNodeInfo?,
        expectedPackage: String = DEFAULT_TARGET_PACKAGE,
        messageListId: String = MESSAGE_LIST_ID
    ): String? {
        if (packageName != expectedPackage || root == null ||
            root.packageName?.toString() != expectedPackage
        ) return null

        val containers = mutableListOf<AccessibilityNodeInfo>()
        val search = SearchState()
        findMessageLists(root, containers, 0, search, expectedPackage, messageListId)
        if (search.failure != "NONE" || containers.size != 1) {
            containers.forEach(::safeRecycle)
            return null
        }

        val container = containers.single()
        try {
            if (!container.isVisibleToUser || container.childCount == 0) return null
            val first = (container.childCount - MESSAGE_COUNT).coerceAtLeast(0)
            val selectedCount = container.childCount - first
            if (selectedCount !in 1..MESSAGE_COUNT) return null

            val rootBounds = Rect().also(root::getBoundsInScreen)
            val out = StringBuilder()
            var totalChars = 0
            var complete = true
            out.appendLine("HOOKER_LAST_MESSAGES_BEGIN")
            out.appendLine("package=$packageName")
            out.appendLine("containerId=$messageListId")
            out.appendLine("selectedDirectChildren=$selectedCount")
            out.appendLine("senderClassification=NOT_PERFORMED")
            out.appendLine("horizontalPosition=CANDIDATE_EVIDENCE_ONLY")
            out.appendLine("privacy=raw node.text only inside selected message subtrees")

            for (index in first until container.childCount) {
                if (totalChars >= MAX_TOTAL_CHARS) {
                    complete = false
                    out.appendLine("captureStatus=INCOMPLETE_TOTAL_CHARACTER_LIMIT")
                    break
                }
                val message = try { container.getChild(index) } catch (_: Exception) { null }
                if (message == null) {
                    complete = false
                    out.appendLine("MESSAGE_CHILD index=$index captureStatus=INCOMPLETE_CHILD_UNAVAILABLE")
                    break
                }
                try {
                    val messageBounds = Rect().also(message::getBoundsInScreen)
                    val walk = WalkState()
                    collectText(message, messageBounds, emptyList(), walk)
                    if (walk.failure != "NONE") {
                        complete = false
                        out.appendLine("MESSAGE_CHILD index=$index captureStatus=INCOMPLETE_${walk.failure}")
                        break
                    }

                    out.appendLine(
                        "MESSAGE_CHILD index=$index class=${message.className ?: "null"} " +
                            "viewId=${message.viewIdResourceName ?: "null"} " +
                            "bounds=${bounds(messageBounds)} " +
                            "horizontalPositionCandidate=${horizontalPositionCandidate(messageBounds, rootBounds)}"
                    )
                    var messageChars = 0
                    for (record in walk.records) {
                        if (totalChars >= MAX_TOTAL_CHARS || messageChars >= MAX_CHARS_PER_MESSAGE) {
                            complete = false
                            out.appendLine("messageTextStatus=TRUNCATED_CHARACTER_LIMIT")
                            break
                        }
                        val allowed = minOf(record.text.length,
                            MAX_CHARS_PER_MESSAGE - messageChars,
                            MAX_TOTAL_CHARS - totalChars)
                        if (allowed <= 0) {
                            complete = false
                            out.appendLine("messageTextStatus=TRUNCATED_CHARACTER_LIMIT")
                            break
                        }
                        out.appendLine(
                            "TEXT_NODE path=${record.path} class=${record.className} " +
                                "viewId=${record.viewId ?: "null"} visible=${record.visible} " +
                                "screenBounds=${bounds(record.screenBounds)} " +
                                "relativeBounds=${bounds(record.relativeBounds)}"
                        )
                        out.appendLine("TEXT_BEGIN")
                        out.append(record.text.take(allowed))
                        out.appendLine()
                        out.appendLine("TEXT_END")
                        totalChars += allowed
                        messageChars += allowed
                        if (allowed < record.text.length) {
                            complete = false
                            out.appendLine("messageTextStatus=TRUNCATED_TEXT_NODE")
                            break
                        }
                    }
                    if (walk.records.isEmpty()) out.appendLine("messageTextStatus=NO_NODE_TEXT_EXPOSED")
                    out.appendLine("visitedSubtreeNodes=${walk.visited}")
                    out.appendLine("MESSAGE_CHILD_END")
                    if (!complete) break
                } finally {
                    safeRecycle(message)
                }
            }

            out.appendLine("captureStatus=${if (complete) "COMPLETE" else "INCOMPLETE"}")
            out.appendLine("senderClassification=NOT_PERFORMED")
            out.appendLine("capturedTextChars=$totalChars")
            out.appendLine("HOOKER_LAST_MESSAGES_END")
            return out.toString()
        } finally {
            safeRecycle(container)
        }
    }

    private fun findMessageLists(
        node: AccessibilityNodeInfo, matches: MutableList<AccessibilityNodeInfo>,
        depth: Int, state: SearchState, expectedPackage: String, messageListId: String
    ) {
        if (state.failure != "NONE" || matches.size > 1) return
        if (depth > MAX_SEARCH_DEPTH) { state.failure = "SEARCH_DEPTH_LIMIT"; return }
        if (state.visited >= MAX_SEARCH_NODES) { state.failure = "SEARCH_NODE_LIMIT"; return }
        state.visited++
        try {
            val id = node.viewIdResourceName
            if (id == messageListId || id == "$expectedPackage:id/$messageListId") {
                matches += AccessibilityNodeInfo.obtain(node)
                if (matches.size > 1) return
            }
            for (i in 0 until node.childCount) {
                if (matches.size > 1) return
                val child = try { node.getChild(i) } catch (_: Exception) { null }
                if (child == null) { state.failure = "SEARCH_CHILD_UNAVAILABLE"; return }
                try {
                    findMessageLists(child, matches, depth + 1, state, expectedPackage, messageListId)
                } finally { safeRecycle(child) }
                if (state.failure != "NONE") return
            }
        } catch (_: Exception) { state.failure = "SEARCH_TRAVERSAL_EXCEPTION" }
    }

    private fun collectText(
        node: AccessibilityNodeInfo, messageBounds: Rect,
        path: List<Int>, state: WalkState
    ) {
        if (state.failure != "NONE") return
        if (path.size > MAX_TEXT_DEPTH) { state.failure = "TEXT_DEPTH_LIMIT"; return }
        if (state.visited >= MAX_TEXT_NODES_PER_MESSAGE) { state.failure = "TEXT_NODE_LIMIT"; return }
        state.visited++
        try {
            val ownText = node.text?.toString()
            if (!ownText.isNullOrBlank()) {
                val screen = Rect().also(node::getBoundsInScreen)
                state.records += TextRecord(
                    if (path.isEmpty()) "root" else path.joinToString("."),
                    node.className?.toString() ?: "null", node.viewIdResourceName,
                    screen, relativeBounds(messageBounds, screen), node.isVisibleToUser, ownText
                )
            }
            for (i in 0 until node.childCount) {
                if (state.visited >= MAX_TEXT_NODES_PER_MESSAGE) {
                    state.failure = "TEXT_NODE_LIMIT"; return
                }
                val child = try { node.getChild(i) } catch (_: Exception) { null }
                if (child == null) { state.failure = "TEXT_CHILD_UNAVAILABLE"; return }
                try { collectText(child, messageBounds, path + i, state) }
                finally { safeRecycle(child) }
                if (state.failure != "NONE") return
            }
        } catch (_: Exception) { state.failure = "TEXT_TRAVERSAL_EXCEPTION" }
    }

    private fun bounds(rect: Rect): String =
        "[${rect.left},${rect.top},${rect.right},${rect.bottom}]"

    private fun safeRecycle(node: AccessibilityNodeInfo) {
        try { node.recycle() } catch (_: Exception) { }
    }
}
