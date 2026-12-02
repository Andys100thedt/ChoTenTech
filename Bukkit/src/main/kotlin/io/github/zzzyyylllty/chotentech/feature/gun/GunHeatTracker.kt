package io.github.zzzyyylllty.chotentech.feature.gun

import org.bukkit.Particle
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * 热量镜像绑定物品实例；同槽换成同 ID 的另一把枪也不能继承。
 *
 * [heat] 是「已冷却到」的最新值（含尚未落盘的亚整数进度）；
 * [persisted] 是**最近一次真正写进物品 NBT** 的数值。判断「热量是否被外部改动」
 * 必须拿 [persisted] 与 NBT 比 —— 拿 [heat] 比会把每个未跨整数的冷却 tick 误判成外部改动。
 */
data class HeatMirror(
    val gunId: String,
    val instanceId: String,
    val heat: Double,
    val persisted: Double,
    /** 距离上次落盘过了多少 tick（用来限制高频 NBT 写）。 */
    val ticksSincePersist: Int = Int.MAX_VALUE,
)

/**
 * 枪械热量：内存镜像、冷却、档位跳变、过热惩罚（从 [GunStateManager] 拆出）。
 *
 * ### 热量为什么需要内存镜像
 * 需求要求「每 tick `heat -= coolPerTick`，但只在跨整数/跨档位时落盘」。
 * 如果每 tick 都从 NBT 重新读，未落盘的亚整数进度会丢，热量会一直卡住不降；
 * 所以 [PlayerGunSession.heatMirror] 保存「已冷却到但还没落盘」的热量，
 * 每隔 `1.0 / coolPerTick` tick 才真正写一次物品（热量落在整数边界）。
 *
 * ### 过热惩罚绑定**枪械实例**
 * [PlayerGunState.forcedStopUntil] / [PlayerGunState.heatLocked] 是「当前手上这把枪」的惩罚，
 * 但以前它们是玩家级字段，换实例（同型号两把轮换 / 切栏 / 背包换枪）就被清零 ——
 * 打满一把切另一把再切回来，强制停火与上限锁定全部失效。
 *
 * 现在离手时把惩罚按实例 ID 暂存进 [penalties]（**不随会话清理**，切栏也清不掉），
 * 重新拿起同一个实例时原样恢复；换到另一把真正凉着的枪则从零开始（那把枪本来就没过热）。
 * 判定入口只有一个：[GunStateManager] 在手持身份变化时调 [stash] / [restore]。
 */
object GunHeatTracker {

    /** 暂存的过热惩罚。 */
    private data class HeatPenalty(val forcedStopUntil: Long, val heatLocked: Boolean)

    /** 每个玩家最多暂存几把枪的惩罚（超出淘汰最旧的一项）。 */
    private const val MAX_PENALTIES = 8

    /**
     * uuid → (实例键 → 暂存的惩罚)。
     *
     * 刻意放在 [PlayerGunSession] 之外：会话在每次切栏时都会整个清掉，惩罚却必须跨过切栏。
     * 只在下线（[forget]）与重载 / 关服（[clearAll]）时清。
     */
    private val penalties = ConcurrentHashMap<UUID, LinkedHashMap<String, HeatPenalty>>()

    // ==================== 过热惩罚的暂存 / 恢复 ====================

    /** 把当前持有实例的惩罚暂存起来（离手 / 清状态前调用）。 */
    fun stash(player: Player, session: PlayerGunSession) {
        val identity = session.identity ?: return
        val state = session.state ?: return
        val now = System.currentTimeMillis()
        val live = state.forcedStopUntil > now || state.heatLocked
        val table = penalties[player.uniqueId]
        if (!live) {
            table?.let { synchronized(it) { it.remove(identity.key) } }
            return
        }
        val target = table ?: penalties.computeIfAbsent(player.uniqueId) { LinkedHashMap() }
        synchronized(target) {
            // 顺手清掉已经过期且未锁定的项
            target.entries.removeIf { it.value.forcedStopUntil <= now && !it.value.heatLocked }
            target.remove(identity.key)
            target[identity.key] = HeatPenalty(state.forcedStopUntil, state.heatLocked)
            while (target.size > MAX_PENALTIES) {
                val eldest = target.keys.firstOrNull() ?: break
                target.remove(eldest)
            }
        }
    }

    /**
     * 把 [identity] 对应实例的惩罚装进当前状态（没有暂存就清零）。
     *
     * `heatLocked` 恢复后由下一次 [applyHeatSnapshot] 按真实热量重新判定滞回（冷到解锁线以下就解）。
     */
    fun restore(player: Player, state: PlayerGunState, identity: HeldGunIdentity) {
        val table = penalties[player.uniqueId]
        val penalty = table?.let { synchronized(it) { it.remove(identity.key) } }
        state.forcedStopUntil = penalty?.forcedStopUntil ?: 0L
        state.heatLocked = penalty?.heatLocked ?: false
    }

    /**
     * 离手 / 清状态前，把镜像里「还没落盘」的冷却进度写回那把枪。
     *
     * 读条期间热量只在内存里冷却（不和读条结算抢物品）；读条被切栏 / 死亡掐掉时，
     * 不补这一步那段冷却就丢了 —— 拿回枪时热量跳回读条开始前的值。
     * 必须在 [GunAction.cancel] 之后调用（读条已经不会再写这把枪）。
     */
    fun persistPending(player: Player, session: PlayerGunSession) {
        val mirror = session.heatMirror ?: return
        if (mirror.instanceId.isEmpty() || mirror.heat >= mirror.persisted - HEAT_EPSILON) return
        try {
            fun sync(item: ItemStack?): Boolean {
                if (item == null || item.type.isAir) return false
                val gun = GunRegistry.gunOf(item) ?: return false
                if (gun.id != mirror.gunId) return false
                val stored = GunInstance.read(item) ?: return false
                if (stored.instanceId != mirror.instanceId) return false
                // NBT 已被别处改过（外部改动）就以 NBT 为准，不覆盖
                if (heatChangedExternally(stored.heat, mirror.persisted)) return true
                return GunInstance.write(item, stored.copy(heat = mirror.heat.coerceAtLeast(0.0)))
            }
            val inventory = player.inventory
            val main = inventory.itemInMainHand
            if (sync(main)) {
                inventory.setItemInMainHand(main)
                return
            }
            for (slot in 0 until inventory.size) {
                val item = inventory.getItem(slot) ?: continue
                if (sync(item)) {
                    inventory.setItem(slot, item)
                    return
                }
            }
            val cursor = player.itemOnCursor
            if (sync(cursor)) player.setItemOnCursor(cursor)
        } catch (_: Exception) {
        } finally {
            session.heatMirror = null
        }
    }

    /** 下线：连同暂存的惩罚一起丢掉。 */
    fun forget(player: Player) {
        penalties.remove(player.uniqueId)
    }

    fun clearAll() {
        penalties.clear()
    }

    // ==================== 查询 ====================

    /** 该枪的热量容量（未配置时取全局缺省）。 */
    fun capacityOf(gun: GunData): Double =
        if (gun.heatCapacity > 0.0) gun.heatCapacity else GunSettings.heat.capacity

    /** 按比例算的热量档位（契约 1：档位阈值是占容量的百分比）。 */
    fun tierOf(gun: GunData, heat: Double): Int = GunSettings.heatTier(heat, capacityOf(gun))

    /** 最新热量（含尚未落盘的亚整数冷却）。 */
    fun currentHeat(player: Player, gun: GunData, state: GunState): Double {
        val mirror = PlayerGunSessions.peek(player)?.heatMirror
        return if (mirror != null && mirror.gunId == gun.id && mirror.instanceId == state.instanceId) {
            mirror.heat
        } else {
            state.heat
        }
    }

    /**
     * 通知「物品上的热量刚刚被外部改动」（[GunShoot] 每发都会写一次），
     * 让内存镜像跟上，避免下一次冷却把刚打出去的热量又降回去。
     *
     * 这里**不再**判断「是不是换了枪」并清惩罚：换枪的判定入口统一在
     * [GunStateManager] 的手持身份检测里（见本类文档「过热惩罚绑定枪械实例」）。
     */
    fun noteHeat(player: Player, heat: Double) {
        val session = PlayerGunSessions.of(player)
        val gun = session.held?.gun
        val instanceId = GunInstance.read(player.inventory.itemInMainHand)?.instanceId.orEmpty()
        if (heat <= 0.0 || gun == null || instanceId.isEmpty()) {
            session.heatMirror = null
        } else {
            // 开火路径是「先 GunInstance.write 写 heat，再 noteHeat」，所以此刻 NBT 里就是这个值。
            session.heatMirror = HeatMirror(gun.id, instanceId, heat, heat, 0)
        }
        val capacity = if (gun != null) capacityOf(gun) else GunSettings.heat.capacity
        applyHeatSnapshot(player, session, GunStateManager.state(player), heat, capacity)
    }

    /**
     * 热量快照的统一处理（P3）：档位跳变提示 + 严重档强制停火 + 上限锁定闩。
     *
     * - `heat >= capacity` → [PlayerGunState.heatLocked] 置位；
     *   只有降到 `capacity * unlock-ratio` 以下才复位（见 [GunShoot] 的开火闸门）。
     * - 档位**升高**：ActionBar `热量：过热` + 枪口冒烟；升到 3 档时额外
     *   `forcedStopUntil = now + severe-stop-ms`（毫秒，与 P1 字段单位一致）+ 提示。
     * - 档位**降到安全档**：提示「枪管已冷却」。
     *
     * 单位约定：[PlayerGunState.forcedStopUntil] 是 `System.currentTimeMillis()` 基准的**毫秒**时间戳，
     * 所以 `severe-stop-ms` 直接按毫秒相加，不做 tick 换算。
     */
    private fun applyHeatSnapshot(
        player: Player,
        session: PlayerGunSession,
        state: PlayerGunState,
        heat: Double,
        capacity: Double,
    ) {
        val cap = capacity.coerceAtLeast(1.0)
        // 上限锁定闩
        if (heat >= cap - 1e-6) {
            state.heatLocked = true
        } else if (heat < cap * GunSettings.heat.unlockRatio) {
            state.heatLocked = false
        }

        val tierBefore = session.heatTier
        val tierAfter = GunSettings.heatTier(heat, cap)
        if (tierBefore == null) {
            // 首次观测（刚上线 / 刚切到一把已经在发热的枪）：只记录，不弹提示、不触发强制停火，
            // 避免玩家一进服就被「热量：过热」刷一脸。
            session.heatTier = tierAfter
            return
        }
        if (tierAfter == tierBefore) return
        session.heatTier = tierAfter

        if (tierAfter > tierBefore) {
            if (tierAfter >= 3) {
                val stopMs = GunSettings.heat.severeStopMs.coerceAtLeast(0L)
                state.forcedStopUntil = System.currentTimeMillis() + stopMs
                sendActionBar(
                    player,
                    "<#E08A98>枪管严重过热，强制停火 <#A9B4C3>| <#EFDF8F>冷却 " +
                        "${fmt1(stopMs / 1000.0)}s"
                )
                smokeAtMuzzle(player, 10)
            } else {
                sendActionBar(player, "<#DFBD7C>热量：${GunSettings.heatTierText(tierAfter)}")
                smokeAtMuzzle(player, 3)
            }
        } else if (tierAfter == 0) {
            sendActionBar(player, "<#8FD4A6>枪管已冷却")
        }
    }

    // ==================== 冷却 ====================

    /**
     * 每 tick 冷却一次（只在跨整数 / 跨档位时落盘）。
     *
     * 落盘只改 [frame] 里的物品并标脏，由 [GunStateManager] 在 tick 末尾统一写回主手；
     * 读条中（[HeldFrame.busy]）只推进内存镜像、不落盘：读条收尾会拿自己的快照写回物品，
     * 这里插一手 NBT 会和它抢同一个物品。镜像的 `persisted` 不变，不会被误判成外部改动。
     */
    fun tick(player: Player, session: PlayerGunSession, state: PlayerGunState, frame: HeldFrame) {
        val gun = frame.gun
        val storedState = frame.gunState
        val capacity = capacityOf(gun)
        val mirror = session.heatMirror
        val sameInstance = mirror?.gunId == gun.id && mirror.instanceId == storedState.instanceId
        // 只和「上次真正落盘的数值」比：镜像里的亚整数冷却本来就没写进 NBT，拿它比会永远判成外部改动。
        val externalHeatChanged = mirror != null && heatChangedExternally(storedState.heat, mirror.persisted)
        // 换实例的惩罚 / 扳机处理统一在手持身份检测里做；这里只决定「从镜像还是从 NBT 接着冷却」。
        val trusted = sameInstance && !externalHeatChanged
        val current = if (trusted) mirror!!.heat else storedState.heat
        if (current <= 0.0) {
            // 冷到位：NBT 里可能还留着未归零的亚整数余量，顺手写一次 0，避免下次被当成外部改动。
            if (trusted && storedState.heat > 0.0) {
                if (frame.busy) return
                if (!frame.writeState(storedState.copy(heat = 0.0))) {
                    session.heatMirror = null
                    return
                }
            }
            session.heatMirror = HeatMirror(gun.id, storedState.instanceId, 0.0, 0.0, 0)
            // 冷到位：复位锁定闩与档位镜像，避免「档位停在 0 但闩还锁着」
            applyHeatSnapshot(player, session, state, 0.0, capacity)
            return
        }
        val gunCool = gun.heatCoolPerTick
        val baseCool = if (gunCool > 0.0) gunCool else GunSettings.heat.coolPerTick
        // 层级环境的散热修正（与开火时 GunShoot.effectiveGunFor 用同一套规则）
        val cool = GunEnvironment.applyGun(session.environment(player), gun.copy(heatCoolPerTick = baseCool)).heatCoolPerTick
        if (cool <= 0.0) return

        val tierBefore = GunSettings.heatTier(current, capacity)
        val next = (current - cool).coerceAtLeast(0.0)
        // 还没落盘，persisted 保持不变。
        val persistedBefore = if (trusted) mirror!!.persisted else storedState.heat
        val sincePersist = if (sameInstance && mirror != null) {
            (mirror.ticksSincePersist + 1).coerceAtMost(Int.MAX_VALUE / 2)
        } else {
            Int.MAX_VALUE
        }
        session.heatMirror = HeatMirror(gun.id, storedState.instanceId, next, persistedBefore, sincePersist)

        // P3：档位跳变（降温方向）/ 锁定闩复位都在这里处理
        applyHeatSnapshot(player, session, state, next, capacity)

        if (frame.busy) return
        if (!heatNeedsPersist(
                current, next, tierBefore, GunSettings.heatTier(next, capacity),
                sincePersist, heatPersistInterval(cool),
            )
        ) {
            return
        }

        if (!frame.writeState(frame.gunState.copy(heat = next))) {
            // 下 tick 从物品真实热量重建，避免内存镜像与 NBT 持续分叉。
            session.heatMirror = null
            return
        }
        // 落盘成功：persisted 跟上 next，下 tick 才不会把这次冷却误判成外部改动。
        session.heatMirror = HeatMirror(gun.id, storedState.instanceId, next, next, 0)
    }

    // ==================== 表现 ====================

    /** 枪口冒烟（档位升高时的视觉反馈；拿不到枪口就用眼睛位置兜底）。 */
    private fun smokeAtMuzzle(player: Player, count: Int) {
        if (count <= 0) return
        try {
            val origin = player.eyeLocation.clone().add(player.eyeLocation.direction.clone().multiply(0.6))
            player.world.spawnParticle(Particle.SMOKE, origin, count, 0.06, 0.06, 0.06)
        } catch (_: Exception) {
        }
    }

    private fun sendActionBar(player: Player, message: String) {
        try {
            GunPrompt.show(player, message)
        } catch (_: Exception) {
        }
    }

    /** 秒数格式化（一位小数，固定 `Locale.US` 避免部分地区用逗号当小数点）。 */
    private fun fmt1(value: Double): String = String.format(Locale.US, "%.1f", value)
}
