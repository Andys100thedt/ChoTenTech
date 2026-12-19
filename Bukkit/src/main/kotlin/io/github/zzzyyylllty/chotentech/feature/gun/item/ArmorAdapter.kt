package io.github.zzzyyylllty.chotentech.feature.gun.item

import io.github.zzzyyylllty.chotentech.data.BodyHitRegion
import io.github.zzzyyylllty.chotentech.feature.gun.ArmorData
import io.github.zzzyyylllty.chotentech.feature.gun.formatArmorCoverage
import io.github.zzzyyylllty.chotentech.feature.gun.ArmorManager
import io.github.zzzyyylllty.chotentech.feature.gun.GunConfigParser
import io.github.zzzyyylllty.chotentech.util.minimessage.mmUtil
import kotlin.math.roundToLong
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
        val slot = when (item.type.name.substringAfterLast('_')) {
            "HELMET", "HEAD", "SKULL" -> "HEAD"
            "CHESTPLATE", "ELYTRA" -> "BODY"
            "LEGGINGS" -> "LEGS"
            "BOOTS" -> "FEET"
            else -> null
        }
        val material = map["materialName"]?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            ?: when (armor.material.uppercase()) {
                "CERAMIC" -> "陶瓷"
                "DIAMOND" -> "钻石"
                "IRON" -> "铁"
                "STEEL" -> "钢"
                "LEATHER" -> "皮革"
                else -> armor.material
            }
        result.appendEquipmentLore(armorLore(armor, slot, mmUtil.escapeTags(material)))
    }
    return result
}

internal fun armorLore(armor: ArmorData, slot: String?, material: String): List<String> {
    val coverage = if (!armor.partConfigured && slot == null) "随装备槽位" else {
        formatArmorCoverage(BodyHitRegion.values().filter { region ->
            if (armor.partConfigured) ArmorManager.matchesRegion(armor.part, region)
            else ArmorManager.slotCovers(slot.orEmpty(), region.part)
        }).joinToString("、").ifEmpty { "无" }
    }
    return listOf(
        equipmentStat("材料", material),
        equipmentStat("防护部位", coverage),
        equipmentStat("防护等级", armorLevelText(armor.defenseLevel)),
        equipmentStat("防御", equipmentNumber(armor.defense).trimEnd('0').trimEnd('.')),
        equipmentStat("人机功效", equipmentNumber(armor.machineEfficiency) + "%"),
        equipmentStat("移动速度", equipmentNumber(armor.speed) + "%"),
    )
}

internal fun armorLevelText(defenseLevel: Double): String {
    if (!defenseLevel.isFinite() || defenseLevel < 10.0) return "1"
    val level = (defenseLevel / 10.0).roundToLong()
    // 在原始刻度上判断，避免 4.3 - 4 的浮点误差。
    val remainder = defenseLevel % 10.0
    return if (remainder >= 3.0 && remainder < 5.0) "$level+" else level.toString()
}
