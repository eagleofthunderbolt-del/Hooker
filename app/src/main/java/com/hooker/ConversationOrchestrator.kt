package com.hooker

import android.os.Handler
import android.os.Looper
import java.util.concurrent.Executors

/**
 * Runs one bounded request at a time. The caller must supply a message whose
 * assistant boundary and generation-complete status have already been verified.
 */
class ConversationOrchestrator(
    private val httpClient: HookerHttpClient,
    private val insertReply: (String) -> Boolean,
    private val onStateChanged: (ConversationState) -> Unit = {}
) {
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val stateMachine = ConversationStateMachine(onStateChanged)

    @Synchronized
    fun processCompletedAssistantMessage(endpoint: String, message: String): Boolean {
        if (stateMachine.state != ConversationState.IDLE) return false
        if (message.isBlank()) return false

        stateMachine.transition(ConversationState.READING)
        stateMachine.transition(ConversationState.WAITING_FOR_API)
        worker.execute {
            val result = httpClient.requestReply(endpoint, message)
            main.post {
                if (result.isFailure) {
                    stateMachine.transition(ConversationState.ERROR)
                    return@post
                }
                stateMachine.transition(ConversationState.SENDING)
                val inserted = runCatching { insertReply(result.getOrThrow()) }.getOrDefault(false)
                if (!inserted) {
                    stateMachine.transition(ConversationState.ERROR)
                    return@post
                }
                stateMachine.transition(ConversationState.VERIFYING)
                // Insertion is verified by the accessibility action result.
                // A future send implementation must add independent send confirmation.
                stateMachine.transition(ConversationState.IDLE)
            }
        }
        return true
    }

    @Synchronized
    fun resetAfterError() = stateMachine.resetAfterError()

    fun shutdown() {
        worker.shutdownNow()
    }
}
