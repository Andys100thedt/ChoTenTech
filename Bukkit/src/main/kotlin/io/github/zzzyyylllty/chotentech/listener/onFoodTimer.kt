package io.github.zzzyyylllty.chotentech.listener

import io.github.zzzyyylllty.chotentech.feature.gun.GunStateManager
import io.github.zzzyyylllty.chotentech.function.MedkitAnimation
import io.github.zzzyyylllty.chotentech.function.HealingManager
import ink.ptms.um.Mythic
import io.github.zzzyyylllty.chotentech.ChoTenTech.playerDataMap
import io.github.zzzyyylllty.chotentech.ChoTenTech.playerRegions
import io.github.zzzyyylllty.chotentech.data.PlayerData
import io.github.zzzyyylllty.chotentech.data.DEHYDRATION
import io.github.zzzyyylllty.chotentech.data.SEVERE_DEHYDRATION
import io.github.zzzyyylllty.chotentech.isSafeWorld
import io.github.zzzyyylllty.chotentech.util.minimessage.mmUtil
import net.kyori.adventure.audience.Audience
import org.bukkit.Bukkit
import org.bukkit.GameMode
import org.bukkit.Location
import org.bukkit.entity.Player
import org.bukkit.event.entity.EntityRegainHealthEvent
import org.bukkit.event.entity.FoodLevelChangeEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.event.player.PlayerToggleSprintEvent
import org.bukkit.potion.PotionEffectType
import taboolib.common.LifeCycle
import taboolib.common.platform.Awake
import taboolib.common.platform.event.SubscribeEvent
import taboolib.common.platform.function.submit
import taboolib.common.platform.function.submitAsync
import taboolib.common.platform.service.PlatformExecutor
import java.util.concurrent.ConcurrentHashMap

private val mm = mmUtil
private const val NO_STAMINA_MSG = "<#E08A98>耐力不足，请稍作休息..."
private const val STAMINA_RECOVERED_MSG = "<#8FD4A6>体力已恢复，可以继续奔跑"
private const val MARSHMALLOW_DEATH_MSG = "<#E08A98>因摄入过量油腻棉花糖而死亡"
// 体力低于 SPRINT_LOCK_RATIO 时禁止疾跑,直至体力回到 SPRINT_UNLOCK_RATIO 以上才解锁(迟滞区间,避免在阈值附近反复上锁/解锁)。
// 取消疾跑事件不会向客户端回发同步包,只拦截事件会导致客户端本地保持疾跑而服务端不扣体力(无限疾跑),
// 因此必须配合饥饿值同步(<=6 时原版客户端无法疾跑)从源头禁止
private const val SPRINT_LOCK_RATIO = 0.15
private const val SPRINT_UNLOCK_RATIO = 0.85
private const val STAMINA_REGEN_DELAY_MS = 5000L

private val lastLocations = ConcurrentHashMap<String, Location>()
private val pressureTickCounters = ConcurrentHashMap<String, Int>()
private val lastSprintTime = ConcurrentHashMap<String, Long>()

/** 低体力疾跑锁: 存在该 uuid = 体力曾低于 15%,禁止疾跑; 体力回到 85% 以上解除 */
private val sprintLocked = ConcurrentHashMap<String, Boolean>()
private var nutritionDecayCounter = 0
private var marshmallowDecayCounter = 0
private var chocoDecayCounter = 0

private var foodTimerTask: PlatformExecutor.PlatformTask? = null
private var staminaTimerTask: PlatformExecutor.PlatformTask? = null

/** 是否处于基地区域(base- 前缀的 WorldGuard 区域):基地内视为完整安全屋 */
internal fun isInBaseRegion(player: Player): Boolean =
    playerRegions[player.uniqueId.toString()]?.any { it.startsWith("base-") } == true

@Awake(LifeCycle.ACTIVE)
fun staminaTimer() {
    staminaTimerTask = submit(period = 20) {
        for (player in Bukkit.getOnlinePlayers()) {
            if (player.gameMode == GameMode.CREATIVE || player.gameMode == GameMode.SPECTATOR) continue
            val uuid = player.uniqueId.toString()
            val data = playerDataMap[uuid] ?: continue
            try {
                if (isSafeWorld(player) || isInBaseRegion(player)) {
                    data.stamina = data.maxStamina
                    lastLocations.remove(uuid)
                    lastSprintTime.remove(uuid)
                } else {
                    applyStaminaTick(player, data, uuid)
                }
                updateSprintLock(player, data, uuid)
            } catch (e: Exception) {
                io.github.zzzyyylllty.chotentech.util.devLog("[Stamina] ${player.name}: ${e.stackTraceToString()}")
            }
        }
    }
}

@Awake(LifeCycle.ACTIVE)
fun foodTimer() {
    foodTimerTask = submit(period = 20) {
        // === Marshmallow decay (every 60s) ===
        marshmallowDecayCounter++
        if (marshmallowDecayCounter >= 60) {
            marshmallowDecayCounter = 0
            for (player in Bukkit.getOnlinePlayers()) {
                if (player.gameMode == GameMode.CREATIVE || player.gameMode == GameMode.SPECTATOR) continue
                if (isSafeWorld(player)) continue
                val data = playerDataMap[player.uniqueId.toString()] ?: continue
                if (data.marshmallowCounter <= 0) continue
                val decay = if (data.marshmallowCounter > 50) 8 else 2
                data.marshmallowCounter = maxOf(data.marshmallowCounter - decay, 0)
            }
        }

        // === Choco decay (every 60s, stops at 2) ===
        chocoDecayCounter++
        if (chocoDecayCounter >= 60) {
            chocoDecayCounter = 0
            for (player in Bukkit.getOnlinePlayers()) {
                if (player.gameMode == GameMode.CREATIVE || player.gameMode == GameMode.SPECTATOR) continue
                if (isSafeWorld(player)) continue
                val data = playerDataMap[player.uniqueId.toString()] ?: continue
                if (data.chocoCounter <= 2) continue
                data.chocoCounter -= 1
            }
        }

        // === Nutrition decay (every 10s) ===
        nutritionDecayCounter++
        if (nutritionDecayCounter >= 10) {
            nutritionDecayCounter = 0
            for (player in Bukkit.getOnlinePlayers()) {
                if (player.gameMode == GameMode.CREATIVE || player.gameMode == GameMode.SPECTATOR) continue
                if (isSafeWorld(player) || isInBaseRegion(player)) continue
                val data = playerDataMap[player.uniqueId.toString()] ?: continue
                data.grain = maxOf(data.grain - (if (data.grain > 50) 0.2 else 0.1), 0.0)
                data.vitamin = maxOf(data.vitamin - (if (data.vitamin > 50) 0.2 else 0.1), 0.0)
                data.protein = maxOf(data.protein - (if (data.protein > 50) 0.2 else 0.1), 0.0)
                data.fat = maxOf(data.fat - (if (data.fat > 50) 0.2 else 0.1), 0.0)
                io.github.zzzyyylllty.chotentech.data.NutritionManager.sync(player)
            }
        }

        for (player in Bukkit.getOnlinePlayers()) {
            if (player.gameMode == GameMode.CREATIVE || player.gameMode == GameMode.SPECTATOR) continue

            val data = playerDataMap[player.uniqueId.toString()] ?: continue
            val uuid = player.uniqueId.toString()

            // === 安全世界 或 基地区域:完整安全屋,不消耗,维持满值 ===
            if (isSafeWorld(player) || isInBaseRegion(player)) {
                data.sanity = data.effectiveMaxSanity
                data.stress = 0.0
                data.handStamina = data.maxHandStamina
                data.customHunger = data.maxCustomHunger
                data.customSaturation = minOf(data.maxCustomSaturation, data.customHunger)
                data.consumption = 0.0
                syncSprintFood(player)
                player.saturation = 5f
                player.exhaustion = 0f
                continue
            }

            // === Injury regen (from attribute system) ===

            // === 自然生命恢复 ===
            // 每秒恢复 (natural_health_regen 实际值 + health_regen) × health_regen_multiplier。
            // natural_health_regen 的读取已经按肢体损毁衰减（头部/身体损毁为 0）；这里再挡一次，
            // 确保头部或身体损毁时连 legacy health_regen 的加成也不会继续回血。
            val attributeManager = io.github.zzzyyylllty.chotentech.manager.AttributeManager
            val naturalRegen = attributeManager.getAttributeValue(player, attributeManager.NATURAL_HEALTH_REGEN_ID)
            val legacyRegen = attributeManager.getAttributeValue(player, "health_regen")
            val regenMult = attributeManager.getAttributeValue(player, "health_regen_multiplier")
            val regen = (naturalRegen + legacyRegen) * regenMult
            if (regen > 0 && !data.bodyHealth.hasEffect(DEHYDRATION) &&
                !data.bodyHealth.hasEffect(SEVERE_DEHYDRATION) &&
                !data.hasActiveBleeding() &&
                !io.github.zzzyyylllty.chotentech.function.body.NaturalHealthRegenCooldowns
                    .isPaused(player.uniqueId) &&
                !io.github.zzzyyylllty.chotentech.function.bleedout.BleedoutManager.isDowned(player.uniqueId) &&
                !io.github.zzzyyylllty.chotentech.function.bleedout.BleedoutManager.isPendingDeath(player.uniqueId)) {
                val maxHp = player.getAttribute(org.bukkit.attribute.Attribute.MAX_HEALTH)?.value ?: 20.0
                if (player.health < maxHp && data.customSaturation + data.customHunger >= 0.02) {
                    val cost = 0.02
                    if (data.customSaturation >= cost) {
                        data.customSaturation -= cost
                    } else {
                        data.customHunger = maxOf(data.customHunger - (cost - data.customSaturation), 0.0)
                        data.customSaturation = 0.0
                    }
                    player.health = minOf(player.health + regen, maxHp)
                }
            }

            // === Consumption accumulation ===
            data.consumption += 1.0

            if (player.isSprinting) {
                data.consumption += if (data.stamina < data.maxStamina * 0.3) 30.0 else 10.0
            }

            // === Potion effects ===
            for (effect in player.activePotionEffects) {
                val level = effect.amplifier + 1
                if (effect.type == PotionEffectType.HUNGER) {
                    data.consumption += 100.0 * level
                } else if (effect.type == PotionEffectType.SATURATION) {
                    data.customHunger = minOf(data.customHunger + 1.0 * level, data.maxCustomHunger)
                    data.customSaturation = minOf(data.customSaturation + 1.0 * level, data.maxCustomHunger, data.customHunger)
                }
            }

            // === Consumption threshold check ===
            if (data.consumption >= 100) {
                if (data.customSaturation >= 5) {
                    data.customHunger = maxOf(data.customHunger - 0.01 * data.consumption, 0.0)
                    data.customSaturation = maxOf(data.customSaturation - 0.02 * data.consumption, 0.0)
                } else {
                    data.customHunger = maxOf(data.customHunger - 0.02 * data.consumption, 0.0)
                }
                data.consumption = 0.0
            }

            // === Pressure system (every 5 seconds) ===
            val tickCount = pressureTickCounters.getOrDefault(uuid, 0) + 1
            pressureTickCounters[uuid] = tickCount

            if (tickCount >= 5) {
                pressureTickCounters[uuid] = 0
                if (data.customSaturation > data.maxCustomSaturation * 0.5) {
                    data.stress = maxOf(data.stress - 10.0, 0.0)
                    if (data.customSaturation > data.maxCustomSaturation * 0.8) {
                        data.stress = maxOf(data.stress - 20.0, 0.0)
                        data.sanity = minOf(data.sanity + 1.0, data.effectiveMaxSanity)
                    }
                }
            }

                // === Marshmallow counter effects ===
            if (data.marshmallowCounter > 0) {
                io.github.zzzyyylllty.chotentech.function.MarshmallowManager.updateEffects(player, data.marshmallowCounter)
                if (data.marshmallowCounter >= 121) {
                    player.damage(10000.0)
                    player.sendMessage(MARSHMALLOW_DEATH_MSG)
                }
            } else {
                io.github.zzzyyylllty.chotentech.function.MarshmallowManager.removeModifiers(player)
            }

            // === Vanilla food level sync ===
            syncSprintFood(player)
            player.saturation = 0f
            player.exhaustion = 0f

        }
    }
}

@SubscribeEvent(ignoreCancelled = true)
fun pauseVanillaNaturalRegenWhileBleeding(event: EntityRegainHealthEvent) {
    if (event.regainReason != EntityRegainHealthEvent.RegainReason.SATIATED &&
        event.regainReason != EntityRegainHealthEvent.RegainReason.REGEN) return
    val player = event.entity as? Player ?: return
    val data = playerDataMap[player.uniqueId.toString()] ?: return
    if (data.bodyHealth.hasEffect(DEHYDRATION) || data.bodyHealth.hasEffect(SEVERE_DEHYDRATION) ||
        data.hasActiveBleeding()) event.isCancelled = true
}

/**
 * 每秒结算普通体力消耗与恢复。
 * 基地区域内体力不消耗(无限体力),故此处仅非基地区域、非安全世界执行。
 */
private fun applyStaminaTick(player: Player, data: PlayerData, uuid: String) {
    // === Movement detection ===
    val lastLoc = lastLocations[uuid]
    val currentLoc = player.location
    val moved = lastLoc != null && (currentLoc.x != lastLoc.x || currentLoc.z != lastLoc.z)
    lastLocations[uuid] = currentLoc.clone()

    // === Stamina (with nutrition regen multiplier) ===
    val now = System.nanoTime() / 1_000_000L
    // 原地顶墙或松开方向键时，服务端可能仍保留疾跑标记。
    val sprinting = moved && player.isSprinting
    if (sprinting) {
        lastSprintTime[uuid] = now
        // 负重体力消耗倍率：0-20kg 不变，之后每 kg +2.5%
        val weightMult = io.github.zzzyyylllty.chotentech.function.WeightManager.getCachedWeight(player.uniqueId)
            ?.let { w -> if (w > 20) 1.0 + (w - 20) * 0.025 else 1.0 } ?: 1.0
        data.stamina = maxOf(data.stamina - 1.0 * weightMult, 0.0)
    } else {
        // 奔跑结束后 5 秒（100 tick）才开始恢复
        val lastSprint = lastSprintTime[uuid]
        if ((lastSprint == null || now - lastSprint >= STAMINA_REGEN_DELAY_MS) &&
            (!moved || player.isOnGround)
        ) {
            val regen = io.github.zzzyyylllty.chotentech.manager.AttributeManager.getRegenPerSecond(player, "stamina_regen")
            data.stamina = minOf(data.stamina + if (moved) regen * 0.5 else regen, data.maxStamina)
        }
    }
    // === Jump consumption (airborne, not sprinting) ===
    if (!player.isOnGround && !sprinting) {
        data.stamina = maxOf(data.stamina - 0.5, 0.0)
    }
}

/** 该玩家当前是否处于低体力疾跑锁(禁止疾跑)状态 */
private fun isSprintLocked(uuid: String): Boolean = sprintLocked[uuid] == true

/**
 * 低体力疾跑锁:体力低于 15% 时上锁并立即停止正在进行的疾跑;
 * 解锁条件为体力回到 85% 以上(迟滞区间,避免在 15% 附近反复上锁/解锁)。
 */
private fun updateSprintLock(player: Player, data: PlayerData, uuid: String) {
    if (isSprintLocked(uuid)) {
        if (data.stamina >= data.maxStamina * SPRINT_UNLOCK_RATIO) {
            sprintLocked.remove(uuid)
            (player as Audience).sendActionBar(mm.deserialize(STAMINA_RECOVERED_MSG))
        }
        return
    }
    if (data.stamina < data.maxStamina * SPRINT_LOCK_RATIO) {
        sprintLocked[uuid] = true
        // 若服务端仍在疾跑状态则立即复位,避免客户端本地保持疾跑导致无限疾跑
        player.isSprinting = false
        (player as Audience).sendActionBar(mm.deserialize(NO_STAMINA_MSG))
    }
}

/** 全局拦截饱和等无物品来源的原版饥饿恢复，安全世界和基地额外拦截其他饥饿变化。 */
@SubscribeEvent
fun onFoodLevelChange(event: FoodLevelChangeEvent) {
    if (event.entity !is Player) return
    val player = event.entity as Player
    if (event.item == null && event.foodLevel > player.foodLevel) {
        event.isCancelled = true
        return
    }
    if (!isSafeWorld(player) && !isInBaseRegion(player)) return
    event.isCancelled = true
    syncSprintFood(player)
    player.saturation = 5f
    player.exhaustion = 0f
}

@SubscribeEvent
fun onPlayerToggleSprint(event: PlayerToggleSprintEvent) {
    if (!event.isSprinting) return
    val player = event.player
    if (player.gameMode == GameMode.CREATIVE || player.gameMode == GameMode.SPECTATOR) return
    if (blocksActionSprint(player)) {
        event.isCancelled = true
        syncSprintFood(player)
        return
    }
    // 安全世界/基地内为无限体力,不受疾跑锁限制
    if (isSafeWorld(player) || isInBaseRegion(player)) return
    val uuid = player.uniqueId.toString()
    val data = playerDataMap[uuid] ?: return
    // 已上锁时拦截;若事件先于定时器发生(体力已低于阈值)则一并拦截并补上锁
    if (isSprintLocked(uuid) || data.stamina < data.maxStamina * SPRINT_LOCK_RATIO) {
        val newlyLocked = !isSprintLocked(uuid)
        sprintLocked[uuid] = true
        event.isCancelled = true
        // 若服务端仍在疾跑状态则立即复位并同步给客户端(数据实体写回,不触发事件)
        player.isSprinting = false
        // 仅在刚上锁时提示,避免客户端反复尝试疾跑导致刷屏
        if (newlyLocked) (player as Audience).sendActionBar(mm.deserialize(NO_STAMINA_MSG))
    }
}

/** 退出时清理疾跑锁与相关缓存,避免重进后沿用上一局的锁状态 */
@SubscribeEvent
fun onQuitClearStaminaState(event: PlayerQuitEvent) {
    val uuid = event.player.uniqueId.toString()
    sprintLocked.remove(uuid)
    lastSprintTime.remove(uuid)
    lastLocations.remove(uuid)
}

@Awake(LifeCycle.DISABLE)
fun cancelFoodTimers() {
    foodTimerTask?.cancel()
    staminaTimerTask?.cancel()
    lastLocations.clear()
    pressureTickCounters.clear()
    lastSprintTime.clear()
    sprintLocked.clear()
}

private fun blocksActionSprint(player: Player): Boolean =
    HealingManager.isInHealingOrPost(player.uniqueId) ||
        MedkitAnimation.isPlayingConsumable(player) ||
        GunStateManager.existing(player)?.let { it.drawTicks > 0 || it.ads } == true

internal fun syncSprintFood(player: Player) {
    if (player.gameMode == GameMode.CREATIVE || player.gameMode == GameMode.SPECTATOR) return
    val uuid = player.uniqueId.toString()
    val data = playerDataMap[uuid]
    player.foodLevel = when {
        blocksActionSprint(player) -> {
            if (player.isSprinting) player.isSprinting = false
            5
        }
        // 保留进食空间，同时允许安全世界和基地内的玩家疾跑。
        isSafeWorld(player) || isInBaseRegion(player) -> 16
        isSprintLocked(uuid) || data?.let { it.customHunger <= it.maxCustomHunger * 0.1 } == true -> 5
        else -> 16
    }
}
