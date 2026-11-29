package io.github.zzzyyylllty.chotentech.worldgeneration.l1

import org.bukkit.HeightMap
import org.bukkit.Material
import org.bukkit.block.Biome
import org.bukkit.block.data.BlockData
import org.bukkit.generator.ChunkGenerator.ChunkData
import org.bukkit.material.MaterialData
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AquilaFloorChunkDataTest {
    @Test
    fun `upper floor view translates only its room envelope`() {
        val backing = RecordingChunkData()
        val floor = AquilaFloorChunkData(backing, offset = 14)

        floor.setBlock(1, 0, 2, Material.SMOOTH_STONE)
        floor.setBlock(1, 9, 2, Material.POLISHED_DIORITE)
        floor.setBlock(1, 10, 2, Material.BEDROCK)
        floor.setRegion(2, 8, 0, 3, 12, 1, Material.WHITE_CONCRETE)

        assertEquals(Material.SMOOTH_STONE, backing.getType(1, 14, 2))
        assertEquals(Material.POLISHED_DIORITE, backing.getType(1, 23, 2))
        assertEquals(Material.AIR, backing.getType(1, 24, 2))
        assertEquals(Material.WHITE_CONCRETE, backing.getType(2, 22, 0))
        assertEquals(Material.WHITE_CONCRETE, backing.getType(2, 23, 0))
        assertEquals(Material.AIR, backing.getType(2, 24, 0))
        assertEquals(Material.AIR, floor.getType(1, 10, 2))
        assertTrue(backing.blocks.keys.all { (_, y, _) -> y in 14..23 })
    }

    private class RecordingChunkData : ChunkData {
        val blocks = HashMap<Triple<Int, Int, Int>, Material>()

        override fun getMinHeight(): Int = -64
        override fun getMaxHeight(): Int = 320
        override fun getBiome(x: Int, y: Int, z: Int): Biome = error("unused")

        override fun setBlock(x: Int, y: Int, z: Int, material: Material) {
            blocks[Triple(x, y, z)] = material
        }

        @Deprecated("Deprecated in Java")
        override fun setBlock(x: Int, y: Int, z: Int, materialData: MaterialData) = error("unused")

        override fun setBlock(x: Int, y: Int, z: Int, blockData: BlockData) = error("unused")

        override fun setRegion(
            xMin: Int, yMin: Int, zMin: Int, xMax: Int, yMax: Int, zMax: Int, material: Material,
        ) {
            for (x in xMin until xMax) for (y in yMin until yMax) for (z in zMin until zMax) {
                setBlock(x, y, z, material)
            }
        }

        @Deprecated("Deprecated in Java")
        override fun setRegion(
            xMin: Int, yMin: Int, zMin: Int, xMax: Int, yMax: Int, zMax: Int, materialData: MaterialData,
        ) = error("unused")

        override fun setRegion(
            xMin: Int, yMin: Int, zMin: Int, xMax: Int, yMax: Int, zMax: Int, blockData: BlockData,
        ) = error("unused")

        override fun getType(x: Int, y: Int, z: Int): Material = blocks[Triple(x, y, z)] ?: Material.AIR

        @Deprecated("Deprecated in Java")
        override fun getTypeAndData(x: Int, y: Int, z: Int): MaterialData = error("unused")

        override fun getBlockData(x: Int, y: Int, z: Int): BlockData = error("unused")

        @Deprecated("Deprecated in Java")
        override fun getData(x: Int, y: Int, z: Int): Byte = 0

        override fun getHeight(heightMap: HeightMap, x: Int, z: Int): Int = 0
    }
}
