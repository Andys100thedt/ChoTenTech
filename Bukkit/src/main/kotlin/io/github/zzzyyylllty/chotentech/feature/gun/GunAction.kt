package io.github.zzzyyylllty.chotentech.feature.gun

import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack

/**
 * 枪械「读条动作」对外门面：换弹 / 卸弹匣 / 拉栓 / 检视 / 压弹 / 退弹 / 排障 / 切模式。
 *
 * ### 拆分
 * 这个对象以前是 1700 多行的「上帝对象」，现在只保留**对外签名**并转发到：
 * - [TimedActionRunner]：统一读条（计时、进度、中断判定）；
 * - [ReloadService]：换弹 / 卸弹匣；
 * - [MagLoadingService]：压弹 / 退弹 / 批量链 / 检视弹匣物品；
 * - [GunMaintenance]：拉栓 / 排障 / 切模式 / 检视；
 * - [GunInventoryUtil]：背包遍历 / 计数 / 消耗 / 物品身份 / 归还。
 *
 * [GunListener] / [GunStateManager] / [GunShoot] / [GunHud] / [GunModel] / [GunDebugCommand]
 * 等仍然只认 `GunAction.xxx`，所以这里的签名一个都不改。新代码（以及需要「菜单来源」、
 * 中断回调等新参数的调用方）请直接调用上面的服务。
 */
object GunAction {

    /** 读条动作种类（ActionBar / 菜单状态行显示用）。 */
    enum class ActionType(val label: String) {
        RELOAD("换弹"),
        RELOAD_FAST("快速换弹"),
        REMOVE_MAG("卸弹匣"),
        BOLT("拉栓"),
        INSPECT_CHAMBER("检视弹仓"),
        INSPECT_MAG("检视弹匣"),
        INSERT_AMMO("压弹"),
        REMOVE_AMMO("退弹"),
        FIX("排障"),
        FIRE_MODE("切换模式"),
    }

    /** 供 HUD / 菜单读取的动作快照。 */
    data class ActionSnapshot(
        val type: ActionType,
        val progress: Double,
        val percent: Int,
        val incomingMagazine: String? = null,
        val firstPoseProgress: Double = 0.0,
    )

    // ==================== 统一读条（→ TimedActionRunner） ====================

    /** 见 [TimedActionRunner.start]。 */
    fun timedAction(
        player: Player,
        seconds: Double,
        onTick: ((progress: Double) -> Unit)? = null,
        onFinish: () -> Unit,
        type: ActionType = ActionType.RELOAD,
        reject: (() -> String?)? = null,
    ) {
        TimedActionRunner.start(player, seconds, onTick, onFinish, type, reject)
    }

    /** 打断并**不结算**玩家当前动作。 */
    fun cancel(player: Player) = TimedActionRunner.cancel(player)

    /** 关菜单时打断菜单发起的读条（刚起 [graceTicks] tick 内的不算）。 */
    fun cancelUnlessJustStarted(player: Player, graceTicks: Int = TimedActionRunner.MENU_CLOSE_GRACE_TICKS) =
        TimedActionRunner.cancelUnlessJustStarted(player, graceTicks)

    /**
     * 旧接口：以前用来给「下一个动作」打菜单来源标记。
     *
     * 标记在动作提前返回时会残留，之后 Q 键换弹被当成菜单动作、关菜单时被误掐。
     * 来源现在由调用方显式传给 [TimedActionRunner.start] 的 `fromMenu`，这里不再做任何事。
     */
    @Deprecated("菜单来源改为显式参数：调用各服务的 fromMenu = true")
    @Suppress("UNUSED_PARAMETER")
    fun markMenuOriginated(player: Player) = Unit

    /** 打断全部玩家的动作（关服 / 卸载插件）。 */
    fun cancelAll() = TimedActionRunner.cancelAll()

    /** 是否正在读条。 */
    fun isBusy(player: Player): Boolean = TimedActionRunner.isBusy(player)

    /** 当前动作快照（HUD / 菜单状态行用），没有动作返回 null。 */
    fun snapshot(player: Player): ActionSnapshot? = TimedActionRunner.snapshot(player)

    /** 进度条文本（ActionBar 与 HUD 共用）。 */
    fun progressText(type: ActionType, progress: Double): String = TimedActionRunner.progressText(type, progress)

    // ==================== 换弹 / 卸弹匣（→ ReloadService） ====================

    fun findReloadCandidate(player: Player, gun: GunData): MagCandidate? = ReloadService.findReloadCandidate(player, gun)

    fun reloadBlockReason(player: Player, gun: GunData): String = ReloadService.reloadBlockReason(player, gun)

    fun reloadStandard(player: Player, held: ItemStack, instant: Boolean = false) =
        ReloadService.reloadStandard(player, held, instant)

    fun reloadFast(player: Player, held: ItemStack) = ReloadService.reloadFast(player, held)

    fun removeMag(player: Player, held: ItemStack) = ReloadService.removeMag(player, held)

    // ==================== 拉栓 / 排障 / 切模式 / 检视（→ GunMaintenance） ====================

    fun bolt(player: Player, held: ItemStack) = GunMaintenance.bolt(player, held)

    fun completeBolt(player: Player, gun: GunData, instanceId: String) =
        GunMaintenance.completeBolt(player, gun, instanceId)

    fun fix(player: Player, held: ItemStack) = GunMaintenance.fix(player, held)

    fun needsFix(state: GunState): Boolean = GunMaintenance.needsFix(state)

    fun cycleFireMode(player: Player, held: ItemStack) = GunMaintenance.cycleFireMode(player, held)

    fun fireModeName(gun: GunData, fireMode: Int): String = GunMaintenance.fireModeName(gun, fireMode)

    fun inspectChamber(player: Player, held: ItemStack) = GunMaintenance.inspectChamber(player, held)

    fun inspectMag(player: Player, held: ItemStack) = GunMaintenance.inspectMag(player, held)

    // ==================== 压弹 / 退弹（→ MagLoadingService） ====================

    fun inspectMagItem(player: Player, magItem: ItemStack) = MagLoadingService.inspectMagItem(player, magItem)

    fun insertRound(player: Player, magItem: ItemStack, ammoId: String, onDone: (() -> Unit)? = null): Boolean =
        MagLoadingService.insertRound(player, magItem, ammoId, onDone = onDone)

    fun removeRound(player: Player, magItem: ItemStack, onDone: (() -> Unit)? = null): Boolean =
        MagLoadingService.removeRound(player, magItem, onDone = onDone)

    fun bulkInsert(player: Player, magItem: ItemStack, onStopped: (() -> Unit)? = null): Boolean =
        MagLoadingService.bulkInsert(player, magItem, onStopped)

    fun bulkRemove(player: Player, magItem: ItemStack, onStopped: (() -> Unit)? = null): Boolean =
        MagLoadingService.bulkRemove(player, magItem, onStopped)

    fun cancelBulk(player: Player) = MagLoadingService.cancelBulk(player)

    // ==================== 背包（→ GunInventoryUtil） ====================

    fun countAmmo(player: Player, ammoId: String): Int = GunInventoryUtil.countAmmo(player, ammoId)

    fun firstMatchingAmmo(player: Player, mag: MagData): String? = GunInventoryUtil.firstMatchingAmmo(player, mag)
}

/**
 * 读条动作里的魔法数字（集中在这里，附含义；不进 yml）。
 */
object GunActionConstants {

    /** 故障等级：卡壳（拉栓即可解除）。 */
    const val JAM_STUCK = 1

    /** 故障等级：严重故障（必须先检视弹仓、再排障，不能换弹 / 拉栓）。 */
    const val JAM_SEVERE = 2

    /** 人机功效满值（ME 百分制的 100）。 */
    const val ME_FULL = 100.0

    /** 人机功效比上限（枪 + 弹匣叠加最多算到 1.5）。 */
    const val ME_RATIO_MAX = 1.5

    /** 换弹时长公式 `base * (RELOAD_ME_BASE - RELOAD_ME_SLOPE * MEratio)` 的基数：ME 为 0 时耗时 ×1.6。 */
    const val RELOAD_ME_BASE = 1.6

    /** 换弹时长公式的斜率：ME 比为 1 时耗时 ×1.0，比为 1.5 时 ×0.7。 */
    const val RELOAD_ME_SLOPE = 0.6

    /** 弹匣 `loadingSpeed` 每 1 点缩短的耗时比例（5%）。 */
    const val LOADING_SPEED_STEP = 0.05

    /** `loadingSpeed` 耗时系数下限（再快也至少 10% 原耗时）。 */
    const val LOADING_FACTOR_MIN = 0.1

    /** `loadingSpeed` 耗时系数上限（负的 loadingSpeed 最多让耗时翻倍）。 */
    const val LOADING_FACTOR_MAX = 2.0

    /** 压弹 / 退弹的 ME 惩罚：耗时 × `(1 + (1 - MEratio) * 本值)`，ME 为 0 时多 50%。 */
    const val AMMO_MOVE_ME_PENALTY = 0.5

    /** 1 游戏刻对应的毫秒数（拾取冷却 tick → 毫秒换算）。 */
    const val MS_PER_TICK = 50L
}
