package io.github.zzzyyylllty.chotentech.worldgeneration.l2

/** Equipment banks are written left to right, with each column starting one block above the floor. */
internal object Level2Machines {
    data class Column(val blocks: List<String>, val turns: Int)

    private data class RoomBank(val x: Int, val z: Int, val facing: Level2Side)

    // Slots in the original modules, away from their entrances and existing props.
    private val roomBanks = mapOf(
        "heavy-copper" to RoomBank(4, 1, Level2Side.SOUTH),
        "heavy-machine" to RoomBank(8, 1, Level2Side.SOUTH),
        "light-pillars" to RoomBank(2, 8, Level2Side.NORTH),
        "light-storage" to RoomBank(1, 3, Level2Side.EAST),
        "brick-room" to RoomBank(9, 4, Level2Side.WEST),
    )

    private val banks = mapOf(
        Level2Theme.HEAVY to listOf(
            listOf("polished_basalt[axis=y]", "deepslate_brick_wall", "waxed_weathered_cut_copper"),
            listOf("blast_furnace[facing=north]", "waxed_exposed_copper_grate", "polished_basalt[axis=x]"),
            listOf("observer[facing=north]", "waxed_exposed_cut_copper", "polished_basalt[axis=x]"),
            listOf("blast_furnace[facing=north]", "waxed_exposed_copper_grate", "polished_basalt[axis=x]"),
            listOf("smithing_table", "note_block"),
        ),
        Level2Theme.LIGHT to listOf(
            listOf("polished_andesite", "smooth_stone_slab[type=bottom]"),
            listOf("smoker[facing=north]", "light_gray_terracotta", "smooth_stone_slab[type=bottom]"),
            listOf("cartography_table", "polished_andesite_slab[type=bottom]"),
            listOf("blast_furnace[facing=north]", "light_gray_terracotta", "smooth_stone_slab[type=bottom]"),
            listOf("barrel[facing=north]", "polished_andesite_slab[type=bottom]"),
        ),
        Level2Theme.BRICK to listOf(
            listOf("stone_bricks", "cobblestone_wall", "iron_bars[east=true,west=true]"),
            listOf("dropper[facing=north]", "iron_block", "stone_brick_slab[type=bottom]"),
            listOf("observer[facing=north]", "stone_bricks", "stone_brick_slab[type=bottom]"),
            listOf("dropper[facing=north]", "iron_block", "stone_brick_slab[type=bottom]"),
            listOf("note_block", "stone_brick_slab[type=bottom]"),
        ),
        Level2Theme.ELECTRIC to listOf(
            listOf("waxed_exposed_cut_copper", "diorite_wall", "lightning_rod[facing=up]"),
            listOf("observer[facing=north]", "waxed_weathered_copper_grate", "iron_chain[axis=x]"),
            listOf("waxed_weathered_cut_copper", "redstone_lamp[lit=false]", "iron_chain[axis=x]"),
            listOf("dropper[facing=north]", "waxed_weathered_copper_grate", "iron_chain[axis=x]"),
            listOf("note_block", "waxed_exposed_cut_copper", "lightning_rod[facing=up]"),
        ),
    )

    fun sampleRoom(position: Level2RoomPosition, theme: Level2Theme): Column? {
        val bank = roomBanks[position.spec.asset] ?: return null
        for (slot in 0..2) {
            val (x, z) = when (bank.facing) {
                Level2Side.NORTH -> bank.x + slot to bank.z
                Level2Side.EAST -> bank.x to bank.z + slot
                Level2Side.SOUTH -> bank.x - slot to bank.z
                Level2Side.WEST -> bank.x to bank.z - slot
            }
            val (rx, rz) = position.spec.rotate(x, z, position.turns)
            if (rx == position.x && rz == position.z) {
                return Column(banks.getValue(theme)[slot + 1], (position.turns + bank.facing.ordinal).mod(4))
            }
        }
        return null
    }

    fun equipment(position: Level2ServicePosition, theme: Level2Theme, reverse: Boolean): List<String> {
        val (across, inward, width, depth) = position
        if (inward == depth - 1) {
            val slot = if (depth == 2) across else across - 1
            val bank = banks.getValue(theme)
            val index = if (reverse) bank.lastIndex - slot else slot
            return bank.getOrElse(index) { emptyList() }
        }
        val sideSlot = if (reverse) width - 1 else 0
        if (depth > 2 && inward == depth - 2 && across == sideSlot) {
            return when (theme) {
                Level2Theme.HEAVY -> listOf("cauldron", "waxed_weathered_copper_grate")
                Level2Theme.LIGHT -> listOf("crafting_table", "smooth_stone_slab[type=bottom]")
                Level2Theme.BRICK -> listOf("barrel[facing=north]", "cobblestone_wall")
                Level2Theme.ELECTRIC -> listOf("waxed_exposed_cut_copper", "polished_granite", "lightning_rod[facing=up]")
            }
        }
        return emptyList()
    }
}
