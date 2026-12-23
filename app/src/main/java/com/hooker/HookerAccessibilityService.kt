package com.hooker

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.graphics.Rect
import android.os.Bundle
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.io.File
import java.security.MessageDigest

object AccessibilityTreeTraversalPolicy {
    const val MAX_DEPTH = 80
    const val MAX_NODES = 3000

    fun mayVisit(depth: Int, visitedNodes: Int): Boolean =
        depth >= 0 && depth <= MAX_DEPTH && visitedNodes >= 0 && visitedNodes < MAX_NODES
}

/**
 * Releases every callback-owned handle even if one recycle operation fails.
 * Ordinary cleanup exceptions are best-effort; fatal Throwables are rethrown
 * only after all remaining handles have had a cleanup attempt.
 */
internal object AccessibilityNodeCleanup {
    fun <T> recycleAll(nodes: List<T>, primaryFailure: Throwable? = null, recycle: (T) -> Unit) {
        var fatalFailure: Throwable? = null
        for (node in nodes.asReversed()) {
            try {
                recycle(node)
            } catch (error: Throwable) {
                if (error !is Exception) {
                    val first = fatalFailure
                    if (first == null) fatalFailure = error
                    else if (first !== error) first.addSuppressed(error)
                }
            }
        }
        fatalFailure?.let { cleanupFailure ->
            val primary = primaryFailure
            when {
                primary == null -> throw cleanupFailure
                primary is Exception -> {
                    if (primary !== cleanupFailure) cleanupFailure.addSuppressed(primary)
                    throw cleanupFailure
                }
                primary !== cleanupFailure -> primary.addSuppressed(cleanupFailure)
            }
        }
    }
}

/** Fail-closed collector shared with JVM tests; admitted nodes are caller-owned. */
internal object AccessibilityWorkflowTraversal {
    fun <T> collect(
        node: T,
        out: MutableList<T>,
        depth: Int,
        childCount: (T) -> Int,
        childAt: (T, Int) -> T?,
        recycle: (T) -> Unit
    ): String? {
        if (!AccessibilityTreeTraversalPolicy.mayVisit(depth, out.size)) {
            recycle(node)
            return if (depth > AccessibilityTreeTraversalPolicy.MAX_DEPTH) {
                "maximum depth " + AccessibilityTreeTraversalPolicy.MAX_DEPTH + " exceeded"
            } else {
                "maximum node count " + AccessibilityTreeTraversalPolicy.MAX_NODES + " reached"
            }
        }
        out += node
        val count = childCount(node)
        for (index in 0 until count) {
            val child = childAt(node, index)
                ?: return "child unavailable at parent depth $depth, index $index (reported childCount=$count)"
            val failure = collect(child, out, depth + 1, childCount, childAt, recycle)
            if (failure != null) return failure
        }
        return null
    }
}

class HookerAccessibilityService : AccessibilityService() {
    companion object {
        private const val TAG = "HookerMvp"
        @Volatile private var activeService: HookerAccessibilityService? = null
        fun isConnected(): Boolean = activeService != null
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        activeService = this
        Log.i(TAG, "Accessibility bridge connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val packageName = event.packageName?.toString() ?: return
        if (packageName !in AccessibilityDiagnostics.TARGET_PACKAGES) return
        if (event.eventType !in setOf(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
                AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, AccessibilityEvent.TYPE_VIEW_SCROLLED,
                AccessibilityEvent.TYPE_VIEW_FOCUSED, AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED)) return

        var root: AccessibilityNodeInfo? = null
        var callbackFailure: Throwable? = null
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        try {
            // Android may revoke the active window while the accessibility service is
            // transitioning. Keep the getter inside the guarded callback.
            root = rootInActiveWindow
            // Diagnostics are observational: a recorder/storage failure must not poison
            // an otherwise valid workflow by reaching the service-wide fail-closed catch.
            try {
                AccessibilityDiagnostics(this).record(event, root)
            } catch (error: Exception) {
                Log.w(TAG, "Accessibility diagnostics failed; continuing workflow evaluation", error)
            }
            val state = WorkflowStore(this).load() ?: return
            if (state.phase in setOf(WorkflowPhase.IDLE, WorkflowPhase.COMPLETED, WorkflowPhase.FAILED,
                    WorkflowPhase.UNKNOWN, WorkflowPhase.CAPTURING_SOURCE, WorkflowPhase.CAPTURING_DESTINATION,
                    WorkflowPhase.SOURCE_COPY_REQUESTED, WorkflowPhase.DESTINATION_COPY_REQUESTED)) return
            val expected = when (state.phase) {
                WorkflowPhase.FINDING_SOURCE_LATEST -> state.sourcePackage
                WorkflowPhase.WAITING_DESTINATION_COMPOSER, WorkflowPhase.VERIFYING_DESTINATION_ENTRY,
                WorkflowPhase.VERIFYING_SUBMISSION, WorkflowPhase.SUBMITTING_DESTINATION,
                WorkflowPhase.FINDING_DESTINATION_REPLY -> state.destinationPackage
                else -> return
            }
            if (packageName != expected || root == null) return
            val traversalFailure = collect(root, nodes, 0)
            if (traversalFailure != null) {
                markUnknown(
                    "Accessibility tree traversal failed: $traversalFailure; refusing workflow actions."
                )
                return
            }
            when (state.phase) {
                WorkflowPhase.FINDING_SOURCE_LATEST -> navigateAndCopy(state, nodes, "source")
                WorkflowPhase.WAITING_DESTINATION_COMPOSER -> insertSourceResponse(state, nodes)
                WorkflowPhase.VERIFYING_DESTINATION_ENTRY -> submitVerifiedEntry(state, nodes)
                WorkflowPhase.VERIFYING_SUBMISSION, WorkflowPhase.SUBMITTING_DESTINATION ->
                    reconcileSubmission(state, nodes)
                WorkflowPhase.FINDING_DESTINATION_REPLY -> navigateAndCopy(state, nodes, "destination")
                else -> Unit
            }
        } catch (error: Throwable) {
            if (error !is Exception) {
                callbackFailure = error
                throw error
            }
            try {
                markUnknown("Accessibility workflow error: ${error.message ?: error.javaClass.simpleName}")
            } catch (failure: Throwable) {
                callbackFailure = failure
                throw failure
            }
        } finally {
            if (nodes.isNotEmpty()) {
                AccessibilityNodeCleanup.recycleAll(nodes, callbackFailure) { it.recycle() }
            } else {
                // Early exits before tree traversal still own the active-window root.
                root?.let {
                    AccessibilityNodeCleanup.recycleAll(listOf(it), callbackFailure) { node -> node.recycle() }
                }
            }
        }
    }

    /**
     * Returns a precise failure reason if any subtree was omitted. A rejected child is
     * recycled here; admitted nodes remain in [out] and are recycled by the callback's finally block.
     */
    private fun collect(
        node: AccessibilityNodeInfo,
        out: MutableList<AccessibilityNodeInfo>,
        depth: Int
    ): String? = AccessibilityWorkflowTraversal.collect(
        node = node,
        out = out,
        depth = depth,
        childCount = { it.childCount },
        childAt = { parent, index -> parent.getChild(index) },
        recycle = { it.recycle() }
    )

    private fun navigateAndCopy(state: WorkflowSnapshot, nodes: List<AccessibilityNodeInfo>, slot: String) {
        // A scroll edge or visible Copy control is not proof of the latest complete response.
        // Until an app-specific profile proves response identity, start/end boundaries, and
        // generation completion, fail closed instead of forwarding stale or truncated text.
        markUnknown("Latest complete response could not be proven: app-specific identity, start/end boundary, and generation-completion evidence are required.")
    }

    private fun insertSourceResponse(state: WorkflowSnapshot, nodes: List<AccessibilityNodeInfo>) {
        val response = loadSourceResponse(state)
            ?: return markUnknown("Source response is missing from Response Memory.")
        val composers = nodes.filter {
            it.isVisibleToUser && it.isEnabled && it.isEditable &&
                (it.className?.toString()?.contains("EditText", true) == true ||
                    it.viewIdResourceName?.contains("composer", true) == true ||
                    it.viewIdResourceName?.contains("prompt", true) == true ||
                    it.text?.toString()?.equals(ChatGptComposerPolicy.ALLOWLISTED_PLACEHOLDER, true) == true)
        }
        if (composers.size != 1) { markUnknown("Expected one editable destination composer; found ${composers.size}."); return }
        val composer = composers.single()
        val existing = composer.text?.toString().orEmpty()
        if (existing == response.exactText) {
            saveState(state.copy(phase = WorkflowPhase.VERIFYING_DESTINATION_ENTRY))
            submitVerifiedEntry(WorkflowStore(this).load() ?: state, nodes)
            return
        }
        if (existing.isNotEmpty() && !existing.equals(ChatGptComposerPolicy.ALLOWLISTED_PLACEHOLDER, true)) {
            markUnknown("Destination composer contains unrelated text; refusing to overwrite it."); return
        }
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, response.exactText)
        }
        if (!composer.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
            markUnknown("Destination composer rejected text insertion."); return
        }
        if (!composer.refresh() || composer.text?.toString() != response.exactText) {
            markUnknown("Composer read-back did not exactly match the source response."); return
        }
        saveState(state.copy(phase = WorkflowPhase.VERIFYING_DESTINATION_ENTRY))
    }

    private fun submitVerifiedEntry(state: WorkflowSnapshot, nodes: List<AccessibilityNodeInfo>) {
        val response = loadSourceResponse(state)
            ?: return markUnknown("Source response disappeared before submission.")
        val matching = nodes.filter { it.isVisibleToUser && it.isEditable && it.text?.toString() == response.exactText }
        if (matching.size != 1) { markUnknown("Exact composer read-back is not uniquely verified."); return }
        // A visible Send label and screen-coordinate ranking do not establish that
        // the control belongs to this exact composer/conversation. Until a taught
        // destination profile proves a unique structural ancestor/descendant binding,
        // refuse the side effect rather than risk dispatching into another conversation.
        markUnknown(
            "Exact composer text is verified, but no destination profile proves that a Send control " +
                "belongs to this composer; refusing dispatch."
        )
        return
    }

    private fun verifySubmission(state: WorkflowSnapshot, nodes: List<AccessibilityNodeInfo>) {
        val response = loadSourceResponse(state)
            ?: return markUnknown("Source response missing during submission verification.")
        val composers = nodes.filter { it.isVisibleToUser && it.isEditable }
        val empty = composers.size == 1 && composers.single().text.isNullOrEmpty()
        val messageVisible = nodes.any { !it.isEditable && it.isVisibleToUser && it.text?.toString() == response.exactText }
        if (empty && messageVisible) {
            // UI text alone is not sufficient to prove the message belongs to the user.
            markUnknown("Submission reconciliation lacks a taught destination user-message identity anchor.")
        } else if (state.scrollSteps >= Labels.SUBMISSION_VERIFY_EVENTS) {
            markUnknown("Send was dispatched once, but the UI did not prove the exact message was submitted.")
        } else saveState(state.copy(scrollSteps = state.scrollSteps + 1))
    }

    private fun loadSourceResponse(state: WorkflowSnapshot): StoredResponse? {
        if (state.sourceResponseId.isBlank()) return null
        val record = ResponseMemoryStore(File(filesDir, "response-memory")).get(state.sourceResponseId)
            ?: return null
        if (record.workflowId != state.workflowId || record.executionId != state.executionId ||
            record.sourceApp != state.sourcePackage ||
            !record.transferStatus.permitsSourceUseIn(state.phase) ||
            !ResponseMemoryIntegrity.verify(record, record.exactText)) return null
        return record
    }

    private fun updateSourceTransferStatus(state: WorkflowSnapshot, status: TransferStatus) {
        if (state.sourceResponseId.isBlank()) return
        val memory = ResponseMemoryStore(File(filesDir, "response-memory"))
        if (memory.get(state.sourceResponseId) == null) return
        // Let the store's locked transition policy decide: in particular, UNKNOWN
        // must be allowed to conservatively promote an earlier FAILED result.
        memory.updateTransferStatus(state.sourceResponseId, status)
    }

    /** Recovery inspects the destination but never clicks Send or blindly retries. */
    private fun reconcileSubmission(state: WorkflowSnapshot, nodes: List<AccessibilityNodeInfo>) {
        val response = loadSourceResponse(state)
        if (response == null) {
            markUnknown("Pending transfer record is missing or failed integrity verification.")
            return
        }
        val exactMatches = nodes.filter {
            it.isVisibleToUser && it.text?.toString() == response.exactText
        }
        val composers = nodes.filter { it.isVisibleToUser && it.isEditable }
        if (exactMatches.size == 1 && composers.none { it.text?.toString() == response.exactText }) {
            // Exact text is only a candidate: without a taught user-message role it is not
            // enough to transition PENDING to SENT.
            markUnknown("A matching destination text was found, but its user-message identity is unverified; no retry was attempted.")
            return
        }
        markUnknown("Pending submission could not be reconciled conclusively against the destination UI; no retry was attempted.")
    }

    private fun hasLabel(nodes: List<AccessibilityNodeInfo>, labels: Set<String>) =
        nodes.any { it.isVisibleToUser && hasExactLabel(it, labels) }

    private fun hasExactLabel(node: AccessibilityNodeInfo, labels: Set<String>): Boolean {
        val text = node.text?.toString()?.trim()?.lowercase()
        val description = node.contentDescription?.toString()?.trim()?.lowercase()
        return (text != null && text in labels) || (description != null && description in labels)
    }

    private fun viewportFingerprint(nodes: List<AccessibilityNodeInfo>): String {
        val value = buildString {
            nodes.filter { it.isVisibleToUser }.forEach { node ->
                append(node.className).append('|').append(node.viewIdResourceName).append('|')
                append(node.text ?: "").append('|')
                val rect = Rect().also(node::getBoundsInScreen)
                append(rect.flatten()).append(';')
            }
        }
        return MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }

    private fun saveState(state: WorkflowSnapshot) { WorkflowStore(this).save(state) }

    private fun markUnknown(reason: String) {
        val store = WorkflowStore(this)
        val state = store.load() ?: return
        store.save(state.copy(phase = WorkflowPhase.UNKNOWN, failureReason = reason))
        try {
            updateSourceTransferStatus(state, TransferStatus.UNKNOWN)
        } catch (error: Exception) {
            Log.w(TAG, "Could not update response transfer status while marking UNKNOWN", error)
        }
        Log.w(TAG, reason)
        launchCaptureActivity("com.hooker.action.SHOW_STATUS")
    }

    private fun launchCaptureActivity(action: String) {
        val intent = Intent(this, MainActivity::class.java).apply {
            this.action = action
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        try {
            startActivity(intent)
        } catch (error: Exception) {
            Log.e(TAG, "Could not open Hooker status UI", error)
        }
    }

    override fun onInterrupt() { Log.w(TAG, "Accessibility service interrupted") }
    override fun onDestroy() {
        if (activeService === this) activeService = null
        super.onDestroy()
    }

    private fun Rect.flatten() = "${left},${top},${right},${bottom}"

    private object Labels {
        const val MAX_SCROLL_STEPS = 60
        const val SUBMISSION_VERIFY_EVENTS = 20
        val COPY_LABELS = setOf("copy", "copy response")
        val SEND_LABELS = setOf("send", "send message", "send prompt", "send message to chatgpt")
        val STOP_LABELS = setOf("stop", "stop generating", "stop response")
    }
}
