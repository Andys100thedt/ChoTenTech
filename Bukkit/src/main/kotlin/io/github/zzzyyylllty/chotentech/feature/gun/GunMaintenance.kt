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

    /**
     * 拉栓：`usage.bolt` 秒后执行 [completeBolt]（菜单里的「拉栓/退膛」与右键拉栓）。
     *
     * 拉栓是「退掉旧壳 + 上一发新弹」，所以完成时会 `jam = 0` 并尝试从弹匣末位消耗一发推进膛。
     */
    fun bolt(player: Player, held: ItemStack, fromMenu: Boolean = false) {
        val gun = GunRegistry.gunOf(held) ?: return
        val state = GunInstance.readEnsured(held, gun) ?: return
        TimedActionRunner.start(
            player = player,
            seconds = gun.usage.bolt,
            onFinish = { completeBolt(player, gun, state.instanceId) },
            type = ActionType.BOLT,
            fromMenu = fromMenu,
        )
    }

    /**
     * 拉栓结算：菜单路径与右键路径**共用这一份**。
     *
     * ```
     * jam = 0
     * chamber 已有弹 → 只解除卡壳，膛内与弹匣均不变
     * chamber 为空且弹匣非空 → 消耗末位一发，chamber = 1
     * chamber 为空且弹匣为空 → chamber 保持 0，提示「弹匣已空，无法上膛」
     * ```
     * 调用方负责「只有 jam == 1 才允许拉栓」这一层；这里再兜一道 `jam >= 2` 拒绝，
     * 否则严重故障会被拉栓白嫖掉。
     */
    fun completeBolt(player: Player, gun: GunData, instanceId: String) {
        val held = GunInventoryUtil.requireHeldGun(player, gun, instanceId, "拉栓") ?: return
        val state = GunInstance.read(held) ?: return
        if (state.jam >= JAM_SEVERE) {
            GunText.prompt(player, "<#E08A98>严重故障需要排障，不能直接拉栓")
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
                state.copy(jam = 0, chamber = chamber, chamberAmmoId = chamberAmmoId, magAmmo = ammo),
            )
        ) {
            GunText.prompt(player, "<#E08A98>拉栓失败，枪械状态未改变")
            return
        }
        GunInventoryUtil.writeBackMainHand(player, held, "拉栓")

        if (chamber <= 0) {
            GunText.prompt(player, "<#E08A98>弹匣已空，无法上膛")
        } else if (ammo.isEmpty()) {
            GunText.prompt(player, "<#8FD4A6>拉栓完成 <#A9B4C3>| <#EFDF8F>膛内已上膛（弹匣已空）")
        } else {
            GunText.prompt(player, "<#8FD4A6>拉栓完成 <#A9B4C3>| <#EFDF8F>膛内已上膛")
        }
        GunHud.update(player)
    }

    // ==================== 排障 ====================

    /**
     * 排障：**不消耗任何材料**，流程是
     * 「点排障 → 读条 `usage.fix` 秒 → 故障降级为卡壳（`jam = 1`）→ 拉栓一次彻底解决」。
     *
     * - 排障只把 `jam` 从 2 降到 1，**不直接清零**，这样「拉栓」这一步不会被跳过；
     * - 耐久低于上限的 [GunActionConstants.FIX_DURABILITY_RATIO] 时抬到这个比例，避免修好故障却还是把废枪；
     * - 故意**不走** reject 钩子（换弹的 reject 会拒绝「枪械已损坏」），否则损坏的枪永远修不好。
     */
    fun fix(player: Player, held: ItemStack, fromMenu: Boolean = false) {
        val gun = GunRegistry.gunOf(held) ?: return
        val state = GunInstance.readEnsured(held, gun) ?: return
        if (!needsFix(state)) {
            GunText.prompt(player, "<#DFBD7C>当前不需要排障")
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

    /** 是否需要排障（严重故障 **或** 耐久归零）。菜单可用条件也复用它。 */
    fun needsFix(state: GunState): Boolean = state.jam >= JAM_SEVERE || state.durability <= 0.0

    private fun finishFix(player: Player, gun: GunData, instanceId: String) {
        val held = GunInventoryUtil.requireHeldGun(player, gun, instanceId, "排障") ?: return
        val state = GunInstance.read(held) ?: return
        if (!needsFix(state)) return
        val maxDurability = AddonManager.effectiveAttributes(gun, held).durability.coerceAtLeast(0.0)
        val repaired = maxOf(state.durability, maxDurability * GunActionConstants.FIX_DURABILITY_RATIO)
        // 排障只把严重故障降级成「卡壳」，最后一步拉栓由玩家自己完成（不消耗材料）。
        val nextJam = if (state.jam >= JAM_SEVERE) JAM_STUCK else state.jam
        if (!GunInstance.write(held, state.copy(jam = nextJam, durability = repaired, worn = 0.0))) {
            GunText.prompt(player, "<#E08A98>排障失败，枪械状态未改变")
            return
        }
        GunInventoryUtil.writeBackMainHand(player, held, "排障")
        // 耐久与故障状态都变了：同步刷新物品名称上的耐久/标记
        GunNameplate.refreshHeld(player, held, gun)
        GunText.prompt(
            player,
            "<#8FD4A6>排障完成 <#A9B4C3>| <#EFDF8F>耐久 ${GunText.num(repaired)}/${GunText.num(maxDurability)}" +
                if (nextJam == JAM_STUCK) "<#A9B4C3> | <#EFDF8F>再拉栓一次即可恢复" else "",
        )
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
        GunText.prompt(player, "<#8FD4A6>射击模式 <#EFDF8F>${modes[next]}")
        GunHud.update(player)
    }

    /** 当前射击模式名（HUD / 菜单用）。 */
    fun fireModeName(gun: GunData, fireMode: Int): String {
        if (gun.modes.isEmpty()) return "SEMI"
        return gun.modes[fireMode.coerceIn(0, gun.modes.size - 1)]
    }

    // ==================== 检视 ====================

    /** 检视弹仓：报「膛内有弹 / 空膛」+ 故障状态。 */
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
        val chamber = if (state.chamber > 0) "<#8FD4A6>膛内有弹" else "<#DFBD7C>空膛"
        val jam = when {
            state.jam == JAM_STUCK -> " <gray>|</gray> <#E08A98>卡壳"
            state.jam >= JAM_SEVERE -> " <gray>|</gray> <#E08A98>需排障"
            else -> " <gray>|</gray> <#8FD4A6>击发正常"
        }
        GunText.prompt(player, "<gray>检视弹仓 <gray>|</gray> $chamber$jam")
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
        GunText.prompt(player, MagazineCore.inspectTextOf(GunRegistry.mag(state.mag), state.magAmmo))
        GunHud.update(player)
    }
}
