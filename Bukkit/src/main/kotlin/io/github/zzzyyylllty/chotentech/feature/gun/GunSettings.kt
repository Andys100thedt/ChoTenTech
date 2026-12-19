package io.github.zzzyyylllty.chotentech.feature.gun

import io.github.zzzyyylllty.chotentech.feature.gun.GunConfigReader.bool
import io.github.zzzyyylllty.chotentech.feature.gun.GunConfigReader.dbl
import io.github.zzzyyylllty.chotentech.feature.gun.GunConfigReader.int
import io.github.zzzyyylllty.chotentech.feature.gun.GunConfigReader.long
import io.github.zzzyyylllty.chotentech.feature.gun.GunConfigReader.str
import io.github.zzzyyylllty.chotentech.util.devLog
import taboolib.common.platform.function.getDataFolder
import taboolib.common.platform.function.releaseResourceFile
import taboolib.module.configuration.Configuration
import java.io.File

/**
 * `spread` 段：散布（单位：度）。
 */
class GunSpreadSettings(
    var k: Double = 8.0,
    var barrelPerMeter: Double = 0.05,
    var moving: Double = 1.5,
    var air: Double = 2.0,
    var sneaking: Double = 0.75,
    var hurt: Double = 1.3,
    var ads: Double = 0.5,
)

/**
 * `recoil` 段：后坐。
 *
 * @param recoveryDelay **P3 追加**：最后一发之后延迟多少秒才开始回中
 *   （延迟内只做速度衰减，不把视角拉回来）。塔科夫 / COD 手感。
 */
class GunRecoilSettings(
    var speed: Double = 0.35,
    var damping: Double = 0.12,
    var recovery: Double = 0.02,
    var recoveryAds: Double = 0.04,
    var maxAccumulation: Double = 12.0,
    var resetSeconds: Double = 0.35,
    var recoveryDelay: Double = 0.12,
)

/**
 * `ballistics` 段：弹道。
 */
class GunBallisticsSettings(
    var gravity: Double = 0.005,
    var drag: Double = 0.99,
    // 已废弃：方块射线本身逐体素推进，子步只是把同一段重复走几遍（见 GunBallistics.step）。
    // 仍然解析这两个键，避免旧配置出现「未知键」告警，但不再参与计算。
    var subStep: Double = 0.5,
    var maxSubSteps: Int = 8,
    var maxBullets: Int = 400,
    var maxRangeMultiplier: Double = 3.0,
)

/**
 * `penetration` 段：方块穿透。
 */
class GunPenetrationSettings(
    var thin: Double = 0.12,
    var hardnessLimit: Double = 3.0,
    var speedLoss: Double = 0.25,
    var damageLoss: Double = 0.15,
)

/**
 * `heat` 段：过热（P3 补齐四档闭环）。
 *
 * 这里的 [capacity] / [perShot] / [coolPerTick] 同时是**枪械缺省值**：`gun` 段缺 `heatCapacity` 等键时
 * 由 [GunConfigParser] 取本段的全局值（[GunData] 的字段缺省也指向这里）。
 *
 * @param tierMild 轻微档起点，**占该枪热量容量的百分比**（0~100），[tierHot] / [tierSevere] 同理
 * @param rateMult 四档的射速系数（安全 / 轻微 / 过热 / 严重），越热射速越慢
 */
class GunHeatSettings(
    var capacity: Double = 100.0,
    var perShot: Double = 5.0,
    var coolPerTick: Double = 0.06,
    var tierMild: Double = 40.0,
    var tierHot: Double = 60.0,
    var tierSevere: Double = 80.0,
    var rateMult: List<Double> = listOf(1.0, 0.95, 0.85, 0.7),
)

/**
 * `wear` 段（P3 追加）：每次开火造成的耐久磨损。
 *
 * 实际扣减：`per-shot * (1 + 子弹穿甲值 / 100 * 0.5)`。
 */
class GunWearSettings(
    var perShot: Double = 0.06,
    /** 换装 / 更换 / 卸下弹匣时扣除的耐久。 */
    var magazineAction: Double = 1.0,
    /** 普通卡壳的额外耐久损失。 */
    var normalJam: Double = 20.0,
    /** 严重故障的额外耐久损失。 */
    var severeJam: Double = 50.0,
)

/**
 * `scope` 段（P3 追加）：瞄准相关开关。
 *
 * P3 只读取 [enabled]（决定 ADS 是否套用 `spread.ads`），
 * 开镜缩放（FOV）由 [io.github.zzzyyylllty.chotentech.feature.gun.GunZoom] 改写 Abilities 包实现；
 * 这里的 [zoom] 是**全局默认倍率**，单把枪可用 `gun.usage.zoom` 覆盖。
 */
class GunScopeSettings(
    var enabled: Boolean = true,
    /** 默认缩放倍数（1.0 = 不放大）。 */
    var zoom: Double = 2.5,
    /** 瞄准时的移速系数（1.0 = 不减速），以 MOVEMENT_SPEED 乘法修饰符实现。 */
    var moveMultiplier: Double = 0.55,
)

/** 热成像扫描与发光时长；旧配置缺键时全部使用这里的默认值。 */
class GunThermalSettings(
    var enabled: Boolean = true,
    var radius: Double = 8.0,
    var intervalTicks: Long = 5L,
    var glowTicks: Long = 40L,
)

/**
 * `stamina` 段：手部体力。
 */
class GunStaminaSettings(
    var drawCost: Double = 8.0,
    var holdCostPerSecond: Double = 2.0,
    var shotCost: Double = 1.2,
    var adsMultiplier: Double = 1.5,
    /** YAML 键为 `regen-pause-when-armed`：持枪时是否套用「持枪恢复速度」（见 [regenArmedPercentPerSecond]）。 */
    var regPause: Boolean = true,
    /**
     * **最后一次消耗**之后要静默多久才开始回复（秒）。
     *
     * 这是现在的恢复主规则：扣完体力 1 秒内一律不回，避免「扣完下一 tick 就被自然恢复抹平」。
     */
    var regenDelaySeconds: Double = 1.0,
    /** 每秒回复「手部体力上限」的百分比（默认 5%/秒）；再乘属性 `hand_stamina_regen_multiplier`。 */
    var regenPercentPerSecond: Double = 5.0,
    /**
     * **持枪时**每秒回复的百分比（`regen-pause-when-armed: true` 时用这个值）。
     *
     * 默认 0：沿用普通手部体力恢复速度。
     */
    var regenArmedPercentPerSecond: Double = 0.0,
)

/**
 * `broken-melee` 段：枪械损坏后的近战参数。
 *
 * @param damage 固定伤害（不叠加 `attack_damage` / 暴击 / 增伤）
 * @param cooldownTicks 近战冷却（tick）
 * @param range **P3 追加**：可击打的距离（格），取视线锥内最近的目标
 */
class GunBrokenMeleeSettings(
    var damage: Double = 3.0,
    var cooldownTicks: Int = 20,
    var range: Double = 3.0,
)

/**
 * `sounds` 段：音效键。
 */
class GunSoundSettings(
    var fire: String = "item.crossbow.shoot",
    var empty: String = "block.lever.click",
    var hit: String = "entity.arrow.hit",
    var hitBlock: String = "entity.arrow.hit_player",
    var draw: String = "item.armor.equip_iron",
    var bolt: String = "item.crossbow.loading_end",
    var magazineInsert: String = "item.crossbow.loading_end",
    var magazineRemove: String = "item.crossbow.loading_start",
    var jam: String = "block.lever.click",
    var severeJam: String = "block.anvil.land",
)

/**
 * `damage` 段（P1 追加）：命中击退。
 */
class GunDamageSettings(
    var knockback: Double = 0.08,
)

/** P5：护甲结算与材质表。 */
class GunArmorSettings(
    var replacesAttributeDefense: Boolean = true,
    var materials: Map<String, ArmorManager.ArmorMaterial> = defaultMaterials(),
) {
    companion object {
        fun defaultMaterials(): Map<String, ArmorManager.ArmorMaterial> = mapOf(
            "DIAMOND" to ArmorManager.ArmorMaterial("DIAMOND", 0.6, "DIAMOND", 5.0),
            "IRON" to ArmorManager.ArmorMaterial("IRON", 1.0, "IRON_INGOT", 0.0),
            "STEEL" to ArmorManager.ArmorMaterial("STEEL", 0.85, "IRON_INGOT", 2.0),
            "LEATHER" to ArmorManager.ArmorMaterial("LEATHER", 1.4, "LEATHER", -5.0),
        )
    }
}

/**
 * `magazine` 段（P2 追加）：弹匣 / 读条动作相关参数。
 *
 * @param pickupLockTicks 快速换弹丢出的弹匣多少 tick 内任何人都不许拾取（默认 100 = 5 秒）
 * @param interruptDistance 旧配置兼容字段，已停用；移动不再中断动作
 */
class GunMagazineSettings(
    var pickupLockTicks: Int = 100,
    var interruptDistance: Double = 2.0,
)

/**
 * `nameplate` 段：把耐久写进枪械物品的**显示名称**。
 *
 * @param enabled 关掉后物品名称恢复成 Sertraline 配置的原文（不再附加耐久）
 * @param format MiniMessage 模板，可用占位符
 *   `{name}` 基础名称 / `{cur}` 当前耐久 / `{max}` 最大耐久 / `{percent}` 百分比 /
 *   `{bar}` 进度条 / `{color}` 档位颜色开标签 / `{end}` 对应的闭标签 / `{flag}` 卡壳·损坏标记
 * @param hideWhenFull 满耐久时是否隐藏耐久后缀（默认显示，便于一眼看到磨损）
 * @param colorGood / colorWarn / colorBad 耐久比例 ≥50% / ≥20% / 其余 三档颜色
 * @param barLength `{bar}` 的格数
 */
class GunNameplateSettings(
    var enabled: Boolean = true,
    var format: String = "{name} <#6E7A8C>[</#6E7A8C>{color}{cur}{end}<#6E7A8C>/</#6E7A8C>{max}<#6E7A8C>]</#6E7A8C>{flag}",
    var hideWhenFull: Boolean = false,
    var colorGood: String = "#8FD4A6",
    var colorWarn: String = "#EFDF8F",
    var colorBad: String = "#E08A98",
    var barLength: Int = 10,
)

/**
 * `gun-mechanism.yml` 的强类型快照。
 *
 * 设计要点：
 * - **独立文件**：`config.yml` 是 GBK 编码的历史文件，枪械机制不使用它，
 *   因此这里单独维护 `gun-mechanism.yml`（UTF-8），首次运行由 [load] 释放到数据目录。
 * - **默认值即文档**：所有字段的初始值就是 YAML 里注释的缺省值；
 *   文件缺失 / 键缺失 / 解析失败时一律保留默认值，**不抛异常**（枪械系统不能因为
 *   一条写错的 YAML 整段瘫痪）。
 * - **只读**：运行期只读，不做回写；改配置后 `/ctt reload` 重新 [load] 即可。
 */
object GunSettings {

    @Volatile
    var spread: GunSpreadSettings = GunSpreadSettings()
        private set
    @Volatile
    var recoil: GunRecoilSettings = GunRecoilSettings()
        private set
    @Volatile
    var ballistics: GunBallisticsSettings = GunBallisticsSettings()
        private set
    @Volatile
    var penetration: GunPenetrationSettings = GunPenetrationSettings()
        private set
    @Volatile
    var heat: GunHeatSettings = GunHeatSettings()
        private set
    @Volatile
    var stamina: GunStaminaSettings = GunStaminaSettings()
        private set
    @Volatile
    var brokenMelee: GunBrokenMeleeSettings = GunBrokenMeleeSettings()
        private set
    @Volatile
    var sounds: GunSoundSettings = GunSoundSettings()
        private set
    @Volatile
    var damage: GunDamageSettings = GunDamageSettings()
        private set
    @Volatile
    var magazine: GunMagazineSettings = GunMagazineSettings()
        private set
    /** P3：每次开火的耐久磨损。 */
    @Volatile
    var wear: GunWearSettings = GunWearSettings()
        private set
    /** P3：瞄准开关（只影响 ADS 散布，不做 FOV / 热成像）。 */
    @Volatile
    var scope: GunScopeSettings = GunScopeSettings()
        private set
    /** 把耐久写进枪械物品名称。 */
    @Volatile
    var nameplate: GunNameplateSettings = GunNameplateSettings()
        private set
    @Volatile
    var thermal: GunThermalSettings = GunThermalSettings()
        private set
    @Volatile
    var armor: GunArmorSettings = GunArmorSettings()
        private set

    /** 上次加载成功与否（调试命令 / 日志用）。 */
    @Volatile
    var loaded: Boolean = false
        private set

    /** 配置文件名（与 `src/main/resources/gun-mechanism.yml` 对应）。 */
    const val FILE_NAME = "gun-mechanism.yml"

    /**
     * 材质表 = 内置 4 种 + `armor.materials.<NAME>` 里新增的键。
     *
     * 旧实现只遍历 [GunArmorSettings.defaultMaterials] 的键，服务器自己加的
     * `armor.materials.KEVLAR` 永远读不到，[ArmorManager.material] 会静默回落 IRON（系数全错）。
     */
    private fun buildArmorMaterials(config: Configuration): Map<String, ArmorManager.ArmorMaterial> {
        val defaults = GunArmorSettings.defaultMaterials()
        // UPPER 键 -> 配置里真实写法的键（YAML 允许小写，热路径按大写查表）。
        val entries = LinkedHashMap<String, String>()
        defaults.keys.forEach { entries[it] = it }
        config.getConfigurationSection("armor.materials")?.getKeys(false)?.forEach {
            entries[it.uppercase()] = it
        }
        return entries.mapValues { (upper, raw) ->
            val fallback = defaults[upper] ?: ArmorManager.ArmorMaterial(upper, 1.0, "IRON_INGOT", 0.0)
            ArmorManager.ArmorMaterial(
                name = upper,
                // 负的耐久倍率会让每次中弹反而「修复」护甲（ArmorManager 的损耗变成负数）
                durabilityMult = dbl(config, "armor.materials.$raw.durability-mult", fallback.durabilityMult)
                    .coerceAtLeast(0.0),
                repairMaterial = str(config, "armor.materials.$raw.repair-material", fallback.repairMaterial),
                levelBonus = dbl(config, "armor.materials.$raw.level-bonus", fallback.levelBonus),
            )
        }
    }

    /**
     * 加载（或重新加载）`gun-mechanism.yml`。
     *
     * 文件不存在时先 [releaseResourceFile] 释放内置默认文件再读取；
     * 读取/解析任一步失败都保留上一份（首次为默认值）配置，并输出**正式 warning**
     * （以前只走 devLog，正式服关掉 debug 后配置写坏完全无感知）。
     *
     * 缺省值只在各 `XxxSettings` 数据类里写一遍：这里一律从 `val d = XxxSettings()` 实例取，
     * 不再在 load() 里重复字面量（以前数据类 / load() / YAML 注释三处各写一遍，改一处漏两处）。
     *
     * 成功加载后顺带调用 [GunTuning.load] 读取文件末尾的 `combat:` 段。
     */
    fun load() {
        val file = try {
            File(getDataFolder(), FILE_NAME)
        } catch (e: Exception) {
            GunConfigReader.warn("[Gun] 无法定位数据目录，枪械机制配置使用默认值: ${e.message}")
            return
        }
        if (!file.exists()) {
            try {
                releaseResourceFile(FILE_NAME, false)
            } catch (e: Exception) {
                GunConfigReader.warn("[Gun] 释放 $FILE_NAME 失败: ${e.message}")
            }
        }

        val config = try {
            if (!file.exists()) {
                GunConfigReader.warn("[Gun] 未找到 $FILE_NAME，枪械机制配置使用默认值")
                return
            }
            Configuration.loadFromFile(file)
        } catch (e: Exception) {
            GunConfigReader.warn("[Gun] 读取 $FILE_NAME 失败，沿用上一份配置: ${e.message}")
            return
        }

        GunConfigReader.withContext(FILE_NAME) { applyConfig(config) }

        // combat 段由 GunTuning 自己解析；它内部失败时保持默认值，这里再兜一层异常。
        try {
            GunTuning.load(config)
        } catch (e: Exception) {
            GunConfigReader.warn("[Gun] 读取 $FILE_NAME 的 combat 段失败，沿用默认值: ${e.message}")
        }

        loaded = true
        devLog("[Gun] 枪械机制配置已加载: $FILE_NAME")
    }

    /** 把已解析的配置写进各段快照（缺省值全部来自对应数据类的默认实例）。 */
    private fun applyConfig(config: Configuration) {
        run {
            val d = GunSpreadSettings()
            // 散布基数与各情境倍率都不允许为负：负的 k 会让散布恒为 0（被最终钳制吃掉），
            // 两个负倍率相乘又会「负负得正」，结果完全不可预期。
            spread = GunSpreadSettings(
                k = dbl(config, "spread.k", d.k).coerceAtLeast(0.0),
                barrelPerMeter = dbl(config, "spread.barrel-per-meter", d.barrelPerMeter).coerceAtLeast(0.0),
                moving = dbl(config, "spread.moving", d.moving).coerceAtLeast(0.0),
                air = dbl(config, "spread.air", d.air).coerceAtLeast(0.0),
                sneaking = dbl(config, "spread.sneaking", d.sneaking).coerceAtLeast(0.0),
                hurt = dbl(config, "spread.hurt", d.hurt).coerceAtLeast(0.0),
                ads = dbl(config, "spread.ads", d.ads).coerceAtLeast(0.0),
            )
        }
        run {
            val d = GunRecoilSettings()
            recoil = GunRecoilSettings(
                // 负的 speed 会把后坐变成「往下压枪」；damping / recovery 在 GunRecoil 里另有 [0, 0.99] 钳制
                speed = dbl(config, "recoil.speed", d.speed).coerceAtLeast(0.0),
                damping = dbl(config, "recoil.damping", d.damping).coerceIn(0.0, 0.99),
                recovery = dbl(config, "recoil.recovery", d.recovery).coerceIn(0.0, 0.99),
                recoveryAds = dbl(config, "recoil.recovery-ads", d.recoveryAds).coerceIn(0.0, 0.99),
                maxAccumulation = dbl(config, "recoil.max-accumulation", d.maxAccumulation).coerceAtLeast(0.0),
                resetSeconds = dbl(config, "recoil.reset-seconds", d.resetSeconds).coerceAtLeast(0.0),
                recoveryDelay = dbl(config, "recoil.recovery-delay", d.recoveryDelay).coerceAtLeast(0.0),
            )
        }
        run {
            val d = GunBallisticsSettings()
            ballistics = GunBallisticsSettings(
                gravity = dbl(config, "ballistics.gravity", d.gravity).coerceIn(0.0, 0.2),
                // drag 是每 tick 速度保留比例：> 1 会让子弹越飞越快，<= 0 会让子弹原地停住甚至倒飞
                drag = dbl(config, "ballistics.drag", d.drag).coerceIn(0.0, 1.0),
                subStep = dbl(config, "ballistics.sub-step", d.subStep).coerceAtLeast(0.05),
                maxSubSteps = int(config, "ballistics.max-sub-steps", d.maxSubSteps).coerceAtLeast(1),
                maxBullets = int(config, "ballistics.max-bullets", d.maxBullets).coerceAtLeast(1),
                maxRangeMultiplier = dbl(config, "ballistics.max-range-multiplier", d.maxRangeMultiplier)
                    .coerceAtLeast(0.1),
            )
        }
        run {
            val d = GunPenetrationSettings()
            penetration = GunPenetrationSettings(
                thin = dbl(config, "penetration.thin", d.thin).coerceAtLeast(0.0),
                hardnessLimit = dbl(config, "penetration.hardness-limit", d.hardnessLimit),
                speedLoss = dbl(config, "penetration.speed-loss", d.speedLoss).coerceIn(0.0, 1.0),
                damageLoss = dbl(config, "penetration.damage-loss", d.damageLoss).coerceIn(0.0, 1.0),
            )
        }
        run {
            val d = GunHeatSettings()
            // tier-* 是「占容量的百分比」：钳到 0..100，并保证三档递增（写反了按升序纠正并告警）。
            val capacity = dbl(config, "heat.capacity", d.capacity).coerceAtLeast(1.0)
            var rawTiers = listOf(
                dbl(config, "heat.tier-mild", d.tierMild),
                dbl(config, "heat.tier-hot", d.tierHot),
                dbl(config, "heat.tier-severe", d.tierSevere),
            )
            // 旧版 tier-* 是绝对热量值：出现 >100 的写法时按全局容量换算成百分比，保持旧配置的档位不变
            if (rawTiers.any { it > 100.0 }) {
                val converted = rawTiers.map { it / capacity * 100.0 }
                GunConfigReader.warn(
                    "[Gun] $FILE_NAME: heat.tier-* 现在是「占容量的百分比」，检测到旧版绝对值 $rawTiers，" +
                        "已按 capacity=$capacity 换算为 $converted（请改写配置）"
                )
                rawTiers = converted
            }
            val tiers = rawTiers.map { it.coerceIn(0.0, 100.0) }
            val sortedTiers = tiers.sorted()
            if (tiers != sortedTiers) {
                GunConfigReader.warn(
                    "[Gun] $FILE_NAME: heat.tier-mild / tier-hot / tier-severe 应递增，当前 $tiers，已按升序纠正"
                )
            }
            heat = GunHeatSettings(
                capacity = capacity,
                // per-shot / cool-per-tick 必须为正：0 冷却意味着任何一把打到上限的枪永远解不开锁，
                // 负的 per-shot 则等于关掉整个热量系统。非法值回落缺省并告警。
                perShot = dbl(config, "heat.per-shot", d.perShot).let {
                    if (it.isFinite() && it > 0.0) it else d.perShot
                },
                coolPerTick = dbl(config, "heat.cool-per-tick", d.coolPerTick).let { raw ->
                    if (raw.isFinite() && raw > 0.0) raw else {
                        GunConfigReader.warn(
                            "[Gun] $FILE_NAME: heat.cool-per-tick = $raw 非法（必须 > 0，否则热量永远不会下降、触顶后永久锁定），" +
                                "已回落默认 ${d.coolPerTick}",
                        )
                        d.coolPerTick
                    }
                },
                tierMild = sortedTiers[0],
                tierHot = sortedTiers[1],
                tierSevere = sortedTiers[2],
                rateMult = rateMult(config, d.rateMult),
            )
        }
        run {
            val d = GunStaminaSettings()
            stamina = GunStaminaSettings(
                drawCost = dbl(config, "stamina.draw-cost", d.drawCost).coerceAtLeast(0.0),
                holdCostPerSecond = dbl(config, "stamina.hold-cost-per-second", d.holdCostPerSecond)
                    .coerceAtLeast(0.0),
                shotCost = dbl(config, "stamina.shot-cost", d.shotCost).coerceAtLeast(0.0),
                adsMultiplier = dbl(config, "stamina.ads-multiplier", d.adsMultiplier).coerceAtLeast(0.0),
                regPause = bool(config, "stamina.regen-pause-when-armed", d.regPause),
                regenDelaySeconds = dbl(config, "stamina.regen-delay-seconds", d.regenDelaySeconds)
                    .coerceAtLeast(0.0),
                regenPercentPerSecond = dbl(config, "stamina.regen-percent-per-second", d.regenPercentPerSecond)
                    .coerceAtLeast(0.0),
                regenArmedPercentPerSecond =
                    dbl(config, "stamina.regen-armed-percent-per-second", d.regenArmedPercentPerSecond)
                        .coerceAtLeast(0.0),
            )
        }
        run {
            val d = GunBrokenMeleeSettings()
            brokenMelee = GunBrokenMeleeSettings(
                damage = dbl(config, "broken-melee.damage", d.damage).coerceAtLeast(0.0),
                cooldownTicks = int(config, "broken-melee.cooldown-ticks", d.cooldownTicks).coerceAtLeast(0),
                range = dbl(config, "broken-melee.range", d.range).coerceIn(0.5, 8.0),
            )
        }
        run {
            // 注意：缺省音效键必须是**真实存在**的音效（见 GunSoundSettings）。
            // 曾用 item.crossbow.dry_fire，该键在 Minecraft 里不存在，会刷
            // 「Unable to play unknown soundEvent」；block.lever.click 是原版空扳机感最接近的。
            val d = GunSoundSettings()
            sounds = GunSoundSettings(
                fire = str(config, "sounds.fire", d.fire),
                empty = str(config, "sounds.empty", d.empty),
                hit = str(config, "sounds.hit", d.hit),
                hitBlock = str(config, "sounds.hit-block", d.hitBlock),
                draw = str(config, "sounds.draw", d.draw),
                bolt = str(config, "sounds.bolt", d.bolt),
                magazineInsert = str(config, "sounds.magazine-insert", d.magazineInsert),
                magazineRemove = str(config, "sounds.magazine-remove", d.magazineRemove),
                jam = str(config, "sounds.jam", d.jam),
                severeJam = str(config, "sounds.severe-jam", d.severeJam),
            )
        }
        run {
            val d = GunDamageSettings()
            damage = GunDamageSettings(
                knockback = dbl(config, "damage.knockback", d.knockback).coerceAtLeast(0.0),
            )
        }
        run {
            val d = GunMagazineSettings()
            magazine = GunMagazineSettings(
                pickupLockTicks = int(config, "magazine.pickup-lock-ticks", d.pickupLockTicks).coerceAtLeast(0),
                interruptDistance = dbl(config, "magazine.interrupt-distance", d.interruptDistance)
                    .coerceAtLeast(0.0),
            )
        }
        run {
            val d = GunWearSettings()
            wear = GunWearSettings(
                perShot = dbl(config, "wear.per-shot", d.perShot).coerceAtLeast(0.0),
                magazineAction = dbl(config, "wear.magazine-action", d.magazineAction).coerceAtLeast(0.0),
                normalJam = dbl(config, "wear.normal-jam", d.normalJam).coerceAtLeast(0.0),
                severeJam = dbl(config, "wear.severe-jam", d.severeJam).coerceAtLeast(0.0),
            )
        }
        run {
            val d = GunScopeSettings()
            scope = GunScopeSettings(
                enabled = bool(config, "scope.enabled", d.enabled),
                // 1.0 = 不放大（合法值）；只有非正 / 非法值才回落缺省
                zoom = dbl(config, "scope.zoom", d.zoom).let {
                    if (it.isFinite() && it >= 1.0) it.coerceAtMost(20.0) else d.zoom
                },
                moveMultiplier = dbl(config, "scope.move-multiplier", d.moveMultiplier)
                    .let { if (it in 0.05..1.0) it else d.moveMultiplier },
            )
        }
        run {
            val d = GunNameplateSettings()
            val format = str(config, "nameplate.format", d.format)
            nameplate = GunNameplateSettings(
                enabled = bool(config, "nameplate.enabled", d.enabled),
                format = format.takeIf { it.contains("{name}") && it.contains("{cur}") } ?: run {
                    GunConfigReader.warn("[Gun] $FILE_NAME: nameplate.format 必须同时包含 {name} 与 {cur}，已使用缺省模板")
                    d.format
                },
                hideWhenFull = bool(config, "nameplate.hide-when-full", d.hideWhenFull),
                colorGood = str(config, "nameplate.colors.good", d.colorGood),
                colorWarn = str(config, "nameplate.colors.warn", d.colorWarn),
                colorBad = str(config, "nameplate.colors.bad", d.colorBad),
                barLength = int(config, "nameplate.bar-length", d.barLength).coerceIn(0, 40),
            )
        }
        run {
            val d = GunThermalSettings()
            thermal = GunThermalSettings(
                enabled = bool(config, "thermal.enabled", d.enabled),
                radius = dbl(config, "thermal.radius", d.radius).coerceAtLeast(0.0),
                intervalTicks = long(config, "thermal.interval-ticks", d.intervalTicks).coerceAtLeast(1L),
                glowTicks = long(config, "thermal.glow-ticks", d.glowTicks).coerceAtLeast(1L),
            )
        }
        run {
            val d = GunArmorSettings()
            armor = GunArmorSettings(
                replacesAttributeDefense =
                    bool(config, "armor.replaces-attribute-defense", d.replacesAttributeDefense),
                materials = buildArmorMaterials(config),
            )
        }

        // 文档漂移的兜底告警：写在这里的键如果代码不读，启动日志会直接点名。
        config.warnUnknownKeys("armor", setOf("replaces-attribute-defense", "materials"), listOf("materials"))
        config.warnUnknownKeys(
            "sounds",
            setOf(
                "fire", "empty", "hit", "hit-block", "draw", "bolt", "magazine-insert", "magazine-remove",
                "jam", "severe-jam",
            ),
        )
        config.warnUnknownKeys("wear", setOf("per-shot", "magazine-action", "normal-jam", "severe-jam"))
        // magazine.repair-materials 已下线（排障不再消耗材料），旧配置留着它时提示一次
        config.warnUnknownKeys("magazine", setOf("pickup-lock-ticks", "interrupt-distance"))
    }

    // ==================== 热量档位 ====================

    /**
     * 热量档位（0=冷 1=温 2=热 3=危险）。
     *
     * `heat.tier-*` 是**占容量的百分比**：同一套档位对容量 100 与容量 300 的枪按比例生效
     * （旧实现按绝对热量比较：高容量枪 80 热量就进严重档，低容量枪永远到不了严重档）。
     * 默认 40/60/80，容量 100 时与旧行为完全等价。
     *
     * @param capacity 该枪的热量上限（[GunData.heatCapacity]）；非正 / 非有限时回落全局 `heat.capacity`
     */
    fun heatTier(value: Double, capacity: Double): Int {
        val cap = if (capacity.isFinite() && capacity > 0.0) capacity else heat.capacity
        val percent = value / cap * 100.0
        return when {
            percent >= heat.tierSevere -> 3
            percent >= heat.tierHot -> 2
            percent >= heat.tierMild -> 1
            else -> 0
        }
    }

    /**
     * 热量档位对散布的系数：**越热越不准**（乘在散布上，>1 表示散布变大）。
     *
     * 设计文档 §5.9：安全 1.00 / 轻微 1.15 / 过热 1.35 / 严重 1.70。
     */
    fun heatSpreadMultiplier(tier: Int): Double = when (tier) {
        1 -> 1.15
        2 -> 1.35
        3 -> 1.70
        else -> 1.0
    }

    /** 热量档位对卡壳率的系数（越热越容易卡壳）。 */
    fun heatJamMultiplier(tier: Int): Double = when (tier) {
        1 -> 1.25
        2 -> 1.6
        3 -> 2.2
        else -> 1.0
    }

    /** 热量档位中文名（HUD / 提示用），与设计文档的四档命名一致。 */
    fun heatTierText(tier: Int): String = when (tier) {
        1 -> "轻微过热"
        2 -> "过热"
        3 -> "严重过热"
        else -> "安全"
    }

    /**
     * 热量档位对**射速**的系数（P3）：越热射速越慢。
     *
     * 缺省 `[1.0, 0.95, 0.85, 0.7]`，数组长度不足时取 1.0（保守：不因为配置写短而卡死射速）。
     */
    fun heatRateMultiplier(tier: Int): Double =
        heat.rateMult.getOrNull(tier.coerceIn(0, 3))?.takeIf { it.isFinite() && it > 0.0 } ?: 1.0

    // ==================== Configuration 读取工具 ====================
    // dbl / int / long / bool / str 统一由 [GunConfigReader] 提供（与物品段解析器共用同一套规则）。

    /**
     * 读四档射速系数（`heat.rate-mult`）。
     *
     * 支持两种写法：
     * - YAML 列表 `rate-mult: [1.0, 0.95, 0.85, 0.7]`
     * - 三个标量 `rate-mild` / `rate-hot` / `rate-severe`（列表缺失时的兼容写法）
     *
     * 列表按**固定位置**解析：非法项（空 / 非数字 / <=0）使用该位置的默认值，
     * 不足 4 项也按对应位置默认值补齐，绝不让后面的档位左移错位。
     */
    private fun rateMult(config: Configuration, fallback: List<Double>): List<Double> {
        try {
            val raw = config.getStringList("heat.rate-mult")
            if (!raw.isNullOrEmpty()) {
                return (0 until 4).map { index ->
                    val value = raw.getOrNull(index)?.trim()?.toDoubleOrNull()
                    if (value == null || !value.isFinite() || value <= 0.0) {
                        if (index < raw.size) {
                            GunConfigReader.warn(
                                "[Gun] $FILE_NAME: heat.rate-mult 第 ${index + 1} 项 '${raw[index]}' 无效，" +
                                    "已使用缺省值 ${fallback[index]}"
                            )
                        }
                        fallback[index]
                    } else value
                }
            }
        } catch (_: Exception) {
        }
        // 退化成三个标量
        val mild = dbl(config, "heat.rate-mild", fallback[1])
        val hot = dbl(config, "heat.rate-hot", fallback[2])
        val severe = dbl(config, "heat.rate-severe", fallback[3])
        return listOf(
            1.0,
            mild.takeIf { it > 0.0 } ?: fallback[1],
            hot.takeIf { it > 0.0 } ?: fallback[2],
            severe.takeIf { it > 0.0 } ?: fallback[3],
        )
    }

    /**
     * 一次性把「看起来像本段、但代码从不读取」的键报出来。
     *
     * 这是防文档漂移的最后一道闸：`armor.trauma` / `armor.materials.X.内外伤` 这类
     * 写在文档里却从未实现（或已被删除）的键，以前改完完全没反应、也没有任何提示。
     */
    private fun Configuration.warnUnknownKeys(
        section: String,
        known: Collection<String>,
        nestedAllowed: Collection<String> = emptyList(),
    ) {
        val root = try {
            getConfigurationSection(section) ?: return
        } catch (_: Exception) {
            return
        }
        val unknown = try {
            root.getKeys(false).filter { it !in known }
        } catch (_: Exception) {
            emptyList()
        }
        if (unknown.isNotEmpty()) {
            GunConfigReader.warn("[Gun] gun-mechanism.yml 的 `$section` 段里有代码不会读取的键: $unknown（已忽略）")
        }
        for (nested in nestedAllowed) {
            val children = try {
                root.getConfigurationSection(nested)?.getKeys(false) ?: continue
            } catch (_: Exception) {
                continue
            }
            // 材质的子键是「材质名 → 其属性」，只校验每个材质内部的键
            for (material in children) {
                val inner = try {
                    root.getConfigurationSection("$nested.$material")?.getKeys(false) ?: continue
                } catch (_: Exception) {
                    continue
                }
                val bad = inner.filter { it !in ArmorMaterialKeys }
                if (bad.isNotEmpty()) {
                    GunConfigReader.warn("[Gun] `$section.$nested.$material` 里有代码不会读取的键: $bad（已忽略）")
                }
            }
        }
    }

    /** `armor.materials.<NAME>` 下真正被读取的三个键。 */
    private val ArmorMaterialKeys = setOf("durability-mult", "repair-material", "level-bonus")
}
