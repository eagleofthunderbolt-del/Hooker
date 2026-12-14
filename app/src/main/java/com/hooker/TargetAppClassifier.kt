package com.hooker

/** Classifies only the two requested endpoints; ambiguous labels fail closed. */
internal object TargetAppClassifier {
    enum class Role { AGOGO_BROWSER, CHATGPT_ANDROID }

    fun classify(label: String?): Role? {
        val normalized = label?.trim()?.lowercase().orEmpty()
        if (normalized.isEmpty()) return null
        val agogo = normalized.contains("agogo")
        val chatGpt = normalized.contains("chatgpt")
        return when {
            agogo && !chatGpt -> Role.AGOGO_BROWSER
            chatGpt && !agogo -> Role.CHATGPT_ANDROID
            else -> null
        }
    }
}
