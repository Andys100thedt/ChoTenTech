package io.github.zzzyyylllty.chotentech.feature.gun.item

import io.github.zzzyyylllty.chotentech.feature.gun.ADDON_LEVELS
import io.github.zzzyyylllty.chotentech.feature.gun.AddonData
import io.github.zzzyyylllty.chotentech.feature.gun.AddonSettings
import io.github.zzzyyylllty.sertraline.Sertraline
import io.github.zzzyyylllty.sertraline.data.AbstractSItem
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack
import taboolib.module.nms.ItemTagData
import taboolib.module.nms.ItemTagType
import taboolib.module.nms.getItemTag
import java.util.Locale

internal object AddonItems {
    private const val LEVEL_OVERRIDE = "chotentech-addon-level"

    fun build(id: String, player: Player, level: Int?): ItemStack? {
        require(level == null || level in ADDON_LEVELS)
        val overrides = level?.let { mapOf(LEVEL_OVERRIDE to it) }
        val item = Sertraline.api().buildItem(id, player, overrideData = overrides) ?: return null
        val builtLevel = storedLevel(item)
        check(builtLevel != null && (level == null || builtLevel == level)) {
            "配件 $id 的等级未正确写入，请检查配件段处理器"
        }
        return item
    }

    fun levelForBuild(sItem: AbstractSItem, tag: ItemTagData?): Int {
        val override = sItem.getDeepData(LEVEL_OVERRIDE) as? Int
        val previousAddon = (sItem.getDeepData("sertraline:vars") as? Map<*, *>)?.get("addon") as? Map<*, *>
        // Sertraline 会把重建前的 sertraline_data 传到 vars，旧配件缺少等级时按 0 级显示。
        return override?.takeIf { it in ADDON_LEVELS }
            ?: readLevel(tag)
            ?: previousAddon?.let { (it["level"] as? Int)?.takeIf { level -> level in ADDON_LEVELS } ?: 0 }
            ?: AddonSettings.rollLevel()
    }

    fun levelOf(item: ItemStack): Int = storedLevel(item) ?: 0

    private fun storedLevel(item: ItemStack): Int? =
        readLevel(item.getItemTag(true).getDeep("sertraline_data.addon.level"))

    private fun readLevel(tag: ItemTagData?): Int? =
        tag?.takeIf { it.type == ItemTagType.INT }?.asInt()?.takeIf { it in ADDON_LEVELS }

    fun appendLore(item: ItemStack, addon: AddonData, level: Int, hasDescription: Boolean) {
        val lines = buildList {
            addAll(AddonSettings.lore(addon.provider, level))
            for ((key, value) in addon.atLevel(level).attributes) {
                val beneficial = if (key == "recoilV" || key == "recoilH") value < 0 else value > 0
                val color = if (value == 0.0) "gray" else if (beneficial) "green" else "red"
                val delta = String.format(Locale.ROOT, "%+.2f", if (value == 0.0) 0.0 else value)
                add(equipmentStat(attributeNames[key] ?: key, delta, color))
            }
        }
        item.appendEquipmentLore(lines, separate = hasDescription)
    }

    private val attributeNames = mapOf(
        "machineEfficiency" to "人机工效",
        "accuracy" to "准确率",
        "bulletSpeed" to "弹速",
        "fireRate" to "射速",
        "barrelLength" to "枪管长度",
        "range" to "射程",
        "recoilV" to "垂直后坐力",
        "recoilH" to "水平后坐力",
        "durability" to "耐久",
    )
}
