package io.github.zzzyyylllty.chotentech.feature.gun

import io.github.zzzyyylllty.chotentech.feature.gun.GunActionConstants.JAM_SEVERE
import io.github.zzzyyylllty.chotentech.feature.gun.GunActionConstants.JAM_STUCK
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * 故障处理顺序的回归测试。
 *
 * 锁定的规则：
 * - 严重故障必须「检视弹仓 → 排障 → 拉栓」，检视之前排障不可用；
 * - 普通卡壳仍是「检视弹仓或排障 → 拉栓」；
 * - 耐久归零即报废：不再需要排障，也不能修复。
 */
class SevereJamFlowTest {

    private fun state(
        jam: Int = 0,
        durability: Double = 100.0,
        severeInspected: Boolean = false,
        awaitingRepairBolt: Boolean = false,
    ) = GunState(
        durability = durability,
        heat = 0.0,
        jam = jam,
        chamber = 0,
        mag = "",
        magAmmo = mutableListOf(),
        fireMode = 0,
        worn = 0.0,
        severeInspected = severeInspected,
        awaitingRepairBolt = awaitingRepairBolt,
    )

    @Test
    fun `severe jam requires inspection before troubleshooting`() {
        val unInspected = state(jam = JAM_SEVERE)
        assertTrue(GunMaintenance.needsFix(unInspected))
        assertTrue(GunMaintenance.severeNeedsInspection(unInspected))
        assertEquals("检视弹仓并排障", GunMaintenance.repairPrerequisite(unInspected))

        val inspected = state(jam = JAM_SEVERE, severeInspected = true)
        assertTrue(GunMaintenance.needsFix(inspected))
        assertFalse(GunMaintenance.severeNeedsInspection(inspected))
        assertEquals("排障", GunMaintenance.repairPrerequisite(inspected))
    }

    @Test
    fun `stuck jam keeps the old inspect-or-troubleshoot flow`() {
        val stuck = state(jam = JAM_STUCK)
        assertTrue(GunMaintenance.needsFix(stuck))
        assertFalse(GunMaintenance.severeNeedsInspection(stuck))
        assertEquals("检视弹仓或排障", GunMaintenance.repairPrerequisite(stuck))
    }

    @Test
    fun `gun waiting for bolt no longer needs a fix`() {
        val awaiting = state(jam = JAM_SEVERE, severeInspected = true, awaitingRepairBolt = true)
        assertFalse(GunMaintenance.needsFix(awaiting))
        assertFalse(GunMaintenance.severeNeedsInspection(awaiting))
    }

    @Test
    fun `zero durability means scrapped and never needs a fix`() {
        val scrapped = state(jam = 0, durability = 0.0)
        assertTrue(GunMaintenance.isScrapped(scrapped))
        assertFalse(GunMaintenance.needsFix(scrapped))

        // 即使还带着故障，报废判定也优先，排障/拉栓都会被拒绝。
        val scrappedJammed = state(jam = JAM_SEVERE, durability = 0.0)
        assertTrue(GunMaintenance.isScrapped(scrappedJammed))
    }
}
