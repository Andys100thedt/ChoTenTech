package io.github.zzzyyylllty.chotentech.worldgeneration.l2

import kotlin.math.abs
import org.bukkit.block.data.Rail
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class Level2LayoutTest {
    @Test
    fun `rooms and corridors do not leave sealed pockets at chunk borders`() {
        val start = -288
        val size = 577
        for (seed in listOf(42L, -7607734702912L)) {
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
            // A passage leaving the sampled map can reconnect outside it.
            for (i in 0 until size) {
                visit(i, 0)
                visit(i, size - 1)
                visit(0, i)
                visit(size - 1, i)
            }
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
            for (x in 0 until size) for (z in 0 until size) {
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
    fun `railway does not cut through rooms on the negative axes`() {
        val layout = Level2Layout(42L)
        // Any of these columns may fall inside the railway's maximum width.
        for (along in -768..767) for (offset in -12..-1) {
            assertTrue(layout.column(offset, along).space != Level2Space.ROOM) {
                "Room intrudes into the railway clearance at ($offset, $along)"
            }
            assertTrue(layout.column(along, offset).space != Level2Space.ROOM) {
                "Room intrudes into the railway clearance at ($along, $offset)"
            }
        }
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
                for ((dx, dz) in entries) {
                    assertEquals(Level2Space.CORRIDOR, layout.column(stairwell.anchorX + dx, stairwell.anchorZ + dz).space)

                    // Follow the dominant axis of the entrance until it reaches the
                    // normal grid corridor. No solid block may interrupt the approach.
                    val stepX = if (abs(dx) >= abs(dz)) {
                        when {
                            dx < 0 -> -1
                            dx > 0 -> 1
                            else -> 0
                        }
                    } else 0
                    val stepZ = if (abs(dz) > abs(dx)) {
                        when {
                            dz < 0 -> -1
                            dz > 0 -> 1
                            else -> 0
                        }
                    } else 0
                    var clearRun = 0
                    for (distance in 1..12) {
                        val space = layout.column(
                            stairwell.anchorX + dx + stepX * distance,
                            stairwell.anchorZ + dz + stepZ * distance,
                        ).space
                        if (space == Level2Space.SOLID) break
                        clearRun++
                    }
                    assertEquals(12, clearRun, "Stairwell entry at ($dx, $dz) is not connected to a corridor")
                }
            }
        }
    }

    @Test
    fun `the four corridor arms can meet outside a stairwell at a narrow junction`() {
        val layout = Level2Layout(42L)
        val anchor = layout.stairwellAt(-1144, 968) ?: error("Expected a stairwell at the junction")
        val directions = listOf(-1 to 0, 1 to 0, 0 to -1, 0 to 1)
        val extent = 16
        val arms = directions.map { (dx, dz) -> dx * extent to dz * extent }
        val corridors = buildSet {
            for (dx in -extent..extent) for (dz in -extent..extent) {
                val column = layout.column(anchor.anchorX + dx, anchor.anchorZ + dz)
                if (column.space == Level2Space.CORRIDOR) add(dx to dz)
            }
        }
        assertTrue(corridors.containsAll(arms))

        val reached = mutableSetOf(arms.first())
        val queue = ArrayDeque(reached)
        while (queue.isNotEmpty()) {
            val (x, z) = queue.removeFirst()
            for ((dx, dz) in directions) {
                val next = (x + dx) to (z + dz)
                if (next in corridors && reached.add(next)) queue.addLast(next)
            }
        }
        assertTrue(reached.containsAll(arms)) { "Corridor arms cut off by stairwell: ${arms - reached}" }
    }

    @Test
    fun `level two is generated as three vertical floors`() {
        assertEquals(3, Level2Terrain.LEVEL_COUNT)
        assertEquals(14, Level2Terrain.LEVEL_SPACING)
        assertEquals(0, 0 * Level2Terrain.LEVEL_SPACING)
        assertEquals(14, 1 * Level2Terrain.LEVEL_SPACING)
        assertEquals(28, 2 * Level2Terrain.LEVEL_SPACING)
    }

}
