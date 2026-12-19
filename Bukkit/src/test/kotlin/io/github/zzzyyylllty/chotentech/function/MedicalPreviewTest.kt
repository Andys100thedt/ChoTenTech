package io.github.zzzyyylllty.chotentech.function

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class MedicalPreviewTest {
    @Test fun purpleSqlResidue() {
        for (display in listOf(false, true)) {
            val flags = listOf(display, false)
            assertTrue(MedicalPreview.matches(flags, listOf(19f, 9f, 37f)))
            for (n in 0..42) {
                val slot = if (n == 0) 0 else (n - 1) % 14 + 1
                assertTrue(MedicalPreview.matches(flags, listOf(59f, slot.toFloat(), n.toFloat())))
            }
        }
    }

    @Test fun unrelatedDataIsPreserved() {
        for (values in listOf(emptyList(), listOf(19f, 8f, 37f), listOf(60f), listOf(1.5f),
                listOf(Float.NaN), listOf(0f, 1f, 43f), listOf(1f, 2f))) {
            assertFalse(MedicalPreview.matches(listOf(false, false), values))
        }
        assertFalse(MedicalPreview.matches(emptyList(), listOf(19f)))
        assertFalse(MedicalPreview.matches(listOf(false, true), listOf(19f)))
    }
}
