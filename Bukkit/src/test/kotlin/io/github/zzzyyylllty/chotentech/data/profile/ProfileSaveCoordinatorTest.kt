package io.github.zzzyyylllty.chotentech.data.profile

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class ProfileSaveCoordinatorTest {
    @Test
    fun `a newer profile write leaves the pending shared snapshot eligible`() {
        val coordinator = ProfileSaveCoordinator()
        val snapshot = coordinator.capture("player", "survival")
        val writes = mutableListOf<String>()

        coordinator.withProfileWrite("player", "survival") { writes += "new profile" }
        coordinator.writePending(
            "player", snapshot, isActive = { true },
            writeShared = { writes += "shared snapshot" },
            writeProfile = { writes += "stale profile snapshot" },
        )

        assertEquals(listOf("new profile", "shared snapshot"), writes)
        assertEquals(0, coordinator.retainedSessionCount)
    }

    @Test
    fun `a newer shared write invalidates only the pending shared snapshot`() {
        val coordinator = ProfileSaveCoordinator()
        val snapshot = coordinator.capture("player", "survival")
        val writes = mutableListOf<String>()

        coordinator.withSharedWrite("player") { writes += "new shared" }
        coordinator.writePending(
            "player", snapshot, isActive = { true },
            writeShared = { writes += "stale shared snapshot" },
            writeProfile = { writes += "profile snapshot" },
        )

        assertEquals(listOf("new shared", "profile snapshot"), writes)
        assertEquals(0, coordinator.retainedSessionCount)
    }

    @Test
    fun `writing another profile leaves both snapshot parts eligible`() {
        val coordinator = ProfileSaveCoordinator()
        val snapshot = coordinator.capture("player", "survival")
        val writes = mutableListOf<String>()

        coordinator.withProfileWrite("player", "creative") { writes += "other profile" }
        coordinator.writePending(
            "player", snapshot, isActive = { true },
            writeShared = { writes += "shared snapshot" },
            writeProfile = { writes += "profile snapshot" },
        )

        assertEquals(listOf("other profile", "shared snapshot", "profile snapshot"), writes)
    }

    @Test
    fun `a newer snapshot of the same profile supersedes both older parts`() {
        val coordinator = ProfileSaveCoordinator()
        val older = coordinator.capture("player", "survival")
        val newer = coordinator.capture("player", "survival")
        val writes = mutableListOf<String>()

        coordinator.writePending(
            "player", newer, isActive = { true },
            writeShared = { writes += "new shared" },
            writeProfile = { writes += "new profile" },
        )
        assertEquals(1, coordinator.retainedSessionCount)
        coordinator.writePending(
            "player", older, isActive = { true },
            writeShared = { writes += "stale shared" },
            writeProfile = { writes += "stale profile" },
        )

        assertEquals(listOf("new shared", "new profile"), writes)
        assertEquals(0, coordinator.retainedSessionCount)
    }

    @Test
    fun `capturing another profile supersedes shared data but preserves the older profile`() {
        val coordinator = ProfileSaveCoordinator()
        val older = coordinator.capture("player", "survival")
        val newer = coordinator.capture("player", "creative")
        val writes = mutableListOf<String>()

        coordinator.writePending(
            "player", older, isActive = { true },
            writeShared = { writes += "stale shared" },
            writeProfile = { writes += "survival profile" },
        )
        coordinator.writePending(
            "player", newer, isActive = { true },
            writeShared = { writes += "new shared" },
            writeProfile = { writes += "creative profile" },
        )

        assertEquals(listOf("survival profile", "new shared", "creative profile"), writes)
        assertEquals(0, coordinator.retainedSessionCount)
    }

    @Test
    fun `ordinary writes never retain sessions without pending snapshots`() {
        val coordinator = ProfileSaveCoordinator(stripeCount = 2)

        repeat(1_000) { index ->
            val uuid = "player-$index"
            assertEquals(index, coordinator.withProfileWrite(uuid, "survival") { index })
            assertEquals(index, coordinator.withSharedWrite(uuid) { index })
        }

        assertEquals(0, coordinator.retainedSessionCount)
    }

    @Test
    fun `completed snapshot cycles do not accumulate retained sessions`() {
        val coordinator = ProfileSaveCoordinator(stripeCount = 2)

        repeat(1_000) { index ->
            val uuid = "player-$index"
            val snapshot = coordinator.capture(uuid, "survival")
            assertEquals(1, coordinator.retainedSessionCount)

            coordinator.writePending(
                uuid, snapshot, isActive = { true }, writeShared = {}, writeProfile = {},
            )

            assertEquals(0, coordinator.retainedSessionCount)
        }
    }

    @Test
    fun `state remains until every pending snapshot finishes and finishing is idempotent`() {
        val coordinator = ProfileSaveCoordinator()
        val snapshots = List(100) { coordinator.capture("player", "survival") }
        assertEquals(1, coordinator.retainedSessionCount)

        for (snapshot in snapshots.dropLast(1)) {
            coordinator.finish("player", snapshot)
            coordinator.finish("player", snapshot)
            assertEquals(1, coordinator.retainedSessionCount)
        }

        coordinator.finish("player", snapshots.last())
        assertEquals(0, coordinator.retainedSessionCount)
        coordinator.finish("player", snapshots.last())
        assertEquals(0, coordinator.retainedSessionCount)
    }

    @Test
    fun `an inactive snapshot writes nothing and releases retained state`() {
        val coordinator = ProfileSaveCoordinator()
        val snapshot = coordinator.capture("player", "survival")

        coordinator.writePending(
            "player", snapshot, isActive = { false },
            writeShared = { error("inactive shared snapshot must not write") },
            writeProfile = { error("inactive profile snapshot must not write") },
        )

        assertEquals(0, coordinator.retainedSessionCount)
    }

    @Test
    fun `a snapshot callback cannot write twice after completing`() {
        val coordinator = ProfileSaveCoordinator()
        val snapshot = coordinator.capture("player", "survival")
        val writes = mutableListOf<String>()

        repeat(2) {
            coordinator.writePending(
                "player", snapshot, isActive = { true },
                writeShared = { writes += "shared" }, writeProfile = { writes += "profile" },
            )
        }

        assertEquals(listOf("shared", "profile"), writes)
        assertEquals(0, coordinator.retainedSessionCount)
    }

    @Test
    fun `release invalidates old snapshots without releasing the reconnected session`() {
        val coordinator = ProfileSaveCoordinator()
        val discarded = coordinator.capture("player", "survival")
        val alsoDiscarded = coordinator.capture("player", "survival")
        coordinator.release("player")
        assertEquals(0, coordinator.retainedSessionCount)
        val current = coordinator.capture("player", "survival")
        val writes = mutableListOf<String>()

        coordinator.writePending(
            "player", discarded, isActive = { true },
            writeShared = { error("released shared snapshot must not write") },
            writeProfile = { error("released profile snapshot must not write") },
        )
        coordinator.finish("player", discarded)
        coordinator.finish("player", alsoDiscarded)
        assertEquals(1, coordinator.retainedSessionCount)

        coordinator.writePending(
            "player", current, isActive = { true },
            writeShared = { writes += "current shared" },
            writeProfile = { writes += "current profile" },
        )

        assertEquals(listOf("current shared", "current profile"), writes)
        assertEquals(0, coordinator.retainedSessionCount)
    }

    @Test
    fun `releasing one player preserves another players pending snapshot`() {
        val coordinator = ProfileSaveCoordinator(stripeCount = 1)
        val discarded = coordinator.capture("departing", "survival")
        val current = coordinator.capture("staying", "survival")
        val writes = mutableListOf<String>()
        assertEquals(2, coordinator.retainedSessionCount)

        coordinator.release("departing")
        coordinator.finish("departing", discarded)
        assertEquals(1, coordinator.retainedSessionCount)
        coordinator.writePending(
            "staying", current, isActive = { true },
            writeShared = { writes += "shared" }, writeProfile = { writes += "profile" },
        )

        assertEquals(listOf("shared", "profile"), writes)
        assertEquals(0, coordinator.retainedSessionCount)
    }

    @Test
    fun `failed writes release snapshot state and cannot replay a partial write`() {
        for (failShared in listOf(true, false)) {
            val coordinator = ProfileSaveCoordinator()
            val snapshot = coordinator.capture("player", "survival")
            val writes = mutableListOf<String>()

            assertThrows(IllegalStateException::class.java) {
                coordinator.writePending(
                    "player", snapshot, isActive = { true },
                    writeShared = {
                        writes += "shared"
                        if (failShared) error("shared write failed")
                    },
                    writeProfile = {
                        writes += "profile"
                        error("profile write failed")
                    },
                )
            }
            assertEquals(if (failShared) listOf("shared") else listOf("shared", "profile"), writes)
            assertEquals(0, coordinator.retainedSessionCount)

            coordinator.writePending(
                "player", snapshot, isActive = { true },
                writeShared = { error("finished shared snapshot must not replay") },
                writeProfile = { error("finished profile snapshot must not replay") },
            )
            assertEquals(0, coordinator.retainedSessionCount)
        }
    }
}
