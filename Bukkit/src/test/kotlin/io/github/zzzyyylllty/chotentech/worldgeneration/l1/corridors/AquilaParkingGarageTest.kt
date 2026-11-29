package io.github.zzzyyylllty.chotentech.worldgeneration.l1.corridors

import io.github.zzzyyylllty.chotentech.worldgeneration.l1.RegionLayout
import io.github.zzzyyylllty.chotentech.worldgeneration.l1.RegionType
import io.github.zzzyyylllty.chotentech.worldgeneration.l1.SubRegionLayout
import org.bukkit.Material
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.lang.Math.floorDiv
import java.util.ArrayDeque

class AquilaParkingGarageTest {
    @Test
    fun `three floors and both U flights have complete safe landings`() {
        assertEquals(3, AquilaParkingGarage.LEVEL_COUNT)
        assertEquals(14, AquilaParkingGarage.LEVEL_SPACING)
        assertEquals(listOf(0, 14, 28), (0 until AquilaParkingGarage.LEVEL_COUNT).map {
            it * AquilaParkingGarage.LEVEL_SPACING
        })
        assertEquals(46, AquilaParkingGarage.TOP_ROOF_BEDROCK_Y)

        for (style in 0..3) for (segment in 0..1) {
            val steps = AquilaParkingGarage.steps(segment, style)
            assertTrue(steps.all { kotlin.math.abs(it.x) <= AquilaStairwellLayout.RADIUS && kotlin.math.abs(it.z) <= AquilaStairwellLayout.RADIUS })
            assertEquals(14, steps.map { it.index }.toSet().size)
            assertEquals((0..13).toSet(), steps.map { it.index }.toSet())
            assertEquals((0..13).toSet(), steps.filter { !it.landing }.map { it.index }.toSet())
            assertEquals(28, steps.count { !it.landing }, "Each riser is two lanes wide")
            for (step in steps.groupBy { it.index }.values) {
                assertEquals(step.size, step.map { it.x to it.z }.toSet().size)
                if (step.first().index !in setOf(6, 13)) assertEquals(2, step.size)
            }
            assertEquals(14, steps.count { it.index == 6 && it.landing })
            assertEquals(2, steps.count { it.index == 13 && it.landing })
            val middleLanding = steps.filter { it.index == 6 && it.landing }
            for (approach in steps.filter { (it.index == 6 || it.index == 7) && !it.landing }) {
                assertTrue(middleLanding.any { landing ->
                    kotlin.math.abs(landing.x - approach.x) + kotlin.math.abs(landing.z - approach.z) == 1
                }, "Flight $segment style $style has a blocked middle-landing approach")
            }
            val topLanding = steps.filter { it.index == 13 && it.landing }
            for (lastTread in steps.filter { it.index == 13 && !it.landing }) {
                assertTrue(topLanding.any { landing ->
                    kotlin.math.abs(landing.x - lastTread.x) + kotlin.math.abs(landing.z - lastTread.z) == 1
                }, "Flight $segment style $style does not meet its top deck")
            }
            for (index in 0 until 13) {
                val current = steps.filter { it.index == index }
                val next = steps.filter { it.index == index + 1 }
                assertTrue(current.any { from -> next.any { to ->
                    kotlin.math.abs(from.x - to.x) + kotlin.math.abs(from.z - to.z) == 1
                } }, "Flight $segment style $style has a disconnected step at index $index")
            }
        }
        for (style in 0..3) {
            val lowerFlight = AquilaParkingGarage.steps(0, style)
            val upperFlight = AquilaParkingGarage.steps(1, style)
            val firstLanding = lowerFlight.filter { it.index == 13 && it.landing }.map { it.x to it.z }.toSet()
            val upperStart = upperFlight.filter { it.index == 0 && !it.landing }.map { it.x to it.z }.toSet()
            val lowerDeckOpenings = lowerFlight.filter { it.index == 11 || it.index == 12 }
                .map { it.x to it.z }.toSet()
            assertTrue(
                upperFlight.none { (it.x to it.z) in lowerDeckOpenings },
                "The upper flight overlaps the lower flight's headroom opening for style $style",
            )

            // The middle deck is solid between the two separated flight bays; ensure
            // the landing can reach the upper start without stepping over the shaft opening.
            val queue = ArrayDeque<Pair<Int, Int>>()
            val visited = mutableSetOf<Pair<Int, Int>>()
            for (cell in firstLanding) {
                queue.addLast(cell)
                visited += cell
            }
            val directions = listOf(1 to 0, -1 to 0, 0 to 1, 0 to -1)
            var connected = false
            while (queue.isNotEmpty() && !connected) {
                val (x, z) = queue.removeFirst()
                if (directions.any { (dx, dz) -> (x + dx to z + dz) in upperStart }) {
                    connected = true
                    break
                }
                for ((dx, dz) in directions) {
                    val next = x + dx to z + dz
                    if (next.first !in -5..5 || next.second !in -5..5) continue
                    if (next in lowerDeckOpenings || !visited.add(next)) continue
                    queue.addLast(next)
                }
            }
            assertTrue(connected, "The middle deck has no safe route between flights for style $style")
        }
    }

    @Test
    fun `subregion anchors are deterministic and stay wholly inside an Aquila chunk`() {
        var found = false
        for (seed in listOf(42L, -7607734702912L)) {
            for (x in -20..20 step 2) for (z in -20..20 step 2) {
                val sub = SubRegionLayout.Sub(x, z, 2, 2)
                val first = AquilaStairwellLayout.forSubregion(sub, seed) ?: continue
                val second = AquilaStairwellLayout.forSubregion(sub, seed)
                assertEquals(first, second)
                val chunkX = floorDiv(first.centerX, 16)
                val chunkZ = floorDiv(first.centerZ, 16)
                assertEquals(8, Math.floorMod(first.centerX, 16))
                assertEquals(8, Math.floorMod(first.centerZ, 16))
                assertEquals(RegionType.AQYILA, RegionLayout.typeAt(seed, chunkX, chunkZ))
                assertTrue(Math.floorMod(first.centerX - AquilaStairwellLayout.RADIUS, 16) >= 0)
                assertTrue(Math.floorMod(first.centerX + AquilaStairwellLayout.RADIUS, 16) <= 15)
                found = true
                break
            }
            if (found) break
        }
        assertTrue(found, "Expected at least one Aquila stairwell anchor in the sample")
    }

    @Test
    fun `all three floors use non-overlapping Aquila palettes`() {
        for (worldX in -32..32 step 4) for (worldZ in -32..32 step 4) {
            val palette = (0..2).map { AquilaFloorPalette.material(42L, worldX, worldZ, it) }
            assertEquals(3, palette.toSet().size, "Floor palette collision at ($worldX, $worldZ)")
        }
    }

    @Test
    fun `stair risers start above each floor and reach the next deck`() {
        for (segment in 0..1) {
            val floorY = segment * AquilaParkingGarage.LEVEL_SPACING
            assertEquals(floorY + 1, AquilaParkingGarage.stairBlockY(floorY, 0))
            assertEquals(
                floorY + AquilaParkingGarage.LEVEL_SPACING,
                AquilaParkingGarage.stairBlockY(floorY, 13),
            )
        }
        assertEquals(15, AquilaParkingGarage.stairBlockY(14, 0))
        assertEquals(28, AquilaParkingGarage.stairBlockY(14, 13))
        assertEquals(7, AquilaParkingGarage.stairBlockY(0, 6), "The middle landing shares the final first-run tread's elevation")
        assertEquals(8, AquilaParkingGarage.stairBlockY(0, 7), "The second run begins one block above the landing")
        assertEquals(14, AquilaParkingGarage.stairBlockY(0, 13), "The final tread reaches the next deck")
        assertEquals(org.bukkit.block.BlockFace.EAST, AquilaParkingGarage.stairFacing(6, 0, 0))
        assertEquals(org.bukkit.block.BlockFace.WEST, AquilaParkingGarage.stairFacing(7, 0, 0))
        assertEquals(org.bukkit.block.BlockFace.SOUTH, AquilaParkingGarage.stairFacing(0, 1, 0))
        assertEquals(org.bukkit.block.BlockFace.NORTH, AquilaParkingGarage.stairFacing(7, 1, 0))
    }

}
