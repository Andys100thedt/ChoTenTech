package io.github.zzzyyylllty.chotentech.feature.gun

import io.github.zzzyyylllty.chotentech.data.BodyHitRegion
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
                val coverage = formatArmorCoverage(BodyHitRegion.values().filter { ArmorManager.covers(piece, it) })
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
     * `/cttgun repairarmor`：维修主手里未满耐久的护甲，消耗 2 个材质对应的维修材料，
     * 低于 50% 的修至 50%，否则再补上限的 50%（见 [ArmorManager.repair]）。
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
        // 不再要求「耐久必须为 0」：那样玩家要先把护甲彻底打碎才能修，
        // 而 0~上限之间反而无法续命，等于逼人把装备用废。
        val currentDurability = ArmorManager.durability(held, data)
        if (currentDurability + 1e-6 >= data.durability) {
            sender.sendComponent("<#DFBD7C>护甲耐久已满，无需维修")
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
        // 按**材质**计数，不按「白板 ItemStack」匹配：改名 / 带 lore / 自定义模型数据的
        // 铁锭在 containsAtLeast(ItemStack(IRON_INGOT)) 里是匹配不上的。
        if (countMaterial(player, repairType) < REPAIR_COST) {
            sender.sendComponent("<#E08A98>缺少维修材料：<#EFDF8F>$repairName ×$REPAIR_COST")
            return
        }
        consumeMaterial(player, repairType, REPAIR_COST)
        if (!ArmorManager.repair(held)) {
            // 背包放不下的部分掉在脚下，不能让退还的材料凭空消失
            player.inventory.addItem(ItemStack(repairType, REPAIR_COST)).values.forEach {
                player.world.dropItemNaturally(player.location, it)
            }
            sender.sendComponent("<#E08A98>维修失败，材料已返还")
            return
        }
        player.inventory.setItemInMainHand(held)
        sender.sendComponent(
            "<#8FD4A6>护甲已维修：<#EFDF8F>${GunDebugCommand.num(ArmorManager.durability(held, data))}" +
                "<#A9B4C3>/${GunDebugCommand.num(data.durability)}，消耗 $repairName ×$REPAIR_COST"
        )
    }

    /** 维修消耗的材料数量。 */
    private const val REPAIR_COST = 2

    /** 背包里某材质的数量（忽略名称 / lore / 自定义模型等 meta）。 */
    private fun countMaterial(player: Player, type: Material): Int {
        val contents = try {
            player.inventory.contents
        } catch (_: Exception) {
            return 0
        } ?: return 0
        var total = 0
        for (item in contents) {
            if (item != null && item.type == type) total += item.amount
        }
        return total
    }

    /** 从背包里扣除 [amount] 个 [type]（从后往前扣，尽量不动快捷栏）。 */
    private fun consumeMaterial(player: Player, type: Material, amount: Int) {
        var need = amount
        val inventory = player.inventory
        val size = inventory.size
        for (slot in size - 1 downTo 0) {
            if (need <= 0) break
            val item = inventory.getItem(slot) ?: continue
            if (item.type != type) continue
            val take = minOf(need, item.amount)
            item.amount -= take
            need -= take
            inventory.setItem(slot, if (item.amount <= 0) null else item)
        }
    }
}
