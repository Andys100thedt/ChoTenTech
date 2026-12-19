package io.github.zzzyyylllty.chotentech.worldgeneration

import io.github.zzzyyylllty.chotentech.worldgeneration.l1.corridors.AquilaParkingGarage
import io.github.zzzyyylllty.chotentech.worldgeneration.l1.corridors.AquilaStairwellPlan
import io.github.zzzyyylllty.chotentech.worldgeneration.l2.Level2CaveLayout
import io.github.zzzyyylllty.chotentech.worldgeneration.l2.Level2Layout
import io.github.zzzyyylllty.chotentech.worldgeneration.l2.Level2Machines
import io.github.zzzyyylllty.chotentech.worldgeneration.l2.Level2Reference
import io.github.zzzyyylllty.chotentech.worldgeneration.l2.Level2Space
import io.github.zzzyyylllty.chotentech.worldgeneration.l2.Level2Stairwell
import io.github.zzzyyylllty.chotentech.worldgeneration.l2.Level2Terrain
import io.github.zzzyyylllty.chotentech.worldgeneration.l2.Level2Theme
import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.Server
import org.bukkit.block.BlockFace
import org.bukkit.block.data.BlockData
import org.bukkit.block.data.Directional
import org.bukkit.block.data.Lightable
import org.bukkit.block.data.MultipleFacing
import org.bukkit.block.data.Orientable
import org.bukkit.block.data.type.Lantern
import org.bukkit.block.data.type.Wall
import org.bukkit.block.data.type.Speleothem
import org.bukkit.block.data.type.Stairs
import org.bukkit.block.structure.StructureRotation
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
                val reached = reachable(exit, walkable, chunk::edgeHeight)
                assertTrue(reached.containsAll(exits)) { "Exits unreachable from $exit in rotation $style: ${exits - reached}" }
                assertTrue(reached.containsAll(steps)) { "Steps unreachable from $exit in rotation $style: ${steps - reached}" }
            }
        }
    }

    @Test
    fun `the circular Level 2 stair links every open corridor on three independent decks`() = withBlockData {
        val layouts = Array(Level2Terrain.LEVEL_COUNT) { Level2Layout(42, it) }
        val anchors = buildList {
            for (x in -12..12) for (z in -12..12) layouts[0].stairwellAnchor(x, z)?.let(::add)
        }.distinctBy { it.style }
        assertEquals(setOf(0, 1, 2, 3), anchors.map { it.style }.toSet())
        for (anchor in anchors) {
            val chunks = mutableMapOf<Pair<Int, Int>, RecordingChunk>()
            fun chunk(cell: Cell): RecordingChunk {
                val key = Math.floorDiv(cell.x, 16) to Math.floorDiv(cell.z, 16)
                return chunks.getOrPut(key) { RecordingChunk().also { Level2Terrain(key.first, key.second, 42).generate(it.data) } }
            }
            fun local(cell: Cell) = Cell(cell.x.mod(16), cell.y, cell.z.mod(16))
            fun type(cell: Cell) = chunk(cell).type(local(cell))
            fun walkable(cell: Cell) = chunk(cell).walkable(local(cell))
            fun at(dx: Int, y: Int, dz: Int) = Cell(anchor.anchorX + dx, y, anchor.anchorZ + dz)
            val radius = Level2Stairwell.RADIUS
            val interior = buildList {
                for (dx in -radius..radius) for (dz in -radius..radius) {
                    if (!Level2Stairwell.contains(dx, dz)) continue
                    for (y in 0..28) add(at(dx, y, dz))
                }
            }
            val treads = interior.filter { type(it) in setOf(Material.STONE_BRICK_STAIRS, Material.POLISHED_DEEPSLATE_STAIRS) }
            assertEquals(56, treads.size)
            assertTrue(treads.all(::walkable), "Blocked treads in rotation ${anchor.style}")
            assertEquals(Material.AIR, type(at(0, 14, 0)))
            assertEquals(Material.AIR, type(at(0, 28, 0)))
            assertTrue(interior.any { type(it) == Material.IRON_BARS })
            for ((deck, layout) in layouts.withIndex()) {
                val floor = deck * Level2Terrain.LEVEL_SPACING
                val ring = buildSet {
                    for (dx in -radius..radius) for (dz in -radius..radius) {
                        if (dx * dx + dz * dz >= 36 && Level2Stairwell.contains(dx, dz)) {
                            val cell = at(dx, floor + 1, dz)
                            if (type(cell) == Material.IRON_BARS) add(cell)
                        }
                    }
                }
                val ends = ring.filter { cell -> directions.count { cell.move(it) in ring } == 1 }
                assertEquals(2, ends.size, "Only the entrance to the flight should open the guard ring")
                val seen = mutableSetOf(ends.first())
                val queue = ArrayDeque(seen)
                while (queue.isNotEmpty()) {
                    val cell = queue.removeFirst()
                    for (face in directions) {
                        val next = cell.move(face)
                        if (next in ring && seen.add(next)) queue.addLast(next)
                    }
                }
                assertEquals(ring, seen)
                for (dx in -radius - 1..radius + 1) for (dz in -radius - 1..radius + 1) {
                    val wall = at(dx, floor + 1, dz)
                    if (layout.column(wall.x, wall.z).space == Level2Space.SOLID && directions.any {
                            Level2Stairwell.contains(dx + it.modX, dz + it.modZ)
                        }) {
                        for (dy in 0..9) assertEquals(Material.DEEPSLATE_TILES, type(wall.copy(y = wall.y + dy)))
                    }
                }
            }
            val exits = layouts.flatMapIndexed { deck, layout ->
                val floor = deck * Level2Terrain.LEVEL_SPACING
                directions.flatMap { face ->
                    (0..1).mapNotNull { lane ->
                        val dx = face.modX * (radius + 1) + if (face.modZ != 0) lane else 0
                        val dz = face.modZ * (radius + 1) + if (face.modX != 0) lane else 0
                        val exit = at(dx, floor, dz)
                        exit.takeIf { layout.column(exit.x, exit.z).space == Level2Space.CORRIDOR }
                    }
                }.also {
                    assertTrue(it.isNotEmpty(), "No approach on deck $deck")
                    assertTrue(it.all(::walkable), "Blocked approach on deck $deck")
                }
            }
            // The outer lane can turn one block before entering the circular edge.
            val rim = exits.map { exit ->
                val toward = when {
                    exit.x > anchor.anchorX + radius -> BlockFace.WEST
                    exit.x < anchor.anchorX - radius -> BlockFace.EAST
                    exit.z > anchor.anchorZ + radius -> BlockFace.NORTH
                    else -> BlockFace.SOUTH
                }
                exit.move(toward)
            }
            val walkable = interior.filterTo(mutableSetOf(), ::walkable) + exits + rim.filter(::walkable)
            for (exit in exits) {
                val reached = reachable(exit, walkable) { cell, face -> chunk(cell).edgeHeight(local(cell), face) }
                assertTrue(reached.containsAll(exits)) { "Open approaches disconnected from $exit with style ${anchor.style}: ${exits - reached}" }
                assertTrue(reached.containsAll(treads)) { "Unreachable treads from $exit in style ${anchor.style}: ${treads - reached}" }
            }
        }
    }


    @Test
    fun `Level 2 railway has four block platforms and continuous level crossings`() = withBlockData {
        val chunks = mutableMapOf<Pair<Int, Int>, RecordingChunk>()
        fun chunkAt(x: Int, z: Int): RecordingChunk {
            val key = Math.floorDiv(x, 16) to Math.floorDiv(z, 16)
            return chunks.getOrPut(key) { RecordingChunk().also { Level2Terrain(key.first, key.second, 42).generate(it.data) } }
        }
        fun type(x: Int, y: Int, z: Int): Material = chunkAt(x, z).type(Cell(x.mod(16), y, z.mod(16)))
        fun state(x: Int, y: Int, z: Int) = chunkAt(x, z).state(Cell(x.mod(16), y, z.mod(16)))

        for (deck in listOf(0, 14, 28)) {
            // Both directions and both signs cross chunk seams while retaining the same section.
            for (along in listOf(-18, -17, -16, 15, 16, 18)) for (across in -10..9) {
                for ((x, z) in listOf(across to along, along to across)) {
                    assertEquals(Material.AIR, type(x, deck + 1, z))
                    assertEquals(Material.AIR, type(x, deck + 2, z))
                    if (across in -6..5) {
                        assertEquals(Material.AIR, type(x, deck, z))
                        assertEquals(if (across in setOf(-5, -3, 2, 4)) Material.SMOOTH_STONE_SLAB else Material.AIR,
                            type(x, deck - 1, z))
                        if (along.mod(3) == 0) {
                            val axis = if (x == across) "x" else "z"
                            assertEquals("stripped_spruce_log[axis=$axis]", state(x, deck - 2, z))
                        }
                    } else {
                        assertTrue(type(x, deck, z) in setOf(Material.SMOOTH_STONE, Material.POLISHED_ANDESITE, Material.YELLOW_TERRACOTTA))
                    }
                }
            }

            val start = -9 to -24
            val reached = mutableSetOf(start)
            val queue = ArrayDeque(reached)
            while (queue.isNotEmpty()) {
                val (x, z) = queue.removeFirst()
                for (face in directions) {
                    val nx = x + face.modX
                    val nz = z + face.modZ
                    if (nx !in -25..25 || nz !in -25..25 || nx to nz in reached) continue
                    if (type(nx, deck, nz) !in setOf(Material.SMOOTH_STONE, Material.POLISHED_ANDESITE,
                            Material.YELLOW_TERRACOTTA, Material.SMOOTH_STONE_SLAB)) continue
                    if (type(nx, deck + 1, nz) != Material.AIR || type(nx, deck + 2, nz) != Material.AIR) continue
                    reached += nx to nz
                    queue.addLast(nx to nz)
                }
            }
            for (side in listOf(-9, 8)) for (arm in listOf(-24, 24)) {
                assertTrue(side to arm in reached)
                assertTrue(arm to side in reached)
            }
            assertEquals("smooth_stone_slab[type=top]", state(-8, deck, 4))
            assertEquals("smooth_stone_slab[type=bottom]", state(-8, deck - 1, 4))
            assertEquals("stone_stairs[facing=west,half=bottom,shape=straight]", state(-6, deck - 1, 32))
            assertEquals("smooth_stone_slab[type=bottom]", state(-7, deck, 32))
        }
    }


    @Test
    fun `earthy cave surfaces preserve half block ramps and three floor clearance`() = withBlockData {
        val layouts = Array(Level2Terrain.LEVEL_COUNT) { Level2Layout(42, it) }
        val cave = (-256..255).asSequence().flatMap { x ->
            (-256..255).asSequence().map { z -> x to z }
        }.first { (x, z) -> layouts[0].column(x, z).cave != null }
        val tileX = Math.floorDiv(cave.first, 128) * 128
        val tileZ = Math.floorDiv(cave.second, 128) * 128
        val chunks = mutableMapOf<Pair<Int, Int>, RecordingChunk>()
        fun at(x: Int, z: Int): RecordingChunk {
            val key = Math.floorDiv(x, 16) to Math.floorDiv(z, 16)
            return chunks.getOrPut(key) { RecordingChunk().also { Level2Terrain(key.first, key.second, 42).generate(it.data) } }
        }
        var slabs = 0
        var columns = 0
        val earth = setOf(Material.COARSE_DIRT, Material.DIRT, Material.PACKED_MUD, Material.MUD_BRICKS,
            Material.TERRACOTTA, Material.BROWN_TERRACOTTA)
        val masonry = setOf(Material.ANDESITE, Material.POLISHED_ANDESITE)
        val layers = mutableSetOf<Material>()
        var blended = 0
        for (level in layouts.indices) {
            for (x in tileX until tileX + 128) for (z in tileZ until tileZ + 128) {
                val c = layouts[level].column(x, z).cave ?: continue
                val chunk = at(x, z)
                columns++
                val base = level * 14
                val top = base + (c.rise + 1) / 2
                for (y in base..top) assertTrue(chunk.type(Cell(x.mod(16), y, z.mod(16))) != Material.AIR)
                val surface = chunk.type(Cell(x.mod(16), top, z.mod(16)))
                val atMouth = c.mouthDistance < Level2CaveLayout.MOUTH_BLEND_LENGTH
                if (c.rise % 2 != 0) { assertEquals(Material.MUD_BRICK_SLAB, surface); slabs++ }
                else assertTrue(surface in earth || (atMouth && surface in masonry))
                if (surface in masonry) blended++
                layers += surface
                for (dy in 1..3) assertEquals(Material.AIR, chunk.type(Cell(x.mod(16), top + dy, z.mod(16))))
                val roof = chunk.type(Cell(x.mod(16), base + c.roof, z.mod(16)))
                assertTrue(roof in earth || roof == Material.ROOTED_DIRT || (atMouth && roof in masonry))
                layers += roof
                assertEquals(Material.BEDROCK, chunk.type(Cell(x.mod(16), WORLD_FLOOR_BEDROCK_Y, z.mod(16))))
            }
        }
        assertTrue(columns > 100 && slabs > 0)
        assertTrue(blended > 0, "Expected masonry to fade into the terrain at the cave entrances")
        assertTrue(layers.containsAll(setOf(Material.DIRT, Material.TERRACOTTA, Material.MUD_BRICKS, Material.ROOTED_DIRT)))
    }

    @Test
    fun `Level 2 room modules preserve the source around added machines across chunk seams`() = withBlockData {
        val chunks = mutableMapOf<Pair<Int, Int>, RecordingChunk>()
        val assets = mutableSetOf<String>()
        val furnishedAssets = mutableSetOf<String>()
        val rotations = mutableSetOf<Int>()
        for (level in 0 until Level2Terrain.LEVEL_COUNT) {
            val layout = Level2Layout(42, level)
            for (x in -160..159) for (z in -160..159) {
                val column = layout.column(x, z)
                if (column.space != Level2Space.ROOM) continue
                val position = checkNotNull(layout.roomPosition(x, z))
                assets += position.spec.asset
                rotations += position.turns
                val key = Math.floorDiv(x, 16) to Math.floorDiv(z, 16)
                val chunk = chunks.getOrPut(key) { RecordingChunk().also { Level2Terrain(key.first, key.second, 42).generate(it.data) } }
                val source = Level2Reference.room(position)
                assertTrue(source.none { "glass" in it })
                val machine = Level2Machines.sampleRoom(position, column.region.theme)
                machine?.let {
                    assertTrue(it.blocks.indices.all { i -> source[i + 2] == "air" })
                    furnishedAssets += position.spec.asset
                }
                val base = level * Level2Terrain.LEVEL_SPACING
                for ((i, state) in source.withIndex()) {
                    val block = machine?.blocks?.getOrNull(i - 2) ?: state
                    val expected = Material.valueOf(block.substringBefore('[').uppercase())
                    assertEquals(expected, chunk.type(Cell(x.mod(16), base + i - 1, z.mod(16))), "Sample cell ($x, $base, $z), layer $i")
                }
            }
        }
        assertEquals(Level2Reference.rooms.values.flatten().map { it.asset }.toSet(), assets)
        assertEquals(assets, furnishedAssets)
        assertEquals(setOf(0, 1, 2, 3), rotations)
    }

    @Test
    fun `new rooms and equipment recesses keep the front aisle clear in every theme`() = withBlockData {
        val chunks = mutableMapOf<Pair<Int, Int>, RecordingChunk>()
        val machineBlocks = setOf(Material.BLAST_FURNACE, Material.SMOKER, Material.OBSERVER, Material.DROPPER)
        fun type(x: Int, y: Int, z: Int): Material {
            val key = Math.floorDiv(x, 16) to Math.floorDiv(z, 16)
            val chunk = chunks.getOrPut(key) { RecordingChunk().also { Level2Terrain(key.first, key.second, 42).generate(it.data) } }
            return chunk.type(Cell(x.mod(16), y, z.mod(16)))
        }
        for (level in 0 until Level2Terrain.LEVEL_COUNT) {
            val layout = Level2Layout(42, level)
            val themes = mutableSetOf<Level2Theme>()
            val recesses = mutableSetOf<Level2Theme>()
            for (x in -192..191) for (z in -192..191) {
                val column = layout.column(x, z)
                if (column.space != Level2Space.SERVICE) continue
                val position = checkNotNull(layout.servicePosition(x, z))
                val found = if (position.depth == 2) recesses else themes
                val theme = column.region.theme
                if (theme in found || position.inward != 0 || position.across != position.width / 2 - 1) continue
                val face = directions[position.side.ordinal]
                val floor = level * Level2Terrain.LEVEL_SPACING
                val doorX = x + face.modX
                val doorZ = z + face.modZ
                assertTrue(layout.column(doorX, doorZ).space in setOf(Level2Space.DOORWAY, Level2Space.CORRIDOR))
                for (dy in 1..2) assertEquals(Material.AIR, type(doorX, floor + dy, doorZ))
                for (inward in 0 until position.depth - 1) {
                    for (dy in 1..2) assertEquals(Material.AIR, type(x - inward * face.modX, floor + dy, z - inward * face.modZ))
                }
                val back = position.depth - 1
                // The two central positions of either bank include a working face.
                val backX = x - back * face.modX
                val backZ = z - back * face.modZ
                assertTrue((0..1).any { type(backX - it * face.modZ, floor + 1, backZ + it * face.modX) in machineBlocks })
                found += theme
            }
            assertEquals(Level2Theme.entries.toSet(), themes)
            assertEquals(themes, recesses)
        }
    }

    @Test
    fun `brick halls generate a high ceiling and an open four block entrance`() = withBlockData {
        val layout = Level2Layout(42)
        val hall = (-160..159).asSequence().flatMap { x -> (-160..159).asSequence().map { z -> x to z } }
            .first { (x, z) ->
                val column = layout.column(x, z)
                if (column.space != Level2Space.HALL || column.region.theme != Level2Theme.BRICK || column.ceiling != 9) {
                    false
                } else {
                    val p = checkNotNull(layout.hallPosition(x, z))
                    p.inward == 0 && p.across == (p.width - 4) / 2
                }
            }
        val (x, z) = hall
        val position = checkNotNull(layout.hallPosition(x, z))
        assertTrue(minOf(position.width, position.depth) >= 16 && maxOf(position.width, position.depth) >= 18)
        val chunks = mutableMapOf<Pair<Int, Int>, RecordingChunk>()
        fun type(wx: Int, y: Int, wz: Int): Material {
            val key = Math.floorDiv(wx, 16) to Math.floorDiv(wz, 16)
            val chunk = chunks.getOrPut(key) { RecordingChunk().also { Level2Terrain(key.first, key.second, 42).generate(it.data) } }
            return chunk.type(Cell(wx.mod(16), y, wz.mod(16)))
        }
        val face = directions[position.side.ordinal]
        val aislePoints = (0..3).map { lane -> (x - lane * face.modZ) to (z + lane * face.modX) }
        val doorwayPoints = aislePoints.map { (wx, wz) -> (wx + face.modX) to (wz + face.modZ) }
        assertTrue(doorwayPoints.all { (wx, wz) -> layout.column(wx, wz).space == Level2Space.DOORWAY })
        for ((wx, wz) in aislePoints) for (inward in 0 until position.depth) {
            val px = wx - inward * face.modX
            val pz = wz - inward * face.modZ
            assertTrue((1..8).all { type(px, it, pz) == Material.AIR })
            assertTrue(type(px, 9, pz) in setOf(Material.CYAN_TERRACOTTA, Material.GLOWSTONE, Material.DEEPSLATE_TILES))
        }
        // The old two rows of freestanding stone pillars now have open floor and headroom.
        for (across in listOf(2, position.width - 3)) {
            val side = across - position.across
            val px = x - side * face.modZ - 3 * face.modX
            val pz = z + side * face.modX - 3 * face.modZ
            assertTrue((1..8).all { type(px, it, pz) == Material.AIR })
        }
        assertTrue(chunks.size > 1, "Expected the central aisle to cross a chunk seam")
    }

    @Test
    fun `straight corridor profiles and mixed finishes continue across chunk seams`() = withBlockData {
        val layout = Level2Layout(42)
        val chunks = mutableMapOf<Pair<Int, Int>, RecordingChunk>()
        val checked = mutableSetOf<Level2Theme>()
        var blended = false
        for (gridX in -8..8) for (gridZ in -8..8) {
            val x = gridX * Level2Layout.GRID_SIZE + Level2Layout.JUNCTION
            val start = gridZ * Level2Layout.GRID_SIZE + Level2Layout.JUNCTION
            val theme = layout.corridorTheme(x, start + 16, vertical = true)
            val span = (theme.lanes.first - theme.leftBacking)..(theme.lanes.last + 2)
            // z is the last row of a chunk. Test that row and the first row of the next chunk.
            val seam = start + 7
            val mixed = (seam..seam + 1).any { z -> span.any { layout.surfaceTheme(x + it, z) != theme } }
            if (theme in checked && (blended || !mixed)) continue
            if (!(seam..seam + 1).all { z ->
                    span.all { across ->
                        val worldX = x + across
                        val space = if (across in theme.lanes) Level2Space.CORRIDOR else Level2Space.SOLID
                        layout.column(worldX, z).space == space && directions.all { face ->
                            layout.column(worldX + face.modX, z + face.modZ).space in setOf(Level2Space.SOLID, Level2Space.CORRIDOR)
                        }
                    }
                }) continue
            for (z in seam..seam + 1) for (across in span) {
                val worldX = x + across
                val key = Math.floorDiv(worldX, 16) to Math.floorDiv(z, 16)
                val chunk = chunks.getOrPut(key) { RecordingChunk().also { Level2Terrain(key.first, key.second, 42).generate(it.data) } }
                val lane = theme.sourceLane(across)
                val source = Level2Reference.corridor(theme, z, lane)
                val expected = Level2Reference.corridorFinish(
                    source, theme, layout.surfaceTheme(worldX, z), z, lane, core = across in theme.lanes,
                )
                if (expected != source) blended = true
                assertEquals(expected, expected.indices.map { i -> chunk.state(Cell(worldX.mod(16), i - 1, z.mod(16))) },
                    "$theme slice ($worldX, $z)")
            }
            checked += theme
        }
        assertEquals(Level2Theme.entries.toSet(), checked)
        assertTrue(blended)
    }


    private fun reachable(
        start: Cell, walkable: Set<Cell>, edgeHeight: (Cell, BlockFace) -> Int?,
    ): Set<Cell> {
        val reached = mutableSetOf(start)
        val queue = ArrayDeque(listOf(start))
        while (queue.isNotEmpty()) {
            val cell = queue.removeFirst()
            for (face in directions) {
                val from = edgeHeight(cell, face) ?: continue
                for (y in cell.y - 1..cell.y + 1) {
                    val next = cell.move(face).copy(y = y)
                    if (next !in walkable) continue
                    val to = edgeHeight(next, face.oppositeFace) ?: continue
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

        fun state(cell: Cell): String = (blocks[cell] as? BlockData)?.asString?.removePrefix("minecraft:")
            ?: type(cell).name.lowercase()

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
            val value = args.single()
            val serialized = value as? String
            val material = if (serialized == null) value as Material else
                Material.valueOf(serialized.substringAfter(':').substringBefore('[').uppercase())
            val type = when (material) {
                in stairMaterials -> Stairs::class.java
                Material.LANTERN -> Lantern::class.java
                Material.POINTED_DRIPSTONE -> Speleothem::class.java
                Material.WAXED_WEATHERED_COPPER_BULB, Material.REDSTONE_LAMP -> Lightable::class.java
                Material.END_ROD, Material.BLAST_FURNACE, Material.SMOKER, Material.LIGHTNING_ROD -> Directional::class.java
                Material.POLISHED_BASALT, Material.WAXED_WEATHERED_COPPER_CHAIN -> Orientable::class.java
                in wallMaterials -> Wall::class.java
                else -> MultipleFacing::class.java
            }
            var facing = directions.firstOrNull {
                serialized?.contains("facing=${it.name.lowercase()}") == true
            } ?: BlockFace.NORTH
            var lit = serialized?.contains("lit=true") == true
            var up = true
            val heights = mutableMapOf<BlockFace, Wall.Height>()
            val faces = mutableSetOf<BlockFace>()
            proxy(type) { name, values ->
                when (name) {
                    "getMaterial" -> material
                    "getAsString" -> serialized
                    "getAllowedFaces" -> directions.toSet()
                    "getFacing" -> facing
                    "setFacing" -> {
                        facing = values.single() as BlockFace
                        null
                    }
                    "setFace" -> {
                        val face = values[0] as BlockFace
                        if (values[1] as Boolean) faces.add(face) else faces.remove(face)
                        null
                    }
                    "hasFace" -> values.single() in faces
                    "getFaces" -> faces.toSet()
                    "setLit" -> { lit = values.single() as Boolean; null }
                    "isLit" -> lit
                    "setShape", "setHalf", "setHanging", "setVerticalDirection", "setAxis" -> null
                    "rotate" -> {
                        val turns = when (values.single() as StructureRotation) {
                            StructureRotation.NONE -> 0
                            StructureRotation.CLOCKWISE_90 -> 1
                            StructureRotation.CLOCKWISE_180 -> 2
                            StructureRotation.COUNTERCLOCKWISE_90 -> 3
                        }
                        facing = directions[(directions.indexOf(facing) + turns).mod(4)]
                        null
                    }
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
