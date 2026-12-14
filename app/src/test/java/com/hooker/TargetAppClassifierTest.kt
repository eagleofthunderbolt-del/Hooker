package com.hooker

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TargetAppClassifierTest {
    @Test fun recognizesAgogoCaseInsensitively() {
        assertEquals(TargetAppClassifier.Role.AGOGO_BROWSER, TargetAppClassifier.classify("Agogo Browser"))
        assertEquals(TargetAppClassifier.Role.AGOGO_BROWSER, TargetAppClassifier.classify("  AGOGO  "))
    }

    @Test fun recognizesChatGptAndroidLabel() {
        assertEquals(TargetAppClassifier.Role.CHATGPT_ANDROID, TargetAppClassifier.classify("ChatGPT"))
        assertEquals(TargetAppClassifier.Role.CHATGPT_ANDROID, TargetAppClassifier.classify("OpenAI ChatGPT"))
    }

    @Test fun rejectsMissingAndUnrelatedLabels() {
        assertNull(TargetAppClassifier.classify(null))
        assertNull(TargetAppClassifier.classify(""))
        assertNull(TargetAppClassifier.classify("Chrome"))
        assertNull(TargetAppClassifier.classify("DeepSeek"))
    }

    @Test fun rejectsAmbiguousLabelsRatherThanGuessing() {
        assertNull(TargetAppClassifier.classify("Agogo ChatGPT"))
    }
}
