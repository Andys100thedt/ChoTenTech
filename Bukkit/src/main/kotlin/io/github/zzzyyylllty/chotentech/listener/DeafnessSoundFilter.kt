package io.github.zzzyyylllty.chotentech.listener

import com.github.retrooper.packetevents.PacketEvents
import com.github.retrooper.packetevents.event.PacketListener
import com.github.retrooper.packetevents.event.PacketListenerCommon
import com.github.retrooper.packetevents.event.PacketListenerPriority
import com.github.retrooper.packetevents.event.PacketSendEvent
import com.github.retrooper.packetevents.protocol.packettype.PacketType
import io.github.zzzyyylllty.chotentech.data.DEAFNESS
import io.github.zzzyyylllty.chotentech.data.getData
import org.bukkit.Bukkit
import org.bukkit.entity.Player
import org.bukkit.event.player.PlayerQuitEvent
import taboolib.common.platform.event.SubscribeEvent
import taboolib.common.platform.function.submit
import taboolib.common.platform.service.PlatformExecutor
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Filters server sounds for deafened recipients without touching Bukkit state on the network thread. */
object DeafnessSoundFilter : PacketListener {
    private val deafened = ConcurrentHashMap.newKeySet<UUID>()
    private val soundPackets = setOf(
        PacketType.Play.Server.SOUND_EFFECT,
        PacketType.Play.Server.NAMED_SOUND_EFFECT,
        PacketType.Play.Server.ENTITY_SOUND_EFFECT,
    )
    private var registeredListener: PacketListenerCommon? = null
    private var refreshTask: PlatformExecutor.PlatformTask? = null

    fun register() {
        if (registeredListener != null || Bukkit.getPluginManager().getPlugin("packetevents") == null) return
        registeredListener = this.asAbstract(PacketListenerPriority.NORMAL).also {
            PacketEvents.getAPI().eventManager.registerListener(it)
        }
        refreshTask = submit(period = 1) {
            val online = HashSet<UUID>()
            for (player in Bukkit.getOnlinePlayers()) {
                val uuid = player.uniqueId
                online += uuid
                if (isDeafened(player)) deafened.add(uuid) else deafened.remove(uuid)
            }
            deafened.retainAll(online)
        }
    }

    fun shutdown() {
        refreshTask?.cancel()
        refreshTask = null
        registeredListener?.let { PacketEvents.getAPI().eventManager.unregisterListener(it) }
        registeredListener = null
        deafened.clear()
    }

    override fun onPacketSend(event: PacketSendEvent) {
        if (event.packetType !in soundPackets) return
        val uuid = event.user.uuid ?: return
        if (deafened.contains(uuid)) event.isCancelled = true
    }

    @SubscribeEvent
    fun onQuit(event: PlayerQuitEvent) {
        deafened.remove(event.player.uniqueId)
    }

    private fun isDeafened(player: Player): Boolean =
        player.getData()?.allStatusEffects?.any { it.type == DEAFNESS && it.remainingDuration > 0 } == true
}
