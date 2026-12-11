package com.hooker

import android.view.accessibility.AccessibilityNodeInfo

object ChatTreeParser {
    fun extractVisibleText(root: AccessibilityNodeInfo?): List<String> {
        if (root == null) return emptyList()
        val result = LinkedHashSet<String>()
        visit(root, result)
        return result.toList()
    }

    private fun visit(node: AccessibilityNodeInfo, result: MutableSet<String>) {
        if (!node.isVisibleToUser) return
        if (!node.isEditable) {
            node.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let(result::add)
        }
        for (index in 0 until node.childCount) {
            val child = node.getChild(index) ?: continue
            try { visit(child, result) } finally { child.recycle() }
        }
    }
}
