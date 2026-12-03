package io.github.zzzyyylllty.chotentech.feature.gun

import io.github.zzzyyylllty.chotentech.feature.gun.item.AddonItems
import io.github.zzzyyylllty.chotentech.util.minimessage.mmPlainUtil
import io.github.zzzyyylllty.chotentech.util.minimessage.mmUtil
import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.ItemStack

/** P4 武器改装：点击槽位装入背包首个匹配配件，或卸下当前配件。 */
object ModMenu {

    /** PlayerInventory 里副手的槽位下标。 */
    private const val OFFHAND_SLOT = 40
    const val SIZE = 27
    const val SLOT_PREVIEW = 0
    const val SLOT_ATTRIBUTES = 23
    const val SLOT_BACK = 26
    /**
     * 槽位 → 菜单格子。菜单布局固定为 5 个槽位，槽位集合以 [AddonManager.KNOWN_SLOTS] 为准；
     * 配置里写了未知槽位（`addonSlots` / `addon.slot`）会在解析时正式告警，而不是静默消失。
     */
    val SLOT_POSITIONS: Map<String, Int> = AddonManager.KNOWN_SLOTS.zip(listOf(10, 11, 12, 14, 15)).toMap()

    class Holder : CTGunMenuHolder {
        private var backing: Inventory? = null
        fun attach(inventory: Inventory) { backing = inventory }
        override fun getInventory(): Inventory = backing
            ?: throw IllegalStateException("ModMenuHolder 尚未绑定背包")
    }

    fun open(player: Player) {
        val gun = GunRegistry.gunOf(player.inventory.itemInMainHand) ?: run {
            menuActionBar(player, "<#E08A98>主手不是枪械，无法改装")
            return
        }
        val holder = Holder()
        val inventory = Bukkit.createInventory(holder, SIZE, mmUtil.deserialize("<gold>武器改装 - ${gun.id}</gold>"))
        holder.attach(inventory)
        render(player, inventory)
        player.openInventory(inventory)
        GunMenuListener.onMenuOpened(player, inventory)
    }

    fun render(player: Player, inventory: Inventory) {
        val filler = menuItem(Material.GRAY_STAINED_GLASS_PANE, "<#2A3038> </#2A3038>")
        for (i in 0 until SIZE) inventory.setItem(i, filler)
        val held = player.inventory.itemInMainHand
        val gun = GunRegistry.gunOf(held) ?: run { player.closeInventory(); return }
        val installed = AddonManager.readAddons(held)
        inventory.setItem(SLOT_PREVIEW, preview(player, held, gun, installed))

        for ((slot, position) in SLOT_POSITIONS) {
            val entry = installed[slot]
            val addon = GunRegistry.addon(entry?.id)
            inventory.setItem(position, when {
                // 槽位已不被这把枪支持、但 NBT 里还留着配件：
                // 必须显示成「可卸载」，否则这个配件永远卸不下来，还继续按旧配置加属性
                gun.addonSlots.none { it.equals(slot, true) } && entry != null -> menuItem(
                    Material.BARRIER, "<#E08A98>$slot · 槽位不再支持</#E08A98>",
                    listOf(
                        "<#A9B4C3>这把枪已不支持该配件槽",
                        "<#6E7A8C>属性计算已忽略该配件",
                        if (addon != null) "<#DFBD7C>点击卸下（返还背包）" else "<#DFBD7C>点击卸下（定义已不存在，不返还物品）",
                    ),
                )
                gun.addonSlots.none { it.equals(slot, true) } -> menuItem(
                    Material.BARRIER, "<#6E7A8C>$slot</#6E7A8C>", listOf("<#E08A98>此枪不支持"),
                )
                addon != null && entry != null -> addonIcon(player, addon, entry.level)
                // 配件定义已删除 / 改名：显示失效并允许强制卸下，避免槽位永久卡死
                entry != null -> menuItem(
                    Material.BARRIER, "<#E08A98>$slot · 失效配件</#E08A98>",
                    listOf(
                        "<#A9B4C3>配件 <#EFDF8F>${entry.id}<#A9B4C3> 的定义已不存在",
                        "<#6E7A8C>属性计算已忽略该配件",
                        "<#DFBD7C>点击强制卸下（不返还物品）",
                    ),
                )
                else -> menuItem(
                    icon(slot), "<#F2F5FA>$slot</#F2F5FA>",
                    listOf("<#A9B4C3>点击从背包装入第一个匹配配件"),
                )
            })
        }
        inventory.setItem(SLOT_ATTRIBUTES, attributesItem(gun, held))
        inventory.setItem(SLOT_BACK, menuItem(Material.ARROW, "<#EFDF8F>返回枪械菜单</#EFDF8F>"))
    }

    fun handleClick(player: Player, slot: Int) {
        if (slot == SLOT_BACK) {
            closeThen(player) { GunMenu.open(player) }
            return
        }
        val addonSlot = SLOT_POSITIONS.entries.firstOrNull { it.value == slot }?.key ?: return
        val held = player.inventory.itemInMainHand
        val gun = GunRegistry.gunOf(held) ?: run { player.closeInventory(); return }
        // 槽位已不被支持：空槽直接拒绝；还装着东西则允许卸下（定义仍在时返还物品），
        // 否则改过 addonSlots 的老枪会永久带着这份增益，且配件再也拿不回来。
        if (gun.addonSlots.none { it.equals(addonSlot, true) }) {
            val stale = AddonManager.readAddons(held)[addonSlot]
            if (stale == null) {
                menuActionBar(player, "<#E08A98>此枪不支持该配件槽")
                return
            }
            // 配件定义还在（只是这把枪的 addonSlots 被改掉了）：配件本身是合法物品，必须返还，
            // 以前一律「不返还」等于改一次枪械配置就吞掉玩家身上所有该槽位的配件。
            // 返还物在卸下之前构建；构建失败时中止，不动 NBT。
            val definition = GunRegistry.addon(stale.id)
            val returnItem = if (definition == null) null else try {
                AddonItems.build(definition.id, player, stale.level)
            } catch (_: Exception) {
                null
            }
            if (definition != null && returnItem == null) {
                menuActionBar(player, "<#E08A98>返还配件构建失败，已中止卸下")
                return
            }
            if (!AddonManager.uninstall(player, held, addonSlot)) {
                menuActionBar(player, "<#E08A98>卸下失败，请联系管理员")
                return
            }
            if (returnItem != null) {
                if (!giveBack(player, returnItem)) {
                    // 交付异常：恢复旧配件，避免物品凭空消失
                    if (AddonManager.writeAddons(held, AddonManager.readAddons(held).apply { this[addonSlot] = stale })) {
                        try { player.inventory.setItemInMainHand(held) } catch (_: Exception) { }
                    }
                    menuActionBar(player, "<#E08A98>配件返还失败，已恢复原状")
                    rerender(player)
                    return
                }
                menuActionBar(player, "<#DFBD7C>已卸下不再支持的配件 ${stale.id}，已返还背包")
            } else {
                menuActionBar(player, "<#DFBD7C>已卸下不再支持的配件 ${stale.id}（定义已不存在，未返还物品）")
            }
            GunHud.update(player)
            rerender(player)
            return
        }
        val installed = AddonManager.readAddons(held)
        val oldEntry = installed[addonSlot]
        val success = if (oldEntry != null) {
            val old = GunRegistry.addon(oldEntry.id)
            if (old == null) {
                // 定义已不存在，无法构建返还物：只清 NBT（forceRemoveStale 内部记正式 warning）
                if (AddonManager.forceRemoveStale(player, held, addonSlot)) {
                    menuActionBar(player, "<#DFBD7C>已强制卸下失效配件 ${oldEntry.id}（定义已不存在，未返还物品）")
                    GunHud.update(player)
                } else {
                    menuActionBar(player, "<#E08A98>失效配件卸下失败，请联系管理员")
                }
                rerender(player)
                return
            }
            // 先用旧 ID 构建返还物；任何构建失败都发生在 NBT 卸下之前。
            val returnItem = try {
                AddonItems.build(old.id, player, oldEntry.level)
            } catch (_: Exception) {
                null
            }
            if (returnItem == null) {
                menuActionBar(player, "<#E08A98>返还配件构建失败，已中止卸下")
                return
            }
            val removed = AddonManager.uninstall(player, held, addonSlot)
            if (removed && !giveBack(player, returnItem)) {
                // 已在 uninstall 成功后才交付；交付异常则恢复完整旧配件 map。
                if (!AddonManager.writeAddons(held, installed)) {
                    menuActionBar(player, "<#E08A98>配件返还及 NBT 回滚失败，请联系管理员")
                    render(player, player.openInventory.topInventory)
                    return
                }
                try { player.inventory.setItemInMainHand(held) } catch (_: Exception) { }
                false
            } else removed
        } else {
            val candidate = findCandidate(player, gun, addonSlot)
            if (candidate == null) {
                menuActionBar(player, "<#E08A98>背包里没有匹配该槽位、枪型和口径的配件")
                false
            } else AddonManager.install(player, held, candidate.second, candidate.first)
        }
        if (!success) {
            menuActionBar(player, "<#E08A98>改装失败，配件未消耗")
            rerender(player)
            return
        }
        // 改装会改变模型/瞄具状态；ADS 中直接退出，热成像也随之立即清理。
        if (GunAim.isAds(player)) {
            GunAim.setAds(player, false)
            menuActionBar(player, "<#DFBD7C>配件已变更，已退出瞄准以重算瞄具效果")
        } else {
            GunModel.applyModel(player, GunModel.State.GENERAL)
            menuActionBar(player, "<#8FD4A6>配件已变更")
        }
        GunHud.update(player)
        rerender(player)
    }

    /**
     * 重渲染：只认「当前顶层界面确实是本菜单」的情况。
     *
     * 旧写法是 `render(player, player.openInventory.topInventory)` —— 玩家在点击包里先按了
     * ESC、或被别的插件顶掉界面时，`topInventory` 变成玩家的合成视图（size 5），
     * 而 `render` 会无脑写 27 格：既可能越界抛异常，也会把灰色玻璃板写进玩家自己的合成格。
     */
    private fun rerender(player: Player) {
        val top = try {
            player.openInventory.topInventory
        } catch (_: Exception) {
            null
        }
        if (top == null || top.holder !is Holder || top.size != SIZE) {
            player.closeInventory()
            return
        }
        render(player, top)
    }

    private fun findCandidate(player: Player, gun: GunData, slot: String): Pair<Int, ItemStack>? {
        // 36 格背包 + 副手（旧版就能用副手里的配件）；护甲栏不扫，会把身上穿戴的东西当配件吃掉
        for (index in GunInventorySlots.storageSlots(player.inventory.size) + OFFHAND_SLOT) {
            val item = try { player.inventory.getItem(index) } catch (_: Exception) { null } ?: continue
            if (item.type.isAir) continue
            val addon = GunRegistry.addonOf(item) ?: continue
            if (AddonManager.compatible(gun, addon, slot)) return index to item
        }
        return null
    }

    private fun giveBack(player: Player, item: ItemStack): Boolean = try {
        val left = player.inventory.addItem(item)
        left.values.forEach { player.world.dropItemNaturally(player.location, it) }
        true
    } catch (_: Exception) {
        false
    }

    private fun preview(player: Player, held: ItemStack, gun: GunData, addons: Map<String, InstalledAddon>): ItemStack {
        val result = held.clone().apply { amount = 1 }
        val meta = result.itemMeta ?: return result
        val old = meta.lore() ?: emptyList()
        val lines = mutableListOf("<#6E7A8C>─────────────────────", "<#A9B4C3>口径 <#EFDF8F>${gun.caliber}")
        if (addons.isEmpty()) lines += "<#A9B4C3>已装配件 <#6E7A8C>无" else {
            for ((slot, addon) in addons) lines += "<#A9B4C3>$slot <#EFDF8F>${addonName(player, addon)}"
        }
        lines += "<#6E7A8C>─────────────────────"
        meta.lore(old + lines.map(mmUtil::deserialize))
        result.itemMeta = meta
        return result
    }

    private fun addonIcon(player: Player, addon: AddonData, level: Int): ItemStack {
        val item = try { AddonItems.build(addon.id, player, level) } catch (_: Exception) { null }
            ?: ItemStack(Material.PAPER)
        item.amount = 1
        val meta = item.itemMeta ?: return item
        val lore = (meta.lore() ?: emptyList()).toMutableList()
        lore += mmUtil.deserialize("<#6E7A8C>槽位 ${addon.slot}")
        if (addon.zoom != 1.0) lore += mmUtil.deserialize("<#A9B4C3>瞄具倍率 <#EFDF8F>${GunText.num(addon.zoom)}x")
        if (addon.suppressor > 0.0) lore += mmUtil.deserialize("<#A9B4C3>音量倍率 <#EFDF8F>${GunText.num(addon.suppressor)}")
        if (addon.thermal) lore += mmUtil.deserialize("<#8FD4A6>热成像")
        lore += mmUtil.deserialize("<#DFBD7C>点击卸下")
        meta.lore(lore)
        item.itemMeta = meta
        return item
    }

    private fun attributesItem(gun: GunData, held: ItemStack): ItemStack {
        val base = gun.attributes
        val effective = AddonManager.effectiveAttributes(gun, held)
        val total = mapOf(
            "machineEfficiency" to effective.machineEfficiency - base.machineEfficiency,
            "accuracy" to effective.accuracy - base.accuracy,
            "bulletSpeed" to effective.bulletSpeed - base.bulletSpeed,
            "fireRate" to effective.fireRate - base.fireRate,
            "barrelLength" to effective.barrelLength - base.barrelLength,
            "range" to effective.range - base.range,
            "recoilV" to effective.recoilV - base.recoilV,
            "recoilH" to effective.recoilH - base.recoilH,
            "durability" to effective.durability - base.durability,
        )
        val lines = mutableListOf("<#A9B4C3>口径 <#EFDF8F>${gun.caliber}", "<#6E7A8C>当前配件实际差值（已钳制）")
        for (key in AddonManager.ATTRIBUTE_KEYS) lines += coloredDelta(key, total[key] ?: 0.0)
        val stale = AddonManager.staleAddons(held)
        if (stale.isNotEmpty()) {
            lines += "<#E08A98>失效配件已忽略: <#EFDF8F>" + stale.entries.joinToString(", ") { "${it.key}=${it.value.id}" }
        }
        return menuItem(Material.PAPER, "<gold>属性加成</gold>", lines)
    }

    private fun coloredDelta(key: String, value: Double): String = when {
        value > 0.0 -> "<#A9B4C3>$key <green>+${GunText.num(value)}</green>"
        value < 0.0 -> "<#A9B4C3>$key <red>${GunText.num(value)}</red>"
        else -> "<#6E7A8C>$key ±0"
    }

    private fun addonName(player: Player, addon: InstalledAddon): String = try {
        val component = AddonItems.build(addon.id, player, addon.level)?.itemMeta?.displayName()
        component?.let(mmPlainUtil::serialize)?.trim()?.ifEmpty { addon.id } ?: addon.id
    } catch (_: Exception) { addon.id }

    private fun icon(slot: String): Material = when (slot) {
        "MUZZLE" -> Material.BLAST_FURNACE
        "SIGHT" -> Material.SPYGLASS
        "GRIP" -> Material.STICK
        "MAGWELL" -> Material.HOPPER
        else -> Material.BRICK
    }
}
