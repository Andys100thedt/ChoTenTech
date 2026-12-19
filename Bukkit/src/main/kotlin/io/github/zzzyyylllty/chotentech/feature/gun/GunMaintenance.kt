package io.github.zzzyyylllty.chotentech.feature.gun

import io.github.zzzyyylllty.chotentech.feature.gun.GunAction.ActionType
import io.github.zzzyyylllty.chotentech.feature.gun.GunActionConstants.JAM_SEVERE
import io.github.zzzyyylllty.chotentech.feature.gun.GunActionConstants.JAM_STUCK
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack

/**
 * 枪械维护类动作（从 [GunAction] 拆出）：拉栓 / 排障 / 切换射击模式 / 检视弹仓 / 检视枪上弹匣。
 *
 * 所有结算都先过 [GunInventoryUtil.requireHeldGun]（同一把枪 + 严格实例身份）。
 */
object GunMaintenance {

    // ==================== 拉栓 ====================

    /** 拉栓读条完成后排除故障并上膛。 */
    fun bolt(player: Player, held: ItemStack, fromMenu: Boolean = false) {
        val gun = GunRegistry.gunOf(held) ?: return
        val state = GunInstance.readEnsured(held, gun) ?: return
        if (isScrapped(state)) {
            GunText.prompt(player, "<#E08A98>枪械耐久归零，已报废，无法拉栓")
            return
        }
        if (needsFix(state)) {
            GunText.prompt(player, "<#E08A98>请先${repairPrerequisite(state)}，再拉栓")
            return
        }
        TimedActionRunner.start(
            player = player,
            seconds = gun.usage.bolt,
            onFinish = { completeBolt(player, gun, state.instanceId) },
            type = ActionType.BOLT,
            fromMenu = fromMenu,
        )
    }

    /** 菜单与右键共用的拉栓结算。 */
    fun completeBolt(player: Player, gun: GunData, instanceId: String) {
        val held = GunInventoryUtil.requireHeldGun(player, gun, instanceId, "拉栓") ?: return
        val state = GunInstance.read(held) ?: return
        if (isScrapped(state)) {
            GunText.prompt(player, "<#E08A98>枪械耐久归零，已报废，无法拉栓")
            return
        }
        if (needsFix(state)) {
            GunText.prompt(player, "<#E08A98>请先${repairPrerequisite(state)}，再拉栓")
            return
        }

        val ammo = state.magAmmo.toMutableList()
        // chamber=1 但没有有效弹种属于损坏/旧格式状态，按空膛恢复，避免永久卡死。
        var chamber = if (state.chamber > 0 && !state.chamberAmmoId.isNullOrBlank()) 1 else 0
        var chamberAmmoId = state.chamberAmmoId.takeIf { chamber > 0 }
        // 卡壳发生在膛内已有弹时，拉栓只解除卡壳；只有空膛时才从弹匣末位取一发上膛。
        if (chamber == 0 && ammo.isNotEmpty()) {
            chamberAmmoId = ammo.removeAt(ammo.lastIndex)
            chamber = 1
        }
        if (!GunInstance.write(
                held,
                state.copy(
                    jam = 0,
                    awaitingRepairBolt = false,
                    severeInspected = false,
                    chamber = chamber,
                    chamberAmmoId = chamberAmmoId,
                    magAmmo = ammo,
                ),
            )
        ) {
            GunText.prompt(player, "<#E08A98>拉栓失败，枪械状态未改变")
            return
        }
        GunInventoryUtil.writeBackMainHand(player, held, "拉栓")
        GunSounds.play(player, GunSettings.sounds.bolt, volume = 0.9f)
        if (state.awaitingRepairBolt) GunNameplate.refreshHeld(player, held, gun)

        if (chamber <= 0) {
            val repaired = if (state.awaitingRepairBolt) "<#8FD4A6>故障已排除 <#A9B4C3>| " else ""
            GunText.prompt(player, repaired + "<#E08A98>弹匣已空，无法上膛")
        } else if (ammo.isEmpty()) {
            GunText.prompt(player, "<#8FD4A6>拉栓完成 <#A9B4C3>| <#EFDF8F>膛内已上膛（弹匣已空）")
        } else {
            GunText.prompt(player, "<#8FD4A6>拉栓完成 <#A9B4C3>| <#EFDF8F>膛内已上膛")
        }
        GunHud.update(player)
    }

    // ==================== 排障 ====================

    /** 排障完成后记录待拉栓状态。 */
    fun fix(player: Player, held: ItemStack, fromMenu: Boolean = false) {
        val gun = GunRegistry.gunOf(held) ?: return
        val state = GunInstance.readEnsured(held, gun) ?: return
        if (isScrapped(state)) {
            GunText.prompt(player, "<#E08A98>枪械耐久归零，已报废，无法排障")
            return
        }
        if (!needsFix(state)) {
            GunText.prompt(player, "<#DFBD7C>当前不需要排障")
            return
        }
        if (severeNeedsInspection(state)) {
            GunText.prompt(player, "<#E08A98>严重故障：请先检视弹仓，再排障")
            return
        }
        TimedActionRunner.start(
            player = player,
            seconds = gun.usage.fix,
            onFinish = { finishFix(player, gun, state.instanceId) },
            type = ActionType.FIX,
            fromMenu = fromMenu,
        )
    }

    /** 普通卡壳与严重故障共用排障流程；耐久归零的报废枪械不在其列。 */
    fun needsFix(state: GunState): Boolean = !state.awaitingRepairBolt && state.jam != 0

    /** 耐久归零即报废：不可排障、不可拉栓、不可恢复（但左键近战仍可用）。 */
    fun isScrapped(state: GunState): Boolean = state.durability <= 0.0

    /**
     * 严重故障必须先完成「检视弹仓」，排障才被允许。
     *
     * 严重故障的固定顺序是「检视弹仓 → 排障 → 拉栓」；普通卡壳（[JAM_STUCK]）不适用，
     * 仍可检视或直接排障。耐久归零的枪械已报废，检视不再解锁任何操作。
     */
    fun severeNeedsInspection(state: GunState): Boolean =
        state.jam >= JAM_SEVERE && !state.severeInspected && !state.awaitingRepairBolt

    fun repairPrerequisite(state: GunState): String = when {
        severeNeedsInspection(state) -> "检视弹仓并排障"
        state.jam == JAM_STUCK -> "检视弹仓或排障"
        else -> "排障"
    }

    private fun finishFix(player: Player, gun: GunData, instanceId: String) {
        val held = GunInventoryUtil.requireHeldGun(player, gun, instanceId, "排障") ?: return
        val state = GunInstance.read(held) ?: return
        if (isScrapped(state)) {
            GunText.prompt(player, "<#E08A98>枪械耐久归零，已报废，无法排障")
            return
        }
        if (!needsFix(state)) return
        if (severeNeedsInspection(state)) {
            GunText.prompt(player, "<#E08A98>严重故障：请先检视弹仓，再排障")
            return
        }
        if (!GunInstance.write(held, state.copy(awaitingRepairBolt = true))) {
            GunText.prompt(player, "<#E08A98>排障失败，枪械状态未改变")
            return
        }
        GunInventoryUtil.writeBackMainHand(player, held, "排障")
        GunNameplate.refreshHeld(player, held, gun)
        GunText.prompt(player, "<#8FD4A6>排障完成 <#A9B4C3>| <#EFDF8F>右键或通过菜单拉栓以排除故障")
        GunHud.update(player)
    }

    // ==================== 切模式 ====================

    /** 切换射击模式：`usage.fireMode` 后 `fireMode` 循环 +1。 */
    fun cycleFireMode(player: Player, held: ItemStack, fromMenu: Boolean = false) {
        val gun = GunRegistry.gunOf(held) ?: return
        if (gun.modes.size <= 1) {
            GunText.prompt(player, "<#DFBD7C>该枪械没有其它射击模式")
            return
        }
        // 读条中（换弹 / 压弹 / 拉栓……）不许切模式：TimedActionRunner 会把当前读条当成
        // 「被新动作顶掉」静默取消，玩家按一下 SHIFT+F 就把换弹动作吞了，还以为是自己手滑。
        if (GunAction.isBusy(player)) {
            GunText.prompt(player, "<#DFBD7C>正在${TimedActionRunner.snapshot(player)?.type?.label ?: "读条"}，无法切换射击模式")
            return
        }
        val state = GunInstance.readEnsured(held, gun) ?: return
        TimedActionRunner.start(
            player = player,
            seconds = gun.usage.fireMode,
            onFinish = { finishFireMode(player, gun, state.instanceId) },
            type = ActionType.FIRE_MODE,
            fromMenu = fromMenu,
        )
    }

    private fun finishFireMode(player: Player, gun: GunData, instanceId: String) {
        val held = GunInventoryUtil.requireHeldGun(player, gun, instanceId, "切换模式") ?: return
        val state = GunInstance.read(held) ?: return
        val modes = gun.modes
        if (modes.size <= 1) return
        val next = ((state.fireMode % modes.size) + 1) % modes.size
        GunShoot.resetTrigger(player)
        if (!GunInstance.write(held, state.copy(fireMode = next))) {
            GunText.prompt(player, "<#E08A98>射击模式写入失败")
            return
        }
        GunInventoryUtil.writeBackMainHand(player, held, "切换模式")
        val mode = when (modes[next]) {
            "AUTO" -> "全自动"
            "BURST" -> "点射"
            "SEMI" -> "半自动"
            else -> modes[next]
        }
        GunHud.showFireMode(player, mode)
        GunHud.update(player)
    }

    /** 当前射击模式名（HUD / 菜单用）。 */
    fun fireModeName(gun: GunData, fireMode: Int): String {
        if (gun.modes.isEmpty()) return "SEMI"
        return gun.modes[fireMode.coerceIn(0, gun.modes.size - 1)]
    }

    // ==================== 检视 ====================

    /** 检视膛内和故障状态：普通卡壳可拉栓，严重故障则解锁排障。 */
    fun inspectChamber(player: Player, held: ItemStack, fromMenu: Boolean = false) {
        val gun = GunRegistry.gunOf(held) ?: return
        val state = GunInstance.readEnsured(held, gun) ?: return
        TimedActionRunner.start(
            player = player,
            seconds = gun.usage.inspectChamber,
            onFinish = { finishInspectChamber(player, gun, state.instanceId) },
            type = ActionType.INSPECT_CHAMBER,
            fromMenu = fromMenu,
        )
    }

    private fun finishInspectChamber(player: Player, gun: GunData, instanceId: String) {
        val held = GunInventoryUtil.requireHeldGun(player, gun, instanceId, "检视弹仓") ?: return
        val state = GunInstance.read(held) ?: return
        val scrapped = isScrapped(state)
        val inspectedJam = state.jam == JAM_STUCK && !state.awaitingRepairBolt
        val inspectedSevere = severeNeedsInspection(state) && !scrapped
        if (inspectedJam || inspectedSevere) {
            // 普通卡壳检视后即可拉栓；严重故障只记录「已检视」，随后还必须排障。
            val next = if (inspectedJam) {
                state.copy(awaitingRepairBolt = true)
            } else {
                state.copy(severeInspected = true)
            }
            if (!GunInstance.write(held, next)) {
                GunText.prompt(player, "<#E08A98>检视弹仓失败，枪械状态未改变")
                return
            }
            GunInventoryUtil.writeBackMainHand(player, held, "检视弹仓")
            GunNameplate.refreshHeld(player, held, gun)
            if (inspectedSevere) {
                GunText.prompt(player, "<#8FD4A6>检视完成 <#A9B4C3>| <#E08A98>严重故障：请排障，再拉栓")
            }
        }
        val severeInspected = state.severeInspected || inspectedSevere
        val chamber = if (state.chamber > 0) "膛内有弹" else "空膛"
        val jam = when {
            scrapped -> "已报废"
            state.awaitingRepairBolt || inspectedJam -> "待拉栓"
            state.jam >= JAM_SEVERE && severeInspected -> "严重故障·待排障"
            state.jam >= JAM_SEVERE -> "严重故障"
            state.jam == JAM_STUCK -> "卡壳"
            else -> "无故障"
        }
        GunHud.showInspection(player, "检视弹仓", "$chamber $jam", fault = state.jam > 0)
        GunHud.update(player)
    }

    /** 检视枪上的弹匣：时长用 `mag.ammoInspectionTime` 覆盖 `usage.inspectMag`。 */
    fun inspectMag(player: Player, held: ItemStack, fromMenu: Boolean = false) {
        val gun = GunRegistry.gunOf(held) ?: return
        val state = GunInstance.readEnsured(held, gun) ?: return
        if (state.mag.isEmpty()) {
            GunText.prompt(player, "<#E08A98>枪上没有弹匣")
            return
        }
        val mag = GunRegistry.mag(state.mag)
        val seconds = mag?.ammoInspectionTime?.takeIf { it > 0.0 } ?: gun.usage.inspectMag
        TimedActionRunner.start(
            player = player,
            seconds = seconds,
            onFinish = { finishInspectMag(player, gun, state.instanceId) },
            type = ActionType.INSPECT_MAG,
            fromMenu = fromMenu,
        )
    }

    private fun finishInspectMag(player: Player, gun: GunData, instanceId: String) {
        val held = GunInventoryUtil.requireHeldGun(player, gun, instanceId, "检视弹匣") ?: return
        val state = GunInstance.read(held) ?: return
        if (state.mag.isEmpty()) {
            GunText.prompt(player, "<#E08A98>枪上没有弹匣")
            return
        }
        GunHud.showMagazineInspection(player, GunRegistry.mag(state.mag), state.magAmmo, fault = state.jam > 0)
        GunHud.update(player)
    }
}
