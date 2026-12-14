package com.hooker

/** Official Android package identifiers for Hooker's supported diagnostic targets. */
internal object TargetApplications {
    const val CHATGPT_PACKAGE = "com.openai.chatgpt"
    const val DEEPSEEK_PACKAGE = "com.deepseek.chat"

    private val supportedPackages = setOf(CHATGPT_PACKAGE, DEEPSEEK_PACKAGE)

    fun isSupportedPackage(packageName: String?): Boolean =
        !packageName.isNullOrBlank() && packageName in supportedPackages
}
