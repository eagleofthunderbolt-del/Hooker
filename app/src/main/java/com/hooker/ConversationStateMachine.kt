package com.hooker

enum class ConversationState { IDLE, READING, WAITING_FOR_API, SENDING, VERIFYING, ERROR }

class ConversationStateMachine(
    private val onStateChanged: (ConversationState) -> Unit = {}
) {
    @Volatile var state: ConversationState = ConversationState.IDLE
        private set

    @Synchronized
    fun transition(next: ConversationState) {
        val allowed = when (state) {
            ConversationState.IDLE -> setOf(ConversationState.READING)
            ConversationState.READING -> setOf(ConversationState.WAITING_FOR_API, ConversationState.IDLE, ConversationState.ERROR)
            ConversationState.WAITING_FOR_API -> setOf(ConversationState.SENDING, ConversationState.ERROR, ConversationState.IDLE)
            ConversationState.SENDING -> setOf(ConversationState.VERIFYING, ConversationState.ERROR)
            ConversationState.VERIFYING -> setOf(ConversationState.IDLE, ConversationState.ERROR)
            ConversationState.ERROR -> setOf(ConversationState.IDLE)
        }
        check(next in allowed) { "Invalid transition: $state -> $next" }
        state = next
        onStateChanged(next)
    }

    @Synchronized
    fun resetAfterError() {
        if (state == ConversationState.ERROR) transition(ConversationState.IDLE)
    }
}
