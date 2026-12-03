package io.github.zzzyyylllty.chotentech.feature.gun

import io.github.zzzyyylllty.chotentech.feature.gun.GunAction.ActionSnapshot
import io.github.zzzyyylllty.chotentech.feature.gun.GunAction.ActionType
import io.github.zzzyyylllty.chotentech.util.devLog
import io.github.zzzyyylllty.chotentech.util.minimessage.legacyToMiniMessage
import io.github.zzzyyylllty.chotentech.util.minimessage.mmUtil
import net.kyori.adventure.audience.Audience
import org.bukkit.Location
import org.bukkit.entity.Player
import org.bukkit.event.inventory.InventoryType
import taboolib.common.platform.function.submit
import taboolib.common.platform.service.PlatformExecutor
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt

/**
 * 统一读条执行体（从 [GunAction] 拆出）：计时、进度显示、中断判定。
 *
 * ### 为什么所有动作都要走这里
 * 设计文档要求「同一时刻只允许一个动作」，而换弹 / 压弹 / 拉栓等动作的触发点分散在
 * 键位监听、枪械菜单、弹匣菜单、调试命令里。如果每个入口各自 `submit` 一个计时器，
 * 就会出现「换弹的同时还能压弹」「两个换弹同时结算、弹匣凭空翻倍」这类竞态。
 * 所以计时器**收敛成唯一一份**：
 *
 * - [actions] 以玩家 UUID 为键，**天然只有一个**；
 * - 已有会改物品的动作在跑时，新动作**直接拒绝**（以前无条件顶掉旧动作：换弹读到一半
 *   点了菜单按钮或误触别的键，进度就被清零）；只有只读的检视类动作（[PREEMPTIBLE]）
 *   可以被新动作 [cancel] 顶掉，被顶掉的旧动作**不结算**（`onAbort` 会被调用）；
 * - 中断条件（移动超距离 / 换主手槽位 / 换物品 / 死亡 / 打开别的 GUI）一律不结算，
 *   但会回调 `onAbort`，让对话框 / 批量链知道「这一步结束了」并刷新。
 */
object TimedActionRunner {

    /** 进度条总格数。 */
    private const val BAR_SEGMENTS = 10

    /**
     * 起读条后的 GUI 判定期宽限（tick）。
     *
     * 点菜单按钮起读条时，「关界面」与「读条第一 tick」可能差半拍，
     * 这一拍里 `openInventory` 还指着旧界面。宽限几 tick 让这类竞态不会误杀读条。
     */
    private const val GUI_GRACE_TICKS = 5

    /** 关菜单时豁免「刚起读条」的 tick 数（见 [cancelUnlessJustStarted]）。 */
    const val MENU_CLOSE_GRACE_TICKS = 3

    /** 可以被新动作顶掉的动作：只读、不改物品，中途放弃没有任何损失。 */
    private val PREEMPTIBLE = setOf(ActionType.INSPECT_CHAMBER, ActionType.INSPECT_MAG)

    /** 进行中的动作（uuid → 动作），同一玩家最多一个。 */
    private val actions = ConcurrentHashMap<UUID, ActiveAction>()

    /**
     * 读条被打断的原因。
     *
     * 每个分支都带自己的原因，提示里直接写出来：站着不动也被打断时，
     * 能看出是移动判定、物品判定还是 GUI 判定误伤。
     */
    private enum class Interrupt(val reason: String) {
        OFFLINE("你已离线"),
        DEAD("你已倒下"),
        SLOT("切换了主手槽位"),
        ITEM_CHANGED("主手物品被换掉"),
        MOVED("移动过远"),
        GUI("打开了其它界面"),
    }

    private class ActiveAction(
        val type: ActionType,
        val startLocation: Location,
        val startSlot: Int,
        val startType: org.bukkit.Material,
        val startAmount: Int,
        /**
         * 起始物品的**身份**（见 [GunInventoryUtil.identityOf]）。
         *
         * 中断判定不能用 `ItemStack#isSimilar`：读条期间 [GunModel] 会把模型切成
         * `reload` / `bolt`，[GunNameplate] 也可能改写显示名 —— 这些都让 `isSimilar` 变成 false，
         * 于是**每一条读条都会被自己打断**。用实例身份判断才对应真正想表达的意思：同一件物品没被换掉。
         */
        val startIdentity: String,
        val totalTicks: Int,
        /**
         * 是否由箱子菜单按钮发起：只有这类动作会在关菜单时被回收。
         *
         * 由调用方**显式传入**。以前是「菜单打一个全局标记、下一个 timedAction 消费」，
         * 动作在起读条前提前 return 时标记会残留，之后玩家按 Q 换弹被当成菜单动作，关菜单时被误掐。
         */
        val fromMenu: Boolean,
        val onAbort: (() -> Unit)?,
    ) {
        var elapsed: Int = 0
        var task: PlatformExecutor.PlatformTask? = null
    }

    // ==================== 对外 ====================

    /**
     * 起一条读条。
     *
     * @param player 执行者
     * @param seconds 时长（秒），不足 1 tick 按 1 tick
     * @param onTick 每 tick 回调（progress = 0.0 ~ 1.0），可为空
     * @param onFinish 结算回调：**只有正常读完才会被调用**
     * @param type 动作种类（ActionBar / HUD 文案用）
     * @param reject 开跑前的前置校验：返回非空字符串表示「拒绝执行」，此时只发提示、不读条
     * @param fromMenu 是否由箱子菜单按钮发起（见 [cancelUnlessJustStarted]）
     * @param onAbort 没有正常结算时回调一次：被**中断**（移动 / 换物品 / 死亡 / GUI，带提示），
     *   或被新动作顶掉 / [cancel] 静默取消（不带提示）；[cancelAll] 关服时不回调
     * @return 是否真的起了读条（已有不可顶掉的动作、被 [reject] 拒绝或玩家离线时为 false，
     *   此时两个回调都不会被调用）
     */
    fun start(
        player: Player,
        seconds: Double,
        onTick: ((progress: Double) -> Unit)? = null,
        onFinish: () -> Unit,
        type: ActionType = ActionType.RELOAD,
        reject: (() -> String?)? = null,
        fromMenu: Boolean = false,
        onAbort: (() -> Unit)? = null,
    ): Boolean {
        actions[player.uniqueId]?.let { running ->
            if (running.type !in PREEMPTIBLE) {
                GunText.prompt(player, "<#E08A98>正在${running.type.label}，请等它完成")
                return false
            }
        }
        // 只读的检视动作可以被顶掉，旧动作不结算
        cancel(player)
        GunShoot.resetTrigger(player)
        if (!player.isOnline) return false

        reject?.invoke()?.let { reason ->
            GunText.prompt(player, reason)
            return false
        }

        // NaN 会让 roundToInt 直接抛异常（配置写坏时整个按键回调炸掉），按最短 1 tick 处理
        val totalTicks = if (seconds.isNaN()) 1 else (seconds * 20.0).roundToInt().coerceAtLeast(1)
        val startItem = player.inventory.itemInMainHand
        val action = ActiveAction(
            type = type,
            startLocation = player.location.clone(),
            startSlot = player.inventory.heldItemSlot,
            startType = startItem.type,
            startAmount = startItem.amount,
            startIdentity = GunInventoryUtil.identityOf(startItem),
            totalTicks = totalTicks,
            fromMenu = fromMenu,
            onAbort = onAbort,
        )
        actions[player.uniqueId] = action
        action.task = submit(period = 1, async = false) {
            tickAction(player, action, onTick, onFinish)
        }
        return true
    }

    /**
     * 打断并**不结算**玩家当前动作（不在读条时是空操作），同时停掉批量链。
     *
     * 静默取消也必须回调 `onAbort`：弹匣对话框靠它刷新剩余数量，批量压弹链靠它收尾
     * （否则「换弹 / 压弹被切栏打断」之后对话框会一直显示旧数字，链也不再继续）。
     * 与中断路径不同，这里不向玩家发「被打断」提示 —— 多数调用方（起新动作、关菜单、下线）
     * 自己会给出原因，或者根本不该有提示。
     */
    fun cancel(player: Player) {
        val action = actions.remove(player.uniqueId)
        action?.task?.cancel()
        action?.onAbort?.let { callback ->
            try {
                callback.invoke()
            } catch (e: Exception) {
                devLog { "[Gun] 读条取消回调异常（${action.type.label}）: ${e.message}" }
            }
        }
        // 新动作会打断旧动作，旧批量链也不能在读条结束后继续结算。
        MagLoadingService.cancelBulk(player)
    }

    /**
     * 关菜单时打断读条，但**刚起 [graceTicks] tick 内的读条不算**，且只回收菜单按钮发起的读条。
     *
     * 「点菜单按钮 → 关菜单 → 下一 tick 起读条」这条链上，关菜单事件可能和读条第一 tick
     * 落在同一 tick。此时无条件 [cancel] 会把刚起来的换弹 / 卸弹匣当场静默掐死。
     */
    fun cancelUnlessJustStarted(player: Player, graceTicks: Int = MENU_CLOSE_GRACE_TICKS) {
        val action = actions[player.uniqueId] ?: return
        // 只回收「菜单按钮发起」的动作：Q 键换弹与菜单毫无关系，关菜单不该把它静默掐掉。
        if (!action.fromMenu) return
        if (action.elapsed <= graceTicks) return
        cancel(player)
    }

    /** 打断全部玩家的动作（关服 / 卸载插件）。 */
    fun cancelAll() {
        for (uuid in ArrayList(actions.keys)) {
            actions.remove(uuid)?.task?.cancel()
        }
        actions.clear()
        MagLoadingService.cancelAllBulk()
    }

    /** 是否正在读条。 */
    fun isBusy(player: Player): Boolean = actions.containsKey(player.uniqueId)

    /** 当前动作快照（HUD / 菜单状态行用），没有动作返回 null。 */
    fun snapshot(player: Player): ActionSnapshot? {
        val action = actions[player.uniqueId] ?: return null
        val progress = progressOf(action)
        return ActionSnapshot(action.type, progress, (progress * 100.0).roundToInt())
    }

    /** 进度条文本（ActionBar 与 HUD 共用，避免两处样式不一致导致闪烁感）。 */
    fun progressText(type: ActionType, progress: Double): String {
        val p = progress.coerceIn(0.0, 1.0)
        val percent = (p * 100.0).roundToInt()
        return "<gray>${type.label}中 ${progressBar(p)}<gray> $percent%"
    }

    // ==================== 内部 ====================

    private fun progressOf(action: ActiveAction): Double {
        if (action.totalTicks <= 0) return 1.0
        return (action.elapsed.toDouble() / action.totalTicks).coerceIn(0.0, 1.0)
    }

    private fun progressBar(progress: Double): String {
        val filled = (progress * BAR_SEGMENTS).roundToInt().coerceIn(0, BAR_SEGMENTS)
        return buildString {
            append("<#8FD4A6>")
            append("▋".repeat(filled))
            append("</#8FD4A6><#5C6B7A>")
            append("▋".repeat(BAR_SEGMENTS - filled))
            append("</#5C6B7A>")
        }
    }

    private fun tickAction(
        player: Player,
        action: ActiveAction,
        onTick: ((Double) -> Unit)?,
        onFinish: () -> Unit,
    ) {
        // 已被别的动作顶掉 / 被 cancel：静默收掉自己这个计时器
        if (actions[player.uniqueId] !== action) {
            action.task?.cancel()
            return
        }

        interruptOf(player, action)?.let {
            abort(player, action, it)
            return
        }

        action.elapsed++
        val progress = progressOf(action)
        try {
            onTick?.invoke(progress)
        } catch (e: Exception) {
            devLog { "[Gun] 读条 onTick 异常（${action.type.label}）: ${e.message}" }
        }
        // 进度是**连续反馈**，必须留在 ActionBar，不能走副标题（那是给一次性提示用的）。
        // 主手是枪时由 [GunHud] 把「热量段」换成同一份 progressText 一起渲染，这里不重复写。
        if (GunRegistry.gunOf(player.inventory.itemInMainHand) == null) {
            sendProgress(player, progressText(action.type, progress))
        }

        if (action.elapsed < action.totalTicks) return

        // 正常读完：先从表里摘掉，再结算，避免结算里再开动作时把自己顶掉
        if (actions[player.uniqueId] !== action) return
        actions.remove(player.uniqueId)
        action.task?.cancel()
        try {
            onFinish()
        } catch (e: Exception) {
            devLog { "[Gun] 读条结算异常（${action.type.label}）: ${e.message}" }
        }
    }

    /** 本 tick 是否该中断；null = 继续。 */
    private fun interruptOf(player: Player, action: ActiveAction): Interrupt? {
        if (!player.isOnline) return Interrupt.OFFLINE
        if (player.isDead) return Interrupt.DEAD
        if (player.inventory.heldItemSlot != action.startSlot) return Interrupt.SLOT
        val currentItem = player.inventory.itemInMainHand
        // 只用「种类 + 数量 + 实例身份」判断换没换物品：读条期间模型会切成 reload / bolt、
        // 名称会被 GunNameplate 改写，拿 isSimilar 比会把每一条读条都判成被换掉。
        if (currentItem.type != action.startType || currentItem.amount != action.startAmount) {
            return Interrupt.ITEM_CHANGED
        }
        // 严格比较：起读条前需要绑定的物品都已经生成过身份，空身份不再「当作同一件」放行。
        if (GunInventoryUtil.identityOf(currentItem) != action.startIdentity) return Interrupt.ITEM_CHANGED
        if (exceedsHorizontalDistance(action.startLocation, player.location, interruptDistance())) {
            return Interrupt.MOVED
        }
        // 刚起读条的前 [GUI_GRACE_TICKS] tick 不判 GUI：从菜单点按钮起读条时，
        // 「关掉旧界面」与「读条第一 tick」在部分服务端/版本上会差半拍到一拍。
        if (action.elapsed >= GUI_GRACE_TICKS && hasForeignGuiOpen(player)) return Interrupt.GUI
        return null
    }

    private fun abort(player: Player, action: ActiveAction, interrupt: Interrupt) {
        if (actions[player.uniqueId] !== action) return
        actions.remove(player.uniqueId)
        action.task?.cancel()
        // 服务端日志留一条：玩家报「一换弹就被打断」时，这里能直接看出是哪个判定误伤。
        devLog {
            "[Gun] 读条被打断: type=${action.type.name}, reason=${interrupt.name}, " +
                "player=${player.name}, elapsed=${action.elapsed}/${action.totalTicks}" +
                if (interrupt == Interrupt.GUI) ", gui=${describeOpenGui(player)}" else ""
        }
        if (player.isOnline) {
            GunText.prompt(player, "<#E08A98>${action.type.label}被打断 <#6E7A8C>· ${interrupt.reason}")
        }
        // 中断也要通知调用方：对话框靠它刷新数字，批量链靠它收尾（否则 onStopped 永远等不到）。
        try {
            action.onAbort?.invoke()
        } catch (e: Exception) {
            devLog { "[Gun] 读条中断回调异常（${action.type.label}）: ${e.message}" }
        }
    }

    /** 当前打开的界面是什么（只用于日志定位「打开了其它界面」到底是哪个界面）。 */
    private fun describeOpenGui(player: Player): String {
        return try {
            val view = player.openInventory
            val holder = view.topInventory.holder
            val holderName = holder?.let { it::class.java.simpleName } ?: "null"
            "${view.type}/holder=$holderName/size=${view.topInventory.size}"
        } catch (_: Exception) {
            "unknown"
        }
    }

    private fun interruptDistance(): Double = GunSettings.magazine.interruptDistance.coerceAtLeast(0.0)

    /**
     * 是否打开了「别人的」GUI。
     *
     * 下面这些**不算**打断，因为读条本来就该在它们开着的时候跑：
     * - 我们自己的箱子菜单（`CTGunMenuHolder`）：弹匣菜单的压弹 / 退弹就在菜单开着时读条；
     * - 玩家自己的背包 / 创造模式物品栏（`topInventory.holder is HumanEntity`）；
     * - 我们自己的**原生对话框**（[GunDialogSessions]）。
     *
     * 除此之外任何容器（箱子、工作台、铁砧……）都会中断读条。
     */
    private fun hasForeignGuiOpen(player: Player): Boolean {
        return try {
            val view = player.openInventory
            val holder = view.topInventory.holder
            when {
                holder is CTGunMenuHolder -> false
                holder is org.bukkit.entity.HumanEntity -> false
                GunDialogSessions.isShown(player) -> false
                else -> view.type != InventoryType.CRAFTING && view.type != InventoryType.CREATIVE
            }
        } catch (_: Exception) {
            false
        }
    }

    /** 连续进度 → ActionBar（与 [GunHud] 同一通道、同一份文案）。 */
    private fun sendProgress(player: Player, message: String) {
        try {
            (player as Audience).sendActionBar(mmUtil.deserialize(message.legacyToMiniMessage()))
        } catch (e: Exception) {
            devLog { "[Gun] 发送读条进度失败: ${e.message}" }
        }
    }
}

/**
 * 「是否走开了」的统一判定（读条中断与弹匣菜单的压弹 / 退弹模式共用）。
 *
 * - **先判世界**：换了世界无论阈值多少都算走开（以前阈值 <= 0 时直接 return，换世界检查走不到）；
 * - 阈值 <= 0 视为不限制距离；
 * - **只算水平位移**：三维距离会把「原地起跳」「上下台阶」都算成移动
 *   （一次跳跃 Y 就有 1.2 格），玩家站着不动、只是跳了一下，读条就判「移动过远」。
 */
internal fun exceedsHorizontalDistance(start: Location, now: Location, limit: Double): Boolean {
    if (now.world != start.world) return true
    if (limit <= 0.0) return false
    return try {
        val dx = now.x - start.x
        val dz = now.z - start.z
        dx * dx + dz * dz > limit * limit
    } catch (_: Exception) {
        false
    }
}
