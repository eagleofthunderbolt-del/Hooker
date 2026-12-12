package com.hooker

import android.view.accessibility.AccessibilityNodeInfo
import java.util.Locale

/**
 * Extracts text only from the final direct message child of DeepSeek's unique
 * chat_message_list. Tree traversal is used only to locate that container; no
 * text is read outside the selected final message subtree.
 */
internal object ExtractionEngine {
    private const val SOURCE_PACKAGE = "com.deepseek.chat"
    private const val MESSAGE_LIST_ID = "chat_message_list"
    private const val MAX_SEARCH_NODES = 5_000
    private const val MAX_SEARCH_DEPTH = 40
    private const val MAX_TEXT_NODES = 2_000
    private const val MAX_MESSAGE_CHARS = 20_000

    private val thinkingArtifact = Regex("(?i)^Thought for \\d+ seconds?$")
    private val uiArtifacts = setOf(
        "copy",
        "read aloud",
        "regenerate",
        "good response",
        "bad response",
        "share",
        "edit",
        "retry",
        "stop generating"
    )

    private class SearchState {
        var visited = 0
        var incomplete = false
    }

    private class TextState {
        var visited = 0
        var incomplete = false
    }

    fun extractLatestAssistantMessage(root: AccessibilityNodeInfo?): String? {
        if (root == null || root.packageName?.toString() != SOURCE_PACKAGE) return null

        val lists = mutableListOf<AccessibilityNodeInfo>()
        val search = SearchState()
        collectMessageLists(root, lists, 0, search)

        // A truncated search cannot establish that the container is unique.
        if (search.incomplete || lists.size != 1) {
            lists.forEach { it.recycle() }
            return null
        }

        val messageList = lists.single()
        try {
            if (!messageList.isVisibleToUser || messageList.childCount == 0) return null

            // Use exactly the final direct child. Do not silently fall back to an
            // older message if the last child is a spacer, status row, or empty.
            val lastIndex = messageList.childCount - 1
            val message = try {
                messageList.getChild(lastIndex)
            } catch (_: Exception) {
                null
            } ?: return null

            try {
                val blocks = mutableListOf<String>()
                val textState = TextState()
                collectLeafText(message, blocks, 0, textState)

                // Partial extraction is unsafe: fail closed on any traversal limit
                // or unavailable child rather than transferring an incomplete reply.
                if (textState.incomplete) return null

                val cleaned = cleanMessageText(blocks)
                if (cleaned.isBlank() || cleaned.length > MAX_MESSAGE_CHARS) return null
                return cleaned
            } finally {
                message.recycle()
            }
        } finally {
            messageList.recycle()
        }
    }

    private fun collectMessageLists(
        node: AccessibilityNodeInfo,
        matches: MutableList<AccessibilityNodeInfo>,
        depth: Int,
        state: SearchState
    ) {
        if (matches.size > 1) return
        if (depth > MAX_SEARCH_DEPTH || state.visited >= MAX_SEARCH_NODES) {
            state.incomplete = true
            return
        }
        state.visited++

        try {
            val id = node.viewIdResourceName
            if (id == MESSAGE_LIST_ID || id == "$SOURCE_PACKAGE:id/$MESSAGE_LIST_ID") {
                matches += AccessibilityNodeInfo.obtain(node)
                if (matches.size > 1) return
            }

            for (index in 0 until node.childCount) {
                if (matches.size > 1) return
                if (state.visited >= MAX_SEARCH_NODES) {
                    state.incomplete = true
                    return
                }
                val child = try {
                    node.getChild(index)
                } catch (_: Exception) {
                    null
                }
                if (child == null) {
                    state.incomplete = true
                    continue
                }
                try {
                    collectMessageLists(child, matches, depth + 1, state)
                } finally {
                    child.recycle()
                }
            }
        } catch (_: Exception) {
            state.incomplete = true
        }
    }

    private fun collectLeafText(
        node: AccessibilityNodeInfo,
        output: MutableList<String>,
        depth: Int,
        state: TextState
    ) {
        if (depth > MAX_SEARCH_DEPTH || state.visited >= MAX_TEXT_NODES) {
            state.incomplete = true
            return
        }
        state.visited++

        val initialSize = output.size
        try {
            for (index in 0 until node.childCount) {
                if (state.visited >= MAX_TEXT_NODES) {
                    state.incomplete = true
                    return
                }
                val child = try {
                    node.getChild(index)
                } catch (_: Exception) {
                    null
                }
                if (child == null) {
                    state.incomplete = true
                    continue
                }
                try {
                    collectLeafText(child, output, depth + 1, state)
                } finally {
                    child.recycle()
                }
            }

            if (output.size == initialSize) {
                val text = node.text?.toString()
                if (!text.isNullOrBlank()) output += text
            }
        } catch (_: Exception) {
            state.incomplete = true
        }
    }

    private fun cleanMessageText(blocks: List<String>): String {
        val retainedLines = blocks.flatMap { it.split('\\n') }.filterNot { line ->
            val normalized = line.trim().lowercase(Locale.ROOT)
            normalized in uiArtifacts || thinkingArtifact.matches(line.trim())
        }
        return retainedLines.joinToString("\\n")
            .replace(Regex("\\n{3,}"), "\\n\\n")
            .trim()
    }
}
