package io.github.zzzyyylllty.chotentech.hook

import io.github.zzzyyylllty.chotentech.data.BodyParts
import io.github.zzzyyylllty.chotentech.data.FRACTURE
import io.github.zzzyyylllty.chotentech.data.IDData
import io.github.zzzyyylllty.chotentech.data.MAJOR_BLEED
import io.github.zzzyyylllty.chotentech.data.MINOR_BLEED
import io.github.zzzyyylllty.chotentech.data.NutritionManager
import io.github.zzzyyylllty.chotentech.data.PlayerBodyHealth
import io.github.zzzyyylllty.chotentech.data.PlayerData
import io.github.zzzyyylllty.chotentech.data.STATUS_EFFECT_TYPES
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TacticalHudFormattingTest {
    @Test
    fun `nutrition warning clears when the last penalized nutrient recovers`() {
        val data = PlayerData(
            playerName = "Test", uuid = "", cid = IDData(0, ""),
            stamina = 100.0, handStamina = 100.0, customHunger = 100.0, customSaturation = 0.0,
            grain = 9.0, vitamin = 9.0, protein = 10.0, fat = 0.0
        )
        assertTrue(NutritionManager.isMalnourished(data))
        data.grain = 10.0
        assertTrue(NutritionManager.isMalnourished(data))
        data.vitamin = 10.0
        assertFalse(NutritionManager.isMalnourished(data))
    }

    @Test
    fun `status icons count occurrences and keep related injuries distinct`() {
        val icons = TacticalHud.effectIcons(listOf(FRACTURE, MINOR_BLEED, MAJOR_BLEED, MINOR_BLEED))
        assertEquals(listOf("", "2", ""), icons.map { it.label })
        assertEquals(3, icons.map { it.glyph }.distinct().size)
        assertEquals(STATUS_EFFECT_TYPES.size,
            STATUS_EFFECT_TYPES.map { TacticalHud.effectIcons(listOf(it)).single().glyph }.distinct().size)
    }

    @Test
    fun `crowded status column counts remaining effect types in its last row`() {
        val types = STATUS_EFFECT_TYPES.take(11)
        val icons = TacticalHud.effectIcons(types + types.first())
        assertEquals(10, icons.size)
        assertEquals("+2", icons.last().label)
    }

    @Test
    fun `maps anatomy aliases and reports missing parts safely`() {
        val body = PlayerBodyHealth()
        assertEquals(100, TacticalHud.health(body, "LEFT_ARM"))
        assertEquals(100, TacticalHud.health(body, "LARM"))
        assertEquals("full", TacticalHud.healthState(body, "left_arm"))
        assertEquals("missing", TacticalHud.healthState(body, "unknown"))
    }

    @Test
    fun `health states and display bands cover damaged and destroyed values`() {
        val body = PlayerBodyHealth()
        body.parts.getValue(BodyParts.HEAD).toughness = 37.0
        assertEquals("damaged", TacticalHud.healthState(body, BodyParts.HEAD))
        assertEquals(82, TacticalHud.health(body, BodyParts.HEAD))
        assertEquals("8", TacticalHud.limbBand(body, BodyParts.HEAD))
        assertEquals(11, TacticalHud.visualBand(body, BodyParts.HEAD))

        val head = body.parts.getValue(BodyParts.HEAD)
        head.apply { toughness = 0.0; destroyed = false }
        assertEquals("depleted", TacticalHud.healthState(body, BodyParts.HEAD))
        assertEquals("1", TacticalHud.limbBand(body, BodyParts.HEAD))
        assertEquals(15, TacticalHud.visualBand(body, BodyParts.HEAD))

        head.destroyed = true
        assertEquals("destroyed", TacticalHud.healthState(body, BodyParts.HEAD))
        assertEquals(0, TacticalHud.health(body, BodyParts.HEAD))
        assertEquals("0", TacticalHud.limbBand(body, BodyParts.HEAD))
        assertEquals(0, TacticalHud.visualBand(body, BodyParts.HEAD))
    }

    @Test
    fun `visual band exposes all sixteen discrete states`() {
        val body = PlayerBodyHealth()
        val head = body.parts.getValue(BodyParts.HEAD)
        head.maxToughness = 100.0
        val bands = (0..100).map { percent ->
            head.toughness = percent.toDouble()
            head.destroyed = percent == 0
            TacticalHud.visualBand(body, BodyParts.HEAD)
        }.toSet() + run {
            head.toughness = 0.0
            head.destroyed = false
            TacticalHud.visualBand(body, BodyParts.HEAD)
        }
        assertEquals((0..15).toSet(), bands)
    }

    @Test
    fun `each sprite reads its own body part and maximum`() {
        val body = PlayerBodyHealth()
        val cases = listOf(
            Triple("head", BodyParts.HEAD, 100 to 14),
            Triple("body", BodyParts.BODY, 76 to 10),
            Triple("stomach", BodyParts.STOMACH, 61 to 8),
            Triple("left_arm", BodyParts.LARM, 45 to 6),
            Triple("right_arm", BodyParts.RARM, 30 to 4),
            Triple("left_leg", BodyParts.LLEG, 15 to 2),
            Triple("right_leg", BodyParts.RLEG, 0 to 0),
        )
        for ((_, id, sample) in cases) {
            val part = body.parts.getValue(id)
            part.toughness = part.maxToughness * sample.first / 100.0
            part.destroyed = sample.first == 0
        }
        for ((sprite, _, sample) in cases) {
            assertEquals(sample.second, TacticalHud.visualBand(body, sprite), sprite)
        }
    }

    @Test
    fun `fitLine clips custom glyph widths and escapes markup`() {
        val clipped = TacticalHud.fitLine("<red>5.56 HP 空尖弹超长描述</red>\n额外行", 70)
        assertTrue(clipped.endsWith("..."))
        assertTrue("\n" !in clipped)
        assertTrue(clipped.startsWith("\\<red>"))
        assertTrue(clipped.length <= 20)
    }

    @Test
    fun `expanded notice fits the complete chamber and mode details`() {
        for (detail in listOf("膛内有弹 无故障", "膛内有弹 严重故障", "开火模式：全自动")) {
            assertEquals(detail, TacticalHud.fitLine(detail, 93))
        }
    }
}
