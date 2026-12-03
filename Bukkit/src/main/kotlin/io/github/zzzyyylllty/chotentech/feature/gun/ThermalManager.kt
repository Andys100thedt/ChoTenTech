package io.github.zzzyyylllty.chotentech.feature.gun

import com.github.retrooper.packetevents.PacketEvents
import com.github.retrooper.packetevents.event.PacketListener
import com.github.retrooper.packetevents.event.PacketListenerCommon
import com.github.retrooper.packetevents.event.PacketListenerPriority
import com.github.retrooper.packetevents.event.PacketSendEvent
import com.github.retrooper.packetevents.protocol.entity.data.EntityData
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes
import com.github.retrooper.packetevents.protocol.packettype.PacketType
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata
import io.github.zzzyyylllty.chotentech.util.devLog
import org.bukkit.Bukkit
import org.bukkit.FluidCollisionMode
import org.bukkit.entity.Entity
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Player
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * ADS 热成像：**只对瞄准的玩家本人**显示目标发光。
 *
 * ### 为什么不用 `entity.isGlowing = true`
 * 服务端发光位是全服可见的（所有人都看见目标在发光），而且会写进实体存档：
 * 插件异常 / 关服 / 实体被卸载时没来得及恢复，发光就永久残留。
 *
 * ### 现在的做法（packetevents）
 * - 点亮：给观察者单独发一个实体元数据包（index 0 的实体标志位 | 0x40）。
 * - 保持：拦截服务端发给该观察者的元数据包，凡是改到 index 0 的都补上发光位
 *   （否则目标潜行 / 着火 / 疾跑一下，服务端的新标志就把发光冲掉）。
 * - 恢复：从表里移除后，再按服务端真实状态发一次 index 0（不含我们的发光位）。
 * - 服务端的 `isGlowing` 完全不动；实体卸载 / 死亡后客户端自然遗忘，不会残留。
 *
 * 旧版本在服务端写过的 `isGlowing = true` 无法与其它来源区分，这里不做迁移、也不去动它。
 *
 * packetevents 不可用时热成像整体降级为不生效（其余枪械功能不受影响）。
 */
object ThermalManager : PacketListener {

    /** 实体标志位（元数据 index 0）里的发光位。 */
    private const val GLOW_BIT = 0x40

    /** 观察者对单个实体的发光记录；[restoreAt] 为墙钟毫秒。 */
    private class Glow(val entityId: Int, @Volatile var restoreAt: Long)

    /** 观察者 uuid → (实体 uuid → 发光记录)。 */
    private val glowing = ConcurrentHashMap<UUID, ConcurrentHashMap<UUID, Glow>>()

    /** 观察者 uuid → 正在发光的实体 id 集合（包线程只读这个，O(1) 判断）。 */
    private val glowingIds = ConcurrentHashMap<UUID, MutableSet<Int>>()

    /** 观察者 uuid → 距离下一次扫描还剩多少 tick（自减计数，不依赖 `world.fullTime`）。 */
    private val scanCountdown = ConcurrentHashMap<UUID, Long>()

    @Volatile
    private var registeredListener: PacketListenerCommon? = null

    /** 是否已经报告过 packetevents 不可用（只说一次）。 */
    @Volatile
    private var unavailableReported = false

    // ==================== 生命周期 ====================

    /** 懒注册包监听：首次需要热成像时才注册（packetevents 是软依赖，可能晚于本插件加载）。 */
    private fun ensureRegistered(): Boolean {
        if (registeredListener != null) return true
        if (Bukkit.getPluginManager().getPlugin("packetevents") == null) {
            if (!unavailableReported) {
                unavailableReported = true
                devLog("[Gun] 未检测到 packetevents，热成像发光不可用")
            }
            return false
        }
        return try {
            val listener = this.asAbstract(PacketListenerPriority.NORMAL)
            PacketEvents.getAPI().eventManager.registerListener(listener)
            registeredListener = listener
            true
        } catch (e: Throwable) {
            devLog("[Gun] 注册热成像包监听失败: ${e.message}")
            false
        }
    }

    private fun unregister() {
        registeredListener?.let {
            try {
                PacketEvents.getAPI().eventManager.unregisterListener(it)
            } catch (_: Throwable) {
            }
        }
        registeredListener = null
    }

    // ==================== 每 tick ====================

    fun tick(player: Player, state: PlayerGunState, held: org.bukkit.inventory.ItemStack, hasGun: Boolean) {
        if (!hasGun || !state.ads || !AddonManager.hasThermal(held, GunRegistry.gunOf(held)) || !GunSettings.thermal.enabled) {
            clear(player)
            return
        }
        if (!ensureRegistered()) return
        // 发光恢复的截止时间用**墙钟**：世界 tick 在 `/tick freeze` 下不走，用它会永远不恢复。
        val nowMs = System.currentTimeMillis()
        glowing[player.uniqueId]?.let { expire(player, it, nowMs) }

        // 扫描节拍：每个观察者自己的倒计时（以前用 `world.fullTime % interval`，世界冻结时永不扫描）
        val left = (scanCountdown[player.uniqueId] ?: 0L) - 1L
        if (left > 0L) {
            scanCountdown[player.uniqueId] = left
            return
        }
        scanCountdown[player.uniqueId] = GunSettings.thermal.intervalTicks.coerceAtLeast(1L)

        val eye = player.eyeLocation
        val direction = eye.direction.clone().normalize()
        val hit = try {
            player.world.rayTraceBlocks(eye, direction, 32.0, FluidCollisionMode.NEVER, true)
        } catch (_: Exception) { null }
        val center = hit?.hitPosition?.toLocation(player.world)
            ?: eye.clone().add(direction.multiply(32.0))
        val radius = GunSettings.thermal.radius.coerceAtLeast(0.0)
        val entities = try {
            player.world.getNearbyEntities(center, radius, radius, radius)
        } catch (_: Exception) { emptyList() }
        val records = glowing.getOrPut(player.uniqueId) { ConcurrentHashMap() }
        val ids = glowingIds.getOrPut(player.uniqueId) { ConcurrentHashMap.newKeySet() }
        val restoreAt = nowMs + GunSettings.thermal.glowTicks.coerceAtLeast(1L) * 50L
        for (entity in entities) {
            if (entity !is LivingEntity || entity == player || entity.isDead) continue
            val visible = try {
                player.canSee(entity)
            } catch (_: Exception) {
                true
            }
            if (!visible) continue
            val existing = records[entity.uniqueId]
            if (existing != null) {
                // 已经在发光：只续期，不重复发包
                existing.restoreAt = restoreAt
                continue
            }
            records[entity.uniqueId] = Glow(entity.entityId, restoreAt)
            ids += entity.entityId
            sendFlags(player, entity, glow = true)
        }
    }

    /** 退出 ADS / 切枪 / 死亡时立即恢复。 */
    fun clear(player: Player) {
        scanCountdown.remove(player.uniqueId)
        val records = glowing.remove(player.uniqueId) ?: run {
            glowingIds.remove(player.uniqueId)
            return
        }
        glowingIds.remove(player.uniqueId)
        if (!player.isOnline) return
        for ((uuid, _) in records) restore(player, uuid)
    }

    /** 玩家下线：只丢弃表项（客户端已断开，不必也不能再发包）。 */
    fun forget(player: Player) {
        scanCountdown.remove(player.uniqueId)
        glowing.remove(player.uniqueId)
        glowingIds.remove(player.uniqueId)
    }

    /** 重载 / 关服：恢复所有在线观察者，并注销包监听（下次需要时再懒注册）。 */
    fun clearAll() {
        for (owner in glowing.keys.toList()) {
            val player = Bukkit.getPlayer(owner)
            if (player != null) clear(player) else {
                glowing.remove(owner)
                glowingIds.remove(owner)
            }
        }
        glowing.clear()
        glowingIds.clear()
        scanCountdown.clear()
        unregister()
    }

    private fun expire(player: Player, records: MutableMap<UUID, Glow>, now: Long) {
        if (records.isEmpty()) return
        val ids = glowingIds[player.uniqueId]
        val iterator = records.entries.iterator()
        while (iterator.hasNext()) {
            val (uuid, glow) = iterator.next()
            if (now < glow.restoreAt) continue
            iterator.remove()
            ids?.remove(glow.entityId)
            restore(player, uuid)
        }
    }

    /**
     * 按服务端真实状态给观察者补发一次 index 0。
     *
     * 实体已卸载 / 死亡时什么都不用做：客户端那边的实体已经没了，重新出现时服务端会发全新的元数据。
     * 调用前必须已经把实体从 [glowingIds] 里移除，否则包监听会把发光位又补回去。
     */
    private fun restore(viewer: Player, uuid: UUID) {
        val entity = try {
            Bukkit.getEntity(uuid)
        } catch (_: Exception) {
            null
        } ?: return
        if (entity.world != viewer.world) return
        sendFlags(viewer, entity, glow = false)
    }

    // ==================== 发包 ====================

    /**
     * 服务端视角下实体的标志位（元数据 index 0）。
     *
     * 0x01 着火 / 0x02 潜行 / 0x08 疾跑 / 0x10 游泳 / 0x20 隐身 / 0x40 发光 / 0x80 鞘翅滑翔。
     */
    private fun baseFlags(entity: Entity): Int {
        var flags = 0
        try {
            if (entity.fireTicks > 0 || entity.isVisualFire) flags = flags or 0x01
            if (entity.isSneaking) flags = flags or 0x02
            if (entity is Player && entity.isSprinting) flags = flags or 0x08
            if (entity is LivingEntity && entity.isSwimming) flags = flags or 0x10
            if (entity.isInvisible) flags = flags or 0x20
            if (entity.isGlowing) flags = flags or GLOW_BIT
            if (entity is LivingEntity && entity.isGliding) flags = flags or 0x80
        } catch (_: Exception) {
        }
        return flags
    }

    private fun sendFlags(viewer: Player, entity: Entity, glow: Boolean) {
        val flags = baseFlags(entity) or (if (glow) GLOW_BIT else 0)
        try {
            val data = listOf<EntityData<*>>(EntityData(0, EntityDataTypes.BYTE, flags.toByte()))
            PacketEvents.getAPI().playerManager.sendPacket(viewer, WrapperPlayServerEntityMetadata(entity.entityId, data))
        } catch (e: Throwable) {
            devLog { "[Gun] 热成像发包失败 (entity=${entity.uniqueId}): ${e.message}" }
        }
    }

    // ==================== 拦截服务端元数据包 ====================

    /**
     * 服务端发给观察者的元数据包里若改到了正在发光实体的 index 0，补上发光位。
     *
     * 包线程：只读 [glowingIds]，不碰任何 Bukkit 对象。
     */
    override fun onPacketSend(event: PacketSendEvent) {
        if (event.packetType != PacketType.Play.Server.ENTITY_METADATA) return
        val uuid = event.user?.uuid ?: return
        val ids = glowingIds[uuid] ?: return
        if (ids.isEmpty()) return
        try {
            val wrapper = WrapperPlayServerEntityMetadata(event)
            if (wrapper.entityId !in ids) return
            var changed = false
            for (data in wrapper.entityMetadata) {
                if (data.index != 0) continue
                val value = data.value as? Byte ?: continue
                val glowingValue = (value.toInt() or GLOW_BIT).toByte()
                if (glowingValue != value) {
                    @Suppress("UNCHECKED_CAST")
                    (data as EntityData<Byte>).value = glowingValue
                    changed = true
                }
            }
            if (changed) event.markForReEncode(true)
        } catch (_: Throwable) {
        }
    }
}
