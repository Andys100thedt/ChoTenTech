package io.github.zzzyyylllty.chotentech.feature.gun

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class GunWearTest {

    @Test
    fun defaultActionAndMalfunctionWearMatchesConfiguredDefaults() {
        val settings = GunWearSettings()

        assertEquals(1.0, settings.magazineAction)
        assertEquals(20.0, jamDurabilityPenalty(GunActionConstants.JAM_STUCK, settings))
        assertEquals(50.0, jamDurabilityPenalty(GunActionConstants.JAM_SEVERE, settings))
        assertEquals(50.0, jamDurabilityPenalty(GunActionConstants.JAM_SEVERE + 1, settings))
        assertEquals(0.0, jamDurabilityPenalty(0, settings))
    }

    @Test
    fun malfunctionWearCanBeChangedAndNeverBeNegative() {
        val settings = GunWearSettings(magazineAction = 2.5, normalJam = 7.0, severeJam = 13.0)

        assertEquals(7.0, jamDurabilityPenalty(GunActionConstants.JAM_STUCK, settings))
        assertEquals(13.0, jamDurabilityPenalty(GunActionConstants.JAM_SEVERE, settings))
        assertEquals(0.0, jamDurabilityPenalty(GunActionConstants.JAM_STUCK, GunWearSettings(normalJam = -1.0)))
    }
}
