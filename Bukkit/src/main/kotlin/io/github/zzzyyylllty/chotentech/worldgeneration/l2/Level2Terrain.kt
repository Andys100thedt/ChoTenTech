package io.github.zzzyyylllty.chotentech.worldgeneration.l2

import io.github.zzzyyylllty.chotentech.worldgeneration.ChunkGen
import io.github.zzzyyylllty.chotentech.worldgeneration.WORLD_FLOOR_MIX_Y
import io.github.zzzyyylllty.chotentech.worldgeneration.fillWorldFloor
import org.bukkit.Axis
import org.bukkit.Material
import org.bukkit.block.BlockFace
import org.bukkit.block.data.BlockData
import org.bukkit.block.data.Bisected
import org.bukkit.block.data.Directional
import org.bukkit.block.data.Lightable
import org.bukkit.block.data.MultipleFacing
import org.bukkit.block.data.Orientable
import org.bukkit.block.data.Rail
import org.bukkit.block.data.type.Lantern
import org.bukkit.block.data.type.Speleothem
import org.bukkit.block.data.type.Stairs
import org.bukkit.block.data.type.Wall
import org.bukkit.generator.ChunkGenerator.ChunkData
import kotlin.math.abs

internal class Level2Terrain(chunkX: Int, chunkZ: Int, seed: Long) : ChunkGen {
    private data class StairwellStep(val segment: Int, val y: Int, val facing: BlockFace?)

    private val baseX = chunkX * 16
    private val baseZ = chunkZ * 16
    private val layout = Level2Layout(seed)
    private val halo = Array(18) { x ->
        Array(18) { z -> layout.column(baseX + x - 1, baseZ + z - 1) }
    }
    private val directional = HashMap<Pair<Material, BlockFace>, BlockData>()
    private val oriented = HashMap<Pair<Material, Axis>, BlockData>()
    private val railData = HashMap<Rail.Shape, BlockData>()
    private val stairData = HashMap<Pair<Material, BlockFace>, BlockData>()
    private var activeFloorY = 0
    private val hangingLantern by lazy { (Material.LANTERN.createBlockData() as Lantern).apply { isHanging = true } }
    private val hangingDripstone by lazy {
        (Material.POINTED_DRIPSTONE.createBlockData() as Speleothem).apply { verticalDirection = BlockFace.DOWN }
    }
    private val indicator by lazy {
        (Material.WAXED_WEATHERED_COPPER_BULB.createBlockData() as Lightable).apply { isLit = true }
    }

    override fun generate(chunkData: ChunkData) {
        chunkData.fillWorldFloor()
        chunkData.setRegion(0, WORLD_FLOOR_MIX_Y, 0, 16, 0, 16, Material.DEEPSLATE)

        for (level in 0 until LEVEL_COUNT) {
            generateLevel(chunkData, level)
        }
        applyStairwells(chunkData)
        fillLevel2Roof(chunkData)
    }

    private fun generateLevel(data: ChunkData, level: Int) {
        activeFloorY = levelFloorY(level)
        val floorY = activeFloorY
        val ceilingLimit = if (level + 1 < LEVEL_COUNT) levelFloorY(level + 1) else TOP_ROOF_DECOR_Y
        for (x in 0..15) for (z in 0..15) {
            val column = column(x, z)
            if (column.cave != null) {
                generateCaveColumn(data, x, z, column.cave, level)
                continue
            }
            val wx = baseX + x
            val wz = baseZ + z
            val palette = paletteFor(column.region, level)
            val rail = column.space == Level2Space.RAILWAY
            val track = if (rail) trackShape(wx, wz) else null
            val ceiling = levelCeiling(column, level)
            if (track != null) {
                data.setBlock(x, floorY - 1, z, trackBed(wx, wz, level))
                val block = railData.getOrPut(track) { (Material.RAIL.createBlockData() as Rail).apply { shape = track } }
                data.setBlock(x, floorY, z, block)
            } else {
                val floor = when {
                    rail -> highwayFloor(wx, wz, level)
                    column.space == Level2Space.DOORWAY && atRoomEntrance(x, z) -> Material.POLISHED_ANDESITE
                    column.region == Level2Region.CLAY -> sediment(palette.floor, wx, wz, 41 + level)
                    else -> pick(palette.floor, wx, wz, 41 + level)
                }
                data.setBlock(x, floorY, z, floor)
            }
            if (column.space == Level2Space.SOLID) {
                val wall = palette.wall[layout.wallPatch(wx, wz, level, palette.wall.size)]
                val baseY = if (column.region == Level2Region.PIPE) {
                    data.setBlock(x, floorY + 1, z, Material.STONE_BRICKS)
                    floorY + 2
                } else floorY + 1
                // Keep the patch material all the way up the exposed face, even beside taller rooms.
                data.setRegion(x, baseY, z, x + 1, ceilingLimit, z + 1, wall)
            } else {
                val roof = when {
                    rail -> if (railDistance(wx, wz).mod(12) < 2) Material.POLISHED_DEEPSLATE else palette.roof.first()
                    column.space == Level2Space.DOORWAY && atRoomEntrance(x, z) -> Material.CHISELED_STONE_BRICKS
                    column.region == Level2Region.CLAY -> sediment(palette.roof, wx, wz, 55 + level)
                    else -> pick(palette.roof, wx, wz, 55 + level)
                }
                data.setBlock(x, floorY + ceiling, z, roof)
                cap(data, x, floorY + ceiling + 1, z, ceilingLimit)
            }
        }

        for (x in 0..15) for (z in 0..15) {
            val column = column(x, z)
            when (column.space) {
                Level2Space.SOLID, Level2Space.DOORWAY, Level2Space.STAIRWELL, Level2Space.CAVE -> Unit
                Level2Space.RAILWAY -> railway(data, x, z, levelCeiling(column, level))
                Level2Space.ROOM, Level2Space.CORRIDOR -> decorate(data, x, z, column, level, levelCeiling(column, level))
            }
        }
    }

    private fun levelFloorY(level: Int): Int = level * LEVEL_SPACING

    private fun levelCeiling(column: Level2Column, level: Int): Int = when (level) {
        0 -> column.ceiling
        1 -> (column.ceiling + if (column.region == Level2Region.DUST) 0 else 1).coerceAtMost(LEVEL_SPACING - 3)
        else -> (column.ceiling - 1).coerceAtLeast(4)
    }.coerceAtMost(LEVEL_SPACING - 3)

    private fun paletteFor(region: Level2Region, level: Int): Palette = when (level) {
        0 -> palettes.getValue(region)
        1 -> levelOnePalettes.getValue(region)
        else -> levelTwoPalettes.getValue(region)
    }

    private fun fillLevel2Roof(data: ChunkData) {
        data.setRegion(0, TOP_ROOF_DECOR_Y, 0, 16, TOP_ROOF_DECOR_Y + 1, 16, Material.DEEPSLATE)
        data.setRegion(0, TOP_ROOF_DECOR_Y + 1, 0, 16, TOP_ROOF_DECOR_Y + 2, 16, Material.DEEPSLATE_BRICKS)
        data.setRegion(0, TOP_ROOF_DECOR_Y + 2, 0, 16, TOP_ROOF_DECOR_Y + 3, 16, Material.OBSIDIAN)
        data.setRegion(0, TOP_ROOF_DECOR_Y + 3, 0, 16, TOP_ROOF_DECOR_Y + 4, 16, Material.REINFORCED_DEEPSLATE)
        data.setRegion(0, TOP_ROOF_BEDROCK_Y, 0, 16, TOP_ROOF_BEDROCK_Y + 1, 16, Material.BEDROCK)
    }

    private fun cap(data: ChunkData, x: Int, startY: Int, z: Int, endY: Int) {
        if (startY < endY) data.setRegion(x, startY, z, x + 1, endY, z + 1, Material.DEEPSLATE)
    }

    internal fun applyStairwells(data: ChunkData) {
        for (x in 0..15) for (z in 0..15) {
            val stairwell = layout.stairwellAt(baseX + x, baseZ + z) ?: continue
            val dx = baseX + x - stairwell.anchorX
            val dz = baseZ + z - stairwell.anchorZ
            buildStairwellCell(data, x, z, dx, dz, stairwell)
        }
    }

    private fun buildStairwellCell(
        data: ChunkData,
        x: Int,
        z: Int,
        dx: Int,
        dz: Int,
        stairwell: Level2Stairwell,
    ) {
        val perimeter = abs(dx) == Level2Layout.STAIRWELL_RADIUS || abs(dz) == Level2Layout.STAIRWELL_RADIUS
        if (perimeter) {
            val anchorColumn = layout.column(stairwell.anchorX, stairwell.anchorZ)
            for (level in 0 until LEVEL_COUNT) {
                val floorY = levelFloorY(level)
                val ceiling = levelCeiling(anchorColumn, level)
                val endY = if (level + 1 < LEVEL_COUNT) levelFloorY(level + 1) else floorY + ceiling
                val wall = stairwellWall(level, stairwell.style)
                if (!stairwellDoorway(level, dx, dz, stairwell.style)) {
                    for (y in floorY + 1 until endY) data.setBlock(x, y, z, wall)
                }
                val lightY = (floorY + 5).coerceAtMost(endY - 1)
                val lightOne = rotate(Level2Layout.STAIRWELL_RADIUS to 1, stairwell.style)
                val lightTwo = rotate(-1 to -Level2Layout.STAIRWELL_RADIUS, stairwell.style)
                if ((dx to dz) == lightOne || (dx to dz) == lightTwo) {
                    data.setBlock(x, lightY, z, Material.SEA_LANTERN)
                }
            }
            return
        }

        for (y in 0..TOP_FLOOR_Y) data.setBlock(x, y, z, Material.AIR)
        val shaft = stairwellSteps[stairwell.style]
        val steps = shaft[dx to dz].orEmpty()
        for ((index, step) in steps.withIndex()) {
            val floorY = levelFloorY(step.segment)
            val supportStart = steps.getOrNull(index - 1)?.let { maxOf(floorY, it.y + 3) } ?: floorY
            for (y in supportStart until step.y) data.setBlock(x, y, z, stairSupport(step.segment))
            if (step.facing == null) {
                data.setBlock(x, step.y, z, stairLanding(step.segment))
            } else {
                data.setBlock(x, step.y, z, stairBlock(step.segment, stairwell.style, step.facing))
            }
        }

        // Include diagonal neighbours so two side guards cannot leave an open corner.
        // Derive both ends' arms from the shaft plan, independent of placement order.
        for (railY in stairGuardHeights(shaft, dx, dz)) {
            if (data.getType(x, railY, z) != Material.AIR) continue
            val bars = (Material.IRON_BARS.createBlockData() as MultipleFacing).apply {
                for (face in directions) {
                    setFace(face, railY in stairGuardHeights(shaft, dx + face.modX, dz + face.modZ))
                }
            }
            data.setBlock(x, railY, z, bars)
        }
    }

    private fun stairGuardHeights(
        shaft: Map<Pair<Int, Int>, List<StairwellStep>>,
        dx: Int,
        dz: Int,
    ): Set<Int> {
        if (abs(dx) >= Level2Layout.STAIRWELL_RADIUS || abs(dz) >= Level2Layout.STAIRWELL_RADIUS) return emptySet()
        val steps = shaft[dx to dz].orEmpty()
        return buildSet {
            for (ox in -1..1) for (oz in -1..1) {
                if (ox == 0 && oz == 0) continue
                for (step in shaft[dx + ox to dz + oz].orEmpty()) {
                    val railY = step.y + 1
                    // Preserve the block occupied by every tread and its two-block headroom.
                    if (steps.none { railY in it.y..it.y + 2 }) add(railY)
                }
            }
        }
    }

    private fun stairwellDoorway(level: Int, dx: Int, dz: Int, style: Int): Boolean {
        val base = when (level) {
            0 -> -3 to 0
            1 -> 3 to -2
            else -> -1 to 3
        }
        return (dx to dz) == rotate(base, style)
    }

    private fun stairBlock(segment: Int, style: Int, face: BlockFace): BlockData {
        val material = when (segment) {
            0 -> if (style == 1) Material.POLISHED_DEEPSLATE_STAIRS else Material.STONE_BRICK_STAIRS
            else -> if (style == 2) Material.MUD_BRICK_STAIRS else Material.POLISHED_DEEPSLATE_STAIRS
        }
        return stairData.getOrPut(material to face) {
            (material.createBlockData() as Stairs).apply {
                facing = face
                half = Bisected.Half.BOTTOM
                shape = Stairs.Shape.STRAIGHT
            }
        }
    }

    private fun stairLanding(segment: Int): Material = when (segment) {
        0 -> Material.STONE_BRICKS
        else -> Material.MUD_BRICKS
    }

    private fun stairSupport(segment: Int): Material = when (segment) {
        0 -> Material.COBBLESTONE
        else -> Material.DEEPSLATE_BRICKS
    }

    private fun stairwellWall(level: Int, style: Int): Material = when (level) {
        0 -> if (style == 0) Material.STONE_BRICKS else Material.POLISHED_ANDESITE
        1 -> if (style == 1) Material.TUFF_BRICKS else Material.DEEPSLATE_BRICKS
        else -> if (style == 2) Material.MUD_BRICKS else Material.PACKED_MUD
    }

    private fun decorate(data: ChunkData, x: Int, z: Int, column: Level2Column, level: Int, ceiling: Int) {
        val wx = baseX + x
        val wz = baseZ + z
        if (column.space == Level2Space.ROOM && layout.furnishingAt(wx, wz)) {
            val part = layout.machineAt(wx, wz, level)
            if (part != null) {
                machine(data, x, z, part)
            } else if (materialPile(data, x, z, wx, wz, level)) {
                // The complete pile footprint is sampled in world coordinates.
            } else if (layout.pick(wx, wz, 80 + level, 12) == 0) {
                val furniture = when (column.roomUse) {
                    Level2RoomUse.STORAGE -> if (layout.pick(wx, wz, 81, 3) == 0) Material.SPRUCE_PLANKS else Material.BARREL
                    Level2RoomUse.OFFICE -> if (layout.pick(wx, wz, 81, 3) == 0) Material.BOOKSHELF else Material.CRAFTING_TABLE
                    else -> null
                }
                if (furniture != null) data.setBlock(x, rel(1), z, furniture)
            }
        }

        // Wall-side pipes hang overhead instead of occupying the narrow walking surface.
        placePipe(data, x, z, level)
        val fixtureY = ceiling - 1
        if (fixtureY < 3 || data.getType(x, rel(fixtureY), z) != Material.AIR) return
        val hasPower = layout.noise(wx, wz, 30, 64) > 0.35
        val lightSpacing = if (column.region == Level2Region.DUST) 22 else 13
        if (hasPower && layout.pick(wx, wz, 65 + level, lightSpacing) == 0) {
            if (column.region == Level2Region.CLAY) hangLight(data, x, rel(fixtureY), z, lantern = true)
            else data.setBlock(x, rel(ceiling), z, if (level == 1) Material.SEA_LANTERN else Material.PEARLESCENT_FROGLIGHT)
        } else if (column.region == Level2Region.CLAY && fixtureY >= 4 && layout.pick(wx, wz, 67, 24) == 0) {
            data.setBlock(x, rel(fixtureY), z, hangingDripstone)
        }
    }

    /** Half-block ramps have at least three air blocks above every surface. */
    private fun generateCaveColumn(data: ChunkData, x: Int, z: Int, cave: Level2CaveLayout.Cell, level: Int) {
        val base = levelFloorY(level)
        val wx = baseX + x
        val wz = baseZ + z
        val floorBlock = base + (cave.rise + 1) / 2
        val material = if (layout.noise(wx, wz, 10, 340 + level) > 0.55) Material.PACKED_MUD else Material.STONE
        data.setRegion(x, base, z, x + 1, floorBlock + 1, z + 1, material)
        if (cave.rise % 2 != 0) data.setBlock(x, floorBlock, z, Material.STONE_SLAB)
        val roofY = base + cave.roof
        val roof = if (layout.noise(wx, wz, 12, 345 + level) > 0.6) Material.DRIPSTONE_BLOCK else Material.TERRACOTTA
        data.setBlock(x, roofY, z, roof)
        cap(data, x, roofY + 1, z, if (level + 1 < LEVEL_COUNT) levelFloorY(level + 1) else TOP_ROOF_DECOR_Y)
        // Decorations hang from the ceiling; the cave route remains fully traversable.
        if (roofY - floorBlock > 4) {
            if (cave.chamber && layout.pick(wx, wz, 350 + level, 60) == 0) data.setBlock(x, roofY - 1, z, hangingDripstone)
            else if (layout.pick(wx, wz, 355 + level, 100) == 0) hangLight(data, x, roofY - 1, z, lantern = true)
        }
    }

    private fun materialPile(data: ChunkData, x: Int, z: Int, wx: Int, wz: Int, level: Int): Boolean {
        if (column(x, z).roomUse == Level2RoomUse.EMPTY || column(x, z).roomUse == Level2RoomUse.OFFICE) return false
        val gx = Math.floorDiv(wx, 5)
        val gz = Math.floorDiv(wz, 5)
        if (layout.pick(gx, gz, 360 + level, 3) != 0) return false
        val dx = Math.floorMod(wx, 5)
        val dz = Math.floorMod(wz, 5)
        if (dx !in 1..3 || dz !in 1..3 || (dx == 3 && dz == 3)) return false
        // Reject the whole patch if it intersects a machine or the reserved room perimeter.
        for (px in 1..3) for (pz in 1..3) {
            val ax = gx * 5 + px
            val az = gz * 5 + pz
            if (!layout.furnishingAt(ax, az) || layout.machineAt(ax, az, level) != null) return false
        }
        val wood = layout.pick(gx, gz, 365 + level, 2) == 0
        val height = if (dx == 2 && dz == 2) 2 else 1
        val material = if (wood) Material.SPRUCE_PLANKS else Material.COBBLED_DEEPSLATE
        for (dy in 1..height) data.setBlock(x, rel(dy), z, material)
        if ((dx + dz) % 2 == 0) data.setBlock(x, rel(height + 1), z,
            if (wood) Material.SPRUCE_SLAB else Material.COBBLED_DEEPSLATE_SLAB)
        return true
    }

    private data class PipeSite(val y: Int, val material: Material, val axis: Axis)

    /** Query neighbours through the same rule so wall arms never point at missing pipe segments. */
    private fun pipeSite(wx: Int, wz: Int, level: Int): PipeSite? {
        val c = layout.column(wx, wz)
        if (c.space !in listOf(Level2Space.CORRIDOR, Level2Space.ROOM, Level2Space.RAILWAY)) return null
        val axis: Axis
        val along: Int
        val across: Int
        if (c.space == Level2Space.RAILWAY) {
            val northSouth = abs(wx) <= abs(wz)
            across = if (northSouth) wx else wz
            along = if (northSouth) wz else wx
            if (across != -5 && across != 4) return null
            axis = if (northSouth) Axis.Z else Axis.X
        } else {
            val wall = directions.firstOrNull { face -> layout.column(wx + face.modX, wz + face.modZ).space == Level2Space.SOLID } ?: return null
            axis = if (wall.modX != 0) Axis.Z else Axis.X
            along = if (axis == Axis.Z) wz else wx
            across = if (axis == Axis.Z) wx else wz
            if (layout.pick(Math.floorDiv(along, 18), across, 370 + level, 4) == 0) return null
        }
        val material = pipeMaterials[layout.pick(Math.floorDiv(along, 18), across, 375 + level, pipeMaterials.size)]
        return PipeSite(levelFloorY(level) + levelCeiling(c, level) - 1, material, axis)
    }

    private fun placePipe(data: ChunkData, x: Int, z: Int, level: Int) {
        val wx = baseX + x
        val wz = baseZ + z
        val site = pipeSite(wx, wz, level) ?: return
        if (data.getType(x, site.y, z) != Material.AIR) return
        val pipe = (site.material.createBlockData() as Wall).apply {
            var connections = 0
            for (face in directions) {
                val neighbour = pipeSite(wx + face.modX, wz + face.modZ, level)
                val connected = neighbour?.y == site.y
                setHeight(face, if (connected) Wall.Height.LOW else Wall.Height.NONE)
                if (connected) connections++
            }
            val along = if (site.axis == Axis.Z) wz else wx
            isUp = connections != 2 || Math.floorMod(along, 7) == 0
        }
        data.setBlock(x, site.y, z, pipe)
    }

    private fun atRoomEntrance(x: Int, z: Int): Boolean = directions.any { face ->
        column(x + face.modX, z + face.modZ).space == Level2Space.ROOM
    }

    private fun machine(data: ChunkData, x: Int, z: Int, part: Level2MachinePart) {
        val componentY = if (part.height == 1) 1 else 2
        if (part.height > 1) data.setBlock(x, rel(1), z, Material.POLISHED_DEEPSLATE)
        when (part.variant) {
            0 -> data.setBlock(x, rel(componentY), z, facing(Material.BLAST_FURNACE, directions[part.facing]))
            1 -> data.setBlock(x, rel(componentY), z, indicator)
            2 -> data.setBlock(x, rel(componentY), z, Material.WAXED_OXIDIZED_COPPER_GRATE)
            3 -> data.setBlock(x, rel(componentY), z, oriented(Material.POLISHED_BASALT, Axis.Y))
            4 -> data.setBlock(x, rel(componentY), z, Material.CAULDRON)
            else -> data.setBlock(x, rel(componentY), z, Material.IRON_BARS)
        }
        if (part.height == 3) {
            val cap = if (part.variant % 2 == 0) Material.TUFF_BRICK_SLAB else Material.WAXED_OXIDIZED_CUT_COPPER
            data.setBlock(x, rel(3), z, cap)
        }
    }

    private fun railway(data: ChunkData, x: Int, z: Int, ceiling: Int) {
        val wx = baseX + x
        val wz = baseZ + z
        val along = railDistance(wx, wz)
        val signedAcross = if (abs(wx) <= abs(wz)) wx else wz
        if (along.mod(14) == 7 && abs(signedAcross) == 2) {
            hangLight(data, x, rel(ceiling - 1), z, lantern = signedAcross < 0)
        }
        placePipe(data, x, z, activeFloorY / LEVEL_SPACING)
        if (abs(wx) == 2 && abs(wz) == 2) data.setBlock(x, rel(ceiling), z, Material.SEA_LANTERN)
    }

    private fun highwayFloor(x: Int, z: Int, level: Int): Material {
        val along = railDistance(x, z)
        val across = if (abs(x) <= abs(z)) x else z
        val offsets = Level2Layout.HIGHWAY_OFFSETS
        return when {
            along > 5 && across in listOf(offsets.first, offsets.last) && along.mod(6) < 4 -> Material.YELLOW_TERRACOTTA
            along > 5 && across == 0 && along.mod(8) < 3 -> Material.WHITE_TERRACOTTA
            level == 0 -> Material.POLISHED_ANDESITE
            level == 1 -> Material.DEEPSLATE_TILES
            else -> Material.GRAY_CONCRETE
        }
    }

    private fun trackBed(x: Int, z: Int, level: Int): Material = when {
        railDistance(x, z).mod(2) != 0 -> Material.COBBLED_DEEPSLATE
        level == 1 -> Material.SPRUCE_PLANKS
        else -> Material.DARK_OAK_PLANKS
    }

    private fun railDistance(x: Int, z: Int): Int = maxOf(abs(x), abs(z))

    private fun rel(relativeY: Int): Int = activeFloorY + relativeY

    private fun hangLight(data: ChunkData, x: Int, y: Int, z: Int, lantern: Boolean) {
        // Both callers place this directly beneath the solid roof generated above.
        data.setBlock(x, y, z, if (lantern) hangingLantern else facing(Material.END_ROD, BlockFace.DOWN))
    }

    private fun facing(material: Material, face: BlockFace): BlockData = directional.getOrPut(material to face) {
        (material.createBlockData() as Directional).apply { facing = face }
    }

    private fun oriented(material: Material, axis: Axis): BlockData = oriented.getOrPut(material to axis) {
        (material.createBlockData() as Orientable).apply { this.axis = axis }
    }

    private fun column(x: Int, z: Int): Level2Column = halo[x + 1][z + 1]

    private fun pick(materials: List<Material>, x: Int, z: Int, salt: Int): Material =
        materials[layout.pick(x, z, salt, materials.size)]

    private fun sediment(materials: List<Material>, x: Int, z: Int, salt: Int): Material =
        materials[(layout.noise(x, z, 7, salt) * materials.size).toInt()]

    private data class Palette(val floor: List<Material>, val wall: List<Material>, val roof: List<Material>)

    companion object {
        // Four curves join adjacent approaches. Each arm has two continuous tracks.
        internal fun trackShape(x: Int, z: Int): Rail.Shape? {
            if (abs(x) == 3 && abs(z) > 3) return Rail.Shape.NORTH_SOUTH
            if (abs(z) == 3 && abs(x) > 3) return Rail.Shape.EAST_WEST
            if (abs(x) != 3 || abs(z) != 3) return null
            return when {
                z < 0 && x < 0 -> Rail.Shape.NORTH_WEST
                z < 0 -> Rail.Shape.NORTH_EAST
                x < 0 -> Rail.Shape.SOUTH_WEST
                else -> Rail.Shape.SOUTH_EAST
            }
        }

        private val pipeMaterials = listOf(
            Material.COBBLESTONE_WALL, Material.MOSSY_COBBLESTONE_WALL,
            Material.DEEPSLATE_BRICK_WALL, Material.MUD_BRICK_WALL,
            Material.NETHER_BRICK_WALL, Material.RED_NETHER_BRICK_WALL,
            Material.PRISMARINE_WALL, Material.POLISHED_BLACKSTONE_BRICK_WALL,
            Material.TUFF_BRICK_WALL,
        )

        private val FIRST_FLIGHT = listOf(
            -2 to 0, -1 to 0, 0 to 0,
            0 to -1, -1 to -1, -2 to -1,
            -2 to -2, -1 to -2, 0 to -2, 1 to -2,
            1 to -1, 1 to 0, 1 to 1,
            0 to 1, -1 to 1, -2 to 1,
            -2 to 2, -1 to 2, 0 to 2, 1 to 2, 2 to 2,
            2 to 1, 2 to 0, 2 to -1, 2 to -2,
        )
        private val SECOND_FLIGHT = listOf(
            2 to -2, 1 to -2, 0 to -2, -1 to -2, -2 to -2,
            -2 to -1, -1 to -1, 0 to -1, 1 to -1, 2 to -1,
            2 to 0, 1 to 0, 0 to 0, -1 to 0, -2 to 0,
            -2 to 1, -1 to 1, 0 to 1, 1 to 1, 2 to 1,
            2 to 2, 1 to 2, 0 to 2, -1 to 2,
        )

        private val directions = listOf(BlockFace.NORTH, BlockFace.EAST, BlockFace.SOUTH, BlockFace.WEST)
        private val stairwellSteps = Array(3) { style ->
            buildList {
                addAll(stairFlight(FIRST_FLIGHT, 0, style))
                // Both flights use the same deck-height landing at the middle door.
                addAll(stairFlight(SECOND_FLIGHT, 1, style).drop(1))
            }.groupBy({ it.first }, { it.second })
        }

        private fun stairFlight(path: List<Pair<Int, Int>>, segment: Int, style: Int): List<Pair<Pair<Int, Int>, StairwellStep>> {
            val rotated = path.map { rotate(it, style) }
            var y = segment * LEVEL_SPACING
            return rotated.mapIndexed { index, point ->
                val previous = rotated.getOrNull(index - 1)
                val next = rotated.getOrNull(index + 1)
                val facing = if (previous != null && next != null &&
                    next.first - point.first == point.first - previous.first &&
                    next.second - point.second == point.second - previous.second
                ) {
                    y++
                    directions.first { it.modX == next.first - point.first && it.modZ == next.second - point.second }
                } else null
                point to StairwellStep(segment, y, facing)
            }
        }

        private fun rotate(point: Pair<Int, Int>, turns: Int): Pair<Int, Int> {
            var x = point.first
            var z = point.second
            repeat(turns and 3) {
                val oldX = x
                x = -z
                z = oldX
            }
            return x to z
        }

        private val levelOnePalettes = mapOf(
            Level2Region.PIPE to Palette(
                listOf(Material.POLISHED_ANDESITE, Material.TUFF, Material.STONE),
                listOf(Material.POLISHED_DEEPSLATE, Material.DEEPSLATE_BRICKS, Material.STONE_BRICKS),
                listOf(Material.POLISHED_DEEPSLATE, Material.SMOOTH_STONE),
            ),
            Level2Region.DUST to Palette(
                listOf(Material.TUFF, Material.DEEPSLATE_TILES, Material.GRAY_CONCRETE),
                listOf(Material.TUFF_BRICKS, Material.COBBLED_DEEPSLATE, Material.DEEPSLATE_BRICKS),
                listOf(Material.DEEPSLATE_TILES, Material.TUFF),
            ),
            Level2Region.INDUSTRIAL to Palette(
                listOf(Material.POLISHED_ANDESITE, Material.CUT_COPPER, Material.STONE_BRICKS),
                listOf(Material.TUFF_BRICKS, Material.EXPOSED_CUT_COPPER, Material.POLISHED_DEEPSLATE),
                listOf(Material.SMOOTH_STONE, Material.POLISHED_DEEPSLATE),
            ),
            Level2Region.CLAY to Palette(
                listOf(Material.PACKED_MUD, Material.BROWN_TERRACOTTA, Material.GRAVEL),
                listOf(Material.MUD_BRICKS, Material.PACKED_MUD, Material.COARSE_DIRT),
                listOf(Material.MUD_BRICKS, Material.TERRACOTTA, Material.DRIPSTONE_BLOCK),
            ),
        )
        private val levelTwoPalettes = mapOf(
            Level2Region.PIPE to Palette(
                listOf(Material.STONE_BRICKS, Material.ANDESITE, Material.COBBLESTONE),
                listOf(Material.COBBLESTONE, Material.STONE_BRICKS, Material.TUFF),
                listOf(Material.STONE, Material.SMOOTH_STONE),
            ),
            Level2Region.DUST to Palette(
                listOf(Material.COBBLED_DEEPSLATE, Material.TUFF, Material.GRAY_CONCRETE_POWDER),
                listOf(Material.DEEPSLATE_TILES, Material.TUFF, Material.CRACKED_STONE_BRICKS),
                listOf(Material.DEEPSLATE_BRICKS, Material.TUFF),
            ),
            Level2Region.INDUSTRIAL to Palette(
                listOf(Material.DEEPSLATE_TILES, Material.POLISHED_DEEPSLATE, Material.STONE_BRICKS),
                listOf(Material.DEEPSLATE_BRICKS, Material.TUFF_BRICKS, Material.CRACKED_STONE_BRICKS),
                listOf(Material.POLISHED_DEEPSLATE, Material.SMOOTH_STONE),
            ),
            Level2Region.CLAY to Palette(
                listOf(Material.RED_TERRACOTTA, Material.COARSE_DIRT, Material.GRAVEL, Material.DRIPSTONE_BLOCK),
                listOf(Material.BROWN_TERRACOTTA, Material.MUD_BRICKS, Material.PACKED_MUD),
                listOf(Material.TERRACOTTA, Material.MUD_BRICKS, Material.DRIPSTONE_BLOCK),
            ),
        )

        internal const val LEVEL_COUNT = 3
        internal const val LEVEL_SPACING = 14
        private const val TOP_FLOOR_Y = LEVEL_SPACING * (LEVEL_COUNT - 1)
        private const val TOP_ROOF_DECOR_Y = LEVEL_SPACING * LEVEL_COUNT
        private const val TOP_ROOF_BEDROCK_Y = TOP_ROOF_DECOR_Y + 4

        private val palettes = mapOf(
            Level2Region.PIPE to Palette(
                listOf(Material.STONE, Material.STONE, Material.ANDESITE),
                listOf(Material.STONE, Material.STONE, Material.ANDESITE, Material.COBBLESTONE, Material.STONE_BRICKS),
                listOf(Material.SMOOTH_STONE),
            ),
            Level2Region.DUST to Palette(
                listOf(Material.GRAY_CONCRETE, Material.TUFF, Material.ANDESITE),
                listOf(Material.TUFF, Material.GRAY_CONCRETE, Material.COBBLED_DEEPSLATE, Material.PACKED_MUD),
                listOf(Material.GRAY_CONCRETE, Material.GRAY_CONCRETE, Material.TUFF),
            ),
            Level2Region.INDUSTRIAL to Palette(
                listOf(Material.STONE_BRICKS, Material.STONE_BRICKS, Material.POLISHED_ANDESITE),
                listOf(Material.POLISHED_ANDESITE, Material.TUFF_BRICKS, Material.STONE_BRICKS, Material.CRACKED_STONE_BRICKS),
                listOf(Material.SMOOTH_STONE, Material.SMOOTH_STONE, Material.POLISHED_ANDESITE),
            ),
            Level2Region.CLAY to Palette(
                listOf(Material.TERRACOTTA, Material.DIRT, Material.COARSE_DIRT, Material.GRAVEL, Material.RED_SAND),
                listOf(Material.TERRACOTTA, Material.BROWN_TERRACOTTA, Material.COARSE_DIRT, Material.PACKED_MUD),
                listOf(Material.TERRACOTTA, Material.BROWN_TERRACOTTA, Material.DIRT, Material.PACKED_MUD),
            ),
        )
    }
}
