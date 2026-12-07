package io.github.zzzyyylllty.chotentech.worldgeneration.l2

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs

class Level2CaveLayoutTest {
    @Test
    fun `lazy cave planning preserves geometry and random sequence across query orders`() {
        // Fingerprints recorded before moving route construction behind Domain.cells.
        val fingerprints = mapOf(
            42L to -4464058249779703690L,
            -7607734702912L to -6189962594663248528L,
            0L to -3751681806547465443L,
        )
        for ((seed, expected) in fingerprints) {
            val layout = Level2Layout(seed)
            for (x in 383 downTo -384 step 3) for (z in 383 downTo -384 step 3) {
                layout.isCaveDomain(x, z)
            }
            // Build cave cells in reverse order after all membership-only queries.
            for (x in 381 downTo -384 step 3) for (z in 381 downTo -384 step 3) layout.column(x, z)
            var fingerprint = 1L
            for (x in -384..383 step 3) for (z in -384..383 step 3) {
                fingerprint = 31 * fingerprint + layout.column(x, z).toString().hashCode()
            }
            assertEquals(expected, fingerprint, "Cave geometry or seeded random sequence changed for seed $seed")
        }
    }

    @Test
    fun `caves connect every industrial mouth with walkable relief and independent branches`() {
        for (seed in listOf(42L, -7607734702912L, 0L)) {
            val layout = Level2Layout(seed)
            val second = Level2Layout(seed)
            val domains = mutableMapOf<Pair<Int, Int>, MutableSet<Pair<Int, Int>>>()
            val heights = mutableSetOf<Int>()
            var nonGrid = 0
            var entrances = 0
            var seams = 0
            for (x in -384..383) for (z in -384..383) {
                val column = layout.column(x, z)
                val cave = column.cave ?: continue
                assertEquals(Level2Space.CAVE, column.space)
                val tile = Math.floorDiv(x, 128) to Math.floorDiv(z, 128)
                domains.getOrPut(tile) { mutableSetOf() }.add(x to z)
                heights.add(cave.rise)
                assertTrue(cave.rise in 0..6)
                assertTrue(cave.roof - (cave.rise + 1) / 2 >= 4)
                if (Math.floorMod(x, 11) == 0) assertEquals(column, second.column(x, z))
                val dx = Math.floorMod(x - Level2Layout.JUNCTION + 16, 32) - 16
                val dz = Math.floorMod(z - Level2Layout.JUNCTION + 16, 32) - 16
                if (abs(dx) > 3 && abs(dz) > 3) nonGrid++
                for ((ox, oz) in directions) {
                    val nx = x + ox
                    val nz = z + oz
                    val neighbour = layout.column(nx, nz)
                    if (neighbour.cave != null) {
                        assertTrue(abs(cave.rise - neighbour.cave.rise) <= 1, "Steep cave at ($x, $z), seed $seed")
                        if (Math.floorDiv(x, 16) != Math.floorDiv(nx, 16) || Math.floorDiv(z, 16) != Math.floorDiv(nz, 16)) seams++
                    }
                    if (!layout.isCaveDomain(nx, nz)) {
                        assertEquals(0, cave.rise)
                        if (layout.corridor(x, z) && layout.corridor(nx, nz)) {
                            entrances++
                            assertTrue(neighbour.space != Level2Space.SOLID, "Blocked mouth at ($x,$z), seed $seed")
                        }
                    }
                }
            }
            assertTrue(domains.size >= 2, "Expected several independent caves, seed $seed")
            assertTrue(nonGrid > 100, "Caves must depart from industrial grid lines")
            assertTrue(heights.size >= 3, "Expected rising and falling cave floors")
            assertTrue(entrances > 0 && seams > 0)
            for ((tile, open) in domains) {
                val visited = mutableSetOf(open.first())
                val queue = ArrayDeque(visited)
                while (queue.isNotEmpty()) {
                    val (x, z) = queue.removeFirst()
                    for ((dx, dz) in directions) {
                        val next = x + dx to z + dz
                        if (next in open && visited.add(next)) queue.addLast(next)
                    }
                }
                assertEquals(open.size, visited.size, "Disconnected cave in tile $tile, seed $seed")
                // Every baseline crossing is preserved, including multiple mouths on the same side.
                val startX = tile.first * 128
                val startZ = tile.second * 128
                for (x in startX until startX + 128) for (z in startZ until startZ + 128) {
                    if (!layout.isCaveDomain(x, z) || !layout.corridor(x, z)) continue
                    if (directions.any { (dx, dz) -> !layout.isCaveDomain(x + dx, z + dz) && layout.corridor(x + dx, z + dz) }) {
                        assertTrue(x to z in open, "Lost baseline entrance at ($x,$z), seed $seed")
                    }
                }
            }
        }
    }

    private val directions = listOf(-1 to 0, 1 to 0, 0 to -1, 0 to 1)
}
