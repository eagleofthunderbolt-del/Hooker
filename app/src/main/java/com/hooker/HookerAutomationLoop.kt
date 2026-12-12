package com.hooker

/**
 * Pure read-only decision logic for Hooker's manually triggered automation dry run.
 * This class receives metadata only; it never receives or stores message contents.
 */
internal object HookerAutomationLoop {
    data class Snapshot(
        val sourceChars: Int,
        val sourceAgeMillis: Long,
        val expectedPackage: String?,
        val resolverStatus: String,
        val rootPackage: String?,
        val rootWindowId: Int?,
        val resolvedWindowId: Int,
        val rootVisible: Boolean,
        val left: Int?,
        val top: Int?,
        val right: Int?,
        val bottom: Int?
    )

    data class Result(
        val status: String,
        val sourceChars: Int,
        val targetWindowId: Int?,
        val intendedTransfer: Boolean,
        val reason: String
    )

    fun evaluate(snapshot: Snapshot): Result {
        fun failed(status: String, reason: String) = Result(
            status = status,
            sourceChars = snapshot.sourceChars.coerceAtLeast(0),
            targetWindowId = null,
            intendedTransfer = false,
            reason = reason
        )

        if (snapshot.sourceChars <= 0) {
            return failed("FAILED_SOURCE_EXTRACTION_UNAVAILABLE", "SOURCE_EMPTY")
        }
        if (snapshot.sourceAgeMillis < 0L || snapshot.sourceAgeMillis > 300_000L) {
            return failed("FAILED_SOURCE_EXTRACTION_STALE_OR_UNTIMED", "SOURCE_AGE_OUTSIDE_5_MINUTE_WINDOW")
        }
        if (snapshot.expectedPackage != "com.openai.chatgpt") {
            return failed("FAILED_CHATGPT_PACKAGE_NOT_DETECTED", "UNEXPECTED_TARGET_PACKAGE")
        }
        if (snapshot.resolverStatus != "FOUND") {
            return failed("FAILED_TARGET_RESOLUTION", snapshot.resolverStatus)
        }
        if (snapshot.rootPackage != snapshot.expectedPackage) {
            return failed("FAILED_TARGET_PACKAGE_MISMATCH", "ROOT_PACKAGE_MISMATCH")
        }
        if (snapshot.rootWindowId == null ||
            snapshot.rootWindowId != snapshot.resolvedWindowId
        ) {
            return failed("FAILED_WINDOW_ID_MISMATCH", "ROOT_WINDOW_ASSOCIATION_INVALID")
        }
        if (!snapshot.rootVisible) {
            return failed("FAILED_TARGET_NOT_VISIBLE", "ROOT_NOT_VISIBLE")
        }

        val left = snapshot.left
        val top = snapshot.top
        val right = snapshot.right
        val bottom = snapshot.bottom
        if (left == null || top == null || right == null || bottom == null ||
            right <= left || bottom <= top
        ) {
            return failed("FAILED_TARGET_BOUNDS_INVALID", "EMPTY_OR_MISSING_BOUNDS")
        }

        return Result(
            status = "DRY_RUN_READY",
            sourceChars = snapshot.sourceChars,
            targetWindowId = snapshot.resolvedWindowId,
            intendedTransfer = true,
            reason = "SOURCE_AVAILABLE_WITHIN_5_MINUTES_ROLE_UNVERIFIED_AND_CHATGPT_WINDOW_VERIFIED_NO_ACTION_TAKEN"
        )
    }
}
