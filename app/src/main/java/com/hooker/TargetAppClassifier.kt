package com.hooker

/** Requires both the device-derived package identity and a matching launcher label. */
internal object TargetAppClassifier {
    enum class Role { AGOGO_BROWSER, CHATGPT_ANDROID }

    data class Candidate(val packageName: String, val label: String, val role: Role)

    private const val AGOGO_PACKAGE = "agogo.browser"
    private const val CHATGPT_PACKAGE = "com.openai.chatgpt"

    fun classify(packageName: String, label: String?): Role? {
        val normalized = label?.trim()?.lowercase().orEmpty()
        if (normalized.isEmpty()) return null
        val agogoLabel = normalized.contains("agogo") && !normalized.contains("chatgpt")
        val chatGptLabel = normalized.contains("chatgpt") && !normalized.contains("agogo")
        return when {
            packageName == AGOGO_PACKAGE && agogoLabel -> Role.AGOGO_BROWSER
            packageName == CHATGPT_PACKAGE && chatGptLabel -> Role.CHATGPT_ANDROID
            else -> null
        }
    }

    /** Returns the two unique endpoints only; duplicate or missing roles fail closed. */
    fun uniqueEndpoints(candidates: List<Candidate>): Map<Role, Candidate>? {
        val grouped = candidates.groupBy { it.role }
        if (grouped.keys != Role.values().toSet()) return null
        if (grouped.values.any { it.size != 1 }) return null
        return grouped.mapValues { (_, matches) -> matches.single() }
    }
}
