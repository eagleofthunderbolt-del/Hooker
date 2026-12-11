package com.hooker

import android.view.accessibility.AccessibilityNodeInfo

/**
 * Deliberately fail-closed ChatGPT destination adapter.
 *
 * No ChatGPT composer or Send resource IDs have been verified from a device
 * accessibility dump. This adapter therefore performs no text injection,
 * gesture, or submission until those identifiers and their behavior are known.
 */
internal object ChatGptDestinationAdapter {
    const val PACKAGE_NAME = "com.openai.chatgpt"

    fun send(root: AccessibilityNodeInfo?, payload: String): String {
        if (root?.packageName?.toString() != PACKAGE_NAME) {
            return "FAILED_CHATGPT_WINDOW_NOT_CONFIRMED"
        }
        if (payload.isBlank()) {
            return "FAILED_EMPTY_SOURCE_MESSAGE"
        }

        DiagnosticLogger.w(
            "HookerTransfer",
            "ChatGPT foreground confirmed; transfer safely blocked because composer and Send IDs are not verified"
        )
        return "FAILED_CHATGPT_DESTINATION_UNVERIFIED"
    }
}
