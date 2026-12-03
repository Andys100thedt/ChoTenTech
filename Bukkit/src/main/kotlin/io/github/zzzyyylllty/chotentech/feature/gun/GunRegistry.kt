package io.github.zzzyyylllty.chotentech.feature.gun

import io.github.zzzyyylllty.chotentech.util.devLog
import io.github.zzzyyylllty.sertraline.Sertraline
import org.bukkit.inventory.ItemStack

/**
 * 枪械系统 P0 注册表：把 Sertraline 物品里静态的 `gun` / `mag` / `ammo` / `addon` / `armor`
 * 段解析成强类型数据类，并只读缓存起来供后续阶段（射击、换弹、护甲结算）查询。
 *
 * 设计要点：
 * - **只读 + 原子重建**：[reload] 先解析到局部表，再一次性发布不可变快照。
 * - **单条失败隔离**：每一条配置单独 try/catch，一条坏 YAML 不能中断整轮加载。
 * - **线程安全**：`@Volatile` 快照可被任意线程读取，异步 reload 不会产生空表窗口。
 * - **幂等**：多次 reload 结果一致，不做任何「只 put 不 clear」的累积。
 * - **正式告警**：解析失败 / 跨段引用错误走 [GunConfigReader.warn]（正式服控制台可见），
 *   不再只写 devLog。
 * - **加载顺序**：枪械热量缺省取自 [GunSettings]，必须先 `GunSettings.load()` 再 [reload]；
 *   外部请统一调用 [GunSystem.reloadAll]。
 */
object GunRegistry {

    private data class RegistrySnapshot(
        val guns: Map<String, GunData> = emptyMap(),
        val mags: Map<String, MagData> = emptyMap(),
        val ammos: Map<String, AmmoData> = emptyMap(),
        val addons: Map<String, AddonData> = emptyMap(),
        val armors: Map<String, ArmorData> = emptyMap(),
    )

    /** 异步解析期间主线程继续读取旧快照，发布后五张表在同一代快照中。 */
    @Volatile
    private var snapshot = RegistrySnapshot()

    // ==================== 加载 ====================

    /**
     * 全量原子重建注册表；可在异步重载中调用，发布前读线程始终看到旧快照。
     */
    fun reload() {
        AddonSettings.load()
        val items = try {
            Sertraline.api().getAllItems()
        } catch (e: Exception) {
            GunConfigReader.warn("[Gun] 读取 Sertraline 物品表失败，保留上一份枪械注册表: ${e.message}")
            return
        }

        // 全部解析到局部表；完成前绝不修改正在服务主线程的旧快照。
        val guns = mutableMapOf<String, GunData>()
        val mags = mutableMapOf<String, MagData>()
        val ammos = mutableMapOf<String, AmmoData>()
        val addons = mutableMapOf<String, AddonData>()
        val armors = mutableMapOf<String, ArmorData>()
        if (items.isEmpty()) {
            devLog("[Gun] Sertraline 未返回任何物品，枪械注册表为空")
        }

        var failed = 0
        for ((key, item) in items) {
            try {
                // 以 getAllItems() 的 key 为准（这正是 getId() / buildItem() 使用的 ID），
                // item.key 只在极端情况下做兜底。
                val id = key.ifBlank { item.key }
                failed += loadOne(id, item.config, guns, mags, ammos, addons, armors)
            } catch (e: Exception) {
                failed++
                GunConfigReader.warn("[Gun] 加载物品 ${key} 失败，已跳过: ${e.message}")
            }
        }

        val loaded = RegistrySnapshot(
            guns = guns.toMap(),
            mags = mags.toMap(),
            ammos = ammos.toMap(),
            addons = addons.toMap(),
            armors = armors.toMap(),
        )
        snapshot = loaded
        validateReferences(loaded)
        val total = loaded.guns.size + loaded.mags.size + loaded.ammos.size + loaded.addons.size + loaded.armors.size
        devLog(
            "[Gun] 枪械注册表已加载: gun=${loaded.guns.size} mag=${loaded.mags.size} ammo=${loaded.ammos.size} " +
                "addon=${loaded.addons.size} armor=${loaded.armors.size} (总条目 $total, 失败 $failed)"
        )
    }

    /**
     * 解析单个物品的全部枪械段。同一个物品理论上可以同时带多段（例如枪 + 默认弹匣），
     * 所以这里逐段独立处理，互不影响。
     *
     * @return 解析失败的段数。各 parse 函数失败时只返回 null（不抛异常），
     *   以前这里不计数，重载日志的「失败 N」永远是 0。
     */
    private fun loadOne(
        id: String,
        config: Map<*, *>,
        guns: MutableMap<String, GunData>,
        mags: MutableMap<String, MagData>,
        ammos: MutableMap<String, AmmoData>,
        addons: MutableMap<String, AddonData>,
        armors: MutableMap<String, ArmorData>,
    ): Int {
        var failed = 0
        fun <T : Any> put(section: String, target: MutableMap<String, T>, parse: () -> T?) {
            val ok = guard(section, id) { parse()?.also { target[id] = it } != null }
            if (!ok) failed++
        }
        section(config, "gun")?.let { raw -> put("gun", guns) { GunConfigParser.parseGun(id, raw) } }
        section(config, "mag")?.let { raw -> put("mag", mags) { GunConfigParser.parseMag(id, raw) } }
        section(config, "ammo")?.let { raw ->
            // 兼容写法：ammo 段同时带 gunType + attributes 且没有 damage/penetration 时按配件解析。
            // 该写法已弃用：保留兼容，但加载时正式告警，提示改写成 addon 段。
            if (GunConfigParser.isAddonShapedAmmo(raw)) {
                GunConfigReader.warn(
                    "[Gun] 物品 $id 用 ammo 段写配件（gunType + attributes）的兼容写法已弃用，请改写成 addon 段"
                )
                put("ammo(addon 兼容)", addons) { GunConfigParser.parseAddon(id, raw) }
            } else {
                put("ammo", ammos) { GunConfigParser.parseAmmo(id, raw) }
            }
        }
        section(config, "addon")?.let { raw -> put("addon", addons) { GunConfigParser.parseAddon(id, raw) } }
        section(config, "armor")?.let { raw -> put("armor", armors) { GunConfigParser.parseArmor(id, raw) } }
        return failed
    }

    private fun section(config: Map<*, *>, key: String): Map<*, *>? = config[key] as? Map<*, *>

    /**
     * 跨段引用一致性检查：只告警，不阻断加载。
     *
     * 以前这些错配完全静默：口径没有对应弹药要等开火才失败，配件 gunType 写错只表现为
     * 「不匹配」，护甲材质写错会静默回落 IRON（减伤系数直接错一档）。现在重载日志会点名。
     */
    private fun validateReferences(snapshot: RegistrySnapshot) {
        val calibers = snapshot.ammos.values.map { it.caliber.lowercase() }.toSet()
        val magCalibers = snapshot.mags.values.map { it.caliber.lowercase() }.toSet()
        val gunTypes = snapshot.guns.values.map { it.gunType }.toSet()
        val materials = GunSettings.armor.materials.keys.map { it.uppercase() }.toSet()

        val noAmmo = snapshot.guns.values
            .filter { it.caliber.isNotBlank() && it.caliber.lowercase() !in calibers }
            .map { "${it.id}(${it.caliber})" }
        if (noAmmo.isNotEmpty()) GunConfigReader.warn("[Gun] 以下枪械的口径没有任何 ammo 定义，将永远打不响: $noAmmo")

        val noMag = snapshot.guns.values
            .filter { it.caliber.isNotBlank() && it.caliber.lowercase() !in magCalibers }
            .map { "${it.id}(${it.caliber})" }
        if (noMag.isNotEmpty()) GunConfigReader.warn("[Gun] 以下枪械的口径没有任何 mag 定义，换弹永远找不到弹匣: $noMag")

        val badAddons = snapshot.addons.values
            .filter { addon ->
                addon.gunType.isNotEmpty() &&
                    addon.gunType.none { it == AddonManager.ANY_GUN_TYPE || gunTypes.any { type -> type.equals(it, true) } }
            }
            .map { "${it.id}(${it.gunType})" }
        if (badAddons.isNotEmpty()) GunConfigReader.warn("[Gun] 以下配件的 gunType 没有任何枪械匹配: $badAddons")

        val badMaterials = snapshot.armors.values
            .filter { it.material.uppercase() !in materials }
            .map { "${it.id}(${it.material})" }
        if (badMaterials.isNotEmpty()) {
            GunConfigReader.warn("[Gun] 以下护甲使用了未定义的 material，将按 IRON 静默结算: $badMaterials")
        }
    }

    /** 执行单段注册；返回是否成功（异常与解析失败都算失败）。 */
    private fun guard(section: String, id: String, block: () -> Boolean): Boolean {
        return try {
            block()
        } catch (e: Exception) {
            GunConfigReader.warn("[Gun] 注册 $section 段失败 (id=$id)，已跳过: ${e.message}")
            false
        }
    }

    // ==================== 按 ID 查询 ====================

    fun gun(id: String?): GunData? = if (id == null) null else snapshot.guns[id]

    fun mag(id: String?): MagData? = if (id == null) null else snapshot.mags[id]

    fun ammo(id: String?): AmmoData? = if (id == null) null else snapshot.ammos[id]

    fun armor(id: String?): ArmorData? = if (id == null) null else snapshot.armors[id]

    fun addon(id: String?): AddonData? = if (id == null) null else snapshot.addons[id]

    // ==================== 按物品查询 ====================

    fun gunOf(item: ItemStack?): GunData? = gun(idOf(item))

    fun magOf(item: ItemStack?): MagData? = mag(idOf(item))

    fun ammoOf(item: ItemStack?): AmmoData? = ammo(idOf(item))

    fun armorOf(item: ItemStack?): ArmorData? = armor(idOf(item))

    fun addonOf(item: ItemStack?): AddonData? = addon(idOf(item))

    /**
     * 物品 → Sertraline ID。null / 空气 / 数量 0 / 非 Sertraline 物品一律返回 null，
     * 调用方不需要自己判空。
     */
    private fun idOf(item: ItemStack?): String? {
        if (item == null) return null
        return try {
            if (item.type.isAir || item.amount <= 0) null else Sertraline.api().getId(item)
        } catch (_: Exception) {
            null
        }
    }

    // ==================== 聚合查询 ====================

    /** 按枪型筛选（忽略大小写）。 */
    fun byGunType(type: String): List<GunData> =
        snapshot.guns.values.filter { it.gunType.equals(type, ignoreCase = true) }

    /** 按口径筛选子弹（忽略大小写）。 */
    fun byCaliber(caliber: String): List<AmmoData> =
        snapshot.ammos.values.filter { it.caliber.equals(caliber, ignoreCase = true) }

    /** 所有枪械的快照。 */
    fun allGuns(): Collection<GunData> = ArrayList(snapshot.guns.values)

    /** 所有弹匣的快照。 */
    fun allMags(): Collection<MagData> = ArrayList(snapshot.mags.values)

    /** 所有子弹的快照。 */
    fun allAmmos(): Collection<AmmoData> = ArrayList(snapshot.ammos.values)

    /** 所有配件的快照。 */
    fun allAddons(): Collection<AddonData> = ArrayList(snapshot.addons.values)

    /** 所有护甲的快照。 */
    fun allArmors(): Collection<ArmorData> = ArrayList(snapshot.armors.values)

    /** 注册表里出现过的全部 Sertraline ID（调试命令补全用）。 */
    fun allIds(): List<String> {
        val current = snapshot
        return (current.guns.keys + current.mags.keys + current.ammos.keys + current.addons.keys + current.armors.keys)
            .distinct().sorted()
    }

    // ==================== 统计 ====================

    fun gunCount(): Int = snapshot.guns.size

    fun magCount(): Int = snapshot.mags.size

    fun ammoCount(): Int = snapshot.ammos.size

    fun addonCount(): Int = snapshot.addons.size

    fun armorCount(): Int = snapshot.armors.size

    /** 全部段条目数之和（调试命令 /ctt gun info 的「总数」）。 */
    fun size(): Int = gunCount() + magCount() + ammoCount() + addonCount() + armorCount()
}
