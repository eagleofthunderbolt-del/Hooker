package com.hooker

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Experimental ChatGPT source adapter.
 *
 * CenterX remains geometric-only role evidence. Generation state uses exact
 * idle labels first and a tightly bounded bottom-right control heuristic as
 * an experimental generating signal. Unknown or conflicting trees fail closed.
 */
internal class ChatGptSourceAdapter(
    private val service: AccessibilityService
) : SourceAutomationAdapter {

    override val packageName: String = ChatGptDestinationAdapter.PACKAGE_NAME

    companion object {
        private const val SEND_LABEL = "send message"
        private const val VOICE_LABEL = "voice mode"
        private const val MIN_CONTROL_WIDTH_FRACTION = 0.015f
        private const val MAX_CONTROL_WIDTH_FRACTION = 0.18f
        private const val MIN_CONTROL_HEIGHT_FRACTION = 0.015f
        private const val MAX_CONTROL_HEIGHT_FRACTION = 0.18f
        private const val RIGHT_REGION_FRACTION = 0.72f
        private const val BOTTOM_REGION_FRACTION = 0.70f
    }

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

    override fun observeGenerationState(): AdapterResult<GenerationObservation> {
        val resolved = when (val result = AccessibilityWindowResolver.resolve(service, packageName)) {
            is AdapterResult.Ready -> result.value
            is AdapterResult.Failed -> return result
            is AdapterResult.Unknown -> return result
        }

        try {
            val window = resolved.window.asRect()
            val visibleNodes = when (
                val result = AccessibilityTree.findAll(resolved.root) { node ->
                    node.isVisibleToUser && node.isEnabled
                }
            ) {
                is AdapterResult.Ready -> result.value
                is AdapterResult.Failed -> return result
                is AdapterResult.Unknown -> return result
            }

            try {
                val idleLabels = visibleNodes.filter { node ->
                    val label = accessibleLabel(node)
                    label == SEND_LABEL || label == VOICE_LABEL
                }

                // Exactly one recognized idle affordance is a positive idle signal.
                if (idleLabels.size == 1) {
                    return AdapterResult.Ready(GenerationObservation.IDLE_CONFIRMED)
                }
                if (idleLabels.size > 1) {
                    return AdapterResult.Unknown("CHATGPT_MULTIPLE_IDLE_CONTROLS")
                }

                // The Stop control in the supplied tree snapshots is an unlabeled
                // clickable control in the lower-right composer action slot.
                // Treat it only as an experimental state classifier: require one
                // small, visible, enabled, clickable candidate wholly in that slot.
                val candidates = visibleNodes.filter { node ->
                    if (!node.isClickable) return@filter false
                    val bounds = Rect().also(node::getBoundsInScreen)
                    if (bounds.isEmpty || !window.contains(bounds)) return@filter false

                    val widthFraction = bounds.width().toFloat() / window.width()
                    val heightFraction = bounds.height().toFloat() / window.height()
                    val centerXFraction =
                        (bounds.centerX() - window.left).toFloat() / window.width()
                    val centerYFraction =
                        (bounds.centerY() - window.top).toFloat() / window.height()

                    accessibleLabel(node).isEmpty() &&
                        widthFraction in MIN_CONTROL_WIDTH_FRACTION..MAX_CONTROL_WIDTH_FRACTION &&
                        heightFraction in MIN_CONTROL_HEIGHT_FRACTION..MAX_CONTROL_HEIGHT_FRACTION &&
                        centerXFraction >= RIGHT_REGION_FRACTION &&
                        centerYFraction >= BOTTOM_REGION_FRACTION
                }

                return when (candidates.size) {
                    1 -> AdapterResult.Ready(GenerationObservation.GENERATING_CONFIRMED)
                    0 -> AdapterResult.Unknown("CHATGPT_GENERATION_CONTROL_NOT_FOUND")
                    else -> AdapterResult.Unknown("CHATGPT_GENERATION_CONTROL_AMBIGUOUS")
                }
            } finally {
                visibleNodes.forEach { it.recycle() }
            }
        } finally {
            resolved.root.recycle()
        }
    }

    override fun scrollToLatest(window: AdapterWindow): AdapterResult<ScrollEvidence> {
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
            val scrollables = when (
                val result = AccessibilityTree.findAll(resolved.root) { node ->
                    val bounds = Rect().also(node::getBoundsInScreen)
                    node.isVisibleToUser && node.isScrollable &&
                        !bounds.isEmpty && windowBounds.contains(bounds)
                }
            ) {
                is AdapterResult.Ready -> result.value
                is AdapterResult.Failed -> return result
                is AdapterResult.Unknown -> return result
            }

            try {
                if (scrollables.size != 1) {
                    return AdapterResult.Unknown(
                        if (scrollables.isEmpty()) "CHATGPT_SCROLL_CONTAINER_NOT_FOUND"
                        else "CHATGPT_SCROLL_CONTAINER_AMBIGUOUS"
                    )
                }

                val container = scrollables.single()
                val bounds = Rect().also(container::getBoundsInScreen)
                if (!container.refresh() || !container.isVisibleToUser ||
                    !container.isScrollable || !windowBounds.contains(bounds)
                ) {
                    return AdapterResult.Unknown("CHATGPT_SCROLL_CONTAINER_CHANGED")
                }

                val accepted = container.performAction(
                    AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                )
                return if (accepted) {
                    AdapterResult.Ready(ScrollEvidence(true, Rect(bounds)))
                } else {
                    AdapterResult.Unknown("SOURCE_SCROLL_ACTION_NOT_ACCEPTED")
                }
            } finally {
                scrollables.forEach { it.recycle() }
            }
        } finally {
            resolved.root.recycle()
        }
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

            val textNodes = when (
                val result = AccessibilityTree.findAll(resolved.root) { node ->
                    val bounds = Rect().also(node::getBoundsInScreen)
                    node.isVisibleToUser &&
                        !node.text.isNullOrBlank() &&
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
                if (textNodes.isEmpty()) {
                    return AdapterResult.Unknown("CHATGPT_VISIBLE_TEXT_CANDIDATE_NOT_FOUND")
                }

                val measured = textNodes.mapNotNull { node ->
                    val bounds = Rect().also(node::getBoundsInScreen)
                    val text = node.text?.toString()?.trim().orEmpty()
                    val candidate = MessageCandidate(node.className?.toString(), node.isVisibleToUser, text)
                    if (bounds.isEmpty || !windowBounds.contains(bounds) ||
                        !MessageEvidenceFilter.isEligibleAccessibleText(candidate)
                    ) null else Triple(node, bounds, text)
                }
                if (measured.isEmpty()) {
                    return AdapterResult.Unknown("CHATGPT_NO_ELIGIBLE_ACCESSIBLE_TEXT_CANDIDATE")
                }
                val lowestBottom = measured.maxOf { it.second.bottom }
                val lowest = measured.filter { it.second.bottom == lowestBottom }
                if (lowest.size != 1) {
                    return AdapterResult.Unknown("CHATGPT_LOWEST_TEXT_CANDIDATE_AMBIGUOUS")
                }

                val (_, bounds, text) = lowest.single()
                if (text.isBlank()) {
                    return AdapterResult.Unknown("CHATGPT_LOWEST_TEXT_CANDIDATE_EMPTY")
                }

                val roleEvidence = when {
                    bounds.right < centerX -> RoleEvidence.GEOMETRIC_EXPERIMENTAL
                    else -> RoleEvidence.UNKNOWN
                }

                if (roleEvidence != RoleEvidence.GEOMETRIC_EXPERIMENTAL) {
                    return AdapterResult.Unknown("CHATGPT_CENTERX_CLASSIFICATION_UNKNOWN")
                }

                return AdapterResult.Ready(
                    ExtractedMessage(
                        text = text,
                        sourceWindow = resolved.window,
                        roleEvidence = RoleEvidence.GEOMETRIC_EXPERIMENTAL
                    )
                )
            } finally {
                textNodes.forEach { it.recycle() }
            }
        } finally {
            resolved.root.recycle()
        }
    }

    private fun accessibleLabel(node: AccessibilityNodeInfo): String =
        (node.contentDescription?.toString() ?: node.text?.toString())
            ?.trim()
            ?.lowercase()
            .orEmpty()

    override fun cancel() {
        // Synchronous snapshot operations own no scheduled work.
    }
}
