package com.hooker

import org.junit.Assert.assertTrue
import org.junit.Test

class BaselineTest {
    @Test
    fun ciRunsUnitTests() {
        assertTrue("If this fails, JUnit is misconfigured", true)
    }
}
