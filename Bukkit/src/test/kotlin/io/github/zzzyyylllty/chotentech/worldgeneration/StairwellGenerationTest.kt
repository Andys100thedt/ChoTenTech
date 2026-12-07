package io.github.zzzyyylllty.chotentech.worldgeneration

import io.github.zzzyyylllty.chotentech.worldgeneration.l1.corridors.AquilaParkingGarage
import io.github.zzzyyylllty.chotentech.worldgeneration.l1.corridors.AquilaStairwellPlan
import io.github.zzzyyylllty.chotentech.worldgeneration.l2.Level2Layout
import io.github.zzzyyylllty.chotentech.worldgeneration.l2.Level2Space
import io.github.zzzyyylllty.chotentech.worldgeneration.l2.Level2Terrain
import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.Server
import org.bukkit.block.BlockFace
import org.bukkit.block.data.BlockData
import org.bukkit.block.data.Directional
import org.bukkit.block.data.Lightable
import org.bukkit.block.data.MultipleFacing
import org.bukkit.block.data.Orientable
import org.bukkit.block.data.Rail
import org.bukkit.block.data.type.Lantern
import org.bukkit.block.data.type.Wall
import org.bukkit.block.data.type.Speleothem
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

    @Test
    fun `Level 2 landing corner guards close diagonal falls in every rotation`() = withBlockData {
        val layout = Level2Layout(42)
        val anchors = buildList {
            for (x in -12..12) for (z in -12..12) layout.stairwellAnchor(x, z)?.let(::add)
        }.distinctBy { it.style }
        assertEquals(setOf(0, 1, 2), anchors.map { it.style }.toSet())
        for (anchor in anchors) {
            val chunk = RecordingChunk()
            Level2Terrain(Math.floorDiv(anchor.anchorX, 16), Math.floorDiv(anchor.anchorZ, 16), 42)
                .generate(chunk.data)
            fun at(dx: Int, y: Int, dz: Int): Cell {
                var rx = dx
                var rz = dz
                repeat(anchor.style) { val oldX = rx; rx = -rz; rz = oldX }
                return Cell(anchor.anchorX.mod(16) + rx, y, anchor.anchorZ.mod(16) + rz)
            }
            val landing = at(-1, 28, 2)
            assertEquals(Material.MUD_BRICKS, chunk.type(landing))
            val corner = at(-2, 29, 1)
            assertEquals(Material.IRON_BARS, chunk.type(corner), "Open diagonal drop in style ${anchor.style}")
            // A center post alone still leaves a gap: arms must join both side guards.
            for ((dx, dz) in listOf(1 to 0, 0 to 1)) {
                val side = at(-2 + dx, 29, 1 + dz)
                val face = directions.single { it.modX == side.x - corner.x && it.modZ == side.z - corner.z }
                assertTrue(chunk.bars(corner)!!.hasFace(face), "Missing corner arm in style ${anchor.style}")
                assertTrue(chunk.bars(side)!!.hasFace(face.oppositeFace), "Missing reciprocal arm in style ${anchor.style}")
            }
            // The lower landing must remain usable beneath the new corner guard.
            assertTrue(chunk.walkable(at(-2, 23, 1)))
        }
    }

    @Test
    fun `Level 2 tracks sit below the road surface and keep their shape at chunk boundaries`() = withBlockData {
        val chunks = mutableMapOf<Pair<Int, Int>, RecordingChunk>()
        fun chunkAt(x: Int, z: Int): RecordingChunk {
            val key = Math.floorDiv(x, 16) to Math.floorDiv(z, 16)
            return chunks.getOrPut(key) { RecordingChunk().also { Level2Terrain(key.first, key.second, 42).generate(it.data) } }
        }
        fun local(x: Int, y: Int, z: Int) = Cell(x.mod(16), y, z.mod(16))
        for (along in listOf(-17, -16, -3, 3, 15, 16)) for (offset in listOf(-3, 3)) {
            for ((x, z) in listOf(offset to along, along to offset)) {
                val chunk = chunkAt(x, z)
                for (floor in listOf(0, 14, 28)) {
                    val rail = local(x, floor, z)
                    assertEquals(Material.RAIL, chunk.type(rail))
                    assertEquals(Level2Terrain.trackShape(x, z), chunk.railShape(rail))
                    assertTrue(chunk.type(rail.copy(y = floor - 1)) in setOf(
                        Material.COBBLED_DEEPSLATE, Material.SPRUCE_PLANKS, Material.DARK_OAK_PLANKS,
                    ))
                    assertEquals(Material.AIR, chunk.type(rail.copy(y = floor + 1)))
                    val (roadX, roadZ) = if (x == offset) 0 to z else x to 0
                    assertTrue(chunkAt(roadX, roadZ).walkable(local(roadX, floor, roadZ)))
                }
                assertEquals(Material.BEDROCK, chunk.type(local(x, WORLD_FLOOR_BEDROCK_Y, z)))
            }
        }
    }

    @Test
    fun `Level 2 walls and machine piles match the world layout without blocking passages`() = withBlockData {
        val layout = Level2Layout(42)
        // x = -17/-16 and z = -17/-16 are inside wall-patch cells, not on their boundaries.
        val chunks = mutableMapOf<Pair<Int, Int>, RecordingChunk>()
        for (cx in -2..2) for (cz in -2..2) {
            chunks[cx to cz] = RecordingChunk().also { Level2Terrain(cx, cz, 42).generate(it.data) }
        }
        fun type(x: Int, y: Int, z: Int): Material = chunks.getValue(Math.floorDiv(x, 16) to Math.floorDiv(z, 16))
            .type(Cell(x.mod(16), y, z.mod(16)))
        var wallSeamPairs = 0
        var machineColumns = 0
        for (x in -32..47) for (z in -32..47) {
            val column = layout.column(x, z)
            for (level in 0 until Level2Terrain.LEVEL_COUNT) {
                val y = level * Level2Terrain.LEVEL_SPACING
                when (column.space) {
                    Level2Space.SOLID -> {
                        val wall = type(x, y + 2, z)
                        for (dy in 3..6) assertEquals(wall, type(x, y + dy, z))
                        val neighbour = when {
                            x == -17 -> (x + 1) to z
                            z == -17 -> x to (z + 1)
                            else -> null
                        }
                        if (neighbour != null) {
                            val (nx, nz) = neighbour
                            val other = layout.column(nx, nz)
                            if (other.space == Level2Space.SOLID && other.region == column.region) {
                                assertEquals(wall, type(nx, y + 2, nz))
                                wallSeamPairs++
                            }
                        }
                    }
                    Level2Space.CORRIDOR, Level2Space.DOORWAY -> {
                        assertEquals(Material.AIR, type(x, y + 1, z), "Blocked passage at ($x, $y, $z)")
                        assertEquals(Material.AIR, type(x, y + 2, z), "Blocked passage at ($x, $y, $z)")
                    }
                    Level2Space.ROOM -> {
                        val part = layout.machineAt(x, z, level)
                        if (part != null) {
                            machineColumns++
                            for (dy in 1..part.height) assertTrue(type(x, y + dy, z) != Material.AIR)
                        } else if (!layout.furnishingAt(x, z)) {
                            assertEquals(Material.AIR, type(x, y + 1, z))
                            assertEquals(Material.AIR, type(x, y + 2, z))
                        }
                    }
                    else -> Unit
                }
            }
        }
        assertTrue(wallSeamPairs > 0)
        assertTrue(machineColumns > 0)
    }

    @Test
    fun `cave blocks preserve half block ramps supports and three floor clearance`() = withBlockData {
        val layout = Level2Layout(42)
        val cave = (-256..255).asSequence().flatMap { x ->
            (-256..255).asSequence().map { z -> x to z }
        }.first { (x, z) -> layout.column(x, z).cave != null }
        val tileX = Math.floorDiv(cave.first, 128) * 128
        val tileZ = Math.floorDiv(cave.second, 128) * 128
        val chunks = mutableMapOf<Pair<Int, Int>, RecordingChunk>()
        fun at(x: Int, z: Int): RecordingChunk {
            val key = Math.floorDiv(x, 16) to Math.floorDiv(z, 16)
            return chunks.getOrPut(key) { RecordingChunk().also { Level2Terrain(key.first, key.second, 42).generate(it.data) } }
        }
        var slabs = 0
        var columns = 0
        for (x in tileX until tileX + 128) for (z in tileZ until tileZ + 128) {
            val c = layout.column(x, z).cave ?: continue
            val chunk = at(x, z)
            columns++
            for (level in 0..2) {
                val base = level * 14
                val top = base + (c.rise + 1) / 2
                for (y in base..top) assertTrue(chunk.type(Cell(x.mod(16), y, z.mod(16))) != Material.AIR)
                val surface = chunk.type(Cell(x.mod(16), top, z.mod(16)))
                if (c.rise % 2 != 0) { assertEquals(Material.STONE_SLAB, surface); slabs++ }
                else assertTrue(surface in setOf(Material.STONE, Material.PACKED_MUD))
                for (dy in 1..3) assertEquals(Material.AIR, chunk.type(Cell(x.mod(16), top + dy, z.mod(16))))
                assertTrue(chunk.type(Cell(x.mod(16), base + c.roof, z.mod(16))) != Material.AIR)
            }
            assertEquals(Material.BEDROCK, chunk.type(Cell(x.mod(16), WORLD_FLOOR_BEDROCK_Y, z.mod(16))))
        }
        assertTrue(columns > 100 && slabs > 0)
    }

    @Test
    fun `Wall pipes connect reciprocally across chunks and material piles leave room paths clear`() = withBlockData {
        val layout = Level2Layout(42)
        val chunks = mutableMapOf<Pair<Int, Int>, RecordingChunk>()
        fun at(x: Int, z: Int): RecordingChunk {
            val key = Math.floorDiv(x, 16) to Math.floorDiv(z, 16)
            return chunks.getOrPut(key) { RecordingChunk().also { Level2Terrain(key.first, key.second, 42).generate(it.data) } }
        }
        val seamAxes = mutableSetOf<BlockFace>()
        val pipeLevels = mutableSetOf<Int>()
        val materials = mutableSetOf<Material>()
        var industrialPipes = 0
        // Scan actual blocks on every floor: corridor and highway roofs have different heights.
        for (x in -48..47) for (z in -48..47) {
            val chunk = at(x, z)
            for (level in 0..2) for (dy in 1..11) {
                val y = level * 14 + dy
                val wall = chunk.wall(Cell(x.mod(16), y, z.mod(16))) ?: continue
                pipeLevels.add(level)
                materials.add(wall.material)
                if (layout.column(x, z).space != Level2Space.RAILWAY) industrialPipes++
                assertTrue(dy >= 3, "Pipe blocks walking headroom at ($x,$y,$z)")
                for (face in directions) {
                    val nx = x + face.modX
                    val nz = z + face.modZ
                    val other = at(nx, nz).wall(Cell(nx.mod(16), y, nz.mod(16)))
                    assertEquals(other != null, wall.getHeight(face) != Wall.Height.NONE,
                        "Pipe connection mismatch at ($x,$y,$z) toward $face")
                    if (other != null) {
                        assertTrue(other.getHeight(face.oppositeFace) != Wall.Height.NONE)
                        if (Math.floorDiv(x, 16) != Math.floorDiv(nx, 16) || Math.floorDiv(z, 16) != Math.floorDiv(nz, 16)) {
                            seamAxes.add(face)
                        }
                    }
                }
            }
        }
        assertEquals(directions.toSet(), seamAxes)
        assertEquals(setOf(0, 1, 2), pipeLevels)
        assertTrue(industrialPipes > 0)
        assertEquals(wallMaterials, materials, "Every pipe material should appear in the sampled world")
        val pileMaterials = mutableSetOf<Material>()
        for (x in -80..79) for (z in -80..79) {
            val c = layout.column(x, z)
            if (c.space != Level2Space.ROOM) continue
            for (level in 0..2) {
                val chunk = at(x, z)
                val base = level * 14
                if (!layout.furnishingAt(x, z)) {
                    assertEquals(Material.AIR, chunk.type(Cell(x.mod(16), base + 1, z.mod(16))))
                    assertEquals(Material.AIR, chunk.type(Cell(x.mod(16), base + 2, z.mod(16))))
                }
                for (dy in 1..3) {
                    val material = chunk.type(Cell(x.mod(16), base + dy, z.mod(16)))
                    if (material in setOf(Material.SPRUCE_SLAB, Material.COBBLED_DEEPSLATE_SLAB)) pileMaterials.add(material)
                }
            }
        }
        assertEquals(setOf(Material.SPRUCE_SLAB, Material.COBBLED_DEEPSLATE_SLAB), pileMaterials)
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

        fun bars(cell: Cell): MultipleFacing? = blocks[cell] as? MultipleFacing

        fun wall(cell: Cell): Wall? = blocks[cell] as? Wall

        fun railShape(cell: Cell): Rail.Shape? = (blocks[cell] as? Rail)?.shape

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
        // Record the block-data properties used by the generators without starting Paper.
        val server = Bukkit::class.java.getDeclaredField("server").apply { isAccessible = true }
        val previous = server.get(null)
        server.set(null, proxy(Server::class.java) { method, args ->
            check(method == "createBlockData")
            val material = args.single() as Material
            val type = when (material) {
                in stairMaterials -> Stairs::class.java
                Material.RAIL -> Rail::class.java
                Material.LANTERN -> Lantern::class.java
                Material.POINTED_DRIPSTONE -> Speleothem::class.java
                Material.WAXED_WEATHERED_COPPER_BULB -> Lightable::class.java
                Material.END_ROD, Material.BLAST_FURNACE -> Directional::class.java
                Material.POLISHED_BASALT, Material.WAXED_WEATHERED_COPPER_CHAIN -> Orientable::class.java
                in wallMaterials -> Wall::class.java
                else -> MultipleFacing::class.java
            }
            var facing = BlockFace.NORTH
            var shape = Rail.Shape.NORTH_SOUTH
            var up = true
            val heights = mutableMapOf<BlockFace, Wall.Height>()
            val faces = mutableSetOf<BlockFace>()
            proxy(type) { name, values ->
                when (name) {
                    "getMaterial" -> material
                    "getAllowedFaces" -> directions.toSet()
                    "getFacing" -> facing
                    "getShape" -> shape
                    "setFacing" -> {
                        facing = values.single() as BlockFace
                        null
                    }
                    "setShape" -> {
                        (values.single() as? Rail.Shape)?.let { shape = it }
                        null
                    }
                    "setFace" -> {
                        val face = values[0] as BlockFace
                        if (values[1] as Boolean) faces.add(face) else faces.remove(face)
                        null
                    }
                    "hasFace" -> values.single() in faces
                    "getFaces" -> faces.toSet()
                    "setHalf", "setHanging", "setVerticalDirection", "setLit", "setAxis" -> null
                    "setUp" -> { up = values.single() as Boolean; null }
                    "isUp" -> up
                    "setHeight" -> { heights[values[0] as BlockFace] = values[1] as Wall.Height; null }
                    "getHeight" -> heights[values.single() as BlockFace] ?: Wall.Height.NONE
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
        private val wallMaterials = setOf(
            Material.COBBLESTONE_WALL, Material.MOSSY_COBBLESTONE_WALL,
            Material.DEEPSLATE_BRICK_WALL, Material.MUD_BRICK_WALL,
            Material.NETHER_BRICK_WALL, Material.RED_NETHER_BRICK_WALL,
            Material.PRISMARINE_WALL, Material.POLISHED_BLACKSTONE_BRICK_WALL,
            Material.TUFF_BRICK_WALL,
        )

        private fun <T> proxy(type: Class<T>, handle: (String, Array<out Any>) -> Any?): T =
            type.cast(Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, args ->
                handle(method.name, args ?: emptyArray())
            })
    }
}
