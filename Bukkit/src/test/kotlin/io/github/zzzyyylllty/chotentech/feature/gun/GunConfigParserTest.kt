package io.github.zzzyyylllty.chotentech.feature.gun

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** 物品段解析的数值钳制回归测试（只走不触发告警的路径：告警需要 TabooLib 平台环境）。 */

class GunConfigParserTest {

    @Test
    fun negativeUsageTimesClampToZero() {
        val gun = requireNotNull(
            GunConfigParser.parseGun(
                "test_gun",
                mapOf("caliber" to "9mm", "usage" to mapOf("reload" to -2.0, "draw" to 0.7)),
            )
        )
        assertEquals(0.0, gun.usage.reload)
        assertEquals(0.7, gun.usage.draw)
    }

    @Test
    fun ammoDamageAndCritAreClamped() {
        val ammo = requireNotNull(
            GunConfigParser.parseAmmo(
                "test_ammo",
                mapOf("caliber" to "9mm", "damage" to -5, "armorDamage" to -1, "critChance" to 150, "stuckChance" to -20),
            )
        )
        assertEquals(0.0, ammo.damage)
        assertEquals(0.0, ammo.armorDamage)
        assertEquals(100.0, ammo.critChance)
        // stuckChance 是修正值，允许为负
        assertEquals(-20.0, ammo.stuckChance)
    }

    @Test
    fun addonSuppressorClampedToUnitRange() {
        val addon = requireNotNull(
            GunConfigParser.parseAddon("test_addon", mapOf("slot" to "MUZZLE", "suppressor" to 2.5))
        )
        assertEquals(1.0, addon.suppressor)
    }
}
