package io.github.zzzyyylllty.chotentech.worldgeneration

import io.github.zzzyyylllty.chotentech.worldgeneration.l1.corridors.AquilaParkingGarage
import io.github.zzzyyylllty.chotentech.worldgeneration.l1.corridors.AquilaStairwellPlan
import io.github.zzzyyylllty.chotentech.worldgeneration.l2.Level2Layout
import io.github.zzzyyylllty.chotentech.worldgeneration.l2.Level2Terrain
import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.Server
import org.bukkit.block.BlockFace
import org.bukkit.block.data.BlockData
import org.bukkit.block.data.MultipleFacing
import org.bukkit.block.data.type.Stairs
import org.bukkit.generator.ChunkGenerator.ChunkData
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.lang.reflect.Proxy
import kotlin.math.abs

class StairwellGenerationTest {
    @Test
    fun `Aquila stairs connect all three decks in both directions in all four rotations`() = withBlockData {
        for (style in 0..3) {
            val chunk = RecordingChunk()
            AquilaParkingGarage.applyChunk(chunk.data, 0, 0, 42, AquilaStairwellPlan(8, 8, style))
            val spacing = AquilaParkingGarage.LEVEL_SPACING
            val exits = (0 until AquilaParkingGarage.LEVEL_COUNT).flatMap { level ->
                val y = level * spacing
                listOf(Cell(8, y, 2), Cell(8, y, 14), Cell(2, y, 8), Cell(14, y, 8))
            }
            val steps = (0 until AquilaParkingGarage.LEVEL_COUNT - 1).flatMap { segment ->
                AquilaParkingGarage.steps(segment, style).map { step ->
                    Cell(step.x + 8, AquilaParkingGarage.stairBlockY(segment * spacing, step.index), step.z + 8)
                }
            }
            val walkable = buildSet {
                for (x in 2..14) for (z in 2..14) for (y in 0..exits.last().y) {
                    val cell = Cell(x, y, z)
                    if (chunk.walkable(cell)) add(cell)
                }
            }
            assertTrue(walkable.containsAll(exits), "Blocked deck exit in Aquila rotation $style")
            assertTrue(walkable.containsAll(steps)) { "Blocked steps in Aquila rotation $style: ${steps - walkable}" }
            for (exit in exits) {
                val reached = reachable(exit, walkable, chunk)
                assertTrue(reached.containsAll(exits)) { "Exits unreachable from $exit in rotation $style: ${exits - reached}" }
                assertTrue(reached.containsAll(steps)) { "Steps unreachable from $exit in rotation $style: ${steps - reached}" }
            }
        }
    }

    @Test
    fun `Level 2 stairs link all three corridor exits without jumps or blocked treads`() = withBlockData {
        val layout = Level2Layout(42)
        val anchors = buildList {
            for (x in -12..12) for (z in -12..12) layout.stairwellAnchor(x, z)?.let(::add)
        }.distinctBy { it.style }
        assertEquals(setOf(0, 1, 2), anchors.map { it.style }.toSet())
        for (anchor in anchors) {
            val chunk = RecordingChunk()
            val baseX = Math.floorMod(anchor.anchorX, 16)
            val baseZ = Math.floorMod(anchor.anchorZ, 16)
            for (y in listOf(0, 14, 28)) {
                chunk.data.setRegion(0, y, 0, 16, y + 1, 16, Material.STONE)
            }
            Level2Terrain(Math.floorDiv(anchor.anchorX, 16), Math.floorDiv(anchor.anchorZ, 16), 42)
                .applyStairwells(chunk.data)

            fun at(dx: Int, y: Int, dz: Int): Cell {
                var x = dx
                var z = dz
                repeat(anchor.style) {
                    val oldX = x
                    x = -z
                    z = oldX
                }
                return Cell(baseX + x, y, baseZ + z)
            }

            val corridor = listOf(at(-4, 0, 0), at(4, 14, -2), at(-1, 28, 4))
            val doors = listOf(at(-3, 0, 0), at(3, 14, -2), at(-1, 28, 3))
            val interior = buildList {
                for (x in -2..2) for (z in -2..2) for (y in 0..28) add(at(x, y, z))
            }
            val treads = interior.filter { chunk.type(it) in stairMaterials }
            assertEquals(28, treads.size)
            assertTrue(treads.all(chunk::walkable), "Rail or support in a tread's headroom for rotation ${anchor.style}")
            assertTrue((doors + corridor).all(chunk::walkable), "Blocked doorway for rotation ${anchor.style}")
            val walkable = interior.filterTo(mutableSetOf(), chunk::walkable) + doors + corridor
            for (start in corridor) {
                val reached = reachable(start, walkable, chunk)
                assertTrue(reached.containsAll(corridor), "Disconnected Level 2 corridors for rotation ${anchor.style}")
                assertTrue(reached.containsAll(treads), "Unreachable Level 2 treads for rotation ${anchor.style}")
            }
            assertEquals(Material.IRON_BARS, chunk.type(at(-2, 29, 2)))
            assertEquals(Material.IRON_BARS, chunk.type(at(-1, 29, 1)))
        }
    }

    private fun reachable(start: Cell, walkable: Set<Cell>, chunk: RecordingChunk): Set<Cell> {
        val reached = mutableSetOf(start)
        val queue = ArrayDeque(listOf(start))
        while (queue.isNotEmpty()) {
            val cell = queue.removeFirst()
            for (face in directions) {
                val from = chunk.edgeHeight(cell, face) ?: continue
                for (y in cell.y - 1..cell.y + 1) {
                    val next = cell.move(face).copy(y = y)
                    if (next !in walkable) continue
                    val to = chunk.edgeHeight(next, face.oppositeFace) ?: continue
                    if (abs(from - to) <= 1 && reached.add(next)) queue.addLast(next)
                }
            }
        }
        return reached
    }

    private data class Cell(val x: Int, val y: Int, val z: Int) {
        fun move(face: BlockFace) = Cell(x + face.modX, y, z + face.modZ)
    }

    private class RecordingChunk {
        private val blocks = mutableMapOf<Cell, Any>()
        val data = proxy(ChunkData::class.java) { method, args ->
            when (method) {
                "setBlock" -> {
                    blocks[Cell(args[0] as Int, args[1] as Int, args[2] as Int)] = args[3]
                    null
                }
                "setRegion" -> {
                    for (x in args[0] as Int until args[3] as Int) {
                        for (y in args[1] as Int until args[4] as Int) {
                            for (z in args[2] as Int until args[5] as Int) blocks[Cell(x, y, z)] = args[6]
                        }
                    }
                    null
                }
                "getType" -> type(Cell(args[0] as Int, args[1] as Int, args[2] as Int))
                else -> error("Unsupported ChunkData method: $method")
            }
        }

        fun type(cell: Cell): Material = when (val block = blocks[cell]) {
            is BlockData -> block.material
            is Material -> block
            else -> Material.AIR
        }

        fun walkable(cell: Cell): Boolean =
            type(cell) !in setOf(Material.AIR, Material.IRON_BARS) &&
                (1..2).all { type(cell.copy(y = cell.y + it)) == Material.AIR }

        // Half-block units at each straight, bottom stair's low/high edge.
        fun edgeHeight(cell: Cell, face: BlockFace): Int? = when (val stair = blocks[cell] as? Stairs) {
            null -> 2 * cell.y + 2
            else -> when (face) {
                stair.facing -> 2 * cell.y + 2
                stair.facing.oppositeFace -> 2 * cell.y + 1
                else -> null
            }
        }
    }

    private fun withBlockData(test: () -> Unit) {
        // Only block-data creation needs a server for these two generation passes.
        val server = Bukkit::class.java.getDeclaredField("server").apply { isAccessible = true }
        val previous = server.get(null)
        server.set(null, proxy(Server::class.java) { method, args ->
            check(method == "createBlockData")
            val material = args.single() as Material
            val type = if (material in stairMaterials) Stairs::class.java else MultipleFacing::class.java
            var facing = BlockFace.NORTH
            proxy(type) { name, values ->
                when (name) {
                    "getMaterial" -> material
                    "getAllowedFaces" -> directions.toSet()
                    "getFacing" -> facing
                    "setFacing" -> {
                        facing = values.single() as BlockFace
                        null
                    }
                    "setFace", "setHalf", "setShape" -> null
                    else -> error("Unsupported block data method: $name")
                }
            }
        })
        try {
            test()
        } finally {
            server.set(null, previous)
        }
    }

    companion object {
        private val directions = listOf(BlockFace.NORTH, BlockFace.EAST, BlockFace.SOUTH, BlockFace.WEST)
        private val stairMaterials = setOf(
            Material.STONE_BRICK_STAIRS, Material.POLISHED_DEEPSLATE_STAIRS, Material.MUD_BRICK_STAIRS,
        )

        private fun <T> proxy(type: Class<T>, handle: (String, Array<out Any>) -> Any?): T =
            type.cast(Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, args ->
                handle(method.name, args ?: emptyArray())
            })
    }
}
