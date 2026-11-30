package io.github.zzzyyylllty.chotentech.feature.gun.item

import io.github.zzzyyylllty.chotentech.feature.gun.GunConfigParser
import io.github.zzzyyylllty.sertraline.data.AbstractSItem
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack
import taboolib.module.nms.getItemTag
import taboolib.module.nms.setItemTag

/**
 * armor 段处理器：初始化动态耐久，并展示配置中的属性。
 *
 * 早期版本还会写 `armor.v = 1` 与 `armor.defense`，但 `ArmorManager` 从头到尾都只读
 * `armor.durability` —— 防御值/等级/速度全部来自 `gun` 段（YAML 才是唯一真相）。
 * 这些「写了没人读」的键会让人误以为改 NBT 就能改防御，故删除。
 */
fun armorAdapter(item: ItemStack, sItem: AbstractSItem, player: Player?): ItemStack {
    val map = sItem.config["armor"] as? Map<*, *> ?: return item
    val tag = item.getItemTag(true)
    if (tag.getDeep("sertraline_data.armor.durability") == null) {
        tag.putDeep(
            "sertraline_data.armor.durability",
            map["durability"]?.toString()?.trim()?.toDoubleOrNull() ?: 500.0,
        )
    }
    val result = item.setItemTag(tag, true)
    GunConfigParser.parseArmor(sItem.key, map)?.let { armor ->
        result.appendEquipmentLore(
            listOf(
                equipmentStat("防御", equipmentNumber(armor.defense)),
                equipmentStat("防护等级", equipmentNumber(armor.defenseLevel)),
                equipmentStat("移速修正", equipmentNumber(armor.speed)),
                equipmentStat("人机工效修正", equipmentNumber(armor.machineEfficiency)),
                equipmentStat("耐久上限", equipmentNumber(armor.durability)),
            ),
        )
    }
    return result
}
