package io.github.zzzyyylllty.chotentech.feature.gun

import org.bukkit.entity.Player
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** 手持枪的身份（枪种 + 物品实例）；用来判断「手里是不是换了一把枪」。 */
data class HeldGunIdentity(val gunId: String, val instanceId: String) {
    /** 惩罚 / 缓存用的键：优先实例 ID，旧物品没有实例 ID 时退回枪种。 */
    val key: String get() = instanceId.ifEmpty { "gun:$gunId" }
}

/**
 * 单个玩家的**全部**枪械运行时数据（只在内存里，不落盘）。
 *
 * ### 为什么合并成一个对象
 * 以前这些数据散落在 6 个 object 的十几张 `uuid → X` 表里（状态、手持缓存、身份、热量镜像、
 * 档位镜像、模型、缩放、移速缓存、名称缓存……），每次清理都要逐张 remove，漏一张就是
 * 「切枪后残留」或「UUID 表随历史玩家数无限增长」。现在 [PlayerGunSessions.remove] 一次清干净。
 *
 * ### 线程
 * 除了标 `@Volatile` 的缩放字段（[zoom] / [cachedSpeed]，会被 packetevents 的 netty 线程读），
 * 其余字段只允许在主线程读写。
 *
 * ### 不在这里的数据
 * - 过热惩罚（`forcedStopUntil` / `heatLocked`）：它跟着**枪械物品**走（[GunHeatTracker] 写进
 *   `sertraline_data.gun.penalty.*`），必须跨越切栏 / 下线 / 交易，放进会话里一清就没了。
 * - [GunPacketInput] 的限流窗口：它在 netty 线程上按包创建，不能顺带把会话也建出来。
 */
class PlayerGunSession(val uuid: UUID) {

    /**
     * 运行时状态；null = 当前没有持枪周期（[GunStateManager.existing] 返回 null 的语义）。
     *
     * **ADS 的唯一真值**就是 `state.ads`：[GunZoom] 的 [zoom] 与移速修饰符都只是它的「副作用缓存」，
     * 由 [GunAim.setAds] 统一驱动，并在 1 tick 循环里对账（ads=false 但还在缩放 → 立刻还原）。
     */
    var state: PlayerGunState? = null

    // ==================== 手持识别 ====================

    /** 本 tick 的手持快照；主手不是枪时为 null。 */
    var held: HeldGunSnapshot? = null

    /**
     * 最近一次观察到的手持枪身份。
     *
     * 主手临时变成非枪械时**不清**：这样「枪 A → 背包里换成泥土 → 再换成枪 B」也会被识别为换枪，
     * 走完整的出枪流程（之前这里会被清成 null，B 就绕过了出枪时间 / 体力）。
     */
    var identity: HeldGunIdentity? = null

    // ==================== 层级环境 ====================

    /** 层级环境修正缓存（见 [environment]）。 */
    private var envAdjustment: GunEnvironment.Adjustment? = null
    private var envAdjustmentAt: Long = 0L

    /**
     * 玩家所在层级的环境修正，最多每秒查一次。
     *
     * 查层级要走 WorldGuard 区域，每 tick 的热量冷却 / 后坐重置窗口不能每次都查；
     * 开火路径仍由 [GunShoot] 实时查询，这里只服务「慢变量」。
     */
    fun environment(player: Player): GunEnvironment.Adjustment {
        val now = System.currentTimeMillis()
        val cached = envAdjustment
        if (cached != null && now - envAdjustmentAt < ENV_REFRESH_MS) return cached
        return GunEnvironment.adjustment(player).also {
            envAdjustment = it
            envAdjustmentAt = now
        }
    }

    // ==================== 热量 ====================

    /** 热量镜像（见 [GunHeatTracker]）。 */
    var heatMirror: HeatMirror? = null

    /** 上一次观测到的热量档位（0..3）；null = 本持枪周期还没观测过。 */
    var heatTier: Int? = null

    /**
     * 上一 tick 是否处于过热惩罚（强制停火 / 上限锁定）。
     *
     * 惩罚对账每 tick 要读一次物品 NBT —— 只在「现在有惩罚」或「上一 tick 还有」时才读，
     * 否则每个持枪玩家每 tick 都白读一次。
     */
    var penaltyWasLive: Boolean = false

    // ==================== 停火重置窗口缓存 ====================

    /** [resetMs] 对应的 `lastShotMs`；开了新的一枪才重算（环境 / 配件属性要读 NBT）。 */
    var resetMsShotMs: Long = -1L
    var resetMs: Long = 0L

    // ==================== 模型 ====================

    /** 已写到物品上的模型状态（避免每 tick 重复写组件）；null = 未写过。 */
    var appliedModel: GunModel.State? = null

    /** 枪口遮挡射线的缓存结果与倒计时（每 [GunModel.MUZZLE_CHECK_INTERVAL] tick 才真正打一次射线）。 */
    var muzzleBlocked: Boolean = false
    var muzzleCountdown: Int = 0

    // ==================== 缩放（netty 线程会读） ====================

    /** 当前缩放倍数；`<= 1` 表示未缩放。 */
    @Volatile
    var zoom: Double = 0.0

    /** 最近一次在主线程读到的 `MOVEMENT_SPEED`（FOV 公式输入）；0 = 未缓存。 */
    @Volatile
    var cachedSpeed: Double = 0.0

    /** 上次下发的 `fovModifier`；NaN = 没有记录（下一次必定发包）。 */
    @Volatile
    var lastSentFov: Float = Float.NaN

    // ==================== 瞄准 / 出枪 ====================

    /** 出枪体力不足提示的上次时间（毫秒），用于节流。 */
    var lastDrawFailNoticeAt: Long = 0L

    // ==================== 输入 ====================

    /** 上一次「Q 换弹」被接管时的服务器 tick（-1 = 没有）；用来过滤紧跟着的挥臂包。 */
    var lastDropReloadTick: Long = -1L

    // ==================== 位移（散布的「移动中」判定） ====================

    /**
     * 上一 tick 的水平位置与当 tick 的水平速度（格/tick）。
     *
     * 原版 `Player#getVelocity()` 在正常走路时几乎为 0（玩家不是实体速度驱动），
     * 所以 `spread.moving` 以前基本是死配置。这里由 1 tick 循环记录两次采样的位移。
     * [movementTracked] 为 false 表示还没有上一 tick 的采样（刚上线 / 刚换世界），
     * 此时散布回退到旧的 velocity 判定。
     */
    var lastPosX: Double = Double.NaN
    var lastPosZ: Double = Double.NaN
    var lastPosWorld: String? = null
    var horizontalSpeed: Double = 0.0
        private set

    var movementTracked: Boolean = false
        private set

    /** 每 tick 调一次：用两次采样的水平位移算速度。 */
    fun trackMovement(player: Player, ticksSinceLast: Int = 1) {
        val location = try {
            player.location
        } catch (_: Exception) {
            return
        }
        val world = location.world?.name
        val dx = location.x - lastPosX
        val dz = location.z - lastPosZ
        if (lastPosX.isNaN() || lastPosZ.isNaN() || world != lastPosWorld) {
            horizontalSpeed = 0.0
            movementTracked = false
        } else {
            // 采样间隔可能不止 1 tick（低 TPS / 玩家被跳过），按间隔归一化回「格/tick」
            val span = ticksSinceLast.coerceAtLeast(1)
            horizontalSpeed = kotlin.math.sqrt(dx * dx + dz * dz) / span
            movementTracked = true
        }
        lastPosX = location.x
        lastPosZ = location.z
        lastPosWorld = world
    }

    /** 是否在移动（> 0.055 格/tick ≈ 1.1 m/s，走路约 0.215、潜行约 0.065）。 */
    fun isMovingByPosition(): Boolean = movementTracked && horizontalSpeed > 0.055

    // ==================== 名称 ====================

    /**
     * instanceId → 上次渲染出的名称（变更检测）。
     *
     * 真正的 LRU：`accessOrder = true` + 超过 [MAX_RENDER_KEYS] 淘汰最久未访问的一项。
     * `LinkedHashMap` 不是线程安全的，读写都要 `synchronized(rendered)`。
     */
    val rendered: LinkedHashMap<String, String> = object : LinkedHashMap<String, String>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean =
            size > MAX_RENDER_KEYS
    }

    companion object {
        /** 每个玩家最多记住最近几个枪械实例的名称渲染结果。 */
        const val MAX_RENDER_KEYS = 4

        /** 层级环境修正的刷新间隔（毫秒）。 */
        const val ENV_REFRESH_MS = 1000L
    }
}

/** 会话表。key = 玩家 UUID；ConcurrentHashMap 保证 netty 线程读缩放字段时的可见性。 */
object PlayerGunSessions {

    private val sessions = ConcurrentHashMap<UUID, PlayerGunSession>()

    /** 只取已存在的会话（不会新建）。 */
    fun peek(player: Player): PlayerGunSession? = sessions[player.uniqueId]

    /** 按 UUID 取（包线程用，不碰 Bukkit 对象）。 */
    fun peek(uuid: UUID): PlayerGunSession? = sessions[uuid]

    /** 取（必要时创建）会话。 */
    fun of(player: Player): PlayerGunSession =
        sessions.computeIfAbsent(player.uniqueId) { PlayerGunSession(it) }

    /** 一次清掉该玩家的全部运行时数据。 */
    fun remove(player: Player): PlayerGunSession? = sessions.remove(player.uniqueId)

    fun remove(uuid: UUID): PlayerGunSession? = sessions.remove(uuid)

    /** 当前全部会话的快照（可在遍历时 remove）。 */
    fun all(): List<PlayerGunSession> = ArrayList(sessions.values)

    fun clear() {
        sessions.clear()
    }
}
