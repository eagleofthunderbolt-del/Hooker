package com.hooker.diagnostics

import org.json.JSONObject

/** SHA-256 is deliberately not used as anonymization; low-entropy content is guessable. */
object PrivacyRedactor {
    fun describe(value: CharSequence?, unredactedAuthorized: Boolean, forceRedact: Boolean = false): JSONObject {
        val text = value?.toString().orEmpty()
        val metrics = TextMeasurement.measure(text)
        return JSONObject()
            .put("redacted", !unredactedAuthorized || forceRedact)
            .put("characterCount", metrics.characterCount)
            .put("utf8ByteCount", metrics.utf8ByteCount)
            .put("value", PrivacyPolicy.storedValue(text, unredactedAuthorized, forceRedact) ?: JSONObject.NULL)
            .put("redactionReason", when {
                forceRedact -> "PASSWORD_FIELD_ALWAYS_REDACTED"
                unredactedAuthorized -> "SESSION_AUTHORIZED_UNREDACTED"
                else -> "CONTENT_REDACTED_BY_DEFAULT"
            })
    }
}
