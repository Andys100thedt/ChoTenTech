package io.github.zzzyyylllty.chotentech.feature.gun

import io.github.zzzyyylllty.chotentech.feature.gun.GunConfigReader.bool
import io.github.zzzyyylllty.chotentech.feature.gun.GunConfigReader.dbl
import io.github.zzzyyylllty.chotentech.feature.gun.GunConfigReader.int
import io.github.zzzyyylllty.chotentech.feature.gun.GunConfigReader.str

/**
 * 枪械基础属性（gun.attributes 段，缺省值来自设计文档）。
 *
 * 这些值都是「基础值」：后续阶段在计算实际开火表现时，
 * 需要先与本段的加算项（[AddonData.attributes]）做加法，再考虑弹匣/子弹修正。
 */
data class GunAttributes(
    val machineEfficiency: Double = 100.0,
    val accuracy: Double = 75.0,
    val bulletSpeed: Double = 32.0,
    val fireRate: Double = 65.0,        // 发/分钟
    val barrelLength: Double = 1.2,
    val range: Double = 32.0,
    val recoilV: Double = 10.0,
    val recoilH: Double = 10.0,
    val durability: Double = 1000.0,
)

/**
 * 各类操作耗时（秒）。
 */
data class UsageTimes(
    val reload: Double = 2.0,
    val reloadFast: Double = 1.5,
    val removeMag: Double = 0.8,
    val bolt: Double = 0.9,
    val inspectChamber: Double = 1.48,
    val inspectMag: Double = 3.73,
    /**
     * 往**空枪**里装弹匣（`usage.insertMag`）：枪上没有旧弹匣可卸，只有「插入」这一步，
     * 换弹时用它代替 `reload` / `reloadFast`。
     *
     * 压弹 / 退弹的耗时不在这里：压弹时主手拿的是弹匣，耗时属于弹匣（见 [MagData.insertAmmo]）。
     */
    val insertMag: Double = 1.2,
    val fix: Double = 3.0,
    val fireMode: Double = 0.2,
    val draw: Double = 0.5,
    /**
     * 瞄准缩放倍数（`usage.zoom`，1.0 = 不放大）。
     *
     * 由 [io.github.zzzyyylllty.chotentech.feature.gun.GunAim.zoomOf] 读取，
     * 未配置时回落到 `GunSettings.scope.zoom`。
     */
    val zoom: Double = Double.NaN,
)

/**
 * 枪械静态配置（来自 Sertraline 物品的 `gun` 段）。
 *
 * @param id Sertraline 物品 ID（即 [io.github.zzzyyylllty.sertraline.Sertraline.api] 的 getId 结果）
 * @param caliber 口径，枪/弹匣/子弹之间靠它配对
 * @param auto 是否支持全自动（仅决定 [modes] 的缺省推导）
 * @param category 类别，缺省 pistol；[gunType] 与 [addonSlots] 的缺省推导都基于它
 * @param gunType 枪型，缺省为 `category.uppercase()`
 * @param recoilPattern 第 N 发 → 垂直后坐系数
 * @param shakePattern 第 N 发 → 水平偏移系数
 * @param modes SEMI / BURST / AUTO
 * @param addonSlots MUZZLE / SIGHT / GRIP / MAGWELL / STOCK
 * @param heatCapacity 热量上限；缺省（以及配置缺键 / 非正值）取全局 `gun-mechanism.yml` 的 `heat.capacity`，
 *   [heatPerShot] / [heatCoolPerTick] 同理。缺省值只在 [GunHeatSettings] 写一遍。
 */
data class GunData(
    val id: String,
    val caliber: String,
    val auto: Boolean = false,
    val category: String = "pistol",
    val gunType: String,
    val usage: UsageTimes = UsageTimes(),
    val attributes: GunAttributes = GunAttributes(),
    val recoilPattern: Map<Int, Double> = mapOf(1 to 1.0),   // 第 N 发 → 垂直后坐系数
    val shakePattern: Map<Int, Double> = mapOf(0 to 0.0),    // 第 N 发 → 水平偏移系数
    val burst: Int = 3,
    val modes: List<String> = emptyList(),                  // SEMI / BURST / AUTO
    val addonSlots: List<String> = emptyList(),             // MUZZLE/SIGHT/GRIP/MAGWELL/STOCK
    val heatCapacity: Double = GunSettings.heat.capacity,
    val heatPerShot: Double = GunSettings.heat.perShot,
    val heatCoolPerTick: Double = GunSettings.heat.coolPerTick,
    val jamChance: Double = 1.5,
)

/**
 * 弹匣静态配置（来自 `mag` 段）。
 */
data class MagData(
    val id: String,
    val caliber: String,
    val capacity: Int = 8,
    val machineEfficiency: Double = 0.0,
    val loadingSpeed: Double = 0.0,
    val ammoInspectionAccuracy: Int = 0,
    val ammoInspectionTime: Double = 2.0,
    val allowFastReload: Boolean = true,
    /** 往这只弹匣里压入一发的耗时（秒）。 */
    val insertAmmo: Double = 1.2,
    /** 从这只弹匣里退出一发的耗时（秒）。 */
    val removeAmmo: Double = 0.8,
)

/**
 * 子弹静态配置（来自 `ammo` 段）。
 */
data class AmmoData(
    val id: String,
    val caliber: String,
    val penetration: Double = 50.0,
    val damage: Double = 25.0,
    val armorDamage: Double = 20.0,
    val accuracy: Double = 0.0,
    val recoil: Double = 100.0,   // 百分比
    val stuckChance: Double = 0.0,
    val critChance: Double = 0.0,
    val pellets: Int = 1,
    val speedMult: Double = 1.0,
)

/**
 * 配件静态配置（来自 `addon` 段；也兼容「`ammo` 段里塞 gunType + attributes」的旧写法）。
 *
 * @param gunType 适配枪型列表
 * @param slot MUZZLE / SIGHT / GRIP / MAGWELL / STOCK
 * @param attributes 与 `gun.attributes` 同名，叠加时做加法
 * @param suppressor 0=不消音，越小越安静（0~1）
 */
data class AddonData(
    val id: String,
    val gunType: List<String>,
    val slot: String,
    val caliber: String? = null,
    val attributes: Map<String, Double> = emptyMap(),  // 与 gun.attributes 同名，做加法
    val suppressor: Double = 0.0,
    val zoom: Double = 1.0,
    val thermal: Boolean = false,
    val provider: String? = null,
    val attributesByLevel: Map<Int, Map<String, Double>> = emptyMap(),
) {
    fun atLevel(level: Int): AddonData = copy(attributes = attributesByLevel[level] ?: attributes)
}

/**
 * 护甲静态配置（来自 `armor` 段）。
 */
data class ArmorData(
    val id: String,
    val defense: Double = 0.0,
    val defenseLevel: Double = 0.0,
    val speed: Double = 0.0,
    val machineEfficiency: Double = 0.0,
    val material: String = "IRON",
    val part: List<String> = listOf("BODY"),
    val durability: Double = 500.0,
    /**
     * `part` 是否在配置里**显式写过**。
     *
     * [part] 的缺省值也是 `[BODY]`，所以单看值无法区分「玩家没写」与「玩家写了 part: [BODY]」；
     * 后者必须按显式声明生效（比如给头盔写 `part: [BODY]` 就是当护胸用），
     * 前者才回落到「按装备槽判定覆盖」。[ArmorManager.covers] 依赖这个标志。
     */
    val partConfigured: Boolean = false,
)

/**
 * Sertraline 配置段 → 强类型数据类的解析器。
 *
 * 所有解析都遵循两条原则：
 * 1. **不抛异常**：任一段解析失败一律返回 null 并打一条**正式 warning**（以前只走 devLog，
 *    正式服看不到），让调用方（[GunRegistry.reload]）可以「单条失败不影响整轮加载」。
 * 2. **数字类型宽容**：Sertraline 的 YAML 段来自 snakeyaml，同一个数字可能是
 *    Int / Long / Double / 甚至是字符串（引号包裹或占位符替换后），统一由 [GunConfigReader]
 *    解析；写了但非法（含 NaN / Infinity）的值告警后回落缺省值。
 * 3. **缺省值只写一遍**：各字段缺省一律取对应数据类的默认实例（`DEFAULT_*`），不在这里重复字面量。
 *
 * 键名风格说明：物品段沿用 camelCase（`heatCapacity` / `reloadFast`），`gun-mechanism.yml`
 * 是 kebab-case。两者并存是历史原因，改键名会破坏现有配置，因此不统一。
 */
object GunConfigParser {

    private val DEFAULT_USAGE = UsageTimes()
    private val DEFAULT_ATTRIBUTES = GunAttributes()
    /** 只取 burst / jamChance / 曲线等非热量缺省；热量缺省以加载时的 GunSettings.heat 为准。 */
    private val DEFAULT_GUN = GunData(id = "", caliber = "", gunType = "")
    private val DEFAULT_MAG = MagData(id = "", caliber = "")
    private val DEFAULT_AMMO = AmmoData(id = "", caliber = "")
    private val DEFAULT_ADDON = AddonData(id = "", gunType = emptyList(), slot = "")
    private val DEFAULT_ARMOR = ArmorData(id = "")

    /** 合法的射击模式（与 GunShoot 的分支一致）。 */
    private val KNOWN_MODES = setOf("SEMI", "BURST", "AUTO")

    // ==================== 各段解析入口 ====================

    /**
     * 解析 `gun` 段。`caliber` 为必要字段，缺失即失败。
     */
    fun parseGun(id: String, raw: Map<*, *>?): GunData? = GunConfigReader.withContext("gun $id") {
        try {
            val map = unwrap(raw, "gun") ?: return@withContext fail<GunData>("gun", id, "配置段为空")
            val caliber = str(map, "caliber", "").trim()
            if (caliber.isEmpty()) return@withContext fail<GunData>("gun", id, "缺少必要字段 caliber")

            val category = str(map, "category", "pistol").trim().lowercase().ifEmpty { "pistol" }
            val auto = bool(map, "auto", false)
            val gunType = str(map, "gunType", "").trim().ifEmpty { category.uppercase() }

            val usage = sub(map, "usage")?.let { u ->
                // 压弹 / 退弹耗时已挪到 mag 段：枪上的这两个键从来读不到（压弹时主手是弹匣）
                for (legacy in listOf("insertAmmo", "removeAmmo")) {
                    if (u.containsKey(legacy)) {
                        GunConfigReader.warn("[Gun] gun $id 的 usage.$legacy 已不再生效，请改写到弹匣的 mag.$legacy")
                    }
                }
                UsageTimes(
                    reload = time(u, "reload", DEFAULT_USAGE.reload),
                    reloadFast = time(u, "reloadFast", DEFAULT_USAGE.reloadFast),
                    removeMag = time(u, "removeMag", DEFAULT_USAGE.removeMag),
                    bolt = time(u, "bolt", DEFAULT_USAGE.bolt),
                    inspectChamber = time(u, "inspectChamber", DEFAULT_USAGE.inspectChamber),
                    inspectMag = time(u, "inspectMag", DEFAULT_USAGE.inspectMag),
                    insertMag = time(u, "insertMag", DEFAULT_USAGE.insertMag),
                    fix = time(u, "fix", DEFAULT_USAGE.fix),
                    fireMode = time(u, "fireMode", DEFAULT_USAGE.fireMode),
                    draw = time(u, "draw", DEFAULT_USAGE.draw),
                    // 未配置时保持 NaN，由 GunAim 回落到全局 scope.zoom
                    zoom = if (u.containsKey("zoom")) dbl(u, "zoom", DEFAULT_USAGE.zoom) else DEFAULT_USAGE.zoom,
                )
            } ?: DEFAULT_USAGE

            val attributes = sub(map, "attributes")?.let { a ->
                GunAttributes(
                    machineEfficiency = dbl(a, "machineEfficiency", DEFAULT_ATTRIBUTES.machineEfficiency),
                    accuracy = dbl(a, "accuracy", DEFAULT_ATTRIBUTES.accuracy),
                    // 弹速 / 射速 / 射程 / 耐久必须为正：耐久 <= 0 的新枪一出生就是「已损坏」，
                    // 射速 / 弹速 <= 0 会在射速间隔、弹道里除零或倒飞。非正值告警后回落缺省。
                    bulletSpeed = positive(a, "bulletSpeed", DEFAULT_ATTRIBUTES.bulletSpeed),
                    fireRate = positive(a, "fireRate", DEFAULT_ATTRIBUTES.fireRate),
                    barrelLength = dbl(a, "barrelLength", DEFAULT_ATTRIBUTES.barrelLength),
                    range = positive(a, "range", DEFAULT_ATTRIBUTES.range),
                    recoilV = dbl(a, "recoilV", DEFAULT_ATTRIBUTES.recoilV),
                    recoilH = dbl(a, "recoilH", DEFAULT_ATTRIBUTES.recoilH),
                    durability = positive(a, "durability", DEFAULT_ATTRIBUTES.durability),
                )
            } ?: DEFAULT_ATTRIBUTES

            val heat = GunSettings.heat
            GunData(
                id = id,
                caliber = caliber,
                auto = auto,
                category = category,
                gunType = gunType,
                usage = usage,
                attributes = attributes,
                recoilPattern = numMap(sub(map, "recoil"), DEFAULT_GUN.recoilPattern),
                shakePattern = numMap(sub(map, "shake"), DEFAULT_GUN.shakePattern),
                burst = int(map, "burst", DEFAULT_GUN.burst).coerceAtLeast(1),
                modes = modesOf(map, auto),
                addonSlots = addonSlotsOf(map, category),
                // 文档 §2.3 承诺「缺键 / 非正值回退全局值」：缺键时直接取 GunSettings.heat
                // （以前缺键回落硬编码 100 / 5 / 0.06，改了 gun-mechanism.yml 的 heat 段对没写键的枪无效）。
                // 非正值同样回退：`heatPerShot: 0` 就是一把永不升温的免热枪，`coolPerTick: 0`
                // 会让热量永久卡死（配合 heatLocked 直接锁死开火）。负 jamChance 钳到 0。
                // 依赖 GunSettings 先于 GunRegistry 加载（见 GunSystem.reloadAll）。
                heatCapacity = positiveOr(dbl(map, "heatCapacity", heat.capacity), heat.capacity),
                heatPerShot = positiveOr(dbl(map, "heatPerShot", heat.perShot), heat.perShot),
                heatCoolPerTick = positiveOr(dbl(map, "heatCoolPerTick", heat.coolPerTick), heat.coolPerTick),
                jamChance = dbl(map, "jamChance", DEFAULT_GUN.jamChance).coerceIn(0.0, 100.0),
            )
        } catch (e: Exception) {
            GunConfigReader.warn("[Gun] 解析 gun 段失败 (id=$id): ${e.message}")
            null
        }
    }

    /**
     * 解析 `mag` 段。`caliber` 为必要字段。
     */
    fun parseMag(id: String, raw: Map<*, *>?): MagData? = GunConfigReader.withContext("mag $id") {
        try {
            val map = unwrap(raw, "mag") ?: return@withContext fail<MagData>("mag", id, "配置段为空")
            val caliber = str(map, "caliber", "").trim()
            if (caliber.isEmpty()) return@withContext fail<MagData>("mag", id, "缺少必要字段 caliber")

            MagData(
                id = id,
                caliber = caliber,
                capacity = int(map, "capacity", DEFAULT_MAG.capacity).coerceAtLeast(0),
                machineEfficiency = dbl(map, "machineEfficiency", DEFAULT_MAG.machineEfficiency),
                loadingSpeed = dbl(map, "loadingSpeed", DEFAULT_MAG.loadingSpeed),
                ammoInspectionAccuracy = int(map, "ammoInspectionAccuracy", DEFAULT_MAG.ammoInspectionAccuracy),
                ammoInspectionTime = dbl(map, "ammoInspectionTime", DEFAULT_MAG.ammoInspectionTime),
                allowFastReload = bool(map, "allowFastReload", DEFAULT_MAG.allowFastReload),
                insertAmmo = time(map, "insertAmmo", DEFAULT_MAG.insertAmmo),
                removeAmmo = time(map, "removeAmmo", DEFAULT_MAG.removeAmmo),
            )
        } catch (e: Exception) {
            GunConfigReader.warn("[Gun] 解析 mag 段失败 (id=$id): ${e.message}")
            null
        }
    }

    /**
     * 解析 `ammo` 段。`caliber` 为必要字段。
     */
    fun parseAmmo(id: String, raw: Map<*, *>?): AmmoData? = GunConfigReader.withContext("ammo $id") {
        try {
            val map = unwrap(raw, "ammo") ?: return@withContext fail<AmmoData>("ammo", id, "配置段为空")
            val caliber = str(map, "caliber", "").trim()
            if (caliber.isEmpty()) return@withContext fail<AmmoData>("ammo", id, "缺少必要字段 caliber")

            AmmoData(
                id = id,
                caliber = caliber,
                // 负伤害 / 负破甲会变成「打一枪回血 / 修甲」；暴击率钳到 0~100（%）。
                // stuckChance 是卡壳率「修正」，允许为负（好弹药降低卡壳），运行时自有下限。
                penetration = dbl(map, "penetration", DEFAULT_AMMO.penetration).coerceAtLeast(0.0),
                damage = dbl(map, "damage", DEFAULT_AMMO.damage).coerceAtLeast(0.0),
                armorDamage = dbl(map, "armorDamage", DEFAULT_AMMO.armorDamage).coerceAtLeast(0.0),
                accuracy = dbl(map, "accuracy", DEFAULT_AMMO.accuracy),
                recoil = dbl(map, "recoil", DEFAULT_AMMO.recoil).coerceAtLeast(0.0),
                stuckChance = dbl(map, "stuckChance", DEFAULT_AMMO.stuckChance),
                critChance = dbl(map, "critChance", DEFAULT_AMMO.critChance).coerceIn(0.0, 100.0),
                pellets = int(map, "pellets", DEFAULT_AMMO.pellets).coerceAtLeast(1),
                // 弹速倍率 <= 0 会让子弹原地不动或倒着飞
                speedMult = positive(map, "speedMult", DEFAULT_AMMO.speedMult),
            )
        } catch (e: Exception) {
            GunConfigReader.warn("[Gun] 解析 ammo 段失败 (id=$id): ${e.message}")
            null
        }
    }

    /**
     * 解析 `addon` 段（也用于兼容写法：`ammo` 段里带 gunType + attributes 的情形）。
     *
     * [AddonData.slot] 是结构性必要字段（缺了就没法判断装到哪个槽位），缺失即失败；
     * [AddonData.gunType] 缺失时退化为空列表（表示「不限定枪型」），写 `"*"` 同样表示任意枪型，不视为失败。
     * 槽位不在 [AddonManager.KNOWN_SLOTS] 里时只告警（改装菜单只有这 5 个固定槽位，该配件永远装不上）。
     */
    fun parseAddon(id: String, raw: Map<*, *>?): AddonData? = GunConfigReader.withContext("addon $id") {
        try {
            val map = unwrap(raw, "addon") ?: return@withContext fail<AddonData>("addon", id, "配置段为空")
            val slot = str(map, "slot", "").trim()
            if (slot.isEmpty()) return@withContext fail<AddonData>("addon", id, "缺少必要字段 slot")
            if (slot.uppercase() !in AddonManager.KNOWN_SLOTS) {
                GunConfigReader.warn(
                    "[Gun] 配件 $id 的 slot '$slot' 不是已知槽位 ${AddonManager.KNOWN_SLOTS}，改装菜单无法安装它"
                )
            }

            val attributes = addonAttributes(id, sub(map, "attributes"))
            AddonData(
                id = id,
                gunType = strList(map, "gunType") ?: emptyList(),
                slot = slot.uppercase(),
                caliber = str(map, "caliber", "").trim().ifEmpty { null },
                attributes = attributes.getValue(0),
                // 0 = 不消音，(0, 1] = 音量倍率；> 1 没有意义（运行时也会钳到 1）
                suppressor = dbl(map, "suppressor", DEFAULT_ADDON.suppressor).coerceIn(0.0, 1.0),
                zoom = dbl(map, "zoom", DEFAULT_ADDON.zoom),
                thermal = bool(map, "thermal", DEFAULT_ADDON.thermal),
                provider = str(map, "provider", "").trim().uppercase(java.util.Locale.ROOT).ifEmpty { null },
                attributesByLevel = attributes,
            )
        } catch (e: Exception) {
            GunConfigReader.warn("[Gun] 解析 addon 段失败 (id=$id): ${e.message}")
            null
        }
    }

    /**
     * 解析 `armor` 段。全字段都有缺省值，只要段存在就能解析出对象。
     */
    fun parseArmor(id: String, raw: Map<*, *>?): ArmorData? = GunConfigReader.withContext("armor $id") {
        try {
            val map = unwrap(raw, "armor") ?: return@withContext fail<ArmorData>("armor", id, "配置段为空")
            val declaredParts = strList(map, "part")
            val parts = declaredParts
                ?.map { it.trim().uppercase() }
                ?.filter { it.isNotEmpty() }
                ?.ifEmpty { null }
                ?: DEFAULT_ARMOR.part

            ArmorData(
                id = id,
                defense = dbl(map, "defense", DEFAULT_ARMOR.defense).coerceAtLeast(0.0),
                defenseLevel = dbl(map, "defenseLevel", DEFAULT_ARMOR.defenseLevel).coerceAtLeast(0.0),
                speed = dbl(map, "speed", DEFAULT_ARMOR.speed),
                machineEfficiency = dbl(map, "machineEfficiency", DEFAULT_ARMOR.machineEfficiency),
                material = str(map, "material", DEFAULT_ARMOR.material).trim().ifEmpty { DEFAULT_ARMOR.material },
                part = parts,
                // 耐久上限 <= 0 的护甲一穿上就是「已破碎」
                durability = positive(map, "durability", DEFAULT_ARMOR.durability),
                partConfigured = !declaredParts.isNullOrEmpty(),
            )
        } catch (e: Exception) {
            GunConfigReader.warn("[Gun] 解析 armor 段失败 (id=$id): ${e.message}")
            null
        }
    }

    // ==================== 段兼容工具 ====================

    /**
     * 兼容「传入整段 ModernSItem.config」的调用方式：
     * 若 raw 里还有一层同名子段（如 config["gun"]），且 raw 自身不像该段，则下钻一层。
     *
     * ⚠️ 这里只认**该段自己的**「识别字段」，不能用 `caliber` 统一判：
     * 旧实现是 `!raw.containsKey("caliber")`，于是只要写了 caliber，即使真的多套了一层
     * `gun: { gun: {...} }` 也永不下钻；而没写 caliber 时又会把非法段误判成「嵌套」。
     * 现在缺识别字段一律由各 parse 函数自己 `fail(...)` 报错（进 GunRegistry 的失败计数），
     * 不再靠下钻去「救」一份写错的配置。
     */
    private fun unwrap(raw: Map<*, *>?, key: String): Map<*, *>? {
        if (raw == null) return null
        val nested = sub(raw, key) ?: return raw
        // 已经是段内容（自身带了该段的任何一个识别字段）就不再下钻
        if (raw.keys.mapNotNull { it?.toString() }.any { it in markerKeysOf(key) }) return raw
        return nested
    }

    /** 各段的「识别字段」：出现任意一个就说明 raw 已经是段内容本身。 */
    private fun markerKeysOf(key: String): Set<String> = when (key) {
        "gun" -> setOf("caliber", "usage", "attributes", "modes", "addonSlots", "category", "gunType")
        "mag" -> setOf("caliber", "capacity", "allowFastReload")
        "ammo" -> setOf("caliber", "damage", "penetration", "armorDamage", "gunType")
        "addon" -> setOf("slot", "gunType", "attributes")
        "armor" -> setOf("defense", "defenseLevel", "material", "part", "durability")
        else -> emptySet()
    }

    /**
     * `ammo` 段是否其实是 addon（设计里要求的兼容写法）：
     * 同时含 gunType 与 attributes，且**不含** damage / penetration。
     *
     * **已弃用**：仍兼容解析，但 [GunRegistry] 加载时会正式告警，请改写成 `addon` 段。
     */
    fun isAddonShapedAmmo(raw: Map<*, *>?): Boolean {
        if (raw == null) return false
        val map = sub(raw, "ammo") ?: raw
        return map.containsKey("gunType") &&
            map.containsKey("attributes") &&
            !map.containsKey("damage") &&
            !map.containsKey("penetration")
    }

    // ==================== 缺省推导 ====================

    /**
     * modes 缺省推导：auto=false → [SEMI]；auto=true → [SEMI, AUTO]
     *
     * 显式配置时**原样保留**（不删、不去重）：物品 NBT 里存的是档位下标，删掉一项后面的档位会整体错位；
     * 射击分支不认识的模式按半自动处理，所以 `[SINGLE, AUTO]` 这类写法一直能用，这里只告警。
     */
    private fun modesOf(map: Map<*, *>, auto: Boolean): List<String> {
        val configured = strList(map, "modes")
            ?.map { it.trim().uppercase() }
            ?.filter { it.isNotEmpty() }
        if (!configured.isNullOrEmpty()) {
            val invalid = configured.filter { it !in KNOWN_MODES }
            if (invalid.isNotEmpty()) {
                GunConfigReader.warn("[Gun] 配置项 `modes` 含未知射击模式 $invalid（可用 $KNOWN_MODES），这些档位按半自动处理")
            }
            return configured
        }
        return if (auto) listOf("SEMI", "AUTO") else listOf("SEMI")
    }

    /** addonSlots 缺省推导：pistol → 4 槽；其它 → 3 槽 */
    private fun addonSlotsOf(map: Map<*, *>, category: String): List<String> {
        val configured = strList(map, "addonSlots")
            ?.map { it.trim().uppercase() }
            ?.filter { it.isNotEmpty() }
        if (!configured.isNullOrEmpty()) {
            val unknown = configured.filter { it !in AddonManager.KNOWN_SLOTS }
            if (unknown.isNotEmpty()) {
                GunConfigReader.warn(
                    "[Gun] 配置项 `addonSlots` 含未知槽位 $unknown（改装菜单只有 ${AddonManager.KNOWN_SLOTS}），这些槽位不会显示"
                )
            }
            return configured
        }
        return if (category == "pistol") {
            listOf("MUZZLE", "SIGHT", "GRIP", "MAGWELL")
        } else {
            listOf("MUZZLE", "SIGHT", "GRIP")
        }
    }

    // ==================== Map 读取小工具 ====================

    // str / dbl / int / bool 统一由 [GunConfigReader] 提供（与 GunSettings 共用同一套规则）。

    private fun <T> fail(section: String, id: String, reason: String): T? {
        GunConfigReader.warn("[Gun] 解析 $section 段失败 (id=$id): $reason")
        return null
    }

    private fun sub(map: Map<*, *>, key: String): Map<*, *>? = map[key] as? Map<*, *>

    /**
     * 读取字符串列表，同时容忍单个字符串（YAML 里常写成 `part: BODY` 而不是列表）。
     */
    private fun strList(map: Map<*, *>, key: String): List<String>? {
        val value = map[key] ?: return null
        val items = when (value) {
            is Collection<*> -> value.toList()
            is Array<*> -> value.toList()
            else -> listOf(value)
        }
        val parsed = items.mapNotNull { it?.toString()?.trim()?.takeIf { text -> text.isNotEmpty() } }
        return if (parsed.isEmpty()) null else parsed
    }

    /**
     * 把「键是数字」的 YAML map（如 `1: 1`）转成按 key 升序的 LinkedHashMap<Int, Double>。
     */
    private fun numMap(raw: Map<*, *>?, def: Map<Int, Double>): Map<Int, Double> {
        if (raw == null || raw.isEmpty()) return def
        val parsed = LinkedHashMap<Int, Double>()
        for ((k, v) in raw) {
            val index = k?.toString()?.trim()?.toDoubleOrNull()?.toInt() ?: continue
            val value = v?.toString()?.trim()?.toDoubleOrNull()?.takeIf { it.isFinite() } ?: continue
            parsed[index] = value
        }
        if (parsed.isEmpty()) return def
        val sorted = LinkedHashMap<Int, Double>(parsed.size)
        for (index in parsed.keys.sorted()) {
            sorted[index] = parsed.getValue(index)
        }
        return sorted
    }

    private val addonArithmetic = Regex("""(?:%level%|[0-9.eE+*/%()\s-])+""")

    private fun addonAttributes(id: String, raw: Map<*, *>?): Map<Int, Map<String, Double>> {
        val byLevel = ADDON_LEVELS.associateWith { linkedMapOf<String, Double>() }
        for ((k, v) in raw.orEmpty()) {
            val key = k?.toString()?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            // effectiveAttributes 只汇总 AddonManager.ATTRIBUTE_KEYS 这 9 个键，其余键写了也不生效
            if (key !in AddonManager.ATTRIBUTE_KEYS) {
                GunConfigReader.warn(
                    "[Gun] 配件 $id 的属性 `$key` 不会生效（可用: ${AddonManager.ATTRIBUTE_KEYS.joinToString()}），已忽略"
                )
                continue
            }
            val source = v?.toString()?.trim().orEmpty()
            try {
                val constant = source.toDoubleOrNull()
                val values = if (constant != null) {
                    ADDON_LEVELS.map { constant }
                } else {
                    require(addonArithmetic.matches(source)) { "仅支持数字、算术运算和 %level%" }
                    val expression = io.github.zzzyyylllty.chotentech.util.JexlUtil.prodJexlCompiler
                        .compileToExpression(source.replace("%level%", "level"))
                    ADDON_LEVELS.map { level ->
                        (expression.eval(mapOf("level" to level.toDouble())) as? Number)?.toDouble()
                            ?: error("等级 $level 的结果不是数字")
                    }
                }
                require(values.all(Double::isFinite)) { "结果包含非有限数值" }
                byLevel.forEach { (level, attributes) -> attributes[key] = values[level] }
            } catch (e: Exception) {
                GunConfigReader.warn("[Gun] 跳过配件 $id 的属性 $key: ${e.message}")
            }
        }
        return byLevel
    }

    /** 读条耗时（秒）：负数没有意义（读条会立即完成且进度条倒走），钳到 0。 */
    private fun time(map: Map<*, *>, key: String, def: Double): Double = dbl(map, key, def).coerceAtLeast(0.0)

    /** 必须为正的数值：写了非正值时告警并回落缺省（缺键 / 非数字的告警由 [GunConfigReader] 负责）。 */
    private fun positive(map: Map<*, *>, key: String, def: Double): Double {
        val value = dbl(map, key, def)
        if (value > 0.0) return value
        GunConfigReader.invalid(key, value, def, "正数")
        return def
    }

    /** 「必须是正数」的配置项：非正 / 非有限一律回退到全局缺省值（文档 §2.3 的承诺）。 */
    private fun positiveOr(value: Double, fallback: Double): Double =
        if (value.isFinite() && value > 0.0) value else fallback
}
