package io.github.zzzyyylllty.chotentech.feature.gun.item

import io.github.zzzyyylllty.chotentech.feature.gun.GunModel
import io.github.zzzyyylllty.chotentech.util.devLog
import io.github.zzzyyylllty.sertraline.data.AbstractSItem
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack
import taboolib.module.nms.getItemTag
import taboolib.module.nms.setItemTag

/**
 * model 段落处理器。
 *
 * YAML 结构（键是状态名）：
 * ```
 * model:
 *   general: "kangelweapon:ofn_pistol"    # 主模型
 *   aiming: "kangelweapon:ofn_pistol_aim" # 可选状态模型
 *   reload: ...
 *   empty: ...
 *   jammed: ...
 * ```
 * 主模型写到物品本身（1.20.5+ 写 `item_model` 组件，低版本写 CustomModelData），
 * **全部**状态写到 NBT `sertraline_data.model`，具体切换逻辑由运行时（其他插件/脚本）负责。
 */
fun modelAdapter(item: ItemStack, sItem: AbstractSItem, player: Player?): ItemStack {
    val map = (sItem.config["model"] as? Map<*, *>) ?: return item
    if (map.isEmpty()) return item

    // 状态名 -> 模型路径，全部转成字符串方便写 NBT
    val states = linkedMapOf<String, Any?>()
    map.forEach { (state, path) ->
        if (state != null && path != null) states[state.toString()] = path.toString()
    }
    if (states.isEmpty()) return item

    // 先把全部状态模型写进 NBT（sertraline_data.model），供运行时切换
    val tag = item.getItemTag(true)
    tag.putDeep("sertraline_data.model", states)
    var result = item.setItemTag(tag, true)

    // 主模型：general 写到物品本身。
    // 与运行时共用 [GunModel.writeModel] 的同一套规则（纯数字 → CustomModelData，
    // 路径 → item_model 组件，旧版本回退到路径 hash）：以前这里自己写一份，
    // 纯数字 general 会被当成 "1001" 这样的 item_model id（无效），低版本则写入了
    // 字符串 hash 而不是数字本身，与运行期切换的通道完全对不上。
    val general = states["general"]?.toString()
    if (general != null) {
        if (!GunModel.writeModel(result, general)) {
            devLog("model: item meta is null, custom model data skipped.")
        }
    }

    return result
}
