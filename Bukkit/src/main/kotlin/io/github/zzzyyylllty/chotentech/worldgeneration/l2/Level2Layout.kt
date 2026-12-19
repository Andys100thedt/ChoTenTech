package io.github.zzzyyylllty.chotentech.worldgeneration.l2

import java.lang.Math.floorDiv
import java.lang.Math.floorMod
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.random.Random

internal enum class Level2Region {
    PIPE, DUST, INDUSTRIAL, CLAY;

    val theme: Level2Theme get() = when (this) {
        PIPE -> Level2Theme.HEAVY
        DUST -> Level2Theme.BRICK
        INDUSTRIAL -> Level2Theme.ELECTRIC
        CLAY -> Level2Theme.LIGHT
    }
}

internal enum class Level2Space { SOLID, CORRIDOR, DOORWAY, ROOM, HALL, SERVICE, RAILWAY, STAIRWELL, CAVE }

internal enum class Level2RoomUse { EMPTY, STORAGE, WORKSHOP, OFFICE, UTILITY }

internal data class Level2Column(
    val space: Level2Space,
    val region: Level2Region,
    val ceiling: Int,
    val roomUse: Level2RoomUse? = null,
    val cave: Level2CaveLayout.Cell? = null,
)

internal data class Level2RoomPosition(
    val x: Int, val z: Int, val width: Int, val depth: Int, val spec: Level2RoomSpec, val turns: Int,
)

/** Local coordinates run left to right and from the entrance to the equipment wall. */
internal data class Level2ServicePosition(
    val across: Int, val inward: Int, val width: Int, val depth: Int, val side: Level2Side,
)

/** All coordinates are world blocks. A chunk and its neighbours sample the same layout. */
internal class Level2Layout(private val seed: Long, private val deck: Int = 0) {
    private val rooms = HashMap<Pair<Int, Int>, Room?>()
    private val halls = HashMap<Pair<Int, Int>, Hall?>()
    private val serviceRooms = HashMap<Pair<Int, Int>, List<ServiceRoom>>()
    private val stairs = HashMap<Pair<Int, Int>, Level2Stairwell?>()
    private val verticalThemes = HashMap<Pair<Int, Int>, Level2Theme>()
    private val horizontalThemes = HashMap<Pair<Int, Int>, Level2Theme>()

    private val caves = Level2CaveLayout(this)

    fun column(x: Int, z: Int): Level2Column {
        if (x in Level2Railway.OFFSETS || z in Level2Railway.OFFSETS) {
            return Level2Column(Level2Space.RAILWAY, Level2Region.INDUSTRIAL, 7)
        }

        if (caves.contains(x, z)) {
            val cave = caves.cell(x, z)
            return if (cave == null) Level2Column(Level2Space.SOLID, Level2Region.CLAY, 6)
            else Level2Column(Level2Space.CAVE, Level2Region.CLAY, cave.roof, cave = cave)
        }
        val region = regionAt(x, z)
        val ceiling = region.theme.roof
        if (stairwellAt(x, z) != null) return Level2Column(Level2Space.STAIRWELL, region, 9)
        if (corridor(x, z)) return Level2Column(Level2Space.CORRIDOR, region, ceiling)

        val cellX = floorDiv(x - JUNCTION, GRID_SIZE)
        val cellZ = floorDiv(z - JUNCTION, GRID_SIZE)
        val localX = floorMod(x - JUNCTION, GRID_SIZE)
        val localZ = floorMod(z - JUNCTION, GRID_SIZE)
        val hall = hallAt(cellX, cellZ)
        if (hall != null) {
            if (hall.main.contains(localX, localZ)) return Level2Column(Level2Space.HALL, hall.region, hall.roof)
            if (hall.entries.any { it.contains(localX, localZ) }) {
                return Level2Column(Level2Space.DOORWAY, hall.region, hall.region.theme.roof)
            }
        }
        val room = roomAt(cellX, cellZ)
        if (room != null) {
            if (room.doorway.contains(localX, localZ)) {
                return Level2Column(Level2Space.DOORWAY, room.region, room.region.theme.roof)
            }
            if (room.main.contains(localX, localZ)) {
                return Level2Column(Level2Space.ROOM, room.region, room.region.theme.roof, room.spec.use)
            }
        }
        val service = servicesAt(cellX, cellZ).firstOrNull { it.main.contains(localX, localZ) || it.entry.contains(localX, localZ) }
            ?: return Level2Column(Level2Space.SOLID, region, ceiling)
        val space = if (service.main.contains(localX, localZ)) Level2Space.SERVICE else Level2Space.DOORWAY
        return Level2Column(space, service.region, service.region.theme.roof)
    }

    fun isCaveDomain(x: Int, z: Int): Boolean = caves.contains(x, z)

    fun corridor(x: Int, z: Int): Boolean {
        val cellX = nearestJunction(x)
        val cellZ = nearestJunction(z)
        val dx = x - anchor(cellX)
        val dz = z - anchor(cellZ)
        if (dx in 0..1 && dz in 0..1) return true
        val west = if (dx < 0) cellX - 1 else cellX
        val north = if (dz < 0) cellZ - 1 else cellZ
        return (dz in -1..2 && dx in -1..2 && regionAt(anchor(cellX), anchor(cellZ)).theme == Level2Theme.BRICK) ||
            (dz in -1..2 && anchor(cellZ) !in Level2Railway.OFFSETS && edge(west, cellZ, vertical = false) &&
                dz in edgeTheme(west, cellZ, vertical = false).lanes) ||
            (dx in -1..2 && anchor(cellX) !in Level2Railway.OFFSETS && edge(cellX, north, vertical = true) &&
                dx in edgeTheme(cellX, north, vertical = true).lanes)
    }

    fun corridorTheme(x: Int, z: Int, vertical: Boolean): Level2Theme =
        if (vertical) edgeTheme(nearestJunction(x), floorDiv(z - JUNCTION, GRID_SIZE), vertical = true)
        else edgeTheme(floorDiv(x - JUNCTION, GRID_SIZE), nearestJunction(z), vertical = false)

    private fun edgeTheme(x: Int, z: Int, vertical: Boolean): Level2Theme {
        val cache = if (vertical) verticalThemes else horizontalThemes
        return cache.getOrPut(x to z) {
            regionAt(anchor(x) + if (vertical) 0 else GRID_SIZE / 2,
                anchor(z) + if (vertical) GRID_SIZE / 2 else 0).theme
        }
    }

    // Every junction has a route decreasing its distance to the origin. Other edges make loops.
    private fun edge(x: Int, z: Int, vertical: Boolean): Boolean {
        // Both platforms get an entrance on every perpendicular grid line.
        if (if (vertical) x == 0 || z in -1..0 else z == 0 || x in -1..0) return true
        if (unit(x, z, deckSalt(if (vertical) 21 else 22)) < 0.54) return true
        return if (vertical) unit(x, if (z >= 0) z + 1 else z, deckSalt(23)) < 0.5
        else unit(if (x >= 0) x + 1 else x, z, deckSalt(23)) >= 0.5
    }

    fun stairwellAt(x: Int, z: Int): Level2Stairwell? {
        val cellX = nearestJunction(x)
        val cellZ = nearestJunction(z)
        if (!Level2Stairwell.contains(x - anchor(cellX), z - anchor(cellZ))) return null
        return stairwellAnchor(cellX, cellZ)
    }

    fun stairwellAnchor(cellX: Int, cellZ: Int): Level2Stairwell? {
        val key = cellX to cellZ
        if (key !in stairs) stairs[key] = createStairwell(cellX, cellZ)
        return stairs[key]
    }

    private fun createStairwell(cellX: Int, cellZ: Int): Level2Stairwell? {
        // At node 0 the railway occupies the junction.
        if (cellX == 0 || cellZ == 0 || unit(cellX, cellZ, 90) >= 0.17) return null
        val ax = anchor(cellX)
        val az = anchor(cellZ)
        val ring = 12
        for (dx in -ring..ring) for (dz in -ring..ring) {
            if (caves.contains(ax + dx, az + dz)) return null
        }
        return Level2Stairwell(ax, az, pick(cellX, cellZ, 91, 4))
    }

    private fun roomAt(x: Int, z: Int): Room? {
        val key = x to z
        if (key !in rooms) rooms[key] = createRoom(x, z)
        return rooms[key]
    }

    private fun createRoom(x: Int, z: Int): Room? {
        if (hallAt(x, z) != null) return null
        val random = Random(hash(x, z, deckSalt(30)))
        if (random.nextInt(100) >= 90) return null
        val region = regionAt(anchor(x) + GRID_SIZE / 2, anchor(z) + GRID_SIZE / 2)
        val spec = Level2Reference.rooms[region.theme]?.random(random) ?: return null
        val sides = roomSides(x, z)
        if (sides.isEmpty()) return null

        val exit = sides.random(random)
        val turns = (exit.ordinal - spec.side.ordinal).mod(4)
        val width = if (turns % 2 == 0) spec.width else spec.depth
        val depth = if (turns % 2 == 0) spec.depth else spec.width
        val inset = 5 // Leave backing outside the sample.
        val eastLimit = roomLimit(x, inset)
        val southLimit = roomLimit(z, inset)
        if (width + inset > eastLimit || depth + inset > southLimit) return null
        val gap = random.nextInt(0, 3)
        fun position(limit: Int, size: Int) = random.nextInt(inset, limit - size + 1)
        val left = when (exit) {
            Level2Side.WEST -> (inset + gap).coerceAtMost(eastLimit - width)
            Level2Side.EAST -> (eastLimit - gap - width).coerceAtLeast(inset)
            else -> position(eastLimit, width)
        }
        val top = when (exit) {
            Level2Side.NORTH -> (inset + gap).coerceAtMost(southLimit - depth)
            Level2Side.SOUTH -> (southLimit - gap - depth).coerceAtLeast(inset)
            else -> position(southLimit, depth)
        }
        val main = Rect(left, top, left + width, top + depth)
        val opening = spec.entry.map { along ->
            when (spec.side) {
                Level2Side.NORTH -> spec.rotate(along, 0, turns)
                Level2Side.EAST -> spec.rotate(spec.width - 1, along, turns)
                Level2Side.SOUTH -> spec.rotate(along, spec.depth - 1, turns)
                Level2Side.WEST -> spec.rotate(0, along, turns)
            }
        }
        val x1 = left + opening.minOf { it.first }
        val x2 = left + opening.maxOf { it.first } + 1
        val z1 = top + opening.minOf { it.second }
        val z2 = top + opening.maxOf { it.second } + 1
        val doorway = when (exit) {
            Level2Side.WEST -> Rect(0, z1, main.left, z2)
            Level2Side.EAST -> Rect(main.right, z1, GRID_SIZE, z2)
            Level2Side.NORTH -> Rect(x1, 0, x2, main.top)
            Level2Side.SOUTH -> Rect(x1, main.bottom, x2, GRID_SIZE)
        }
        if (intersectsVerticalSpace(x, z, main) || intersectsVerticalSpace(x, z, doorway)) return null
        return Room(main, doorway, spec, turns, region)
    }

    private fun hallAt(x: Int, z: Int): Hall? {
        val key = x to z
        if (key !in halls) halls[key] = createHall(x, z)
        return halls[key]
    }

    private fun createHall(x: Int, z: Int): Hall? {
        val random = Random(hash(x, z, deckSalt(41)))
        val region = regionAt(anchor(x) + GRID_SIZE / 2, anchor(z) + GRID_SIZE / 2)
        val brick = region.theme == Level2Theme.BRICK
        if (random.nextInt(100) >= if (brick) 78 else 37) return null
        val large = random.nextInt(100) < if (brick) 73 else 45
        val width = if (large) random.nextInt(18, 23) else random.nextInt(13, 17)
        val depth = if (large) random.nextInt(16, 21) else random.nextInt(12, 16)
        val exits = roomSides(x, z).shuffled(random)
        val inset = 5
        val xPositions = (inset..roomLimit(x, inset) - width).shuffled(random).take(4)
        val zPositions = (inset..roomLimit(z, inset) - depth).shuffled(random).take(4)
        for (left in xPositions) for (top in zPositions) {
            val main = Rect(left, top, left + width, top + depth)
            if (intersectsVerticalSpace(x, z, main)) continue
            val lanes = if (brick) 4 else 2
            val entries = exits.map { it to hallEntry(main, it, lanes, reversed(it)) }
                .filterNot { (_, entry) -> intersectsVerticalSpace(x, z, entry) }
            val (side, primary) = entries.firstOrNull() ?: continue
            val opposite = Level2Side.entries[(side.ordinal + 2).mod(4)]
            val secondary = if (opposite in exits) hallEntry(main, opposite, lanes, reversed(side))
                .takeUnless { intersectsVerticalSpace(x, z, it) } else null
            val roof = region.theme.roof + if (large) 3 else 2
            return Hall(main, listOfNotNull(primary, secondary), side, region, roof)
        }
        return null
    }

    private fun reversed(side: Level2Side) = side == Level2Side.SOUTH || side == Level2Side.WEST

    private fun hallEntry(main: Rect, side: Level2Side, lanes: Int, reverse: Boolean): Rect {
        val bias = if (reverse) 1 else 0
        val x = (main.left + main.right - lanes + bias) / 2
        val z = (main.top + main.bottom - lanes + bias) / 2
        return when (side) {
            Level2Side.NORTH -> Rect(x, 0, x + lanes, main.top)
            Level2Side.EAST -> Rect(main.right, z, GRID_SIZE, z + lanes)
            Level2Side.SOUTH -> Rect(x, main.bottom, x + lanes, GRID_SIZE)
            Level2Side.WEST -> Rect(0, z, main.left, z + lanes)
        }
    }

    private fun roomSides(x: Int, z: Int): List<Level2Side> = buildList {
        if (edge(x, z, vertical = true)) add(Level2Side.WEST)
        if (x != -1 && edge(x + 1, z, vertical = true)) add(Level2Side.EAST)
        if (edge(x, z, vertical = false)) add(Level2Side.NORTH)
        if (z != -1 && edge(x, z + 1, vertical = false)) add(Level2Side.SOUTH)
    }

    private fun roomLimit(cell: Int, inset: Int): Int =
        if (cell == -1) Level2Railway.OFFSETS.first - 1 - anchor(cell) else GRID_SIZE - inset

    private fun intersectsVerticalSpace(x: Int, z: Int, rect: Rect): Boolean {
        // Check the nearest point of the rectangle to each of the surrounding junctions.
        for (dx in 0..1) for (dz in 0..1) {
            val junctionX = dx * GRID_SIZE
            val junctionZ = dz * GRID_SIZE
            val relativeX = junctionX.coerceIn(rect.left, rect.right - 1) - junctionX
            val relativeZ = junctionZ.coerceIn(rect.top, rect.bottom - 1) - junctionZ
            if (Level2Stairwell.contains(relativeX, relativeZ) && stairwellAnchor(x + dx, z + dz) != null) return true
        }
        for (dx in rect.left until rect.right) for (dz in rect.top until rect.bottom) {
            if (caves.contains(anchor(x) + dx, anchor(z) + dz)) return true
        }
        return false
    }

    private fun servicesAt(x: Int, z: Int): List<ServiceRoom> =
        serviceRooms.getOrPut(x to z) { createServiceRooms(x, z) }

    private fun createServiceRooms(x: Int, z: Int): List<ServiceRoom> {
        val sides = roomSides(x, z)
        if (sides.isEmpty()) return emptyList()
        val random = Random(hash(x, z, deckSalt(36)))
        val region = regionAt(anchor(x) + GRID_SIZE / 2, anchor(z) + GRID_SIZE / 2)
        val occupied = mutableListOf<Rect>()
        roomAt(x, z)?.let { occupied.addAll(listOf(it.main, it.doorway)) }
        hallAt(x, z)?.let { occupied.add(it.main); occupied.addAll(it.entries) }
        val eastLimit = roomLimit(x, 4)
        val southLimit = roomLimit(z, 4)

        return buildList {
            for ((width, depth) in listOf(7 to 6, 7 to 5, 4 to 2)) {
                val bay = depth == 2
                val inset = if (bay) 3 else 5
                val offsets = (6..GRID_SIZE - 6 - width).shuffled(random)
                val sideOrder = sides.shuffled(random)
                val selected = sideOrder.firstNotNullOfOrNull { side ->
                    offsets.firstNotNullOfOrNull offset@{ along ->
                        val end = along + width
                        val entryMargin = (width - 2) / 2
                        val crossing = along + when (side) {
                            Level2Side.NORTH, Level2Side.EAST -> entryMargin
                            Level2Side.SOUTH, Level2Side.WEST -> width - 2 - entryMargin
                        }
                        val main = when (side) {
                            Level2Side.NORTH -> Rect(along, inset, end, inset + depth)
                            Level2Side.WEST -> Rect(inset, along, inset + depth, end)
                            Level2Side.SOUTH -> Rect(along, GRID_SIZE - inset - depth, end, GRID_SIZE - inset)
                            Level2Side.EAST -> Rect(GRID_SIZE - inset - depth, along, GRID_SIZE - inset, end)
                        }
                        if (main.right > (if (side == Level2Side.EAST && bay) GRID_SIZE - inset else eastLimit) ||
                            main.bottom > (if (side == Level2Side.SOUTH && bay) GRID_SIZE - inset else southLimit)
                        ) return@offset null
                        val entry = when (side) {
                            Level2Side.NORTH -> Rect(crossing, 0, crossing + 2, main.top)
                            Level2Side.WEST -> Rect(0, crossing, main.left, crossing + 2)
                            Level2Side.SOUTH -> Rect(crossing, main.bottom, crossing + 2, GRID_SIZE)
                            Level2Side.EAST -> Rect(main.right, crossing, GRID_SIZE, crossing + 2)
                        }
                        if (occupied.any { it.touches(main) || it.touches(entry) } ||
                            intersectsVerticalSpace(x, z, main) || intersectsVerticalSpace(x, z, entry)
                        ) return@offset null
                        ServiceRoom(main, entry, side, region)
                    }
                } ?: continue
                add(selected)
                occupied.addAll(listOf(selected.main, selected.entry))
            }
        }
    }

    fun servicePosition(x: Int, z: Int): Level2ServicePosition? {
        val lx = floorMod(x - JUNCTION, GRID_SIZE)
        val lz = floorMod(z - JUNCTION, GRID_SIZE)
        val service = servicesAt(floorDiv(x - JUNCTION, GRID_SIZE), floorDiv(z - JUNCTION, GRID_SIZE))
            .firstOrNull { it.main.contains(lx, lz) } ?: return null
        return interiorPosition(service.main, service.side, lx, lz)
    }

    fun hallPosition(x: Int, z: Int): Level2ServicePosition? {
        val hall = hallAt(floorDiv(x - JUNCTION, GRID_SIZE), floorDiv(z - JUNCTION, GRID_SIZE)) ?: return null
        val lx = floorMod(x - JUNCTION, GRID_SIZE)
        val lz = floorMod(z - JUNCTION, GRID_SIZE)
        return if (hall.main.contains(lx, lz)) interiorPosition(hall.main, hall.side, lx, lz) else null
    }

    private fun interiorPosition(main: Rect, side: Level2Side, lx: Int, lz: Int): Level2ServicePosition {
        val width = main.right - main.left
        val depth = main.bottom - main.top
        return when (side) {
            Level2Side.NORTH -> Level2ServicePosition(lx - main.left, lz - main.top, width, depth, side)
            Level2Side.EAST -> Level2ServicePosition(lz - main.top, main.right - 1 - lx, depth, width, side)
            Level2Side.SOUTH -> Level2ServicePosition(main.right - 1 - lx, main.bottom - 1 - lz, width, depth, side)
            Level2Side.WEST -> Level2ServicePosition(main.bottom - 1 - lz, lx - main.left, depth, width, side)
        }
    }

    /** Coordinates relative to the interior, so a whole furnishing can span chunks. */
    fun roomPosition(x: Int, z: Int): Level2RoomPosition? {
        val room = roomAt(floorDiv(x - JUNCTION, GRID_SIZE), floorDiv(z - JUNCTION, GRID_SIZE)) ?: return null
        val dx = floorMod(x - JUNCTION, GRID_SIZE) - room.main.left
        val dz = floorMod(z - JUNCTION, GRID_SIZE) - room.main.top
        if (dx !in 0 until room.main.right - room.main.left || dz !in 0 until room.main.bottom - room.main.top) return null
        return Level2RoomPosition(dx, dz, room.main.right - room.main.left, room.main.bottom - room.main.top, room.spec, room.turns)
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

    /** Sample neighbouring finishes in coherent patches, independently of the space's geometry. */
    fun surfaceTheme(x: Int, z: Int): Level2Theme {
        val dx = (14 * (noise(x, z, 7, 468) - 0.5) + 4 * (unit(x, z, 469) - 0.5)).roundToInt()
        val dz = (14 * (noise(x, z, 7, 470) - 0.5) + 4 * (unit(x, z, 471) - 0.5)).roundToInt()
        return regionAt(x + dx, z + dz).theme
    }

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

    internal fun deckSalt(salt: Int) = salt + deck * 512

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
        // Exclusive upper bounds, with touching edges also reserved for a dividing wall.
        fun touches(other: Rect): Boolean = left <= other.right && right >= other.left &&
            top <= other.bottom && bottom >= other.top
    }
    private data class Room(val main: Rect, val doorway: Rect, val spec: Level2RoomSpec, val turns: Int, val region: Level2Region)
    private data class Hall(val main: Rect, val entries: List<Rect>, val side: Level2Side, val region: Level2Region, val roof: Int)
    private data class ServiceRoom(val main: Rect, val entry: Rect, val side: Level2Side, val region: Level2Region)

    companion object {
        const val GRID_SIZE = 32
        const val JUNCTION = 8
        private const val REGION_SIZE = 96
    }
}
