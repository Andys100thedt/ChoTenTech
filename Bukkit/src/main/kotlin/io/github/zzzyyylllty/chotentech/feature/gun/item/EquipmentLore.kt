package io.github.zzzyyylllty.chotentech.feature.gun.item

import io.github.zzzyyylllty.chotentech.feature.gun.GunConfigParser
import io.github.zzzyyylllty.chotentech.util.minimessage.mmUtil
import io.github.zzzyyylllty.sertraline.compat.PlatformCompat
import io.github.zzzyyylllty.sertraline.data.AbstractSItem
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack
import java.util.Locale

internal fun equipmentStat(label: String, value: Any, color: String = "aqua"): String =
    "<!i><white>$label: <$color>$value"

internal fun equipmentNumber(value: Double): String = String.format(Locale.ROOT, "%.2f", value)

internal fun magazineCapacityLore(capacity: Int): String = equipmentStat("总容量", capacity)

internal fun ItemStack.appendEquipmentLore(lines: List<String>, separate: Boolean = false) {
    val meta = itemMeta ?: return
    val current = PlatformCompat.getLore(this).orEmpty()
    val additions = lines.map(mmUtil::deserialize).filterNot { it in current }
    if (additions.isEmpty()) return
    val separator = if (separate || current.isNotEmpty()) listOf(mmUtil.deserialize("")) else emptyList()
    PlatformCompat.setLore(meta, current + separator + additions)
    itemMeta = meta
}

internal fun gunLoreAdapter(item: ItemStack, sItem: AbstractSItem, player: Player?): ItemStack {
    val gun = GunConfigParser.parseGun(sItem.key, sItem.config["gun"] as? Map<*, *>) ?: return item
    val a = gun.attributes
    item.appendEquipmentLore(
        listOf(
            equipmentStat("口径", mmUtil.escapeTags(gun.caliber)),
            equipmentStat("人机工效", equipmentNumber(a.machineEfficiency)),
            equipmentStat("准确率", equipmentNumber(a.accuracy)),
            equipmentStat("弹速", equipmentNumber(a.bulletSpeed)),
            equipmentStat("射速", "${equipmentNumber(a.fireRate)} 发/分钟"),
            equipmentStat("枪管长度", equipmentNumber(a.barrelLength)),
            equipmentStat("射程", equipmentNumber(a.range)),
            equipmentStat("垂直后坐力", equipmentNumber(a.recoilV)),
            equipmentStat("水平后坐力", equipmentNumber(a.recoilH)),
            equipmentStat("基础耐久上限", equipmentNumber(a.durability)),
        ),
    )
    return item
}
