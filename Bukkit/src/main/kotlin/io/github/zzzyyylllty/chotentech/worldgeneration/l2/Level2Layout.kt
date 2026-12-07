package io.github.zzzyyylllty.chotentech.worldgeneration.l2

import java.lang.Math.floorDiv
import java.lang.Math.floorMod
import kotlin.math.abs
import kotlin.math.floor
import kotlin.random.Random

internal enum class Level2Region(val ceiling: Int) {
    PIPE(4), DUST(4), INDUSTRIAL(6), CLAY(5),
}

internal enum class Level2Space { SOLID, CORRIDOR, DOORWAY, ROOM, RAILWAY, STAIRWELL, CAVE }

internal enum class Level2RoomUse { EMPTY, STORAGE, WORKSHOP, OFFICE, UTILITY }

internal data class Level2Column(
    val space: Level2Space,
    val region: Level2Region,
    val ceiling: Int,
    val roomUse: Level2RoomUse? = null,
    val cave: Level2CaveLayout.Cell? = null,
)

internal data class Level2Stairwell(val anchorX: Int, val anchorZ: Int, val style: Int)

/** A column in an irregular pile; variants select the components, not the footprint. */
internal data class Level2MachinePart(val height: Int, val facing: Int, val variant: Int)

/** All coordinates are world blocks. A chunk and its neighbours sample the same layout. */
internal class Level2Layout(private val seed: Long) {
    private val rooms = HashMap<Pair<Int, Int>, Room?>()
    private val stairs = HashMap<Pair<Int, Int>, Level2Stairwell?>()
    private val piles = HashMap<Triple<Int, Int, Int>, Map<Pair<Int, Int>, Level2MachinePart>>()

    private val caves = Level2CaveLayout(this)

    fun column(x: Int, z: Int): Level2Column {
        if (x in HIGHWAY_OFFSETS || z in HIGHWAY_OFFSETS) {
            return Level2Column(Level2Space.RAILWAY, Level2Region.INDUSTRIAL, 7)
        }

        if (caves.contains(x, z)) {
            val cave = caves.cell(x, z)
            return if (cave == null) Level2Column(Level2Space.SOLID, Level2Region.CLAY, 6)
            else Level2Column(Level2Space.CAVE, Level2Region.CLAY, cave.roof, cave = cave)
        }
        val region = regionAt(x, z)
        val ceiling = region.ceiling
        stairwellNear(x, z, STAIRWELL_RADIUS + 1)?.let { stairwell ->
            val distance = maxOf(abs(x - stairwell.anchorX), abs(z - stairwell.anchorZ))
            return if (distance <= STAIRWELL_RADIUS) Level2Column(Level2Space.STAIRWELL, region, 9)
            else Level2Column(Level2Space.CORRIDOR, region, ceiling)
        }
        if (corridor(x, z)) return Level2Column(Level2Space.CORRIDOR, region, ceiling)

        val cellX = floorDiv(x - JUNCTION, GRID_SIZE)
        val cellZ = floorDiv(z - JUNCTION, GRID_SIZE)
        val localX = floorMod(x - JUNCTION, GRID_SIZE)
        val localZ = floorMod(z - JUNCTION, GRID_SIZE)
        val room = roomAt(cellX, cellZ)
        return when {
            room == null -> Level2Column(Level2Space.SOLID, region, ceiling)
            room.doorway.contains(localX, localZ) -> Level2Column(Level2Space.DOORWAY, region, 4)
            room.main.contains(localX, localZ) -> Level2Column(Level2Space.ROOM, region, ceiling + 1, room.use)
            else -> Level2Column(Level2Space.SOLID, region, ceiling)
        }
    }

    fun isCaveDomain(x: Int, z: Int): Boolean = caves.contains(x, z)

    fun corridor(x: Int, z: Int): Boolean {
        val cellX = nearestJunction(x)
        val cellZ = nearestJunction(z)
        val dx = x - anchor(cellX)
        val dz = z - anchor(cellZ)
        if (abs(dx) <= 1 && abs(dz) <= 1) return true
        val west = if (dx < 0) cellX - 1 else cellX
        val north = if (dz < 0) cellZ - 1 else cellZ
        return (abs(dz) <= MAX_CORRIDOR_RADIUS && edge(west, cellZ, vertical = false) &&
            inCorridor(dz, west, cellZ, vertical = false)) ||
            (abs(dx) <= MAX_CORRIDOR_RADIUS && edge(cellX, north, vertical = true) &&
                inCorridor(dx, cellX, north, vertical = true))
    }

    private fun inCorridor(offset: Int, x: Int, z: Int, vertical: Boolean): Boolean {
        return when (pick(x, z, if (vertical) 10 else 11, 3)) {
            0 -> offset in -1..1
            1 -> offset in -1..2
            else -> offset in -2..2
        }
    }

    // Every junction has a route decreasing its distance to the origin. Other edges make loops.
    private fun edge(x: Int, z: Int, vertical: Boolean): Boolean {
        // Force crossings into the central highway from both sides in every grid row/column.
        if (if (vertical) x == 0 || z == -1 else z == 0 || x == -1) return true
        if (unit(x, z, if (vertical) 21 else 22) < 0.24) return true
        return if (vertical) unit(x, if (z >= 0) z + 1 else z, 23) < 0.5
        else unit(if (x >= 0) x + 1 else x, z, 23) >= 0.5
    }

    fun stairwellAt(x: Int, z: Int): Level2Stairwell? = stairwellNear(x, z, STAIRWELL_RADIUS)

    fun stairwellEntryAt(x: Int, z: Int): Level2Stairwell? {
        val stairwell = stairwellNear(x, z, STAIRWELL_RADIUS + 1) ?: return null
        val offset = (x - stairwell.anchorX) to (z - stairwell.anchorZ)
        return stairwell.takeIf { STAIRWELL_ENTRIES.any { entry -> rotate(entry, it.style) == offset } }
    }

    private fun stairwellNear(x: Int, z: Int, radius: Int): Level2Stairwell? {
        val cellX = nearestJunction(x)
        val cellZ = nearestJunction(z)
        if (abs(x - anchor(cellX)) > radius || abs(z - anchor(cellZ)) > radius) return null
        return stairwellAnchor(cellX, cellZ)
    }

    fun stairwellAnchor(cellX: Int, cellZ: Int): Level2Stairwell? {
        val key = cellX to cellZ
        if (key !in stairs) stairs[key] = createStairwell(cellX, cellZ)
        return stairs[key]
    }

    private fun createStairwell(cellX: Int, cellZ: Int): Level2Stairwell? {
        // At node 0 the outer ring would touch the highway, including an offset entrance.
        if (cellX == 0 || cellZ == 0 || unit(cellX, cellZ, 90) >= 0.17) return null
        val validStyles = (0..2).filter { style ->
            STAIRWELL_ENTRIES.all { entry ->
                val (dx, dz) = rotate(entry, style)
                when {
                    dx == -STAIRWELL_RADIUS - 1 -> edge(cellX - 1, cellZ, vertical = false)
                    dx == STAIRWELL_RADIUS + 1 -> edge(cellX, cellZ, vertical = false)
                    dz < 0 -> edge(cellX, cellZ - 1, vertical = true)
                    else -> edge(cellX, cellZ, vertical = true)
                }
            }
        }
        if (validStyles.isEmpty()) return null
        val ax = anchor(cellX)
        val az = anchor(cellZ)
        val ring = 12
        for (dx in -ring..ring) for (dz in -ring..ring) {
            if (caves.contains(ax + dx, az + dz)) return null
        }
        return Level2Stairwell(ax, az, validStyles[pick(cellX, cellZ, 91, validStyles.size)])
    }

    private fun rotate(point: Pair<Int, Int>, turns: Int): Pair<Int, Int> = when (turns) {
        0 -> point
        1 -> -point.second to point.first
        else -> -point.first to -point.second
    }

    private fun roomAt(x: Int, z: Int): Room? {
        val key = x to z
        if (key !in rooms) rooms[key] = createRoom(x, z)
        return rooms[key]
    }

    private fun createRoom(x: Int, z: Int): Room? {
        val random = Random(hash(x, z, 30))
        if (random.nextInt(100) >= 68) return null
        val sides = buildList {
            if (edge(x, z, vertical = true)) add(Side.WEST)
            if (x != -1 && edge(x + 1, z, vertical = true)) add(Side.EAST)
            if (edge(x, z, vertical = false)) add(Side.NORTH)
            if (z != -1 && edge(x, z + 1, vertical = false)) add(Side.SOUTH)
        }
        if (sides.isEmpty()) return null

        val exit = sides.random(random)
        val width = random.nextInt(MIN_ROOM_SIZE, MAX_ROOM_SIZE + 1)
        val depth = random.nextInt(MIN_ROOM_SIZE, MAX_ROOM_SIZE + 1)
        val westLimit = MAX_CORRIDOR_RADIUS + 2
        val northLimit = westLimit
        val eastLimit = if (x == -1) HIGHWAY_OFFSETS.first - 1 - anchor(x) else GRID_SIZE - MAX_CORRIDOR_RADIUS - 1
        val southLimit = if (z == -1) HIGHWAY_OFFSETS.first - 1 - anchor(z) else GRID_SIZE - MAX_CORRIDOR_RADIUS - 1
        val gap = random.nextInt(0, 3)
        // At least six blocks from each junction along the access corridor, clear of the stair ring.
        val left = when (exit) {
            Side.WEST -> (westLimit + gap).coerceAtMost(eastLimit - width)
            Side.EAST -> eastLimit - gap - width
            else -> random.nextInt(6, minOf(eastLimit, GRID_SIZE - 6) - width + 1)
        }
        val top = when (exit) {
            Side.NORTH -> (northLimit + gap).coerceAtMost(southLimit - depth)
            Side.SOUTH -> southLimit - gap - depth
            else -> random.nextInt(6, minOf(southLimit, GRID_SIZE - 6) - depth + 1)
        }
        val main = Rect(left, top, left + width, top + depth)
        val midX = left + width / 2
        val midZ = top + depth / 2
        val doorway = when (exit) {
            Side.WEST -> Rect(0, midZ - 1, main.left, midZ + 2)
            Side.EAST -> Rect(main.right, midZ - 1, GRID_SIZE, midZ + 2)
            Side.NORTH -> Rect(midX - 1, 0, midX + 2, main.top)
            Side.SOUTH -> Rect(midX - 1, main.bottom, midX + 2, GRID_SIZE)
        }
        // Keep the whole room and its only doorway outside cave domains.
        for (rect in listOf(main, doorway)) {
            for (dx in rect.left until rect.right) for (dz in rect.top until rect.bottom) {
                if (caves.contains(anchor(x) + dx, anchor(z) + dz)) return null
            }
        }
        val use = when (pick(x, z, 31, 100)) {
            in 0..20 -> Level2RoomUse.EMPTY
            in 21..40 -> Level2RoomUse.STORAGE
            in 41..73 -> Level2RoomUse.WORKSHOP
            in 74..86 -> Level2RoomUse.OFFICE
            else -> Level2RoomUse.UTILITY
        }
        return Room(main, doorway, use)
    }

    /** Keeps two clear blocks around the furniture area, including every room entrance. */
    fun furnishingAt(x: Int, z: Int): Boolean = roomAt(floorDiv(x - JUNCTION, GRID_SIZE), floorDiv(z - JUNCTION, GRID_SIZE))
        ?.main?.inset(2)?.contains(floorMod(x - JUNCTION, GRID_SIZE), floorMod(z - JUNCTION, GRID_SIZE)) == true

    fun machineAt(x: Int, z: Int, level: Int): Level2MachinePart? {
        val cellX = floorDiv(x - JUNCTION, GRID_SIZE)
        val cellZ = floorDiv(z - JUNCTION, GRID_SIZE)
        val room = roomAt(cellX, cellZ) ?: return null
        if (room.use != Level2RoomUse.WORKSHOP && room.use != Level2RoomUse.UTILITY) return null
        val parts = piles.getOrPut(Triple(cellX, cellZ, level)) { machinePile(room, cellX, cellZ, level) }
        return parts[floorMod(x - JUNCTION, GRID_SIZE) to floorMod(z - JUNCTION, GRID_SIZE)]
    }

    private fun machinePile(room: Room, cellX: Int, cellZ: Int, level: Int): Map<Pair<Int, Int>, Level2MachinePart> {
        val random = Random(hash(cellX, cellZ, 100 + level))
        if (room.use == Level2RoomUse.UTILITY && random.nextBoolean()) return emptyMap()
        val interior = room.main.inset(2)
        // The entire pile grows within a randomly located 3×3 patch inside the clear ring.
        val left = random.nextInt(interior.left, interior.right - 2)
        val top = random.nextInt(interior.top, interior.bottom - 2)
        val parts = mutableMapOf<Pair<Int, Int>, Level2MachinePart>()
        val around = listOf(-1 to 0, 1 to 0, 0 to -1, 0 to 1)
        var candidates = listOf(left + 1 to top + 1)
        repeat(random.nextInt(3, 7)) {
            val position = candidates.random(random)
            val height = if (parts.isEmpty()) 3 else random.nextInt(1, 4)
            parts[position] = Level2MachinePart(height, random.nextInt(4), random.nextInt(6))
            candidates = parts.keys.flatMap { (px, pz) ->
                around.map { (dx, dz) -> px + dx to pz + dz }
            }.distinct().filter { (px, pz) -> px in left..left + 2 && pz in top..top + 2 && (px to pz) !in parts }
        }
        return parts
    }

    /** A warped region boundary, never a per-column random blend of two palettes. */
    fun regionAt(x: Int, z: Int): Level2Region {
        val warpedX = x + 18.0 * (noise(x, z, 31, 1) - 0.5)
        val warpedZ = z + 18.0 * (noise(x, z, 31, 2) - 0.5)
        val regionX = floor(warpedX / REGION_SIZE).toInt()
        val regionZ = floor(warpedZ / REGION_SIZE).toInt()
        var nearest = Double.POSITIVE_INFINITY
        var region = Level2Region.PIPE
        for (rx in regionX - 1..regionX + 1) for (rz in regionZ - 1..regionZ + 1) {
            val dx = warpedX - REGION_SIZE * (rx + 0.25 + 0.5 * unit(rx, rz, 3))
            val dz = warpedZ - REGION_SIZE * (rz + 0.25 + 0.5 * unit(rx, rz, 4))
            val distance = dx * dx + dz * dz
            if (distance < nearest) {
                nearest = distance
                region = Level2Region.entries[((rx xor rz xor seed.toInt()) and 1) * 2 + pick(rx, rz, 5, 2)]
            }
        }
        return region
    }

    fun wallPatch(x: Int, z: Int, level: Int, materialCount: Int): Int =
        pick(floorDiv(x + 3, WALL_PATCH_SIZE), floorDiv(z + 5, WALL_PATCH_SIZE), 42 + level, materialCount)

    fun noise(x: Int, z: Int, span: Int, salt: Int): Double {
        val gx = floorDiv(x, span)
        val gz = floorDiv(z, span)
        val dx = smooth(floorMod(x, span).toDouble() / span)
        val dz = smooth(floorMod(z, span).toDouble() / span)
        return mix(
            mix(unit(gx, gz, salt), unit(gx + 1, gz, salt), dx),
            mix(unit(gx, gz + 1, salt), unit(gx + 1, gz + 1, salt), dx),
            dz,
        )
    }

    fun pick(x: Int, z: Int, salt: Int, bound: Int): Int = ((hash(x, z, salt) ushr 1) % bound).toInt()

    private fun unit(x: Int, z: Int, salt: Int): Double = (hash(x, z, salt) ushr 11) / 9007199254740992.0

    private fun hash(x: Int, z: Int, salt: Int): Long {
        var value = seed xor (x * -7046029254386353131L) xor (z * -4658895280553007687L) xor
            (salt * -7723592293110705685L)
        value = (value xor (value ushr 30)) * -4658895280553007687L
        value = (value xor (value ushr 27)) * -7723592293110705685L
        return value xor (value ushr 31)
    }

    private fun smooth(value: Double): Double = value * value * (3.0 - 2.0 * value)
    private fun mix(a: Double, b: Double, weight: Double): Double = a + (b - a) * weight
    private fun nearestJunction(coordinate: Int): Int = floorDiv(coordinate - JUNCTION + GRID_SIZE / 2, GRID_SIZE)
    private fun anchor(index: Int): Int = index * GRID_SIZE + JUNCTION

    private data class Rect(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        fun contains(x: Int, z: Int): Boolean = x in left until right && z in top until bottom
        fun inset(blocks: Int): Rect = Rect(left + blocks, top + blocks, right - blocks, bottom - blocks)
    }
    private enum class Side { WEST, EAST, NORTH, SOUTH }
    private data class Room(val main: Rect, val doorway: Rect, val use: Level2RoomUse)

    companion object {
        const val GRID_SIZE = 32
        const val JUNCTION = 8
        val HIGHWAY_OFFSETS = -5..4
        const val MIN_ROOM_SIZE = 7
        const val MAX_ROOM_SIZE = 12
        const val STAIRWELL_RADIUS = 3
        private const val MAX_CORRIDOR_RADIUS = 2
        private const val REGION_SIZE = 96
        private const val WALL_PATCH_SIZE = 7
        private val STAIRWELL_ENTRIES = listOf(-4 to 0, 4 to -2, -1 to 4)
    }
}
