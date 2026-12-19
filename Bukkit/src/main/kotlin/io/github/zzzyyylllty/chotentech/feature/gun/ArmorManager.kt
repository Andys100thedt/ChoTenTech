package io.github.zzzyyylllty.chotentech.feature.gun

import io.github.zzzyyylllty.chotentech.data.BodyHitRegion
import io.github.zzzyyylllty.chotentech.util.devLog
import io.github.zzzyyylllty.chotentech.util.minimessage.legacyToMiniMessage
import io.github.zzzyyylllty.chotentech.util.minimessage.mmUtil
import net.kyori.adventure.audience.Audience
import org.bukkit.Location
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack
import taboolib.module.nms.getItemTag
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max
import kotlin.random.Random

/** 护甲数据读取、子弹减伤及耐久结算；近战后续可复用 [mitigate] 作为公共入口。 */
object ArmorManager {
    data class ArmorPiece(
        val item: ItemStack,
        val slot: String,
        val data: ArmorData,
        val durability: Double,
        val maxDurability: Double,
    )

    data class Mitigation(
        val damage: Double,
        val pierced: Boolean,
        val penRatio: Double,
        val armorDurabilityLoss: Double,
        val covered: Boolean,
        /**
         * 本次减伤实际用到的护甲件（含本部位、耐久 > 0 的那些）。
         *
         * 由 [mitigate] 一并返回，调用方**不要**再自己 `pieces(target)` 一遍：
         * 那等于每发子弹多做一轮装备扫描 + NBT 解析（霰弹一次 8 颗弹丸就是 16 次），
         * 而且两次扫描之间护甲可能被换下，导致「减伤用 A 套、耐久扣 B 套」。
         */
        val pieces: List<ArmorPiece> = emptyList(),
    )

    data class ArmorMaterial(
        val name: String,
        val durabilityMult: Double,
        val repairMaterial: String,
        val levelBonus: Double,
    )

    private val brokenNoticeAt = ConcurrentHashMap<UUID, Long>()

    /** 当前装备槽里的真实 ItemStack；耐久写回后还会显式 set 回装备槽。 */
    fun pieces(target: LivingEntity): List<ArmorPiece> {
        val equipment = try {
            target.equipment ?: return emptyList()
        } catch (_: Exception) {
            return emptyList()
        }
        val slots = listOf(
            "HEAD" to equipment.helmet,
            "BODY" to equipment.chestplate,
            "LEGS" to equipment.leggings,
            "FEET" to equipment.boots,
        )
        return slots.mapNotNull { (slot, item) ->
            val data = GunRegistry.armorOf(item) ?: return@mapNotNull null
            val actual = item ?: return@mapNotNull null
            ArmorPiece(actual, slot, data, durability(actual, data), data.durability.coerceAtLeast(0.0))
        }
    }

    fun durability(item: ItemStack, data: ArmorData): Double = try {
        item.getItemTag().getDeep("sertraline_data.armor.durability")
            ?.asString()?.toDoubleOrNull()
            ?.takeIf { it.isFinite() }
            ?.coerceIn(0.0, data.durability.coerceAtLeast(0.0))
            ?: data.durability.coerceAtLeast(0.0)
    } catch (_: Exception) {
        data.durability.coerceAtLeast(0.0)
    }

    fun writeDurability(item: ItemStack, value: Double) {
        try {
            val tag = item.getItemTag()
            tag.putDeep("sertraline_data.armor.durability", value.coerceAtLeast(0.0))
            tag.saveTo(item)
        } catch (e: Exception) {
            devLog("[Gun] 写入护甲耐久失败: ${e.message}")
        }
    }

    fun hitPart(target: LivingEntity, hitPoint: Location): String {
        // 与韧性系统共用同一套判定：此前这里用 0.85/0.55/0.35 且只返回 HEAD/BODY/STOMACH/LEGS，
        // 与 BodyHealthManager 的 0.80/0.58/0.40 + 左右侧向判定不一致，导致
        // 「韧性结算头部、护甲结算胸甲」，且手臂/单腿护甲永远匹配不上。
        return io.github.zzzyyylllty.chotentech.function.body.BodyHealthManager.hitPart(target, hitPoint)
    }

    /** 把 `LEGS` / `ARMS` 这类旧别名展开成具体肢，避免配置与判定两侧用词不一致。 */
    internal fun expandPart(part: String): Set<String> = when (val id = part.trim().uppercase()) {
        "LEGS" -> setOf("LLEG", "RLEG")
        "ARMS" -> setOf("LARM", "RARM")
        "" -> emptySet()
        else -> setOf(id)
    }

    /**
     * 槽位在**未显式配置 `part`** 时的默认覆盖范围。
     *
     * 抽成纯函数是为了能单测：`covers` 需要真实 `ItemStack`，单测里构造不出来。
     */
    internal fun slotCovers(slot: String, part: String): Boolean {
        val wanted = expandPart(part)
        if (wanted.isEmpty()) return false
        return when (slot.uppercase()) {
            "HEAD" -> wanted.any { it == "HEAD" }
            "BODY" -> wanted.any { it in setOf("BODY", "STOMACH", "LARM", "RARM") }
            "LEGS" -> wanted.any { it in setOf("LLEG", "RLEG", "STOMACH") }
            "FEET" -> wanted.any { it in setOf("LLEG", "RLEG") }
            else -> false
        }
    }

    private val regionIds = BodyHitRegion.values().associateWith {
        when (it) {
            BodyHitRegion.LEFT_ARM, BodyHitRegion.RIGHT_ARM,
            BodyHitRegion.LEFT_LEG, BodyHitRegion.RIGHT_LEG -> it.part
            else -> it.name
        }
    }

    internal fun matchesRegion(parts: List<String>, region: BodyHitRegion): Boolean =
        parts.any { raw ->
            val id = raw.trim().uppercase()
            id == regionIds.getValue(region) || id == region.displayName || region.part in expandPart(id)
        }

    fun covers(piece: ArmorPiece, region: BodyHitRegion): Boolean =
        if (piece.data.partConfigured) matchesRegion(piece.data.part, region)
        else slotCovers(piece.slot, region.part)

    fun covers(piece: ArmorPiece, part: String): Boolean =
        BodyHitRegion.values().any { matchesRegion(listOf(part), it) && covers(piece, it) }

    fun material(name: String): ArmorMaterial {
        val key = name.trim().uppercase().ifEmpty { "IRON" }
        val configured = GunSettings.armor.materials[key]
        if (configured != null) return configured.copy(name = key)
        val fallback = when (key) {
            "DIAMOND" -> ArmorMaterial(key, 0.6, "DIAMOND", 5.0)
            "IRON" -> ArmorMaterial(key, 1.0, "IRON_INGOT", 0.0)
            "STEEL" -> ArmorMaterial(key, 0.85, "IRON_INGOT", 2.0)
            "LEATHER" -> ArmorMaterial(key, 1.4, "LEATHER", -5.0)
            else -> {
                devLog { "[Gun] 未知护甲材质 $name，按 IRON 结算" }
                GunSettings.armor.materials["IRON"]
                    ?: ArmorMaterial("IRON", 1.0, "IRON_INGOT", 0.0)
            }
        }
        return fallback
    }

    /**
     * 护甲减伤。
     *
     * @param preloaded 调用方已经取好的护甲件（同一次开火内的缓存，见 [piecesForShot]）；
     *   为 null 时现场扫描一次装备槽
     */
    fun mitigate(
        raw: Double,
        ammo: AmmoData,
        target: LivingEntity,
        hitPoint: Location,
        crit: Boolean,
        preloaded: List<ArmorPiece>? = null,
    ): Mitigation {
        val region = io.github.zzzyyylllty.chotentech.function.body.BodyHealthManager.hitRegion(target, hitPoint)
        val covered = (preloaded ?: pieces(target)).filter { covers(it, region) && it.durability > 0.0 }
        if (covered.isEmpty()) {
            return Mitigation(raw, true, Double.POSITIVE_INFINITY, 0.0, false, emptyList())
        }

        val armorDef = covered.sumOf { it.data.defense }
        val durRatio = covered.map {
            if (it.maxDurability > 0.0) (it.durability / it.maxDurability).coerceIn(0.0, 1.0) else 0.0
        }.average()
        val highestLevel = covered.maxByOrNull { it.data.defenseLevel } ?: covered.first()
        val armorLevel = highestLevel.data.defenseLevel + material(highestLevel.data.material).levelBonus
        val effDef = armorDef * (0.5 + 0.5 * durRatio)
        val effLevel = armorLevel * (0.5 + 0.5 * durRatio)
        val penRatio = ammo.penetration / max(effLevel, 1.0)
        val pierced = penRatio >= GunTuning.armorPierceGuaranteedRatio || Random.nextDouble() < pierceChance(penRatio)
        val durabilityMult = covered.map { material(it.data.material).durabilityMult }.average()
        var loss = ammo.armorDamage * durabilityMult * (1.0 + penRatio * GunTuning.armorPenetrationDurabilityFactor)

        val damage: Double
        if (pierced) {
            damage = raw * piercedDamageRatio(effDef)
            loss *= GunTuning.armorPiercedDurabilityMult
        } else {
            damage = raw * blockedLeakRatio(effDef, penRatio)
        }
        if (crit) loss *= GunTuning.armorCritDurabilityMult
        // 把用过的护甲件一并交回去，调用方不必再扫描一遍装备槽
        return Mitigation(damage, pierced, penRatio, loss, true, covered)
    }

    /** 击穿概率：穿甲比低于 `pierce-min-ratio` 为 0，之后在 `pierce-span` 区间内线性爬升到 1。 */
    internal fun pierceChance(penRatio: Double): Double {
        if (penRatio >= GunTuning.armorPierceGuaranteedRatio) return 1.0
        return ((penRatio - GunTuning.armorPierceMinRatio) / GunTuning.armorPierceSpan.coerceAtLeast(1e-6))
            .coerceIn(0.0, 1.0)
    }

    /** 击穿后剩余伤害比例：`1 - def / (def + ref) * maxReduction`。 */
    internal fun piercedDamageRatio(effDef: Double): Double {
        val def = effDef.coerceAtLeast(0.0)
        return 1.0 - def / (def + GunTuning.armorPiercedDefenseRef) * GunTuning.armorPiercedMaxReduction
    }

    /**
     * 未击穿时的漏伤比例。
     *
     * 以前固定 `raw * 0.2`，与护甲防御、穿甲差额都无关（8 防御的皮甲和 46 防御的重甲挡下的伤害一样）。
     * 现在：
     * ```
     * leak = base * (1 + (defensePivot - effDef) / 100 * defenseWeight)
     *             * (1 + (penRatio - penPivot) * penWeight)
     *      → clamp(min, max)
     * ```
     * 防御越高漏得越少、子弹越接近击穿漏得越多。默认参数下中档护甲（防御 25、穿甲比 0.8）
     * 正好是原来的 0.2，示例护甲的漏伤落在约 0.15 ~ 0.25 之间。
     */
    internal fun blockedLeakRatio(effDef: Double, penRatio: Double): Double {
        val defTerm = 1.0 + (GunTuning.blockedLeakDefensePivot - effDef.coerceAtLeast(0.0)) / 100.0 *
            GunTuning.blockedLeakDefenseWeight
        val pen = if (penRatio.isFinite()) penRatio.coerceAtLeast(0.0) else GunTuning.armorPierceGuaranteedRatio
        val penTerm = 1.0 + (pen - GunTuning.blockedLeakPenetrationPivot) * GunTuning.blockedLeakPenetrationWeight
        val leak = GunTuning.blockedLeakBase * defTerm.coerceAtLeast(0.0) * penTerm.coerceAtLeast(0.0)
        return leak.coerceIn(GunTuning.blockedLeakMin, GunTuning.blockedLeakMax)
    }

    /**
     * 按 defense 占比分摊；零防御护甲均摊，并在跨 0 的那次提示破碎。
     *
     * 若这些护甲件来自开火级缓存（[piecesForShot]），扣完后把缓存里的耐久同步成新值，
     * 否则同一次开火的下一颗弹丸会拿旧耐久再算一次、把这次的损耗覆盖掉。
     */
    fun applyDurabilityLoss(target: LivingEntity, part: String, loss: Double, covered: List<ArmorPiece>) {
        if (loss <= 0.0 || !loss.isFinite() || covered.isEmpty()) return
        val totalDefense = covered.sumOf { it.data.defense.coerceAtLeast(0.0) }
        var broke = false
        val updated = HashMap<String, ArmorPiece>()
        for (piece in covered) {
            // 不信任 piece.item（可能来自开火级缓存，是旧引用）：重新读槽位，
            // 确认还是同一种护甲才写；耐久以槽位里的当前值为准，不覆盖期间的其它损耗。
            val current = slotItem(target, piece.slot) ?: continue
            if (GunRegistry.armorOf(current)?.id != piece.data.id) continue
            val before = durability(current, piece.data)
            val share = if (totalDefense > 0.0) piece.data.defense.coerceAtLeast(0.0) / totalDefense
            else 1.0 / covered.size
            val next = (before - loss * share).coerceIn(0.0, piece.maxDurability)
            writeDurability(current, next)
            val fresh = piece.copy(item = current, durability = next)
            writeBack(target, fresh)
            updated[piece.slot] = fresh
            if (before > 0.0 && next <= 0.0) broke = true
        }
        shotCache[target.uniqueId]?.let { cached ->
            cached.pieces = cached.pieces.map { piece -> updated[piece.slot] ?: piece }
        }
        if (broke) notifyBroken(target, part)
    }

    // ==================== 开火级护甲缓存 ====================

    /** 同一次开火（shotId）内对同一目标复用的护甲件；[tick] 用于让跨 tick 的旧缓存失效。 */
    private class ShotPieces(val shotId: Long, val tick: Long, @Volatile var pieces: List<ArmorPiece>)

    /** 目标 uuid → 最近一次开火的护甲快照（只在主线程读写）。 */
    private val shotCache = HashMap<UUID, ShotPieces>()

    /**
     * 同一次开火内复用护甲件：霰弹 8 颗弹丸打同一个目标，只解析一次 4 个装备槽的 NBT。
     *
     * 缓存只在「同一 shotId 且同一 tick 或下一 tick」内有效，避免玩家换装后还用旧护甲。
     * [shotId] <= 0（非开火来源）时不缓存。
     */
    fun piecesForShot(target: LivingEntity, shotId: Long, tick: Long): List<ArmorPiece> {
        if (shotId <= 0L) return pieces(target)
        val cached = shotCache[target.uniqueId]
        if (cached != null && cached.shotId == shotId && tick - cached.tick in 0L..1L) return cached.pieces
        val fresh = pieces(target)
        if (shotCache.size > 256) shotCache.entries.removeIf { tick - it.value.tick > 1L }
        shotCache[target.uniqueId] = ShotPieces(shotId, tick, fresh)
        return fresh
    }

    private fun slotItem(target: LivingEntity, slot: String): ItemStack? = try {
        val equipment = target.equipment
        when (slot) {
            "HEAD" -> equipment?.helmet
            "BODY" -> equipment?.chestplate
            "LEGS" -> equipment?.leggings
            "FEET" -> equipment?.boots
            else -> null
        }
    } catch (_: Exception) {
        null
    }

    private fun writeBack(target: LivingEntity, piece: ArmorPiece) {
        try {
            val equipment = target.equipment ?: return
            when (piece.slot) {
                "HEAD" -> equipment.setHelmet(piece.item)
                "BODY" -> equipment.setChestplate(piece.item)
                "LEGS" -> equipment.setLeggings(piece.item)
                "FEET" -> equipment.setBoots(piece.item)
            }
        } catch (e: Exception) {
            devLog("[Gun] 护甲耐久写回装备槽失败: ${e.message}")
        }
    }

    private fun notifyBroken(target: LivingEntity, part: String) {
        val player = target as? Player ?: return
        val now = System.currentTimeMillis()
        val previous = brokenNoticeAt[player.uniqueId] ?: 0L
        if (now - previous < 1000L) return
        brokenNoticeAt[player.uniqueId] = now
        GunPrompt.show(player, "<#E08A98>${part}护甲已破碎", force = true)
    }

    /** 清理破碎提示节流缓存（玩家下线 / 关服时调用，避免按 UUID 长期残留）。 */
    fun clearNotice(player: Player) {
        brokenNoticeAt.remove(player.uniqueId)
        shotCache.remove(player.uniqueId)
    }

    fun clearNotices() {
        brokenNoticeAt.clear()
        shotCache.clear()
    }

    /**
     * 维修：耐久提升到「上限的 50%」，已高于 50% 的再补上限的 50%（不超过上限）。
     *
     * 以前只允许修「耐久为 0」的护甲，而 [ArmorRepair] 已经放开了「未满即可修」——
     * 两边对不上，0~上限之间的护甲每次都是「扣材料 → 维修失败 → 退材料」。
     * 也不能简单写死成 50%：耐久 80% 的护甲修完反而掉到 50%。
     *
     * @return 维修后耐久确实提高了才返回 true；调用方负责材料校验与消耗
     */
    fun repair(item: ItemStack): Boolean {
        val data = GunRegistry.armorOf(item) ?: return false
        val before = durability(item, data)
        val next = repairedDurability(before, data.durability)
        if (next <= before + 1e-6) return false
        writeDurability(item, next)
        return true
    }

    /** [repair] 的纯计算部分（便于单测）：低于半耐久修到一半，否则补一半上限，不超过上限。 */
    internal fun repairedDurability(before: Double, maxDurability: Double): Double {
        val max = maxDurability.coerceAtLeast(0.0)
        val half = max * 0.5
        val current = before.coerceIn(0.0, max)
        return (if (current < half) half else current + half).coerceAtMost(max)
    }

    fun totalMachineEfficiencyModifier(player: Player): Double = pieces(player).sumOf {
        if (it.durability <= 0.0) return@sumOf 0.0
        val ratio = if (it.maxDurability > 0.0) (it.durability / it.maxDurability).coerceIn(0.0, 1.0) else 0.0
        it.data.machineEfficiency * (0.5 + 0.5 * ratio)
    }

    /** 全部未破碎护甲的移速修正之和；零耐久贡献为 0，其余按 0.5 + 0.5 * ratio 衰减。 */
    fun totalSpeedModifier(player: Player): Double = pieces(player).sumOf {
        if (it.durability <= 0.0) return@sumOf 0.0
        val ratio = if (it.maxDurability > 0.0) (it.durability / it.maxDurability).coerceIn(0.0, 1.0) else 0.0
        it.data.speed * (0.5 + 0.5 * ratio)
    }
}
