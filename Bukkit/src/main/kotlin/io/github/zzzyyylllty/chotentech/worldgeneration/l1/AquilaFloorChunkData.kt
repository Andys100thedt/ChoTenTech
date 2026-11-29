package io.github.zzzyyylllty.chotentech.worldgeneration.l1

import org.bukkit.Material
import org.bukkit.block.Biome
import org.bukkit.block.data.BlockData
import org.bukkit.generator.ChunkGenerator.ChunkData
import org.bukkit.material.MaterialData

/**
 * Presents one Aquila floor's y=0..9 build envelope as a vertical slice of the real
 * chunk. Foundation and roof writes from the legacy single-floor generator are
 * filtered out, while reads and writes inside the storey are translated by [offset].
 */
internal class AquilaFloorChunkData(
    private val delegate: ChunkData,
    private val offset: Int,
    private val sourceMinY: Int = 0,
    private val sourceMaxY: Int = 10,
) : ChunkData {
    override fun getMinHeight(): Int = sourceMinY
    override fun getMaxHeight(): Int = sourceMaxY

    private fun targetY(y: Int): Int? = if (y in sourceMinY until sourceMaxY) y + offset else null

    override fun getBiome(x: Int, y: Int, z: Int): Biome =
        delegate.getBiome(x, targetY(y) ?: (y + offset), z)

    override fun setBlock(x: Int, y: Int, z: Int, material: Material) {
        targetY(y)?.let { delegate.setBlock(x, it, z, material) }
    }

    @Suppress("DEPRECATION")
    override fun setBlock(x: Int, y: Int, z: Int, materialData: MaterialData) {
        targetY(y)?.let { delegate.setBlock(x, it, z, materialData) }
    }

    override fun setBlock(x: Int, y: Int, z: Int, blockData: BlockData) {
        targetY(y)?.let { delegate.setBlock(x, it, z, blockData) }
    }

    override fun setRegion(
        xMin: Int, yMin: Int, zMin: Int, xMax: Int, yMax: Int, zMax: Int, material: Material,
    ) {
        val range = clip(yMin, yMax) ?: return
        delegate.setRegion(xMin, range.first + offset, zMin, xMax, range.last + offset + 1, zMax, material)
    }

    @Suppress("DEPRECATION")
    override fun setRegion(
        xMin: Int, yMin: Int, zMin: Int, xMax: Int, yMax: Int, zMax: Int, materialData: MaterialData,
    ) {
        val range = clip(yMin, yMax) ?: return
        delegate.setRegion(xMin, range.first + offset, zMin, xMax, range.last + offset + 1, zMax, materialData)
    }

    override fun setRegion(
        xMin: Int, yMin: Int, zMin: Int, xMax: Int, yMax: Int, zMax: Int, blockData: BlockData,
    ) {
        val range = clip(yMin, yMax) ?: return
        delegate.setRegion(xMin, range.first + offset, zMin, xMax, range.last + offset + 1, zMax, blockData)
    }

    override fun getType(x: Int, y: Int, z: Int): Material =
        targetY(y)?.let { delegate.getType(x, it, z) } ?: Material.AIR

    @Suppress("DEPRECATION")
    override fun getTypeAndData(x: Int, y: Int, z: Int): MaterialData =
        targetY(y)?.let { delegate.getTypeAndData(x, it, z) } ?: MaterialData(Material.AIR)

    override fun getBlockData(x: Int, y: Int, z: Int): BlockData =
        targetY(y)?.let { delegate.getBlockData(x, it, z) } ?: Material.AIR.createBlockData()

    @Suppress("DEPRECATION")
    override fun getData(x: Int, y: Int, z: Int): Byte =
        targetY(y)?.let { delegate.getData(x, it, z) } ?: 0

    override fun getHeight(heightMap: org.bukkit.HeightMap, x: Int, z: Int): Int =
        (delegate.getHeight(heightMap, x, z) - offset).coerceIn(sourceMinY, sourceMaxY - 1)

    private fun clip(yMin: Int, yMaxExclusive: Int): IntRange? {
        val min = maxOf(yMin, sourceMinY)
        val maxExclusive = minOf(yMaxExclusive, sourceMaxY)
        return if (min < maxExclusive) min until maxExclusive else null
    }
}
