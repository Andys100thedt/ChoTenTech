package io.github.zzzyyylllty.chotentech.feature.gun

import io.github.zzzyyylllty.chotentech.logger.warningS
import taboolib.module.configuration.Configuration

/**
 * 射击 / 伤害 / 护甲的手感常数（`gun-mechanism.yml` 末尾的 `combat:` 段）。
 *
 * 这些数字以前直接写死在 [GunShoot] / [GunDamage] / [ArmorManager] 里，调手感要改代码重编译。
 * 所有字段的默认值都等于搬家前的写死值，`combat` 段缺失或某个键缺失时行为不变。
 *
 * 由 [GunSettings.load] 在配置读取成功后调用 [load]；读取失败时本对象保持默认值
 * （或上一次成功加载的值），任何时候都可以安全读取。
 */
object GunTuning {

    // ==================== 命中 ====================

    /** 暴击伤害倍率（`combat.crit-multiplier`）。 */
    @Volatile var critMultiplier: Double = 1.5
        private set

    /**
     * 是否允许「同一射手的上一次枪械命中」产生的原版无敌帧被下一发子弹跳过
     * （`combat.invulnerability.same-shooter-bypass`）。
     *
     * 同一次开火（同一 shotId）的弹丸之间**永远**放行；其它来源（近战、怪物、别的射手、摔落……）
     * 造成的无敌帧永远保留。关掉它后，连发武器两发之间若落在原版无敌帧内（10 tick），
     * 伤害不高于上一击的子弹会被原版吞掉。
     */
    @Volatile var sameShooterIframeBypass: Boolean = true
        private set

    // ==================== 卡壳 / 磨损 ====================

    /** 卡壳命中后升级为严重故障（jam=2）的概率（`combat.jam.severe-ratio`）。 */
    @Volatile var severeJamRatio: Double = 0.05
        private set

    /** 耐久见底时卡壳率的额外倍数（`combat.jam.wear-factor`，`1 + (1-耐久比) * x`）。 */
    @Volatile var jamWearFactor: Double = 2.0
        private set

    /** 穿甲值对枪械磨损的加成（`combat.wear.penetration-factor`，`1 + 穿甲/100 * x`）。 */
    @Volatile var wearPenetrationFactor: Double = 0.5
        private set

    /** 每发累积的「老化度」`worn`（`combat.wear.worn-per-shot`）。 */
    @Volatile var wornPerShot: Double = 0.001
        private set

    // ==================== 耐久对手感的影响 ====================

    /** 耐久见底时散布最多放大的比例（`combat.durability.spread-penalty`，0.6 = ×1.6）。 */
    @Volatile var durabilitySpreadPenalty: Double = 0.6
        private set

    /** 耐久见底时后坐最多放大的比例（`combat.durability.recoil-penalty`，0.3 = ×1.3）。 */
    @Volatile var durabilityRecoilPenalty: Double = 0.3
        private set

    /** 耐久见底时的弹速倍率下限（`combat.durability.speed-floor`，`floor + (1-floor) * 耐久比`）。 */
    @Volatile var durabilitySpeedFloor: Double = 0.85
        private set

    // ==================== 散布 / 后坐 ====================

    /** 连发每一发增加的散布比例（`combat.spread.burst-per-shot`）。 */
    @Volatile var burstSpreadPerShot: Double = 0.03
        private set

    /** 连发散布倍率上限（`combat.spread.burst-max`）。 */
    @Volatile var burstSpreadMax: Double = 1.5
        private set

    /** ADS 时的后坐倍率（`combat.recoil.ads-multiplier`）。 */
    @Volatile var adsRecoilMultiplier: Double = 0.7
        private set

    /**
     * 后坐**速度**（度/tick）的上限（`combat.recoil.velocity-cap`）。
     *
     * 以前与累积偏移共用 `recoil.max-accumulation`；默认值等于其默认值 12，手感不变。
     */
    @Volatile var recoilVelocityCap: Double = 12.0
        private set

    // ==================== 射速 ====================

    /** 一 tick 内最多结算几发（`combat.fire.max-shots-per-tick`）：射速超过 1200 发/分钟才会用到。 */
    @Volatile var maxShotsPerTick: Int = 4
        private set

    /**
     * 左键按住状态下「多久没收到新的挥臂包就松扳机」（毫秒，`combat.fire.auto-hold-timeout-ms`）。
     *
     * 原版客户端**不会**为「松手」发包（对着空气时既没有 ABORT_DESTROY_BLOCK，也没有松开信号），
     * 所以 AUTO 的「按住」只能靠挥臂包续期 + 超时结束。超时值是个两难：
     * - 太短：对着空气按住时，客户端每 ~10 tick 才发一次挥臂包，中间的间隙会被当成松手；
     * - 太长：单点一下也会持续射击到超时（以前写死 1000ms，点一下能白打一秒）。
     *
     * 600ms 能接住 air 的挥臂间隔（500ms）并显著缩短单点的多打时间；自定义客户端
     * （持续发挥臂包）可以调到 150~250ms，做到「一点一发」。
     */
    @Volatile var autoHoldTimeoutMs: Long = 600L
        private set

    // ==================== 近战 ====================

    /** 损坏枪械近战的视线锥余弦阈值（`combat.melee.cone-dot`，`cos(35°) ≈ 0.82`）。 */
    @Volatile var meleeConeDot: Double = 0.82
        private set

    // ==================== 护甲 ====================

    /** 穿甲比低于它时击穿概率为 0（`combat.armor.pierce-min-ratio`）。 */
    @Volatile var armorPierceMinRatio: Double = 0.35
        private set

    /** 击穿概率从 0 爬升到 1 所跨越的穿甲比区间宽度（`combat.armor.pierce-span`）。 */
    @Volatile var armorPierceSpan: Double = 0.9
        private set

    /** 穿甲比达到它时必定击穿（`combat.armor.pierce-guaranteed-ratio`）。 */
    @Volatile var armorPierceGuaranteedRatio: Double = 1.25
        private set

    /** 击穿后护甲最多再吸收的比例（`combat.armor.pierced-max-reduction`）。 */
    @Volatile var armorPiercedMaxReduction: Double = 0.5
        private set

    /** 击穿减伤公式里的防御参考值（`combat.armor.pierced-defense-ref`，`def / (def + ref)`）。 */
    @Volatile var armorPiercedDefenseRef: Double = 100.0
        private set

    /** 未击穿时漏伤的基准比例（`combat.armor.blocked-leak.base`）。 */
    @Volatile var blockedLeakBase: Double = 0.2
        private set

    /** 未击穿漏伤下限（`combat.armor.blocked-leak.min`）。 */
    @Volatile var blockedLeakMin: Double = 0.05
        private set

    /** 未击穿漏伤上限（`combat.armor.blocked-leak.max`）。 */
    @Volatile var blockedLeakMax: Double = 0.4
        private set

    /** 有效防御等于它时漏伤 = 基准（`combat.armor.blocked-leak.defense-pivot`）。 */
    @Volatile var blockedLeakDefensePivot: Double = 25.0
        private set

    /** 防御每偏离基准 100 点，漏伤变化的比例（`combat.armor.blocked-leak.defense-weight`）。 */
    @Volatile var blockedLeakDefenseWeight: Double = 0.5
        private set

    /** 穿甲比等于它时漏伤 = 基准（`combat.armor.blocked-leak.penetration-pivot`）。 */
    @Volatile var blockedLeakPenetrationPivot: Double = 0.8
        private set

    /** 穿甲比每偏离基准 1.0，漏伤变化的比例（`combat.armor.blocked-leak.penetration-weight`）。 */
    @Volatile var blockedLeakPenetrationWeight: Double = 0.4
        private set

    /** 击穿时护甲耐久损耗倍率（`combat.armor.pierced-durability-mult`）。 */
    @Volatile var armorPiercedDurabilityMult: Double = 1.2
        private set

    /** 暴击时护甲耐久损耗倍率（`combat.armor.crit-durability-mult`）。 */
    @Volatile var armorCritDurabilityMult: Double = 1.1
        private set

    /** 穿甲比对护甲耐久损耗的加成（`combat.armor.penetration-durability-factor`，`1 + penRatio * x`）。 */
    @Volatile var armorPenetrationDurabilityFactor: Double = 0.5
        private set

    /**
     * 从 `gun-mechanism.yml` 读取 `combat` 段。
     *
     * 缺键取默认值；非法值（非数字、超出合理区间）回落默认并给出正式告警。
     * 末尾顺带重读 `gun-environment.yml` 的缓存（[GunEnvironment.reload]），
     * 让枪械配置重载一次就能同时刷新环境修正。
     */
    fun load(config: Configuration) {
        val r = Reader(config)
        critMultiplier = r.dbl("combat.crit-multiplier", 1.5, min = 0.0)
        sameShooterIframeBypass = r.bool("combat.invulnerability.same-shooter-bypass", true)

        severeJamRatio = r.dbl("combat.jam.severe-ratio", 0.05, min = 0.0, max = 1.0)
        jamWearFactor = r.dbl("combat.jam.wear-factor", 2.0, min = 0.0)
        wearPenetrationFactor = r.dbl("combat.wear.penetration-factor", 0.5, min = 0.0)
        wornPerShot = r.dbl("combat.wear.worn-per-shot", 0.001, min = 0.0, max = 1.0)

        durabilitySpreadPenalty = r.dbl("combat.durability.spread-penalty", 0.6, min = 0.0)
        durabilityRecoilPenalty = r.dbl("combat.durability.recoil-penalty", 0.3, min = 0.0)
        durabilitySpeedFloor = r.dbl("combat.durability.speed-floor", 0.85, min = 0.01, max = 1.0)

        burstSpreadPerShot = r.dbl("combat.spread.burst-per-shot", 0.03, min = 0.0)
        burstSpreadMax = r.dbl("combat.spread.burst-max", 1.5, min = 1.0)
        adsRecoilMultiplier = r.dbl("combat.recoil.ads-multiplier", 0.7, min = 0.0)
        recoilVelocityCap = r.dbl("combat.recoil.velocity-cap", 12.0, min = 0.0)

        maxShotsPerTick = r.dbl("combat.fire.max-shots-per-tick", 4.0, min = 1.0, max = 20.0).toInt()
        autoHoldTimeoutMs = r.dbl("combat.fire.auto-hold-timeout-ms", 600.0, min = 50.0, max = 2000.0).toLong()
        meleeConeDot = r.dbl("combat.melee.cone-dot", 0.82, min = -1.0, max = 1.0)

        armorPierceMinRatio = r.dbl("combat.armor.pierce-min-ratio", 0.35, min = 0.0)
        armorPierceSpan = r.dbl("combat.armor.pierce-span", 0.9, min = 0.01)
        armorPierceGuaranteedRatio = r.dbl("combat.armor.pierce-guaranteed-ratio", 1.25, min = 0.0)
        armorPiercedMaxReduction = r.dbl("combat.armor.pierced-max-reduction", 0.5, min = 0.0, max = 1.0)
        armorPiercedDefenseRef = r.dbl("combat.armor.pierced-defense-ref", 100.0, min = 1.0)
        blockedLeakBase = r.dbl("combat.armor.blocked-leak.base", 0.2, min = 0.0, max = 1.0)
        blockedLeakMin = r.dbl("combat.armor.blocked-leak.min", 0.05, min = 0.0, max = 1.0)
        blockedLeakMax = r.dbl("combat.armor.blocked-leak.max", 0.4, min = 0.0, max = 1.0)
        if (blockedLeakMin > blockedLeakMax) {
            warningS("[Gun] combat.armor.blocked-leak.min ($blockedLeakMin) 大于 max ($blockedLeakMax)，已交换")
            val tmp = blockedLeakMin
            blockedLeakMin = blockedLeakMax
            blockedLeakMax = tmp
        }
        blockedLeakDefensePivot = r.dbl("combat.armor.blocked-leak.defense-pivot", 25.0, min = 0.0)
        blockedLeakDefenseWeight = r.dbl("combat.armor.blocked-leak.defense-weight", 0.5, min = 0.0)
        blockedLeakPenetrationPivot = r.dbl("combat.armor.blocked-leak.penetration-pivot", 0.8, min = 0.0)
        blockedLeakPenetrationWeight = r.dbl("combat.armor.blocked-leak.penetration-weight", 0.4, min = 0.0)
        armorPiercedDurabilityMult = r.dbl("combat.armor.pierced-durability-mult", 1.2, min = 0.0)
        armorCritDurabilityMult = r.dbl("combat.armor.crit-durability-mult", 1.1, min = 0.0)
        armorPenetrationDurabilityFactor = r.dbl("combat.armor.penetration-durability-factor", 0.5, min = 0.0)

        try {
            GunEnvironment.reload()
        } catch (e: Exception) {
            warningS("[Gun] 重读 gun-environment.yml 失败，沿用旧的环境修正: ${e.message}")
        }
    }

    /** 带校验的读取器：非法值回落默认并告警（配置错误必须让服主看得见，不能只走 devLog）。 */
    private class Reader(private val config: Configuration) {
        fun dbl(path: String, def: Double, min: Double = Double.NEGATIVE_INFINITY, max: Double = Double.POSITIVE_INFINITY): Double {
            val raw = try {
                config.getString(path)?.trim()
            } catch (_: Exception) {
                null
            } ?: return def
            val value = raw.toDoubleOrNull()
            if (value == null || !value.isFinite()) {
                warningS("[Gun] gun-mechanism.yml `$path` 不是有效数字（$raw），使用默认值 $def")
                return def
            }
            if (value < min || value > max) {
                val clamped = value.coerceIn(min, max)
                warningS("[Gun] gun-mechanism.yml `$path` = $value 超出范围 [$min, $max]，已夹取为 $clamped")
                return clamped
            }
            return value
        }

        fun bool(path: String, def: Boolean): Boolean {
            val raw = try {
                config.getString(path)?.trim()?.lowercase()
            } catch (_: Exception) {
                null
            } ?: return def
            return when (raw) {
                "true", "yes", "on", "1" -> true
                "false", "no", "off", "0" -> false
                else -> {
                    warningS("[Gun] gun-mechanism.yml `$path` 不是布尔值（$raw），使用默认值 $def")
                    def
                }
            }
        }
    }
}
