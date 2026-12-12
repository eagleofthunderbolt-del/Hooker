package com.hooker

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

internal class ChatGptDestinationAdapter(
    private val service: AccessibilityService,
    private val onFinished: (String) -> Unit
) {
    companion object {
        const val PACKAGE_NAME = "com.openai.chatgpt"
        private const val TAG = "HookerTransfer"
        private const val DEADLINE = 15_000L
        private const val INSERTION_TIMEOUT = 2_000L
        private const val MAX_NODES = 15_000
        private const val MAX_DEPTH = 50
        private const val EDGE = 5
        private const val SEND_EDGE = 50
        private const val MAX_SEND_BUTTON_SIZE = 150
    }
    private enum class Stage { IDLE, FOREGROUND, PREFLIGHT, INSERTION, GESTURE, VERIFY, FINISHED }
    private data class Match(val node: AccessibilityNodeInfo, val bounds: Rect)
    private data class ComposerSearch(val match: Match?, val count: Int, val incomplete: Boolean)
    private class Scan {
        var count = 0
        var incomplete = false
        var found = false
    }
    private val handler = Handler(Looper.getMainLooper())
    private val scheduler = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "HookerChatGPTWatchdog").apply { isDaemon = true }
    }
    private val expired = AtomicBoolean(false)
    private var stage = Stage.IDLE
    private var payload = ""
    private var startUptime = 0L
    private var windowId = -1
    private var candidateWindow = -1
    private var stableSince = 0L
    private var composerBounds: Rect? = null
    private var insertionStartUptime = 0L
    private var lastInsertionComposerFound = false
    private var lastInsertionTextEqual = false
    private var lastInsertionBoundsChanged = false
    private var gestureAttempted = false
    private var gestureDone = false
    private var poll: Runnable? = null

    val isRunning get() = stage != Stage.IDLE && stage != Stage.FINISHED

    fun start(value: String): Boolean {
        if (isRunning || value.isBlank()) return false
        payload = value
        stage = Stage.FOREGROUND
        startUptime = SystemClock.uptimeMillis()
        expired.set(false)
        scheduler.schedule({
            expired.set(true)
            handler.post { if (isRunning) finish(timeoutResult()) }
        }, DEADLINE, TimeUnit.MILLISECONDS)
        DiagnosticLogger.i(TAG, "ChatGPT transfer started; payloadChars=${value.length}; deadlineMs=$DEADLINE")
        schedule(0L)
        return true
    }

    private fun schedule(delay: Long = 150L) {
        if (!isRunning) return
        poll?.let(handler::removeCallbacks)
        val next = Runnable { poll = null; advance() }
        poll = next
        if (!handler.postDelayed(next, delay)) finish("FAILED_POLL_SCHEDULING")
    }

    private fun deadline(): Boolean {
        if (!expired.get() && SystemClock.uptimeMillis() - startUptime < DEADLINE) return false
        if (isRunning) finish(timeoutResult())
        return true
    }

    private fun advance() {
        if (!isRunning || deadline()) return
        val root = service.rootInActiveWindow
        if (root == null) {
            if (stage == Stage.FOREGROUND) { schedule(); return }
            if (stage == Stage.INSERTION && SystemClock.uptimeMillis() - insertionStartUptime < INSERTION_TIMEOUT) {
                DiagnosticLogger.i(TAG, "Insertion poll: root unavailable; elapsedMs=${SystemClock.uptimeMillis() - insertionStartUptime}")
                schedule(); return
            }
            if (stage == Stage.INSERTION) finish("FAILED_INSERTION_TIMEOUT")
            else finish("FAILED_CHATGPT_WINDOW_LOST")
            return
        }
        try {
            if (root.packageName?.toString() != PACKAGE_NAME) {
                if (stage == Stage.FOREGROUND) { candidateWindow = -1; schedule() }
                else finish("FAILED_CHATGPT_WINDOW_CHANGED")
                return
            }
            if (stage == Stage.FOREGROUND) {
                if (candidateWindow != root.windowId) {
                    candidateWindow = root.windowId
                    stableSince = SystemClock.uptimeMillis()
                    schedule(); return
                }
                if (SystemClock.uptimeMillis() - stableSince < 1_000L) { schedule(); return }
                windowId = root.windowId
                stage = Stage.PREFLIGHT
            } else if (root.windowId != windowId) {
                finish("FAILED_CHATGPT_WINDOW_CHANGED"); return
            }
            when (stage) {
                Stage.PREFLIGHT -> preflight(root)
                Stage.INSERTION -> insertVerifiedThenSend(root)
                Stage.GESTURE -> if (gestureDone) stage = Stage.VERIFY
                Stage.VERIFY -> verify(root)
                else -> Unit
            }
        } catch (e: Exception) {
            DiagnosticLogger.e(TAG, "ChatGPT adapter exception stage=$stage type=${e.javaClass.simpleName}")
            finish("FAILED_ADAPTER_EXCEPTION")
            return
        } finally { root.recycle() }
        if (isRunning) schedule()
    }

    private fun preflight(root: AccessibilityNodeInfo) {
        val window = Rect().also(root::getBoundsInScreen)
        if (window.isEmpty) { finish("FAILED_ACTIVE_WINDOW_BOUNDS"); return }
        val gate = ChatGptSafetyGate.evaluate(root, window)
        DiagnosticLogger.i(TAG, "ChatGPT safety gate=${gate.status}; reason=${gate.reason}")
        if (gate.status != ChatGptSafetyGate.Status.PASS) {
            finish(when (gate.status) {
                ChatGptSafetyGate.Status.FAILED_CONTEXT_LIMIT -> "FAILED_CONTEXT_LIMIT"
                ChatGptSafetyGate.Status.FAILED_COMPOSER_NOT_FOUND -> "FAILED_COMPOSER_NOT_FOUND"
                else -> "FAILED_SAFETY_CHECK"
            }); return
        }
        val composer = findComposer(root, window) ?: run { finish("FAILED_COMPOSER_NOT_FOUND"); return }
        try {
            if (gate.composerBounds != composer.bounds) { finish("FAILED_COMPOSER_CHANGED_AFTER_GATE"); return }
            if (composer.node.text?.toString().orEmpty().isNotEmpty()) { finish("FAILED_DIRTY_COMPOSER"); return }
            val send = findSend(root, composer.bounds, window) ?: run { finish("FAILED_SEND_AMBIGUOUS_OR_MISSING"); return }
            send.node.recycle()

            val baseline = scanPayload(root, payload, composer.bounds)
            if (baseline.incomplete) { finish("FAILED_BASELINE_TRAVERSAL_INCOMPLETE"); return }
            if (baseline.found) { finish("FAILED_PREEXISTING_PAYLOAD"); return }
            if (deadline()) return

            val fresh = service.rootInActiveWindow ?: run { finish("FAILED_CHATGPT_WINDOW_LOST"); return }
            try {
                if (fresh.packageName?.toString() != PACKAGE_NAME || fresh.windowId != windowId) {
                    finish("FAILED_CHATGPT_WINDOW_CHANGED"); return
                }
                val freshWindow = Rect().also(fresh::getBoundsInScreen)
                val current = findComposer(fresh, freshWindow) ?: run { finish("FAILED_COMPOSER_CHANGED_BEFORE_INSERTION"); return }
                try {
                    if (current.bounds != composer.bounds || current.node.text?.toString().orEmpty().isNotEmpty()) {
                        finish("FAILED_COMPOSER_CHANGED_BEFORE_INSERTION"); return
                    }
                    if (deadline()) return
                    val args = Bundle().apply {
                        putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, payload)
                    }
                    if (!current.node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
                        finish("FAILED_SET_TEXT_ACTION_REJECTED"); return
                    }
                    composerBounds = Rect(current.bounds)
                    insertionStartUptime = SystemClock.uptimeMillis()
                    DiagnosticLogger.i(TAG, "ACTION_SET_TEXT accepted; insertionStartUptime=$insertionStartUptime; initialBounds=${current.bounds}")
                    stage = Stage.INSERTION
                } finally { current.node.recycle() }
            } finally { fresh.recycle() }
        } finally { composer.node.recycle() }
    }

    private fun insertVerifiedThenSend(root: AccessibilityNodeInfo) {
        val initialBounds = composerBounds ?: run { finish("FAILED_COMPOSER_STATE_LOST"); return }
        val elapsed = SystemClock.uptimeMillis() - insertionStartUptime
        if (elapsed >= INSERTION_TIMEOUT) {
            DiagnosticLogger.i(TAG, "Insertion verification expired; elapsedMs=$elapsed; composerFound=$lastInsertionComposerFound; textEqual=$lastInsertionTextEqual; boundsChanged=$lastInsertionBoundsChanged")
            finish("FAILED_INSERTION_TIMEOUT")
            return
        }
        val window = Rect().also(root::getBoundsInScreen)
        val search = findComposerDetailed(root, window)
        if (search.incomplete || search.count > 1) {
            search.match?.node?.recycle()
            finish(if (search.incomplete) "FAILED_INSERTION_TRAVERSAL_INCOMPLETE" else "FAILED_COMPOSER_AMBIGUOUS_AFTER_INSERTION")
            return
        }
        val composer = search.match
        if (composer == null) {
            // Keep the last positive observation for the expiry summary; this poll is separately logged as absent.
            DiagnosticLogger.i(TAG, "Insertion poll: elapsedMs=$elapsed; composerFound=false; textEqual=false; boundsChanged=unknown")
            schedule()
            return
        }
        val exact = composer.node.text?.toString() == payload
        val changed = composer.bounds != initialBounds
        lastInsertionComposerFound = true
        lastInsertionTextEqual = exact
        lastInsertionBoundsChanged = changed
        DiagnosticLogger.i(TAG, "Insertion poll: elapsedMs=$elapsed; composerFound=true; textEqual=$exact; boundsChanged=$changed")
        composer.node.recycle()
        if (!exact) { schedule(); return }

        if (deadline()) return
        val fresh = service.rootInActiveWindow ?: run {
            if (SystemClock.uptimeMillis() - insertionStartUptime < INSERTION_TIMEOUT) schedule()
            else finish("FAILED_INSERTION_TIMEOUT")
            return
        }
        try {
            if (fresh.packageName?.toString() != PACKAGE_NAME || fresh.windowId != windowId) {
                finish("FAILED_CHATGPT_WINDOW_CHANGED"); return
            }
            val w = Rect().also(fresh::getBoundsInScreen)
            val current = findComposerDetailed(fresh, w)
            if (current.incomplete || current.count > 1) {
                current.match?.node?.recycle()
                finish(if (current.incomplete) "FAILED_INSERTION_TRAVERSAL_INCOMPLETE" else "FAILED_COMPOSER_CHANGED_BEFORE_SEND")
                return
            }
            if (current.count == 0 || current.match == null) { schedule(); return }
            try {
                if (current.match.node.text?.toString() != payload) {
                    finish("FAILED_INSERTION_CHANGED_BEFORE_SEND"); return
                }
                val send = findSend(fresh, current.match.bounds, w)
                    ?: run { finish("FAILED_SEND_AMBIGUOUS_OR_MISSING"); return }
                send.node.recycle()
            } finally { current.match.node.recycle() }
        } finally { fresh.recycle() }

        if (deadline()) return
        val live = service.rootInActiveWindow ?: run {
            if (SystemClock.uptimeMillis() - insertionStartUptime < INSERTION_TIMEOUT) schedule()
            else finish("FAILED_INSERTION_TIMEOUT")
            return
        }
        try {
            if (live.packageName?.toString() != PACKAGE_NAME || live.windowId != windowId) {
                finish("FAILED_CHATGPT_WINDOW_CHANGED"); return
            }
            val liveWindow = Rect().also(live::getBoundsInScreen)
            val current = findComposerDetailed(live, liveWindow)
            if (current.incomplete || current.count > 1) {
                current.match?.node?.recycle()
                finish(if (current.incomplete) "FAILED_INSERTION_TRAVERSAL_INCOMPLETE" else "FAILED_COMPOSER_CHANGED_BEFORE_SEND")
                return
            }
            if (current.count == 0 || current.match == null) { schedule(); return }
            try {
                if (current.match.node.text?.toString() != payload) {
                    finish("FAILED_INSERTION_CHANGED_BEFORE_SEND"); return
                }
                val send = findSend(live, current.match.bounds, liveWindow)
                    ?: run { finish("FAILED_SEND_AMBIGUOUS_OR_MISSING"); return }
                try { dispatchSend(send) } finally { send.node.recycle() }
            } finally { current.match.node.recycle() }
        } finally { live.recycle() }
    }

    private fun dispatchSend(send: Match) {
        if (gestureAttempted) { finish("FAILED_DUPLICATE_SEND_GUARD"); return }
        val b = Rect(send.bounds)
        if (b.isEmpty || !send.node.isEnabled || !send.node.isVisibleToUser || !send.node.isClickable) {
            finish("FAILED_SEND_UNAVAILABLE"); return
        }
        if (deadline()) return
        if (SystemClock.uptimeMillis() - insertionStartUptime >= INSERTION_TIMEOUT) {
            finish("FAILED_INSERTION_TIMEOUT")
            return
        }
        val path = Path().apply { moveTo(b.centerX().toFloat(), b.centerY().toFloat()) }
        val gesture = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0L, 50L)).build()

        // Final deadline check is adjacent to the irreversible dispatch. No further tree work occurs here.
        if (deadline()) return
        if (SystemClock.uptimeMillis() - insertionStartUptime >= INSERTION_TIMEOUT) {
            finish("FAILED_INSERTION_TIMEOUT")
            return
        }
        if (gestureAttempted) { finish("FAILED_DUPLICATE_SEND_GUARD"); return }
        gestureAttempted = true
        stage = Stage.GESTURE
        val accepted = service.dispatchGesture(gesture, object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription) {
                if (isRunning && stage == Stage.GESTURE) { gestureDone = true; schedule(0L) }
            }
            override fun onCancelled(gestureDescription: GestureDescription) {
                if (isRunning && stage == Stage.GESTURE) finish("FAILED_SEND_GESTURE_CANCELLED")
            }
        }, handler)
        if (!accepted) finish("FAILED_SEND_GESTURE_DISPATCH_REJECTED")
        else DiagnosticLogger.i(TAG, "One Send gesture dispatched using live bounds=$b")
    }

    private fun verify(root: AccessibilityNodeInfo) {
        val w = Rect().also(root::getBoundsInScreen)
        val search = findComposerDetailed(root, w)
        if (search.incomplete) {
            search.match?.node?.recycle()
            finish("FAILED_VERIFICATION_TRAVERSAL_INCOMPLETE")
            return
        }
        if (search.count > 1) {
            search.match?.node?.recycle()
            finish("FAILED_COMPOSER_AMBIGUOUS_DURING_VERIFY")
            return
        }
        val c = search.match ?: return
        val currentBounds = Rect(c.bounds)
        val empty = try { c.node.text?.toString().orEmpty().isEmpty() }
        finally { c.node.recycle() }
        if (!empty) return
        val evidence = scanPayload(root, payload, currentBounds)
        if (evidence.incomplete) finish("FAILED_VERIFICATION_TRAVERSAL_INCOMPLETE")
        else if (evidence.found) finish("SUCCEEDED_UI_CONFIRMED")
    }

    private fun scanPayload(root: AccessibilityNodeInfo, expected: String, composer: Rect): Scan {
        val result = Scan()
        walk(root, 0, result) { node ->
            val b = Rect().also(node::getBoundsInScreen)
            val inside = !b.isEmpty && b.left >= composer.left - EDGE && b.top >= composer.top - EDGE &&
                b.right <= composer.right + EDGE && b.bottom <= composer.bottom + EDGE
            val ancestor = !b.isEmpty && b.contains(composer)
            if (!inside && !ancestor && node.isVisibleToUser &&
                (node.text?.toString() == expected || node.contentDescription?.toString() == expected)
            ) result.found = true
        }
        return result
    }

    private fun findComposer(root: AccessibilityNodeInfo, window: Rect): Match? {
        val result = findComposerDetailed(root, window)
        if (result.incomplete || result.count != 1) {
            result.match?.node?.recycle()
            return null
        }
        return result.match
    }

    private fun findComposerDetailed(root: AccessibilityNodeInfo, window: Rect): ComposerSearch {
        val found = mutableListOf<Match>()
        val scan = Scan()
        walk(root, 0, scan) { n ->
            val b = Rect().also(n::getBoundsInScreen)
            val threshold = window.top + window.height() * 0.60f
            if (n.className?.toString() == "android.widget.EditText" && n.isEditable &&
                n.isEnabled && n.isClickable && n.isVisibleToUser && !b.isEmpty &&
                b.top > threshold && b.left >= window.left && b.top >= window.top &&
                b.right <= window.right && b.bottom <= window.bottom
            ) found += Match(AccessibilityNodeInfo.obtain(n), Rect(b))
        }
        if (found.size > 1) {
            found.drop(1).forEach { it.node.recycle() }
            return ComposerSearch(found.first(), found.size, scan.incomplete)
        }
        return ComposerSearch(found.singleOrNull(), found.size, scan.incomplete)
    }

    private fun findSend(root: AccessibilityNodeInfo, composer: Rect, window: Rect): Match? {
        val found = mutableListOf<Match>()
        val scan = Scan()
        walk(root, 0, scan) { n ->
            val b = Rect().also(n::getBoundsInScreen)
            val verticalOverlap = !b.isEmpty &&
                b.centerY() >= composer.top &&
                b.centerY() <= composer.bottom
            val bottomRightQuadrant = verticalOverlap &&
                b.centerY() >= composer.centerY() &&
                b.left >= composer.centerX()
            val rightEdge = b.right >= composer.right - SEND_EDGE &&
                b.left <= composer.right + SEND_EDGE
            val isButtonSize = b.width() in 1..MAX_SEND_BUTTON_SIZE &&
                b.height() in 1..MAX_SEND_BUTTON_SIZE
            val insideWindow = !b.isEmpty &&
                b.left >= window.left && b.top >= window.top &&
                b.right <= window.right && b.bottom <= window.bottom
            if (n.isClickable && n.isEnabled && n.isVisibleToUser &&
                bottomRightQuadrant && rightEdge && isButtonSize && insideWindow
            ) {
                found += Match(AccessibilityNodeInfo.obtain(n), Rect(b))
            }
        }
        DiagnosticLogger.i(
            TAG,
            "Send discovery: candidates=${found.size}; traversalIncomplete=${scan.incomplete}; composerBounds=$composer"
        )
        if (scan.incomplete || found.size != 1) {
            found.forEach { it.node.recycle() }
            return null
        }
        return found.single()
    }

    private fun walk(node: AccessibilityNodeInfo, depth: Int, scan: Scan, visit: (AccessibilityNodeInfo) -> Unit) {
        if (depth > MAX_DEPTH || scan.count >= MAX_NODES) { scan.incomplete = true; return }
        scan.count++
        try {
            visit(node)
            for (i in 0 until node.childCount) {
                val child = try { node.getChild(i) } catch (_: Exception) { null }
                if (child == null) { scan.incomplete = true; continue }
                try { walk(child, depth + 1, scan, visit) } finally { child.recycle() }
            }
        } catch (_: Exception) { scan.incomplete = true }
    }

    private fun timeoutResult(): String = if (stage == Stage.VERIFY) "FAILED_SEND_UNCONFIRMED" else "FAILED_GLOBAL_TIMEOUT"

    private fun finish(result: String) {
        if (!isRunning) return
        stage = Stage.FINISHED
        poll?.let(handler::removeCallbacks)
        poll = null
        payload = ""
        composerBounds = null
        scheduler.shutdownNow()
        DiagnosticLogger.i(TAG, "ChatGPT transfer finished result=$result")
        onFinished(result)
    }
    fun cancel() { if (isRunning) finish("FAILED_CANCELLED") }
    fun shutdown() { cancel(); scheduler.shutdownNow() }
}
