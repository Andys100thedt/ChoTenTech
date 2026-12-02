package io.github.zzzyyylllty.chotentech.feature.gun

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class GunBallisticsTest {
    @Test
    fun `pierce allowance is consumed by each hit and stops at zero`() {
        assertEquals(0, GunBallistics.consumePierce(1))
        assertEquals(1, GunBallistics.consumePierce(2))
        assertEquals(0, GunBallistics.consumePierce(0))
        assertEquals(0, GunBallistics.consumePierce(-1))
    }

    @Test
    fun `low penetration ammo still gets one block and one entity allowance`() {
        // 穿甲 < 50：方块与实体各 1 次（分开计数），打穿一块薄方块后仍能命中后面的目标
        val ammo = AmmoData(id = "test", caliber = "9mm", penetration = 12.0)
        assertEquals(1, GunBallistics.pierceCountOf(ammo))
    }

    @Test
    fun `pierce count grows with penetration and is capped`() {
        assertEquals(2, GunBallistics.pierceCountOf(AmmoData(id = "a", caliber = "c", penetration = 50.0)))
        assertEquals(3, GunBallistics.pierceCountOf(AmmoData(id = "a", caliber = "c", penetration = 100.0)))
        assertEquals(8, GunBallistics.pierceCountOf(AmmoData(id = "a", caliber = "c", penetration = 10_000.0)))
        assertEquals(1, GunBallistics.pierceCountOf(AmmoData(id = "a", caliber = "c", penetration = -50.0)))
    }
}
