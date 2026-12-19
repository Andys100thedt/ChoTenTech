package io.github.zzzyyylllty.chotentech.data

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** `natural_health_regen` 的肢体损毁乘区回归测试。 */
class NaturalHealthRegenTest {

    @Test
    fun `bleeding pauses recovery until every active bleed is cleared`() {
        val data = PlayerData(
            playerName = "Test", uuid = "", cid = IDData(0, ""),
            stamina = 100.0, handStamina = 100.0, customHunger = 100.0, customSaturation = 0.0,
            grain = 50.0, vitamin = 50.0, protein = 50.0, fat = 50.0
        )
        val body = data.bodyHealth
        assertFalse(data.hasActiveBleeding())
        body.applyEffect(BodyParts.LARM, MINOR_BLEED)
        assertTrue(data.hasActiveBleeding())
        body.applyEffect(BodyParts.RLEG, MAJOR_BLEED)
        assertTrue(body.bandage(BodyParts.LARM))
        assertTrue(data.hasActiveBleeding())
        assertTrue(body.bandage(BodyParts.RLEG))
        assertFalse(data.hasActiveBleeding()) // Treated major bleeding leaves a wound.

        data.statusEffects.add(PlayerStatusEffect(MINOR_BLEED, 1, 1))
        assertTrue(data.hasActiveBleeding())
        data.statusEffects.single().remainingDuration = 0
        assertFalse(data.hasActiveBleeding())
    }

    private fun destroy(body: PlayerBodyHealth, vararg ids: String) {
        ids.forEach { body.parts.getValue(it).apply { toughness = 0.0; destroyed = true } }
    }

    @Test
    fun `damage pause lasts ten seconds and expires at exact boundary`() {
        val cooldown = NaturalHealthRegenCooldown()
        val lossAt = 1_000_000_000L
        assertFalse(cooldown.isPaused(lossAt))
        cooldown.recordHealthLoss(lossAt)
        assertTrue(cooldown.isPaused(lossAt))
        assertTrue(cooldown.isPaused(lossAt + 9_999_999_999L))
        assertFalse(cooldown.isPaused(lossAt + 10_000_000_000L))
    }

    @Test
    fun `repeated loss refreshes the full ten second pause`() {
        val cooldown = NaturalHealthRegenCooldown()
        val firstLoss = 10_000_000_000L
        cooldown.recordHealthLoss(firstLoss)
        val secondLoss = firstLoss + 8_000_000_000L
        cooldown.recordHealthLoss(secondLoss)
        assertTrue(cooldown.isPaused(secondLoss + 9_999_999_999L))
        assertFalse(cooldown.isPaused(secondLoss + 10_000_000_000L))
    }

    @Test
    fun `cooldown starts only when an actual decrease is recorded`() {
        val cooldown = NaturalHealthRegenCooldown()
        assertFalse(cooldown.isPaused(50L))
        // Healing/equal health does not call recordHealthLoss; a positive drop does.
        cooldown.recordHealthLoss(100L)
        assertTrue(cooldown.isPaused(100L))
    }

    @Test
    fun `intact body keeps the base value`() {
        assertEquals(1.0, BodyParts.naturalRegenMultiplier(PlayerBodyHealth()), 1e-9)
    }

    @Test
    fun `each destroyed part multiplies by point six`() {
        val body = PlayerBodyHealth()
        destroy(body, "LARM")
        assertEquals(0.6, BodyParts.naturalRegenMultiplier(body), 1e-9)
        destroy(body, "RLEG")
        assertEquals(0.36, BodyParts.naturalRegenMultiplier(body), 1e-9)
        destroy(body, "STOMACH")
        assertEquals(0.216, BodyParts.naturalRegenMultiplier(body), 1e-9)
    }

    @Test
    fun `destroyed head or body always disables natural regeneration`() {
        val head = PlayerBodyHealth()
        destroy(head, "HEAD")
        assertEquals(0.0, BodyParts.naturalRegenMultiplier(head), 1e-9)

        val torso = PlayerBodyHealth()
        destroy(torso, "BODY")
        assertEquals(0.0, BodyParts.naturalRegenMultiplier(torso), 1e-9)

        // 其他部位也损毁时仍为 0，不会被乘法叠出非零值。
        destroy(torso, "LARM", "RLEG")
        assertEquals(0.0, BodyParts.naturalRegenMultiplier(torso), 1e-9)
    }

    @Test
    fun `missing body data is neutral`() {
        assertEquals(1.0, BodyParts.naturalRegenMultiplier(null), 1e-9)
    }
}
