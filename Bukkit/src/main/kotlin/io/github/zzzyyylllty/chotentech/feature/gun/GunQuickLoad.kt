package io.github.zzzyyylllty.chotentech.feature.gun

import io.github.zzzyyylllty.chotentech.player.sendComponent
import org.bukkit.command.CommandSender
import org.bukkit.entity.Player

/** 管理员快速装填：直接设置弹匣内容，不消耗背包物品。 */
object GunQuickLoad {

    fun load(sender: CommandSender, magazineId: String?, ammoId: String, count: Int?) {
        val player = sender as? Player
        if (player == null) {
            sender.sendComponent("<#E08A98>该指令只能由玩家执行（需要手持枪械或弹匣）")
            return
        }
        val held = player.inventory.itemInMainHand
        val gun = GunRegistry.gunOf(held)
        val mag = if (magazineId != null) GunRegistry.mag(magazineId) else GunRegistry.magOf(held)
        val error = when {
            magazineId != null && gun == null -> "主手不是枪械"
            magazineId == null && mag == null -> "主手不是弹匣"
            mag == null -> "没有这个弹匣 ID：$magazineId"
            held.amount != 1 -> "请只手持一件枪械或弹匣，不能装填堆叠物品"
            else -> null
        }
        if (error != null) {
            sender.sendComponent("<#E08A98>$error")
            return
        }
        checkNotNull(mag)
        val ammo = GunRegistry.ammo(ammoId)
        if (ammo == null) {
            sender.sendComponent("<#E08A98>没有这个子弹 ID：$ammoId")
            return
        }
        if (!ammo.caliber.equals(mag.caliber, ignoreCase = true) ||
            (magazineId != null && !mag.caliber.equals(checkNotNull(gun).caliber, ignoreCase = true))) {
            sender.sendComponent("<#E08A98>枪械、弹匣与子弹的口径必须一致")
            return
        }
        if (count != null && count <= 0) {
            sender.sendComponent("<#E08A98>发数必须是正整数")
            return
        }
        val amount = (count ?: mag.capacity).coerceAtMost(mag.capacity)
        val rounds = List(amount) { ammo.id }
        // 在副本上准备并核对数据，失败时保留手中原物品。
        val updated = held.clone()
        val written = if (magazineId != null) {
            val state = GunInstance.readEnsured(updated, checkNotNull(gun))
            if (state == null) false else {
                val next = state.copy(mag = mag.id, magAmmo = rounds.toMutableList())
                GunInstance.write(updated, next) && GunInstance.read(updated) == next
            }
        } else {
            MagazineCore.writeAmmo(updated, rounds)
        }
        if (!written) {
            sender.sendComponent("<#E08A98>写入装填数据失败，物品未修改")
            return
        }
        GunAction.cancel(player)
        player.inventory.setItemInMainHand(updated)
        sender.sendComponent(
            "<#8FD4A6>已快速装填弹匣 <#EFDF8F>${mag.id}<#8FD4A6>：<#EFDF8F>${ammo.id} ×$amount" +
                if (count != null && count > mag.capacity) "<#DFBD7C>（已按弹匣容量限制发数）" else ""
        )
    }
}
