package com.hooker

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.graphics.Rect
import android.os.Bundle
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.security.MessageDigest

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
        val state = WorkflowStore(this).load() ?: return
        if (state.phase in setOf(WorkflowPhase.IDLE, WorkflowPhase.COMPLETED, WorkflowPhase.FAILED,
                WorkflowPhase.UNKNOWN, WorkflowPhase.CAPTURING_SOURCE, WorkflowPhase.CAPTURING_DESTINATION,
                WorkflowPhase.SOURCE_COPY_REQUESTED, WorkflowPhase.DESTINATION_COPY_REQUESTED,
                WorkflowPhase.SUBMITTING_DESTINATION)) return
        val packageName = event.packageName?.toString() ?: return
        val expected = when (state.phase) {
            WorkflowPhase.FINDING_SOURCE_LATEST -> state.sourcePackage
            WorkflowPhase.WAITING_DESTINATION_COMPOSER, WorkflowPhase.VERIFYING_DESTINATION_ENTRY,
            WorkflowPhase.VERIFYING_SUBMISSION, WorkflowPhase.FINDING_DESTINATION_REPLY -> state.destinationPackage
            else -> return
        }
        if (packageName != expected) return
        if (event.eventType !in setOf(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
                AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, AccessibilityEvent.TYPE_VIEW_SCROLLED,
                AccessibilityEvent.TYPE_VIEW_FOCUSED, AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED)) return

        val root = rootInActiveWindow ?: return
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        collect(root, nodes, 0)
        try {
            when (state.phase) {
                WorkflowPhase.FINDING_SOURCE_LATEST -> navigateAndCopy(state, nodes, "source")
                WorkflowPhase.WAITING_DESTINATION_COMPOSER -> insertSourceResponse(state, nodes)
                WorkflowPhase.VERIFYING_DESTINATION_ENTRY -> submitVerifiedEntry(state, nodes)
                WorkflowPhase.VERIFYING_SUBMISSION -> verifySubmission(state, nodes)
                WorkflowPhase.FINDING_DESTINATION_REPLY -> navigateAndCopy(state, nodes, "destination")
                else -> Unit
            }
        } catch (error: Exception) {
            markUnknown("Accessibility workflow error: ${error.message ?: error.javaClass.simpleName}")
        } finally {
            nodes.asReversed().forEach { runCatching { it.recycle() } }
        }
    }

    private fun collect(node: AccessibilityNodeInfo, out: MutableList<AccessibilityNodeInfo>, depth: Int) {
        if (depth > 80 || out.size >= 3000) return
        out += node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            collect(child, out, depth + 1)
        }
    }

    private fun navigateAndCopy(state: WorkflowSnapshot, nodes: List<AccessibilityNodeInfo>, slot: String) {
        if (hasLabel(nodes, Labels.STOP_LABELS)) return
        val scrollables = nodes.filter { it.isVisibleToUser && it.isEnabled && it.isScrollable }
        if (scrollables.isNotEmpty()) {
            val ranked = scrollables.map { node ->
                val rect = Rect().also(node::getBoundsInScreen)
                node to rect.width().toLong().coerceAtLeast(0) * rect.height().toLong().coerceAtLeast(0)
            }.sortedByDescending { it.second }
            if (ranked.size > 1 && ranked[0].second == ranked[1].second) {
                markUnknown("Conversation scroll container is ambiguous."); return
            }
            if (state.scrollSteps >= Labels.MAX_SCROLL_STEPS) {
                markUnknown("Latest response was not reached within the scroll limit."); return
            }
            val fingerprint = viewportFingerprint(nodes)
            if (state.previousViewport.isNotEmpty() && state.previousViewport == fingerprint) {
                markUnknown("Conversation scrolling made no observable progress."); return
            }
            if (ranked.first().first.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) {
                saveState(state.copy(scrollSteps = state.scrollSteps + 1, previousViewport = fingerprint))
                return
            }
        }

        val copies = nodes.filter { it.isVisibleToUser && it.isEnabled && hasExactLabel(it, Labels.COPY_LABELS) &&
            (it.isClickable || it.actionList.any { action -> action.id == AccessibilityNodeInfo.ACTION_CLICK }) }
        if (copies.isEmpty()) { markUnknown("No accessible Copy control at the latest scroll boundary."); return }
        val rankedCopies = copies.map { node ->
            val rect = Rect().also(node::getBoundsInScreen)
            node to rect.bottom
        }.sortedByDescending { it.second }
        if (rankedCopies.size > 1 && rankedCopies[0].second == rankedCopies[1].second) {
            markUnknown("Latest Copy control is ambiguous."); return
        }
        val current = WorkflowStore(this).load() ?: state
        val capturingPhase = if (slot == "source") WorkflowPhase.CAPTURING_SOURCE else WorkflowPhase.CAPTURING_DESTINATION
        val requestedPhase = if (slot == "source") WorkflowPhase.SOURCE_COPY_REQUESTED else WorkflowPhase.DESTINATION_COPY_REQUESTED
        saveState(current.copy(phase = requestedPhase))
        if (!rankedCopies.first().first.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            markUnknown("Copy action was rejected; no retry will be attempted."); return
        }
        saveState(current.copy(phase = capturingPhase))
        launchCaptureActivity(if (slot == "source") MainActivity.ACTION_CAPTURE_SOURCE else MainActivity.ACTION_CAPTURE_DESTINATION)
    }

    private fun insertSourceResponse(state: WorkflowSnapshot, nodes: List<AccessibilityNodeInfo>) {
        val response = ResponseMemory(this).load("source")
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
        val response = ResponseMemory(this).load("source")
            ?: return markUnknown("Source response disappeared before submission.")
        val matching = nodes.filter { it.isVisibleToUser && it.isEditable && it.text?.toString() == response.exactText }
        if (matching.size != 1) { markUnknown("Exact composer read-back is not uniquely verified."); return }
        val sends = nodes.filter { it.isVisibleToUser && it.isEnabled && hasExactLabel(it, Labels.SEND_LABELS) &&
            (it.isClickable || it.actionList.any { action -> action.id == AccessibilityNodeInfo.ACTION_CLICK }) }
        if (sends.isEmpty()) { markUnknown("No enabled Send control was recognized."); return }
        val ranked = sends.map { node ->
            val rect = Rect().also(node::getBoundsInScreen)
            node to rect.bottom
        }.sortedByDescending { it.second }
        if (ranked.size > 1 && ranked[0].second == ranked[1].second) {
            markUnknown("Send control is ambiguous."); return
        }
        saveState(state.copy(phase = WorkflowPhase.SUBMITTING_DESTINATION))
        if (!ranked.first().first.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            markUnknown("Send action was rejected; automatic retry is disabled."); return
        }
        saveState(state.copy(phase = WorkflowPhase.VERIFYING_SUBMISSION))
    }

    private fun verifySubmission(state: WorkflowSnapshot, nodes: List<AccessibilityNodeInfo>) {
        val response = ResponseMemory(this).load("source")
            ?: return markUnknown("Source response missing during submission verification.")
        val composers = nodes.filter { it.isVisibleToUser && it.isEditable }
        val empty = composers.size == 1 && composers.single().text.isNullOrEmpty()
        val messageVisible = nodes.any { !it.isEditable && it.isVisibleToUser && it.text?.toString() == response.exactText }
        if (empty && messageVisible) {
            saveState(state.copy(phase = WorkflowPhase.FINDING_DESTINATION_REPLY, scrollSteps = 0, previousViewport = ""))
        } else if (state.scrollSteps >= Labels.SUBMISSION_VERIFY_EVENTS) {
            markUnknown("Send was dispatched once, but the UI did not prove the exact message was submitted.")
        } else saveState(state.copy(scrollSteps = state.scrollSteps + 1))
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
        Log.w(TAG, reason)
        launchCaptureActivity("com.hooker.action.SHOW_STATUS")
    }

    private fun launchCaptureActivity(action: String) {
        val intent = Intent(this, MainActivity::class.java).apply {
            this.action = action
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        runCatching { startActivity(intent) }.onFailure { Log.e(TAG, "Could not open Hooker status UI", it) }
    }

    override fun onInterrupt() { Log.w(TAG, "Accessibility service interrupted") }
    override fun onDestroy() {
        if (activeService === this) activeService = null
        super.onDestroy()
    }

    private fun Rect.flatten() = "${left},${top},${right},${bottom}"

    private object Labels {
        const val Labels.MAX_SCROLL_STEPS = 60
        const val Labels.SUBMISSION_VERIFY_EVENTS = 20
        val Labels.COPY_LABELS = setOf("copy", "copy response")
        val Labels.SEND_LABELS = setOf("send", "send message", "send prompt", "send message to chatgpt")
        val Labels.STOP_LABELS = setOf("stop", "stop generating", "stop response")
    }
}
