package io.github.zzzyyylllty.chotentech.feature.gun

/* 旧的假 ItemDisplay 原型，保留作参考。
import com.github.retrooper.packetevents.PacketEvents
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes
import com.github.retrooper.packetevents.util.Vector3d
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetPassengers
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnEntity
import io.github.retrooper.packetevents.util.SpigotConversionUtil
import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.entity.Display
import org.bukkit.entity.ItemDisplay
import org.bukkit.entity.Player
import org.bukkit.event.entity.EntityMountEvent
import org.bukkit.event.entity.PlayerDeathEvent
import org.bukkit.event.player.PlayerChangedWorldEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.inventory.ItemStack
import org.bukkit.util.Transformation
import org.joml.Quaternionf
import org.joml.Vector3f
import taboolib.common.LifeCycle
import taboolib.common.platform.Awake
import taboolib.common.platform.event.EventPriority
import taboolib.common.platform.event.SubscribeEvent
import java.util.Optional
import java.util.UUID

/** 仅供本人观察的相机跟随原型。展示实体从未加入服务端世界。 */
internal object GunViewmodelPrototype {
    enum class Model(val id: String, val scale: Float) {
        RIFLE("ar_556", 0.39f),
        STANDARD_MAGAZINE("mag_ar_30", 0.44f),
        EXTENDED_MAGAZINE("mag_ar_60", 0.44f),
    }

    private val entityIds = mutableMapOf<UUID, Int>()

    fun toggle(player: Player): String {
        if (stop(player)) return "已关闭第一人称模型测试。"
        return show(player)
    }

    fun show(player: Player, model: Model? = null): String {
        if (player.isDead || player.isInsideVehicle || player.passengers.isNotEmpty()) {
            return "请在存活、未乘坐载具且没有乘客时开始测试。"
        }

        stop(player)
        val origin = player.eyeLocation
        val item = ItemStack(if (model == null) Material.GOLD_BLOCK else Material.PAPER)
        if (model != null) {
            item.editMeta { it.itemModel = NamespacedKey("kangelweapon", model.id) }
        }
        val display = player.world.createEntity(origin, ItemDisplay::class.java).apply {
            setItemStack(item)
            if (model != null) itemDisplayTransform = ItemDisplay.ItemDisplayTransform.FIXED
            billboard = Display.Billboard.CENTER
            brightness = Display.Brightness(15, 15)
            // CENTER 在渲染时使用镜头朝向。偏移也留在展示实体的局部坐标里。
            transformation = Transformation(
                Vector3f(0.37f, -0.39f, -0.85f),
                Quaternionf(),
                Vector3f(model?.scale ?: 0.22f),
                Quaternionf(),
            )
        }
        val manager = PacketEvents.getAPI().playerManager
        val id = display.entityId
        val spawn = WrapperPlayServerSpawnEntity(
            id, Optional.of(display.uniqueId), EntityTypes.ITEM_DISPLAY,
            Vector3d(origin.x, origin.y, origin.z),
            0f, 0f, 0f, 0, Optional.empty(),
        )
        val metadata = WrapperPlayServerEntityMetadata(id, SpigotConversionUtil.getEntityMetadata(display))
        manager.sendPacket(player, spawn)
        manager.sendPacket(player, metadata)
        manager.sendPacket(player, WrapperPlayServerSetPassengers(player.entityId, intArrayOf(id)))
        entityIds[player.uniqueId] = id
        return "已显示第一人称测试模型 ${model?.id ?: "金块"}。执行 /cttgun viewmodel 关闭。"
    }

    private fun stop(player: Player): Boolean {
        val id = entityIds.remove(player.uniqueId) ?: return false
        PacketEvents.getAPI().playerManager.sendPacket(player, WrapperPlayServerDestroyEntities(id))
        return true
    }

    @SubscribeEvent
    fun onQuit(event: PlayerQuitEvent) {
        entityIds.remove(event.player.uniqueId)
    }

    @SubscribeEvent
    fun onWorldChange(event: PlayerChangedWorldEvent) {
        stop(event.player)
    }

    @SubscribeEvent
    fun onDeath(event: PlayerDeathEvent) {
        stop(event.entity)
    }

    @SubscribeEvent(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onMount(event: EntityMountEvent) {
        (event.entity as? Player)?.let(::stop)
        (event.mount as? Player)?.let(::stop)
    }

    @Awake(LifeCycle.DISABLE)
    fun disable() {
        entityIds.keys.toList().forEach { id -> Bukkit.getPlayer(id)?.let(::stop) }
        entityIds.clear()
    }
}
*/
