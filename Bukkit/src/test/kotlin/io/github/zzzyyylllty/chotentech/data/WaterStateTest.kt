package io.github.zzzyyylllty.chotentech.data

import com.google.gson.Gson
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class WaterStateTest {
    @Test fun `ordinary dehydration drops excess damage without spreading or costing health`() {
        val body = PlayerBodyHealth()
        val arm = body.parts.getValue(BodyParts.LARM)
        val head = body.parts.getValue(BodyParts.HEAD)
        arm.toughness = 0.5

        assertEquals(0.0, body.damageAllParts(1.5, toughnessOnly = true))
        assertEquals(0.0, arm.toughness)
        assertEquals(head.maxToughness - 1.5, head.toughness)
    }

    @Test fun `severe dehydration calculates health damage from the pre-hit toughness of every part`() {
        val body = PlayerBodyHealth()
        val arm = body.parts.getValue(BodyParts.LARM)
        val head = body.parts.getValue(BodyParts.HEAD)
        arm.toughness = arm.maxToughness / 2.0

        assertEquals(1.0 + (body.parts.size - 1) * 0.5, body.damageAllParts(2.0, toughnessOnly = false))
        assertEquals(arm.maxToughness / 2.0 - 2.0, arm.toughness)
        assertEquals(head.maxToughness - 2.0, head.toughness)
    }

    @Test fun `old body data without water fields starts hydrated`() {
        val body = Gson().fromJson("{}", PlayerBodyHealth::class.java).normalize()
        assertEquals(100.0, body.water)
        assertEquals(100.0, body.maxWater)
    }

    @Test fun `invalid persisted maximum does not cause dehydration on login`() {
        val body = Gson().fromJson("""{"water":0,"maxWater":0,"dehydrationTicks":4000}""", PlayerBodyHealth::class.java).normalize()
        assertEquals(100.0, body.water)
        assertEquals(100.0, body.maxWater)
        assertEquals(0, body.dehydrationTicks)
    }

    @Test fun `legitimate empty reserve and dehydration timer survive reload`() {
        val body = Gson().fromJson("""{"water":0,"maxWater":100,"dehydrationTicks":4000}""", PlayerBodyHealth::class.java).normalize()
        assertEquals(0.0, body.water)
        assertEquals(4000, body.dehydrationTicks)
    }

    @Test fun `legacy head dehydration migrates to stomach when dehydrated`() {
        val body = PlayerBodyHealth()
        body.water = 0.0
        body.applyEffect("HEAD", DEHYDRATION, 1, 20_000)
        body.applyEffect("HEAD", SEVERE_DEHYDRATION, 2, 30_000)
        body.normalize()
        assertFalse(body.parts.getValue("HEAD").effects.containsKey(DEHYDRATION))
        assertFalse(body.parts.getValue("HEAD").effects.containsKey(SEVERE_DEHYDRATION))
        assertEquals(1, body.parts.getValue("STOMACH").effects.getValue(DEHYDRATION).level)
        assertEquals(20_000, body.parts.getValue("STOMACH").effects.getValue(DEHYDRATION).remainingDuration)
        assertEquals(2, body.parts.getValue("STOMACH").effects.getValue(SEVERE_DEHYDRATION).level)
        assertEquals(30_000, body.parts.getValue("STOMACH").effects.getValue(SEVERE_DEHYDRATION).remainingDuration)
        body.normalize()
        assertEquals(2, body.parts.getValue("STOMACH").effects.getValue(SEVERE_DEHYDRATION).level)
    }

    @Test fun `hydrated body drops stale dehydration on load`() {
        val body = PlayerBodyHealth()
        body.water = 25.0
        body.dehydrationTicks = 4000
        body.applyEffect("STOMACH", DEHYDRATION)
        body.applyEffect("STOMACH", SEVERE_DEHYDRATION)
        val loaded = Gson().fromJson(Gson().toJson(body), PlayerBodyHealth::class.java).normalize()
        assertEquals(25.0, loaded.water)
        assertEquals(0, loaded.dehydrationTicks)
        assertFalse(loaded.hasEffect(DEHYDRATION))
        assertFalse(loaded.hasEffect(SEVERE_DEHYDRATION))
    }

    @Test fun `nonfinite reserves recover and excessive reserves are clamped`() {
        val body = PlayerBodyHealth()
        body.water = Double.NaN
        body.normalize()
        assertEquals(100.0, body.water)
        body.water = 150.0
        body.normalize()
        assertEquals(100.0, body.water)
    }
}
