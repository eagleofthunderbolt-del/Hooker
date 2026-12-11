package com.hooker

import android.view.accessibility.AccessibilityNodeInfo

/**
 * Explicit, user-armed extraction diagnostic for DeepSeek.
 *
 * It inspects raw node.text only inside the last three direct children of the unique
 * chat_message_list container. It never reads text, hints, or content descriptions from
 * the rest of the screen. Captured content can include private conversation text.
 */
internal object LastMessageDumper {
    private const val DEFAULT_TARGET_PACKAGE = "com.deepseek.chat"
    private const val MESSAGE_LIST_ID = "chat_message_list"
    private const val MAX_SEARCH_NODES = 5_000
    private const val MAX_SEARCH_DEPTH = 40
    private const val MAX_TEXT_NODES_PER_MESSAGE = 500
    private const val MAX_CHARS_PER_MESSAGE = 8_000
    private const val MAX_TOTAL_CHARS = 20_000
    private const val MESSAGE_COUNT = 3

    fun dump(
        packageName: String,
        root: AccessibilityNodeInfo?,
        expectedPackage: String = DEFAULT_TARGET_PACKAGE,
        messageListId: String = MESSAGE_LIST_ID
    ): String? {
        if (packageName != expectedPackage || root == null ||
            root.packageName?.toString() != expectedPackage
        ) return null

        val containers = mutableListOf<AccessibilityNodeInfo>()
        val searchBudget = intArrayOf(MAX_SEARCH_NODES)
        collectMessageLists(root, containers, 0, searchBudget, expectedPackage, messageListId)

        if (containers.size != 1) {
            containers.forEach { it.recycle() }
            return null
        }

        val container = containers.single()
        try {
            if (!container.isVisibleToUser || container.childCount == 0) return null

            val firstIndex = (container.childCount - MESSAGE_COUNT).coerceAtLeast(0)
            var totalChars = 0
            return buildString {
                appendLine("HOOKER_LAST_MESSAGES_BEGIN")
                appendLine("package=$packageName")
                appendLine("containerId=$messageListId")
                appendLine("selectedDirectChildren=${container.childCount - firstIndex}")
                appendLine("privacy=raw node.text only inside selected message subtrees; all other screen text was not read")

                for (index in firstIndex until container.childCount) {
                    if (totalChars >= MAX_TOTAL_CHARS) {
                        appendLine("[TRUNCATED: total character limit reached]")
                        break
                    }
                    val child = container.getChild(index) ?: continue
                    try {
                        val texts = linkedSetOf<String>()
                        val budget = intArrayOf(MAX_TEXT_NODES_PER_MESSAGE)
                        collectTextWithinMessage(child, texts, 0, budget)

                        appendLine("MESSAGE_CHILD index=$index class=${child.className ?: "null"} viewId=${child.viewIdResourceName ?: "null"}")
                        if (texts.isEmpty()) {
                            appendLine("[NO_NODE_TEXT_EXPOSED]")
                        } else {
                            var messageChars = 0
                            for (value in texts) {
                                if (totalChars >= MAX_TOTAL_CHARS ||
                                    messageChars >= MAX_CHARS_PER_MESSAGE
                                ) break
                                val remainingForMessage = MAX_CHARS_PER_MESSAGE - messageChars
                                val remainingTotal = MAX_TOTAL_CHARS - totalChars
                                val allowed = minOf(value.length, remainingForMessage, remainingTotal)
                                if (allowed > 0) {
                                    appendLine("TEXT_BEGIN")
                                    append(value.take(allowed))
                                    appendLine()
                                    appendLine("TEXT_END")
                                    totalChars += allowed
                                    messageChars += allowed
                                }
                                if (allowed < value.length) {
                                    appendLine("[TEXT_TRUNCATED]")
                                    break
                                }
                            }
                        }
                        appendLine("MESSAGE_CHILD_END")
                    } finally {
                        child.recycle()
                    }
                }

                appendLine("capturedTextChars=$totalChars")
                appendLine("HOOKER_LAST_MESSAGES_END")
            }
        } finally {
            container.recycle()
        }
    }

    private fun collectMessageLists(
        node: AccessibilityNodeInfo,
        matches: MutableList<AccessibilityNodeInfo>,
        depth: Int,
        budget: IntArray,
        expectedPackage: String,
        messageListId: String
    ) {
        if (depth > MAX_SEARCH_DEPTH || budget[0]-- <= 0 || matches.size > 1) return

        val id = node.viewIdResourceName
        if (id == messageListId || id == "$expectedPackage:id/$messageListId") {
            matches += AccessibilityNodeInfo.obtain(node)
            if (matches.size > 1) return
        }

        for (index in 0 until node.childCount) {
            if (budget[0] <= 0 || matches.size > 1) return
            val child = node.getChild(index) ?: continue
            try {
                collectMessageLists(child, matches, depth + 1, budget, expectedPackage, messageListId)
            } finally {
                child.recycle()
            }
        }
    }

    private fun collectTextWithinMessage(
        node: AccessibilityNodeInfo,
        output: MutableSet<String>,
        depth: Int,
        budget: IntArray
    ) {
        if (depth > 40 || budget[0]-- <= 0) return

        val ownText = node.text?.toString()
        if (!ownText.isNullOrBlank()) {
            output += ownText
            return
        }

        for (index in 0 until node.childCount) {
            if (budget[0] <= 0) return
            val child = node.getChild(index) ?: continue
            try {
                collectTextWithinMessage(child, output, depth + 1, budget)
            } finally {
                child.recycle()
            }
        }
    }
}
