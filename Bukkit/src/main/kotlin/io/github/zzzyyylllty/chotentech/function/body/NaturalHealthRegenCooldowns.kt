package io.github.zzzyyylllty.chotentech.function.body

import io.github.zzzyyylllty.chotentech.data.NaturalHealthRegenCooldown
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Runtime-only per-player natural health regeneration cooldowns. */
object NaturalHealthRegenCooldowns {
    private val cooldowns = ConcurrentHashMap<UUID, NaturalHealthRegenCooldown>()

    fun record(uuid: UUID, nowNanos: Long = System.nanoTime()) {
        cooldowns.computeIfAbsent(uuid) { NaturalHealthRegenCooldown() }.recordHealthLoss(nowNanos)
    }

    fun isPaused(uuid: UUID, nowNanos: Long = System.nanoTime()): Boolean =
        cooldowns[uuid]?.isPaused(nowNanos) == true

    fun clear(uuid: UUID) {
        cooldowns.remove(uuid)
    }

    fun clearAll() {
        cooldowns.clear()
    }
}
