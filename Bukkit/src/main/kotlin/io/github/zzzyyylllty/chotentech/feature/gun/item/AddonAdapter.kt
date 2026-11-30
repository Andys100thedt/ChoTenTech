package io.github.zzzyyylllty.chotentech.feature.gun.item

import com.google.gson.JsonArray
import io.github.zzzyyylllty.chotentech.feature.gun.GunConfigParser
import io.github.zzzyyylllty.chotentech.feature.gun.GunRegistry
import io.github.zzzyyylllty.sertraline.data.AbstractSItem
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack
import taboolib.module.nms.getItemTag
import taboolib.module.nms.setItemTag

/** addon 段处理器：写入配件标记，配件本体不可堆叠。 */
fun addonAdapter(item: ItemStack, sItem: AbstractSItem, player: Player?): ItemStack {
    val map = sItem.config["addon"] as? Map<*, *> ?: return item
    return applyAddonNbt(item, sItem, map)
}

/** ammo 冒充 addon 的兼容写法也走这里，保证两种 YAML 得到完全相同的标记。 */
internal fun applyAddonNbt(item: ItemStack, sItem: AbstractSItem, map: Map<*, *>): ItemStack {
    val addon = GunRegistry.addon(sItem.key) ?: GunConfigParser.parseAddon(sItem.key, map) ?: return item
    val encodedGunTypes = JsonArray()
    addon.gunType.forEach(encodedGunTypes::add)

    val tag = item.getItemTag(true)
    val dataTag = tag.compoundOrNew("sertraline_data")
    val addonTag = dataTag.compoundOrNew("addon")
    val level = AddonItems.levelForBuild(sItem, addonTag["level"])
    // 以 NBT 字符串保存 JSON 数组，兼容 Sertraline 的 NBT 回写并保留多枪型。
    addonTag["gunType"] = encodedGunTypes.toString()
    addonTag["level"] = level
    addonTag["provider"] = addon.provider
    addonTag["v"] = 1
    if (addonTag["slot"] == null) addonTag["slot"] = addon.slot
    dataTag["addon"] = addonTag
    tag["sertraline_data"] = dataTag
    val result = item.setItemTag(tag, true)
    result.applyMaxStackSize(1, "addon")
    val description = (sItem.config["itemdef"] as? Map<*, *>)?.get("desc")
    AddonItems.appendLore(result, addon, level, description?.toString()?.isNotBlank() == true)
    return result
}
