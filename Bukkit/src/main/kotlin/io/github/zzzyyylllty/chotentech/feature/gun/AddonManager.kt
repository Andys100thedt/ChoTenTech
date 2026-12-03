package io.github.zzzyyylllty.chotentech.feature.gun

import io.github.zzzyyylllty.chotentech.feature.gun.item.AddonItems
import io.github.zzzyyylllty.chotentech.util.devLog
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack
import taboolib.common.platform.function.warning
import taboolib.module.nms.ItemTag
import taboolib.module.nms.ItemTagType
import taboolib.module.nms.getItemTag

/** 已安装配件及有效属性；只合并写 sertraline_data.gun.addons，不触碰 GunState 字段。 */
data class InstalledAddon(val id: String, val level: Int)

object AddonManager {
    private const val ROOT = "sertraline_data.gun"

    /**
     * 已知配件槽位（与 [ModMenu.SLOT_POSITIONS] 的 5 个固定格一一对应）。
     * 配置解析时 `addonSlots` / `addon.slot` 不在这里的一律正式告警。
     */
    val KNOWN_SLOTS: List<String> = listOf("MUZZLE", "SIGHT", "GRIP", "MAGWELL", "STOCK")

    /** [effectiveAttributes] 真正会汇总的 9 个属性键；配件 `attributes` 里其它键解析时告警并忽略。 */
    val ATTRIBUTE_KEYS: List<String> = listOf(
        "machineEfficiency", "accuracy", "bulletSpeed", "fireRate", "barrelLength",
        "range", "recoilV", "recoilH", "durability",
    )

    /** 任意枪型的通配写法（`gunType: ["*"]`），与 [GunRegistry] 的引用校验保持一致。 */
    const val ANY_GUN_TYPE = "*"

    fun readAddons(held: ItemStack): MutableMap<String, InstalledAddon> {
        val result = linkedMapOf<String, InstalledAddon>()
        try {
            val gun = held.getItemTag().getDeep(ROOT) as? ItemTag ?: return result
            val addons = gun["addons"] as? ItemTag ?: return result
            for (slot in addons.keys) {
                val entry = addons[slot] ?: continue
                val (id, level) = when (entry.type) {
                    ItemTagType.STRING -> entry.asString() to 0
                    ItemTagType.COMPOUND -> entry.asCompound().let { data ->
                        data["id"]?.asString().orEmpty() to (data["level"]?.asInt() ?: 0)
                    }
                    else -> continue
                }
                if (id.isNotBlank()) result[slot.uppercase()] = InstalledAddon(id.trim(), level.coerceIn(ADDON_LEVELS))
            }
        } catch (_: Exception) {
        }
        return result
    }

    fun writeAddons(held: ItemStack, addons: Map<String, InstalledAddon>): Boolean {
        return try {
            val tag = held.getItemTag()
            val value = ItemTag()
            for ((slot, addon) in addons) {
                value[slot.uppercase()] = ItemTag().apply {
                    this["id"] = addon.id
                    this["level"] = addon.level
                }
            }
            tag.putDeep("$ROOT.addons", value)
            tag.saveTo(held)
            true
        } catch (e: Exception) {
            devLog("[Gun] 写入配件 NBT 失败: ${e.message}")
            false
        }
    }

    /**
     * 已安装且定义仍存在的配件；定义已删除 / 改名的条目被忽略（见 [staleAddons]）。
     *
     * 传了 [gun] 时还会过滤掉**已不适配**的条目（槽位被配置删掉、`gunType` / 口径被改窄之后
     * 留在这把枪上的老配件）：否则它们会继续按 [effectiveAttributes] 加属性，等于给老枪白送永久增益。
     * 改装菜单允许把这些配件卸下（定义仍在时返还物品）。
     */
    fun installed(held: ItemStack, gun: GunData? = null): List<AddonData> =
        readAddons(held).entries.mapNotNull { (slot, entry) ->
            val addon = GunRegistry.addon(entry.id) ?: return@mapNotNull null
            if (gun != null && !compatible(gun, addon, slot)) return@mapNotNull null
            addon.atLevel(entry.level)
        }

    /**
     * 「失效配件」：NBT 里记录了，但注册表里已找不到定义（配件被删除或改名）。
     *
     * 计算属性时这些条目被忽略；改装菜单会把它们显示为失效并允许强制卸下（不返还物品），
     * 否则槽位会被永久占住（安装要求槽位为空，卸下又要先构建返还物）。
     */
    fun staleAddons(held: ItemStack): Map<String, InstalledAddon> =
        readAddons(held).filterValues { GunRegistry.addon(it.id) == null }

    /**
     * 强制卸下 [slot] 上的失效配件：只删 NBT，不返还物品，并输出正式 warning 留痕。
     *
     * 仅当该槽位确实是失效配件时生效；定义仍存在的配件必须走正常卸下流程（会返还物品）。
     */
    fun forceRemoveStale(player: Player, held: ItemStack, slot: String): Boolean {
        val key = slot.uppercase()
        val entry = readAddons(held)[key] ?: return false
        if (GunRegistry.addon(entry.id) != null) return false
        if (!uninstall(player, held, key)) return false
        // 审计留痕：不走去重，每次强制卸下都要记录
        warning(
            "[Gun] 玩家 ${player.name} 强制卸下失效配件: 枪=${GunRegistry.gunOf(held)?.id} 槽位=$key " +
                "配件=${entry.id}(等级 ${entry.level})，定义已不存在，未返还物品"
        )
        return true
    }

    /** 校验并安装；slot 是玩家背包原始槽位。先写 NBT 成功，再消耗一个物品。 */
    fun install(player: Player, held: ItemStack, addonItem: ItemStack, slot: Int): Boolean {
        val gun = GunRegistry.gunOf(held) ?: return false
        val addon = GunRegistry.addonOf(addonItem) ?: return false
        if (!compatible(gun, addon, addon.slot)) return false
        val level = AddonItems.levelOf(addonItem)
        val current = try { player.inventory.getItem(slot) } catch (_: Exception) { null } ?: return false
        if (current.amount <= 0 || GunRegistry.addonOf(current)?.id != addon.id ||
            AddonItems.levelOf(current) != level
        ) return false
        val previous = readAddons(held)
        if (previous.containsKey(addon.slot)) return false
        val updated = previous.toMutableMap().apply { this[addon.slot] = InstalledAddon(addon.id, level) }

        if (!writeAddons(held, updated)) {
            // writeAddons 可能只完成了一部分，尽力恢复旧 map；背包配件绝不扣除。
            writeAddons(held, previous)
            writeBackMainHand(player, held)
            return false
        }
        val consumed = try {
            // 写入后重新核验槽位，物品已变或 setItem 异常都进入 NBT 回滚。
            val latest = player.inventory.getItem(slot)
            if (latest == null || latest.amount <= 0 || GunRegistry.addonOf(latest)?.id != addon.id ||
                (latest !== current && latest.hashCode() != current.hashCode())
            ) {
                false
            } else {
                if (latest.amount <= 1) player.inventory.setItem(slot, null) else {
                    latest.amount--
                    player.inventory.setItem(slot, latest)
                }
                true
            }
        } catch (e: Exception) {
            devLog("[Gun] 扣除配件物品失败: ${e.message}")
            false
        }
        if (!consumed) {
            if (!writeAddons(held, previous)) devLog("[Gun] 配件安装回滚 NBT 失败")
            writeBackMainHand(player, held)
            return false
        }
        writeBackMainHand(player, held)
        return true
    }

    fun uninstall(player: Player, held: ItemStack, slot: String): Boolean {
        val previous = readAddons(held)
        val updated = previous.toMutableMap()
        if (updated.remove(slot.uppercase()) == null) return false
        if (!writeAddons(held, updated)) {
            writeAddons(held, previous)
            writeBackMainHand(player, held)
            return false
        }
        writeBackMainHand(player, held)
        return true
    }

    private fun writeBackMainHand(player: Player, held: ItemStack) {
        try {
            player.inventory.setItemInMainHand(held)
        } catch (e: Exception) {
            devLog("[Gun] 配件写回主手失败: ${e.message}")
        }
    }

    fun compatible(gun: GunData, addon: AddonData, slot: String = addon.slot): Boolean =
        gun.addonSlots.any { it.equals(slot, true) } && addon.slot.equals(slot, true) &&
            (addon.gunType.isEmpty() ||
                addon.gunType.any { it == ANY_GUN_TYPE || it.equals(gun.gunType, true) }) &&
            (addon.caliber == null || addon.caliber.equals(gun.caliber, true))

    /**
     * 「基础 + 配件」之后的属性快照。
     *
     * @param player 传了人则再叠加 [GunEnvironment] 的层级环境修正。**durability 不受环境
     *   影响**，因此无论传不传 player，[GunInstance.readEnsured] 拿到的最大耐久都一致。
     */
    fun effectiveAttributes(gun: GunData, held: ItemStack, player: Player? = null): GunAttributes {
        val base = gun.attributes
        val addons = installed(held, gun)
        fun sum(key: String): Double = addons.sumOf { it.attributes[key] ?: 0.0 }
        val attributes = GunAttributes(
            machineEfficiency = (base.machineEfficiency + sum("machineEfficiency")).coerceIn(0.0, 100.0),
            accuracy = (base.accuracy + sum("accuracy")).coerceIn(0.0, 100.0),
            bulletSpeed = (base.bulletSpeed + sum("bulletSpeed")).coerceAtLeast(1.0),
            fireRate = (base.fireRate + sum("fireRate")).coerceAtLeast(1.0),
            barrelLength = (base.barrelLength + sum("barrelLength")).coerceAtLeast(0.0),
            range = (base.range + sum("range")).coerceAtLeast(1.0),
            recoilV = (base.recoilV + sum("recoilV")).coerceAtLeast(0.0),
            recoilH = (base.recoilH + sum("recoilH")).coerceAtLeast(0.0),
            durability = (base.durability + sum("durability")).coerceAtLeast(1.0),
        )
        return if (player == null) attributes else GunEnvironment.apply(player, attributes)
    }

    fun suppressor(held: ItemStack, gun: GunData? = null): Double =
        installed(held, gun).map { it.suppressor }.filter { it > 0.0 }.minOrNull() ?: 1.0

    fun zoom(held: ItemStack, gun: GunData? = null): Double {
        val entry = readAddons(held)["SIGHT"] ?: return 1.0
        val addon = GunRegistry.addon(entry.id) ?: return 1.0
        // 瞄具同样要过适配校验：换枪后留下的「装不上的瞄具」不该继续提供视野倍率
        if (gun != null && !compatible(gun, addon, "SIGHT")) return 1.0
        return addon.zoom
    }

    fun hasThermal(held: ItemStack, gun: GunData? = null): Boolean = installed(held, gun).any { it.thermal }
}
