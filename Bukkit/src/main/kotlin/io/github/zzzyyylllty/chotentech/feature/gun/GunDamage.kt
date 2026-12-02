package io.github.zzzyyylllty.chotentech.feature.gun

import io.github.zzzyyylllty.chotentech.util.devLog
import io.github.zzzyyylllty.chotentech.damage.DamageManager
import io.github.zzzyyylllty.chotentech.damage.DamageType
import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Player
import org.bukkit.event.entity.EntityDamageByEntityEvent
import org.bukkit.event.entity.EntityDamageEvent
import org.bukkit.metadata.FixedMetadataValue
import taboolib.common.platform.event.EventPriority
import taboolib.common.platform.event.SubscribeEvent
import taboolib.platform.BukkitPlugin
import java.util.UUID
import kotlin.random.Random

/**
 * 子弹命中结算。
 *
 * 结算链：
 * 0. 目标不可伤害（创造 / 旁观 / invulnerable）→ 整体作废（先判，再解析护甲）
 * 1. 距离衰减
 * 2. 暴击（`ammo.critChance`，倍率 `combat.crit-multiplier`，默认 ×1.5）
 * 3. 护甲减伤 [ArmorManager.mitigate]（护甲件按「一次开火」缓存）或通用物理减免 [DamageManager.calculateDamage]
 * 4. `target.damage(...)`，施加前后挂/摘 `chotentech_gun_hit` metadata，
 *    让 [io.github.zzzyyylllty.chotentech.listener.AttackListener] 不再二次结算
 * 5. 由通用致命伤拦截器结算肢体韧性
 * 6. 沿弹道方向的轻微击退（`damage.knockback`，默认 0.08）
 */
object GunDamage {

    /** 命中时给受害者打的标记：AttackListener 看到它就跳过自己那套结算。 */
    const val HIT_METADATA = "chotentech_gun_hit"
    /** 仅用于标识损坏枪械的固定枪托伤害，供通用监听器跳过属性改写。 */
    const val MELEE_METADATA = "chotentech_gun_broken_melee"

    // ==================== 诊断计数 ====================

    /** 进入结算的次数（含被取消的）。 */
    @Volatile
    var settlements: Long = 0L
        private set

    /** 真正生效（事件没被取消、没抛异常）的次数。 */
    @Volatile
    var appliedCount: Long = 0L
        private set

    /** 因为伤害算出 0 / 非有限值而直接放弃的次数。 */
    @Volatile
    var droppedZero: Long = 0L
        private set

    /** 一次 damage() 调用的取消状态；嵌套伤害必须各自拥有独立上下文。 */
    private data class HitContext(
        val targetId: UUID,
        var cancelled: Boolean = false,
        /** 伤害被原版无敌帧吞掉（没有派发伤害事件）。 */
        var swallowed: Boolean = false,
    )

    /**
     * Bukkit 的 damage() 在主线程同步派发事件。使用线程局部栈而不是单个布尔值，
     * 保证监听器触发嵌套伤害时，内层调用不会覆盖或清理外层调用的状态。
     */
    private val hitContexts = ThreadLocal.withInitial { ArrayDeque<HitContext>() }

    // ==================== 无敌帧放行 ====================

    /**
     * 目标身上「最近一次枪械命中」的记录。
     *
     * [cause] 是那次命中生效后目标的 `lastDamageCause`（事件对象本身）：之后只要目标又吃了
     * 任何别的伤害，`lastDamageCause` 就会换成别的对象，据此判断当前的无敌帧是不是我们留下的。
     */
    private class IframeStamp(
        val shotId: Long,
        val shooter: UUID,
        val cause: EntityDamageEvent?,
        val tick: Long,
    )

    /** 目标 uuid → 最近一次枪械命中（只在主线程读写）。 */
    private val iframeStamps = HashMap<UUID, IframeStamp>()

    /**
     * 是否跳过原版无敌帧（纯函数，便于单测）。
     *
     * 原版 `LivingEntity.hurt()` 在 `noDamageTicks > maxNoDamageTicks/2` 且伤害不高于上一击时
     * 直接返回、连事件都不派发 —— 霰弹同 tick 的第 2..N 颗弹丸会全部失效。
     * 以前的修法是「每颗弹丸都清零无敌帧」，这同时绕过了近战、怪物、别的射手造成的无敌帧。
     *
     * 现在只在**当前无敌帧确实来自枪械命中**时放行，并且：
     * - 同一次开火（同一 shotId，霰弹的多颗弹丸）之间永远放行；
     * - 同一射手的不同开火之间，由 `combat.invulnerability.same-shooter-bypass` 决定
     *   （默认放行，否则连发武器在 10 tick 无敌窗口里的后续子弹会被原版吞掉）。
     */
    internal fun iframeBypass(
        iframesFromGun: Boolean,
        sameShot: Boolean,
        sameShooter: Boolean,
        allowSameShooter: Boolean,
    ): Boolean = iframesFromGun && (sameShot || (allowSameShooter && sameShooter))

    private fun shouldBypassIframes(target: LivingEntity, bullet: Bullet, tick: Long): Boolean {
        if (target.noDamageTicks <= 0) return false
        val stamp = iframeStamps[target.uniqueId] ?: return false
        val fromGun = stamp.cause?.let { cause ->
            try {
                target.lastDamageCause === cause
            } catch (_: Exception) {
                false
            }
        } ?: (stamp.tick == tick)
        return iframeBypass(
            iframesFromGun = fromGun,
            sameShot = bullet.shotId > 0L && stamp.shotId == bullet.shotId,
            sameShooter = stamp.shooter == bullet.owner,
            allowSameShooter = GunTuning.sameShooterIframeBypass,
        )
    }

    private fun recordStamp(target: LivingEntity, bullet: Bullet, tick: Long) {
        if (iframeStamps.size > 512) {
            iframeStamps.entries.removeIf { tick - it.value.tick > 40L }
        }
        val cause = try {
            target.lastDamageCause
        } catch (_: Exception) {
            null
        }
        iframeStamps[target.uniqueId] = IframeStamp(bullet.shotId, bullet.owner, cause, tick)
    }

    /** 清掉某个实体的无敌帧记录（玩家下线 / 关服时可调用）。 */
    fun forget(entityId: UUID) {
        iframeStamps.remove(entityId)
    }

    fun clearAll() {
        iframeStamps.clear()
    }

    /** 在 Bukkit damage() 同步派发完成后，只更新当前目标对应的最内层上下文。 */
    @SubscribeEvent(priority = EventPriority.MONITOR)
    fun observeDamage(event: EntityDamageEvent) {
        if (!event.entity.hasMetadata(HIT_METADATA) || !event.isCancelled) return
        val context = hitContexts.get().lastOrNull { it.targetId == event.entity.uniqueId }
            ?: return
        // metadata 存在期间可能有嵌套的环境伤害；只有当前枪手造成的实体伤害
        // 或直接 damage() 产生的无 damager 事件，才属于枪械命中上下文。
        if (event is EntityDamageByEntityEvent && event.damager !is Player) return
        context.cancelled = true
    }

    /**
     * 距离衰减系数。
     *
     * ```
     * d <= range          → 1.0
     * range < d <= 2range → 1.0 - 0.6 * (d - range) / range
     * d > 2range          → 0.4 * max(0, 1 - (d - 2range) / (2range))
     * ```
     */
    fun distanceFactor(distance: Double, range: Double): Double {
        val r = range.coerceAtLeast(1.0)
        val d = distance.coerceAtLeast(0.0)
        return when {
            d <= r -> 1.0
            d <= 2.0 * r -> (1.0 - 0.6 * (d - r) / r).coerceIn(0.0, 1.0)
            else -> (0.4 * (1.0 - (d - 2.0 * r) / (2.0 * r))).coerceIn(0.0, 1.0)
        }
    }

    /**
     * 命中结算（由 [GunBallistics] 在主线程调用）。
     */
    fun applyHit(
        bullet: Bullet,
        target: LivingEntity,
        hitPoint: Location,
        hitDistance: Double = bullet.traveled,
    ) {
        // 目标不可伤害时整体作废：原版对创造模式玩家 / `invulnerable` 实体根本不会派发
        // `EntityDamageEvent`，`observeDamage` 收不到取消信号，于是后面的护甲损耗、
        // 击退、命中音效都会错误发生。
        //
        // 为什么在调用前判断而不是看 `damage()` 的返回值：这个 API 版本里
        // `damage(double, Entity)` 返回 `Unit`（只有 `damage(double)` 返回 Boolean），
        // 带着射手调用时拿不到结果，所以必须提前判定。
        // 放在最前面：不可伤害的目标连护甲 NBT 都不必解析。
        if (target.isInvulnerable || (target is Player && target.gameMode.isInvulnerable)) {
            devLog { "[Gun] 命中目标不可伤害，跳过结算 target=${target.type}" }
            return
        }

        val tick = GunBallistics.currentTick
        val range = bullet.gun.attributes.range
        var damage = bullet.damage * distanceFactor(hitDistance, range)

        // 暴击
        val crit = Random.nextDouble() * 100.0 < bullet.ammo.critChance
        if (crit) {
            damage *= GunTuning.critMultiplier
        }

        // P5：mitigate 只计算，耐久由这里显式落盘。关闭替代模式时仍计算本次护甲损耗，
        // 但最终伤害保持 P1 的通用物理减免，且不使用护甲减伤。
        // 护甲件按「一次开火 × 目标」缓存：霰弹 8 颗弹丸只解析一次 4 个装备槽的 NBT。
        val raw = damage
        val armorPieces = ArmorManager.piecesForShot(target, bullet.shotId, tick)
        val mitigation = ArmorManager.mitigate(raw, bullet.ammo, target, hitPoint, crit, armorPieces)
        val part = ArmorManager.hitPart(target, hitPoint)
        // 直接复用 mitigate 内部筛出的护甲件，减伤与耐久扣减保证是同一套护甲。
        val covered = mitigation.pieces

        if (GunSettings.armor.replacesAttributeDefense) {
            // 新链：距离/暴击 → 护甲减伤 → damage；不再走 defense 属性，避免二次减伤。
            damage = mitigation.damage
        } else {
            // 兼容链：保留 P1 的通用物理减免；护甲只承受耐久损耗，不重复减伤。
            damage = try {
                DamageManager.calculateDamage(raw, DamageType.PHYSICAL, target)
            } catch (_: Exception) {
                raw
            }
        }

        if (!damage.isFinite() || damage <= 0.0) {
            droppedZero++
            devLog {
                "[Gun] 命中结算被丢弃：伤害=$damage（原始=$raw，" +
                    "护甲减伤=${mitigation.damage}，替换防御=${GunSettings.armor.replacesAttributeDefense}）"
            }
            return
        }

        val plugin = try {
            BukkitPlugin.getInstance()
        } catch (_: Throwable) {
            null
        }
        val shooter = try {
            Bukkit.getPlayer(bullet.owner)
        } catch (_: Exception) {
            null
        }

        // 施加伤害（打标记 → 结算 → 摘标记），以当前这一次同步 damage() 调用确认事件是否取消。
        // Bukkit 的生命值不是可靠的“命中结果”：吸收心、无敌帧和其它伤害插件
        // 都可能让生命值不下降，但伤害调用本身仍已被处理。
        val context = HitContext(target.uniqueId)
        settlements++
        val contexts = hitContexts.get()
        contexts.addLast(context)
        val outcome = try {
            if (plugin != null) {
                target.setMetadata(HIT_METADATA, FixedMetadataValue(plugin, true))
                target.setMetadata("chotentech_body_hit", FixedMetadataValue(plugin, hitPoint.clone()))
            }
            // 同 tick 的多颗弹丸（霰弹）会撞上原版无敌帧（详见 [iframeBypass]）：
            // 只有当前无敌帧是枪械命中留下的、且属于同一次开火（或同一射手，可配置）时才清零，
            // 其它来源造成的无敌帧保持原版行为。
            if (shouldBypassIframes(target, bullet, tick)) target.noDamageTicks = 0
            val causeBefore = target.lastDamageCause
            if (shooter != null) {
                target.damage(damage, shooter)
            } else {
                target.damage(damage)
            }
            // 没放行的命中撞上别的来源留下的无敌帧时，原版直接吞掉、不派发事件 ——
            // lastDamageCause 不会更新。此时不能当成「已命中」：不扣护甲、不击退、不记 stamp。
            context.swallowed = target.lastDamageCause === causeBefore
            !context.cancelled && !context.swallowed
        } catch (_: Exception) {
            false
        } finally {
            if (contexts.isNotEmpty() && contexts.last() === context) {
                contexts.removeLast()
            } else {
                contexts.remove(context)
            }
            if (contexts.isEmpty()) hitContexts.remove()
            try {
                if (plugin != null) {
                    target.removeMetadata(HIT_METADATA, plugin)
                    target.removeMetadata("chotentech_body_hit", plugin)
                }
            } catch (_: Exception) {
            }
        }
        // 此前已在调用前判定目标可伤害，所以这里只需看事件是否被取消。
        if (!outcome) {
            devLog {
                "[Gun] 命中结算被打断 target=${target.type} 伤害=$damage " +
                    "cancelled=${context.cancelled} swallowed=${context.swallowed}（事件被取消 / 被无敌帧吞掉 / damage() 抛异常）"
            }
            return
        }
        appliedCount++
        recordStamp(target, bullet, tick)
        devLog { "[Gun] 命中生效 target=${target.type} 伤害=${"%.2f".format(damage)} 暴击=$crit" }

        // 只有伤害实际生效才消耗护甲耐久。
        ArmorManager.applyDurabilityLoss(target, part, mitigation.armorDurabilityLoss, covered)

        // 击退：沿弹道水平方向
        try {
            val knockback = GunSettings.damage.knockback
            if (knockback > 0.0) {
                val dir = org.bukkit.util.Vector(bullet.velocity.x, 0.0, bullet.velocity.z)
                if (dir.lengthSquared() > 1e-6) {
                    val impulse = dir.normalize().multiply(knockback)
                    target.velocity = target.velocity.clone().add(impulse)
                }
            }
        } catch (_: Exception) {
        }

        // 命中音效
        try {
            hitPoint.world?.playSound(hitPoint, GunSettings.sounds.hit, 1.0f, 1.0f)
        } catch (_: Exception) {
        }
    }
}
