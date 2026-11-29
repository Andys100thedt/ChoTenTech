package io.github.zzzyyylllty.chotentech.data

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class ChunkDataSnapshotTest {

    @Test
    fun `chunk identity includes world UUID to avoid name reuse collisions`() {
        val firstWorld = ChunkPos("world", 1, 2, "00000000-0000-0000-0000-000000000001")
        val replacementWorld = ChunkPos("world", 1, 2, "00000000-0000-0000-0000-000000000002")

        org.junit.jupiter.api.Assertions.assertNotEquals(firstWorld, replacementWorld)
    }

    @Test
    fun `valid snapshot preserves both position sets`() {
        val decoded = decodeChunkDataSnapshot(
            """{"breakableBlock":[{"x":-17,"y":64,"z":32}],"unbreakableBlock":[{"x":1,"y":-64,"z":2}]}"""
        )

        assertEquals(hashSetOf(BlockPos(-17, 64, 32)), decoded.breakableBlock)
        assertEquals(hashSetOf(BlockPos(1, -64, 2)), decoded.unbreakableBlock)
    }

    @Test
    fun `empty snapshot remains valid`() {
        assertEquals(ChunkData(), decodeChunkDataSnapshot("""{"breakableBlock":[],"unbreakableBlock":[]}"""))
    }

    @Test
    fun `malformed snapshots are rejected rather than replaced with empty data`() {
        assertThrows(CorruptChunkDataException::class.java) { decodeChunkDataSnapshot("{") }
        assertThrows(CorruptChunkDataException::class.java) { decodeChunkDataSnapshot("{}") }
        assertThrows(CorruptChunkDataException::class.java) {
            decodeChunkDataSnapshot("""{"breakableBlock":[{"x":1,"y":2}],"unbreakableBlock":[]}""")
        }
        assertThrows(CorruptChunkDataException::class.java) {
            decodeChunkDataSnapshot("""{"breakableBlock":[{"x":1.5,"y":2,"z":3}],"unbreakableBlock":[]}""")
        }
    }
}
