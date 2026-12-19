package io.github.zzzyyylllty.chotentech.data

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class StatusEffectTypesTest {
    @Test
    fun `new medical statuses are registered and have HUD glyphs`() {
        val newEffects = setOf(ADRENALINE, RADIATION, DEAFNESS)
        assertTrue(STATUS_EFFECT_TYPES.containsAll(newEffects))
        assertTrue(DEAFNESS in HEAD_ONLY_EFFECTS)

        val iconNames = checkNotNull(javaClass.getResourceAsStream("/tactical-effect-icons.txt"))
            .bufferedReader().useLines { lines -> lines.map { it.substringBefore(' ') }.toSet() }
        assertTrue(iconNames.containsAll(newEffects))
    }
}
