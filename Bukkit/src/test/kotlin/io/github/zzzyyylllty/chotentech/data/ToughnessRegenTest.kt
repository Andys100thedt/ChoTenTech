package io.github.zzzyyylllty.chotentech.data

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * `toughness_regen` / `toughness_<部位>_regen` 的结算回归测试。
 *
 * 锁定口径：
 * - `toughness_regen` 是**总量**，只按未损毁部位平分，损毁部位不占份额；
 * - 每个部位的 `_regen` 只在该部位未损毁时生效；
 * - 满韧性部位只吃到差值，多余的量不溢出；
 * - 全部部位损毁时恢复属性完全不生效。
 */
class ToughnessRegenTest {

    private fun damaged(loss: Double = 10.0): PlayerBodyHealth {
        val body = PlayerBodyHealth()
        // 每个部位先扣同样的韧性，方便观察恢复量。
        BodyParts.defaults.forEach { (id, max) ->
            body.parts.getValue(id).toughness = (max - loss).coerceAtLeast(0.0)
        }
        return body
    }

    @Test
    fun `total is split equally among intact parts`() {
        val body = damaged(10.0)
        val healed = body.regenToughness(14.0)
        assertEquals(14.0, healed, 1e-9)
        BodyParts.defaults.keys.forEach { id ->
            val part = body.parts.getValue(id)
            assertEquals(BodyParts.defaults.getValue(id) - 8.0, part.toughness, 1e-9)
        }
    }

    @Test
    fun `destroyed parts neither receive nor keep a share`() {
        val body = damaged(10.0)
        body.parts.getValue("LARM").apply { toughness = 0.0; destroyed = true }
        body.parts.getValue("RLEG").apply { toughness = 0.0; destroyed = true }

        val healed = body.regenToughness(10.0)
        // 10 点只分给剩下的 5 个部位，每个 2 点。
        assertEquals(10.0, healed, 1e-9)
        assertEquals(0.0, body.parts.getValue("LARM").toughness, 1e-9)
        assertEquals(0.0, body.parts.getValue("RLEG").toughness, 1e-9)
        assertEquals(BodyParts.defaults.getValue("HEAD") - 8.0, body.parts.getValue("HEAD").toughness, 1e-9)
    }

    @Test
    fun `per-part regen only applies while that part is intact`() {
        val body = damaged(10.0)
        body.parts.getValue("HEAD").apply { toughness = 0.0; destroyed = true }

        val healed = body.regenToughness(0.0) { id -> if (id == "HEAD" || id == "BODY") 2.0 else 0.0 }
        // HEAD 已损毁，只有 BODY 吃到自己的 2 点。
        assertEquals(2.0, healed, 1e-9)
        assertEquals(BodyParts.defaults.getValue("BODY") - 8.0, body.parts.getValue("BODY").toughness, 1e-9)
        assertEquals(0.0, body.parts.getValue("HEAD").toughness, 1e-9)
    }

    @Test
    fun `per-part regen stacks with the shared total`() {
        val body = damaged(10.0)
        val healed = body.regenToughness(7.0) { if (it == "STOMACH") 3.0 else 0.0 }
        // 7/7 = 1 给每个部位，STOMACH 再额外 3 点。
        assertEquals(10.0, healed, 1e-9)
        assertEquals(BodyParts.defaults.getValue("STOMACH") - 6.0, body.parts.getValue("STOMACH").toughness, 1e-9)
        assertEquals(BodyParts.defaults.getValue("HEAD") - 9.0, body.parts.getValue("HEAD").toughness, 1e-9)
    }

    @Test
    fun `a full part wastes its share without spilling over`() {
        val body = damaged(10.0)
        body.parts.getValue("HEAD").toughness = body.parts.getValue("HEAD").maxToughness

        val healed = body.regenToughness(7.0)
        // HEAD 满韧性只吃到 0，其余 6 个部位各 1 点；那张被浪费的 1 点不会转给别人。
        assertEquals(6.0, healed, 1e-9)
        assertEquals(BodyParts.defaults.getValue("BODY") - 9.0, body.parts.getValue("BODY").toughness, 1e-9)
    }

    @Test
    fun `nothing regenerates when every part is destroyed`() {
        val body = PlayerBodyHealth()
        BodyParts.defaults.keys.forEach { body.parts.getValue(it).apply { toughness = 0.0; destroyed = true } }

        assertEquals(0.0, body.regenToughness(100.0) { 100.0 }, 1e-9)
        BodyParts.defaults.keys.forEach { assertEquals(0.0, body.parts.getValue(it).toughness, 1e-9) }
    }

    @Test
    fun `non-positive and non-finite totals are ignored`() {
        val body = damaged(10.0)
        val before = BodyParts.defaults.keys.associateWith { body.parts.getValue(it).toughness }

        assertEquals(0.0, body.regenToughness(0.0), 1e-9)
        assertEquals(0.0, body.regenToughness(-5.0), 1e-9)
        assertEquals(0.0, body.regenToughness(Double.NaN), 1e-9)
        assertEquals(0.0, body.regenToughness(Double.POSITIVE_INFINITY), 1e-9)
        before.forEach { (id, value) -> assertEquals(value, body.parts.getValue(id).toughness, 1e-9) }
    }
}
