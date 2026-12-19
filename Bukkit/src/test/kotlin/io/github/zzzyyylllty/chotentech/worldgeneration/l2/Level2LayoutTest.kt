package io.github.zzzyyylllty.chotentech.worldgeneration.l2

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class Level2LayoutTest {
    @Test
    fun `rooms and corridors do not leave sealed pockets at chunk borders`() {
        val start = -8 * Level2Layout.GRID_SIZE + Level2Layout.JUNCTION - 4
        val size = 16 * Level2Layout.GRID_SIZE + 9
        for (seed in listOf(42L, -7607734702912L, 0L)) for (deck in 0 until Level2Terrain.LEVEL_COUNT) {
            val layout = Level2Layout(seed, deck)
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
    fun `the railway reserves a twenty block cross section in both directions`() {
        val layout = Level2Layout(42L)
        for (along in -288..288) {
            if (along in -10..9) continue // At the central intersection the other arm is also open.
            for (offset in -13..13) {
                val highway = offset in -10..9
                assertEquals(highway, layout.column(offset, along).space == Level2Space.RAILWAY)
                assertEquals(highway, layout.column(along, offset).space == Level2Space.RAILWAY)
            }
        }
    }

    @Test
    fun `brick corridors have four walking lanes and other themes have two`() {
        val layout = Level2Layout(42L)
        val widths = mutableSetOf<Int>()
        val grid = Level2Layout.GRID_SIZE
        for (cellX in -8..8) for (cellZ in -8..8) {
            val x = cellX * grid + Level2Layout.JUNCTION
            val z = cellZ * grid + Level2Layout.JUNCTION
            for (vertical in listOf(false, true)) {
                val clearance = Level2Stairwell.RADIUS + 1
                val widthsAlong = (clearance..grid - clearance).mapNotNull { along ->
                    val longitudinal = if (vertical) z + along else x + along
                    if (longitudinal in Level2Railway.OFFSETS) return@mapNotNull null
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
                    assertEquals(layout.corridorTheme(x, z, vertical).lanes.count(), width)
                    widths += width
                }
            }
        }
        assertEquals(setOf(2, 4), widths)
    }

    @Test
    fun `room coordinates and materials are consistent across chunks`() {
        val layout = Level2Layout(42L)
        val grid = Level2Layout.GRID_SIZE
        val styles = mutableSetOf<Level2Theme>()
        var roomsCrossingChunks = 0
        for (cellX in -8..8) for (cellZ in -8..8) {
            val x = cellX * grid + Level2Layout.JUNCTION
            val z = cellZ * grid + Level2Layout.JUNCTION
            val footprint = mutableSetOf<Pair<Int, Int>>()
            val regions = mutableSetOf<Level2Region>()
            val chunks = mutableSetOf<Pair<Int, Int>>()
            for (wx in x until x + grid) for (wz in z until z + grid) {
                val column = layout.column(wx, wz)
                if (column.space != Level2Space.ROOM) continue
                val position = requireNotNull(layout.roomPosition(wx, wz))
                assertEquals(if (position.turns % 2 == 0) position.spec.width else position.spec.depth, position.width)
                assertEquals(if (position.turns % 2 == 0) position.spec.depth else position.spec.width, position.depth)
                assertTrue(footprint.add(position.x to position.z))
                assertEquals(column.region.theme.roof, column.ceiling)
                chunks += Math.floorDiv(wx, 16) to Math.floorDiv(wz, 16)
                regions += column.region
            }
            if (footprint.isEmpty()) continue
            styles += regions.single().theme
            if (chunks.size > 1) roomsCrossingChunks++
            assertEquals((footprint.maxOf { it.first } + 1) * (footprint.maxOf { it.second } + 1), footprint.size)
        }
        assertEquals(setOf(Level2Theme.HEAVY, Level2Theme.LIGHT, Level2Theme.BRICK), styles)
        assertTrue(roomsCrossingChunks > 0)
    }

    @Test
    fun `the simulated track pairs turn through every quadrant`() {
        val layout = Level2Layout(42L)
        for (along in listOf(-29_999_985, -97, -96, -17, -16, -4, 4, 15, 16, 96, 97, 29_999_984)) {
            if (along in Level2Railway.OFFSETS) continue
            for (offset in listOf(-5, -3, 2, 4)) {
                assertEquals(Level2Space.RAILWAY, layout.column(offset, along).space)
                assertEquals(Level2Space.RAILWAY, layout.column(along, offset).space)
                assertTrue(Level2Railway.track(offset, along))
                assertTrue(Level2Railway.track(along, offset))
            }
        }
        val endpoints = listOf(-5 to 4, -3 to 2)
        for ((negative, positive) in endpoints) {
            for (x in listOf(negative, positive)) for (z in listOf(negative, positive)) {
                assertTrue(Level2Railway.track(x, z))
                assertTrue(Level2Railway.track(x, z + if (z < 0) -1 else 1))
                assertTrue(Level2Railway.track(x + if (x < 0) -1 else 1, z))
            }
        }
    }

    @Test
    fun `stairwells keep one circular footprint through every deck while the layouts vary`() {
        for (seed in listOf(42L, -7607734702912L)) {
            val layouts = Array(Level2Terrain.LEVEL_COUNT) { Level2Layout(seed, it) }
            var anchors = 0
            val differences = IntArray(layouts.size - 1)
            for (cellX in -6..6) for (cellZ in -6..6) {
                val first = layouts[0].stairwellAnchor(cellX, cellZ)
                assertTrue(layouts.all { it.stairwellAnchor(cellX, cellZ) == first })
                if (first != null) {
                    anchors++
                    val radius = Level2Stairwell.RADIUS
                    for (dx in -radius..radius) for (dz in -radius..radius) {
                        assertTrue(layouts.all {
                            (it.column(first.anchorX + dx, first.anchorZ + dz).space == Level2Space.STAIRWELL) ==
                                Level2Stairwell.contains(dx, dz)
                        })
                    }
                }
                val x = cellX * Level2Layout.GRID_SIZE + Level2Layout.JUNCTION
                val z = cellZ * Level2Layout.GRID_SIZE + Level2Layout.JUNCTION
                for (dx in 0 until Level2Layout.GRID_SIZE step 2) for (dz in 0 until Level2Layout.GRID_SIZE step 2) {
                    for (deck in 1 until layouts.size) {
                        val spaces = listOf(layouts[deck - 1].column(x + dx, z + dz).space, layouts[deck].column(x + dx, z + dz).space)
                        if (spaces[0] != spaces[1] && spaces.any { it == Level2Space.CORRIDOR || it == Level2Space.ROOM }) {
                            differences[deck - 1]++
                        }
                    }
                }
            }
            assertTrue(anchors > 3)
            assertTrue(differences.all { it > 500 }, "Decks repeat the same layout")
        }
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
