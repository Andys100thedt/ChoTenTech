package io.github.zzzyyylllty.chotentech.data

/**
 * Pure treatment transaction, shared by the runtime and regression tests.
 *
 * 医疗包只处理「移除伤势 + 恢复韧性」。血量不再由医疗包直接恢复，
 * 而是交给 `natural_health_regen` 驱动的自然恢复（见 `listener/onFoodTimer.kt`）。
 */
object BodyTreatment {
    data class Result(val durability: Double, val treated: Double,
                      val changed: Boolean, val blocked: Boolean = false)

    private sealed interface Operation {
        data class Repair(val amount: Double) : Operation
        data class Remove(val type: String, val cost: Double) : Operation
    }

    private fun next(part: BodyPart, durability: Double, alreadyTreated: Double,
                     maxHeal: Double, healSpeed: Double, healRate: Double,
                     removeDebuff: Map<String, Double>): Operation? {
        if (part.destroyed || durability <= 0.000001) return null
        val amount = minOf(part.maxToughness - part.toughness, maxHeal - alreadyTreated,
            healSpeed, if (healRate > 0) durability / healRate else Double.MAX_VALUE)
        if (amount > 1e-9) return Operation.Repair(amount)
        return removeDebuff.entries.firstOrNull { (type, cost) ->
            type in part.effects && cost <= durability + 1e-9
        }?.let { Operation.Remove(it.key, it.value) }
    }

    fun canTreat(part: BodyPart, durability: Double, alreadyTreated: Double, config: HealConfig): Boolean =
        next(part, durability, alreadyTreated, config.maxHeal, config.healSpeed,
            config.healRate, config.removeDebuff) != null

    fun apply(body: PlayerBodyHealth, partId: String?, durability: Double, alreadyTreated: Double,
              maxHeal: Double, healSpeed: Double, healRate: Double,
              removeDebuff: Map<String, Double>): Result {
        val part = body.parts[partId] ?: return Result(durability, 0.0, false, true)
        return when (val op = next(part, durability, alreadyTreated, maxHeal, healSpeed, healRate, removeDebuff)) {
            is Operation.Repair -> {
                val restored = part.heal(op.amount)
                Result((durability - restored * healRate).coerceAtLeast(0.0), restored, restored > 0)
            }
            is Operation.Remove -> {
                part.effects.remove(op.type)
                if (op.type == MAJOR_BLEED) body.applyEffect(part.id, WOUND, durationMs = 240_000)
                Result((durability - op.cost).coerceAtLeast(0.0), 0.0, true)
            }
            null -> Result(durability, 0.0, false, part.destroyed || part.effects.keys.any { it in removeDebuff })
        }
    }
}
