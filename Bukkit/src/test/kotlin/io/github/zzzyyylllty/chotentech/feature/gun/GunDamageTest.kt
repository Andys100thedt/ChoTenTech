package io.github.zzzyyylllty.chotentech.feature.gun

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GunDamageTest {
    @Test
    fun `distance factor is full at range and decays after it`() {
        assertEquals(1.0, GunDamage.distanceFactor(0.0, 32.0), 1e-9)
        assertEquals(1.0, GunDamage.distanceFactor(32.0, 32.0), 1e-9)
        assertEquals(0.7, GunDamage.distanceFactor(48.0, 32.0), 1e-9)
        assertEquals(0.4, GunDamage.distanceFactor(64.0, 32.0), 1e-9)
        assertEquals(0.0, GunDamage.distanceFactor(128.0, 32.0), 1e-9)
    }

    @Test
    fun `negative hit distance cannot increase damage`() {
        assertEquals(1.0, GunDamage.distanceFactor(-10.0, 32.0), 1e-9)
    }

    // ==================== 无敌帧放行 ====================

    @Test
    fun `pellets of the same shot always bypass gun iframes`() {
        assertTrue(GunDamage.iframeBypass(iframesFromGun = true, sameShot = true, sameShooter = true, allowSameShooter = false))
    }

    @Test
    fun `iframes from other sources are never bypassed`() {
        // 当前无敌帧来自近战 / 怪物 / 摔落等：即使是同一次开火的弹丸也不清零
        assertFalse(GunDamage.iframeBypass(iframesFromGun = false, sameShot = true, sameShooter = true, allowSameShooter = true))
        assertFalse(GunDamage.iframeBypass(iframesFromGun = false, sameShot = false, sameShooter = false, allowSameShooter = true))
    }

    @Test
    fun `different shooter keeps vanilla iframes`() {
        assertFalse(GunDamage.iframeBypass(iframesFromGun = true, sameShot = false, sameShooter = false, allowSameShooter = true))
    }

    @Test
    fun `same shooter follow-up shots depend on config`() {
        assertTrue(GunDamage.iframeBypass(iframesFromGun = true, sameShot = false, sameShooter = true, allowSameShooter = true))
        assertFalse(GunDamage.iframeBypass(iframesFromGun = true, sameShot = false, sameShooter = true, allowSameShooter = false))
    }

    // ==================== 护甲（默认 combat 参数） ====================

    @Test
    fun `pierce chance keeps the old thresholds`() {
        assertEquals(0.0, ArmorManager.pierceChance(0.2), 1e-9)
        assertEquals(0.0, ArmorManager.pierceChance(0.35), 1e-9)
        assertEquals(0.5, ArmorManager.pierceChance(0.8), 1e-9)
        assertEquals(1.0, ArmorManager.pierceChance(1.25), 1e-9)
        assertEquals(1.0, ArmorManager.pierceChance(3.0), 1e-9)
    }

    @Test
    fun `pierced damage ratio matches the old formula`() {
        assertEquals(1.0, ArmorManager.piercedDamageRatio(0.0), 1e-9)
        assertEquals(1.0 - 25.0 / 125.0 * 0.5, ArmorManager.piercedDamageRatio(25.0), 1e-9)
    }

    @Test
    fun `blocked leak equals the old 20 percent at the pivot`() {
        assertEquals(0.2, ArmorManager.blockedLeakRatio(25.0, 0.8), 1e-9)
    }

    @Test
    fun `higher defense leaks less when blocked`() {
        val light = ArmorManager.blockedLeakRatio(8.0, 0.8)
        val medium = ArmorManager.blockedLeakRatio(25.0, 0.8)
        val heavy = ArmorManager.blockedLeakRatio(46.0, 0.8)
        assertTrue(light > medium, "light=$light medium=$medium")
        assertTrue(medium > heavy, "medium=$medium heavy=$heavy")
    }

    @Test
    fun `closer to piercing leaks more when blocked`() {
        val weak = ArmorManager.blockedLeakRatio(25.0, 0.2)
        val strong = ArmorManager.blockedLeakRatio(25.0, 1.2)
        assertTrue(strong > weak, "weak=$weak strong=$strong")
    }

    @Test
    fun `blocked leak is clamped`() {
        assertEquals(GunTuning.blockedLeakMin, ArmorManager.blockedLeakRatio(10_000.0, 0.0), 1e-9)
        assertEquals(GunTuning.blockedLeakMax, ArmorManager.blockedLeakRatio(0.0, 100.0), 1e-9)
        // 无护甲时 penRatio 为正无穷：不能算出 NaN
        val leak = ArmorManager.blockedLeakRatio(25.0, Double.POSITIVE_INFINITY)
        assertTrue(leak.isFinite() && leak in GunTuning.blockedLeakMin..GunTuning.blockedLeakMax)
    }

    @Test
    fun `example armors stay close to the old feel`() {
        // 示例护甲防御 8 ~ 46，常见穿甲比 0.35 ~ 1.2：漏伤应落在 0.15 ~ 0.25 附近
        for (def in listOf(8.0, 18.0, 24.0, 46.0)) {
            for (pen in listOf(0.35, 0.8, 1.2)) {
                val leak = ArmorManager.blockedLeakRatio(def, pen)
                assertTrue(leak in 0.13..0.27, "def=$def pen=$pen leak=$leak")
            }
        }
    }
}
