package io.github.zzzyyylllty.chotentech.feature.gun

import io.github.zzzyyylllty.chotentech.listener.syncSprintFood
import io.papermc.paper.datacomponent.DataComponentTypes
import io.papermc.paper.datacomponent.item.SwingAnimation
import io.github.zzzyyylllty.chotentech.data.HandStamina
import io.github.zzzyyylllty.chotentech.data.getData
import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack
import taboolib.common.platform.function.submit
import taboolib.common.platform.service.PlatformExecutor

/**
 * 单个玩家的枪械运行时状态（只在内存里，不落盘；挂在 [PlayerGunSession.state] 上）。
 *
 * - [drawing] / [drawTicks]：举枪进度，`drawTicks <= 0` 才算举枪完成
 * - [ads] / [adsTicks]：瞄准状态与进入 ADS 后的 tick 数。**[ads] 是 ADS 的唯一真值**，
 *   缩放与移速修饰符都只是它的副作用（见 [GunAim.setAds]）
 * - [lastShotTick]：上一发的世界 tick（射速闸门用）
 * - [shotIndex]：连续射击序号（后坐/抖动曲线用，停火 `reset-seconds` 后归零）
 * - [lastShotAt]：上一发的世界 tick（判断是否停火 + P3 的「延迟回中」）
 * - [recoilPitch] / [recoilYaw]：**当前尚未回中的后坐偏移**（度，正 pitch = 视角上抬）
 * - [recoilVelP] / [recoilVelY]：后坐速度（度/tick）
 * - [jammedUntil]：卡壳结束时间戳（毫秒，0=没卡）
 * - [meleeLastTick]：**P3** 损坏近战上一次命中的世界 tick（冷却闸门；0=从未命中）
 */
data class PlayerGunState(
    var drawing: Boolean = false,
    var drawTicks: Int = 0,
    var drawTotalTicks: Int = 0,
    /** 本次持枪是否已经走过一次出枪读条（防止 tick 与切栏事件各扣一次体力）。 */
    var drawApplied: Boolean = false,
    var ads: Boolean = false,
    var adsTicks: Int = 0,
    /** 按住右键的续期截止时间戳（毫秒）；超时视为松手，自动退出瞄准。 */
    var adsHoldUntilMs: Long = 0L,
    var lastShotTick: Long = 0L,
    /**
     * 上一发成功的**墙钟时间**（毫秒）。
     *
     * 射速、停火重置、后坐延迟回中、模型 SHOOT 残留全都用这个，**不用 `world.fullTime`**：
     * 服务器 `/tick freeze`（或某些 fork / 冻结世界的插件）会让 `fullTime` 完全不走，
     * 用世界 tick 做冷却的闸门就永远解不开 —— 表现正是「只能打一发，切枪才能再打一发」。
     */
    var lastShotMs: Long = 0L,
    var shotModelTicks: Int = 0,
    var shotIndex: Int = 0,
    var lastShotAt: Long = 0L,
    var recoilPitch: Double = 0.0,
    var recoilYaw: Double = 0.0,
    var recoilVelP: Double = 0.0,
    var recoilVelY: Double = 0.0,
    var jammedUntil: Long = 0L,
    var meleeLastTick: Long = 0L,
    /** 枪托近战上次命中的**墙钟时间**（毫秒）；理由同 [lastShotMs]。 */
    var meleeLastMs: Long = 0L,
    /** 点射剩余尝试发数；每发仍走完整射击闸门。 */
    var burstRemaining: Int = 0,
    /** 当前枪械的全自动开关，由左键单击切换。 */
    var autoFiring: Boolean = false,
    /**
     * 上一次开火被拒的原因（`draw / busy / jam / rate / stamina /
     * ammo / caliber / write`，成功时清空为 `fired`）。
     *
     * 「只能打一发」「按了没反应」这类问题，靠它一眼定位是哪道闸门 ——
     * 之前所有闸门都是静默 return，只能靠猜。
     */
    var lastShotResult: String = "",
    /** 上一次开火被拒时的世界 tick（用来判断「现在是不是还在冷却」）。 */
    var lastShotResultTick: Long = 0L,
)

/** 每 tick 只读的手持枪识别快照；ItemStack 仅供读取，不能在缓存副本上另写 NBT。 */
data class HeldGunSnapshot(
    val item: ItemStack,
    val gun: GunData,
    /** 本 tick 读到的枪械 NBT 快照（tick 内各子系统共用，避免重复解析）。 */
    val gunState: GunState? = null,
)

/**
 * 一个 tick 内主手枪械的「读一次、写一次」帧。
 *
 * - [gunState]：本 tick **唯一一次** NBT 解析的结果；子系统改写后由 [writeState] 同步更新，
 *   后面的子系统永远基于最新值继续改，不会用旧快照把前一个子系统的写入覆盖掉。
 * - 子系统只改 [item]、标脏，**不**各自 `setItemInMainHand`；tick 末尾由 [flush] 统一写回一次
 *   （以前冷却、模型、名称、入水各写一次，同一 tick 最多 4 次整物品同步包）。
 * - [busy]：读条中。热量落盘 / 名称 / 入水都不写物品（读条收尾会拿自己的快照写回，插一手会互相覆盖）；
 *   **模型例外** —— reload / bolt 模型只在读条期间存在，且它只改模型组件、不碰枪械 NBT。
 */
class HeldFrame(
    val player: Player,
    val item: ItemStack,
    val gun: GunData,
    var gunState: GunState,
    val busy: Boolean,
    /** 建帧时会话记录的已应用模型（见 [GunModel.tick]）。 */
    val modelAtStart: GunModel.Appearance? = null,
) {
    var dirty: Boolean = false
        private set

    /** 把新的枪械状态写进 [item]（不写回主手）；成功则更新快照并标脏。 */
    fun writeState(next: GunState): Boolean {
        if (!GunInstance.write(item, next)) return false
        gunState = next
        dirty = true
        return true
    }

    /** 非枪械 NBT 的物品改动（模型 / 名称）后调用。 */
    fun markDirty() {
        dirty = true
    }

    /** 本 tick 唯一的主手写回出口。 */
    fun flush() {
        if (!dirty) return
        dirty = false
        try {
            player.inventory.setItemInMainHand(item)
        } catch (_: Exception) {
        }
    }
}

/**
 * 枪械全局 1 tick 循环 + 玩家会话的生命周期（调度中心）。
 *
 * 这个类是**唯一**允许主线程驱动枪械运行时的地方：
 * 后坐回中、举枪/ADS 计时、射击序号归零、热量冷却、曳光与弹道推进、HUD 刷新
 * 全都挂在 [submit] 的 `period = 1, async = false` 任务里，所有 Bukkit API 调用都在主线程。
 *
 * 具体逻辑拆在：
 * - [GunHeatTracker]：热量镜像 / 冷却 / 档位；
 * - [GunRecoil]：后坐回中与视角施加；
 * - [PlayerGunSession]：每玩家的全部运行时数据（一次 remove 清干净）。
 */
object GunStateManager {

    private var task: PlatformExecutor.PlatformTask? = null

    private var tickCounter: Long = 0L

    /** HUD 刷新间隔（tick）。 */
    private const val HUD_INTERVAL = 5L

    // ==================== 生命周期 ====================

    /** 启动 1 tick 循环（重复调用是安全的）。 */
    fun start() {
        if (task != null) return
        task = submit(period = 1, async = false) { tick() }
    }

    /** 停止循环并清空所有玩家状态（关服 / 卸载插件时调用）。 */
    fun stop() {
        task?.cancel()
        task = null
        // 清表前逐玩家还原后坐、ADS 与模型，避免卸载后视角永久停在后坐位置。
        try {
            for (player in Bukkit.getOnlinePlayers()) {
                try {
                    releasePlayer(player)
                } catch (_: Exception) {
                }
            }
        } catch (_: Exception) {
        }
        PlayerGunSessions.clear()
        GunNameplate.clear()
        GunModel.clear()
        ThermalManager.clearAll()
        // 读条动作（换弹 / 压弹 / 检视……）也必须一起停，否则关服时还在往物品写 NBT
        GunAction.cancelAll()
        GunDialogSessions.clear()
    }

    /** 取（必要时创建）玩家状态。 */
    fun state(player: Player): PlayerGunState {
        val session = PlayerGunSessions.of(player)
        return session.state ?: PlayerGunState().also { session.state = it }
    }

    /** 只取已存在的状态（不存在返回 null，用于不想创建状态的只读路径）。 */
    fun existing(player: Player): PlayerGunState? = PlayerGunSessions.peek(player)?.state

    /** 最近一次观察到的主手枪身份（切栏 / 丢弃判定用；没有返回 null）。 */
    fun heldIdentity(player: Player): HeldGunIdentity? = PlayerGunSessions.peek(player)?.identity

    /**
     * 清空玩家状态（切枪 / 死亡 / 退出 / 换世界）。
     *
     * 残留的后坐偏移会以**相对角度**还回视角（[GunRecoil.restoreView]）：
     * 只在客户端当前朝向上叠加反向增量，不会覆盖玩家这期间自己转过的视角，
     * 所以不会出现以前绝对角度时代的「切枪视角回弹」，同时准星回到开火前的落点。
     * 与 [stop] 的行为一致。
     *
     * 顺序很重要：**先**还原（退出瞄准 / 视野 / 移速 / 把模型写回 general）**再**删会话 ——
     * 还原逻辑要读会话里的 ADS / 缩放 / 已应用模型，删掉之后再还原就全是空操作。
     */
    fun clear(player: Player, stowDisplay: Boolean = false, switchingHotbar: Boolean = false) {
        // 读条动作（换弹 / 压弹 / 卸弹匣……）不能跨状态清理继续结算：
        // 切枪 / 死亡 / 退出 / 换世界都必须把它掐掉，否则会往已经换掉的物品上写 NBT。
        GunAction.cancel(player)
        // 「我们自己的对话框开着」的登记也属于「这次持枪期间」，跟着状态一起作废。
        GunDialogSessions.forget(player)
        GunShoot.resetTrigger(player)
        ThermalManager.clear(player)
        // 状态清空后主手就不算「持枪」了，网络线程的过滤表要同步（否则切栏后下一 tick 前还能收包）
        GunPacketInput.setArmed(player.uniqueId, false)
        val state = existing(player)
        val wasBlockingSprint = state != null && (state.drawTicks > 0 || state.ads)
        releasePlayer(player, stowDisplay, switchingHotbar)
        PlayerGunSessions.remove(player)
        if (wasBlockingSprint) syncSprintFood(player)
    }

    /** 下线：清状态。 */
    fun forget(player: Player) {
        clear(player)
        GunHud.forgetInspection(player)
    }

    /** 还原玩家身上的全部副作用（不删会话）。 */
    private fun releasePlayer(player: Player, stowDisplay: Boolean = false, switchingHotbar: Boolean = false) {
        val session = PlayerGunSessions.peek(player)
        // 读条期间只在内存里冷却的热量，补写回那把枪（读条已在 clear 开头被掐掉）
        if (session != null && player.isOnline) GunHeatTracker.persistPending(player, session)
        try {
            if (player.isOnline) {
                session?.state?.let { GunRecoil.restoreView(player, it) }
                GunAim.reset(player, stowDisplay, switchingHotbar)
            }
        } catch (_: Exception) {
        }
    }

    /** 清除全部玩家的状态（重载 / 关服用）。 */
    fun clearAll() {
        // 在线玩家逐个走 clear：读条 / 对话框 / 视角 / 模型都要还原
        for (player in Bukkit.getOnlinePlayers()) {
            clear(player)
            GunDisplayView.restoreHotbar(player)
        }
        PlayerGunSessions.clear()
        GunDialogSessions.clear()
        GunNameplate.clear()
        GunModel.clear()
        GunPrompt.clearAll()
        ThermalManager.clearAll()
    }

    // ==================== 对外查询 ====================

    /** HUD 与开火后热量同步共用的只读手持快照；尚未经过首轮 tick 时返回 null。 */
    fun heldGunSnapshot(player: Player): HeldGunSnapshot? = PlayerGunSessions.peek(player)?.held

    /**
     * 手持枪械且 `stamina.regen-pause-when-armed: true` 时，手部体力**暂停自然恢复**。
     *
     * 由 `listener/onFoodTimer.kt` 每 tick 调用。
     */
    fun shouldPauseHandStaminaRegen(player: Player): Boolean {
        if (!GunSettings.stamina.regPause) return false
        return PlayerGunSessions.peek(player)?.held != null
    }

    /** 最新热量（含尚未落盘的亚整数冷却）。转发到 [GunHeatTracker.currentHeat]。 */
    fun currentHeat(player: Player, gun: GunData, state: GunState): Double =
        GunHeatTracker.currentHeat(player, gun, state)

    /** 开火后同步热量镜像与档位。转发到 [GunHeatTracker.noteHeat]。 */
    fun noteHeat(player: Player, heat: Double) = GunHeatTracker.noteHeat(player, heat)

    // ==================== 1 tick 循环 ====================

    /**
     * 入水打湿：把主手与副手的枪各打上 [GunState.wetJam] 标记。
     *
     * 副手本身不参与开火（`GunListener` 直接忽略 `OFF_HAND`），但同样会被打湿：
     * 之后把副手那把换到主手，第一枪照样卡壳。
     * 主手走 [frame]（统一写回、读条中不动）；副手不属于帧，单独写。
     */
    private fun wetHeldGuns(player: Player, frame: HeldFrame?) {
        if (frame != null && !frame.busy && !frame.gunState.wetJam) {
            frame.writeState(frame.gunState.copy(wetJam = true))
        }
        val off = player.inventory.itemInOffHand
        val gun = GunRegistry.gunOf(off) ?: return
        val state = GunInstance.readEnsured(off, gun) ?: return
        if (state.wetJam) return
        if (GunInstance.write(off, state.copy(wetJam = true))) {
            try {
                player.inventory.setItemInOffHand(off)
            } catch (_: Exception) {
            }
        }
    }

    private fun tick() {
        tickCounter++

        // 弹道 / 曳光（独立于玩家状态，先推进）
        GunBallistics.tick()

        val updateHud = tickCounter % HUD_INTERVAL == 0L

        for (player in Bukkit.getOnlinePlayers()) {
            try {
                tickPlayer(player, updateHud)
            } catch (_: Exception) {
                // 单个玩家出错不能打断整个循环
            }
        }
    }

    private fun tickPlayer(player: Player, updateHud: Boolean) {
        // 死亡界面期间不建会话：死亡事件刚清过状态，这里要是继续跑，
        // 保留背包时会在「死着」的时候把出枪读条走完（还扣体力），复活后就能直接开火。
        // 复活后的第一 tick 重新按「首次持枪」走出枪。
        if (player.isDead) return
        GunDisplayView.prepareHotbar(player)
        GunDisplayView.tickStow(player)
        var held = player.inventory.itemInMainHand
        val gun = GunRegistry.gunOf(held)
        var updatedHeld = false
        if (gun?.id == GunModel.AR556_ID && held.type == Material.CROSSBOW) {
            // 原版客户端会预测弩的使用姿势。换基材时保留已有物品组件及枪械实例数据。
            val converted = held.withType(Material.IRON_HOE)
            converted.resetData(DataComponentTypes.CHARGED_PROJECTILES)
            if (GunRegistry.gunOf(converted)?.id == gun.id && GunInstance.read(converted) == GunInstance.read(held)) {
                held = converted
                updatedHeld = true
            }
        }
        // 本 tick 唯一一次枪械 NBT 解析
        val gunState = if (gun != null) GunInstance.readEnsured(held, gun) else null
        if (gun?.id == GunModel.AR556_ID && gunState != null) {
            val hasNoSwing = held.getData(DataComponentTypes.SWING_ANIMATION)?.type() == SwingAnimation.Animation.NONE
            if (gunState.durability > 0.0 && !hasNoSwing) {
                held.setData(DataComponentTypes.SWING_ANIMATION,
                    SwingAnimation.swingAnimation().type(SwingAnimation.Animation.NONE).duration(6).build())
                updatedHeld = true
            } else if (gunState.durability <= 0.0 && hasNoSwing) {
                held.resetData(DataComponentTypes.SWING_ANIMATION)
                updatedHeld = true
            }
        }
        if (updatedHeld) player.inventory.setItemInMainHand(held)

        var session: PlayerGunSession?
        var frame: HeldFrame? = null
        if (gun == null || gunState == null) {
            GunHud.clearHeat(player)
            session = PlayerGunSessions.peek(player)
            if (session != null) {
                session.held = null
                // 枪离开了主手（背包里拖走 / 被插件拿走）：把它的模型写回 general，
                // 否则那把枪会带着 aiming / reload 模型躺在背包里。identity 刻意保留（见其文档）。
                if (session.appliedModel != null) GunModel.release(player)
                session.heatMirror = null
                session.heatTier = null
            }
        } else {
            session = PlayerGunSessions.of(player)
            val identity = HeldGunIdentity(gun.id, gunState.instanceId)
            val previous = session.identity
            if (previous != identity) {
                if (previous != null) {
                    // 同一槽位里换了另一把枪（背包里拖换 / 插件塞物品）：走与切栏完全一致的流程，
                    // 清旧状态（含 ADS 退出、旧枪模型复位）+ 重新出枪（扣体力、出枪读条）。
                    // 以前这里只清热量镜像，新枪可以跳过出枪时间立即开火。
                    clear(player)
                    session = PlayerGunSessions.of(player)
                    session.identity = identity
                    GunAim.beginDraw(player, gun)
                } else {
                    session.identity = identity
                }
            }
            session.held = HeldGunSnapshot(held, gun, gunState)
            frame = HeldFrame(player, held, gun, gunState, GunAction.isBusy(player), session.appliedModel)
        }

        player.getData()?.let { HandStamina.tickRegen(player, it) }
        val everySecond = tickCounter % 20L == 0L
        if (everySecond) {
            // ADS 与护甲移速共用 GunAim 的唯一写入口；每秒刷新以跟随穿脱和耐久变化。
            GunAim.refreshWalkSpeed(player)
            // 基地 / 安全世界 / 创造观察者里手部体力恒满：每秒兜一次底，
            // 同时清除进入无限体力区前的恢复计时。
            io.github.zzzyyylllty.chotentech.data.HandStamina.refillIfUnlimited(player)
        }

        val state = if (frame != null) state(player) else session?.state
        if (state == null) {
            if (everySecond && GunEnvironment.shouldWet(player)) wetHeldGuns(player, null)
            return
        }
        val activeSession = session ?: return
        // 位移采样（散布的「移动中」判定）：每个持枪 tick 采一次
        activeSession.trackMovement(player)

        // 1) 后坐回中并施加到视角
        GunRecoil.tick(player, state)

        // 2) 出枪 / 瞄准计时
        if (state.drawTicks > 0) {
            state.drawTicks--
            if (state.drawTicks <= 0) {
                state.drawing = false
                syncSprintFood(player)
            }
        } else if (!state.drawing && !state.drawApplied && frame != null) {
            // 首次持枪（上线 / 登录 / 物品被插件直接塞到手上）也要走一遍出枪读条，
            // 否则「出枪时间」只在切栏时生效，登录后可以立刻开火。
            // 不在这里提示：体力不足时本分支每 tick 都会重试，提示交给开火 / 瞄准 / 切栏入口
            // （以前 1.5 秒一条「体力不足」副标题，持枪回不了体力时会一直刷屏、盖掉别的标题）。
            if (GunAim.beginDraw(player, frame.gun, notify = false)) {
                state.drawApplied = true
            }
        }
        if (state.adsTicks < Int.MAX_VALUE) state.adsTicks++
        // 按住右键才算瞄准：松手后超时自动退出（客户端不再续期）
        if (state.ads) GunAim.tickHold(player, frame != null)
        // ADS 对账：真值是 state.ads，缩放只是副作用；不一致时以真值为准立刻还原
        if (!state.ads && GunZoom.isZooming(player)) GunZoom.clear(player)
        ThermalManager.tick(player, state, held, frame != null)

        // 3) 停火一段时间后射击序号归零（后坐曲线重新开始）
        //    用墙钟：世界 tick 可能被 `/tick freeze` 冻住，用 tick 判「停火」会永远不归零。
        //    窗口还要 ≥ 两倍射速间隔，否则射速慢的枪每发都算「重新开始」，
        //    recoil/shake 的多关键帧曲线永远只用到第一帧（手感是平的）。
        if (state.shotIndex > 0) {
            val resetMs = resetWindowMs(player, activeSession, state, frame)
            val since = System.currentTimeMillis() - state.lastShotMs
            if (state.lastShotMs > 0L && since > resetMs) {
                state.shotIndex = 0
            }
        }

        if (frame != null) {
            // 4) 热量冷却（只在跨整数 / 跨档位时落盘）
            GunHeatTracker.tick(player, activeSession, frame)
            GunHud.updateTemperature(player, frame.gun, frame.gunState)
            tickHoldStamina(player, state)
            // 5) 多状态模型：只在状态或动画姿势变化时改物品。
            GunModel.tick(player, activeSession, frame)
            // 6) 耐久写进物品名称：按 HUD 间隔兜底刷新（内部做变更检测，没变就不改物品）
            if (updateHud && !frame.busy) GunNameplate.renderInto(player, frame)
        }
        // 入水打湿：完全浸没时每秒给主手 / 副手的枪打一次标记。
        // 只在「已浸没且层级允许」时写 NBT，且标记已存在就跳过，正常不会反复写。
        if (everySecond && GunEnvironment.shouldWet(player)) wetHeldGuns(player, frame)

        // 本 tick 唯一的主手写回
        frame?.flush()

        // 先完成枪械实例与热量校验，再推进持续射击，避免同槽换枪后多打一 tick。
        // tickFire 属于 GunShoot，内部仍会自己读一次 fireMode（见回报中的建议）。
        if (frame != null) GunShoot.tickFire(player, held, frame.gun) else GunShoot.resetTrigger(player)

        // 复用主手快照；刚拿枪时清空此前留在客户端的 ActionBar。
        if (GunPacketInput.setArmed(player.uniqueId, frame != null) && frame != null) {
            player.sendActionBar(net.kyori.adventure.text.Component.empty())
        }
    }

    /**
     * 连发序号归零窗口：用**含配件 + 环境修正**的属性算（与开火时的射速一致）。
     *
     * 属性快照要读配件 NBT，所以每开一枪只算一次，缓存在会话里。
     */
    private fun activeEnv(player: Player, session: PlayerGunSession) = session.environment(player)

    private fun resetWindowMs(
        player: Player,
        session: PlayerGunSession,
        state: PlayerGunState,
        frame: HeldFrame?,
    ): Long {
        if (session.resetMsShotMs == state.lastShotMs && session.resetMs > 0L) return session.resetMs
        val gun = frame?.gun
        val effective = if (frame != null && gun != null) {
            try {
                GunShoot.effectiveGunFor(player, gun, frame.item, activeEnv(player, session))
            } catch (_: Exception) {
                gun
            }
        } else {
            null
        }
        val ms = GunShoot.effectiveResetMs(effective)
        session.resetMsShotMs = state.lastShotMs
        session.resetMs = ms
        return ms
    }

    // ==================== 手部体力（瞄准持续消耗） ====================

    private fun tickHoldStamina(player: Player, state: PlayerGunState) {
        if (!state.ads) return
        val perTick = GunSettings.stamina.holdCostPerSecond * GunSettings.stamina.adsMultiplier / 20.0 *
            (1.0 + io.github.zzzyyylllty.chotentech.function.body.BodyHealthManager.armPenalties(player).aim)
        if (perTick <= 0.0) return
        val data = player.getData() ?: return
        if (data.handStamina <= 0.0) {
            // 体力耗尽自动退出瞄准
            GunAim.setAds(player, false)
            sendActionBar(player, "<#E08A98>手部体力耗尽，已退出瞄准")
            return
        }
        // 统一走 HandStamina.spend：瞄准期间每 tick 都在消耗，所以「最后一次消耗」会一直往后推，
        // 松手后自然要等满 stamina.regen-delay-seconds（默认 1 秒）才开始回体力。
        io.github.zzzyyylllty.chotentech.data.HandStamina.spend(player, data, perTick)
    }

    // ==================== 文本 ====================

    private fun sendActionBar(player: Player, message: String) {
        try {
            GunPrompt.show(player, message)
        } catch (_: Exception) {
        }
    }
}
