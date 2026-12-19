package io.github.zzzyyylllty.chotentech.worldgeneration

import io.github.zzzyyylllty.chotentech.worldgeneration.l2.Level2Terrain
import io.github.zzzyyylllty.chotentech.worldgeneration.l2.Level2Railway
import org.bukkit.Location
import org.bukkit.World
import org.bukkit.generator.ChunkGenerator
import org.bukkit.generator.WorldInfo
import java.util.Random

class Level2Generator : ChunkGenerator() {
    override fun generateNoise(
        worldInfo: WorldInfo,
        random: Random,
        chunkX: Int,
        chunkZ: Int,
        chunkData: ChunkData,
    ) {
        Level2Terrain(chunkX, chunkZ, worldInfo.seed).generate(chunkData)
    }

    override fun getFixedSpawnLocation(world: World, random: Random): Location =
        Location(world, Level2Railway.SPAWN, 1.0, Level2Railway.SPAWN)
}
