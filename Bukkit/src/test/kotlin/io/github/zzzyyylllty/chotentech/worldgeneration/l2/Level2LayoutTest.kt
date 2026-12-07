package io.github.zzzyyylllty.chotentech.worldgeneration.l2

import kotlin.math.abs
import kotlin.math.sign
import org.bukkit.block.data.Rail
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class Level2LayoutTest {
    @Test
    fun `rooms and corridors do not leave sealed pockets at chunk borders`() {
        val start = -8 * Level2Layout.GRID_SIZE + Level2Layout.JUNCTION - 4
        val size = 16 * Level2Layout.GRID_SIZE + 9
        for (seed in listOf(42L, -7607734702912L, 0L)) {
            val layout = Level2Layout(seed)
            val spaces = Array(size) { x -> Array(size) { z -> layout.column(start + x, start + z).space } }
            val reached = Array(size) { BooleanArray(size) }
            val queue = ArrayDeque<Int>()
            fun visit(x: Int, z: Int) {
                if (x !in 0 until size || z !in 0 until size || reached[x][z] || spaces[x][z] == Level2Space.SOLID) return
                reached[x][z] = true
                queue.addLast(x * size + z)
            }
            visit(-start, -start)
            while (queue.isNotEmpty()) {
                val index = queue.removeFirst()
                val x = index / size
                val z = index % size
                visit(x - 1, z)
                visit(x + 1, z)
                visit(x, z - 1)
                visit(x, z + 1)
            }
            var rooms = 0
            var doorways = 0
            // Ignore slivers of rooms in cells beyond the outermost sampled junctions.
            for (x in 4 until size - 4) for (z in 4 until size - 4) {
                val space = spaces[x][z]
                if (space == Level2Space.ROOM) rooms++
                if (space == Level2Space.DOORWAY) doorways++
                if (space != Level2Space.SOLID) {
                    assertTrue(reached[x][z]) { "Sealed $space at (${start + x}, ${start + z}) with seed $seed" }
                }
            }
            assertTrue(rooms > 0 && doorways > 0)
        }
    }

    @Test
    fun `room uses appear throughout the infinite grid`() {
        val layout = Level2Layout(42L)
        val uses = mutableSetOf<Level2RoomUse>()
        for (x in -640..640 step 7) for (z in -640..640 step 7) {
            layout.column(x, z).roomUse?.let { uses += it }
            if (uses.containsAll(Level2RoomUse.entries)) return
        }
        assertTrue(uses.containsAll(Level2RoomUse.entries)) { "Missing room types: ${Level2RoomUse.entries - uses}" }
    }

    @Test
    fun `the central highway has a ten block cross section in both directions`() {
        val layout = Level2Layout(42L)
        for (along in -288..288) {
            if (along in -5..4) continue // At the central intersection the other arm is also open.
            for (offset in -8..8) {
                val highway = offset in -5..4
                assertEquals(highway, layout.column(offset, along).space == Level2Space.RAILWAY)
                assertEquals(highway, layout.column(along, offset).space == Level2Space.RAILWAY)
            }
        }
    }

    @Test
    fun `corridor segments are three to five blocks wide away from junctions`() {
        val layout = Level2Layout(42L)
        val widths = mutableSetOf<Int>()
        val grid = Level2Layout.GRID_SIZE
        for (cellX in -8..8) for (cellZ in -8..8) {
            val x = cellX * grid + Level2Layout.JUNCTION
            val z = cellZ * grid + Level2Layout.JUNCTION
            for (vertical in listOf(false, true)) {
                val widthsAlong = (6..grid - 6).mapNotNull { along ->
                    val longitudinal = if (vertical) z + along else x + along
                    if (longitudinal in -5..4) return@mapNotNull null
                    // Cave domains replace the industrial segment with an organic network.
                    if ((-3..3).any { offset ->
                        if (vertical) layout.isCaveDomain(x + offset, z + along)
                        else layout.isCaveDomain(x + along, z + offset)
                    }) return@mapNotNull null
                    (-3..3).count { offset ->
                        val column = if (vertical) layout.column(x + offset, z + along)
                        else layout.column(x + along, z + offset)
                        column.space == Level2Space.CORRIDOR
                    }
                }.toSet()
                if (widthsAlong.isEmpty()) continue
                assertEquals(1, widthsAlong.size)
                val width = widthsAlong.single()
                if (width != 0) {
                    assertTrue(width in 3..5)
                    widths += width
                }
            }
        }
        assertEquals(setOf(3, 4, 5), widths)
    }

    @Test
    fun `compact rooms hold reproducible irregular machine piles away from doorways`() {
        val layout = Level2Layout(42L)
        val secondLayout = Level2Layout(42L)
        val grid = Level2Layout.GRID_SIZE
        var piles = 0
        var splitAcrossChunks = false
        val footprints = mutableSetOf<Set<Pair<Int, Int>>>()
        for (cellX in -8..8) for (cellZ in -8..8) {
            val x = cellX * grid + Level2Layout.JUNCTION
            val z = cellZ * grid + Level2Layout.JUNCTION
            val room = buildSet {
                for (dx in 0 until grid) for (dz in 0 until grid) {
                    if (layout.column(x + dx, z + dz).space == Level2Space.ROOM) add(x + dx to z + dz)
                }
            }
            if (room.isEmpty()) continue
            val width = room.map { it.first }.toSet().size
            val depth = room.map { it.second }.toSet().size
            assertTrue(width in 7..12 && depth in 7..12)
            assertEquals(width * depth, room.size)
            for (floor in 0..2) {
                val parts = room.mapNotNull { (wx, wz) ->
                    val part = layout.machineAt(wx, wz, floor)
                    assertEquals(part, secondLayout.machineAt(wx, wz, floor))
                    if (part == null) null else {
                        assertTrue(part.height in 1..3)
                        assertTrue((-2..2).all { dx -> (-2..2).all { dz -> (wx + dx to wz + dz) in room } })
                        wx to wz
                    }
                }.toSet()
                if (parts.isEmpty()) continue
                piles++
                assertTrue(parts.size in 3..6)
                assertEquals(parts, reachable(parts.first(), parts))
                val left = parts.minOf { it.first }
                val top = parts.minOf { it.second }
                footprints += parts.map { (wx, wz) -> wx - left to wz - top }.toSet()
                splitAcrossChunks = splitAcrossChunks ||
                    parts.map { (wx, wz) -> Math.floorDiv(wx, 16) to Math.floorDiv(wz, 16) }.toSet().size > 1
            }
        }
        assertTrue(piles > 20)
        assertTrue(footprints.size > 5)
        assertTrue(splitAcrossChunks)
    }

    @Test
    fun `tracks continue across the negative and positive axes`() {
        val layout = Level2Layout(42L)
        for (along in listOf(-29_999_985, -97, -96, -17, -16, -4, 4, 15, 16, 96, 97, 29_999_984)) {
            for (offset in listOf(-3, 3)) {
                assertEquals(Level2Space.RAILWAY, layout.column(offset, along).space)
                assertEquals(Level2Space.RAILWAY, layout.column(along, offset).space)
                assertEquals(Rail.Shape.NORTH_SOUTH, Level2Terrain.trackShape(offset, along))
                assertEquals(Rail.Shape.EAST_WEST, Level2Terrain.trackShape(along, offset))
            }
        }
        assertEquals(Rail.Shape.NORTH_WEST, Level2Terrain.trackShape(-3, -3))
        assertEquals(Rail.Shape.NORTH_EAST, Level2Terrain.trackShape(3, -3))
        assertEquals(Rail.Shape.SOUTH_WEST, Level2Terrain.trackShape(-3, 3))
        assertEquals(Rail.Shape.SOUTH_EAST, Level2Terrain.trackShape(3, 3))
    }

    @Test
    fun `stairwells have connected entries and deterministic footprints`() {
        for (seed in listOf(42L, -7607734702912L)) {
            val layout = Level2Layout(seed)
            val stairwells = buildList {
                for (cellX in -12..12) for (cellZ in -12..12) {
                    layout.stairwellAnchor(cellX, cellZ)?.let { add(it) }
                }
            }
            assertTrue(stairwells.size >= 8, "Expected several stairwells for seed $seed")
            for (stairwell in stairwells.take(12)) {
                assertEquals(stairwell, layout.stairwellAt(stairwell.anchorX, stairwell.anchorZ))
                assertTrue(layout.column(stairwell.anchorX, stairwell.anchorZ).space == Level2Space.STAIRWELL)
                assertTrue(layout.column(stairwell.anchorX, stairwell.anchorZ).space != Level2Space.RAILWAY)
                for (dx in -Level2Layout.STAIRWELL_RADIUS..Level2Layout.STAIRWELL_RADIUS) {
                    for (dz in -Level2Layout.STAIRWELL_RADIUS..Level2Layout.STAIRWELL_RADIUS) {
                        assertEquals(
                            Level2Space.STAIRWELL,
                            layout.column(stairwell.anchorX + dx, stairwell.anchorZ + dz).space,
                            "Stairwell footprint changed at (${stairwell.anchorX + dx}, ${stairwell.anchorZ + dz})",
                        )
                    }
                }
                val entries = buildList {
                    for (dx in -4..4) for (dz in -4..4) {
                        if (layout.stairwellEntryAt(stairwell.anchorX + dx, stairwell.anchorZ + dz) != null) {
                            add(dx to dz)
                        }
                    }
                }
                assertEquals(3, entries.size)
                val corridors = localCorridors(layout, stairwell, extent = 12)
                for ((dx, dz) in entries) {
                    assertTrue(dx to dz in corridors)
                    // The offset doors turn onto the bypass before joining the arm's centre line.
                    val arm = if (abs(dx) == 4) 12 * dx.sign to 0 else 0 to 12 * dz.sign
                    assertTrue(arm in reachable(dx to dz, corridors)) {
                        "Stairwell entry at ($dx, $dz) is not connected to its corridor"
                    }
                }
            }
        }
    }

    @Test
    fun `the four corridor arms can meet outside a stairwell at a narrow junction`() {
        val layout = Level2Layout(42L)
        val extent = 12
        val arms = directions.map { (dx, dz) -> dx * extent to dz * extent }
        val anchor = (-12..12).asSequence().flatMap { x ->
            (-12..12).asSequence().mapNotNull { z -> layout.stairwellAnchor(x, z) }
        }.first { stairwell ->
            arms.all { (dx, dz) -> layout.column(stairwell.anchorX + dx, stairwell.anchorZ + dz).space == Level2Space.CORRIDOR }
        }
        val reached = reachable(arms.first(), localCorridors(layout, anchor, extent))
        assertTrue(reached.containsAll(arms)) { "Corridor arms cut off by stairwell: ${arms - reached}" }
    }

    private fun localCorridors(layout: Level2Layout, stairwell: Level2Stairwell, extent: Int): Set<Pair<Int, Int>> = buildSet {
        for (dx in -extent..extent) for (dz in -extent..extent) {
            if (layout.column(stairwell.anchorX + dx, stairwell.anchorZ + dz).space == Level2Space.CORRIDOR) add(dx to dz)
        }
    }

    private fun reachable(start: Pair<Int, Int>, open: Set<Pair<Int, Int>>): Set<Pair<Int, Int>> {
        if (start !in open) return emptySet()
        val reached = mutableSetOf(start)
        val queue = ArrayDeque(reached)
        while (queue.isNotEmpty()) {
            val (x, z) = queue.removeFirst()
            for ((dx, dz) in directions) {
                val next = (x + dx) to (z + dz)
                if (next in open && reached.add(next)) queue.addLast(next)
            }
        }
        return reached
    }

    private val directions = listOf(-1 to 0, 1 to 0, 0 to -1, 0 to 1)

    @Test
    fun `level two is generated as three vertical floors`() {
        assertEquals(3, Level2Terrain.LEVEL_COUNT)
        assertEquals(14, Level2Terrain.LEVEL_SPACING)
        assertEquals(0, 0 * Level2Terrain.LEVEL_SPACING)
        assertEquals(14, 1 * Level2Terrain.LEVEL_SPACING)
        assertEquals(28, 2 * Level2Terrain.LEVEL_SPACING)
    }

}
