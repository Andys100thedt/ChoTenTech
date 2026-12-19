package io.github.zzzyyylllty.chotentech.feature.gun

import org.bukkit.Particle
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack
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
 * 枪械热量：内存镜像、冷却和档位跳变（从 [GunStateManager] 拆出）。
 *
 * ### 热量为什么需要内存镜像
 * 需求要求「每 tick `heat -= coolPerTick`，但只在跨整数/跨档位时落盘」。
 * 如果每 tick 都从 NBT 重新读，未落盘的亚整数进度会丢，热量会一直卡住不降；
 * 所以 [PlayerGunSession.heatMirror] 保存「已冷却到但还没落盘」的热量，
 * 每隔 `1.0 / coolPerTick` tick 才真正写一次物品（热量落在整数边界）。
 *
 */
object GunHeatTracker {
    internal const val COOLING_MULTIPLIER = 2.0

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
     * 换枪的判定入口在 [GunStateManager] 的手持身份检测里。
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
        applyHeatSnapshot(player, session, heat, capacity)
    }

    /** 升温跨档时更新枪口烟雾。 */
    private fun applyHeatSnapshot(player: Player, session: PlayerGunSession, heat: Double, capacity: Double) {
        val tierBefore = session.heatTier
        val tierAfter = GunSettings.heatTier(heat, capacity)
        session.heatTier = tierAfter
        if (tierBefore != null && tierAfter > tierBefore) {
            smokeAtMuzzle(player, if (tierAfter >= 3) 10 else 3)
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
    fun tick(player: Player, session: PlayerGunSession, frame: HeldFrame) {
        val gun = frame.gun
        val storedState = frame.gunState
        if (storedState.heat > 0.0 && !isCoolingReady(storedState.lastHeatShotAtMs, System.currentTimeMillis())) return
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
            // 冷到位：更新档位镜像
            applyHeatSnapshot(player, session, 0.0, capacity)
            return
        }
        val gunCool = gun.heatCoolPerTick
        val baseCool = if (gunCool > 0.0) gunCool else GunSettings.heat.coolPerTick
        // 层级环境的散热修正（与开火时 GunShoot.effectiveGunFor 用同一套规则）
        val adjusted = GunEnvironment.applyGun(session.environment(player), gun.copy(heatCoolPerTick = baseCool))
        val cool = adjusted.heatCoolPerTick * COOLING_MULTIPLIER
        if (cool <= 0.0) return

        val next = (current - cool).coerceAtLeast(0.0)
        // 还没落盘，persisted 保持不变。
        val persistedBefore = if (trusted) mirror!!.persisted else storedState.heat
        val sincePersist = if (sameInstance && mirror != null) {
            (mirror.ticksSincePersist + 1).coerceAtMost(Int.MAX_VALUE / 2)
        } else {
            Int.MAX_VALUE
        }
        session.heatMirror = HeatMirror(gun.id, storedState.instanceId, next, persistedBefore, sincePersist)

        // P3：档位跳变（降温方向）都在这里处理
        applyHeatSnapshot(player, session, next, capacity)

        if (frame.busy) return
        // 与「NBT 里现在的值」比，而不是与上一 tick 的镜像比：最小落盘间隔挡掉的那次跨整数 / 跨档位
        // 下一 tick 就不再「跨」了（floor 相同），以前要一直拖到下一个整数才落盘，
        // 读条期间累积的冷却也同理 —— NBT / 档位持续落后一整格。
        val persistedTier = GunSettings.heatTier(persistedBefore, capacity)
        if (!heatNeedsPersist(
                persistedBefore, next, persistedTier, GunSettings.heatTier(next, capacity),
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
}
