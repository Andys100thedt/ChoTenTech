package io.github.zzzyyylllty.chotentech.data.profile

import java.util.concurrent.ConcurrentHashMap

/** Fixed lock stripes plus revision state retained only while autosave snapshots are pending. */
internal class ProfileSaveCoordinator(stripeCount: Int = 256) {
    init { require(stripeCount > 0) }

    private val locks = Array(stripeCount) { Any() }
    private val sessions = ConcurrentHashMap<String, State>()
    private class State {
        val profileEpochs = HashMap<String, Long>()
        var sharedEpoch = 0L
        var pending = 0
    }
    internal class Snapshot internal constructor(
        internal val state: Any,
        internal val profileId: String,
        internal val profileEpoch: Long,
        internal val sharedEpoch: Long,
        internal var finished: Boolean = false,
    )

    internal val retainedSessionCount: Int get() = sessions.size

    fun <T> withLock(uuid: String, action: () -> T): T =
        synchronized(locks[(uuid.hashCode() and Int.MAX_VALUE) % locks.size], action)

    fun capture(uuid: String, profileId: String): Snapshot = withLock(uuid) {
        val state = sessions.getOrPut(uuid) { State() }
        // The latest captured snapshot supersedes older queued snapshots for the same data.
        val profileEpoch = (state.profileEpochs[profileId] ?: 0L) + 1L
        state.profileEpochs[profileId] = profileEpoch
        state.sharedEpoch++
        state.pending++
        Snapshot(state, profileId, profileEpoch, state.sharedEpoch)
    }

    fun <T> withProfileWrite(uuid: String, profileId: String, action: () -> T): T = withLock(uuid) {
        sessions[uuid]?.let { state ->
            state.profileEpochs[profileId] = (state.profileEpochs[profileId] ?: 0L) + 1L
        }
        action()
    }

    fun <T> withSharedWrite(uuid: String, action: () -> T): T = withLock(uuid) {
        sessions[uuid]?.let { it.sharedEpoch++ }
        action()
    }

    /** Check and write under the same lock; a profile-only commit never cancels a shared save. */
    fun writePending(
        uuid: String,
        snapshot: Snapshot,
        isActive: () -> Boolean,
        writeShared: () -> Unit,
        writeProfile: () -> Unit,
    ) = withLock(uuid) {
        if (snapshot.finished) return@withLock
        try {
            val state = sessions[uuid] ?: return@withLock
            if (state !== snapshot.state || !isActive()) return@withLock
            if (state.sharedEpoch == snapshot.sharedEpoch) writeShared()
            if (state.profileEpochs[snapshot.profileId] == snapshot.profileEpoch) writeProfile()
        } finally {
            finish(uuid, snapshot)
        }
    }

    /** Also used if scheduling throws before the callback is installed. Safe to call once more. */
    fun finish(uuid: String, snapshot: Snapshot) = withLock(uuid) {
        if (!snapshot.finished) {
            snapshot.finished = true
            val state = sessions[uuid]
            if (state === snapshot.state) {
                state.pending--
                if (state.pending == 0) sessions.remove(uuid, state)
            }
        }
    }

    /** Identity comparison makes pre-logout snapshots invalid even after the same UUID reconnects. */
    fun release(uuid: String) = withLock(uuid) { sessions.remove(uuid); Unit }
}
