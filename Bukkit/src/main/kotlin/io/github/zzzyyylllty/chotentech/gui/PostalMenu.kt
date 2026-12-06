package io.github.zzzyyylllty.chotentech.gui

import io.github.zzzyyylllty.chotentech.data.PlayerData
import io.github.zzzyyylllty.chotentech.data.WarehouseConfig
import io.github.zzzyyylllty.chotentech.data.getData
import io.github.zzzyyylllty.chotentech.function.BaseManager
import io.github.zzzyyylllty.chotentech.function.postal.PostalConfig
import io.github.zzzyyylllty.chotentech.function.postal.PostalService
import io.github.zzzyyylllty.chotentech.util.ItemSerializer
import io.github.zzzyyylllty.chotentech.util.toComponent
import io.github.zzzyyylllty.chotentech.util.minimessage.mmJsonUtil
import io.github.zzzyyylllty.chotentech.util.guiItem
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack
import taboolib.library.xseries.XMaterial
import java.util.LinkedHashMap
import taboolib.module.ui.openMenu
import taboolib.module.ui.type.Chest
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.ceil

/** Read-only selection menus: actual cargo stays in its source warehouse until confirmed. */
class PostalMenu {
    private data class Entry(val icon: ItemStack, val click: () -> Unit)
    private val dateFormat = DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(ZoneId.systemDefault())

    fun open(player: Player, source: String) {
        val data = player.getData() ?: return
        show(player, data, "仓库邮递 · $source", listOf(
            Entry(guiItem(XMaterial.MINECART, "<#84D1CB>托运物品", listOf("<#A9B4C3>从 $source 仓库勾选整格物品", "<#A9B4C3>按目标阵营支付邮费"))) {
                select(player, data, source, linkedMapOf())
            },
            Entry(guiItem(XMaterial.CHEST, "<#EFDF8F>邮递仓库 / 远程签收", listOf("<#A9B4C3>查看所有基地运输与待签收物品", "<#A9B4C3>签收后转入目标基地仓库"))) { inbox(player, data, source) },
        ), back = { WarehouseMenu().open(player, source) })
    }

    private fun select(player: Player, data: PlayerData, source: String, selected: LinkedHashMap<Int, String>, page: Int = 0) {
        val contents = data.warehouseContents[source].orEmpty()
        selected.entries.removeIf { contents[it.key] != it.value }
        val entries = contents.entries.sortedBy { it.key }.filter { it.key in 1..WarehouseConfig.getMaxSlots(player, source) }.mapIndexed { index, (slot, serialized) ->
            val icon = ItemSerializer.deserializeAny(serialized)?.clone()
                ?: guiItem(XMaterial.BARRIER, "<#E08A98>无法读取的物品")
            val meta = icon.itemMeta
            if (meta != null) {
                val lore = meta.lore().orEmpty().toMutableList()
                val prefix = if (selected.containsKey(slot)) "§a已选择 · 点击取消（第 $slot 格）" else "§e点击选择整格（第 $slot 格）"
                meta.lore(lore.apply { add(net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer.legacySection().deserialize(prefix)) })
                icon.itemMeta = meta
            }
            Entry(icon) {
                if (selected.containsKey(slot)) selected.remove(slot) else selected[slot] = serialized
                select(player, data, source, selected, index / 45)
            }
        }
        show(player, data, "托运 · 已选 ${selected.size} 格", entries, page,
            back = { open(player, source) },
            action = Entry(guiItem(XMaterial.ARROW, "<#8FD4A6>选择目的地", listOf("<#A9B4C3>已选 ${selected.size} 格，按每格内物品数量收费"))) {
                if (selected.isEmpty()) player.sendMessage("§c请先选择物品。") else destinations(player, data, source, selected)
            })
    }

    private fun destinations(player: Player, data: PlayerData, source: String, selected: LinkedHashMap<Int, String>) {
        val entries = BaseManager.baseMap.values.filter { it.enable && it.idef != source && PostalConfig.currency(it.faction) != null }.map { base ->
            val used = PostalService.reservedSlots(data, base.idef)
            Entry(guiItem(XMaterial.ENDER_CHEST, "<#84D1CB>${base.name}", listOf(
                "<#A9B4C3>基地 ${base.idef} · 阵营 ${base.faction}",
                "<#A9B4C3>邮递容量 $used / ${PostalConfig.capacity(player, base.idef)}（含在途）",
                "<#EFDF8F>点击查看报价",
            ))) { confirm(player, data, source, base.idef, selected) }
        }
        show(player, data, "选择邮递目的地", entries, back = { select(player, data, source, selected) })
    }

    private fun confirm(player: Player, data: PlayerData, source: String, target: String, selected: LinkedHashMap<Int, String>) {
        attempt(player) {
            val items = selected.values.map { ItemSerializer.deserializeAny(it) ?: error("物品数据无法读取。") }
            val quote = PostalService.quote(player, source, target, items)
            show(player, data, "确认托运 · $target", listOf(
                Entry(guiItem(XMaterial.EMERALD, "<#8FD4A6>确认付款并托运", listOf(
                    "<#A9B4C3>路线 $source → $target · ${quote.slots} 格",
                    "<#EFDF8F>邮费 ${quote.fee} ${PostalService.currencyName(quote.currency)}",
                    "<#A9B4C3>送达约 ${ceil(quote.delayMillis / 60000.0).toLong()} 分钟",
                    "<#A9B4C3>签收时另按配置收取超时费",
                    "<#E08A98>确认后立即扣费，运输期间无法取回",
                ))) {
                    attempt(player) {
                        player.sendMessage("§a${PostalService.send(player, data, source, target, selected, quote)}")
                        inbox(player, data, source)
                    }
                },
            ), back = { destinations(player, data, source, selected) })
        }
    }

    fun inbox(player: Player, data: PlayerData, source: String, page: Int = 0) {
        val now = System.currentTimeMillis()
        val entries = data.postalShipments.values.sortedBy { it.arrivalAt }.map { shipment ->
            val arrived = now >= shipment.arrivalAt
            val surcharge = runCatching { PostalConfig.overdue(shipment, now).toString() }.getOrDefault("配置错误")
            val targetUsed = PostalService.reservedSlots(data, shipment.targetBase)
            Entry(guiItem(if (arrived) XMaterial.CHEST else XMaterial.CLOCK,
                if (arrived) "<#8FD4A6>待签收 · ${shipment.targetBase}" else "<#EFDF8F>运输中 · ${shipment.targetBase}", listOf(
                    "<#A9B4C3>${shipment.sourceBase} → ${shipment.targetBase} · ${shipment.items.size} 格",
                    "<#A9B4C3>送达 ${dateFormat.format(Instant.ofEpochMilli(shipment.arrivalAt))}",
                    "<#A9B4C3>原邮费 ${shipment.fee} ${PostalService.currencyName(shipment.currency)}",
                    "<#A9B4C3>当前超时费 $surcharge ${PostalService.currencyName(shipment.currency)}",
                    "<#A9B4C3>邮递容量 $targetUsed / ${PostalConfig.capacity(player, shipment.targetBase)}",
                    "<#EFDF8F>点击查看物品${if (arrived) "并签收" else ""}",
                ))) { shipmentDetail(player, data, source, shipment.id) }
        }
        show(player, data, "邮递仓库 · 远程签收", entries, page, back = { open(player, source) },
            action = Entry(guiItem(XMaterial.CLOCK, "<#84D1CB>刷新到达状态与费用")) { inbox(player, data, source, page) })
    }

    private fun shipmentDetail(player: Player, data: PlayerData, source: String, id: String) {
        val shipment = data.postalShipments[id] ?: return inbox(player, data, source)
        val entries = shipment.items.map { item -> Entry(ItemSerializer.deserializeAny(item)?.clone()
            ?: guiItem(XMaterial.BARRIER, "<#E08A98>无法读取的物品")) {} }
        val surcharge = runCatching { PostalConfig.overdue(shipment, System.currentTimeMillis()).toString() }.getOrDefault("配置错误")
        show(player, data, "托运详情 · ${shipment.targetBase}", entries,
            back = { inbox(player, data, source) },
            action = Entry(guiItem(XMaterial.EMERALD, "<#8FD4A6>远程整单签收", listOf(
                "<#A9B4C3>转入 ${shipment.targetBase} 基地仓库",
                "<#A9B4C3>需 ${shipment.items.size} 个空格；超时费 $surcharge ${PostalService.currencyName(shipment.currency)}",
                "<#A9B4C3>费用按点击签收时的实际时间结算",
            ))) {
                attempt(player) {
                    player.sendMessage("§a${PostalService.claim(player, data, id)}")
                    inbox(player, data, source)
                }
            })
    }

    private fun show(player: Player, data: PlayerData, title: String, entries: List<Entry>, page: Int = 0, back: () -> Unit, action: Entry? = null) {
        if (player.getData() !== data) { player.closeInventory(); return }
        val last = ((entries.size - 1).coerceAtLeast(0) / 45)
        val current = page.coerceIn(0, last)
        player.openMenu<Chest>(mmJsonUtil.serialize("<#F2F5FA><#84D1CB><font:minecraft:fusionpixel10>$title · ${current + 1}/${last + 1}".toComponent())) {
            rows(6)
            handLocked(true)
            val actions = mutableMapOf<Int, () -> Unit>()
            entries.drop(current * 45).take(45).forEachIndexed { index, entry -> set(index, entry.icon); actions[index] = entry.click }
            set(45, guiItem(XMaterial.ARROW, "<#84D1CB>返回")); actions[45] = back
            if (current > 0) { set(48, guiItem(XMaterial.ARROW, "<#84D1CB>上一页")); actions[48] = { show(player, data, title, entries, current - 1, back, action) } }
            action?.let { set(49, it.icon); actions[49] = it.click }
            if (current < last) { set(50, guiItem(XMaterial.ARROW, "<#84D1CB>下一页")); actions[50] = { show(player, data, title, entries, current + 1, back, action) } }
            onClick(lock = true) { event ->
                event.isCancelled = true
                if (player.getData() !== data) { player.closeInventory(); return@onClick }
                if (event.clickType == taboolib.module.ui.ClickType.CLICK && event.clickEvent().isLeftClick && !event.clickEvent().isShiftClick) {
                    actions[event.rawSlot]?.invoke()
                }
            }
        }
    }

    private fun attempt(player: Player, block: () -> Unit) {
        try { block() } catch (e: Exception) { player.sendMessage("§c${e.message ?: "邮递操作失败。"}") }
    }
}
