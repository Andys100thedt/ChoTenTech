package io.github.zzzyyylllty.chotentech.function.body

import io.github.zzzyyylllty.chotentech.ChoTenTech.playerDataMap
import io.github.zzzyyylllty.chotentech.data.*
import io.github.zzzyyylllty.chotentech.function.bleedout.BleedoutManager
import io.github.zzzyyylllty.chotentech.manager.AttributeManager
import io.github.zzzyyylllty.chotentech.listener.ProfileListener
import io.github.zzzyyylllty.chotentech.listener.isInBaseRegion
import io.github.zzzyyylllty.chotentech.isSafeWorld
import io.github.zzzyyylllty.chotentech.util.devLog
import org.bukkit.Bukkit
import org.bukkit.GameMode
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.attribute.Attribute
import org.bukkit.attribute.AttributeModifier
import org.bukkit.block.data.type.Light
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Player
import org.bukkit.event.entity.EntityDamageByEntityEvent
import org.bukkit.event.entity.EntityDamageEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.event.player.PlayerToggleSprintEvent
import org.bukkit.potion.PotionEffect
import org.bukkit.potion.PotionEffectType
import taboolib.common.LifeCycle
import taboolib.common.platform.Awake
import taboolib.common.platform.event.EventPriority
import taboolib.common.platform.event.SubscribeEvent
import taboolib.common.platform.function.submit
import taboolib.common.platform.service.PlatformExecutor
import taboolib.module.configuration.Config
import taboolib.module.configuration.Configuration
import java.util.UUID
import java.util.ArrayDeque
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.PI
import kotlin.math.cos
import kotlin.random.Random

object BodyHealthManager {
    @Config("body-health.yml")
    lateinit var settings: Configuration
    private var task: PlatformExecutor.PlatformTask? = null
    private val fakeLights = mutableMapOf<UUID, List<Location>>()
    /** 部位 -> 该部位的每秒韧性恢复属性 ID（`toughness_<部位>_regen`），启动时算一次。 */
    private val partRegenIds = BodyParts.defaults.keys.associateWith { "toughness_${it.lowercase()}_regen" }
    private val hpKey = NamespacedKey("chotentech", "body_health")
    private val speedKey = NamespacedKey("chotentech", "body_legs")
    private val pendingHealthBeforeDamage = ConcurrentHashMap<UUID, ArrayDeque<Double>>()

    /** Called by both the final damage-event monitor and direct health-decrease paths. */
    fun recordHealthLoss(player: Player, oldHealth: Double, newHealth: Double) {
        if (newHealth < oldHealth) NaturalHealthRegenCooldowns.record(player.uniqueId)
    }

    fun applyDirectHealthLoss(player: Player, amount: Double): Double {
        if (player.gameMode == GameMode.CREATIVE || player.gameMode == GameMode.SPECTATOR) return 0.0
        if (!amount.isFinite() || amount <= 0 || player.isDead) return 0.0
        if (BleedoutManager.isDowned(player.uniqueId)) {
            BleedoutManager.damageDowned(player)
            return 0.0
        }
        val before = player.health
        if (before <= amount) {
            BleedoutManager.enterBleedout(player)
        } else {
            player.health = before - amount
        }
        val lost = before - player.health
        recordHealthLoss(player, before, player.health)
        return lost
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    fun captureHealthBeforeDamage(event: EntityDamageEvent) {
        val player = event.entity as? Player ?: return
        pendingHealthBeforeDamage.computeIfAbsent(player.uniqueId) { ArrayDeque() }.addLast(player.health)
    }

    @SubscribeEvent(priority = EventPriority.MONITOR)
    fun recordDamageHealthLoss(event: EntityDamageEvent) {
        val player = event.entity as? Player ?: return
        val pending = pendingHealthBeforeDamage[player.uniqueId] ?: return
        val before = pending.pollLast() ?: return
        if (pending.isEmpty()) pendingHealthBeforeDamage.remove(player.uniqueId, pending)
        if (event.isCancelled) return
        // Health is changed after event dispatch; compare on the next tick against the real result.
        submit(delay = 1) {
            if (player.isOnline) recordHealthLoss(player, before, player.health)
        }
    }

    @SubscribeEvent
    fun clearRegenCooldownOnQuit(event: PlayerQuitEvent) {
        pendingHealthBeforeDamage.remove(event.player.uniqueId)
        NaturalHealthRegenCooldowns.clear(event.player.uniqueId)
    }

    @Awake(LifeCycle.ACTIVE)
    fun start() { task = submit(period = 5) { tick() } }

    @Awake(LifeCycle.DISABLE)
    fun stop() {
        task?.cancel()
        NaturalHealthRegenCooldowns.clearAll()
        pendingHealthBeforeDamage.clear()
        Bukkit.getOnlinePlayers().forEach { player ->
            restoreLights(player)
            modifier(player, Attribute.MAX_HEALTH, hpKey, 0.0)
            modifier(player, Attribute.MOVEMENT_SPEED, speedKey, 0.0)
        }
    }

    fun reset(player: Player) {
        player.getData()?.let {
            it.bodyHealth = PlayerBodyHealth()
            it.statusEffects.clear()
            syncMaxima(player, it.bodyHealth)
        }
        modifier(player, Attribute.MAX_HEALTH, hpKey, 0.0)
        modifier(player, Attribute.MOVEMENT_SPEED, speedKey, 0.0)
        restoreLights(player)
    }

    fun syncMaxima(player: Player, body: PlayerBodyHealth) {
        body.parts.values.forEach { part ->
            val base = AttributeManager.getAttributeValue(player, "toughness_${part.id.lowercase()}_max")
            val max = part.maximumAfterSurgery(base)
            // Destroyed parts must stay at zero: resize() re-derives toughness from the old ratio.
            if (max != part.maxToughness) {
                if (part.destroyed) {
                    part.maxToughness = max
                    part.toughness = 0.0
                } else part.resize(max)
            }
        }
        body.normalize()
        // During startup/reload an unregistered attribute reads as zero.
        val max = if (AttributeManager.attributeExists("water_max"))
            AttributeManager.getAttributeValue(player, "water_max").takeIf { it.isFinite() && it > 0.0 } ?: body.maxWater
        else body.maxWater
        if (max != body.maxWater) {
            body.water = body.water / body.maxWater.coerceAtLeast(.001) * max
            body.maxWater = max
        }
    }

    /** Called by the lethal interceptor after armor/attribute damage and before the lethal check. */
    @Suppress("DEPRECATION")
    fun mitigate(event: EntityDamageEvent, player: Player) {
        if (event.isCancelled || player.isDead || player.gameMode in setOf(GameMode.CREATIVE, GameMode.SPECTATOR)) return
        if (event.cause.name in settings.getStringList("bypass-causes")) return
        val body = player.getData()?.bodyHealth ?: return
        syncMaxima(player, body)
        val absorbed = if (event.isApplicable(EntityDamageEvent.DamageModifier.ABSORPTION))
            event.getDamage(EntityDamageEvent.DamageModifier.ABSORPTION) else 0.0
        val damage = event.finalDamage - absorbed
        if (!damage.isFinite() || damage <= 0) return
        val weights = distribution(event, player)
        // Snapshot every part's mitigation BEFORE any part/overflow is damaged.
        val hpDamage = weights.entries.sumOf { (id, weight) ->
            damage * weight * (1.0 - (body.parts[id]?.percentage ?: 0.0).coerceAtMost(.75))
        }
        val toughnessSource = if (weights.size > 1) ToughnessDamageSource.DISTRIBUTED
            else ToughnessDamageSource.DIRECT
        weights.forEach { (id, weight) ->
            val amount = damage * weight
            val part = body.parts[id]
            if (amount > 10 && part?.effects?.containsKey(WOUND) == true) body.applyEffect(id, MAJOR_BLEED)
            body.damageToughness(id, amount, toughnessSource)
        }
        // Preserve the post-armor result exactly; do not run armor's nonlinear formula twice.
        event.setDamage(EntityDamageEvent.DamageModifier.BASE, hpDamage)
        EntityDamageEvent.DamageModifier.entries.filter { it != EntityDamageEvent.DamageModifier.BASE }
            .filter { event.isApplicable(it) }.forEach { event.setDamage(it, 0.0) }
        if (event.isApplicable(EntityDamageEvent.DamageModifier.ABSORPTION))
            event.setDamage(EntityDamageEvent.DamageModifier.ABSORPTION, -minOf(player.absorptionAmount, hpDamage))
        syncPenalties(player, body)
    }

    fun distribution(event: EntityDamageEvent, player: Player): Map<String, Double> {
        val custom = settings.getConfigurationSection("damage-distribution.${event.cause.name}")
        if (custom != null) {
            val weights = relocationWeights(custom.getKeys(false).associateWith { custom.getDouble(it) })
            if (weights.isNotEmpty()) return weights
        }
        val gunPoint = player.getMetadata("chotentech_body_hit").firstOrNull()?.value() as? Location
        if (gunPoint != null) return mapOf(hitPart(player, gunPoint) to 1.0)
        if (event is EntityDamageByEntityEvent) {
            val attacker = event.damager as? LivingEntity
            if (attacker != null) {
                val eye = attacker.eyeLocation
                val intersection = player.boundingBox.rayTrace(eye.toVector(), eye.direction, 16.0)?.hitPosition
                if (intersection != null) return mapOf(hitPart(player, intersection.toLocation(player.world)) to 1.0)
            } else if (event.damager is org.bukkit.entity.Projectile) {
                return mapOf(hitPart(player, event.damager.location) to 1.0)
            }
        }
        return mapOf("BODY" to 1.0)
    }

    /**
     * `damage-distribution` 配置项 → 部位 → 伤害倍率。
     *
     * 与旧版按总权重归一化不同，这里的值直接作为倍率：部位承受的伤害 = 原始伤害 × 倍率，
     * 总和可以大于 1（例如 FALL 的 0.1 + 0.2 + 3.5 + 3.5 = 7.3，10 点摔落伤害 → 左右腿各 35、胃 2、身体 1）。
     * `0`、负数和非有限值忽略，未识别的部位名也忽略。
     */
    fun relocationWeights(raw: Map<String, Double>): Map<String, Double> = raw.mapNotNull { (id, value) ->
        val partId = id.uppercase()
        if (partId in BodyParts.defaults && value.isFinite() && value > 0.0) partId to value else null
    }.toMap()

    /** Height normalized to the current pose; lateral sides follow the victim's yaw. */
    fun hitPart(target: LivingEntity, point: Location): String = hitRegion(target, point).part

    fun hitRegion(target: LivingEntity, point: Location): BodyHitRegion {
        val box = target.boundingBox
        val height = (point.y - box.minY) / box.height.coerceAtLeast(.1)
        val origin = target.location
        val yaw = Math.toRadians(origin.yaw.toDouble())
        val dx = point.x - origin.x
        val dz = point.z - origin.z
        val c = cos(yaw)
        val s = kotlin.math.sin(yaw)
        return BodyHitRegion.resolve(height, dx * c + dz * s, dz * c - dx * s)
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    fun shockImmunity(event: EntityDamageEvent) {
        val player = event.entity as? Player ?: return
        if (BleedoutManager.isShocked(player.uniqueId)) event.isCancelled = true
    }

    fun armPenalties(player: Player): ArmPenalties = player.getData()?.bodyHealth?.armPenalties(
        settings.getDouble("pain.arm-aim-cost", .10), settings.getDouble("pain.arm-accuracy-penalty", .10))
        ?: ArmPenalties(0.0, 0.0, 0.0, 0.0)

    fun sprintBlocked(body: PlayerBodyHealth): Boolean = !body.hasEffect(PAIN_RELIEF) &&
        listOf("LLEG", "RLEG").any { id -> body.parts.getValue(id).let {
            it.destroyed || it.effects.containsKey(FRACTURE) || it.effects.containsKey(PAIN)
        } }

    @SubscribeEvent(ignoreCancelled = true)
    fun sprint(event: PlayerToggleSprintEvent) {
        if (event.isSprinting && event.player.getData()?.bodyHealth?.let { sprintBlocked(it) } == true) event.isCancelled = true
    }

    @SubscribeEvent(ignoreCancelled = true)
    fun jump(event: com.destroystokyo.paper.event.player.PlayerJumpEvent) {
        if (event.player.gameMode == GameMode.CREATIVE || event.player.gameMode == GameMode.SPECTATOR) return
        val body = event.player.getData()?.bodyHealth ?: return
        if (BleedoutManager.isShocked(event.player.uniqueId)) return
        legStrain(event.player, body, true)
        woundBleed(body, "wound.jump-bleed-chance", .1)
    }

    /**
     * 骨折 / 损毁腿部的「用力」代价。
     *
     * 韧性：每跳 0.5（骨折+损毁 1.0）；奔跑每秒 0.2（骨折+损毁 0.4）。
     * 血量：**直接扣**，每跳每腿 -1，奔跑每腿每秒 -0.5；骨折+损毁**不**额外翻倍。
     *
     * 两条扣减互相独立：扣掉的韧性不会再折算成血量（韧性本身从不直伤），
     * 血量这部分也不走护甲 / 韧性减伤公式，就是干净的直伤。
     * 左右腿各自结算，所以两条腿都有伤时数值叠加。
     */
    private fun legStrain(player: Player, body: PlayerBodyHealth, jump: Boolean) {
        for (id in listOf("LLEG", "RLEG")) {
            val part = body.parts.getValue(id)
            val fracture = part.effects.containsKey(FRACTURE)
            if (!part.destroyed && !fracture) continue
            // Fracture or destruction costs 0.5 per jump / 0.2 per second of sprinting; the
            // combined state is not an extra multiplier. Destroyed legs absorb nothing, so
            // damageToughness spreads the full cost at that leg's 0.6 multiplier.
            val fracturedAndDestroyed = part.destroyed && fracture
            val cost = if (jump) .5 else .2
            body.damageToughness(id, if (fracturedAndDestroyed) cost * 2 else cost)
            trueDamage(player, if (jump) 1.0 else .5)
        }
    }

    private fun woundBleed(body: PlayerBodyHealth, path: String, default: Double) {
        body.parts.values.filter { it.effects.containsKey(WOUND) }.forEach {
            if (Random.nextDouble() < settings.getDouble(path, default).coerceIn(0.0, 1.0))
                body.applyEffect(it.id, MINOR_BLEED)
        }
    }

    /**
     * 每秒韧性恢复：`toughness_regen` 是总量，平分给所有**未损毁**部位；
     * 每个部位再叠加自己的 `toughness_<部位>_regen`（同样只在该部位未损毁时生效）。
     * 损毁部位一律不参与，也不占用平分的份额（见 [PlayerBodyHealth.regenToughness]）。
     */
    private fun applyToughnessRegen(player: Player, body: PlayerBodyHealth) {
        val multiplier = AttributeManager.getAttributeValue(player, "toughness_regen_multiplier")
        val total = AttributeManager.getAttributeValue(player, "toughness_regen") * multiplier
        body.regenToughness(total) { id ->
            partRegenIds[id]?.let { AttributeManager.getAttributeValue(player, it) * multiplier } ?: 0.0
        }
    }

    private fun tick() {
        for (player in Bukkit.getOnlinePlayers()) {
            // 单个玩家出错不能打断整轮：tickPlayer 里会碰传送 / 音效 / 假光源 / 属性读写，
            // 一次异常会让该轮剩余玩家的韧性、水分与惩罚全部漏同步，且 5 tick 后重复。
            try {
                tickPlayer(player)
            } catch (e: Exception) {
                devLog("[Body] 肢体韧性 tick 异常（${player.name}）: ${e.message}")
            }
        }
    }

    private fun tickPlayer(player: Player) {
        if (player.isDead || ProfileListener.pendingSelection.containsKey(player.uniqueId.toString())) return
        val data = playerDataMap[player.uniqueId.toString()] ?: return
        val body = data.bodyHealth
        val bypassBodyTick = player.gameMode == GameMode.CREATIVE || player.gameMode == GameMode.SPECTATOR
        val unlimitedWater = bypassBodyTick || isSafeWorld(player) || isInBaseRegion(player)
        body.normalize()
            // Legacy non-dehydration effects become head effects; dehydration belongs on the stomach.
            if (data.statusEffects.isNotEmpty()) {
                data.statusEffects.toList().forEach { effect ->
                    when (effect.type) {
                        DEHYDRATION, SEVERE_DEHYDRATION -> body.applyEffect(BodyParts.STOMACH, effect.type, effect.level, effect.remainingDuration)
                        FRACTURE -> listOf(BodyParts.LLEG, BodyParts.RLEG).forEach {
                            body.applyEffect(it, effect.type, effect.level, effect.remainingDuration)
                        }
                        else -> body.applyEffect(BodyParts.HEAD, effect.type, effect.level, effect.remainingDuration)
                    }
                }
                data.statusEffects.clear()
            }
        syncMaxima(player, body)
        if (unlimitedWater) {
            body.water = body.maxWater
            dehydration(player, body)
        }
        if (bypassBodyTick) return
        if (BleedoutManager.isShocked(player.uniqueId)) {
            restoreLights(player)
            return
        }
        body.onlineTicks += 5
        val second = body.onlineTicks % 20 == 0L
        val fiveSeconds = body.onlineTicks % 100 == 0L
        val helper = ChoTenDataHelper(player)
        for (part in body.parts.values) {
            part.effects.values.forEach { if (it.remainingDuration != Long.MAX_VALUE) it.remainingDuration -= 250 }
            part.effects.values.removeAll { it.remainingDuration <= 0 }
            // Bleeding only drains the part that already carries it; the effect is never
            // re-applied here, so a bleed-out tick cannot spread itself across the body.
            if (fiveSeconds) {
                if (part.effects.containsKey(MINOR_BLEED))
                    body.damageToughness(part.id, .6, ToughnessDamageSource.BLEEDING)
                if (part.effects.containsKey(MAJOR_BLEED))
                    body.damageToughness(part.id, 1.0, ToughnessDamageSource.BLEEDING)
            }
        }
        if (second) {
            if (!unlimitedWater) body.water = (body.water - 0.1).coerceAtLeast(0.0)
            for (effect in body.parts.getValue("HEAD").effects.values.toList()) {
                when (effect.type) {
                    SANITY_REGEN -> helper.addSanity(effect.level * .2)
                    SANITY_DRAIN -> helper.removeSanity(effect.level * .5)
                    STAMINA_REGEN -> helper.addStamina(effect.level.toDouble())
                    STRESS_RESISTANCE -> helper.removeStress(effect.level.toDouble())
                    STRESS_IMMUNITY -> helper.setStress(0.0)
                    HOUND_VIRUS -> if (body.onlineTicks % 200 == 0L && !body.hasEffect(IMMUNITY))
                        trueDamage(player, effect.level.toDouble() * effect.level)
                    MUSCLE_WEAKNESS -> player.addPotionEffect(PotionEffect(PotionEffectType.WEAKNESS, 30, (effect.level - 1).coerceAtLeast(0)))
                }
            }
            if (sprintBlocked(body)) player.isSprinting = false
            if (player.isSprinting) {
                legStrain(player, body, false)
                woundBleed(body, "wound.sprint-bleed-chance", .05)
            }
            applyToughnessRegen(player, body)
        }
        if (fiveSeconds && body.parts.getValue("STOMACH").destroyed) {
            data.customHunger = (data.customHunger - 2.5).coerceAtLeast(0.0)
        }
        if (!unlimitedWater) dehydration(player, body)
        syncPenalties(player, body, 5)
        visuals(player, body)
    }

    private fun dehydration(player: Player, body: PlayerBodyHealth) {
        val head = body.parts.getValue(BodyParts.HEAD)
        val stomach = body.parts.getValue(BodyParts.STOMACH)
        if (body.water > 0) {
            body.dehydrationTicks = 0
            // Also clean pre-migration saves while preserving the current location rule.
            head.effects.remove(DEHYDRATION); head.effects.remove(SEVERE_DEHYDRATION)
            stomach.effects.remove(DEHYDRATION); stomach.effects.remove(SEVERE_DEHYDRATION)
            return
        }
        body.dehydrationTicks += 5
        val severe = body.dehydrationTicks > 3600
        head.effects.remove(DEHYDRATION); head.effects.remove(SEVERE_DEHYDRATION)
        stomach.effects.remove(if (severe) DEHYDRATION else SEVERE_DEHYDRATION)
        val type = if (severe) SEVERE_DEHYDRATION else DEHYDRATION
        // applyEffect 每次都会 new PlayerStatusEffect 并写 map，而这里是每 5 tick 一次。
        // 效果已经在身上时不必重复构造（原实现是无条件重写一遍）。
        if (stomach.effects[type] == null) body.applyEffect(BodyParts.STOMACH, type)
        if (severe && (head.destroyed || body.parts.getValue(BodyParts.BODY).destroyed)) {
            BleedoutManager.forceDeath(player)
            return
        } else if (severe && (body.dehydrationTicks - 3600) % 100 == 0) body.damageToughness(BodyParts.STOMACH, 4.0)
        else if (!severe && body.dehydrationTicks % 40 == 0) body.damageToughness(BodyParts.STOMACH, 2.0)

        if (severe && body.dehydrationTicks % 100 == 0) {
            applyDirectHealthLoss(player, 2.0)
        }
    }

    /** No armor or toughness, but ordinary lethal true damage still enters the downed stages. */
    fun trueDamage(player: Player, amount: Double) {
        if (player.gameMode == GameMode.CREATIVE || player.gameMode == GameMode.SPECTATOR) return
        if (player.isDead || BleedoutManager.isShocked(player.uniqueId) || !amount.isFinite() || amount <= 0) return
        if (BleedoutManager.isDowned(player.uniqueId)) {
            BleedoutManager.damageDowned(player)
        } else if (player.health <= amount) {
            val before = player.health
            BleedoutManager.enterBleedout(player)
            recordHealthLoss(player, before, player.health)
        } else applyDirectHealthLoss(player, amount)
    }

    fun syncPenalties(player: Player, body: PlayerBodyHealth, elapsedTicks: Int = 0) {
        for (id in listOf("HEAD", "BODY")) body.parts.getValue(id).tickDestructionPenalty(elapsedTicks)
        val (healthPenalty, speedPenalty) = computePenalties(body)
        modifier(player, Attribute.MAX_HEALTH, hpKey, -healthPenalty.coerceAtMost(.99))
        modifier(player, Attribute.MOVEMENT_SPEED, speedKey, -speedPenalty.coerceIn(0.0, .95))
    }

    /**
     * [syncPenalties] 使用的纯计算部分（不推进任何计时器），返回 (血量上限惩罚, 移动速度惩罚)。
     * 调试输出也走这里，保证展示值与真正生效的值不会各写一套而漂移。
     */
    fun computePenalties(body: PlayerBodyHealth): Pair<Double, Double> {
        var healthPenalty = 0.0
        for (id in listOf("HEAD", "BODY")) healthPenalty += body.parts.getValue(id).destructionPenalty
        val penetrations = body.parts.values.count { it.effects.containsKey(PENETRATION) }
        if (penetrations > 0) healthPenalty += when (penetrations) { 1 -> .08; 2 -> .12; else -> .16 }
        if (body.hasEffect(SHOCK_SEQUELA)) healthPenalty += .20
        var speedPenalty = 0.0
        val painReliefLevel = body.effectLevel(PAIN_RELIEF)
        val injuryPenaltyImmune = painReliefLevel > 0
        val painMultiplier = painReliefPenaltyMultiplier(painReliefLevel)
        for (id in listOf("LLEG", "RLEG")) {
            val part = body.parts.getValue(id)
            speedPenalty += when {
                !injuryPenaltyImmune && part.destroyed -> .20
                !injuryPenaltyImmune && part.effects.containsKey(FRACTURE) -> .15
                part.effects.containsKey(PAIN) -> painLegSpeedPenalty() * painMultiplier
                else -> 0.0
            }
        }
        return healthPenalty to speedPenalty
    }

    /** 配置未加载时（例如纯单元测试）回落到默认值，避免调试输出抛异常。 */
    private fun painLegSpeedPenalty(): Double =
        if (this::settings.isInitialized) settings.getDouble("pain.leg-speed-penalty", .10) else .10

    private fun modifier(player: Player, attribute: Attribute, key: NamespacedKey, value: Double) {
        val instance = player.getAttribute(attribute) ?: return
        val existing = instance.modifiers.firstOrNull { it.key == key }
        if ((existing?.amount ?: 0.0) == value) return
        existing?.let { instance.removeModifier(it) }
        if (value != 0.0) instance.addModifier(AttributeModifier(key, value, AttributeModifier.Operation.MULTIPLY_SCALAR_1))
        if (attribute == Attribute.MAX_HEALTH && player.health > instance.value) player.health = instance.value.coerceAtLeast(.01)
    }

    private fun visuals(player: Player, body: PlayerBodyHealth) {
        val head = body.parts.getValue("HEAD")
        val filterActive = head.effects.containsKey(BLACKOUT) || head.effects.containsKey(FLASH)
        val cycle = settings.getInt("filter.cycle-ticks", 100).coerceAtLeast(10)
        if (!filterActive) { body.filterValue = 0.0; body.filterTicks = 0; body.filterDelay = 0 }
        else if (body.filterDelay > 0) { body.filterDelay -= 5; body.filterValue = 0.0 }
        else {
            body.filterTicks += 5
            body.filterValue = (25.0 * (1 - cos(2 * PI * body.filterTicks.coerceAtMost(cycle) / cycle))).coerceIn(0.0, 50.0)
            if (body.filterTicks >= cycle) {
                body.filterTicks = 0
                val min = settings.getInt("filter.delay-min-ticks", 20).coerceAtLeast(0)
                val max = settings.getInt("filter.delay-max-ticks", 120).coerceAtLeast(min)
                body.filterDelay = Random.nextInt(min, max + 1)
            }
        }
        if ((head.effects.containsKey(TINNITUS) || head.effects.containsKey(FLASH)) &&
            body.onlineTicks % settings.getInt("tinnitus.interval-ticks", 20).coerceAtLeast(5) == 0L) {
            player.playSound(player.location, settings.getString("tinnitus.sound") ?: "minecraft:block.note_block.bit",
                settings.getDouble("tinnitus.volume", .5).toFloat(), settings.getDouble("tinnitus.pitch", 1.8).toFloat())
        }
        if (body.hasEffect(TREMOR) && Random.nextDouble() < settings.getDouble("tremor.chance", .25)) {
            val amplitude = settings.getDouble("tremor.degrees", .6).coerceAtLeast(0.0)
            // 只改朝向：teleport 到原地会触发 PlayerTeleportEvent（可能被领地/反作弊取消），
            // 还会重置坠落距离与速度、把玩家踢下载具。setRotation 只发朝向包，副作用最小。
            player.setRotation(
                (player.location.yaw + Random.nextDouble(-1.0, 1.0) * amplitude).toFloat(),
                (player.location.pitch + Random.nextDouble(-1.0, 1.0) * amplitude).toFloat().coerceIn(-90f, 90f)
            )
        }
        restoreLights(player)
        if (head.effects.containsKey(DIZZINESS)) {
            val range = settings.getInt("dizziness.radius", 4).coerceIn(1, 16)
            val light = Material.LIGHT.createBlockData() as Light
            light.level = 15
            val locations = (0 until settings.getInt("dizziness.blocks", 12).coerceIn(0, 128)).mapNotNull {
                val loc = player.eyeLocation.clone().add(Random.nextInt(-range, range + 1).toDouble(),
                    Random.nextInt(-range, range + 1).toDouble(), Random.nextInt(-range, range + 1).toDouble()).block.location
                if (loc.blockY in player.world.minHeight until player.world.maxHeight && loc.block.type.isAir) loc else null
            }.distinct()
            locations.forEach { player.sendBlockChange(it, light) }
            fakeLights[player.uniqueId] = locations
        }
    }

    private fun restoreLights(player: Player) {
        fakeLights.remove(player.uniqueId)?.forEach { if (it.world == player.world && it.world.isChunkLoaded(it.blockX shr 4, it.blockZ shr 4))
            player.sendBlockChange(it, it.block.blockData) }
    }

    @SubscribeEvent
    fun quit(event: PlayerQuitEvent) {
        restoreLights(event.player)
    }
}
