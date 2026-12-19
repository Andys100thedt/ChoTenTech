package io.github.zzzyyylllty.chotentech.worldgeneration.l2

import org.bukkit.Material
import org.bukkit.block.BlockFace
import org.bukkit.generator.ChunkGenerator.ChunkData

internal object Level2Railway {
    val OFFSETS = -10..9
    val BED = -6..5
    const val SPAWN = -7.5

    fun place(data: ChunkData, states: Level2BlockStates, x: Int, z: Int, wx: Int, wz: Int, floor: Int, ceiling: Int) {
        val vertical = distance(wz) >= distance(wx)
        val across = if (vertical) wx else wz
        val along = if (vertical) wz else wx
        val edge = across == BED.first - 1 || across == BED.last + 1
        val lowerExit = across == BED.first || across == BED.last
        val access = along !in OFFSETS && along.mod(32) in 0..1
        val crossing = across in BED && distance(along) in 7..8

        if (across in BED) {
            val ballast = if (distance(along).mod(4) in 0..1) Material.COBBLED_DEEPSLATE else Material.GRAVEL
            data.setBlock(x, floor - 2, z, ballast)
            if (along.mod(3) == 0) {
                val axis = if (vertical) "x" else "z"
                states.place(data, x, floor - 2, z, "stripped_spruce_log[axis=$axis]", 0)
            }
            data.setBlock(x, floor - 1, z, Material.AIR)
            data.setBlock(x, floor, z, Material.AIR)
            if (track(wx, wz)) {
                states.place(data, x, floor - 1, z, "smooth_stone_slab[type=bottom]", 0)
            }
            if (crossing) {
                states.place(data, x, floor, z, "smooth_stone_slab[type=top]", 0)
            } else if (access && lowerExit) {
                val face = if (vertical) {
                    if (across < 0) "west" else "east"
                } else if (across < 0) "north" else "south"
                states.place(data, x, floor - 1, z, "stone_stairs[facing=$face,half=bottom,shape=straight]", 0)
            }
        } else {
            val paving = when {
                edge -> Material.YELLOW_TERRACOTTA
                distance(across) == 9 -> Material.POLISHED_ANDESITE
                else -> Material.SMOOTH_STONE
            }
            data.setBlock(x, floor, z, paving)
            if (edge && access) states.place(data, x, floor, z, "smooth_stone_slab[type=bottom]", 0)
        }

        val span = along.mod(12)
        data.setBlock(x, ceiling, z, if (span == 0) Material.POLISHED_DEEPSLATE else Material.DEEPSLATE_TILES)
        when {
            span == 0 -> data.setBlock(x, ceiling - 1, z, Material.DEEPSLATE_BRICKS)
            distance(across) == 8 && span in 4..5 -> {
                data.setBlock(x, ceiling + 1, z, Material.REDSTONE_BLOCK)
                states.place(data, x, ceiling, z, "redstone_lamp[lit=true]", 0)
            }
            edge -> data.setBlock(x, ceiling - 1, z, Material.POLISHED_DEEPSLATE)
        }
    }

    fun wall(data: ChunkData, x: Int, z: Int, wx: Int, wz: Int, floor: Int, opening: BlockFace) {
        val along = if (opening.modX != 0) wz else wx
        val bay = along.mod(12)
        data.setBlock(x, floor + 1, z, Material.POLISHED_DEEPSLATE)
        for (dy in 2..6) {
            val block = when {
                bay == 0 -> Material.DEEPSLATE_BRICKS
                dy == 3 && bay in 4..5 -> Material.WAXED_WEATHERED_COPPER_GRATE
                dy == 4 -> Material.POLISHED_ANDESITE
                else -> Material.DEEPSLATE_TILES
            }
            data.setBlock(x, floor + dy, z, block)
        }
    }

    // Each of the two running strips turns through the junction one block at a time.
    fun track(x: Int, z: Int): Boolean {
        val dx = distance(x)
        val dz = distance(z)
        val inner = minOf(dx, dz)
        return inner == 2 || inner == 4
    }

    private fun distance(coordinate: Int): Int = if (coordinate < 0) -1 - coordinate else coordinate
}
