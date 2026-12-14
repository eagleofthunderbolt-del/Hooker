package com.hooker

import org.junit.Assert.*
import org.junit.Test

class AccessibilityTreeDumperTest {
    @Test
    fun nonEmptyUnsafeDescriptionIsRedactedWithoutExportingItsLength() {
        val line = AccessibilityTreeDumper.renderNodeDiagnostic(
            depth = 2,
            index = 3,
            className = "android.widget.TextView",
            viewId = "com.example:id/private_label",
            rawDescription = "Private account balance: 12345",
            editable = false,
            clickable = true,
            scrollable = false,
            visible = true,
            enabled = true,
            boundsLeft = 10,
            boundsTop = 20,
            boundsRight = 110,
            boundsBottom = 60,
            childCount = 0,
            ancestorOnly = false
        )

        assertTrue(line.contains("contentDescription=[REDACTED]"))
        assertFalse(line.contains("Private account balance"))
        assertFalse(line.contains("contentDescriptionLength"))
        assertTrue(line.contains("class=android.widget.TextView"))
        assertTrue(line.contains("viewId=com.example:id/private_label"))
        assertTrue(line.contains("clickable=true"))
        assertTrue(line.contains("bounds=[10,20,110,60]"))
        assertTrue(line.contains("childCount=0"))
    }

    @Test
    fun allowlistedDescriptionRemainsAvailableAndStructuralFieldsRemain() {
        val line = AccessibilityTreeDumper.renderNodeDiagnostic(
            depth = 0,
            index = 0,
            className = "android.widget.Button",
            viewId = null,
            rawDescription = "Send",
            editable = false,
            clickable = true,
            scrollable = false,
            visible = true,
            enabled = true,
            boundsLeft = 1,
            boundsTop = 2,
            boundsRight = 3,
            boundsBottom = 4,
            childCount = 1,
            ancestorOnly = true
        )

        assertTrue(line.contains("contentDescription=Send"))
        assertFalse(line.contains("contentDescriptionLength"))
        assertTrue(line.contains("ancestorOnly=true"))
        assertTrue(line.contains("childCount=1"))
    }
}
