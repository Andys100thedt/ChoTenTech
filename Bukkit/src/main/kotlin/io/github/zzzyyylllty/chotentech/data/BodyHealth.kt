package io.github.zzzyyylllty.chotentech.data

import com.google.gson.annotations.SerializedName
import kotlin.math.min
import kotlin.math.pow
import kotlin.random.Random

/**
 * Remaining share of a numeric limb penalty while pain relief is active.
 * Pain relief suppresses 100 - (40 / level)% of the penalty.
 */
fun painReliefPenaltyMultiplier(level: Int): Double =
    if (level <= 0) 1.0 else (0.4 / level).coerceIn(0.0, 1.0)

enum class ToughnessDamageSource { DIRECT, DISTRIBUTED, BLEEDING }

/** Returns the final destruction probability for one below-zero toughness settlement. */
fun destructionProbability(
    overkill: Double,
    effects: Set<String>,
    source: ToughnessDamageSource = ToughnessDamageSource.DIRECT,
    adrenalineActive: Boolean = false
): Double {
    if (!overkill.isFinite() || overkill <= 0.0) return 0.0
    var chance = overkill * 0.01
    if (MAJOR_BLEED in effects) chance += 0.10
    if (MINOR_BLEED in effects) chance += 0.05
    if (FRACTURE in effects) chance += 0.05
    chance *= when (source) {
        ToughnessDamageSource.BLEEDING -> 0.2
        ToughnessDamageSource.DISTRIBUTED -> 0.5
        ToughnessDamageSource.DIRECT -> 1.0
    }
    if (adrenalineActive) chance *= 0.5
    return chance.coerceIn(0.0, 1.0)
}

/** IDs and states deliberately remain strings so other body implementations can add parts. */
object BodyParts {
    const val HEAD = "HEAD"
    const val BODY = "BODY"
    const val STOMACH = "STOMACH"
    const val LARM = "LARM"
    const val RARM = "RARM"
    const val LLEG = "LLEG"
    const val RLEG = "RLEG"
    val defaults = linkedMapOf(HEAD to 45.0, BODY to 75.0, STOMACH to 40.0,
        LARM to 50.0, RARM to 50.0, LLEG to 50.0, RLEG to 50.0)
    val names = mapOf(HEAD to "头部", BODY to "身体", STOMACH to "胃部",
        LARM to "左臂", RARM to "右臂", LLEG to "左腿", RLEG to "右腿")
    val limbs = setOf(LARM, RARM, LLEG, RLEG)
    val multipliers = mapOf(HEAD to 2.0, STOMACH to 1.4, BODY to 1.0,
        LARM to 1.0, RARM to 1.0, LLEG to 0.6, RLEG to 0.6)
    val priorities = mapOf(HEAD to 2.0, BODY to 1.5, STOMACH to 1.2)

    /**
     * `natural_health_regen` 实际计算时的乘区。
     *
     * 头部或身体损毁时始终为 0；其余每损毁一个部位叠乘 0.6
     * （损毁一个 = 60%，两个 = 36%，三个 = 21.6%）。
     */
    fun naturalRegenMultiplier(body: BodyHealth?): Double {
        if (body == null) return 1.0
        if (body.parts[HEAD]?.destroyed == true || body.parts[BODY]?.destroyed == true) return 0.0
        return 0.6.pow(body.parts.values.count { it.destroyed })
    }
}

data class BodyPart(
    val id: String,
    var toughness: Double,
    var maxToughness: Double,
    val effects: MutableMap<String, PlayerStatusEffect> = linkedMapOf(),
    var destructionPenalty: Double = 0.0,
    var penaltyTicks: Int = 0,
    var wasDestroyed: Boolean = false,
    /** Versioned so legacy saves can migrate their old zero-toughness destruction flag. */
    var destructionStateVersion: Int = 0,
    @SerializedName(value = "destroyed", alternate = ["destroyedState"])
    var destroyedState: Boolean = false
) {
    var destroyed: Boolean
        get() = destroyedState
        set(value) { destroyedState = value }

    var surgeryMaxLoss: Double = 0.0
        private set

    fun maximumAfterSurgery(base: Double): Double =
        (base * (1.0 - surgeryMaxLoss)).coerceAtLeast(if (surgeryMaxLoss > 0.0) 1.0 else 0.001)

    fun repairDestroyed(restored: Double, maxLoss: Double): Double {
        if (!destroyed || restored <= 0.0) return 0.0
        surgeryMaxLoss = 1.0 - (1.0 - surgeryMaxLoss) * (1.0 - maxLoss)
        maxToughness = (maxToughness * (1.0 - maxLoss)).coerceAtLeast(1.0)
        toughness = min(restored, maxToughness)
        destroyed = false
        return toughness
    }

    val percentage: Double get() = if (maxToughness > 0) (toughness / maxToughness).coerceIn(0.0, 1.0) else 0.0
    val state: String get() = when {
        destroyed -> "DESTROYED"
        toughness <= 0.0 -> "DEPLETED"
        toughness >= maxToughness -> "NORMAL"
        else -> "DAMAGED"
    }
    fun resize(max: Double) {
        val ratio = percentage
        maxToughness = max.coerceAtLeast(0.001)
        toughness = ratio * maxToughness
    }
    fun heal(amount: Double): Double {
        if (destroyed || !amount.isFinite() || amount <= 0) return 0.0
        val healed = min(amount, maxToughness - toughness)
        toughness += healed
        return healed
    }

    fun tickDestructionPenalty(elapsedTicks: Int) {
        if (id != "HEAD" && id != "BODY") return
        if (destroyed && !wasDestroyed) {
            destructionPenalty = (destructionPenalty + .10).coerceAtMost(.30)
            penaltyTicks = 0
        } else if (!destroyed && wasDestroyed) {
            destructionPenalty = (destructionPenalty - if (id == "HEAD") .15 else .10).coerceAtLeast(0.0)
            penaltyTicks = 0
        }
        wasDestroyed = destroyed
        penaltyTicks += elapsedTicks
        val interval = if (destroyed) { if (id == "HEAD") 100 else 400 }
            else { if (id == "HEAD") 80 else 200 }
        while (penaltyTicks >= interval) {
            penaltyTicks -= interval
            destructionPenalty = (destructionPenalty + if (destroyed) .01 else -.01).coerceIn(0.0, .30)
        }
    }
}

interface BodyHealth {
    val parts: Map<String, BodyPart>
    val toughness: Double get() = parts.values.sumOf { it.toughness }
    val maxToughness: Double get() = parts.values.sumOf { it.maxToughness }
    /** Percentage points, 0..100, weighted by each part's maximum. */
    val toughnessPercentage: Double get() = if (maxToughness > 0) toughness / maxToughness * 100 else 0.0
    fun damage(partId: String, amount: Double): Double
}

class PlayerBodyHealth : BodyHealth {
    override var parts: MutableMap<String, BodyPart> = linkedMapOf()
    var water: Double = 100.0
    var maxWater: Double = 100.0
    var dehydrationTicks: Int = 0
    var filterValue: Double = 0.0
    var filterTicks: Int = 0
    var filterDelay: Int = 0
    var onlineTicks: Long = 0
    // Persisted remaining ticks, never wall-clock timestamps: offline time does not advance them.
    var downPhase: String? = null
    var downTicks: Int = 0

    init { normalize() }

    fun normalize(): PlayerBodyHealth {
        if (parts == null) parts = linkedMapOf()
        BodyParts.defaults.forEach { (id, max) -> parts.putIfAbsent(id, BodyPart(id, max, max)) }
        // Legacy profiles used zero toughness as the destroyed flag. New profiles persist the
        // independent state, so an empty but intact part remains empty on subsequent loads.
        parts.values.forEach { part ->
            if (part.destructionStateVersion < 1) {
                part.destroyed = part.toughness <= 0.0
                part.destructionStateVersion = 1
            }
        }
        // An absent/invalid maximum is legacy data, not a genuinely empty water reserve.
        if (!maxWater.isFinite() || maxWater <= 0.0) {
            maxWater = 100.0
            if (!water.isFinite() || water <= 0.0) water = maxWater
        }
        if (!water.isFinite()) water = maxWater
        water = water.coerceIn(0.0, maxWater)
        val head = parts.getValue(BodyParts.HEAD)
        val stomach = parts.getValue(BodyParts.STOMACH)
        if (water > 0.0) {
            dehydrationTicks = 0
            parts.values.forEach {
                it.effects.remove(DEHYDRATION)
                it.effects.remove(SEVERE_DEHYDRATION)
            }
        } else {
            // Existing saves kept dehydration on HEAD. Move it to STOMACH without losing
            // accumulated severity/duration; normalization is intentionally idempotent.
            for (type in listOf(DEHYDRATION, SEVERE_DEHYDRATION)) {
                val old = head.effects.remove(type) ?: continue
                val current = stomach.effects[type]
                stomach.effects[type] = PlayerStatusEffect(type,
                    maxOf(old.level, current?.level ?: 0),
                    maxOf(old.remainingDuration, current?.remainingDuration ?: 0))
            }
        }
        return this
    }

    /** Returns HP damage using the PRE-HIT ratio; overflow only damages toughness. */
    override fun damage(partId: String, amount: Double): Double {
        if (!amount.isFinite() || amount <= 0) return 0.0
        val part = parts[partId.uppercase()] ?: return amount
        val hp = healthDamage(part, amount)
        damageToughness(part.id, amount)
        return hp
    }

    private fun healthDamage(part: BodyPart, amount: Double): Double =
        amount * (1.0 - min(part.percentage, 0.75))

    /** 损伤所有部位，先用受伤前的韧性比例计算生命伤害，再同时结算韧性。 */
    fun damageAllParts(amount: Double, toughnessOnly: Boolean): Double {
        if (!amount.isFinite() || amount <= 0.0) return 0.0
        if (toughnessOnly) {
            damageToughness(parts.keys.associateWith { amount }, ToughnessDamageSource.DISTRIBUTED) { Random.nextDouble() }
            return 0.0
        }
        val hp = parts.values.sumOf { healthDamage(it, amount) }
        damageToughness(parts.keys.associateWith { amount }, ToughnessDamageSource.DISTRIBUTED) { Random.nextDouble() }
        return hp
    }

    /** Each wave is distributed simultaneously; newly destroyed parts propagate their overflow. */
    fun damageToughness(
        partId: String,
        amount: Double,
        source: ToughnessDamageSource = ToughnessDamageSource.DIRECT,
        random: () -> Double = { Random.nextDouble() }
    ) {
        if (!amount.isFinite() || amount <= 0) return
        damageToughness(mapOf(partId.uppercase() to amount), source, random)
    }

    private fun damageToughness(
        initialWave: Map<String, Double>,
        source: ToughnessDamageSource,
        random: () -> Double
    ) {
        var wave = initialWave
        val checkedForDestruction = mutableSetOf<String>()
        repeat(parts.size + 1) {
            var overflow = 0.0
            for ((id, value) in wave) {
                val part = parts[id] ?: continue
                if (!value.isFinite() || value <= 0.0) continue
                val available = part.toughness.coerceAtLeast(0.0)
                val excess = (value - available).coerceAtLeast(0.0)
                if (excess > 0.0 && !part.destroyed && checkedForDestruction.add(id)) {
                    val chance = destructionProbability(excess, part.effects.keys, source, hasEffect(ADRENALINE))
                    if (random().coerceIn(0.0, 1.0) < chance) part.destroyed = true
                }
                val taken = min(available, value)
                part.toughness = (part.toughness - taken).coerceAtLeast(0.0)
                if (excess > 0) overflow += excess * (BodyParts.multipliers[id] ?: 1.0)
            }
            // Empty but intact parts have no capacity for overflow. A later direct hit can still
            // roll destruction against them, while one event cannot keep cycling through them.
            val recipients = parts.values.filter { !it.destroyed && it.toughness > 0.0 }
            if (overflow <= 0 || recipients.isEmpty()) return
            wave = recipients.associate { it.id to overflow / recipients.size }
        }
    }

    fun quickTreatmentPart(): BodyPart? = parts.values.filter { !it.destroyed && it.percentage < 1 }
        .maxByOrNull { (1.0 - it.percentage) * (BodyParts.priorities[it.id] ?: 1.0) }

    /**
     * 每秒韧性恢复（`toughness_regen` / `toughness_<部位>_regen` 的结算部分）。
     *
     * [total] 是**总量**：只按当前未损毁的部位平分，损毁部位不占份额，所以它们的份额会被
     * 其它部位均分；[perPart] 返回该部位自己的每秒恢复量，只对未损毁部位调用。
     *
     * 已达上限的部位只吃到差值，多余的量**不会**溢出给其它部位（平分是口径，不是「总量守恒」）。
     * 全部部位损毁时直接返回 0：损毁部位永远无法靠恢复属性复原，只能手术。
     *
     * @return 本次实际恢复的韧性总量
     */
    fun regenToughness(total: Double, perPart: (String) -> Double = { 0.0 }): Double {
        val alive = parts.values.filter { !it.destroyed }
        if (alive.isEmpty()) return 0.0
        val share = if (total.isFinite() && total > 0.0) total / alive.size else 0.0
        var healed = 0.0
        for (part in alive) {
            val own = perPart(part.id).let { if (it.isFinite() && it > 0.0) it else 0.0 }
            if (share > 0.0 || own > 0.0) healed += part.heal(share + own)
        }
        return healed
    }

    fun applyEffect(partId: String, type: String, level: Int = 1, durationMs: Long = Long.MAX_VALUE): Boolean {
        val part = parts[partId.uppercase()] ?: return false
        if (level <= 0 || durationMs <= 0) return false
        if (type == FRACTURE && part.id !in BodyParts.limbs) return false
        if (type == PENETRATION && part.id !in setOf("HEAD", "BODY", "STOMACH")) return false
        if (type in HEAD_ONLY_EFFECTS && part.id != "HEAD") return false
        if (type in setOf(MINOR_BLEED, MAJOR_BLEED, WOUND)) {
            if (type == MINOR_BLEED && part.effects.containsKey(MAJOR_BLEED)) return false
            part.effects.keys.removeAll(setOf(MINOR_BLEED, MAJOR_BLEED, WOUND) - type)
        }
        val old = part.effects[type]
        part.effects[type] = PlayerStatusEffect(type, maxOf(old?.level ?: 0, level),
            maxOf(old?.remainingDuration ?: 0, durationMs))
        return true
    }

    fun hasEffect(type: String): Boolean = parts.values.any { it.effects.containsKey(type) }
    fun effectLevel(type: String): Int = parts.values.maxOfOrNull { it.effects[type]?.level ?: 0 } ?: 0
    fun removeEffect(partId: String, type: String): Boolean {
        val part = parts[partId.uppercase()] ?: return false
        return part.effects.remove(type) != null
    }
    fun bandage(partId: String): Boolean {
        val part = parts[partId.uppercase()] ?: return false
        if (part.destroyed) return false
        if (removeEffect(part.id, MAJOR_BLEED)) {
            applyEffect(part.id, WOUND, durationMs = 240_000)
            return true
        }
        return removeEffect(part.id, MINOR_BLEED)
    }
    fun armPenalties(painAim: Double = .10, painAccuracy: Double = .10): ArmPenalties {
        var aim = 0.0; var accuracy = 0.0; var search = 0.0; var melee = 0.0
        val painReliefLevel = effectLevel(PAIN_RELIEF)
        val injuryPenaltyImmune = painReliefLevel > 0
        val painMultiplier = painReliefPenaltyMultiplier(painReliefLevel)
        for (id in listOf("LARM", "RARM")) {
            val part = parts.getValue(id)
            val fracture = part.effects.containsKey(FRACTURE)
            val destroyed = part.destroyed
            val row = if (injuryPenaltyImmune) {
                doubleArrayOf(0.0, 0.0, 0.0, 0.0)
            } else {
                when {
                    fracture && destroyed -> doubleArrayOf(.25, .25, .40, .25)
                    destroyed -> doubleArrayOf(.20, .15, .25, .20)
                    fracture -> doubleArrayOf(.10, .10, .25, .15)
                    else -> doubleArrayOf(0.0, 0.0, 0.0, 0.0)
                }
            }
            aim += row[0]; accuracy += row[1]; search += row[2]
            if (part.effects.containsKey(PAIN)) {
                aim += painAim * painMultiplier
                accuracy += painAccuracy * painMultiplier
            }
            if (id == "RARM") melee = row[3]
        }
        return ArmPenalties(aim, accuracy, search, melee)
    }
}

data class ArmPenalties(val aim: Double, val accuracy: Double, val search: Double, val melee: Double)
