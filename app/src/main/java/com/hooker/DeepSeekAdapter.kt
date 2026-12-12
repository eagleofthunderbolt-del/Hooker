package com.hooker

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo

/**
 * One-way prototype source adapter: DeepSeek -> ChatGPT.
 *
 * The current ExtractionEngine selects the final direct child of chat_message_list,
 * but does not prove that the child is authored by the assistant. The adapter
 * therefore exposes roleVerified=false. A transfer coordinator MUST reject it
 * until semantic sender identification is implemented and validated.
 */
internal class DeepSeekAdapter(
    private val service: AccessibilityService
) : SourceAutomationAdapter {

    override val packageName: String = "com.deepseek.chat"

    override fun inspectWindow(): AdapterResult<AdapterWindow> {
        return when (val result = AccessibilityWindowResolver.resolve(service, packageName)) {
            is AdapterResult.Ready -> {
                val resolved = result.value
                try {
                    AdapterResult.Ready(resolved.window)
                } finally {
                    resolved.root.recycle()
                }
            }
            is AdapterResult.Failed -> result
            is AdapterResult.Unknown -> result
        }
    }

    override fun observeGenerationState(): AdapterResult<GenerationObservation> {
        val resolved = when (val result = AccessibilityWindowResolver.resolve(service, packageName)) {
            is AdapterResult.Ready -> result.value
            is AdapterResult.Failed -> return result
            is AdapterResult.Unknown -> return result
        }
        try {
            val stopLabels = setOf(
                "stop", "stop generating", "stop generating response",
                "stop response", "stop generation"
            )
            val stopNodes = when (val found = AccessibilityTree.findAll(resolved.root) { node ->
                node.isVisibleToUser && (
                    node.contentDescription?.toString()?.trim()?.lowercase() in stopLabels ||
                    node.text?.toString()?.trim()?.lowercase() in stopLabels
                )
            }) {
                is AdapterResult.Ready -> found.value
                is AdapterResult.Failed -> return found
                is AdapterResult.Unknown -> return found
            }

            val idleNodes = when (val found = AccessibilityTree.findAll(resolved.root) { node ->
                if (!node.isVisibleToUser) return@findAll false
                val id = node.viewIdResourceName.orEmpty()
                val description = node.contentDescription?.toString()?.trim()?.lowercase()
                id == "$packageName:id/chat_send" ||
                    id == "chat_send" ||
                    description == "send" ||
                    id == "$packageName:id/chat_switch_to_voice" ||
                    id == "chat_switch_to_voice" ||
                    description == "voice"
            }) {
                is AdapterResult.Ready -> found.value
                is AdapterResult.Failed -> {
                    stopNodes.forEach { it.recycle() }
                    return found
                }
                is AdapterResult.Unknown -> {
                    stopNodes.forEach { it.recycle() }
                    return found
                }
            }

            try {
                // A node may satisfy both the resource-ID and label conventions;
                // the predicate returns it only once. Multiple candidates remain
                // ambiguous rather than being collapsed into a guess.
                val stopCount = stopNodes.size
                val sendCount = stopNodes.size.let { _ ->
                    idleNodes.count { node ->
                        val id = node.viewIdResourceName.orEmpty()
                        val description = node.contentDescription?.toString()?.trim()?.lowercase()
                        id == "$packageName:id/chat_send" || id == "chat_send" || description == "send"
                    }
                }
                val microphoneCount = idleNodes.count { node ->
                    val id = node.viewIdResourceName.orEmpty()
                    val description = node.contentDescription?.toString()?.trim()?.lowercase()
                    id == "$packageName:id/chat_switch_to_voice" ||
                        id == "chat_switch_to_voice" || description == "voice"
                }
                return AdapterResult.Ready(
                    GenerationStateObserver.classify(
                        GenerationControlCounts(stopCount, sendCount, microphoneCount)
                    )
                )
            } finally {
                stopNodes.forEach { it.recycle() }
                idleNodes.forEach { it.recycle() }
            }
        } finally {
            resolved.root.recycle()
        }
    }

    override fun scrollToLatest(window: AdapterWindow): AdapterResult<ScrollEvidence> {
        if (window.packageName != packageName || !window.hasValidBounds) {
            return AdapterResult.Failed("INVALID_SOURCE_WINDOW")
        }
        val resolved = when (val result = AccessibilityWindowResolver.matches(service, window)) {
            is AdapterResult.Ready -> result.value
            is AdapterResult.Failed -> return result
            is AdapterResult.Unknown -> return result
        }

        try {
            return when (val found = AccessibilityTree.findAll(resolved.root) { node ->
                val id = node.viewIdResourceName
                (id == "chat_message_list" ||
                    id == "$packageName:id/chat_message_list") &&
                    node.isVisibleToUser && node.isScrollable
            }) {
                is AdapterResult.Ready -> {
                    val nodes = found.value
                    if (nodes.size != 1) {
                        nodes.forEach { it.recycle() }
                        AdapterResult.Unknown("SOURCE_MESSAGE_LIST_NOT_UNIQUE_OR_NOT_SCROLLABLE")
                    } else {
                        val list = nodes.single()
                        try {
                            val bounds = Rect().also(list::getBoundsInScreen)
                            if (bounds.isEmpty || !window.asRect().contains(bounds)) {
                                AdapterResult.Unknown("SOURCE_MESSAGE_LIST_BOUNDS_INVALID")
                            } else {
                                val accepted = list.performAction(
                                    AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                                )
                                if (accepted) {
                                    AdapterResult.Ready(ScrollEvidence(true, bounds))
                                } else {
                                    // False can mean already at the end OR unsupported.
                                    // It is not proof that the latest message is visible.
                                    AdapterResult.Unknown("SOURCE_SCROLL_ACTION_NOT_ACCEPTED")
                                }
                            }
                        } finally {
                            list.recycle()
                        }
                    }
                }
                is AdapterResult.Failed -> found
                is AdapterResult.Unknown -> found
            }
        } finally {
            resolved.root.recycle()
        }
    }

    override fun extractLatestAssistantMessage(
        window: AdapterWindow
    ): AdapterResult<ExtractedMessage> {
        if (window.packageName != packageName || !window.hasValidBounds) {
            return AdapterResult.Failed("INVALID_SOURCE_WINDOW")
        }
        val resolved = when (val result = AccessibilityWindowResolver.matches(service, window)) {
            is AdapterResult.Ready -> result.value
            is AdapterResult.Failed -> return result
            is AdapterResult.Unknown -> return result
        }

        try {
            val text = ExtractionEngine.extractLatestAssistantMessage(resolved.root)
                ?: return AdapterResult.Unknown("LATEST_MESSAGE_CANDIDATE_UNAVAILABLE")
            return AdapterResult.Ready(
                ExtractedMessage(
                    text = text,
                    sourceWindow = resolved.window,
                    roleEvidence = RoleEvidence.UNKNOWN
                )
            )
        } finally {
            resolved.root.recycle()
        }
    }

    override fun cancel() {
        // Synchronous operations own no scheduled work.
    }
}
