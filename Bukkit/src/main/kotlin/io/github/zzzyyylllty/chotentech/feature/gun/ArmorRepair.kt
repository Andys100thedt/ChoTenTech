package io.github.zzzyyylllty.chotentech.feature.gun

import io.github.zzzyyylllty.chotentech.player.sendComponent
import org.bukkit.Material
import org.bukkit.command.CommandSender
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack

/**
 * 护甲查看 / 维修玩法（从 [GunDebugCommand] 拆出）。
 *
 * 命令注册与权限仍在 [GunDebugCommand]：`/cttgun armor` → [show]，`/cttgun repairarmor` → [repair]，
 * 权限 `chotentech.command.gun`（默认 OP）。维修是玩法功能而非调试，是否对玩家开放由服主决定。
 */
object ArmorRepair {

    /** `/cttgun armor`：列出身上已登记的护甲（只读）。 */
    fun show(sender: CommandSender) {
        val player = sender as? Player ?: run {
            sender.sendComponent("<#E08A98>该指令只能由玩家执行")
            return
        }
        val pieces = ArmorManager.pieces(player)
        if (pieces.isEmpty()) {
            sender.sendComponent("<#A9B4C3>没有装备已登记的 ChoTenTech 护甲")
            return
        }
        sender.sendComponent(buildString {
            appendLine("<#84D1CB>■ <#EFDF8F>当前护甲")
            for (piece in pieces) {
                val coverage = listOf("HEAD", "BODY", "STOMACH", "LEGS", "ARMS")
                    .filter { ArmorManager.covers(piece, it) }
                appendLine(
                    "  <#EFDF8F>${piece.slot}<#A9B4C3> ${piece.data.id}" +
                        " <#6E7A8C>|</#6E7A8C> 防御 <#F2F5FA>${GunDebugCommand.num(piece.data.defense)}" +
                        " <#A9B4C3>等级 <#F2F5FA>${GunDebugCommand.num(piece.data.defenseLevel)}"
                )
                appendLine(
                    "    <#A9B4C3>耐久 <#F2F5FA>${GunDebugCommand.num(piece.durability)}/${GunDebugCommand.num(piece.maxDurability)}" +
                        " <#A9B4C3>覆盖 <#F2F5FA>${coverage.joinToString(",")}" +
                        " <#A9B4C3>材质 <#F2F5FA>${ArmorManager.material(piece.data.material).name}"
                )
            }
        }.trimEnd())
    }

    /**
     * `/cttgun repairarmor`：维修主手里耐久为 0 的护甲，消耗 2 个材质对应的维修材料，修至 50%。
     */
    fun repair(sender: CommandSender) {
        val player = sender as? Player ?: run {
            sender.sendComponent("<#E08A98>该指令只能由玩家执行")
            return
        }
        val held = player.inventory.itemInMainHand
        val data = GunRegistry.armorOf(held) ?: run {
            sender.sendComponent("<#E08A98>主手不是已登记的护甲")
            return
        }
        if (ArmorManager.durability(held, data) > 0.0) {
            sender.sendComponent("<#DFBD7C>只有耐久为 0 的护甲才能维修")
            return
        }
        val repairName = ArmorManager.material(data.material).repairMaterial
        val repairType = try {
            Material.valueOf(repairName.uppercase())
        } catch (_: Exception) {
            null
        } ?: run {
            sender.sendComponent("<#E08A98>无效的维修材料：$repairName")
            return
        }
        if (!player.inventory.containsAtLeast(ItemStack(repairType), 2)) {
            sender.sendComponent("<#E08A98>缺少维修材料：<#EFDF8F>$repairName ×2")
            return
        }
        player.inventory.removeItem(ItemStack(repairType, 2))
        if (!ArmorManager.repair(held)) {
            player.inventory.addItem(ItemStack(repairType, 2))
            sender.sendComponent("<#E08A98>维修失败，材料已返还")
            return
        }
        player.inventory.setItemInMainHand(held)
        sender.sendComponent(
            "<#8FD4A6>护甲已修至 50%：<#EFDF8F>${GunDebugCommand.num(ArmorManager.durability(held, data))}" +
                "<#A9B4C3>/${GunDebugCommand.num(data.durability)}，消耗 $repairName ×2"
        )
    }
}
