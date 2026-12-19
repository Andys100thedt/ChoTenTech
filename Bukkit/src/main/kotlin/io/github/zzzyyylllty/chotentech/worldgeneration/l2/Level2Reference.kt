package io.github.zzzyyylllty.chotentech.worldgeneration.l2

import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.block.data.BlockData
import org.bukkit.block.structure.StructureRotation
import org.bukkit.generator.ChunkGenerator.ChunkData

internal enum class Level2Theme(val asset: String, val roof: Int, val leftBacking: Int) {
    HEAVY("heavy", 5, 2),
    LIGHT("light", 5, 2),
    BRICK("brick", 6, 2),
    ELECTRIC("electric", 6, 3);

    val lanes: IntRange get() = if (this == BRICK) -1..2 else 0..1

    fun sourceLane(across: Int): Int = when {
        across < lanes.first -> across - lanes.first
        across > lanes.last -> across - lanes.last + 1
        else -> (across - lanes.first).mod(2)
    }
}

internal enum class Level2Side { NORTH, EAST, SOUTH, WEST }

internal data class Level2RoomSpec(
    val asset: String,
    val width: Int,
    val depth: Int,
    val side: Level2Side,
    val entry: IntRange,
    val use: Level2RoomUse,
) {
    fun rotate(x: Int, z: Int, turns: Int): Pair<Int, Int> = when (turns) {
        0 -> x to z
        1 -> depth - 1 - z to x
        2 -> width - 1 - x to depth - 1 - z
        else -> z to width - 1 - x
    }
}

/** The tables store block states from the selected Anvil sections, including slab halves and wall arms. */
internal object Level2Reference {
    private val finishes = mapOf(
        Level2Theme.HEAVY to listOf("deepslate_tiles", "cobbled_deepslate", "smooth_basalt", "gray_concrete"),
        Level2Theme.LIGHT to listOf("andesite", "stone", "tuff", "cracked_stone_bricks"),
        Level2Theme.BRICK to listOf("polished_andesite", "deepslate_tiles", "polished_diorite", "stone_bricks"),
        Level2Theme.ELECTRIC to listOf("mud_bricks", "cracked_deepslate_tiles", "polished_granite", "exposed_cut_copper"),
    )
    private val masonry = finishes.values.flatten().toSet() + setOf(
        "cyan_terracotta", "diorite", "deepslate", "bricks", "weathered_cut_copper", "oxidized_cut_copper",
        "gray_concrete_powder", "light_gray_concrete", "granite", "dead_brain_coral_block",
    )
    val rooms = mapOf(
        Level2Theme.HEAVY to listOf(
            Level2RoomSpec("heavy-copper", 9, 13, Level2Side.EAST, 6..7, Level2RoomUse.UTILITY),
            Level2RoomSpec("heavy-machine", 10, 12, Level2Side.WEST, 5..6, Level2RoomUse.WORKSHOP),
        ),
        Level2Theme.LIGHT to listOf(
            Level2RoomSpec("light-pillars", 9, 10, Level2Side.EAST, 3..4, Level2RoomUse.OFFICE),
            Level2RoomSpec("light-storage", 11, 11, Level2Side.WEST, 8..9, Level2RoomUse.STORAGE),
        ),
        Level2Theme.BRICK to listOf(
            Level2RoomSpec("brick-room", 11, 9, Level2Side.NORTH, 1..1, Level2RoomUse.EMPTY),
        ),
    )

    private val tables by lazy {
        (Level2Theme.entries.map { it.asset } + rooms.values.flatten().map { it.asset }).associateWith { asset ->
            requireNotNull(javaClass.getResourceAsStream("/worldgen/level2/$asset.tsv")).bufferedReader().useLines { lines ->
                lines.filter { it.isNotBlank() && !it.startsWith('#') }
                    .map { row -> row.split('\t').map { it.split('|') } }.toList()
            }
        }
    }

    fun corridor(theme: Level2Theme, station: Int, across: Int): List<String> {
        val rows = tables.getValue(theme.asset)
        return rows[station.mod(rows.size)][across + theme.leftBacking]
    }

    fun corridorFinish(
        stack: List<String>, original: Level2Theme, palette: Level2Theme, station: Int, lane: Int, core: Boolean,
    ): List<String> {
        if (palette == original) return stack
        val finish = finishes.getValue(palette)
        val floor = corridor(palette, station, lane.mod(2))[1]
        return stack.mapIndexed { i, block ->
            when {
                i == 0 -> block
                i == 1 && core -> floor
                block.substringBefore('[') in masonry -> finish[(station + lane + i / 2).mod(finish.size)]
                else -> block
            }
        }
    }

    fun room(position: Level2RoomPosition): List<String> {
        val (x, z, width, depth, spec, turns) = position
        val (sourceX, sourceZ) = when (turns) {
            0 -> x to z
            1 -> z to width - 1 - x
            2 -> width - 1 - x to depth - 1 - z
            else -> depth - 1 - z to x
        }
        return tables.getValue(spec.asset)[sourceZ + 1][sourceX + 1]
    }
}

internal class Level2BlockStates {
    private val materials = HashMap<String, Material>()
    private val states = HashMap<Pair<String, Int>, BlockData>()
    private val rotations = arrayOf(
        StructureRotation.NONE, StructureRotation.CLOCKWISE_90, StructureRotation.CLOCKWISE_180,
        StructureRotation.COUNTERCLOCKWISE_90,
    )

    fun place(data: ChunkData, x: Int, y: Int, z: Int, state: String, turns: Int) {
        if ('[' !in state) {
            data.setBlock(x, y, z, materials.getOrPut(state) { Material.valueOf(state.uppercase()) })
        } else {
            data.setBlock(x, y, z, states.getOrPut(state to turns) {
                Bukkit.createBlockData("minecraft:$state").apply { if (turns != 0) rotate(rotations[turns]) }
            })
        }
    }
}
