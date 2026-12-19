package io.github.zzzyyylllty.chotentech.feature.gun

import io.github.zzzyyylllty.chotentech.hook.TacticalHud
import io.github.zzzyyylllty.chotentech.util.minimessage.mmPlainUtil
import io.github.zzzyyylllty.chotentech.util.minimessage.mmUtil
import org.bukkit.Bukkit
import org.bukkit.entity.Player
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** 枪械温度与短提示，由 BetterHud 占位符读取。 */
object GunHud {
    private const val INSPECTION_NANOS = 5_000_000_000L
    private const val NOTICE_FIRST_WIDTH = 148
    private const val NOTICE_SECOND_WIDTH = 93
    private data class Heat(val percent: Double, val state: String, val label: String)
    private data class Notice(val first: String, val second: String, val state: String, val expires: Long)
    private val heatByPlayer = ConcurrentHashMap<UUID, Heat>()
    private val noticeByPlayer = ConcurrentHashMap<UUID, Notice>()

    private fun betterHudEnabled(): Boolean =
        Bukkit.getPluginManager().isPluginEnabled("BetterHud") && Bukkit.getPluginManager().isPluginEnabled("PlaceholderAPI")

    internal fun placeholder(player: Player, key: String): String {
        val id = player.uniqueId
        if (key.startsWith("heat")) {
            val heat = heatByPlayer[id]
            return when (key) {
                "heat" -> (heat?.percent ?: 0.0).toString()
                "heatstate" -> heat?.state ?: "hidden"
                else -> heat?.label.orEmpty()
            }
        }
        val notice = noticeByPlayer[id]?.takeIf { System.nanoTime() - it.expires < 0 }
        return when (key) {
            "notice" -> notice?.state ?: "hidden"
            "noticefirst" -> notice?.first.orEmpty()
            else -> notice?.second.orEmpty()
        }
    }

    internal fun showInspection(player: Player, first: String, second: String, fault: Boolean = false) {
        showNotice(player, first, second, if (fault) "fault" else "normal")
    }

    internal fun showFireMode(player: Player, mode: String) {
        showNotice(player, "", "开火模式：$mode", "mode")
    }

    private fun showNotice(player: Player, first: String, second: String, state: String) {
        val title = TacticalHud.fitLine(first, NOTICE_FIRST_WIDTH)
        val detail = TacticalHud.fitLine(second, NOTICE_SECOND_WIDTH)
        noticeByPlayer[player.uniqueId] = Notice(title, detail, state, System.nanoTime() + INSPECTION_NANOS)
        if (!betterHudEnabled()) {
            GunText.prompt(player, listOf(title, detail).filter(String::isNotEmpty).joinToString(" <gray>|</gray> "))
        }
    }

    internal fun showMagazineInspection(player: Player, magazine: MagData?, ammo: List<String>, fault: Boolean = false) {
        val first = ammo.lastOrNull()?.let { ammoName(player, it) } ?: "无弹药"
        val second = mmPlainUtil.serialize(mmUtil.deserialize(MagazineCore.inspectionCountText(magazine, ammo)))
        showInspection(player, first, second, fault)
    }

    internal fun ammoName(player: Player, id: String): String =
        GunInventoryUtil.buildAmmoItem(player, id)?.itemMeta?.displayName()?.let(mmPlainUtil::serialize)
            ?.takeIf { it.isNotBlank() } ?: id

    internal fun clearHeat(player: Player) {
        heatByPlayer.remove(player.uniqueId)
    }

    internal fun forgetInspection(player: Player) {
        noticeByPlayer.remove(player.uniqueId)
    }

    /** 物品操作完成时立即读取刚写入的故障和温度状态。 */
    fun update(player: Player) {
        val held = player.inventory.itemInMainHand
        val gun = GunRegistry.gunOf(held) ?: return
        val state = GunInstance.read(held) ?: return
        updateTemperature(player, gun, state)
    }

    /** 更新 BetterHud 使用的温度快照，不重读物品或发送 ActionBar。 */
    internal fun updateTemperature(player: Player, gun: GunData, state: GunState) {
        // 用内存镜像算档位：镜像里有「已冷却到但还没落盘」的进度，
        // 直接读 NBT 会让 HUD 落后一档（枪已经凉了，界面还显示危险）。
        // 档位按「占该枪容量的百分比」算（契约 1）
        val heat = GunStateManager.currentHeat(player, gun, state)
        val tier = GunHeatTracker.tierOf(gun, heat)
        val percent = (heat / GunHeatTracker.capacityOf(gun) * 100).coerceIn(0.0, 100.0)
        val heatState = when {
            state.jam > 0 || state.awaitingRepairBolt -> "fault"
            tier >= 2 -> "danger"
            tier == 1 -> "warm"
            else -> "safe"
        }
        val heatLabel = when {
            state.durability <= 0.0 -> "损坏"
            state.awaitingRepairBolt -> "待拉栓"
            state.jam >= 2 -> "严重故障"
            state.jam == 1 -> "卡壳"
            else -> GunSettings.heatTierText(tier)
        }
        val id = player.uniqueId
        val previous = heatByPlayer[id]
        if (previous == null || previous.percent != percent || previous.state != heatState || previous.label != heatLabel) {
            heatByPlayer[id] = Heat(percent, heatState, heatLabel)
        }
    }
}
