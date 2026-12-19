package io.github.zzzyyylllty.chotentech.data

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class BodyTreatmentTest {
    @Test fun `repair cap is followed by a separate round for each affordable status on target`() {
        val body = PlayerBodyHealth()
        val part = body.parts.getValue("LARM")
        part.toughness = 10.0
        body.applyEffect("LARM", MAJOR_BLEED)
        body.applyEffect("LARM", FRACTURE)
        body.applyEffect("RARM", MINOR_BLEED)
        val costs = linkedMapOf(MAJOR_BLEED to 180.0, FRACTURE to 35.0, MINOR_BLEED to 30.0)
        fun round(dur: Double, treated: Double) =
            BodyTreatment.apply(body, "LARM", dur, treated, 8.0, 8.0, 1.0, costs)
        val repair = round(300.0, 0.0)
        assertEquals(8.0, repair.treated)
        assertEquals(18.0, part.toughness)
        assertTrue(MAJOR_BLEED in part.effects && FRACTURE in part.effects)
        val bleed = round(repair.durability, repair.treated)
        assertEquals(112.0, bleed.durability)
        assertEquals(0.0, bleed.treated)
        assertTrue(WOUND in part.effects && FRACTURE in part.effects)
        assertFalse(MAJOR_BLEED in part.effects)
        val fracture = round(bleed.durability, repair.treated)
        assertEquals(77.0, fracture.durability)
        assertEquals(0.0, fracture.treated)
        assertFalse(FRACTURE in part.effects)
        assertFalse(round(fracture.durability, repair.treated).changed)
        assertTrue(MINOR_BLEED in body.parts.getValue("RARM").effects)
    }

    @Test fun `one use respects the healspeed budget`() {
        val body = PlayerBodyHealth()
        body.parts.getValue("STOMACH").toughness = 20.0
        val result = BodyTreatment.apply(body, "STOMACH",
            100.0, 0.0, 25.0, 10.0, 2.0, emptyMap())
        assertEquals(10.0, result.treated)
        assertEquals(80.0, result.durability)
        // 每点治疗消耗 2 点耐久，且额度只有 10。
        assertEquals(30.0, body.parts.getValue("STOMACH").toughness)
    }

    @Test fun `maxheal caps the total treated across rounds`() {
        val body = PlayerBodyHealth()
        body.parts.getValue("STOMACH").toughness = 1.0
        var durability = 200.0
        var used = 0.0
        repeat(10) {
            val result = BodyTreatment.apply(body, "STOMACH",
                durability, used, 30.0, 30.0, 1.0, emptyMap())
            durability = result.durability
            used += result.treated
        }
        assertEquals(30.0, used, 1e-9)
        assertEquals(31.0, body.parts.getValue("STOMACH").toughness, 1e-9)
    }

    @Test fun `bleed treatment costs durability without using maxheal allowance`() {
        val body = PlayerBodyHealth()
        val part = body.parts.getValue("BODY")
        part.toughness = 25.0
        body.applyEffect("BODY", MINOR_BLEED)
        var durability = 100.0
        var treated = 0.0

        repeat(8) {
            val result = BodyTreatment.apply(body, "BODY", durability, treated,
                maxHeal = 72.0, healSpeed = 8.0, healRate = 1.0,
                removeDebuff = mapOf(MINOR_BLEED to 30.0))
            durability = result.durability
            treated += result.treated
            if (!result.changed) return@repeat
        }

        assertEquals(50.0, treated, 1e-9)
        assertEquals(20.0, durability, 1e-9)
        assertFalse(MINOR_BLEED in part.effects)
    }

    @Test fun `destroyed part refuses both repair and debuff removal`() {
        val body = PlayerBodyHealth()
        body.parts.getValue("LARM").apply { toughness = 0.0; destroyed = true }
        body.applyEffect("LARM", FRACTURE)
        val result = BodyTreatment.apply(body, "LARM",
            100.0, 0.0, 25.0, 25.0, 1.0, mapOf(FRACTURE to 50.0))
        assertTrue(result.blocked)
        assertEquals(100.0, result.durability)
        assertTrue(body.hasEffect(FRACTURE))
    }

    @Test fun `full part skips expensive status and treats cheaper status`() {
        val body = PlayerBodyHealth()
        body.applyEffect("LARM", FRACTURE)
        body.applyEffect("LARM", MINOR_BLEED)
        val costs = linkedMapOf(FRACTURE to 50.0, MINOR_BLEED to 30.0)
        val result = BodyTreatment.apply(body, "LARM", 49.0, 0.0, 25.0, 25.0, 1.0, costs)
        assertTrue(result.changed)
        assertEquals(19.0, result.durability)
        assertEquals(0.0, result.treated)
        assertFalse(body.hasEffect(MINOR_BLEED))
        assertTrue(body.hasEffect(FRACTURE))
        assertTrue(BodyTreatment.apply(body, "LARM", 19.0, 0.0, 25.0, 25.0, 1.0, costs).blocked)
    }

    @Test fun `fractional durability is not rounded away`() {
        val body = PlayerBodyHealth()
        body.parts.getValue("LARM").toughness = 49.0
        val result = BodyTreatment.apply(body, "LARM",
            .5, 0.0, 10.0, 10.0, .25, emptyMap())
        assertEquals(1.0, result.treated)
        assertEquals(.25, result.durability, 1e-9)
        assertEquals(50.0, body.parts.getValue("LARM").toughness)
    }
}
