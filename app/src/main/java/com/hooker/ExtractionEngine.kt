package com.hooker

import android.view.accessibility.AccessibilityNodeInfo

/**
 * Extracts the latest text-bearing direct child from DeepSeek's message list.
 * Only node.text inside the uniquely identified message-list subtree is read.
 */
internal object ExtractionEngine {
    private const val SOURCE_PACKAGE = "com.deepseek.chat"
    private const val MESSAGE_LIST_ID = "chat_message_list"
    private const val MAX_SEARCH_NODES = 5_000
    private const val MAX_SEARCH_DEPTH = 40
    private const val MAX_TEXT_NODES = 2_000
    private const val MAX_MESSAGE_CHARS = 50_000

    private val thinkingArtifact = Regex("(?im)^[ \\t]*Thought for \\d+ seconds?[ \\t]*$")

    fun extractLatestAssistantMessage(root: AccessibilityNodeInfo?): String? {
        if (root == null || root.packageName?.toString() != SOURCE_PACKAGE) return null

        val lists = mutableListOf<AccessibilityNodeInfo>()
        val searchBudget = intArrayOf(MAX_SEARCH_NODES)
        collectMessageLists(root, lists, 0, searchBudget)
        if (lists.size != 1) {
            lists.forEach { it.recycle() }
            return null
        }

        val messageList = lists.single()
        try {
            if (!messageList.isVisibleToUser || messageList.childCount == 0) return null

            for (index in messageList.childCount - 1 downTo 0) {
                val message = messageList.getChild(index) ?: continue
                try {
                    val blocks = mutableListOf<String>()
                    val textBudget = intArrayOf(MAX_TEXT_NODES)
                    collectLeafText(message, blocks, 0, textBudget)

                    val cleaned = blocks.joinToString("\\n")
                        .replace(thinkingArtifact, "")
                        .replace(Regex("\\n{3,}"), "\\n\\n")
                        .trim()

                    if (cleaned.isNotEmpty()) {
                        if (cleaned.length > MAX_MESSAGE_CHARS) return null
                        return cleaned
                    }
                } finally {
                    message.recycle()
                }
            }
            return null
        } finally {
            messageList.recycle()
        }
    }

    private fun collectMessageLists(
        node: AccessibilityNodeInfo,
        matches: MutableList<AccessibilityNodeInfo>,
        depth: Int,
        budget: IntArray
    ) {
        if (depth > MAX_SEARCH_DEPTH || budget[0]-- <= 0 || matches.size > 1) return

        val id = node.viewIdResourceName
        if (id == MESSAGE_LIST_ID || id == "$SOURCE_PACKAGE:id/$MESSAGE_LIST_ID") {
            matches += AccessibilityNodeInfo.obtain(node)
            if (matches.size > 1) return
        }

        for (index in 0 until node.childCount) {
            if (budget[0] <= 0 || matches.size > 1) return
            val child = node.getChild(index) ?: continue
            try {
                collectMessageLists(child, matches, depth + 1, budget)
            } finally {
                child.recycle()
            }
        }
    }

    /**
     * Prefer deepest text-bearing nodes so wrapper text is not duplicated with
     * the same text exposed again by descendants. Fall back to this node's text
     * only when no descendant exposed text.
     */
    private fun collectLeafText(
        node: AccessibilityNodeInfo,
        output: MutableList<String>,
        depth: Int,
        budget: IntArray
    ) {
        if (depth > MAX_SEARCH_DEPTH || budget[0]-- <= 0) return

        val initialSize = output.size
        for (index in 0 until node.childCount) {
            if (budget[0] <= 0) break
            val child = node.getChild(index) ?: continue
            try {
                collectLeafText(child, output, depth + 1, budget)
            } finally {
                child.recycle()
            }
        }

        if (output.size == initialSize) {
            val text = node.text?.toString()
            if (!text.isNullOrBlank()) output += text
        }
    }
}
