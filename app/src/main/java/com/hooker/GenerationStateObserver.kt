package com.hooker

/**
 * Tri-state interpretation of one fresh accessibility snapshot.
 *
 * IDLE_CONFIRMED and GENERATING_CONFIRMED require a unique, app-specific
 * control signature. UNKNOWN covers missing, conflicting, or ambiguous
 * controls. It must never be treated as idle.
 */
internal enum class GenerationObservation {
    IDLE_CONFIRMED,
    GENERATING_CONFIRMED,
    UNKNOWN
}

/** Raw counts are produced from one fresh root snapshot and never retain nodes. */
internal data class GenerationControlCounts(
    val stopCount: Int,
    val sendCount: Int,
    val microphoneCount: Int
) {
    init {
        require(stopCount >= 0 && sendCount >= 0 && microphoneCount >= 0)
    }
}

internal object GenerationStateObserver {
    fun classify(counts: GenerationControlCounts): GenerationObservation {
        val stop = counts.stopCount == 1
        val idleControl = counts.sendCount + counts.microphoneCount == 1
        val noIdleControl = counts.sendCount == 0 && counts.microphoneCount == 0

        return when {
            stop && noIdleControl -> GenerationObservation.GENERATING_CONFIRMED
            counts.stopCount == 0 && idleControl -> GenerationObservation.IDLE_CONFIRMED
            else -> GenerationObservation.UNKNOWN
        }
    }
}

/**
 * Requires a confirmed generation observation followed by stable confirmed
 * idle observations. Unknown observations reset the settling streak.
 */
internal class GenerationCompletionGate(
    private val requiredIdlePolls: Int = 3
) {
    enum class State { WAITING_FOR_GENERATION, GENERATING, SETTLING, COMPLETE }

    private var sawGeneration = false
    private var idleStreak = 0

    init {
        require(requiredIdlePolls > 0)
    }

    fun observe(observation: GenerationObservation): State {
        if (sawGeneration && idleStreak >= requiredIdlePolls) return State.COMPLETE

        return when (observation) {
            GenerationObservation.GENERATING_CONFIRMED -> {
                sawGeneration = true
                idleStreak = 0
                State.GENERATING
            }
            GenerationObservation.IDLE_CONFIRMED -> {
                if (!sawGeneration) {
                    State.WAITING_FOR_GENERATION
                } else {
                    idleStreak++
                    if (idleStreak >= requiredIdlePolls) State.COMPLETE else State.SETTLING
                }
            }
            GenerationObservation.UNKNOWN -> {
                idleStreak = 0
                if (sawGeneration) State.GENERATING else State.WAITING_FOR_GENERATION
            }
        }
    }

    fun hasObservedGeneration(): Boolean = sawGeneration
}
