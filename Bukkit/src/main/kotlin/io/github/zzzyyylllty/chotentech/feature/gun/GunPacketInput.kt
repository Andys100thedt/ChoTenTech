package io.github.zzzyyylllty.chotentech.feature.gun

import com.github.retrooper.packetevents.PacketEvents
import com.github.retrooper.packetevents.event.PacketListener
import com.github.retrooper.packetevents.event.PacketListenerCommon
import com.github.retrooper.packetevents.event.PacketListenerPriority
import com.github.retrooper.packetevents.event.PacketSendEvent
import com.github.retrooper.packetevents.protocol.packettype.PacketType
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerActionBar
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSystemChatMessage
import net.kyori.adventure.text.Component
import org.bukkit.Bukkit
import org.bukkit.entity.Player
import java.util.UUID
import io.github.zzzyyylllty.chotentech.function.MedkitAnimation
import java.util.concurrent.ConcurrentHashMap

/** 持枪期间过滤原版 ActionBar，给枪械 HUD 留出显示位置。 */
object GunPacketInput : PacketListener {
    private var registeredListener: PacketListenerCommon? = null
    private val armed = ConcurrentHashMap.newKeySet<UUID>()

    fun setArmed(uuid: UUID, holding: Boolean): Boolean =
        if (holding) armed.add(uuid) else armed.remove(uuid)

    fun register() {
        if (registeredListener != null || Bukkit.getPluginManager().getPlugin("packetevents") == null) return
        val listener = this.asAbstract(PacketListenerPriority.NORMAL)
        PacketEvents.getAPI().eventManager.registerListener(listener)
        registeredListener = listener
    }

    fun shutdown() {
        registeredListener?.let { PacketEvents.getAPI().eventManager.unregisterListener(it) }
        registeredListener = null
        forgetAll()
    }

    override fun onPacketSend(event: PacketSendEvent) {
        val uuid = event.user.uuid ?: return
        when (event.packetType) {
            PacketType.Play.Server.WINDOW_ITEMS, PacketType.Play.Server.SET_SLOT,
            PacketType.Play.Server.SET_PLAYER_INVENTORY -> MedkitAnimation.invalidatePreview(uuid)
            else -> Unit
        }
        if (!armed.contains(uuid)) return
        when (event.packetType) {
            PacketType.Play.Server.ACTION_BAR -> {
                if (WrapperPlayServerActionBar(event).actionBarText != Component.empty()) {
                    event.isCancelled = true
                }
            }
            PacketType.Play.Server.SYSTEM_CHAT_MESSAGE -> {
                val chat = WrapperPlayServerSystemChatMessage(event)
                if (chat.isOverlay && chat.message != Component.empty()) event.isCancelled = true
            }
        }
    }

    fun forget(player: Player) {
        MedkitAnimation.forgetPreview(player.uniqueId)
        armed.remove(player.uniqueId)
    }

    fun forgetAll() {
        MedkitAnimation.clearPreviews()
        armed.clear()
    }
}
