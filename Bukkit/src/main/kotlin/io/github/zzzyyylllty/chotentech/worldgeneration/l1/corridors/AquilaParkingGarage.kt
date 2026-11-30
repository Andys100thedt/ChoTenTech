package io.github.zzzyyylllty.chotentech.worldgeneration.l1.corridors

import io.github.zzzyyylllty.chotentech.worldgeneration.l1.RegionLayout
import io.github.zzzyyylllty.chotentech.worldgeneration.l1.RegionType
import io.github.zzzyyylllty.chotentech.worldgeneration.l1.SubRegionLayout
import org.bukkit.Material
import org.bukkit.block.BlockFace
import org.bukkit.block.data.Bisected
import org.bukkit.block.data.MultipleFacing
import org.bukkit.block.data.type.Stairs
import org.bukkit.generator.ChunkGenerator.ChunkData
import java.lang.Math.floorDiv
import java.lang.Math.floorMod
import kotlin.math.abs

/** A deterministic, chunk-safe anchor for an Aquila three-storey parking-garage stair. */
internal data class AquilaStairwellPlan(
    val centerX: Int,
    val centerZ: Int,
    val style: Int,
)

internal object AquilaStairwellLayout {
    const val RADIUS = 6

    fun forSubregion(sub: SubRegionLayout.Sub, seed: Long): AquilaStairwellPlan? {
        // Keep the whole 13x13 structure inside one chunk. If the geometric centre of
        // this Aquila subregion lands in a different theme, move to the nearest Aquila
        // chunk so the stair and all three platforms are still generated as one unit.
        val aquilaChunks = buildList {
            for (x in sub.x until sub.x + sub.w) for (z in sub.z until sub.z + sub.h) {
                if (RegionLayout.typeAt(seed, x, z) == RegionType.AQYILA) add(x to z)
            }
        }
        if (aquilaChunks.isEmpty()) return null
        val centerX2 = sub.x * 2 + sub.w - 1
        val centerZ2 = sub.z * 2 + sub.h - 1
        val centerChunk = aquilaChunks.minWithOrNull(
            compareBy<Pair<Int, Int>> { kotlin.math.abs(it.first * 2 - centerX2) + kotlin.math.abs(it.second * 2 - centerZ2) }
                .thenBy { mix(seed, it.first, it.second) }
        ) ?: return null

        val centerX = centerChunk.first * 16 + 8
        val centerZ = centerChunk.second * 16 + 8
        val key = mix(seed, sub.x, sub.z)
        return AquilaStairwellPlan(centerX, centerZ, floorMod(key, 4))
    }

    private fun mix(seed: Long, x: Int, z: Int): Int {
        var hash = seed xor 0x6A09E667F3BCC909L
        hash = hash * 6364136223846793005L + x
        hash = hash * 6364136223846793005L + z
        hash = hash xor (hash ushr 33)
        hash *= -49064778989728563L
        hash = hash xor (hash ushr 33)
        return (hash and 0x7FFFFFFF).toInt()
    }
}

/** Distinct floor palettes with a coarse 4x4 garage-tile rhythm (stable across chunk edges). */
internal object AquilaFloorPalette {
    fun material(seed: Long, worldX: Int, worldZ: Int, level: Int): Material {
        val tileX = floorDiv(worldX, 4)
        val tileZ = floorDiv(worldZ, 4)
        var hash = seed xor (level.toLong() * 0x9E3779B97F4A7C15UL.toLong())
        hash = hash xor (tileX * -7046029254386353131L)
        hash = hash xor (tileZ * -4658895280553007687L)
        hash = (hash xor (hash ushr 30)) * -4658895280553007687L
        hash = (hash xor (hash ushr 27)) * -7723592293110705685L
        val roll = floorMod((hash xor (hash ushr 31)).toInt(), 10)
        return when (level) {
            0 -> when (roll) {
                in 0..6 -> Material.SMOOTH_STONE
                in 7..8 -> Material.POLISHED_ANDESITE
                else -> Material.STONE_BRICKS
            }
            1 -> when (roll) {
                in 0..6 -> Material.LIGHT_GRAY_CONCRETE
                in 7..8 -> Material.WHITE_CONCRETE
                else -> Material.POLISHED_DIORITE
            }
            else -> when (roll) {
                in 0..6 -> Material.GRAY_CONCRETE
                in 7..8 -> Material.POLISHED_DEEPSLATE
                else -> Material.QUARTZ_BLOCK
            }
        }
    }
}

/**
 * Generates a broad, two-lane U-turn stair in an open atrium. Each flight has seven
 * actual risers on both sides of a level landing, and the top landing meets the next deck.
 */
internal object AquilaParkingGarage {
    const val LEVEL_COUNT = 3
    const val LEVEL_SPACING = 14
    const val TOP_ROOF_DECOR_Y = LEVEL_COUNT * LEVEL_SPACING
    const val TOP_ROOF_BEDROCK_Y = TOP_ROOF_DECOR_Y + 4
    private const val CLEAR_TOP_Y = TOP_ROOF_DECOR_Y - 1

    internal data class Step(val x: Int, val z: Int, val index: Int, val landing: Boolean)

    /** Stair blocks start one block above a floor; index 13 reaches the next deck. */
    internal fun stairBlockY(floorY: Int, index: Int): Int = floorY + index + 1

    fun applyChunk(
        data: ChunkData,
        chunkX: Int,
        chunkZ: Int,
        seed: Long,
        plan: AquilaStairwellPlan?,
    ) {
        plan ?: return
        val baseX = chunkX * 16
        val baseZ = chunkZ * 16
        val localCells = buildList {
            for (x in 0..15) for (z in 0..15) {
                val dx = baseX + x - plan.centerX
                val dz = baseZ + z - plan.centerZ
                if (abs(dx) <= AquilaStairwellLayout.RADIUS && abs(dz) <= AquilaStairwellLayout.RADIUS) {
                    add(Triple(x, z, dx to dz))
                }
            }
        }
        if (localCells.isEmpty()) return
        val flights = (0 until LEVEL_COUNT - 1).map { steps(it, plan.style) }
        val lowerStepHeights = flights.first().associate { (it.x to it.z) to stairBlockY(0, it.index) }

        // Clear old room walls, decorations, and ceilings in the atrium before rebuilding
        // its decks. The second phase below restores only valid floors, steps, and rails.
        for ((x, z) in localCells) for (y in 1..CLEAR_TOP_Y) {
            data.setBlock(x, y, z, Material.AIR)
        }

        for (level in 0 until LEVEL_COUNT) {
            val floorY = level * LEVEL_SPACING
            for ((x, z) in localCells) {
                val wx = baseX + x
                val wz = baseZ + z
                data.setBlock(x, floorY, z, AquilaFloorPalette.material(seed, wx, wz, level))
            }
        }

        // Cut a short opening over only the top three treads of each flight. The rest
        // of each landing remains a walkable platform and a fall-through shaft cannot form.
        for ((segment, steps) in flights.withIndex()) {
            val upperFloorY = (segment + 1) * LEVEL_SPACING
            for (step in steps.filter { it.index >= 11 }) {
                setIfLocal(
                    data, baseX, baseZ, plan.centerX + step.x, upperFloorY,
                    plan.centerZ + step.z, Material.AIR
                )
            }
        }

        // Corner columns make the large atrium read as a garage and support the upper decks.
        for (level in 0 until LEVEL_COUNT) {
            val floorY = level * LEVEL_SPACING
            for (dx in listOf(-AquilaStairwellLayout.RADIUS, AquilaStairwellLayout.RADIUS)) {
                for (dz in listOf(-AquilaStairwellLayout.RADIUS, AquilaStairwellLayout.RADIUS)) {
                    for (y in floorY + 1 until floorY + LEVEL_SPACING) {
                        setIfLocal(
                            data, baseX, baseZ, plan.centerX + dx, y, plan.centerZ + dz,
                            if (y == floorY + 6) Material.SEA_LANTERN else Material.QUARTZ_PILLAR,
                        )
                    }
                }
            }
        }

        for ((segment, steps) in flights.withIndex()) {
            val rotation = plan.style
            val floorY = segment * LEVEL_SPACING
            for (step in steps) {
                val worldX = plan.centerX + step.x
                val worldZ = plan.centerZ + step.z
                val x = worldX - baseX
                val z = worldZ - baseZ
                if (x !in 0..15 || z !in 0..15) continue

                val y = stairBlockY(floorY, step.index)
                val support = if (segment == 0) Material.POLISHED_ANDESITE else Material.DEEPSLATE_BRICKS
                val supportStart = when {
                    // The middle deck crosses under the upper flight's arrival platform.
                    segment == 1 && step.landing && step.index == 13 -> floorY + 4
                    // The middle deck's side exit runs under the first leg of the upper flight.
                    segment == 1 && step.index in 3..5 -> floorY + 3
                    else -> floorY - 1
                }
                // Preserve two air blocks over the lower flight wherever it crosses under this support.
                val below = if (segment == 1) lowerStepHeights[step.x to step.z] else null
                val firstSupportY = below?.let { maxOf(supportStart, it + 3) } ?: supportStart
                for (supportY in firstSupportY until y) {
                    if (data.getType(x, supportY, z) == Material.AIR) {
                        data.setBlock(x, supportY, z, support)
                    }
                }

                val material = when {
                    step.landing && segment == 0 -> Material.POLISHED_ANDESITE
                    step.landing -> Material.TUFF_BRICKS
                    segment == 0 -> Material.STONE_BRICK_STAIRS
                    else -> Material.POLISHED_DEEPSLATE_STAIRS
                }
                if (step.landing) {
                    data.setBlock(x, y, z, material)
                } else {
                    val stairs = material.createBlockData() as Stairs
                    stairs.facing = stairFacing(step.index, segment, rotation)
                    stairs.half = Bisected.Half.BOTTOM
                    stairs.shape = Stairs.Shape.STRAIGHT
                    data.setBlock(x, y, z, stairs)
                }
            }
            addFlightRails(data, baseX, baseZ, plan, floorY, rotation, segment)
        }
        addLandingRailings(data, baseX, baseZ, plan)
        addAtriumGuardrails(data, baseX, baseZ, plan)
    }

    /** Fourteen risers per flight: two seven-step runs, a level mid-landing, and a deck-height landing. */
    internal fun steps(segment: Int, style: Int): List<Step> {
        val result = mutableListOf<Step>()
        for (i in 0..6) for (z in -2..-1) result += Step(-4 + i, z, i, landing = false)
        for (x in 3..4) for (z in -2..4) result += Step(x, z, 6, landing = true)
        for (i in 0..6) for (z in 3..4) result += Step(2 - i, z, 7 + i, landing = false)
        for (z in 3..4) result += Step(-5, z, 13, landing = true)

        return result.map { step ->
            val point = transformPoint(step.x to step.z, segment, style)
            step.copy(x = point.first, z = point.second)
        }
    }

    private fun addFlightRails(
        data: ChunkData,
        baseX: Int,
        baseZ: Int,
        plan: AquilaStairwellPlan,
        floorY: Int,
        rotation: Int,
        segment: Int,
    ) {
        for (index in (0..6) + (7..13)) {
            val firstLeg = index < 7
            val x = if (firstLeg) -4 + index else 2 - (index - 7)
            val zSides = if (firstLeg) {
                listOf((-3 to BlockFace.SOUTH), (0 to BlockFace.NORTH))
            } else {
                listOf((2 to BlockFace.SOUTH), (5 to BlockFace.NORTH))
            }
            for ((z, towardStairs) in zSides) {
                val point = transformPoint(x to z, segment, rotation)
                val worldX = plan.centerX + point.first
                val worldZ = plan.centerZ + point.second
                val y = floorY + index + 1
                val localX = worldX - baseX
                val localZ = worldZ - baseZ
                if (localX !in 0..15 || localZ !in 0..15 || data.getType(localX, y, localZ) != Material.AIR) continue

                val rail = Material.IRON_BARS.createBlockData() as MultipleFacing
                val turns = rotation + if (segment == 1) 1 else 0
                val axisFaces = listOf(BlockFace.EAST, BlockFace.WEST).map { rotate(it, turns) }
                for (face in axisFaces) if (face in rail.allowedFaces) rail.setFace(face, true)
                val rotatedToward = rotate(towardStairs, turns)
                if (rotatedToward in rail.allowedFaces) rail.setFace(rotatedToward, true)
                data.setBlock(localX, y, localZ, rail)
            }
        }
    }

    private fun addLandingRailings(data: ChunkData, baseX: Int, baseZ: Int, plan: AquilaStairwellPlan) {
        for (segment in 0 until LEVEL_COUNT - 1) {
            val floorY = segment * LEVEL_SPACING
            val steps = steps(segment, plan.style)
            val landing = steps.filter { it.index == 6 && it.landing }.map { it.x to it.z }.toSet()
            // The last tread of the first run and first tread of the next run touch
            // this platform; keep both approach cells free of railing blocks.
            val approach = steps.filter { (it.index == 6 || it.index == 7) && !it.landing }
                .map { it.x to it.z }.toSet()
            val minX = landing.minOf { it.first }
            val maxX = landing.maxOf { it.first }
            val minZ = landing.minOf { it.second }
            val maxZ = landing.maxOf { it.second }

            for (x in minX - 1..maxX + 1) for (z in minZ - 1..maxZ + 1) {
                if (x to z in landing || x to z in approach) continue
                if (landing.none { abs(it.first - x) + abs(it.second - z) == 1 }) continue
                val localX = plan.centerX + x - baseX
                val localZ = plan.centerZ + z - baseZ
                if (localX !in 0..15 || localZ !in 0..15) continue

                val bars = Material.IRON_BARS.createBlockData() as MultipleFacing
                val faces = when {
                    x < minX -> listOf(BlockFace.EAST, BlockFace.NORTH, BlockFace.SOUTH)
                    x > maxX -> listOf(BlockFace.WEST, BlockFace.NORTH, BlockFace.SOUTH)
                    z < minZ -> listOf(BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST)
                    else -> listOf(BlockFace.NORTH, BlockFace.EAST, BlockFace.WEST)
                }
                for (face in faces) if (face in bars.allowedFaces) bars.setFace(face, true)
                for (y in floorY + 7..floorY + 8) {
                    if (data.getType(localX, y, localZ) == Material.AIR) {
                        data.setBlock(localX, y, localZ, bars)
                    }
                }
            }
        }
    }

    private fun addAtriumGuardrails(data: ChunkData, baseX: Int, baseZ: Int, plan: AquilaStairwellPlan) {
        val radius = AquilaStairwellLayout.RADIUS
        for (level in 0 until LEVEL_COUNT) {
            val floorY = level * LEVEL_SPACING
            for (along in -radius..radius) {
                for (y in floorY + 1..floorY + 2) {
                    val edges = listOf(
                        Triple(-radius, along, listOf(BlockFace.NORTH, BlockFace.SOUTH)),
                        Triple(radius, along, listOf(BlockFace.NORTH, BlockFace.SOUTH)),
                        Triple(along, -radius, listOf(BlockFace.EAST, BlockFace.WEST)),
                        Triple(along, radius, listOf(BlockFace.EAST, BlockFace.WEST)),
                    )
                    for ((dx, dz, faces) in edges) {
                        if (abs(dx) == radius && abs(dz) == radius) continue // corner columns
                        if (along in -1..1) continue // broad, walkable exits on all four sides
                        val x = plan.centerX + dx - baseX
                        val z = plan.centerZ + dz - baseZ
                        if (x !in 0..15 || z !in 0..15) continue
                        val bars = Material.IRON_BARS.createBlockData() as MultipleFacing
                        for (face in faces) if (face in bars.allowedFaces) bars.setFace(face, true)
                        data.setBlock(x, y, z, bars)
                    }
                }
            }
        }
    }

    private fun setIfLocal(data: ChunkData, baseX: Int, baseZ: Int, wx: Int, y: Int, wz: Int, material: Material) {
        val x = wx - baseX
        val z = wz - baseZ
        if (x in 0..15 && z in 0..15) data.setBlock(x, y, z, material)
    }

    internal fun stairFacing(index: Int, segment: Int, style: Int): BlockFace {
        val alongRun = if (index < 7) BlockFace.EAST else BlockFace.WEST
        val segmentTurn = if (segment == 1) 1 else 0
        return rotate(alongRun, style + segmentTurn)
    }

    /** Keep the upper flight perpendicular and offset so its supports do not cap the lower flight's deck openings. */
    private fun transformPoint(point: Pair<Int, Int>, segment: Int, style: Int): Pair<Int, Int> {
        val segmentPoint = if (segment == 1) {
            rotate(point, 1).let { (x, z) -> (x + 3) to z }
        } else point
        return rotate(segmentPoint, style)
    }

    private fun rotate(point: Pair<Int, Int>, turns: Int): Pair<Int, Int> {
        var x = point.first
        var z = point.second
        repeat(Math.floorMod(turns, 4)) {
            val oldX = x
            x = -z
            z = oldX
        }
        return x to z
    }

    private fun rotate(face: BlockFace, turns: Int): BlockFace {
        var direction = face
        repeat(Math.floorMod(turns, 4)) {
            direction = when (direction) {
                BlockFace.NORTH -> BlockFace.EAST
                BlockFace.EAST -> BlockFace.SOUTH
                BlockFace.SOUTH -> BlockFace.WEST
                BlockFace.WEST -> BlockFace.NORTH
                else -> direction
            }
        }
        return direction
    }
}
