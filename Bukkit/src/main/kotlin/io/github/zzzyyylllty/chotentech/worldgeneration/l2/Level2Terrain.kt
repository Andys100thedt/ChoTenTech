package io.github.zzzyyylllty.chotentech.worldgeneration.l2

import io.github.zzzyyylllty.chotentech.worldgeneration.ChunkGen
import io.github.zzzyyylllty.chotentech.worldgeneration.WORLD_FLOOR_MIX_Y
import io.github.zzzyyylllty.chotentech.worldgeneration.fillWorldFloor
import org.bukkit.Material
import org.bukkit.block.BlockFace
import org.bukkit.generator.ChunkGenerator.ChunkData

internal class Level2Terrain(chunkX: Int, chunkZ: Int, seed: Long) : ChunkGen {
    private val baseX = chunkX * 16
    private val baseZ = chunkZ * 16
    private val layouts = Array(LEVEL_COUNT) { Level2Layout(seed, it) }
    private val columns = Array(LEVEL_COUNT) { Array(26) { arrayOfNulls<Level2Column>(26) } }
    private val surfaceThemes = Array(16) { arrayOfNulls<Level2Theme>(16) }
    private var deck = 0
    private val layout get() = layouts[deck]
    private val halo get() = columns[deck]
    private val referenceStates = Level2BlockStates()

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
        deck = level
        val floor = levelFloorY(level)
        data.setRegion(0, floor, 0, 16, floor + LEVEL_SPACING, 16, Material.DEEPSLATE)
        for (x in 0..15) for (z in 0..15) {
            val wx = baseX + x
            val wz = baseZ + z
            val column = column(x, z)
            val space = column.space
            if (space == Level2Space.STAIRWELL) continue
            if (space == Level2Space.ROOM) {
                val room = checkNotNull(layout.roomPosition(wx, wz))
                val source = Level2Reference.room(room)
                stamp(data, x, floor, z, source, room.turns)
                val machine = Level2Machines.sampleRoom(room, column.region.theme)
                if (machine != null && machine.blocks.indices.all { source[it + 2] in airStates }) {
                    for ((dy, block) in machine.blocks.withIndex()) {
                        referenceStates.place(data, x, floor + dy + 1, z, block, machine.turns)
                    }
                }
                continue
            }
            if (space == Level2Space.SERVICE) {
                val position = checkNotNull(layout.servicePosition(wx, wz))
                serviceRoom(data, x, floor, z, column.region.theme, position)
                continue
            }
            if (space == Level2Space.HALL) {
                val position = checkNotNull(layout.hallPosition(wx, wz))
                hall(data, x, floor, z, column, position)
                continue
            }
            if (space == Level2Space.SOLID) {
                if (directions.any { column(x + it.modX, z + it.modZ).space == Level2Space.STAIRWELL }) {
                    data.setRegion(x, floor, z, x + 1, floor + LEVEL_SPACING, z + 1, Material.DEEPSLATE_TILES)
                    continue
                }
                val railwayWall = directions.firstOrNull { column(x + it.modX, z + it.modZ).space == Level2Space.RAILWAY }
                val roomWall = directions.firstOrNull { column(x + it.modX, z + it.modZ).space == Level2Space.ROOM }
                val hallSide = directions.firstOrNull { column(x + it.modX, z + it.modZ).space == Level2Space.HALL }
                val nearestCave = directions.mapNotNull { column(x + it.modX, z + it.modZ).cave }
                    .minOfOrNull { it.mouthDistance }
                if (railwayWall != null) {
                    Level2Railway.wall(data, x, z, wx, wz, floor, railwayWall)
                } else if (hallSide != null) {
                    val adjacent = column(x + hallSide.modX, z + hallSide.modZ)
                    hallWall(data, x, floor, z, adjacent, if (hallSide.modX == 0) wx else wz)
                } else if (roomWall != null) {
                    val room = checkNotNull(layout.roomPosition(wx + roomWall.modX, wz + roomWall.modZ))
                    val outside = room.copy(x = room.x - roomWall.modX, z = room.z - roomWall.modZ)
                    stamp(data, x, floor, z, Level2Reference.room(outside), room.turns, backing = true)
                } else if (nearestCave != null) {
                    for (dy in 0..10) {
                        data.setBlock(x, floor + dy, z, caveFinish(wx, floor + dy, wz, nearestCave))
                    }
                } else if (!corridorProfile(data, x, floor, z, wx, wz, core = false)) {
                    junctionWall(data, x, floor, z, wx, wz)
                }
                continue
            }
            if (space == Level2Space.CAVE) {
                cave(data, x, floor, z, wx, wz, checkNotNull(column.cave))
                continue
            }
            if (space == Level2Space.CORRIDOR && corridorProfile(data, x, floor, z, wx, wz, core = true)) continue

            val ceiling = floor + column.ceiling
            data.setRegion(x, floor + 1, z, x + 1, ceiling, z + 1, Material.AIR)
            if (space == Level2Space.CORRIDOR || space == Level2Space.DOORWAY) {
                val theme = column.region.theme
                val strip = Level2Reference.corridorFinish(Level2Reference.corridor(theme, wx + wz, 0),
                    theme, surfaceTheme(x, z), wx + wz, 0, core = true)
                for (dy in -1..0) referenceStates.place(data, x, floor + dy, z, strip[dy + 1], 0)
                referenceStates.place(data, x, ceiling, z, strip.last(), 0)
                powerReferenceLamp(data, x, ceiling, z, strip.last())
            } else if (space == Level2Space.RAILWAY) {
                Level2Railway.place(data, referenceStates, x, z, wx, wz, floor, ceiling)
            }
        }
    }

    private fun levelFloorY(level: Int) = level * LEVEL_SPACING

    private fun hall(data: ChunkData, x: Int, floor: Int, z: Int, column: Level2Column, position: Level2ServicePosition) {
        val (across, inward, width, depth, side) = position
        val theme = column.region.theme
        val brick = theme == Level2Theme.BRICK
        val aisle = (width - 4) / 2
        val ceiling = floor + column.ceiling
        val source = Level2Reference.corridor(theme, baseX + x + baseZ + z, across.mod(2))
        referenceStates.place(data, x, floor - 1, z, source.first(), side.ordinal)
        if (brick && across in aisle until aisle + 4) data.setBlock(x, floor, z, Material.POLISHED_ANDESITE)
        else referenceStates.place(data, x, floor, z, source[1], side.ordinal)
        data.setRegion(x, floor + 1, z, x + 1, ceiling, z + 1, Material.AIR)

        val rib = inward.mod(5) == 3
        val roof = when {
            inward.mod(5) == 1 && (across == aisle || across == aisle + 3) -> {
                if (brick) "glowstone" else "redstone_lamp[lit=true]"
            }
            rib -> "deepslate_tiles"
            brick -> "cyan_terracotta"
            else -> source.last()
        }
        referenceStates.place(data, x, ceiling, z, roof, side.ordinal)
        powerReferenceLamp(data, x, ceiling, z, roof)
        val alongWall = across == 0 || across == width - 1
        if (alongWall && inward in 2 until depth - 2) {
            val trim = if (brick) "stone_brick_slab" else "polished_deepslate_slab"
            referenceStates.place(data, x, ceiling - 1, z, "$trim[type=top]", side.ordinal)
            if (inward.mod(5) in 0..2) {
                val bank = Level2ServicePosition(inward.mod(5) + 2, 4, 7, 5, side)
                val turns = (side.ordinal + if (across == 0) 1 else 3).mod(4)
                for ((dy, block) in Level2Machines.equipment(bank, theme, reverse = false).withIndex()) {
                    referenceStates.place(data, x, floor + dy + 1, z, block, turns)
                }
            }
        } else if (inward == depth - 2 && across in 1 until width - 1 && across !in aisle until aisle + 4) {
            val offset = if (across < aisle) across else width - 1 - across
            val bank = Level2ServicePosition(offset, 4, 7, 5, side)
            for ((dy, block) in Level2Machines.equipment(bank, theme, reverse = across > aisle).withIndex()) {
                referenceStates.place(data, x, floor + dy + 1, z, block, side.ordinal)
            }
        }
    }

    private fun hallWall(data: ChunkData, x: Int, floor: Int, z: Int, column: Level2Column, along: Int) {
        val brick = column.region.theme == Level2Theme.BRICK
        val panel = along.mod(5) in 1..2
        for (dy in 1..column.ceiling) {
            val block = when {
                brick && dy == column.ceiling -> Material.CYAN_TERRACOTTA
                panel && dy in 3..4 -> Material.WAXED_WEATHERED_COPPER_GRATE
                dy == 2 -> if (brick) Material.POLISHED_ANDESITE else Material.POLISHED_DEEPSLATE
                brick && dy.mod(4) == 1 -> Material.CRACKED_STONE_BRICKS
                brick -> Material.STONE_BRICKS
                else -> Material.DEEPSLATE_BRICKS
            }
            data.setBlock(x, floor + dy, z, block)
        }
    }

    private fun serviceRoom(
        data: ChunkData, x: Int, floor: Int, z: Int, theme: Level2Theme, position: Level2ServicePosition,
    ) {
        val (across, inward, width, depth, side) = position
        val wx = baseX + x
        val wz = baseZ + z
        val source = Level2Reference.corridor(theme, wx + wz, across.mod(2))
        val ceiling = floor + theme.roof
        for (dy in -1..0) referenceStates.place(data, x, floor + dy, z, source[dy + 1], side.ordinal)
        data.setRegion(x, floor + 1, z, x + 1, ceiling, z + 1, Material.AIR)
        val roof = if (across == width / 2 && (inward == 0 || inward == depth - 2)) {
            when (theme) {
                Level2Theme.BRICK -> "glowstone"
                Level2Theme.ELECTRIC -> "ochre_froglight[axis=y]"
                else -> "redstone_lamp[lit=true]"
            }
        } else source.last()
        referenceStates.place(data, x, ceiling, z, roof, side.ordinal)
        powerReferenceLamp(data, x, ceiling, z, roof)

        // One choice for the whole room on a deck, including machines crossing a chunk seam.
        val reverse = (wx + wz - when (side) {
            Level2Side.NORTH -> across + inward
            Level2Side.EAST -> across - inward
            Level2Side.SOUTH -> -across - inward
            Level2Side.WEST -> inward - across
        } + floor / LEVEL_SPACING).mod(2) == 0
        for ((dy, block) in Level2Machines.equipment(position, theme, reverse).withIndex()) {
            referenceStates.place(data, x, floor + dy + 1, z, block, side.ordinal)
        }
    }

    private data class Profile(val across: Int, val station: Int, val turns: Int)

    private fun corridorProfile(data: ChunkData, x: Int, floor: Int, z: Int, wx: Int, wz: Int, core: Boolean): Boolean {
        val gx = wx - Level2Layout.JUNCTION
        val gz = wz - Level2Layout.JUNCTION
        val rx = (gx + 3).mod(Level2Layout.GRID_SIZE) - 3
        val rz = (gz + 3).mod(Level2Layout.GRID_SIZE) - 3
        val longX = gx.mod(Level2Layout.GRID_SIZE)
        val longZ = gz.mod(Level2Layout.GRID_SIZE)
        val profile = when {
            rx in -3..4 && longZ in 5..27 -> Profile(rx, wz, 0)
            rz in -3..4 && longX in 5..27 -> Profile(rz, -wx, 1)
            else -> return false
        }
        val across = profile.across
        val vertical = profile.turns == 0
        val axisX = if (vertical) x - across else x
        val axisZ = if (vertical) z else z - across
        val theme = layout.corridorTheme(wx, wz, vertical)
        val sourceLane = theme.sourceLane(across)
        if (sourceLane !in -theme.leftBacking..3 || core != (across in theme.lanes)) return false
        for (lane in theme.lanes) {
            val laneX = axisX + if (vertical) lane else 0
            val laneZ = axisZ + if (vertical) 0 else lane
            if (column(laneX, laneZ).space != Level2Space.CORRIDOR) return false
        }
        // Backing columns belong to the straight slice only where they do not open onto another space.
        if (!core && directions.any {
                val other = column(x + it.modX, z + it.modZ).space
                other != Level2Space.SOLID && other != Level2Space.CORRIDOR
            }) return false
        val strip = Level2Reference.corridor(theme, profile.station, sourceLane)
        stamp(data, x, floor, z, Level2Reference.corridorFinish(
            strip, theme, surfaceTheme(x, z), profile.station, sourceLane, core,
        ), profile.turns)
        return true
    }

    private fun junctionWall(data: ChunkData, x: Int, floor: Int, z: Int, wx: Int, wz: Int) {
        val opening = directions.firstOrNull {
            val adjacent = column(x + it.modX, z + it.modZ).space
            adjacent == Level2Space.CORRIDOR || adjacent == Level2Space.DOORWAY || adjacent == Level2Space.SERVICE
        } ?: return
        val theme = column(x + opening.modX, z + opening.modZ).region.theme
        val turns = if (opening.modX != 0) 0 else 1
        val side = if (opening.modX + opening.modZ > 0) {
            if (theme == Level2Theme.ELECTRIC) -2 else -1
        } else if (theme == Level2Theme.ELECTRIC) 3 else 2
        val source = Level2Reference.corridor(theme, if (turns == 0) wz else -wx, side)
        stamp(data, x, floor, z, Level2Reference.corridorFinish(
            source, theme, surfaceTheme(x, z), if (turns == 0) wz else -wx, side, core = false,
        ), turns)
    }

    private fun stamp(
        data: ChunkData, x: Int, floor: Int, z: Int, stack: List<String>, turns: Int, backing: Boolean = false,
    ) {
        stack.forEachIndexed { index, state ->
            val y = floor + index - 1
            // The enclosing rock seals any neighbouring openings from the source map.
            if (backing && state in airStates) return@forEachIndexed
            referenceStates.place(data, x, y, z, state, turns)
            powerReferenceLamp(data, x, y, z, state)
        }
    }

    private fun powerReferenceLamp(data: ChunkData, x: Int, y: Int, z: Int, state: String) {
        // Only ceiling lamps with space behind their housing are supplied here.
        if (state == "redstone_lamp[lit=true]" && data.getType(x, y + 1, z) == Material.DEEPSLATE) {
            data.setBlock(x, y + 1, z, Material.REDSTONE_BLOCK)
        }
    }

    private fun caveEarth(x: Int, y: Int, z: Int): Material {
        val soil = layout.noise(x + y, z - y, 9, 460)
        val bed = y + (3 * layout.noise(x, z, 17, 461)).toInt()
        return when {
            soil < 0.36 -> Material.COARSE_DIRT
            soil < 0.53 -> Material.DIRT
            soil < 0.63 -> Material.PACKED_MUD
            soil > 0.74 && bed.mod(5) < 2 -> Material.MUD_BRICKS
            bed.mod(5) < 2 -> Material.BROWN_TERRACOTTA
            else -> Material.TERRACOTTA
        }
    }

    private fun caveFinish(x: Int, y: Int, z: Int, distance: Int): Material {
        val band = Level2CaveLayout.MOUTH_BLEND_LENGTH - distance
        if (band > 0 && layout.pick(x + y / 2, z - y / 2, 464, 10) < band) {
            return if (layout.noise(x, z, 5, 465) < 0.52) Material.ANDESITE else Material.POLISHED_ANDESITE
        }
        return caveEarth(x, y, z)
    }

    private fun cave(data: ChunkData, x: Int, floor: Int, z: Int, wx: Int, wz: Int, cave: Level2CaveLayout.Cell) {
        val surface = floor + (cave.rise + 1) / 2
        val ceiling = floor + cave.roof
        for (y in floor until surface) data.setBlock(x, y, z, Material.PACKED_MUD)
        data.setBlock(x, surface, z, if (cave.rise % 2 != 0) Material.MUD_BRICK_SLAB else caveFinish(wx, surface, wz, cave.mouthDistance))
        data.setRegion(x, surface + 1, z, x + 1, ceiling, z + 1, Material.AIR)
        val roots = cave.chamber && ceiling - surface >= 5 && layout.pick(wx, wz, 463, 20) == 0
        data.setBlock(x, ceiling, z, if (roots) Material.ROOTED_DIRT else caveFinish(wx, ceiling, wz, cave.mouthDistance))
        if (roots) {
            data.setBlock(x, ceiling - 1, z, Material.HANGING_ROOTS)
        }
    }


    private fun fillLevel2Roof(data: ChunkData) {
        data.setRegion(0, TOP_ROOF_DECOR_Y, 0, 16, TOP_ROOF_DECOR_Y + 1, 16, Material.DEEPSLATE)
        data.setRegion(0, TOP_ROOF_DECOR_Y + 1, 0, 16, TOP_ROOF_DECOR_Y + 2, 16, Material.DEEPSLATE_BRICKS)
        data.setRegion(0, TOP_ROOF_DECOR_Y + 2, 0, 16, TOP_ROOF_DECOR_Y + 3, 16, Material.OBSIDIAN)
        data.setRegion(0, TOP_ROOF_DECOR_Y + 3, 0, 16, TOP_ROOF_DECOR_Y + 4, 16, Material.REINFORCED_DEEPSLATE)
        data.setRegion(0, TOP_ROOF_BEDROCK_Y, 0, 16, TOP_ROOF_BEDROCK_Y + 1, 16, Material.BEDROCK)
    }

    private fun applyStairwells(data: ChunkData) {
        for (x in 0..15) for (z in 0..15) {
            val wx = baseX + x
            val wz = baseZ + z
            layout.stairwellAt(wx, wz)?.place(data, referenceStates, x, z, wx, wz)
        }
    }

    private fun column(x: Int, z: Int): Level2Column =
        halo[x + 5][z + 5] ?: layout.column(baseX + x, baseZ + z).also { halo[x + 5][z + 5] = it }

    private fun surfaceTheme(x: Int, z: Int): Level2Theme =
        surfaceThemes[x][z] ?: layout.surfaceTheme(baseX + x, baseZ + z).also { surfaceThemes[x][z] = it }

    companion object {
        private val airStates = setOf("air", "cave_air", "void_air")

        private val directions = listOf(BlockFace.NORTH, BlockFace.EAST, BlockFace.SOUTH, BlockFace.WEST)

        internal const val LEVEL_COUNT = 3
        internal const val LEVEL_SPACING = 14
        private const val TOP_ROOF_DECOR_Y = LEVEL_SPACING * LEVEL_COUNT
        private const val TOP_ROOF_BEDROCK_Y = TOP_ROOF_DECOR_Y + 4

    }
}
