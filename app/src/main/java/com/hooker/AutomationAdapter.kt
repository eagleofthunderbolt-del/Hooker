package com.hooker

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo

internal sealed interface AdapterResult<out T> {
    data class Ready<T>(val value: T) : AdapterResult<T>
    data class Failed(val reason: String) : AdapterResult<Nothing>
    data class Unknown(val reason: String) : AdapterResult<Nothing>
}

internal data class AdapterWindow(
    val packageName: String,
    val windowId: Int,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    val hasValidBounds: Boolean get() = right > left && bottom > top
    fun asRect(): Rect = Rect(left, top, right, bottom)
}

internal enum class RoleEvidence {
    SEMANTIC,
    GEOMETRIC_EXPERIMENTAL,
    UNKNOWN
}

internal data class ExtractedMessage(
    val text: String,
    val sourceWindow: AdapterWindow,
    val roleEvidence: RoleEvidence = RoleEvidence.UNKNOWN,
    /** True only after a Stop control was observed and then stably disappeared. */
    val generationCycleObserved: Boolean = false
) {
    /**
     * Semantic verification is derived from the evidence type. It cannot be
     * independently set true while the evidence remains geometric or unknown.
     */
    val roleVerified: Boolean
        get() = roleEvidence == RoleEvidence.SEMANTIC

    // Generation correlation is operational evidence, not semantic sender metadata.
    val eligibleForTransfer: Boolean
        get() = text.isNotBlank() &&
            roleEvidence in setOf(RoleEvidence.SEMANTIC, RoleEvidence.GEOMETRIC_EXPERIMENTAL) &&
            sourceWindow.hasValidBounds
}

internal data class ScrollEvidence(
    val actionAccepted: Boolean,
    val containerBounds: Rect
)

internal data class SubmissionAttempt(
    val runId: String,
    val destinationWindow: AdapterWindow,
    val payloadChars: Int,
    val sendActionCompleted: Boolean
)

internal enum class AcceptanceStatus {
    ACCEPTED,
    REJECTED,
    AMBIGUOUS,
    TIMED_OUT
}

internal enum class SenderEvidence {
    SEMANTIC,
    GEOMETRIC_EXPERIMENTAL,
    UNKNOWN
}

/**
 * Evidence observed in the destination UI after one submission attempt.
 *
 * A positive result is deliberately conjunctive: a caller cannot authorize a
 * hop by setting a status flag while omitting sender, payload, baseline,
 * window, or stability evidence. Geometric evidence is never sufficient.
 */
internal data class UiAcceptanceEvidence(
    val status: AcceptanceStatus,
    val targetWindowMatched: Boolean,
    val baselineEstablished: Boolean,
    val composerEmpty: Boolean,
    val newOutgoingMessageObserved: Boolean,
    val exactPayloadVisible: Boolean,
    val senderEvidence: SenderEvidence,
    val stableObservations: Int,
    val reasonCode: String
) {
    val isPositive: Boolean
        get() = status == AcceptanceStatus.ACCEPTED &&
            targetWindowMatched &&
            baselineEstablished &&
            composerEmpty &&
            newOutgoingMessageObserved &&
            exactPayloadVisible &&
            senderEvidence == SenderEvidence.SEMANTIC &&
            stableObservations >= 2 &&
            reasonCode == "ACCEPTED"
}

/** Window-scoped adapter contracts. Destination submission completes asynchronously. */
internal interface AutomationAdapter {
    val packageName: String
    fun inspectWindow(): AdapterResult<AdapterWindow>
    fun cancel()
}

internal interface SourceAutomationAdapter : AutomationAdapter {
    /** Fresh snapshot: true while the source app exposes its generation Stop control. */
    fun observeGenerationState(): AdapterResult<GenerationObservation>
    fun scrollToLatest(window: AdapterWindow): AdapterResult<ScrollEvidence>
    fun extractLatestAssistantMessage(window: AdapterWindow): AdapterResult<ExtractedMessage>
}

internal interface DestinationAutomationAdapter : AutomationAdapter {
    fun injectAndSend(
        payload: String,
        runId: String,
        callback: (AdapterResult<SubmissionAttempt>) -> Unit
    )

    fun verifyUiAcceptance(
        attempt: SubmissionAttempt
    ): AdapterResult<UiAcceptanceEvidence>
}

/** Resolves the unique largest visible application window for a package and returns an owned root node. */
internal object AccessibilityWindowResolver {
    data class Resolved(
        val window: AdapterWindow,
        val root: AccessibilityNodeInfo
    )

    fun resolve(
        service: AccessibilityService,
        packageName: String
    ): AdapterResult<Resolved> {
        val matches = mutableListOf<Resolved>()
        try {
            for (window in service.windows) {
                try {
                    if (window.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
                    val root = window.root ?: continue
                    val bounds = Rect().also(window::getBoundsInScreen)
                    val valid = root.packageName?.toString() == packageName &&
                        root.windowId == window.id &&
                        root.isVisibleToUser && !bounds.isEmpty
                    if (valid) {
                        matches += Resolved(
                            AdapterWindow(
                                packageName, window.id,
                                bounds.left, bounds.top, bounds.right, bounds.bottom
                            ),
                            root
                        )
                    } else {
                        root.recycle()
                    }
                } finally {
                    @Suppress("DEPRECATION")
                    window.recycle()
                }
            }
        } catch (_: Exception) {
            matches.forEach { it.root.recycle() }
            return AdapterResult.Unknown("ACCESSIBILITY_WINDOW_ENUMERATION_FAILED")
        }

        if (matches.isEmpty()) return AdapterResult.Unknown("PACKAGE_WINDOW_NOT_FOUND")

        // Split-screen apps can expose a small companion/popup window alongside
        // their main conversation. Select the unique largest visible app window;
        // equal-largest candidates remain ambiguous and fail closed.
        val areas = matches.map { candidate ->
            (candidate.window.right - candidate.window.left).toLong() *
                (candidate.window.bottom - candidate.window.top).toLong()
        }
        val largestArea = areas.maxOrNull() ?: 0L
        val largestIndices = areas.indices.filter { areas[it] == largestArea }
        if (largestIndices.size != 1) {
            matches.forEach { it.root.recycle() }
            return AdapterResult.Unknown("PACKAGE_WINDOW_LARGEST_AREA_AMBIGUOUS")
        }
        val selectedIndex = largestIndices.single()
        val selected = matches[selectedIndex]
        matches.forEachIndexed { index, candidate ->
            if (index != selectedIndex) candidate.root.recycle()
        }
        return AdapterResult.Ready(selected)
    }

    fun matches(
        service: AccessibilityService,
        expected: AdapterWindow
    ): AdapterResult<Resolved> {
        return when (val result = resolve(service, expected.packageName)) {
            is AdapterResult.Ready -> {
                val actual = result.value
                if (actual.window == expected) result
                else {
                    actual.root.recycle()
                    AdapterResult.Unknown("WINDOW_ID_OR_BOUNDS_CHANGED")
                }
            }
            is AdapterResult.Failed -> result
            is AdapterResult.Unknown -> result
        }
    }
}

/** Bounded breadth-first traversal. Every returned node is an owned copy. */
internal object AccessibilityTree {
    private const val MAX_NODES = 4_000
    private const val MAX_DEPTH = 60

    fun findAll(
        root: AccessibilityNodeInfo,
        predicate: (AccessibilityNodeInfo) -> Boolean
    ): AdapterResult<List<AccessibilityNodeInfo>> {
        data class Entry(val node: AccessibilityNodeInfo, val depth: Int)
        val queue = java.util.ArrayDeque<Entry>()
        val matches = mutableListOf<AccessibilityNodeInfo>()
        queue.addLast(Entry(AccessibilityNodeInfo.obtain(root), 0))
        var visited = 0

        try {
            while (queue.isNotEmpty()) {
                val entry = queue.removeFirst()
                val node = entry.node
                try {
                    visited++
                    if (visited > MAX_NODES || entry.depth > MAX_DEPTH) {
                        matches.forEach { it.recycle() }
                        return AdapterResult.Unknown("ACCESSIBILITY_TREE_BUDGET_EXCEEDED")
                    }
                    if (predicate(node)) matches += AccessibilityNodeInfo.obtain(node)
                    for (index in 0 until node.childCount) {
                        val child = try { node.getChild(index) } catch (_: Exception) { null }
                            ?: run {
                                matches.forEach { it.recycle() }
                                return AdapterResult.Unknown("ACCESSIBILITY_CHILD_UNAVAILABLE")
                            }
                        queue.addLast(Entry(child, entry.depth + 1))
                    }
                } finally {
                    node.recycle()
                }
            }
        } catch (_: Exception) {
            matches.forEach { it.recycle() }
            return AdapterResult.Unknown("ACCESSIBILITY_TREE_READ_FAILED")
        } finally {
            // Early returns (node/depth budget or unavailable child) must not
            // leave queued AccessibilityNodeInfo instances unrecycled.
            while (queue.isNotEmpty()) {
                try { queue.removeFirst().node.recycle() } catch (_: Exception) { }
            }
        }
        return AdapterResult.Ready(matches)
    }
}
