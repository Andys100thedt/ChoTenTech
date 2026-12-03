package io.github.zzzyyylllty.chotentech.feature.gun

import com.github.retrooper.packetevents.PacketEvents
import com.github.retrooper.packetevents.event.PacketListener
import com.github.retrooper.packetevents.event.PacketListenerPriority
import com.github.retrooper.packetevents.event.PacketListenerCommon
import com.github.retrooper.packetevents.event.PacketReceiveEvent
import com.github.retrooper.packetevents.protocol.packettype.PacketType
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientInteractEntity
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerDigging
import org.bukkit.Bukkit
import org.bukkit.entity.Player
import taboolib.common.platform.function.submit
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** 左键按住/松开数据包入口。回调只采集信号，所有物品操作统一切回主线程。 */
object GunPacketInput : PacketListener {
    private var registered = false
    private var registeredListener: PacketListenerCommon? = null

    /**
     * 每 50ms（≈1 tick）允许转发的信号数上限。
     *
     * `ANIMATION` 是客户端可控的高频包（挥臂动画，原版里随手一动就发），
     * 而 [dispatch] 每次都要往主线程排一个任务。没有任何限流时，恶意客户端
     * 每 tick 发几百个包就等于往主线程塞几百个任务 —— 既是主线程 DoS，
     * 也可能被用来抢射速（[GunShoot.onPacketTrigger] 的冷却判断在任务里才做）。
     *
     * 正常玩家人手点击上限约 20 次/秒（= 1 次/tick），连点器也就 15~20/tick，
     * 这里给 8 是「正常操作碰不到、异常洪泛立刻被削」的折中。
     *
     * ⚠️ 时间基准用 [System.nanoTime] 而**不是** `Bukkit.getCurrentTick()`：
     * `onPacketReceive` 跑在 packetevents 的网络线程上，`getCurrentTick()` 并非
     * 线程安全 API，跨线程读可能拿到不一致的值。nanoTime 单调且与线程无关。
     */
    private const val SIGNAL_WINDOW_NANOS = 50_000_000L
    private const val SIGNALS_PER_WINDOW = 8

    /** uuid → 窗口起点（纳秒）。 */
    private val windowStart = ConcurrentHashMap<UUID, Long>()

    /** uuid → 本窗口已转发信号数。 */
    private val windowUsed = ConcurrentHashMap<UUID, Int>()

    /** 记录被丢弃的信号数，便于排查「是不是限流太紧」。 */
    private val dropped = ConcurrentHashMap<UUID, Long>()

    /**
     * 当前主手拿着枪的玩家（由 [GunStateManager] 每 tick 维护）。
     *
     * 网络线程**不能**调 `Bukkit.getPlayer`（非线程安全 API）。改动前每个挥臂包都会
     * 在 netty 线程查一次玩家、再往主线程排一个任务 —— 没拿枪的玩家（占绝大多数）也在排。
     * 现在先用这张表过滤，非持枪玩家零开销，主线程也不用处理无用任务。
     */
    private val armed = ConcurrentHashMap.newKeySet<UUID>()

    /**
     * 「下一个挥臂包不是左键」的标记：uuid → 置位时刻（纳秒）。
     *
     * 客户端在**右键交互成功**（开门 / 开箱子 / 锄地预测 / 右键实体）和**按 Q 丢弃**之后
     * 也会立刻补发一个 `ANIMATION`（挥臂）包。以前它一律被当成左键 PRESS：
     * AUTO 模式下右键开个门、按 Q 换弹都会凭空续上一段自动射击。
     * CraftBukkit 对右键用 `firedInteract` 做了同样的过滤，这里补上包层这一份。
     *
     * 标记只对**紧跟着**的那个挥臂包生效：中间来了任何别的包（移动 / tick 结束……）就作废，
     * 再加一个很短的时间上限，避免右键按住期间把真正的左键吞掉。
     */
    private const val SWING_SUPPRESS_NANOS = 50_000_000L
    private val suppressNextSwing = ConcurrentHashMap<UUID, Long>()

    fun setArmed(uuid: UUID, holding: Boolean) {
        if (holding) armed.add(uuid) else armed.remove(uuid)
    }

    fun droppedCount(player: Player): Long = dropped[player.uniqueId] ?: 0L

    fun isRegistered(): Boolean = registered

    fun register() {
        if (registered) return
        if (Bukkit.getPluginManager().getPlugin("packetevents") == null) {
            // 以前这里是静默 return：packetevents 是软依赖，比本插件晚加载（或首次重载后才启用）
            // 时 AUTO / BURST 会退化成单发，玩家和服主完全查不到原因。重载路径会再调一次。
            io.github.zzzyyylllty.chotentech.util.devLog(
                "[Gun] packetevents 未安装/未加载，左键按住连发（AUTO/BURST）不可用",
            )
            return
        }
        registeredListener = this.asAbstract(PacketListenerPriority.NORMAL)
        PacketEvents.getAPI().eventManager.registerListener(registeredListener!!)
        registered = true
    }

    fun shutdown() {
        registeredListener?.let { PacketEvents.getAPI().eventManager.unregisterListener(it) }
        registeredListener = null
        registered = false
    }

    override fun onPacketReceive(event: PacketReceiveEvent) {
        val uuid = event.user.uuid ?: return
        // 主手不是枪的玩家直接跳过：不查 Bukkit 玩家、不排主线程任务
        if (!armed.contains(uuid)) return
        val type = event.packetType
        if (type == PacketType.Play.Client.ANIMATION) {
            // 紧跟在右键交互 / 丢弃后面的挥臂包不是左键（见 [suppressNextSwing]）
            val markedAt = suppressNextSwing.remove(uuid)
            if (markedAt != null && System.nanoTime() - markedAt <= SWING_SUPPRESS_NANOS) return
            dispatch(uuid, GunShoot.TriggerSignal.PRESS)
            return
        }
        // 任何别的包都让「下一个挥臂包」标记作废（只认紧跟着的那一个）
        suppressNextSwing.remove(uuid)
        when (type) {
            PacketType.Play.Client.PLAYER_DIGGING -> {
                // 用枚举名称而非编译期枚举常量，兼容 PacketEvents 2.10~2.14 的命名差异。
                when (WrapperPlayClientPlayerDigging(event).action.toString().uppercase()) {
                    "START_DESTROY_BLOCK", "START_DIGGING" ->
                        dispatch(uuid, GunShoot.TriggerSignal.PRESS)
                    "DROP_ITEM", "DROP_ITEM_STACK" -> {
                        // 原版按 Q 丢弃后会补一个挥臂包
                        markSwingSuppressed(uuid)
                        dispatch(uuid, GunShoot.TriggerSignal.RELEASE)
                    }
                    "ABORT_DESTROY_BLOCK", "CANCEL_DIGGING", "RELEASE_USE_ITEM", "STOP_DESTROY_BLOCK",
                    "FINISH_DIGGING", "SWAP_ITEM_WITH_OFFHAND" ->
                        dispatch(uuid, GunShoot.TriggerSignal.RELEASE)
                    else -> Unit
                }
            }
            // 右键方块 / 右键空气：交互成功时客户端会补一个挥臂包
            PacketType.Play.Client.PLAYER_BLOCK_PLACEMENT, PacketType.Play.Client.USE_ITEM ->
                markSwingSuppressed(uuid)
            PacketType.Play.Client.INTERACT_ENTITY -> {
                // 只有右键实体（INTERACT / INTERACT_AT）要过滤；左键攻击后的挥臂就是开火
                val action = try {
                    WrapperPlayClientInteractEntity(event).action
                } catch (_: Throwable) {
                    null
                }
                if (action != null && action != WrapperPlayClientInteractEntity.InteractAction.ATTACK) {
                    markSwingSuppressed(uuid)
                }
            }
            PacketType.Play.Client.HELD_ITEM_CHANGE -> dispatch(uuid, GunShoot.TriggerSignal.RELEASE)
            else -> Unit
        }
    }

    private fun markSwingSuppressed(uuid: UUID) {
        suppressNextSwing[uuid] = System.nanoTime()
    }

    private fun dispatch(uuid: UUID, signal: GunShoot.TriggerSignal) {
        if (!consumeBudget(uuid)) return
        submit(async = false) {
            val player = Bukkit.getPlayer(uuid) ?: return@submit
            if (player.isOnline) GunShoot.onPacketTrigger(player, signal)
        }
    }

    /**
     * 该玩家本窗口是否还有转发额度。
     *
     * 滑动窗口按玩家惰性推进：只有真的发包时才读写自己的计数，
     * 不发包的玩家零开销，也不需要额外定时任务。
     */
    private fun consumeBudget(uuid: UUID): Boolean {
        val now = System.nanoTime()
        val start = windowStart[uuid]
        if (start == null || now - start >= SIGNAL_WINDOW_NANOS) {
            windowStart[uuid] = now
            windowUsed[uuid] = 1
            return true
        }
        val used = windowUsed[uuid] ?: 0
        if (used >= SIGNALS_PER_WINDOW) {
            dropped.merge(uuid, 1L, Long::plus)
            return false
        }
        windowUsed[uuid] = used + 1
        return true
    }

    /**
     * 清理单个玩家的限流状态（退出/重载时调用，避免 UUID 表无限增长）。
     */
    fun forget(player: Player) {
        val uuid = player.uniqueId
        armed.remove(uuid)
        suppressNextSwing.remove(uuid)
        windowStart.remove(uuid)
        windowUsed.remove(uuid)
        dropped.remove(uuid)
    }

    fun forgetAll() {
        armed.clear()
        suppressNextSwing.clear()
        windowStart.clear()
        windowUsed.clear()
        dropped.clear()
    }
}
