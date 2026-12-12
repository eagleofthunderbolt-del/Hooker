package com.hooker

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Experimental ChatGPT source adapter.
 *
 * CenterX is candidate-ranking evidence only. It never sets roleVerified=true,
 * and the current coordinator must not use this candidate to authorize Send.
 * Generation and scroll observations remain UNKNOWN until ChatGPT-specific
 * control and message-list selectors are validated from fresh device trees.
 */
internal class ChatGptSourceAdapter(
    private val service: AccessibilityService
) : SourceAutomationAdapter {

    override val packageName: String = ChatGptDestinationAdapter.PACKAGE_NAME

    override fun inspectWindow(): AdapterResult<AdapterWindow> =
        when (val result = AccessibilityWindowResolver.resolve(service, packageName)) {
            is AdapterResult.Ready -> {
                try {
                    AdapterResult.Ready(result.value.window)
                } finally {
                    result.value.root.recycle()
                }
            }
            is AdapterResult.Failed -> result
            is AdapterResult.Unknown -> result
        }

    override fun observeGenerationState(): AdapterResult<GenerationObservation> =
        AdapterResult.Unknown("CHATGPT_GENERATION_CONTROL_SELECTOR_UNVALIDATED")

    override fun scrollToLatest(window: AdapterWindow): AdapterResult<ScrollEvidence> {
        if (window.packageName != packageName || !window.hasValidBounds) {
            return AdapterResult.Failed("INVALID_CHATGPT_SOURCE_WINDOW")
        }
        return AdapterResult.Unknown("CHATGPT_MESSAGE_LIST_SELECTOR_UNVALIDATED")
    }

    override fun extractLatestAssistantMessage(
        window: AdapterWindow
    ): AdapterResult<ExtractedMessage> {
        if (window.packageName != packageName || !window.hasValidBounds) {
            return AdapterResult.Failed("INVALID_CHATGPT_SOURCE_WINDOW")
        }

        val resolved = when (val result = AccessibilityWindowResolver.matches(service, window)) {
            is AdapterResult.Ready -> result.value
            is AdapterResult.Failed -> return result
            is AdapterResult.Unknown -> return result
        }

        try {
            val windowBounds = resolved.window.asRect()
            val centerX = windowBounds.centerX()
            // Exclude the bottom composer/control region. This is a geometric
            // search boundary, not a claim that the remaining tree is a message list.
            val messageRegionBottom = windowBounds.top + (windowBounds.height() * 0.78f).toInt()

            val textViews = when (
                val result = AccessibilityTree.findAll(resolved.root) { node ->
                    val bounds = Rect().also(node::getBoundsInScreen)
                    node.className?.toString() == "android.widget.TextView" &&
                        node.isVisibleToUser &&
                        !node.text.isNullOrBlank() &&
                        !bounds.isEmpty &&
                        windowBounds.contains(bounds) &&
                        bounds.bottom <= messageRegionBottom
                }
            ) {
                is AdapterResult.Ready -> result.value
                is AdapterResult.Failed -> return result
                is AdapterResult.Unknown -> return result
            }

            try {
                if (textViews.isEmpty()) {
                    return AdapterResult.Unknown("CHATGPT_VISIBLE_TEXT_CANDIDATE_NOT_FOUND")
                }

                val measured = textViews.map { node ->
                    val bounds = Rect().also(node::getBoundsInScreen)
                    Triple(node, bounds, node.text?.toString()?.trim().orEmpty())
                }
                val lowestBottom = measured.maxOf { it.second.bottom }
                val lowest = measured.filter { it.second.bottom == lowestBottom }
                if (lowest.size != 1) {
                    return AdapterResult.Unknown("CHATGPT_LOWEST_TEXT_CANDIDATE_AMBIGUOUS")
                }

                val (candidate, bounds, text) = lowest.single()
                if (text.isBlank()) {
                    return AdapterResult.Unknown("CHATGPT_LOWEST_TEXT_CANDIDATE_EMPTY")
                }

                val roleEvidence = when {
                    bounds.right < centerX -> RoleEvidence.GEOMETRIC_EXPERIMENTAL
                    bounds.left > centerX -> RoleEvidence.UNKNOWN
                    else -> RoleEvidence.UNKNOWN // crosses or touches CenterX
                }

                if (roleEvidence != RoleEvidence.GEOMETRIC_EXPERIMENTAL) {
                    return AdapterResult.Unknown("CHATGPT_CENTERX_CLASSIFICATION_UNKNOWN")
                }

                return AdapterResult.Ready(
                    ExtractedMessage(
                        text = text,
                        sourceWindow = resolved.window,
                        roleVerified = false,
                        roleEvidence = RoleEvidence.GEOMETRIC_EXPERIMENTAL
                    )
                )
            } finally {
                textViews.forEach { it.recycle() }
            }
        } finally {
            resolved.root.recycle()
        }
    }

    override fun cancel() {
        // Synchronous snapshot operations own no scheduled work.
    }
}
