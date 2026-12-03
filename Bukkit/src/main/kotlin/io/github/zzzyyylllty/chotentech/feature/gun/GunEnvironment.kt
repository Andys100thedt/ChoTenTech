package io.github.zzzyyylllty.chotentech.feature.gun

import io.github.zzzyyylllty.chotentech.function.player.getPlayerLevel
import io.github.zzzyyylllty.chotentech.logger.warningS
import org.bukkit.Material
import org.bukkit.entity.Player
import taboolib.module.configuration.Config
import taboolib.module.configuration.Configuration

/**
 * 层级环境对枪械属性的修正（`gun-environment.yml`）。
 *
 * 设计取舍：
 * - [GunAttributes] 里只修「射击相关」的字段；`durability` 与 `barrelLength` 不参与，
 *   因为 `durability` 会被 [GunInstance.readEnsured] 写进物品 NBT，一旦随层级变化
 *   就会出现「同一把枪换个层级最大耐久变了」的实例数据前后不一致。
 * - 另外可修正几项**不在 GunAttributes 里**的开火参数（[EXTRA_FIELDS]）：
 *   每发热量、散热速度、卡壳率、磨损、开火体力消耗，由 [GunShoot] 开火时实际套用。
 * - 配置在 [reload] 时一次性解析成 `levelId → Adjustment` 的缓存（已与 `default` 合并），
 *   开火时只做一次 Map 查找，不再逐项按字符串读配置。
 * - 本对象不做任何「是否在射击」的判断，纯函数式地给出修正值，由调用方决定用在哪。
 */
object GunEnvironment {

    @Config("gun-environment.yml")
    lateinit var settings: Configuration

    /** 允许被环境修正的 [GunAttributes] 字段名，与属性名一一对应。 */
    private val FIELDS = listOf(
        "machineEfficiency", "accuracy", "bulletSpeed",
        "fireRate", "range", "recoilV", "recoilH",
    )

    /**
     * GunAttributes 之外、开火时额外可修正的项：
     * - `heatPerShot` 每发热量、`heatCoolPerTick` 每 tick 散热（[GunData] 同名字段）
     * - `jamChance` 卡壳率（百分比，[GunData.jamChance]）
     * - `wear` 每发耐久磨损（乘在 `wear.per-shot` 的结果上）
     * - `staminaCost` 每发手部体力消耗（乘在 `stamina.shot-cost` 的结果上）
     */
    private val EXTRA_FIELDS = listOf("heatPerShot", "heatCoolPerTick", "jamChance", "wear", "staminaCost")

    private val ALL_FIELDS = FIELDS + EXTRA_FIELDS

    /** 某个层级的修正值。[add] 是加法，[multiply] 是乘法因子（1.0 = 不变）。 */
    data class Adjustment(
        val add: Map<String, Double> = emptyMap(),
        val multiply: Map<String, Double> = emptyMap(),
        val waterJam: Boolean = true,
    ) {
        /** 没有任何数值修正（只可能有 water-jam 开关）。 */
        val isNeutral: Boolean get() = add.isEmpty() && multiply.isEmpty()

        /** 对单个数值套用「先乘后加」。 */
        fun value(key: String, current: Double): Double =
            current * (multiply[key] ?: 1.0) + (add[key] ?: 0.0)
    }

    private val NEUTRAL = Adjustment()

    /** `default` 段单独解析的结果（不在任何层级时使用）。 */
    @Volatile
    private var defaultAdjustment: Adjustment = NEUTRAL

    /** 层级 id → 已与 `default` 合并好的修正。 */
    @Volatile
    private var byLevel: Map<String, Adjustment> = emptyMap()

    /** 缓存是否已经从当前 [settings] 建立过（首次使用时懒建立）。 */
    @Volatile
    private var built = false

    /**
     * 重读 `gun-environment.yml` 并重建缓存。
     *
     * 由 [GunTuning.load]（即枪械配置重载）调用；首次使用时若还没建立过也会懒建立一次。
     */
    fun reload() {
        if (!::settings.isInitialized) return
        try {
            settings.reload()
        } catch (e: Exception) {
            warningS("[Gun] 重读 gun-environment.yml 失败，沿用内存中的内容: ${e.message}")
        }
        rebuild()
    }

    /** 把当前 [settings] 解析成缓存。 */
    private fun rebuild() {
        if (!::settings.isInitialized) return
        val defaults = parseSection("default", null)
        val levels = linkedMapOf<String, Adjustment>()
        val keys = try {
            settings.getKeys(false)
        } catch (_: Exception) {
            emptySet()
        }
        for (key in keys) {
            if (key == "default" || !settings.isConfigurationSection(key)) continue
            levels[key] = parseSection(key, defaults)
        }
        defaultAdjustment = defaults
        byLevel = levels
        built = true
    }

    /**
     * 解析单个段；[base] 不为空时在它的基础上按 key 覆盖（层级段写了哪项就覆盖 default 的同名项）。
     */
    private fun parseSection(section: String, base: Adjustment?): Adjustment {
        val add = LinkedHashMap(base?.add ?: emptyMap())
        val multiply = LinkedHashMap(base?.multiply ?: emptyMap())
        var waterJam = base?.waterJam ?: true
        if (!settings.isConfigurationSection(section)) return Adjustment(add, multiply, waterJam)
        warnUnknown("$section.add")
        warnUnknown("$section.multiply")
        for (key in ALL_FIELDS) {
            readNumber("$section.add.$key")?.let { add[key] = it }
            val factor = readNumber("$section.multiply.$key") ?: continue
            if (factor <= 0.0) {
                // 乘法因子 <= 0 没有物理意义（会把属性归零或取负），忽略并正式告警。
                warningS("[Gun] gun-environment.yml `$section.multiply.$key` = $factor <= 0，已忽略（视为 1.0）")
                continue
            }
            multiply[key] = factor
        }
        if (settings.contains("$section.water-jam")) {
            waterJam = settings.getBoolean("$section.water-jam", waterJam)
        }
        return Adjustment(add, multiply, waterJam)
    }

    private fun readNumber(path: String): Double? {
        if (!settings.contains(path)) return null
        val raw = try {
            settings.getString(path)?.trim()
        } catch (_: Exception) {
            null
        }
        val value = raw?.toDoubleOrNull()
        if (value == null || !value.isFinite()) {
            warningS("[Gun] gun-environment.yml `$path` 不是有效数字（$raw），已忽略")
            return null
        }
        return value
    }

    private fun warnUnknown(path: String) {
        val keys = try {
            settings.getConfigurationSection(path)?.getKeys(false) ?: return
        } catch (_: Exception) {
            return
        }
        val unknown = keys.filter { it !in ALL_FIELDS }
        if (unknown.isNotEmpty()) {
            warningS("[Gun] gun-environment.yml `$path` 里有不支持的键: $unknown（已忽略）")
        }
    }

    /** 玩家当前层级 + `default` 合并后的修正。 */
    fun adjustment(player: Player): Adjustment = adjustment(
        try {
            player.getPlayerLevel()?.id
        } catch (_: Exception) {
            null
        },
    )

    /**
     * 按层级 id 取修正（缓存查找）。
     *
     * @param levelId `levels` 目录下 yml 里的层级键（如 `level-4`），null 表示不在任何层级
     */
    fun adjustment(levelId: String?): Adjustment {
        if (!::settings.isInitialized) return NEUTRAL
        if (!built) rebuild()
        if (levelId == null) return defaultAdjustment
        return byLevel[levelId] ?: defaultAdjustment
    }

    /**
     * 把环境修正叠加到已经算好的「基础 + 配件」属性上。
     *
     * 乘法在前、加法在后；夹取范围与 [AddonManager.effectiveAttributes] 保持一致，
     * 避免环境配置把属性推出合法区间（例如人机功效超过 100）。
     */
    fun apply(player: Player, base: GunAttributes): GunAttributes = apply(adjustment(player), base)

    /** 同上，但直接使用调用方已经取好的修正（开火路径只查一次层级）。 */
    fun apply(adj: Adjustment, base: GunAttributes): GunAttributes {
        if (adj.isNeutral) return base
        return base.copy(
            machineEfficiency = adj.value("machineEfficiency", base.machineEfficiency).coerceIn(0.0, 100.0),
            accuracy = adj.value("accuracy", base.accuracy).coerceIn(0.0, 100.0),
            bulletSpeed = adj.value("bulletSpeed", base.bulletSpeed).coerceAtLeast(1.0),
            fireRate = adj.value("fireRate", base.fireRate).coerceAtLeast(1.0),
            range = adj.value("range", base.range).coerceAtLeast(1.0),
            recoilV = adj.value("recoilV", base.recoilV).coerceAtLeast(0.0),
            recoilH = adj.value("recoilH", base.recoilH).coerceAtLeast(0.0),
        )
    }

    /**
     * 把 GunData 上的热量 / 卡壳字段按环境修正（属性部分不动，由 [apply] 负责）。
     *
     * 热量容量不参与修正：容量变化会让 NBT 里的热量瞬间换档。
     */
    fun applyGun(adj: Adjustment, gun: GunData): GunData {
        if (adj.isNeutral) return gun
        return gun.copy(
            heatPerShot = adj.value("heatPerShot", gun.heatPerShot).coerceAtLeast(0.0),
            // 散热至少保留原值的 10%：环境把散热压到 0 会让触顶的枪在该环境里永久锁定
            heatCoolPerTick = adj.value("heatCoolPerTick", gun.heatCoolPerTick)
                .coerceAtLeast(gun.heatCoolPerTick * 0.1),
            jamChance = adj.value("jamChance", gun.jamChance).coerceIn(0.0, 100.0),
        )
    }

    /** 每发磨损的环境修正（乘加在 `wear.per-shot` 的计算结果上）。 */
    fun wear(adj: Adjustment, base: Double): Double = adj.value("wear", base).coerceAtLeast(0.0)

    /** 每发体力消耗的环境修正（乘加在 `stamina.shot-cost` 的计算结果上）。 */
    fun staminaCost(adj: Adjustment, base: Double): Double = adj.value("staminaCost", base).coerceAtLeast(0.0)

    /**
     * 是否**完全浸没**在水中：判眼睛所在方块。
     *
     * 用眼睛位置而不是 `player.isInWater`（只要身体沾水就为 true，站着浅水也会命中），
     * 这样「水深不过腰」不会触发必卡壳。
     *
     * 眼睛所在方块是含水方块（含水台阶 / 楼梯 / 栅栏等）或海草、海带这类「本身就是水」的方块时
     * 同样算浸没：以前只认 `WATER` / `BUBBLE_COLUMN`，在海带丛或含水方块里潜水永远不会打湿。
     */
    fun isFullySubmerged(player: Player): Boolean {
        val block = player.eyeLocation.block
        return when (block.type) {
            Material.WATER, Material.BUBBLE_COLUMN,
            Material.KELP, Material.KELP_PLANT, Material.SEAGRASS, Material.TALL_SEAGRASS -> true
            else -> (block.blockData as? org.bukkit.block.data.Waterlogged)?.isWaterlogged == true
        }
    }

    /**
     * 是否该给手上的枪打「入水标记」：完全浸没 + 当前层级允许 `water-jam`。
     *
     * 注意标记是**打给枪**的（[GunState.wetJam]），由 [GunStateManager] 每秒检查一次；
     * 开火时只看标记，不再检查玩家是否还在水里——所以泡过水之后上岸第一枪照样卡壳。
     */
    fun shouldWet(player: Player): Boolean =
        isFullySubmerged(player) && adjustment(player).waterJam
}
