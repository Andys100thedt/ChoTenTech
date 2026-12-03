package io.github.zzzyyylllty.chotentech.feature.gun

import io.github.zzzyyylllty.chotentech.util.devLog
import org.bukkit.FluidCollisionMode
import org.bukkit.GameMode
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.Particle
import org.bukkit.Tag
import org.bukkit.World
import org.bukkit.block.Block
import org.bukkit.entity.Entity
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Player
import org.bukkit.util.BoundingBox
import org.bukkit.util.Vector
import java.util.UUID
import kotlin.math.abs

/**
 * 一发飞行中的子弹。
 *
 * - [pos] 当前位置（世界坐标，每次子步推进）
 * - [velocity] 速度（格 / tick）
 * - [traveled] 已飞行距离（格），伤害衰减与射程判定都用它
 * - [entityPierceLeft] 剩余可命中实体次数（每命中一个实体消耗 1，归零回收）
 * - [blockPierceLeft] 剩余可打穿薄方块次数（每打穿一块消耗 1；归零后遇到下一块方块即停下，
 *   但**不会**因为刚打穿最后一块就立刻回收 —— 穿过玻璃板后仍能命中后面的目标）
 * - [speedLoss] / [damageLoss] 每次穿透的速度/伤害损失比例（穿透配置的快照）
 * - [damage]**（P1 追加）** 当前伤害基数，穿透时按 [damageLoss] 衰减，命中时交给 [GunDamage]
 * - [shotId] 所属的「一次开火」编号（霰弹的 N 颗弹丸共享）；[GunDamage] 用它做无敌帧放行与护甲缓存
 */
data class Bullet(
    var pos: Location,
    var velocity: Vector,
    var traveled: Double,
    val ammo: AmmoData,
    val gun: GunData,
    val owner: UUID,
    var entityPierceLeft: Int,
    var blockPierceLeft: Int,
    val speedLoss: Double,
    val damageLoss: Double,
    var damage: Double,
    val shotId: Long = 0L,
    /** 同一发子弹对同一实体只结算一次，即使穿透后仍停留在其碰撞箱内。 */
    val hitEntityIds: MutableSet<UUID> = mutableSetOf(),
)

/**
 * 纯服务端弹道模拟（不生成实体，不做客户端预测）。
 *
 * 每 tick 由 [GunStateManager] 的全局 1 tick 循环调用一次 [tick]：
 * 1. `v.y -= gravity`，`v *= drag`
 * 2. 本 tick 的整段位移上做**一次**实体检测（`getNearbyEntities` + 射线-AABB），
 *    得到按穿入距离排好序的全部候选 —— 连续线段判定不会漏掉高速子弹，
 *    也避免每 tick 每发子弹查 8 次实体表
 * 3. `steps = ceil(|位移| / sub-step).coerceAtMost(max-sub-steps)`，按子步做**方块**检测
 *    （`rayTraceBlocks` + 碰撞箱 AABB 求厚度）；每个子步先结算落在方块之前的实体命中
 * 4. 打穿方块后本 tick 停在方块背面，下一 tick 从新位置重新做实体检测
 * 5. 每 tick 在当前位置打 1 个曳光粒子
 *
 * 线程：全部在主线程（由 GunStateManager 保证）。
 */
object GunBallistics {

    /** Spend one penetration allowance after a block/entity hit; zero means the bullet expires. */
    internal fun consumePierce(pierceLeft: Int): Int = (pierceLeft - 1).coerceAtLeast(0)

    // ==================== 诊断计数 ====================
    //
    // 「打不中实体 / 打了没伤害」这种问题靠猜没用：这里按链路分段计数，
    // `/ctt gun state` 会打印 —— 哪一段是 0 就断在哪一段。
    //   发射：实际生成了多少发子弹
    //   命中实体：射线扫到实体并进入结算的次数
    //   命中方块：打在方块上的次数
    //   结算生效：GunDamage 里 damage() 真正没被取消的次数

    @Volatile
    var spawned: Long = 0L
        private set

    @Volatile
    var entityHits: Long = 0L
        private set

    @Volatile
    var blockHits: Long = 0L
        private set

    /** 在途子弹已满、且射手自己一发在飞的都没有时，被丢弃的生发次数。 */
    @Volatile
    var droppedFull: Long = 0L
        private set

    /**
     * 枪械系统自己的 tick 计数（每次 [tick] 自增 1）。
     *
     * 射速闸门 / 热成像扫描节拍 / 开火级缓存都用它，**不用 `world.fullTime`**：
     * `/tick freeze` 会冻住世界时间，但调度器任务照常运行，这个计数照样前进。
     */
    @Volatile
    var currentTick: Long = 0L
        private set

    /** 实体扫描盒在弹道线段外统一外扩的格数（子弹有半径，命中判定要比线段宽一点）。 */
    private const val ENTITY_BOX_MARGIN = 0.4

    /** 飞行中的子弹（队头最早）；超上限时从队头 O(1) 回收。 */
    private val bullets = ArrayDeque<Bullet>()

    /** 当前飞行中的子弹数量（调试用）。 */
    fun size(): Int = bullets.size

    /**
     * 生成一发子弹。
     *
     * @param player 射手（用于排除自身命中 + 伤害归属）
     * @param origin 出膛点（世界坐标）
     * @param direction 单位方向向量
     * @param distance 已经飞过的距离（多弹丸武器可以预置，默认 0）
     * @param speedMultiplier 速度倍率（1.0 = 原始弹速；耐久磨损让弹速变慢，由 [GunShoot] 算好传入）
     * @param shotId 所属的「一次开火」编号（同一次开火的弹丸共享；0 = 不属于任何开火）
     */
    fun spawn(
        player: Player,
        origin: Location,
        direction: Vector,
        ammo: AmmoData,
        gun: GunData,
        distance: Double = 0.0,
        speedMultiplier: Double = 1.0,
        shotId: Long = 0L,
    ) {
        val cfg = GunSettings.ballistics
        val speedMult = speedMultiplier.takeIf { it.isFinite() && it > 0.0 } ?: 1.0
        val speedPerTick = (gun.attributes.bulletSpeed / 20.0) * ammo.speedMult * speedMult
        val dir = direction.clone().normalize()
        val velocity = dir.clone().multiply(speedPerTick)
        // 同时存在的子弹上限：
        // 以前超限就直接 `removeFirst()`，把**最早**的一发（可能是别人的狙击中弹）删掉 ——
        // 一个人拿霰弹枪扫射就能让全服所有人的在途子弹凭空消失。
        // 现在先回收**射手自己**最早的子弹；自己一发都没有（别人已经占满上限）时，
        // 这一发不再生成，而不是挤掉别人的。
        val cap = cfg.maxBullets.coerceAtLeast(1)
        if (bullets.size >= cap) {
            val own = bullets.firstOrNull { it.owner == player.uniqueId }
            if (own != null) {
                bullets.remove(own)
            } else {
                droppedFull++
                devLog { "[Gun] 在途子弹已达上限 ${bullets.size}/$cap，本次未生成（不属于该射手的子弹不会被回收）" }
                return
            }
        }
        val pierce = pierceCountOf(ammo)
        bullets.addLast(
            Bullet(
                pos = origin.clone(),
                velocity = velocity,
                traveled = distance,
                ammo = ammo,
                gun = gun,
                owner = player.uniqueId,
                entityPierceLeft = pierce,
                blockPierceLeft = pierce,
                speedLoss = GunSettings.penetration.speedLoss,
                damageLoss = GunSettings.penetration.damageLoss,
                damage = ammo.damage,
                shotId = shotId,
            ),
        )
        spawned++
        devLog {
            "[Gun] 生成子弹 gun=${gun.id} ammo=${ammo.id} shot=$shotId " +
                "伤害基数=${ammo.damage} 弹速=${"%.2f".format(speedPerTick)}/t " +
                "每发弹丸=${ammo.pellets} 起点=${origin.x.toInt()},${origin.y.toInt()},${origin.z.toInt()}"
        }
    }

    /**
     * 穿透次数 = 1 + 穿甲值/50（穿甲 50 → 2 次，穿甲 100 → 3 次）。
     *
     * 实体命中与方块穿透**各自**拥有这么多次：低穿甲弹（< 50）也能打穿一块薄方块后继续飞，
     * 命中实体后仍按原规则（次数用完即回收）。
     */
    internal fun pierceCountOf(ammo: AmmoData): Int =
        (1 + (ammo.penetration / 50.0).toInt()).coerceIn(1, 8)

    /** 清空所有子弹（关服 / 重载时调用）。 */
    fun clear() {
        bullets.clear()
    }

    // ==================== 每 tick 推进 ====================

    /**
     * 推进一 tick。
     *
     * 每发子弹从队头取出、推进、仍存活则放回队尾：整轮 O(n)，没有中间删除的搬移开销，
     * 也不依赖 `Bullet` 的 `equals`（data class，两发状态完全相同的子弹会相等）。
     * 本轮新生成的子弹（命中回调里触发）排在队尾，不会在本轮被推进。
     */
    fun tick() {
        currentTick++
        if (bullets.isEmpty()) return
        val count = bullets.size
        repeat(count) {
            if (bullets.isEmpty()) return
            val bullet = bullets.removeFirst()
            val remove = try {
                step(bullet)
            } catch (_: Exception) {
                true
            }
            if (!remove) bullets.addLast(bullet)
        }
    }

    /** @return true = 这一发该回收了 */
    private fun step(bullet: Bullet): Boolean {
        val cfg = GunSettings.ballistics
        val world = bullet.pos.world ?: return true
        val maxRange = (bullet.gun.attributes.range * cfg.maxRangeMultiplier).coerceAtLeast(0.0)
        if (bullet.traveled >= maxRange) return true

        // 1) 重力 + 阻力
        // `ballistics.drag` 读配置时没有夹取：> 1 会让子弹越飞越快、< 0 会每 tick 反向。
        val drag = cfg.drag.takeIf { it.isFinite() }?.coerceIn(0.0, 1.0) ?: 1.0
        bullet.velocity = Vector(
            bullet.velocity.x * drag,
            bullet.velocity.y * drag - cfg.gravity,
            bullet.velocity.z * drag,
        )

        val speed = bullet.velocity.length()
        if (speed < 1e-5) return true

        // 本 tick 的整段位移（截到剩余射程，射程外的命中不可能发生）
        val tickLength = minOf(speed, maxRange - bullet.traveled)
        if (tickLength <= 1e-9) return true
        val dir = bullet.velocity.clone().normalize()
        val start = bullet.pos.clone()
        val startVec = start.toVector()
        val startTraveled = bullet.traveled

        // 2) 整段一次实体检测：按穿入距离排序的全部候选
        val targets = findEntityHits(bullet, start, dir, tickLength)
        var cursor = 0

        // 3) 整段一次方块检测。
        //
        // 以前把这一 tick 的位移再切成最多 maxSubSteps 个子步、每个子步各做一次 rayTraceBlocks。
        // 但 `rayTraceBlocks` 本身就是逐体素推进的，子步只会把同一段射线重复走几遍
        // （子弹上限 400 发 × 8 子步 = 3200 次/ tick），实体顺序也已经由第 2 步一次排好。
        // 路径经过未加载区块时直接回收：射线穿过未加载区块会触发主线程同步加载，卡服。
        // 以前只查终点所在区块，但高速弹一 tick 能飞 40+ 格（跨 2~3 个区块），
        // 中间那个未加载区块照样会被 rayTraceBlocks 同步加载。
        if (!pathChunksLoaded(world, startVec, dir, tickLength)) return true
        val hit = try {
            world.rayTraceBlocks(start, dir, tickLength, FluidCollisionMode.NEVER, true)
        } catch (_: Exception) {
            null
        }
        val block = hit?.hitBlock
        val hitPos = hit?.hitPosition
        val blockAt = if (block != null && hitPos != null) {
            startVec.distance(hitPos)
        } else {
            Double.POSITIVE_INFINITY
        }
        val segmentEnd = minOf(tickLength, blockAt)

        // 先结算落在方块之前（或本段之内）的实体命中，按穿入距离由近到远
        while (cursor < targets.size && targets[cursor].first <= segmentEnd) {
            val (entryDistance, target) = targets[cursor++]
            if (target.uniqueId in bullet.hitEntityIds || target.isDead) continue
            bullet.hitEntityIds += target.uniqueId
            val hitPoint = start.clone().add(dir.clone().multiply(entryDistance))
            // 伤害衰减必须使用本次命中点的距离，而不是本 tick 开始时的累计距离。
            // 高速子弹可能在一个 tick 内飞过很长距离，否则近距离命中会被错误地按 0 距离结算。
            val hitDistance = startTraveled + entryDistance
            entityHits++
            devLog {
                "[Gun] 命中实体 type=${target.type} 距离=${"%.2f".format(hitDistance)} " +
                    "伤害基数=${"%.2f".format(bullet.damage)} 穿甲=${bullet.ammo.penetration}"
            }
            val stoppedByArmor = GunDamage.applyHit(bullet, target, hitPoint, hitDistance)
            bullet.entityPierceLeft = consumePierce(bullet.entityPierceLeft)
            // 穿透一个人之后，后续目标要按 penetration.speed-loss / damage-loss 衰减
            // （以前只对方块穿透生效，实体穿透等于白送满伤害）。
            bullet.damage *= (1.0 - bullet.damageLoss)
            bullet.velocity = bullet.velocity.multiply(1.0 - bullet.speedLoss)
            // 没击穿的护甲会把这一发留在目标身上
            if (stoppedByArmor) return true
            if (bullet.entityPierceLeft <= 0) return true
        }

        if (block != null && hitPos != null) {
            if (bullet.blockPierceLeft > 0 && canPierce(block)) {
                val thickness = thicknessOf(block, startVec, dir, tickLength)
                bullet.blockPierceLeft = consumePierce(bullet.blockPierceLeft)
                bullet.velocity = bullet.velocity.multiply(1.0 - bullet.speedLoss)
                bullet.damage *= (1.0 - bullet.damageLoss)
                // 挪到方块另一侧，完成这次穿透，避免下一 tick 又打在同一面墙上。
                val exit = hitPos.clone().add(dir.clone().multiply(thickness + 0.05))
                val exitDistance = startVec.distance(exit)
                if (startTraveled + exitDistance >= maxRange) return true
                bullet.traveled = startTraveled + exitDistance
                bullet.pos = exit.toLocation(world)
                // 穿透次数用完也不立即回收：继续飞行，能命中墙后的目标，再遇到方块才停下。
                // 穿透后本 tick 不再推进（避免一 tick 连穿多堵墙），下一 tick 从背面重新检测实体。
                spawnTracer(world, bullet.pos)
                return false
            }
            // 打不穿：停在方块表面
            blockHits++
            playBlockHit(world, hitPos.toLocation(world))
            return true
        }

        // 4) 推进
        bullet.pos = start.clone().add(dir.clone().multiply(tickLength))
        bullet.traveled = startTraveled + tickLength

        // 截断到射程上限的那一段到点即回收，不必再多活一 tick
        if (bullet.traveled >= maxRange - 1e-9) return true

        // 5) 曳光（每 tick 1 个）
        spawnTracer(world, bullet.pos)
        return false
    }

    /**
     * 线段 [origin] → [origin] + [dir] * [len] 在 XZ 平面上经过的区块是否全部已加载。
     *
     * 按区块网格做 2D DDA 逐格遍历（斜穿区块角也不会漏），一 tick 最多几个区块，开销可忽略。
     */
    private fun pathChunksLoaded(world: World, origin: Vector, dir: Vector, len: Double): Boolean {
        val endX = origin.x + dir.x * len
        val endZ = origin.z + dir.z * len
        var cx = kotlin.math.floor(origin.x).toInt() shr 4
        var cz = kotlin.math.floor(origin.z).toInt() shr 4
        val targetX = kotlin.math.floor(endX).toInt() shr 4
        val targetZ = kotlin.math.floor(endZ).toInt() shr 4
        if (!isChunkLoaded(world, cx, cz)) return false
        val stepX = if (dir.x > 0.0) 1 else -1
        val stepZ = if (dir.z > 0.0) 1 else -1
        val deltaX = if (abs(dir.x) < 1e-12) Double.POSITIVE_INFINITY else 16.0 / abs(dir.x)
        val deltaZ = if (abs(dir.z) < 1e-12) Double.POSITIVE_INFINITY else 16.0 / abs(dir.z)
        val nextBoundX = (if (stepX > 0) cx + 1 else cx) * 16.0
        val nextBoundZ = (if (stepZ > 0) cz + 1 else cz) * 16.0
        var tMaxX = if (deltaX.isInfinite()) Double.POSITIVE_INFINITY else (nextBoundX - origin.x) / dir.x
        var tMaxZ = if (deltaZ.isInfinite()) Double.POSITIVE_INFINITY else (nextBoundZ - origin.z) / dir.z
        // 防御性上限：正常一 tick 只跨几个区块
        var guard = 64
        while ((cx != targetX || cz != targetZ) && guard-- > 0) {
            if (tMaxX < tMaxZ) {
                if (tMaxX > len) break
                cx += stepX
                tMaxX += deltaX
            } else {
                if (tMaxZ > len) break
                cz += stepZ
                tMaxZ += deltaZ
            }
            if (!isChunkLoaded(world, cx, cz)) return false
        }
        return isChunkLoaded(world, targetX, targetZ)
    }

    /**
     * 区块是否已加载。
     *
     * 新版 Paper 把 `World#isChunkLoaded(x, z)` 标了 deprecated，优先用带 `getChunkAtAsyncUrgently` 的
     * 语义没有意义 —— 这里只需要一个「不触发加载的只读判断」，退回 `isChunkGenerated` + 运行时
     * 兜底：老服务端上 `isChunkLoaded` 仍可用。
     */
    @Suppress("DEPRECATION")
    private fun isChunkLoaded(world: World, chunkX: Int, chunkZ: Int): Boolean {
        return try {
            world.isChunkLoaded(chunkX, chunkZ)
        } catch (_: Throwable) {
            true
        }
    }

    // ==================== 方块穿透判定 ====================

    /**
     * 方块「厚度」：沿射线方向穿入到穿出的距离（格），只用来算穿透后的出口位置。
     *
     * 用 `block.getCollisionShape().getBoundingBoxes()`（方块局部 0~1 坐标）平移到世界坐标后
     * 做线段-AABB 相交；取最近的那个碰撞箱的 (穿出 - 穿入) 作为厚度。
     * 没有碰撞箱（例如纯装饰方块）返回 0。
     *
     * ⚠️ 不能拿它判断「能不能打穿」：射线擦过整格方块的棱角时弦长也可以很短。
     * 「薄不薄」看碰撞箱自身最窄的那一维（[shapeMinExtent]）。
     */
    private fun thicknessOf(block: Block, origin: Vector, dir: Vector, len: Double): Double {
        val boxes = try {
            block.collisionShape.boundingBoxes
        } catch (_: Exception) {
            return 0.0
        }
        if (boxes.isEmpty()) return 0.0
        val ox = block.x.toDouble()
        val oy = block.y.toDouble()
        val oz = block.z.toDouble()

        var bestEntry = Double.MAX_VALUE
        var bestThickness = 0.0
        for (box in boxes) {
            val worldBox = BoundingBox(
                box.minX + ox, box.minY + oy, box.minZ + oz,
                box.maxX + ox, box.maxY + oy, box.maxZ + oz,
            )
            // 已命中该碰撞箱，完整求 entry→exit；不能用子步长截断出口，否则会重复穿同一方块。
            val range = rayBoxRange(origin, dir, maxOf(len, 8.0), worldBox) ?: continue
            if (range.first < bestEntry) {
                bestEntry = range.first
                bestThickness = (range.second - range.first).coerceAtLeast(0.0)
            }
        }
        return bestThickness
    }

    /**
     * 碰撞箱最窄一维的尺寸（格）：所有碰撞箱里「最大那一维都很窄」才算薄。
     *
     * 取每个碰撞箱的最小边长，再取这些值里的**最大值**：玻璃板（0.125 宽）、地毯（0.0625 高）
     * 是薄的；整格方块（1.0）、台阶（0.5）不是。没有碰撞箱返回 0。
     */
    private fun shapeMinExtent(block: Block): Double {
        val boxes = try {
            block.collisionShape.boundingBoxes
        } catch (_: Exception) {
            return 1.0
        }
        if (boxes.isEmpty()) return 0.0
        return boxes.maxOf { box -> minOf(box.widthX, box.height, box.widthZ) }
    }

    /**
     * 明确可打穿的「薄」方块白名单（标签部分）。
     *
     * 以前用 `name.contains("GLASS" / "SNOW" / "GRASS" / "DOOR" / "FENCE" …)` 子串匹配，
     * 于是整格的玻璃块、雪块、草方块（GRASS_BLOCK）、甚至 `*_FENCE_GATE` 以外的各种同名整块都能被打穿。
     * 现在只认这些明确的非整格 / 碰撞箱很薄的方块。
     */
    private val PENETRABLE_TAGS: List<Tag<Material>> by lazy {
        listOfNotNull(
            safeTag { Tag.LEAVES },
            safeTag { Tag.DOORS },
            safeTag { Tag.TRAPDOORS },
            safeTag { Tag.FENCES },
            safeTag { Tag.FENCE_GATES },
            safeTag { Tag.WOOL_CARPETS },
            safeTag { Tag.BUTTONS },
            safeTag { Tag.RAILS },
            safeTag { Tag.CANDLES },
            safeTag { Tag.SAPLINGS },
            safeTag { Tag.FLOWERS },
            safeTag { Tag.ALL_SIGNS },
            safeTag { Tag.CLIMBABLE },
            safeTag { Tag.BANNERS },
        )
    }

    /** 明确可打穿的单个材质（标签覆盖不到的）。注意是雪**层** `SNOW`，不是雪块 `SNOW_BLOCK`。 */
    private val PENETRABLE_MATERIALS: Set<String> = setOf(
        "GLASS_PANE", "IRON_BARS", "COBWEB", "SNOW", "MOSS_CARPET", "PALE_MOSS_CARPET",
        "LEVER", "TORCH", "WALL_TORCH", "SOUL_TORCH", "SOUL_WALL_TORCH", "REDSTONE_TORCH",
        "REDSTONE_WALL_TORCH", "TRIPWIRE", "TRIPWIRE_HOOK", "FLOWER_POT",
    )

    private inline fun safeTag(block: () -> Tag<Material>?): Tag<Material>? = try {
        block()
    } catch (_: Throwable) {
        null
    }

    /** 材质是否在白名单里：标签 / 单个材质 / 有色玻璃板 `*_STAINED_GLASS_PANE` / 各种 `*_BARS`。 */
    private fun isWhitelisted(type: Material): Boolean {
        val name = type.name
        if (name in PENETRABLE_MATERIALS) return true
        if (name.endsWith("_GLASS_PANE") || name.endsWith("_BARS")) return true
        return PENETRABLE_TAGS.any {
            try {
                it.isTagged(type)
            } catch (_: Exception) {
                false
            }
        }
    }

    /**
     * 能否打穿：
     * - 硬度必须在 `penetration.hardness-limit` 以内（铁门、铁栏杆默认打不穿）；
     * - 且满足其一：在薄方块白名单里，或碰撞箱最窄一维 <= `penetration.thin`（地毯、雪层这类）。
     *
     * 整格方块（草方块、雪块、整块玻璃……）两条都不满足，打不穿。
     */
    private fun canPierce(block: Block): Boolean {
        val cfg = GunSettings.penetration
        val type = try {
            block.type
        } catch (_: Exception) {
            return false
        }
        val hardness = try {
            type.hardness.toDouble()
        } catch (_: Exception) {
            Double.MAX_VALUE
        }
        if (hardness < 0.0 || hardness > cfg.hardnessLimit) return false
        if (isWhitelisted(type)) return true
        return shapeMinExtent(block) <= cfg.thin
    }

    private fun playBlockHit(world: World, point: Location) {
        try {
            world.playSound(point, GunSettings.sounds.hitBlock, 1.0f, 1.2f)
            world.spawnParticle(Particle.CRIT, point, 2, 0.05, 0.05, 0.05)
        } catch (_: Exception) {
        }
    }

    // ==================== 实体命中判定 ====================

    /**
     * 在 [from] 到 [from + dir*len] 这一段上找出**全部**实体命中，按穿入距离升序返回 (距离, 实体)。
     *
     * 一 tick 只调一次：调用方按子步顺序依次消费，排在方块之后的命中留给下一 tick 重新检测。
     */
    private fun findEntityHits(
        bullet: Bullet,
        from: Location,
        dir: Vector,
        len: Double,
    ): List<Pair<Double, LivingEntity>> {
        val world = from.world ?: return emptyList()
        // ⚠️ 不能用 `BoundingBox.of(corner1, corner2)`：Paper 的实现是把两个角的坐标**原样**
        // 当作 (minX,minY,minZ,maxX,maxY,maxZ)，**不做排序归一化**。
        // 子弹方向只要有负分量（往下打、往 -X / -Z 打），盒子就变成 min > max 的反向盒子，
        // `overlaps` 永远返回 false → 扫不到任何实体 → 「打了没伤害」。
        // 这里显式取两个角的 min/max 再扩 0.4 格。
        val a = from.toVector()
        val b = a.clone().add(dir.clone().multiply(len))
        val box = BoundingBox(
            minOf(a.x, b.x) - ENTITY_BOX_MARGIN,
            minOf(a.y, b.y) - ENTITY_BOX_MARGIN,
            minOf(a.z, b.z) - ENTITY_BOX_MARGIN,
            maxOf(a.x, b.x) + ENTITY_BOX_MARGIN,
            maxOf(a.y, b.y) + ENTITY_BOX_MARGIN,
            maxOf(a.z, b.z) + ENTITY_BOX_MARGIN,
        )
        val candidates: Collection<Entity> = try {
            world.getNearbyEntities(box) { entity ->
                entity is LivingEntity &&
                    entity.uniqueId != bullet.owner &&
                    entity.uniqueId !in bullet.hitEntityIds &&
                    !entity.isDead &&
                    entity.health > 0.0 &&
                    // 不可伤害的目标（创造 / 旁观 / invulnerable）不能挡子弹：
                    // 以前 [GunDamage.applyHit] 会整体作废，但弹道这边仍把它当成一次命中、
                    // 扣掉一次穿透 —— 一个创造模式管理员站在两人中间就能把所有子弹吸光。
                    !entity.isInvulnerable &&
                    !(entity is Player && (entity.gameMode == GameMode.CREATIVE || entity.gameMode == GameMode.SPECTATOR))
            }
        } catch (_: Exception) {
            emptyList()
        }
        if (candidates.isEmpty()) return emptyList()

        val origin = from.toVector()
        val hits = ArrayList<Pair<Double, LivingEntity>>(candidates.size)
        for (entity in candidates) {
            val living = entity as? LivingEntity ?: continue
            val range = rayBoxRange(origin, dir, len, living.boundingBox) ?: continue
            hits += range.first to living
        }
        hits.sortBy { it.first }
        return hits
    }

    // ==================== 曳光 ====================

    private fun spawnTracer(world: World, pos: Location) {
        try {
            world.spawnParticle(Particle.END_ROD, pos, 1, 0.0, 0.0, 0.0)
        } catch (_: Exception) {
        }
    }

    // ==================== 线段-AABB 相交 ====================

    /**
     * 射线 [origin] + [dir] * t（0 <= t <= len）与 [box] 的相交区间。
     *
     * @return (穿入距离, 穿出距离)；不相交返回 null（dir 必须是单位向量）
     */
    private fun rayBoxRange(
        origin: Vector,
        dir: Vector,
        len: Double,
        box: BoundingBox,
    ): Pair<Double, Double>? {
        val o = doubleArrayOf(origin.x, origin.y, origin.z)
        val d = doubleArrayOf(dir.x, dir.y, dir.z)
        val min = doubleArrayOf(box.minX, box.minY, box.minZ)
        val max = doubleArrayOf(box.maxX, box.maxY, box.maxZ)

        var tMin = 0.0
        var tMax = len
        for (axis in 0..2) {
            if (abs(d[axis]) < 1e-9) {
                if (o[axis] < min[axis] || o[axis] > max[axis]) return null
                continue
            }
            var t1 = (min[axis] - o[axis]) / d[axis]
            var t2 = (max[axis] - o[axis]) / d[axis]
            if (t1 > t2) {
                val tmp = t1
                t1 = t2
                t2 = tmp
            }
            if (t1 > tMin) tMin = t1
            if (t2 < tMax) tMax = t2
            if (tMin > tMax) return null
        }
        return tMin to tMax
    }
}
