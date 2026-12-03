package io.github.zzzyyylllty.chotentech.feature.gun

import io.github.zzzyyylllty.chotentech.damage.DamageManager
import io.github.zzzyyylllty.chotentech.damage.DamageType
import io.github.zzzyyylllty.chotentech.data.PlayerData
import io.github.zzzyyylllty.chotentech.data.getData
import io.github.zzzyyylllty.chotentech.util.devLog
import org.bukkit.GameMode
import org.bukkit.Particle
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack
import org.bukkit.metadata.FixedMetadataValue
import org.bukkit.util.Vector
import taboolib.platform.BukkitPlugin
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan
import kotlin.random.Random

/**
 * 开火（P1 的核心闭环，P3 补齐手感与磨损）。
 *
 * [tryShoot] 拆成三段：**闸门链**（[runGates]，返回拒绝原因 [Deny]）→ **计算**（[computeShot]，
 * 只在内存里算出新状态）→ **提交**（[commitShot]，落盘 + 施加副作用 + 生成子弹）。
 * 提示文案统一由 [reject] 按拒绝原因映射。
 *
 * ### 闸门顺序（与实施计划 §5 一致，P3 有调整）
 * 0. **P3：耐久归零 → 纯近战分支**（[brokenMelee]），直接 return，不再走任何枪械闸门
 * 1. 手持不是枪 → 直接返回（静默）
 * 2. 举枪未完成 → 返回
 * 2.5 读条中（换弹 / 拉栓 / 检视 / 压弹）→ 返回（`GunAction.isBusy`）
 * 2.6 强制停火（严重过热）→ 返回
 * 3. 卡壳 / 热量上限锁定 / 热量严重档 → 提示并返回
 * 4. 射速闸门：基于枪械 tick 计数的「下一发时刻」小数累加器（见 [advanceFireClock]）
 * 5. 手部体力不足 → 提示并返回
 * 6. 取弹：膛内优先，否则弹匣末位；都没有 → 空仓音效 + 返回
 * 7. 方向 + 圆锥散布 / 后坐 / 热量 / 磨损 / 卡壳 roll / 生成子弹 / 音效粒子 / 计时
 *
 * ### 与「计划」的差异（详见交付说明）
 * - `ammo.pellets`（P6）：一次开火生成 N 颗独立散布的弹丸，但只消耗一发弹药，
 *   后坐、热量、磨损与卡壳判定也都只结算一次；N 颗弹丸共享同一个 shotId。
 * - 后坐没有写到玩家视角上：这里只累加 `state.recoilVelP/Y`，
 *   由 [GunStateManager] 的 tick 循环统一施加（避免事件线程与 tick 线程抢视角）。
 * - P3 起水平后坐**不再随机翻向**：`shakePattern` 的符号即方向（正=右、负=左）。
 */
enum class ShotResult { FIRED, RATE_LIMITED, BLOCKED }

object GunShoot {

    enum class TriggerSignal { PRESS, RELEASE }

    /** 「上次开火被哪道闸门拒了」的日志节流（uuid → 上次输出的毫秒时间戳）。 */
    private val lastDenyLogAt = ConcurrentHashMap<UUID, Long>()

    /** 射速限制提示的节流（uuid → 上次提示的毫秒时间戳）。 */
    private val lastRateNoticeAt = ConcurrentHashMap<UUID, Long>()

    /**
     * 射速时钟：某个玩家「下一发最早可以在第几 tick 打出」。
     *
     * 用小数记录，长期平均射速严格等于配置值（700 发/分钟 = 1.714 tick 一发，会按 2,2,2,1,2… 交替）。
     * 按**玩家**记、换枪不清（与旧版按玩家共享 `lastShotMs` 一致）：否则 A 开一枪、切 B 再切回 A，
     * A 的冷却就被清掉，慢射速的枪可以靠来回切枪突破射速。
     */
    private class FireClock(var nextShotAt: Double)

    private val fireClocks = ConcurrentHashMap<UUID, FireClock>()

    /** 每次开火的唯一编号（同一次开火的多颗弹丸共享）。 */
    private val shotIds = AtomicLong(0L)

    /**
     * 清掉某个玩家的节流记录与射速时钟（下线时调用）。
     *
     * 这些表都是按 UUID 记的，不清会随「历史上见过的玩家数」无限增长。
     */
    fun forget(player: Player) {
        lastDenyLogAt.remove(player.uniqueId)
        lastRateNoticeAt.remove(player.uniqueId)
        fireClocks.remove(player.uniqueId)
        // 同属射击链路、同样按 UUID 记的表：热成像观察记录、作为目标时的无敌帧记录
        ThermalManager.forget(player)
        GunDamage.forget(player.uniqueId)
    }

    // ==================== 拒绝原因 ====================

    /** 开火闸门的拒绝原因；[code] 写进 [PlayerGunState.lastShotResult]（`/ctt gun state` 会打印）。 */
    private enum class Deny(val code: String) {
        NOT_GUN("not-gun"),
        NBT_MISSING("nbt-missing"),
        BROKEN("broken"),
        DRAW_STAMINA("draw-stamina"),
        DRAW("draw"),
        BUSY("busy"),
        MUZZLE_BLOCKED("muzzle-blocked"),
        FORCED_STOP("forced-stop"),
        JAM("jam"),
        HEAT_LOCK("heat-lock"),
        HEAT_FULL("heat-full"),
        HEAT_TIER("heat-tier"),
        RATE("rate"),
        STAMINA("stamina"),
        EMPTY("empty"),
        AMMO_CONFIG("ammo-config"),
        CALIBER("caliber"),
        WRITE("write"),
    }

    /**
     * 一次开火尝试的上下文：闸门链逐步填充，计算 / 提交阶段直接读取。
     *
     * [gun] 是「基础 + 配件 + 层级环境」的快照（含环境修正后的热量 / 卡壳字段），弹道也保存这份快照。
     */
    private class ShotContext(
        val player: Player,
        val held: ItemStack,
        val baseGun: GunData,
        val env: GunEnvironment.Adjustment,
        val gun: GunData,
        val state: PlayerGunState,
        val gunState: GunState,
        val nowMs: Long,
        val tick: Long,
    ) {
        var heatCapacity = 0.0
        var currentHeat = 0.0
        var heatTier = 0
        var interval = 1.0
        var clock: FireClock? = null
        var data: PlayerData? = null
        var staminaCost = 0.0
        var fromChamber = false
        var ammoId: String? = null
        var ammo: AmmoData? = null
    }

    /** 计算阶段的产物：落盘用的新状态 + 生成子弹需要的参数。 */
    private class ShotPlan(
        val working: GunState,
        val ammo: AmmoData,
        val durabilityRatio: Double,
        val spreadDegrees: Double,
        val newHeat: Double,
        val newDurability: Double,
        val jammedFatal: Boolean,
    )

    /**
     * 记录「这次开火被拒」的原因并返回 `BLOCKED`。
     *
     * 原因同时写进 [PlayerGunState.lastShotResult] 和一条节流后的服务端日志。
     * 「只能打一发」「按了没反应」这类问题，一句日志就能定位是哪道闸门。
     */
    private fun deny(player: Player, code: String): ShotResult {
        recordResult(player, code)
        val now = System.currentTimeMillis()
        val last = lastDenyLogAt[player.uniqueId] ?: 0L
        if (now - last >= 500L) {
            lastDenyLogAt[player.uniqueId] = now
            devLog { "[Gun] 开火被拒 player=${player.name} reason=$code" }
        }
        return ShotResult.BLOCKED
    }

    /** 只登记「上次开火结果」，不打日志（射速闸门每 tick 都可能触发，不能刷屏）。 */
    private fun recordResult(player: Player, text: String) {
        val state = GunStateManager.existing(player) ?: return
        state.lastShotResult = text
        state.lastShotResultTick = try {
            player.world.fullTime
        } catch (_: Exception) {
            0L
        }
    }

    // ==================== 射速 ====================

    /**
     * 精确的射速间隔（tick，可为小数）：`1200 / (fireRate × 热量档位系数)`。
     */
    fun shotIntervalExact(gun: GunData, heatTier: Int): Double =
        (1200.0 / (gun.attributes.fireRate.coerceAtLeast(1.0) * GunSettings.heatRateMultiplier(heatTier)))
            .coerceAtLeast(1e-3)

    /**
     * 射速间隔（tick，取整后的**近似值**，最少 1）——调试输出 / 旧调用点用。
     *
     * 实际闸门按 [shotIntervalExact] 的小数累加，长期平均射速精确等于配置值。
     */
    fun shotIntervalTicks(gun: GunData, heatTier: Int): Long =
        shotIntervalExact(gun, heatTier).roundToLong().coerceAtLeast(1L)

    /** 射速时钟：当前 tick 是否已经到了下一发的时刻。 */
    internal fun fireReady(nextShotAt: Double, now: Long): Boolean = now.toDouble() + 1e-9 >= nextShotAt

    /**
     * 射速时钟：在第 [now] tick 打出一发后，下一发的时刻。
     *
     * - 连续射击时（落后不足 1 tick）沿用上一发的**理论时刻**继续累加，保留小数部分 ——
     *   这就是「小数累加器」，`round(1200/fireRate)` 的量化误差不再累积；
     * - 间隔 < 1 tick（射速 > 1200 发/分钟）时同一 tick 内会连续就绪多次，由 [tickFire] 一 tick 多发；
     * - 落后超过 1 tick（扳机松开过 / 被别的闸门挡过）就从当前 tick 重新起算，不允许把空闲时间攒成连发。
     */
    internal fun advanceFireClock(nextShotAt: Double, now: Long, interval: Double): Double {
        val base = if (nextShotAt < now - 1.0) now.toDouble() else nextShotAt
        return base + interval.coerceAtLeast(1e-3)
    }

    /**
     * 射速时钟：本 tick 打满 `max-shots-per-tick` 上限后，丢掉本 tick 欠下的发数。
     *
     * 不丢的话时钟落后，下一 tick 会被 [advanceFireClock] 当成「空闲过」重新起算，
     * 结果一 tick 打满、一 tick 只打一发交替出现，实际射速远低于上限。
     */
    internal fun capFireClock(nextShotAt: Double, now: Long): Double = maxOf(nextShotAt, now.toDouble())

    /**
     * 连发序号（`shotIndex`）归零的窗口（毫秒）。
     *
     * 取「配置的 `recoil.reset-seconds`」与「两倍射速间隔」中的**较大者**：
     * 射速慢的枪（例如 `fireRate: 65` ≈ 0.92 秒一发）如果还按 0.35 秒重置，
     * 那么两发之间必然超时，`shotIndex` 永远停在 0 ——
     * `recoil: {1: 1, 5: 5, 10: 2}` 这种曲线就永远只用到第 1 个关键帧。
     *
     * 传入 [effectiveGunFor] 的结果才能把层级环境对射速的修正算进去。
     */
    fun effectiveResetMs(gun: GunData?): Long {
        val configured = (GunSettings.recoil.resetSeconds * 1000.0).toLong().coerceAtLeast(50L)
        if (gun == null) return configured
        val intervalMs = (shotIntervalExact(gun, 0) * 50.0).toLong()
        return maxOf(configured, intervalMs * 2L)
    }

    // ==================== 属性快照 ====================

    /**
     * 开火时实际使用的枪械快照：基础属性 + 配件加法 + 层级环境修正，
     * 以及环境修正后的热量（每发热量 / 散热 / 容量缺省回落）与卡壳率。
     *
     * HUD / 菜单 / 后坐重置窗口 / 热量冷却想与开火保持一致，就用这个（或 [effectiveAttributesFor]）。
     * 注意每次调用都会查一次玩家所在层级（WorldGuard 区域），不要在每 tick 的热路径里无节制调用。
     *
     * @param env 调用方已取好的环境修正（开火路径只查一次层级）
     */
    fun effectiveGunFor(
        player: Player,
        gun: GunData,
        held: ItemStack,
        env: GunEnvironment.Adjustment = GunEnvironment.adjustment(player),
    ): GunData {
        val attributes = GunEnvironment.apply(env, AddonManager.effectiveAttributes(gun, held))
        val normalized = gun.copy(
            attributes = attributes,
            heatCapacity = if (gun.heatCapacity > 0.0) gun.heatCapacity else GunSettings.heat.capacity,
            heatPerShot = if (gun.heatPerShot > 0.0) gun.heatPerShot else GunSettings.heat.perShot,
            heatCoolPerTick = if (gun.heatCoolPerTick > 0.0) gun.heatCoolPerTick else GunSettings.heat.coolPerTick,
        )
        return GunEnvironment.applyGun(env, normalized)
    }

    /** [effectiveGunFor] 的属性部分（UI / 状态管理只需要属性时用）。 */
    fun effectiveAttributesFor(player: Player, gun: GunData, held: ItemStack): GunAttributes =
        effectiveGunFor(player, gun, held).attributes

    /** 上一次开火被拒的原因（调试命令用）。 */
    fun lastResultText(player: Player): String =
        GunStateManager.existing(player)?.lastShotResult?.ifEmpty { "无" } ?: "无"

    // ==================== 扳机 ====================

    /**
     * 「按住」超时兜底（毫秒）。可配置：`combat.fire.auto-hold-timeout-ms`（见 [GunTuning.autoHoldTimeoutMs]）。
     *
     * 原版客户端对着方块按住时会发 ABORT_DESTROY_BLOCK（松开即时停止），但对空气按住
     * 只有挥臂包、没有松手包 —— 所以超时值同时决定「点一下会多打多久」。
     */
    private val autoTriggerTimeoutMs: Long get() = GunTuning.autoHoldTimeoutMs

    /** Bukkit 单击入口；真正持续按压由 packetevents 单独续期。 */
    fun onTrigger(player: Player, held: ItemStack) = handleTrigger(player, held, renewAuto = false)

    /** 数据包入口：PRESS 保持 AUTO，RELEASE 无条件停止。 */
    fun onPacketTrigger(player: Player, signal: TriggerSignal) {
        if (signal == TriggerSignal.RELEASE) {
            // Packet input owns only AUTO hold state; it must not cancel a BURST started by Bukkit input.
            GunStateManager.existing(player)?.let {
                it.autoFiring = false
                it.triggerUntilMs = 0L
            }
            return
        }
        val held = player.inventory.itemInMainHand
        val gun = GunRegistry.gunOf(held) ?: return
        val fireMode = GunInstance.read(held)?.fireMode ?: 0
        if (GunAction.fireModeName(gun, fireMode) != "AUTO") return
        handleTrigger(player, held, renewAuto = true)
    }

    private fun handleTrigger(player: Player, held: ItemStack, renewAuto: Boolean) {
        val gun = GunRegistry.gunOf(held) ?: return
        val gunState = GunInstance.readEnsured(held, gun) ?: return
        val state = GunStateManager.state(player)
        if (gunState.durability <= 0.0) {
            resetTrigger(player)
            tryShoot(player, held)
            return
        }
        when (GunAction.fireModeName(gun, gunState.fireMode)) {
            "BURST" -> {
                state.autoFiring = false
                state.triggerUntilMs = 0L
                if (state.burstRemaining <= 0) state.burstRemaining = gun.burst.coerceAtLeast(1)
                tickFire(player, held, gun, fromInput = true)
            }
            "AUTO" -> {
                val now = System.currentTimeMillis()
                if (renewAuto) {
                    state.autoFiring = true
                    state.triggerUntilMs = now + autoTriggerTimeoutMs
                }
                state.burstRemaining = 0
                // AUTO is advanced only by tickFire; packet repeats renew the held trigger.
                if (!renewAuto) tryShoot(player, held)
            }
            else -> {
                resetTrigger(player)
                if (!renewAuto) tryShoot(player, held)
            }
        }
    }

    /**
     * 每 tick 推进点射和自动射击，由 GunStateManager 在主线程调用。
     *
     * 射速超过 1200 发/分钟时一 tick 内可能就绪多发：这里循环开火，直到被射速闸门挡住、
     * 点射打完，或达到 `combat.fire.max-shots-per-tick` 上限。
     *
     * @param fromInput 由玩家按键直接触发（点射起手），首发撞上射速闸门时照常提示
     */
    fun tickFire(player: Player, held: ItemStack, gun: GunData, fromInput: Boolean = false) {
        val state = GunStateManager.state(player)
        val now = System.currentTimeMillis()
        if (state.autoFiring && now > state.triggerUntilMs) {
            state.autoFiring = false
            state.triggerUntilMs = 0L
        }
        if (state.burstRemaining <= 0 && !state.autoFiring) return
        if (GunAction.isBusy(player) || !GunAim.isReady(player)) {
            resetTrigger(player)
            return
        }
        val mode = GunAction.fireModeName(gun, GunInstance.read(held)?.fireMode ?: 0)
        if ((state.burstRemaining > 0 && mode != "BURST") || (state.autoFiring && mode != "AUTO")) {
            resetTrigger(player)
            return
        }
        val maxShots = GunTuning.maxShotsPerTick.coerceAtLeast(1)
        var fired = 0
        while (fired < maxShots) {
            if (state.burstRemaining <= 0 && !state.autoFiring) break
            // 持续射击时先看一眼射速闸门：没到下一发就别开整条流水线
            // （effectiveGunFor 要解析配件 NBT + 查层级，慢枪 65rpm 时每发能被白白多跑十几遍）。
            if (!(fromInput && fired == 0)) {
                val clock = fireClocks[player.uniqueId]
                if (clock != null && !fireReady(clock.nextShotAt, GunBallistics.currentTick)) break
            }
            // 持续射击里「还没到下一发」是常态，不弹射速提示；玩家刚按下（点射起手）那一发照常提示
            val result = tryShoot(player, held, continuous = !(fromInput && fired == 0))
            if (state.burstRemaining > 0) {
                when (result) {
                    ShotResult.FIRED -> state.burstRemaining--
                    ShotResult.RATE_LIMITED -> Unit // 使用实际开火闸门的返回值，不重复推算热量射速。
                    ShotResult.BLOCKED -> state.burstRemaining = 0
                }
            }
            // AUTO：一旦被闸门挡住（空仓 / 过热 / 体力不足 / 卡壳），就松开扳机。
            // 否则按住左键时 tickFire 每 tick 都会再试一次，那些提示会一条接一条地弹
            // （节流也压不住），而玩家其实什么也做不了 —— 需要重新按下才有意义。
            if (state.autoFiring && result == ShotResult.BLOCKED) {
                resetTrigger(player)
            }
            if (result != ShotResult.FIRED) break
            fired++
            // 本 tick 还没到下一发就不再尝试：省一轮闸门，也不让「rate」覆盖调试里的「fired」
            val clock = fireClocks[player.uniqueId] ?: break
            if (!fireReady(clock.nextShotAt, GunBallistics.currentTick)) break
            if (fired >= maxShots) clock.nextShotAt = capFireClock(clock.nextShotAt, GunBallistics.currentTick)
        }
    }

    /** 切枪、切模式、近战或读条时终止所有持续射击。 */
    fun resetTrigger(player: Player) {
        GunStateManager.existing(player)?.let {
            it.burstRemaining = 0
            it.autoFiring = false
            it.triggerUntilMs = 0L
        }
    }

    // ==================== 开火 ====================

    /**
     * 尝试开火：闸门链 → 计算 → 提交。
     *
     * @param player 射手
     * @param held 射手主手物品（由监听器传入，减少一次背包读取）
     * @param continuous 是否来自持续射击（[tickFire]）；持续射击撞上射速闸门不弹提示
     */
    fun tryShoot(player: Player, held: ItemStack, continuous: Boolean = false): ShotResult {
        val baseGun = GunRegistry.gunOf(held) ?: return deny(player, Deny.NOT_GUN.code)
        // 以下所有计算统一使用「基础属性 + 配件加法 + 层级环境修正」的快照；弹道也会保存这份快照。
        val env = GunEnvironment.adjustment(player)
        val gun = effectiveGunFor(player, baseGun, held, env)
        val state = GunStateManager.state(player)
        val gunState = GunInstance.readEnsured(held, baseGun, gun.attributes)
            ?: return deny(player, Deny.NBT_MISSING.code)

        val ctx = ShotContext(
            player, held, baseGun, env, gun, state, gunState,
            nowMs = System.currentTimeMillis(),
            tick = GunBallistics.currentTick,
        )
        val reason = runGates(ctx)
        if (reason != null) return reject(ctx, reason, continuous)

        val plan = computeShot(ctx)
        return commitShot(ctx, plan)
    }

    /**
     * 闸门链：按顺序检查，返回第一道拒绝的原因（全部通过返回 null）。
     *
     * 闸门本身只做判断与必要的状态迁移（热量锁的置位 / 复位），不发提示 —— 提示统一在 [reject]。
     */
    private fun runGates(ctx: ShotContext): Deny? {
        val player = ctx.player
        val gun = ctx.gun
        val state = ctx.state

        // 耐久归零 → 纯近战分支（用户拍板的设计：枪坏了就是一根钝器）。
        // 必须放在所有枪械闸门之前：损坏的枪既不能开火，也不该被「热量/卡壳」拦住左键。
        if (ctx.gunState.durability <= 0.0) return Deny.BROKEN

        if (!GunAim.ensureDrawStarted(player, gun)) return Deny.DRAW_STAMINA

        // 出枪读条没走完 → 不能开火。必须给一句反馈：
        // 这是「有时候能打、有时候打不出来」最常见的原因（切枪后前 0.5 秒）。
        if (!GunAim.isReady(player)) return Deny.DRAW

        // 换弹/拉栓/检视/压弹等读条期间禁止开火（塔科夫手感：读条中枪不能打）
        if (GunAction.isBusy(player)) return Deny.BUSY

        // 枪口被实体方块挡住时必须先收枪：模型层已经显示 blocked，但开火层若不再拦截，
        // 子弹会从眼前 0.6 格处生成，近墙时可能从方块内部生成并穿墙。
        if (GunModel.isMuzzleBlocked(player)) return Deny.MUZZLE_BLOCKED

        // 严重过热强制停火（`heat.severe-stop-ms` 毫秒）
        if (state.forcedStopUntil > ctx.nowMs) return Deny.FORCED_STOP

        // 卡壳闸门
        if (ctx.gunState.jam != 0) return Deny.JAM

        ctx.heatCapacity = gun.heatCapacity.takeIf { it > 0.0 } ?: GunSettings.heat.capacity
        ctx.currentHeat = GunStateManager.currentHeat(player, gun, ctx.gunState)
        val unlockHeat = ctx.heatCapacity * GunSettings.heat.unlockRatio

        // 热量上限锁定：触顶后必须降到 `capacity * unlock-ratio` 以下才解锁
        if (state.heatLocked) {
            if (ctx.currentHeat < unlockHeat) {
                state.heatLocked = false
                // 惩罚写在物品上：解锁也要落盘，否则重登后仍被锁
                GunHeatTracker.persistHeldPenalty(player, state)
            } else {
                return Deny.HEAT_LOCK
            }
        }
        if (ctx.currentHeat >= ctx.heatCapacity - 1e-6) {
            state.heatLocked = true
            GunHeatTracker.persistHeldPenalty(player, state)
            return Deny.HEAT_FULL
        }

        ctx.heatTier = GunSettings.heatTier(ctx.currentHeat, ctx.heatCapacity)
        // 严重档**不禁止**开火。按配置语义，进入严重档只是一次 `severe-stop-ms` 的强制停火
        // （由 GunHeatTracker 在档位升高时设置），之后以 rate-mult[3] 的更低射速继续打；
        // 真正的硬闸门是「热量触顶 → heatLocked」，降到 unlock-ratio 以下才解。
        //
        // 以前这里 `return Deny.HEAT_TIER` 把两者全盖掉了：热量一旦到 80% 就再也打不出一发，
        // 而冷却速度又不足以降到 80% 以下则要干等 —— rate-mult[3]、严重档散布/卡壳、
        // 触顶锁定、unlock-ratio、severe-stop-ms 全部成了死配置，玩家看到的是
        // 「打十几发就锁死一会儿，再打一发又锁死」的锯齿手感。

        // 射速闸门（P3：热量档位越低越快，越高越慢）
        //
        // 用枪械自己的 tick 计数（[GunBallistics.currentTick]），既不用 `world.fullTime`
        // （`/tick freeze` 下不走，闸门永远解不开），也不用墙钟（tick 抖动时 49ms vs 50ms 会吞发）。
        ctx.interval = shotIntervalExact(gun, ctx.heatTier)
        val clock = fireClocks.computeIfAbsent(player.uniqueId) { FireClock(Double.NEGATIVE_INFINITY) }
        ctx.clock = clock
        if (!fireReady(clock.nextShotAt, ctx.tick)) return Deny.RATE

        // 手部体力闸门
        ctx.data = player.getData()
        val baseCost = GunSettings.stamina.shotCost * (if (state.ads) GunSettings.stamina.adsMultiplier else 1.0)
        ctx.staminaCost = GunEnvironment.staminaCost(ctx.env, baseCost)
        val data = ctx.data
        if (data != null && data.handStamina + 1e-6 < ctx.staminaCost) return Deny.STAMINA

        // 膛内弹种必须由上膛路径明确保存，禁止用弹匣或注册表猜测。
        ctx.fromChamber = ctx.gunState.chamber > 0
        ctx.ammoId = if (ctx.fromChamber) ctx.gunState.chamberAmmoId else ctx.gunState.magAmmo.lastOrNull()
        val ammoId = ctx.ammoId ?: return Deny.EMPTY
        val ammo = GunRegistry.ammo(ammoId) ?: return Deny.AMMO_CONFIG
        ctx.ammo = ammo
        if (!ammo.caliber.equals(gun.caliber, ignoreCase = true)) return Deny.CALIBER
        return null
    }

    /**
     * 拒绝原因 → 提示 / 音效 / 日志 / 返回值（原先散落在每道闸门里的文案集中到这里，行为不变）。
     */
    private fun reject(ctx: ShotContext, reason: Deny, continuous: Boolean): ShotResult {
        val player = ctx.player
        when (reason) {
            Deny.BROKEN -> {
                brokenMelee(player)
                return ShotResult.BLOCKED
            }
            Deny.DRAW_STAMINA -> GunAim.notifyDrawBlockedFor(player)
            Deny.DRAW -> sendActionBar(player, "<#DFBD7C>正在出枪，稍等")
            Deny.MUZZLE_BLOCKED -> sendActionBar(player, "<#DFBD7C>枪口被遮挡，无法开火")
            Deny.JAM -> sendActionBar(
                player,
                if (ctx.gunState.jam >= 2) {
                    "<#E08A98>严重故障 <#A9B4C3>| <#EFDF8F>需要排障（按 F 打开菜单）"
                } else {
                    "<#E08A98>膛线卡住了 <#A9B4C3>| <#EFDF8F>右键拉栓"
                },
            )
            Deny.HEAT_LOCK, Deny.HEAT_FULL -> sendActionBar(
                player,
                "<#E08A98>热量上限锁定 <#A9B4C3>| <#EFDF8F>${percent(ctx.currentHeat, ctx.heatCapacity)}%" +
                    " <#A9B4C3>冷却至 <#EFDF8F>${(GunSettings.heat.unlockRatio * 100).roundToInt()}%" +
                    "<#A9B4C3> 解锁",
            )
            Deny.HEAT_TIER -> sendActionBar(player, "<#E08A98>枪管严重过热，需要冷却")
            Deny.RATE -> {
                // 这是最容易被误当成「枪坏了 / 只能打一发」的一道闸门：记下原因，
                // 单击触发时最多每秒提示一次（`fireRate: 65` 就是 0.92 秒一发，玩家连点几乎全被拒）。
                val wait = ((ctx.clock?.nextShotAt ?: 0.0) - ctx.tick).coerceAtLeast(0.0)
                recordResult(player, "rate(wait=${fmt1(wait)}t/interval=${fmt1(ctx.interval)}t)")
                if (!continuous) {
                    val lastNotice = lastRateNoticeAt[player.uniqueId] ?: 0L
                    if (ctx.nowMs - lastNotice >= 1000L) {
                        lastRateNoticeAt[player.uniqueId] = ctx.nowMs
                        sendActionBar(
                            player,
                            "<#DFBD7C>射速限制 <#A9B4C3>| <#EFDF8F>${fmt1(ctx.interval / 20.0)}s 一发" +
                                " <#6E7A8C>(fireRate=${fmt1(ctx.gun.attributes.fireRate)})",
                        )
                    }
                }
                return ShotResult.RATE_LIMITED
            }
            Deny.STAMINA -> {
                sendActionBar(player, "<#E08A98>手部体力不足（需要 ${fmt(ctx.staminaCost)}）")
                return deny(player, "stamina(${fmt1(ctx.data?.handStamina ?: 0.0)})")
            }
            Deny.EMPTY -> {
                playSound(player, GunSettings.sounds.empty, 0.8f, 1.4f)
                sendActionBar(
                    player,
                    if (ctx.fromChamber) "<#E08A98>膛内弹种缺失，请重新装填" else "<#E08A98>没有子弹了",
                )
            }
            Deny.AMMO_CONFIG -> {
                devLog { "[Gun] 找不到子弹配置: ${ctx.ammoId}，已取消开火" }
                sendActionBar(player, "<#E08A98>弹药数据失效，未消耗子弹")
            }
            Deny.CALIBER -> {
                devLog {
                    "[Gun] 枪械与弹药口径不一致: gun=${ctx.gun.caliber}, ammo=${ctx.ammoId}/${ctx.ammo?.caliber}"
                }
                sendActionBar(player, "<#E08A98>弹药口径不匹配，未消耗子弹")
            }
            Deny.WRITE -> sendActionBar(player, "<#E08A98>枪械状态写入失败，本次开火已取消")
            Deny.NOT_GUN, Deny.NBT_MISSING, Deny.BUSY, Deny.FORCED_STOP -> Unit
        }
        return deny(player, reason.code)
    }

    /**
     * 计算阶段：只在内存里推演这一发之后的枪械状态，不产生任何副作用（随机数除外）。
     */
    private fun computeShot(ctx: ShotContext): ShotPlan {
        val gun = ctx.gun
        val ammo = ctx.ammo!!
        val effectiveGunState = ctx.gunState.copy(heat = ctx.currentHeat)

        // 先扣弹：膛内优先，否则弹匣末位
        var working = if (ctx.fromChamber) {
            effectiveGunState.copy(chamber = 0, chamberAmmoId = null)
        } else {
            val remaining = effectiveGunState.magAmmo.toMutableList()
            remaining.removeAt(remaining.lastIndex)
            effectiveGunState.copy(magAmmo = remaining)
        }

        // 耐久比（本发开火前）：散布 / 后坐 / 卡壳率 / 弹速都吃它
        val durabilityRatio = durabilityRatio(gun, working.durability)

        // 散布（P3：耐久削弱 + 连发增长 + ADS/scope）
        val spreadDegrees = computeSpread(
            ctx.player, gun, ammo, ctx.state.ads, ctx.heatTier, working.durability, ctx.state.shotIndex,
            // 散布收窄只认「显式配置的缩放」（枪的 usage.zoom / 瞄具倍率），与视野倍率保持同一套规则
            GunAim.spreadZoom(gun, ctx.held),
        )

        // 热量（每发热量已含环境修正）
        val newHeat = (working.heat + gun.heatPerShot.coerceAtLeast(0.0)).coerceIn(0.0, ctx.heatCapacity)
        working = working.copy(heat = newHeat)

        // 耐久磨损（P3）：穿甲越高的子弹越费枪；层级环境可再修正
        val wearAmount = GunEnvironment.wear(
            ctx.env,
            GunSettings.wear.perShot * (1.0 + ammo.penetration / 100.0 * GunTuning.wearPenetrationFactor),
        )
        val newDurability = (working.durability - wearAmount).coerceAtLeast(0.0)
        working = working.copy(
            durability = newDurability,
            worn = (working.worn + GunTuning.wornPerShot).coerceIn(0.0, 1.0),
        )

        // 卡壳 roll（P3：命中后按 `combat.jam.severe-ratio` 升级为严重故障 jam=2）
        // 入水标记（GunState.wetJam）：完全浸没时被打上的枪，下一次开火必定卡壳。
        // 只强制 jam=1（可拉栓解除的普通卡壳），不走严重故障升级；开完这一枪就清标记。
        val jamChance = computeJamChance(gun, ammo, working.durability, ctx.heatTier)
        var jammedFatal = false
        if (working.wetJam) {
            working = working.copy(jam = 1, wetJam = false)
        } else if (Random.nextDouble() * 100.0 < jamChance) {
            jammedFatal = Random.nextDouble() < GunTuning.severeJamRatio
            working = working.copy(jam = if (jammedFatal) 2 else 1)
        }
        return ShotPlan(working, ammo, durabilityRatio, spreadDegrees, newHeat, newDurability, jammedFatal)
    }

    /**
     * 提交阶段：一次性落盘并回读校验；失败时不生成子弹、不扣体力，也不施加后坐。
     */
    private fun commitShot(ctx: ShotContext, plan: ShotPlan): ShotResult {
        val player = ctx.player
        val held = ctx.held
        val gun = ctx.gun
        val state = ctx.state
        val working = plan.working

        if (!GunInstance.write(held, working)) return reject(ctx, Deny.WRITE, continuous = false)
        try {
            player.inventory.setItemInMainHand(held)
        } catch (_: Exception) {
        }
        // 射速时钟只在真正开火后推进（被闸门挡下或写入失败都不消耗这一发的时间片）
        ctx.clock?.let { it.nextShotAt = advanceFireClock(it.nextShotAt, ctx.tick, ctx.interval) }

        // 耐久刚变过：把新值写进物品名称（不必等下一个 HUD 周期）
        GunNameplate.refreshHeld(player, held, gun, working)
        // 手部体力：统一走 HandStamina.spend（顺带刷新「最后一次消耗时间」，5 秒后才开始自然回复）
        ctx.data?.let { io.github.zzzyyylllty.chotentech.data.HandStamina.spend(player, it, ctx.staminaCost) }
        applyRecoil(gun, plan.ammo, state, plan.durabilityRatio)
        GunStateManager.noteHeat(player, plan.newHeat)

        // 生成子弹：每颗弹丸重新做一次圆锥采样；伤害仍是 AmmoData.damage/颗，不除以弹丸数。
        // 弹药消耗、后坐、热量、磨损与卡壳均已在上方按“一次开火”结算，不能放进这个循环。
        val shotId = shotIds.incrementAndGet()
        val speedMultiplier = bulletSpeedMultiplier(plan.durabilityRatio)
        val baseDirection = player.eyeLocation.direction
        var origin = player.eyeLocation.clone().add(baseDirection.clone().multiply(0.6))
        repeat(plan.ammo.pellets.coerceAtLeast(1)) {
            val direction = spreadDirection(baseDirection, plan.spreadDegrees)
            origin = player.eyeLocation.clone().add(direction.clone().multiply(0.6))
            GunBallistics.spawn(player, origin, direction, plan.ammo, gun, speedMultiplier = speedMultiplier, shotId = shotId)
        }

        // 音效 / 枪口粒子：suppressor > 0 的最小值即消音倍率，无配件为 1。
        val suppressor = AddonManager.suppressor(held, gun).coerceIn(0.0, 1.0)
        playSound(player, GunSettings.sounds.fire, suppressor.toFloat(), 1.0f)
        try {
            player.world.spawnParticle(Particle.SMOKE, origin, if (suppressor < 1.0) 1 else 3, 0.05, 0.05, 0.05)
            if (suppressor >= 1.0) {
                player.world.spawnParticle(Particle.FLAME, origin, 1, 0.02, 0.02, 0.02)
            }
        } catch (_: Exception) {
        }

        if (plan.jammedFatal) {
            sendActionBar(player, "<#E08A98>严重故障！ <#A9B4C3>| <#EFDF8F>需要排障（按 F 打开菜单）")
        } else if (working.jam == 1) {
            sendActionBar(player, "<#E08A98>卡壳！ <#A9B4C3>| <#EFDF8F>右键拉栓")
        } else if (plan.newDurability <= 0.0) {
            sendActionBar(player, "<#E08A98>枪械已损坏 <#A9B4C3>| <#EFDF8F>只能当钝器使用（左键近战）")
        }

        // 计时：射速闸门已改用 tick 时钟；墙钟 lastShotMs 仍供停火重置 / 延迟回中 / 模型残留使用
        val fullTime = try {
            player.world.fullTime
        } catch (_: Exception) {
            0L
        }
        state.lastShotTick = fullTime
        state.lastShotAt = fullTime
        state.lastShotMs = System.currentTimeMillis()
        state.shotIndex++
        recordResult(player, "fired")
        return ShotResult.FIRED
    }

    // ==================== 损坏近战（P3） ====================

    /**
     * 耐久归零后的「纯近战」分支。
     *
     * - 目标：**视线锥内、距离 [GunSettings.brokenMelee] 的 `range` 格以内、最近的一个** [LivingEntity]
     *   （排除自己 / 创造观察者 / 无敌实体；用 `hasLineOfSight` 挡墙）
     * - 伤害：固定 [GunSettings.brokenMelee]`.damage`（默认 3.0），**不吃** `attack_damage` / 暴击 / 增伤，
     *   但仍走 [DamageManager.calculateDamage] 的通用减免
     * - 冷却：`cooldown-ticks`（默认 20 tick），冷却中左键只提示「枪托还在冷却」
     * - 反馈：`entity.player.attack.crit` 音效 + [Particle.SWEEP_ATTACK]
     *
     * ### 为什么要打 `chotentech_gun_hit` metadata
     * `target.damage(...)` 会再次触发 `AttackListener.onEntityDamageByEntity`，
     * 那边会按近战类型再算一遍增伤 / 暴击 / 护甲，等于把固定 3 点打两遍。
     * 所以这里沿用 [GunDamage.applyHit] 的做法：施加伤害前后挂/摘
     * [GunDamage.HIT_METADATA]（`try/finally` 保证一定摘掉）。
     */
    fun brokenMelee(player: Player) {
        val state = GunStateManager.state(player)
        // 冷却与去重都用墙钟：世界 tick 被 `/tick freeze` 冻住时，用 tick 会永远解不开。
        val nowMs = System.currentTimeMillis()
        // 同一 tick 内可能既收到 PlayerInteractEvent 又收到 EntityDamageByEntityEvent：
        // 已经在本 tick 命中过就静默返回，不重复结算也不刷「冷却」提示。
        // 去重键按 50ms 分桶（≈1 tick）—— 之前用 world.fullTime，冻结时第二次挥击起直接失效。
        val bucket = nowMs / 50L
        if (state.meleeLastTick == bucket && bucket > 0L) return

        val cooldown = GunSettings.brokenMelee.cooldownTicks.coerceAtLeast(0)
        val cooldownMs = cooldown * 50L
        if (cooldownMs > 0L && state.meleeLastMs > 0L && nowMs - state.meleeLastMs < cooldownMs) {
            val left = cooldownMs - (nowMs - state.meleeLastMs)
            sendActionBar(player, "<#E08A98>枪托还在冷却 <#A9B4C3>| <#EFDF8F>${fmt1(left / 1000.0)}s")
            return
        }

        val range = GunSettings.brokenMelee.range.coerceAtLeast(0.5)
        val target = meleeTarget(player, range)
        if (target == null) {
            sendActionBar(player, "<#DFBD7C>枪械已损坏 <#A9B4C3>| <#EFDF8F>挥空（${fmt(range)} 格内没有目标）")
            return
        }

        // 固定伤害：只走通用减免，不吃 attack_damage / 暴击 / 增伤
        val raw = GunSettings.brokenMelee.damage.coerceAtLeast(0.0) *
            (1.0 - io.github.zzzyyylllty.chotentech.function.body.BodyHealthManager.armPenalties(player).melee)
        val damage = try {
            DamageManager.calculateDamage(raw, DamageType.PHYSICAL, target)
        } catch (_: Exception) {
            raw
        }

        if (!damage.isFinite() || damage <= 0.0) {
            sendActionBar(player, "<#DFBD7C>这一下没有造成伤害")
            return
        }

        // 冷却绑定“成功找到目标并发起挥击”，不绑定生命值变化。
        // 目标无敌帧或其它插件取消事件时，也不能让玩家每 tick 重复触发 damage()。
        state.meleeLastTick = bucket
        state.meleeLastMs = nowMs
        val plugin = try {
            BukkitPlugin.getInstance()
        } catch (_: Throwable) {
            null
        }
        val applied = try {
            if (plugin != null) {
                target.setMetadata(GunDamage.HIT_METADATA, FixedMetadataValue(plugin, true))
                target.setMetadata(GunDamage.MELEE_METADATA, FixedMetadataValue(plugin, true))
            }
            target.damage(damage, player)
            true
        } catch (_: Exception) {
            false
        } finally {
            try {
                if (plugin != null) {
                    target.removeMetadata(GunDamage.HIT_METADATA, plugin)
                    target.removeMetadata(GunDamage.MELEE_METADATA, plugin)
                }
            } catch (_: Exception) {
            }
        }

        if (!applied) {
            sendActionBar(player, "<#DFBD7C>这一下没有造成伤害")
            return
        }

        // 音效 + 粒子
        try {
            player.world.playSound(target.location, "entity.player.attack.crit", 1.0f, 1.0f)
        } catch (_: Exception) {
        }
        try {
            val center = target.location.clone().add(0.0, target.height / 2.0, 0.0)
            player.world.spawnParticle(Particle.SWEEP_ATTACK, center, 1, 0.0, 0.0, 0.0)
        } catch (_: Exception) {
        }
        sendActionBar(player, "<#DFBD7C>枪托猛击 <#A9B4C3>| <#EFDF8F>${fmt(damage)} 伤害")
    }

    /**
     * 视线锥内最近的可击打目标。
     *
     * 判定顺序：存活实体 → 排除自己 / 旁观者 → 在 [range] 内 → 与视线夹角在
     * `combat.melee.cone-dot` 以内（默认 ~35°）→ 有视线。
     * 用「命中点在夹角内」而不是严格的射线求交，是为了让近战在近距离不会因为瞄偏几像素就落空。
     */
    private fun meleeTarget(player: Player, range: Double): LivingEntity? {
        val eye = player.eyeLocation
        val direction = eye.direction.clone().normalize()
        val coneDot = GunTuning.meleeConeDot
        val nearby = try {
            player.getNearbyEntities(range, range, range)
        } catch (_: Exception) {
            emptyList<org.bukkit.entity.Entity>()
        }
        var best: LivingEntity? = null
        var bestDistance = Double.MAX_VALUE
        for (entity in nearby) {
            if (entity !is LivingEntity) continue
            if (entity == player || entity.isDead) continue
            // 不可伤害的目标不参与选靶：否则冷却会被「选中一个打不动的目标」白白浪费，
            // 反而跳过它身后真正能打到的那个。
            if (entity.isInvulnerable) continue
            if (entity is Player &&
                (entity.gameMode == GameMode.SPECTATOR || entity.gameMode == GameMode.CREATIVE)
            ) continue
            val target = entity
            val center = target.location.clone().add(0.0, target.height / 2.0, 0.0)
            val toTarget = center.toVector().subtract(eye.toVector())
            val distance = toTarget.length()
            if (distance <= 1e-4 || distance > range) continue
            val dot = toTarget.multiply(1.0 / distance).dot(direction)
            if (dot < coneDot) continue
            val visible = try {
                player.hasLineOfSight(target)
            } catch (_: Exception) {
                true
            }
            if (!visible) continue
            if (distance < bestDistance) {
                bestDistance = distance
                best = target
            }
        }
        return best
    }

    // ==================== 散布 ====================

    /**
     * 最终散布（度）。
     *
     * ```
     * accuracy        = clamp(gun.accuracy + ammo.accuracy, 0..100)
     * spreadBase      = (100 - accuracy) * k / 100
     * barrelMult      = 1 - min(0.25, barrelLength * barrel-per-meter)
     * durabilitySpread= 1 + (1 - durabilityRatio) * spread-penalty     // 默认耐久见底散布 ×1.6
     * burstSpread     = min(burst-max, 1 + shotIndex * burst-per-shot) // 默认 min(1.5, 1 + n * 0.03)
     * situational     = 潜行 / 滞空 / 移动 / 受伤 各自倍率之积
     * heatSpread      = 热量档位系数（1.0 / 1.15 / 1.35 / 1.70）
     * adsMult         = scope.enabled && ADS ? spread.ads / zoom : 1.0
     * 结果            = spreadBase * barrelMult * durabilitySpread * burstSpread * situational
     *                 * heatSpread * adsMult        → clamp(0..45)
     * ```
     *
     * @param durability 当前耐久（用于耐久削弱）；缺省视为满耐久（外部只读展示用）
     * @param shotIndex 本次开火**之前**已经打出的发数（0 表示这是第一发）
     * @param zoom ADS 时按瞄具倍率额外收窄（1 = 不收窄）
     */
    fun computeSpread(
        player: Player,
        gun: GunData,
        ammo: AmmoData,
        ads: Boolean,
        heatTier: Int,
        durability: Double = gun.attributes.durability,
        shotIndex: Int = 0,
        zoom: Double = 1.0,
    ): Double {
        val cfg = GunSettings.spread
        val accuracy = ((gun.attributes.accuracy + ammo.accuracy) * (1.0 - io.github.zzzyyylllty.chotentech.function.body.BodyHealthManager.armPenalties(player).accuracy)).coerceIn(0.0, 100.0)
        val spreadBase = (100.0 - accuracy) * cfg.k / 100.0
        val barrelMult = 1.0 - minOf(0.25, gun.attributes.barrelLength * cfg.barrelPerMeter)

        var situational = 1.0
        if (player.isSneaking) situational *= cfg.sneaking
        if (!player.isOnGround) situational *= cfg.air
        if (isMoving(player)) situational *= cfg.moving
        if (isHurt(player)) situational *= cfg.hurt

        val durabilitySpread = 1.0 + (1.0 - durabilityRatio(gun, durability)) * GunTuning.durabilitySpreadPenalty
        val burstSpread = (1.0 + shotIndex.coerceAtLeast(0) * GunTuning.burstSpreadPerShot)
            .coerceAtMost(GunTuning.burstSpreadMax)
        // ADS 收窄由 scope.enabled 控制（P3 只读开关，不做 FOV / 热成像）
        val adsMult = if (ads && GunSettings.scope.enabled) {
            cfg.ads / zoom.coerceIn(1.0, 8.0)
        } else 1.0

        val total = spreadBase * barrelMult * durabilitySpread * burstSpread *
            situational * GunSettings.heatSpreadMultiplier(heatTier) * adsMult
        return total.coerceIn(0.0, 45.0)
    }

    /** 耐久比（0..1）；`attributes.durability <= 0` 时视为满耐久（没有耐久概念的枪不该被扣散布）。 */
    fun durabilityRatio(gun: GunData, durability: Double): Double {
        val max = gun.attributes.durability
        if (max <= 0.0) return 1.0
        return (durability / max).coerceIn(0.0, 1.0)
    }

    /** 耐久对弹速的系数：`floor + (1 - floor) * ratio`（默认满耐久 1.0，见底 0.85）。 */
    fun bulletSpeedMultiplier(durabilityRatio: Double): Double {
        val floor = GunTuning.durabilitySpeedFloor.coerceIn(0.0, 1.0)
        return floor + (1.0 - floor) * durabilityRatio.coerceIn(0.0, 1.0)
    }

    /**
     * 「移动中」判定。
     *
     * 优先用 1 tick 循环记录的位移（见 [PlayerGunSession.trackMovement]）：玩家的
     * `getVelocity()` 在正常走路时几乎为 0，以前 `spread.moving` 基本永远不生效。
     * 还没采样到足够数据时回退到旧的 velocity 判断。
     */
    private fun isMoving(player: Player): Boolean {
        val session = PlayerGunSessions.peek(player)
        if (session != null && session.movementTracked) return session.isMovingByPosition()
        val velocity = player.velocity
        return abs(velocity.x) > 0.05 || abs(velocity.z) > 0.05
    }

    /**
     * 「刚受伤」：原版受伤后 `noDamageTicks` 会从 20 递减，> 0 即最近 1 秒内被打过。
     * 再叠加「血量不满」过滤，避免自然回血期间被误判。
     */
    private fun isHurt(player: Player): Boolean =
        player.noDamageTicks > 0 && player.health < player.maxHealth - 0.5

    /**
     * 把单位方向向量散到一个球冠内（圆锥均匀采样）。
     */
    private fun spreadDirection(direction: Vector, degrees: Double): Vector {
        val forward = direction.clone().normalize()
        if (degrees <= 1e-4) return forward

        val tan = tan(Math.toRadians(degrees.coerceIn(0.0, 45.0)))
        val theta = Random.nextDouble() * Math.PI * 2.0
        val radius = sqrt(Random.nextDouble()) * tan

        val up = if (abs(forward.y) > 0.99) Vector(1.0, 0.0, 0.0) else Vector(0.0, 1.0, 0.0)
        val right = forward.clone().crossProduct(up).normalize()
        val realUp = right.clone().crossProduct(forward).normalize()

        val result = forward.clone()
            .add(right.multiply(cos(theta) * radius))
            .add(realUp.multiply(sin(theta) * radius))
        return if (result.lengthSquared() < 1e-9) forward else result.normalize()
    }

    // ==================== 后坐 ====================

    /**
     * 后坐曲线采样（P3 核心）：**关键帧线性插值**。
     *
     * - 键按发数升序排列；
     * - `shotIndex` 正好落在某个键上 → 取该键的值；
     * - 落在两键之间 → 线性插值（`v0 + (v1 - v0) * (n - k0) / (k1 - k0)`）；
     * - 小于首键 → 取首键值；大于末键 → 取末键值；
     * - 空曲线 → 返回 1.0（中性系数）。
     *
     * 约定：`recoilPattern` 的键从 1 开始（第 1 发），`shakePattern` 的键从 0 开始
     * （0 = 未开火时的基准），调用方按各自语义传入 `shotIndex` 即可，本函数不做 ±1 修正。
     */
    fun samplePattern(pattern: Map<Int, Double>, shotIndex: Int): Double {
        if (pattern.isEmpty()) return 1.0
        val keys = pattern.keys.sorted()
        val first = keys.first()
        val last = keys.last()
        if (shotIndex <= first) return pattern[first] ?: 1.0
        if (shotIndex >= last) return pattern[last] ?: 1.0
        // 找到夹住 shotIndex 的相邻两键
        for (index in 0 until keys.size - 1) {
            val low = keys[index]
            val high = keys[index + 1]
            if (shotIndex == low) return pattern[low] ?: 1.0
            if (shotIndex in low..high) {
                val vLow = pattern[low] ?: return 1.0
                val vHigh = pattern[high] ?: return vLow
                if (high == low) return vLow
                val t = (shotIndex - low).toDouble() / (high - low).toDouble()
                return vLow + (vHigh - vLow) * t
            }
        }
        return pattern[last] ?: 1.0
    }

    /**
     * 把这一发的后坐冲量累加到玩家状态上（视角由 [GunStateManager] 的 tick 循环施加）。
     *
     * ```
     * n       = 本次开火前的 shotIndex + 1（第几发，1 起）
     * kickP   = recoilV * samplePattern(recoilPattern, n)
     *           * (ammo.recoil/100) * speed * 0.1 * (ADS?ads-multiplier:1) * (1 + (1-耐久比)*recoil-penalty)
     * kickYaw = recoilH * samplePattern(shakePattern, shotIndex)
     *           * (ammo.recoil/100) * speed * 0.1 * (ADS?ads-multiplier:1) * (1 + (1-耐久比)*recoil-penalty)
     * ```
     * `kickYaw` 的符号即方向（**正 = 右、负 = 左**，`shakePattern` 里直接写负数就是往左飘）。
     * 后坐**速度**按 `combat.recoil.velocity-cap` 夹取，累积偏移按 `recoil.max-accumulation` 夹取（两者独立）。
     */
    private fun applyRecoil(
        gun: GunData,
        ammo: AmmoData,
        state: PlayerGunState,
        durabilityRatio: Double,
    ) {
        val cfg = GunSettings.recoil
        val index = state.shotIndex + 1
        val patternV = samplePattern(gun.recoilPattern, index)
        // shakePattern 从第 0 发开始计，直接原样用 shotIndex；空曲线 = 没有水平后坐
        val patternY = if (gun.shakePattern.isEmpty()) 0.0 else samplePattern(gun.shakePattern, state.shotIndex)
        val ammoMult = (ammo.recoil / 100.0).coerceIn(0.0, 5.0)
        val adsMult = if (state.ads) GunTuning.adsRecoilMultiplier else 1.0
        // P3：枪越旧后坐越大（默认最多 +30%）
        val wearMult = 1.0 + (1.0 - durabilityRatio.coerceIn(0.0, 1.0)) * GunTuning.durabilityRecoilPenalty
        val scale = cfg.speed * 0.1 * ammoMult * adsMult * wearMult

        state.recoilVelP += gun.attributes.recoilV * patternV * scale
        state.recoilVelY += gun.attributes.recoilH * patternY * scale

        // 兜底：速度与累积偏移都不允许无限大（两者上限分开配置）
        val velocityCap = GunTuning.recoilVelocityCap.coerceAtLeast(0.0)
        state.recoilVelP = state.recoilVelP.coerceIn(-velocityCap, velocityCap)
        state.recoilVelY = state.recoilVelY.coerceIn(-velocityCap, velocityCap)
        val offsetCap = cfg.maxAccumulation.coerceAtLeast(0.0)
        state.recoilPitch = state.recoilPitch.coerceIn(-offsetCap, offsetCap)
        state.recoilYaw = state.recoilYaw.coerceIn(-offsetCap, offsetCap)
    }

    // ==================== 卡壳 ====================

    /**
     * 卡壳率：
     * ```
     * jamChance = gun.jamChance（含层级环境修正）
     *           * (1 + (1 - durability/maxDurability) * wear-factor)   // 耐久磨损（默认 2）
     *           * (ammo.stuckChance/100 * 0.5 + 0.5)                   // 子弹质量
     *           * heatJamMultiplier(tier)                              // 热量档位
     * ```
     * 单位是百分比（`Random.nextDouble() * 100 < jamChance` 判定）。
     * 判定命中后由 [computeShot] 再按 `combat.jam.severe-ratio`（默认 5%）决定是 `jam = 1` 还是 `jam = 2`。
     */
    fun computeJamChance(gun: GunData, ammo: AmmoData, durability: Double, heatTier: Int): Double {
        val wearFactor = 1.0 + (1.0 - durabilityRatio(gun, durability)) * GunTuning.jamWearFactor
        val ammoFactor = (ammo.stuckChance / 100.0 * 0.5 + 0.5).coerceAtLeast(0.0)
        return (gun.jamChance * wearFactor * ammoFactor * GunSettings.heatJamMultiplier(heatTier))
            .coerceIn(0.0, 100.0)
    }

    // ==================== 工具 ====================

    private fun playSound(player: Player, key: String, volume: Float, pitch: Float) {
        try {
            player.world.playSound(player.location, key, volume, pitch)
        } catch (_: Exception) {
        }
    }

    private fun sendActionBar(player: Player, message: String) {
        try {
            GunPrompt.show(player, message)
        } catch (_: Exception) {
        }
    }

    private fun percent(value: Double, capacity: Double): Int {
        if (capacity <= 0.0) return 0
        return ((value / capacity) * 100.0).roundToInt().coerceIn(0, 999)
    }

    private fun fmt(value: Double): String {
        val rounded = Math.round(value * 10.0) / 10.0
        return if (rounded == rounded.toLong().toDouble()) {
            rounded.toLong().toString()
        } else {
            String.format(Locale.US, "%.1f", rounded)
        }
    }

    private fun fmt1(value: Double): String = String.format(Locale.US, "%.1f", value)
}
