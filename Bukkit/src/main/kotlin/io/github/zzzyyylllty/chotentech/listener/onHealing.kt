package io.github.zzzyyylllty.chotentech.listener

import io.github.zzzyyylllty.chotentech.data.getHealConfigFromYaml
import io.github.zzzyyylllty.chotentech.data.getConsumableConfig
import io.github.zzzyyylllty.chotentech.data.getSurgeryConfig
import io.github.zzzyyylllty.chotentech.function.bleedout.BleedoutManager
import io.github.zzzyyylllty.chotentech.function.MedkitAnimation
import io.github.zzzyyylllty.chotentech.function.HealingManager
import io.github.zzzyyylllty.chotentech.function.PostReason
import io.github.zzzyyylllty.chotentech.function.MedicinalVariant
import io.github.zzzyyylllty.chotentech.function.surgery.SurgeryManager
import io.github.zzzyyylllty.chotentech.util.toComponent
import io.github.zzzyyylllty.sertraline.Sertraline
import org.bukkit.Bukkit
import org.bukkit.entity.Player
import org.bukkit.event.block.Action
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.event.player.PlayerItemHeldEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.event.player.PlayerToggleSprintEvent
import org.bukkit.inventory.EquipmentSlot
import taboolib.common.platform.event.EventPriority
import taboolib.common.platform.event.SubscribeEvent
import taboolib.module.nms.getItemTag
import java.util.UUID

// Vanilla repeats right-click interactions every four ticks while the button is held.
private val lastMedicalRightClick = mutableMapOf<UUID, Int>()

internal fun isNewMedicalRightClick(player: Player): Boolean {
    val now = Bukkit.getCurrentTick()
    val last = lastMedicalRightClick.put(player.uniqueId, now)
    return last == null || now - last > 5
}

@SubscribeEvent
fun clearMedicalRightClick(event: PlayerQuitEvent) {
    lastMedicalRightClick.remove(event.player.uniqueId)
    MedkitAnimation.stopConsumable(event.player)
}

@SubscribeEvent
fun onUseMedicalItem(event: PlayerInteractEvent) {
    if (event.action != Action.RIGHT_CLICK_AIR && event.action != Action.RIGHT_CLICK_BLOCK) return
    if (event.hand != EquipmentSlot.HAND) return

    val player = event.player

    val item = event.item ?: return
    val sertralineId = Sertraline.api().getId(item) ?: return
    val tag = item.getItemTag() ?: return
    val sData = tag["sertraline_data"]?.asCompound() ?: return

    // 手术刀走独立流程：能够恢复损毁部位，且 per 阶段不可取消/移动/跳跃。
    val surgery = getSurgeryConfig(sertralineId)
    if (surgery != null) {
        event.isCancelled = true
        if (BleedoutManager.isDowned(player.uniqueId)) {
            player.sendActionBar("<#E08A98>倒地状态无法进行手术".toComponent())
            return
        }
        SurgeryManager.open(player, surgery, item)
        return
    }

    if (getConsumableConfig(sertralineId) != null) return

    val durability = sData["durability"]?.let {
        it.asDouble() ?: it.asString()?.toDoubleOrNull()
    } ?: return
    val maxDurability = sData["maxdurability"]?.let {
        it.asDouble() ?: it.asString()?.toDoubleOrNull()
    } ?: durability
    val config = getHealConfigFromYaml(sertralineId, durability, maxDurability) ?: run {
        if (MedicinalVariant.find(sertralineId)?.family == "kit") {
            player.sendActionBar("<#E08A98>该医疗包缺少 medkit.yml 配置：<#EFDF8F>$sertralineId".toComponent())
        }
        return
    }

    event.isCancelled = true

    // 倒地状态禁止使用医疗物品
    if (BleedoutManager.isDowned(player.uniqueId)) {
        player.sendActionBar("<#E08A98>倒地状态无法使用医疗物品".toComponent())
        return
    }

    if (!isNewMedicalRightClick(player)) return
    if (HealingManager.isHealing(player.uniqueId)) {
        HealingManager.cancel(player, PostReason.CANCELLED)
        return
    }
    HealingManager.enter(player, config, item)
}

@SubscribeEvent(priority = EventPriority.HIGHEST, ignoreCancelled = true)
fun onHealingSprint(event: PlayerToggleSprintEvent) {
    if (event.isSprinting && HealingManager.isInHealingOrPost(event.player.uniqueId)) {
        event.isCancelled = true
    }
}

private fun medicalSlot(uuid: UUID): Int? =
    HealingManager.getState(uuid)?.slot ?: SurgeryManager.getState(uuid)?.slot ?: MedkitAnimation.lockedConsumableSlot(uuid)

@SubscribeEvent(priority = EventPriority.LOWEST)
fun onHealingSwitchItem(event: PlayerItemHeldEvent) {
    val player = event.player
    if (HealingManager.isInHealingOrPost(player.uniqueId) || MedkitAnimation.lockedConsumableSlot(player.uniqueId) != null) {
        event.isCancelled = true
        return
    }
    if (!SurgeryManager.isInSurgeryOrPost(player.uniqueId)) return
    event.isCancelled = true
    player.sendActionBar("<#E08A98>手术中，无法切换物品".toComponent())
}

@SubscribeEvent(priority = EventPriority.LOWEST)
fun onHealingSwap(event: org.bukkit.event.player.PlayerSwapHandItemsEvent) {
    if (medicalSlot(event.player.uniqueId) != null) event.isCancelled = true
}

@SubscribeEvent(priority = EventPriority.LOWEST)
fun onHealingDrop(event: org.bukkit.event.player.PlayerDropItemEvent) {
    val player = event.player
    if (MedkitAnimation.lockedConsumableSlot(player.uniqueId) != null || SurgeryManager.isInSurgeryOrPost(player.uniqueId)) {
        event.isCancelled = true
        return
    }
    val state = HealingManager.getState(player.uniqueId) ?: return
    if (event.itemDrop.itemStack.isSimilar(state.item) || event.itemDrop.itemStack.isSimilar(player.inventory.itemInOffHand))
        event.isCancelled = true
}

@SubscribeEvent(priority = EventPriority.LOWEST)
fun onHealingInventory(event: org.bukkit.event.inventory.InventoryClickEvent) {
    val slot = medicalSlot(event.whoClicked.uniqueId) ?: return
    if ((event.clickedInventory is org.bukkit.inventory.PlayerInventory && (event.slot == slot || event.slot == 40)) ||
        event.hotbarButton == slot || event.click == org.bukkit.event.inventory.ClickType.SWAP_OFFHAND ||
        event.action == org.bukkit.event.inventory.InventoryAction.COLLECT_TO_CURSOR ||
        (event.isShiftClick && event.clickedInventory !is org.bukkit.inventory.PlayerInventory)) {
        event.isCancelled = true
    }
}

@SubscribeEvent(priority = EventPriority.LOWEST)
fun onHealingDrag(event: org.bukkit.event.inventory.InventoryDragEvent) {
    val slot = medicalSlot(event.whoClicked.uniqueId) ?: return
    if (event.rawSlots.any { raw ->
        event.view.getInventory(raw) is org.bukkit.inventory.PlayerInventory &&
            event.view.convertSlot(raw).let { it == slot || it == 40 }
    }) event.isCancelled = true
}
