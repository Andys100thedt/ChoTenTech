package io.github.zzzyyylllty.chotentech.feature.gun

import io.github.zzzyyylllty.chotentech.util.devLog
import org.bukkit.entity.Player
import java.util.Locale

/**
 * 枪械系统共用的文本小工具。
 *
 * 以前 `num()` 在 [GunAction] / [MagMenu] / [GunMenu] / [ModMenu] 各有一份一模一样的拷贝，
 * 一处改了格式其它几处不跟，菜单里同一个耐久值就会显示成两种样子。现在统一收在这里。
 */
object GunText {

    /**
     * 数值格式化：整数不带小数点，其余保留一位（`Locale.US`，避免逗号小数点）。
     *
     * 非有限值（NaN / Infinity）原样 `toString()`，便于在菜单里一眼看出配置算坏了。
     */
    fun num(v: Double): String {
        if (!v.isFinite()) return v.toString()
        val rounded = Math.round(v * 10.0) / 10.0
        return if (rounded == rounded.toLong().toDouble()) {
            rounded.toLong().toString()
        } else {
            String.format(Locale.US, "%.1f", rounded)
        }
    }

    /**
     * 一次性提示（拒绝原因 / 完成 / 被打断）→ 副标题通道，避免顶掉 HUD 状态栏。
     *
     * 读条动作与菜单共用这一个入口；提示失败只记 devLog，不向上抛。
     */
    fun prompt(player: Player, message: String) {
        try {
            GunPrompt.show(player, message)
        } catch (e: Exception) {
            devLog { "[Gun] 发送提示失败: ${e.message}" }
        }
    }
}
