package com.hooker.diagnostics

import org.json.JSONObject
import java.nio.charset.StandardCharsets

/** SHA-256 is deliberately not used as anonymization; low-entropy content is guessable. */
object PrivacyRedactor {
    fun describe(value: CharSequence?, unredactedAuthorized: Boolean): JSONObject {
        val text = value?.toString().orEmpty()
        val bytes = text.toByteArray(StandardCharsets.UTF_8)
        return JSONObject()
            .put("redacted", !unredactedAuthorized)
            .put("characterCount", text.length)
            .put("utf8ByteCount", bytes.size)
            .put("value", if (unredactedAuthorized) text else JSONObject.NULL)
            .put("redactionReason", if (unredactedAuthorized) "SESSION_AUTHORIZED_UNREDACTED" else "CONTENT_REDACTED_BY_DEFAULT")
    }
}
