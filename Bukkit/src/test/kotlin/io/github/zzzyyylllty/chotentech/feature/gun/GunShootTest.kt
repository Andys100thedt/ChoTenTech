package io.github.zzzyyylllty.chotentech.feature.gun

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * 射速时钟（tick 计数 + 小数累加器）回归测试。
 *
 * 模拟「按住扳机、每 tick 尝试一次（就绪时可一 tick 多发）」，统计一段时间内的实际发数。
 */
class GunShootTest {

    /** 连续按住 [ticks] 个 tick，返回实际打出的发数。 */
    private fun simulate(interval: Double, ticks: Long, maxPerTick: Int = 4): Int {
        var next = Double.NEGATIVE_INFINITY
        var shots = 0
        for (tick in 0L until ticks) {
            var fired = 0
            while (fired < maxPerTick && GunShoot.fireReady(next, tick)) {
                next = GunShoot.advanceFireClock(next, tick, interval)
                fired++
            }
            if (fired >= maxPerTick && GunShoot.fireReady(next, tick)) next = GunShoot.capFireClock(next, tick)
            shots += fired
        }
        return shots
    }

    @Test
    fun `integer interval fires exactly on schedule`() {
        // 600 发/分钟 = 2 tick 一发：100 tick 内 50 发
        assertEquals(50, simulate(2.0, 100))
    }

    @Test
    fun `fractional interval is exact on average`() {
        // 700 发/分钟 = 1.714 tick 一发；以前 round() 成 2 tick，实际只有 600 发/分钟
        val shots = simulate(1200.0 / 700.0, 1200)
        assertEquals(700, shots, 1)
    }

    @Test
    fun `sub-tick interval fires several shots per tick`() {
        // 1500 发/分钟 = 0.8 tick 一发：1200 tick 内 1500 发
        assertEquals(1500, simulate(0.8, 1200), 1)
    }

    @Test
    fun `shots per tick are capped`() {
        // 间隔 0.1 tick 本应一 tick 10 发，上限 4；起手那一 tick 时钟从当前 tick 起算，只打 1 发
        assertEquals(1 + 99 * 4, simulate(0.1, 100, maxPerTick = 4))
    }

    @Test
    fun `idle time is not banked into a burst`() {
        var next = GunShoot.advanceFireClock(Double.NEGATIVE_INFINITY, 0L, 2.0)
        // 空闲很久后再按：只就绪一发，之后照常等间隔
        assertTrue(GunShoot.fireReady(next, 100L))
        next = GunShoot.advanceFireClock(next, 100L, 2.0)
        assertFalse(GunShoot.fireReady(next, 100L))
        assertFalse(GunShoot.fireReady(next, 101L))
        assertTrue(GunShoot.fireReady(next, 102L))
    }

    private fun assertEquals(expected: Int, actual: Int, tolerance: Int) {
        assertTrue(kotlin.math.abs(expected - actual) <= tolerance, "expected $expected±$tolerance, actual $actual")
    }
}
