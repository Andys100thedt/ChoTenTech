package io.github.zzzyyylllty.chotentech.listener

import io.github.zzzyyylllty.chotentech.data.getConsumableConfig
import io.github.zzzyyylllty.chotentech.function.MedkitAnimation
import io.github.zzzyyylllty.chotentech.function.surgery.SurgeryManager
import io.papermc.paper.datacomponent.DataComponentTypes
import org.bukkit.Material
import io.github.zzzyyylllty.chotentech.function.bleedout.BleedoutManager
import io.github.zzzyyylllty.chotentech.util.toComponent
import io.github.zzzyyylllty.sertraline.Sertraline
import io.github.zzzyyylllty.sertraline.item.rebuildDisplay
import kotlin.math.floor
import io.github.zzzyyylllty.chotentech.function.TabletModel
import org.bukkit.GameMode
import org.bukkit.event.block.Action
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.event.player.PlayerItemHeldEvent
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack
import taboolib.common.platform.event.EventPriority
import org.bukkit.inventory.EquipmentSlot
import taboolib.common.platform.event.SubscribeEvent
import taboolib.module.nms.getItemTag

private fun alignTabletModel(player: Player, slot: Int, item: ItemStack): ItemStack {
    val key = item.getData(DataComponentTypes.ITEM_MODEL) ?: return item
    if (key.namespace() != "kangelitem" && key.namespace() != "kangelweapon") return item
    if (!key.value().contains("pills") && !key.value().contains("zaped") && !key.value().contains("akacandy_medkit") &&
        !key.value().startsWith("medicinal/") && !item.hasData(DataComponentTypes.CUSTOM_MODEL_DATA)) return item
    val id = Sertraline.api().getId(item) ?: return item
    if (id != "akacandy_medkit" && !usesMedicalUseAnimation(id)) return item
    val aligned = item.clone()
    if (!TabletModel.normalizeUse(id, aligned)) return item
    player.inventory.setItem(slot, aligned)
    return aligned
}

@SubscribeEvent(priority = EventPriority.MONITOR, ignoreCancelled = true)
fun onTabletSelected(event: PlayerItemHeldEvent) {
    event.player.inventory.getItem(event.newSlot)?.let {
        alignTabletModel(event.player, event.newSlot, it)
    }
}

@SubscribeEvent(priority = EventPriority.MONITOR)
fun onTabletJoin(event: PlayerJoinEvent) {
    val player = event.player
    alignTabletModel(player, player.inventory.heldItemSlot, player.inventory.itemInMainHand)
}

@SubscribeEvent
fun onInstantConsumableInteract(event: PlayerInteractEvent) {
    val hand = event.hand ?: return
    if (event.action != Action.RIGHT_CLICK_AIR && event.action != Action.RIGHT_CLICK_BLOCK) return

    val player = event.player
    if (player.gameMode == GameMode.SPECTATOR) return

    val item = event.item ?: return
    if (item.type.isAir) return

    val sertralineId = Sertraline.api().getId(item) ?: return
    val consumable = getConsumableConfig(sertralineId) ?: return
    if (usesMedicalUseAnimation(sertralineId)) {
        event.isCancelled = true
        if (hand != EquipmentSlot.HAND || !isNewMedicalRightClick(player)) return
        if (MedkitAnimation.isPlayingConsumable(player)) {
            MedkitAnimation.cancelByRightClick(player)
            return
        }
        if (SurgeryManager.isInSurgeryOrPost(player.uniqueId)) return
        if (BleedoutManager.isDowned(player.uniqueId)) {
            player.sendActionBar("<#E08A98>倒地状态无法使用医疗物品".toComponent())
            return
        }
        val slot = player.inventory.heldItemSlot
        if (player.inventory.itemInMainHand != item) return
        if (player.gameMode == GameMode.CREATIVE) {
            player.sendActionBar("<#EFCF81>创造模式仅预览动画，不扣耐久、不结算药效".toComponent())
        }
        val aligned = alignTabletModel(player, slot, item)
        val held = if (aligned.type != Material.PAPER) {
            aligned.withType(Material.PAPER).apply {
                resetData(DataComponentTypes.FOOD)
                resetData(DataComponentTypes.CONSUMABLE)
                resetData(DataComponentTypes.USE_REMAINDER)
                player.inventory.setItem(slot, this)
            }
        } else aligned
        MedkitAnimation.playConsumable(player, sertralineId, held, discard = {
            if (player.gameMode != GameMode.CREATIVE) {
                val replacement = applyDurability(player.inventory.itemInMainHand, player, sertralineId)
                player.inventory.setItem(slot, replacement)
            }
        }) {
            if (player.gameMode == GameMode.CREATIVE || BleedoutManager.isDowned(player.uniqueId) ||
                SurgeryManager.isInSurgeryOrPost(player.uniqueId)) return@playConsumable
            val replacement = applyConfiguredMedicalUse(player, player.inventory.itemInMainHand, sertralineId)
            if (replacement == null) {
                player.sendActionBar("<#E08A98>本次未能施治，已保留耐久".toComponent())
            } else player.inventory.setItem(slot, replacement)
        }
        return
    }
    if (hand != EquipmentSlot.HAND || !consumable.instant || player.gameMode == GameMode.CREATIVE) return

    event.isCancelled = true

    // 倒地状态禁止使用医疗物品
    if (consumable.medical && BleedoutManager.isDowned(player.uniqueId)) {
        player.sendActionBar("<#E08A98>倒地状态无法使用医疗物品".toComponent())
        return
    }

    val itemInMainHand = player.inventory.itemInMainHand
    if (itemInMainHand != item) return
    consumable.apply(player)

    val invTag = itemInMainHand.getItemTag() ?: return
    val invData = invTag["sertraline_data"]?.asCompound()
    if (invData?.get("durability") != null) {
        val dur = invData["durability"]?.asInt() ?: 1
        val newDur = dur - 1.0

        if (newDur > 0) {
            if (itemInMainHand.amount > 1) {
                val used = itemInMainHand.clone()
                used.amount = 1
                val usedTag = used.getItemTag() ?: return
                usedTag.putDeep("sertraline_data.durability", floor(newDur))
                usedTag.saveTo(used)
                used.rebuildDisplay(player)
                player.inventory.addItem(used).values.forEach {
                    player.world.dropItem(player.location, it)
                }
                itemInMainHand.amount--
            } else {
                invTag.putDeep("sertraline_data.durability", floor(newDur))
                invTag.saveTo(itemInMainHand)
                itemInMainHand.rebuildDisplay(player)
            }
        } else {
            itemInMainHand.amount--
        }
    } else {
        itemInMainHand.amount--
    }
    MedkitAnimation.playConsumable(player, sertralineId)
}
