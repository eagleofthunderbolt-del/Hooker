package com.hooker

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Explicitly armed, bounded DeepSeek diagnostic. Reads raw text only within the
 * last three direct children of the unique message-list container. It does not
 * classify senders and its output is not delivery-acceptance evidence.
 */
internal data class DiagnosticBounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val isEmpty: Boolean get() = right <= left || bottom <= top

    fun relativeTo(parent: DiagnosticBounds): DiagnosticBounds =
        DiagnosticBounds(left - parent.left, top - parent.top, right - parent.left, bottom - parent.top)

    /** Candidate geometry only. This deliberately does not infer a sender role. */
    fun horizontalPositionCandidate(root: DiagnosticBounds): String {
        if (isEmpty || root.isEmpty) return "UNAVAILABLE"
        val midpoint = root.left + (root.right - root.left) / 2
        return when {
            right < midpoint -> "LEFT_OF_ROOT_CENTER"
            left > midpoint -> "RIGHT_OF_ROOT_CENTER"
            else -> "CROSSES_ROOT_CENTER"
        }
    }
}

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
    private const val ROLE_DESCRIPTION_KEY = "AccessibilityNodeInfo.roleDescription"
    private const val MAX_ROLE_LENGTH = 160

    private data class AncestorRecord(
        val path: List<Int>,
        val className: String,
        val viewId: String?,
        val screenBounds: DiagnosticBounds,
        val relativeBounds: DiagnosticBounds,
        val clickable: Boolean,
        val focusable: Boolean,
        val accessibilityRole: String?
    ) {
        val pathLabel: String get() = if (path.isEmpty()) "root" else path.joinToString(".")
    }
    private data class TextRecord(
        val path: List<Int>,
        val className: String, val viewId: String?,
        val screenBounds: DiagnosticBounds, val relativeBounds: DiagnosticBounds,
        val visible: Boolean, val text: String,
        val ancestors: List<AncestorRecord>
    ) {
        val pathLabel: String get() = if (path.isEmpty()) "root" else path.joinToString(".")
    }
    private data class WalkState(
        val records: MutableList<TextRecord> = mutableListOf(),
        var visited: Int = 0, var failure: String = "NONE"
    )
    private data class SearchState(var visited: Int = 0, var failure: String = "NONE")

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

            val rootBounds = Rect().also(root::getBoundsInScreen).toDiagnosticBounds()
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
                    val messageBounds = Rect().also(message::getBoundsInScreen).toDiagnosticBounds()
                    val walk = WalkState()
                    collectText(message, messageBounds, emptyList(), emptyList(), walk)
                    if (walk.failure != "NONE") {
                        complete = false
                        out.appendLine("MESSAGE_CHILD index=$index captureStatus=INCOMPLETE_${walk.failure}")
                        break
                    }

                    out.appendLine(
                        "MESSAGE_CHILD index=$index class=${message.className ?: "null"} " +
                            "viewId=${message.viewIdResourceName ?: "null"} " +
                            "bounds=${bounds(messageBounds)} " +
                            "horizontalPositionCandidate=${messageBounds.horizontalPositionCandidate(rootBounds)}"
                    )
                    val commonAncestor = commonTextAncestor(walk.records)
                    if (commonAncestor == null) {
                        out.appendLine("TEXT_COMMON_ANCESTOR status=NO_EXPOSED_TEXT")
                    } else {
                        out.appendLine(
                            "TEXT_COMMON_ANCESTOR path=${commonAncestor.pathLabel} " +
                                "class=${commonAncestor.className} viewId=${commonAncestor.viewId ?: "null"} " +
                                "screenBounds=${bounds(commonAncestor.screenBounds)} " +
                                "relativeBounds=${bounds(commonAncestor.relativeBounds)} " +
                                "clickable=${commonAncestor.clickable} focusable=${commonAncestor.focusable} " +
                                "accessibilityRole=${commonAncestor.accessibilityRole ?: "UNAVAILABLE"} " +
                                "basis=LOWEST_COMMON_ANCESTOR_OF_EXPOSED_TEXT_NODES"
                        )
                    }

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
                        for (ancestor in record.ancestors) {
                            out.appendLine(
                                "TEXT_NODE_ANCESTOR path=${ancestor.pathLabel} " +
                                    "class=${ancestor.className} viewId=${ancestor.viewId ?: "null"} " +
                                    "screenBounds=${bounds(ancestor.screenBounds)} " +
                                    "relativeBounds=${bounds(ancestor.relativeBounds)} " +
                                    "clickable=${ancestor.clickable} focusable=${ancestor.focusable} " +
                                    "accessibilityRole=${ancestor.accessibilityRole ?: "UNAVAILABLE"}"
                            )
                        }
                        out.appendLine(
                            "TEXT_NODE path=${record.pathLabel} class=${record.className} " +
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
        node: AccessibilityNodeInfo, messageBounds: DiagnosticBounds,
        path: List<Int>, parentAncestors: List<AncestorRecord>, state: WalkState
    ) {
        if (state.failure != "NONE") return
        if (path.size > MAX_TEXT_DEPTH) { state.failure = "TEXT_DEPTH_LIMIT"; return }
        if (state.visited >= MAX_TEXT_NODES_PER_MESSAGE) { state.failure = "TEXT_NODE_LIMIT"; return }
        state.visited++
        try {
            val screen = Rect().also(node::getBoundsInScreen).toDiagnosticBounds()
            val currentAncestor = AncestorRecord(
                path = path,
                className = node.className?.toString() ?: "null",
                viewId = node.viewIdResourceName,
                screenBounds = screen,
                relativeBounds = screen.relativeTo(messageBounds),
                clickable = node.isClickable,
                focusable = node.isFocusable,
                accessibilityRole = try {
                    node.extras.getCharSequence(ROLE_DESCRIPTION_KEY)?.toString()?.take(MAX_ROLE_LENGTH)
                } catch (_: Exception) {
                    null
                }
            )
            val ancestors = parentAncestors + currentAncestor
            val ownText = node.text?.toString()
            if (!ownText.isNullOrBlank()) {
                state.records += TextRecord(
                    path, currentAncestor.className, currentAncestor.viewId,
                    screen, screen.relativeTo(messageBounds), node.isVisibleToUser, ownText, ancestors
                )
            }
            for (i in 0 until node.childCount) {
                if (state.visited >= MAX_TEXT_NODES_PER_MESSAGE) {
                    state.failure = "TEXT_NODE_LIMIT"; return
                }
                val child = try { node.getChild(i) } catch (_: Exception) { null }
                if (child == null) { state.failure = "TEXT_CHILD_UNAVAILABLE"; return }
                try { collectText(child, messageBounds, path + i, ancestors, state) }
                finally { safeRecycle(child) }
                if (state.failure != "NONE") return
            }
        } catch (_: Exception) { state.failure = "TEXT_TRAVERSAL_EXCEPTION" }
    }

    private fun commonTextAncestor(records: List<TextRecord>): AncestorRecord? {
        val path = commonAncestorPath(records.map { it.path }) ?: return null
        return records.firstOrNull()?.ancestors?.lastOrNull { it.path == path }
    }

    private fun Rect.toDiagnosticBounds() = DiagnosticBounds(left, top, right, bottom)

    private fun bounds(rect: DiagnosticBounds): String =
        "[${rect.left},${rect.top},${rect.right},${rect.bottom}]"

    private fun safeRecycle(node: AccessibilityNodeInfo) {
        try { node.recycle() } catch (_: Exception) { }
    }
}


/** Returns the deepest shared path prefix, or null when no paths were supplied. */
internal fun commonAncestorPath(paths: List<List<Int>>): List<Int>? {
    if (paths.isEmpty()) return null
    val first = paths.first()
    var commonLength = first.size
    for (path in paths.drop(1)) {
        commonLength = minOf(commonLength, path.size)
        var index = 0
        while (index < commonLength && first[index] == path[index]) index++
        commonLength = index
    }
    return first.take(commonLength)
}
