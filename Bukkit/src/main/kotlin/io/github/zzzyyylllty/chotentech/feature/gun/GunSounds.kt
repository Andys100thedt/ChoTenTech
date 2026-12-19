package io.github.zzzyyylllty.chotentech.feature.gun

import org.bukkit.entity.Player

/** Shared playback for configurable gun action sounds. Use `off` in config to silence an event. */
object GunSounds {

    fun play(player: Player, key: String, volume: Float = 1.0f, pitch: Float = 1.0f) {
        val sound = key.trim()
        if (sound.isEmpty() || sound.equals("off", ignoreCase = true) || sound.equals("none", ignoreCase = true)) {
            return
        }
        try {
            player.world.playSound(player.location, sound, volume, pitch)
        } catch (_: Exception) {
            // A bad optional sound key should not interrupt a completed gun action.
        }
    }
}

/** Extra firearm wear caused by a newly applied jam state. */
internal fun jamDurabilityPenalty(jam: Int, settings: GunWearSettings): Double = when {
    jam >= GunActionConstants.JAM_SEVERE -> settings.severeJam.coerceAtLeast(0.0)
    jam == GunActionConstants.JAM_STUCK -> settings.normalJam.coerceAtLeast(0.0)
    else -> 0.0
}
