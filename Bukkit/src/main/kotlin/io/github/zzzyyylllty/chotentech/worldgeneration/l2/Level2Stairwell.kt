package io.github.zzzyyylllty.chotentech.worldgeneration.l2

import org.bukkit.Material
import org.bukkit.generator.ChunkGenerator.ChunkData
import kotlin.math.abs

internal data class Level2Stairwell(val anchorX: Int, val anchorZ: Int, val style: Int) {
    fun place(data: ChunkData, states: Level2BlockStates, x: Int, z: Int, worldX: Int, worldZ: Int) {
        val cell = Point(worldX - anchorX, worldZ - anchorZ).rotate(-style)
        data.setRegion(x, 0, z, x + 1, TOP + 9, z + 1, Material.AIR)
        data.setBlock(x, 0, z, Material.POLISHED_ANDESITE)
        data.setBlock(x, TOP + 9, z, Material.DEEPSLATE_TILES)
        if (gallery(cell)) {
            for (deck in 0 until Level2Terrain.LEVEL_COUNT) {
                val floor = deck * Level2Terrain.LEVEL_SPACING
                val accent = cell.radiusSquared >= 53 && (cell.x + cell.z).mod(4) == 0
                data.setBlock(x, floor - 1, z, Material.DEEPSLATE_BRICKS)
                data.setBlock(x, floor, z, if (accent) Material.OCHRE_FROGLIGHT else galleryFloors[deck])
            }
        }
        for (tread in treads[cell].orEmpty()) {
            val material = if (tread.y < Level2Terrain.LEVEL_SPACING) Material.STONE_BRICKS else Material.POLISHED_DEEPSLATE
            data.setBlock(x, tread.y - 1, z, material)
            val facing = tread.facing
            if (facing == null) {
                data.setBlock(x, tread.y, z, material)
            } else {
                val stair = if (material == Material.STONE_BRICKS) "stone_brick_stairs" else "polished_deepslate_stairs"
                states.place(data, x, tread.y, z, "$stair[facing=${facing.name.lowercase()},half=bottom,shape=straight]", style)
            }
        }
        for (y in guards[cell].orEmpty()) {
            val arms = directions.entries.joinToString(",") { (side, offset) ->
                "${side.name.lowercase()}=${y in guards[cell + offset].orEmpty()}"
            }
            states.place(data, x, y, z, "iron_bars[$arms]", style)
        }
    }

    private data class Point(val x: Int, val z: Int) {
        val radiusSquared get() = x * x + z * z
        operator fun plus(other: Point) = Point(x + other.x, z + other.z)
        fun rotate(turns: Int) = when (turns.mod(4)) {
            0 -> this
            1 -> Point(-z, x)
            2 -> Point(-x, -z)
            else -> Point(z, -x)
        }
    }

    private data class Tread(val y: Int, val facing: Level2Side? = null)

    companion object {
        const val RADIUS = 9
        private const val TOP = (Level2Terrain.LEVEL_COUNT - 1) * Level2Terrain.LEVEL_SPACING
        private val galleryFloors = listOf(Material.POLISHED_ANDESITE, Material.DEEPSLATE_TILES, Material.SMOOTH_STONE)
        private val directions = mapOf(
            Level2Side.NORTH to Point(0, -1), Level2Side.EAST to Point(1, 0),
            Level2Side.SOUTH to Point(0, 1), Level2Side.WEST to Point(-1, 0),
        )
        private val northEastLanding = listOf(Point(3, -5), Point(3, -4), Point(3, -3),
            Point(4, -4), Point(4, -3), Point(5, -3))
        private val floorLanding = northEastLanding.map { it.rotate(-1) }.toSet()
        private val footprint = buildSet {
            for (x in -RADIUS..RADIUS) for (z in -RADIUS..RADIUS) if (contains(x, z)) add(Point(x, z))
        }
        private val galleryEdge = footprint.filterTo(mutableSetOf()) { point ->
            gallery(point) && neighbours(point).any { it in footprint && !gallery(it) }
        }
        private val landingOpening = galleryEdge.filterTo(mutableSetOf()) { point ->
            neighbours(point).any { it in floorLanding }
        }
        private val galleryRails = galleryEdge - landingOpening + footprint.filter { point ->
            // Bridge the diagonal sections with a right-angle turn outside the opening.
            gallery(point) && point !in galleryEdge && neighbours(point).count { it in galleryEdge } >= 2 &&
                neighbours(point).none { it in landingOpening }
        }
        private val treads = buildMap<Point, MutableList<Tread>> {
            for (deck in 0 until Level2Terrain.LEVEL_COUNT - 1) {
                var y = deck * Level2Terrain.LEVEL_SPACING
                for (side in 0..3) {
                    for (corner in floorLanding) getOrPut(corner.rotate(side), ::mutableListOf).add(Tread(y))
                    // Flat turning pads link two-wide straight runs. Their rises total fourteen.
                    val rise = if (side < 2) 4 else 3
                    val facing = Level2Side.entries[(Level2Side.EAST.ordinal + side).mod(4)]
                    for (step in 0..4) {
                        val goingUp = step < rise
                        if (goingUp) y++
                        for (lane in -5..-4) {
                            val point = Point(step - 2, lane).rotate(side)
                            getOrPut(point, ::mutableListOf).add(Tread(y, facing.takeIf { goingUp }))
                        }
                    }
                }
            }
            for (point in floorLanding) getOrPut(point, ::mutableListOf).add(Tread(TOP))
        }

        private val outerEdge = footprint.filterTo(mutableSetOf()) { point ->
            point !in treads && point.radiusSquared >= 25 &&
                neighbours(point).any { it in treads && it.radiusSquared < point.radiusSquared }
        }
        private val outerHeights = outerEdge.associateWith { point ->
            neighbours(point).filter { it.radiusSquared < point.radiusSquared }
                .flatMap { treads[it].orEmpty() }.map { it.y + 1 }.toSet()
        }
        private val baseGuards = footprint.filterNot { it in treads }.associateWith { here ->
            val next = neighbours(here)
            val (x, z) = here
            buildSet {
                if (here in galleryRails) {
                    for (deck in 0 until Level2Terrain.LEVEL_COUNT) add(deck * Level2Terrain.LEVEL_SPACING + 1)
                }
                val inner = when {
                    abs(x) == 2 && abs(z) == 2 -> treads[Point(x + x / 2, z + z / 2)].orEmpty()
                    here.radiusSquared < 16 -> next.flatMap { treads[it].orEmpty() }
                    else -> emptyList()
                }
                inner.forEach { add(it.y + 1) }
                val outer = outerHeights[here] ?: if (next.count { it in outerEdge } >= 2) {
                    next.flatMap { outerHeights[it].orEmpty() }.toSet()
                } else emptySet()
                outer.filterTo(this) { clearOfGallery(here, it) }
            }
        }
        // Join each rising guard to its neighbour at the taller post's height.
        private val guards = baseGuards.mapValues { (point, heights) ->
            buildSet {
                addAll(heights)
                for (y in heights) {
                    if (clearOfGallery(point, y + 1) && neighbours(point).any { y + 1 in baseGuards[it].orEmpty() }) add(y + 1)
                }
            }
        }

        private fun neighbours(point: Point) = directions.values.map { point + it }

        private fun clearOfGallery(point: Point, y: Int): Boolean =
            !gallery(point) || (0 until Level2Terrain.LEVEL_COUNT).none { deck ->
                val floor = deck * Level2Terrain.LEVEL_SPACING
                y in floor - 1..floor + 2
            }

        private fun gallery(point: Point): Boolean = point.radiusSquared in 36..(RADIUS * RADIUS)

        fun contains(dx: Int, dz: Int): Boolean = dx * dx + dz * dz <= RADIUS * RADIUS
    }
}
