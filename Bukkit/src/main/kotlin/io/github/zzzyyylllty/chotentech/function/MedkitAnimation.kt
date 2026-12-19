package io.github.zzzyyylllty.chotentech.function

import io.github.zzzyyylllty.chotentech.listener.syncSprintFood
import io.github.zzzyyylllty.chotentech.data.getConsumableConfig
import com.github.retrooper.packetevents.PacketEvents
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetPlayerInventory
import io.github.retrooper.packetevents.util.SpigotConversionUtil
import io.github.zzzyyylllty.chotentech.feature.gun.GunDisplayView
import io.github.zzzyyylllty.chotentech.function.HealingManager.HealingState
import io.github.zzzyyylllty.chotentech.util.devLog
import net.kyori.adventure.text.Component
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack
import kotlin.math.roundToInt
import taboolib.module.nms.getItemTag
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import io.github.zzzyyylllty.sertraline.Sertraline
import taboolib.common.platform.function.submit

internal object TabletModel {
    // Only discard the preview layout produced below, never arbitrary item metadata.
    private fun clearPreview(id: String, item: ItemStack): Boolean {
        val key = item.getData(io.papermc.paper.datacomponent.DataComponentTypes.ITEM_MODEL) ?: return false
        if (key.namespace() != "kangelweapon" && key.namespace() != "kangelitem") return false
        val path = "medicinal/$id/"
        val active = key.value() == path + "active"
        if (!active && key.value() != id && !key.value().startsWith(path + "held_")) return false
        val component = item.getData(io.papermc.paper.datacomponent.DataComponentTypes.CUSTOM_MODEL_DATA) ?: return false
        if (component.strings().isNotEmpty() || component.colors().isNotEmpty() ||
            !MedicalPreview.matches(component.flags(), component.floats())) return false
        item.resetData(io.papermc.paper.datacomponent.DataComponentTypes.CUSTOM_MODEL_DATA)
        if (active) item.editMeta { it.itemModel = NamespacedKey("kangelitem", id) }
        return true
    }

    fun normalizeUse(id: String, item: ItemStack): Boolean {
        val cleaned = clearPreview(id, item)
        return update(id, item) || cleaned
    }

    private val capacities = mapOf("painkiller_pills" to 8, "epsilon_pills" to 6,
        "zaped" to 3, "sql_pills" to 14, "sql_pills_aqua" to 14, "sql_pills_purple" to 42)

    fun count(id: String, item: ItemStack?): Int? {
        val bottleSize = when (id) {
            "antibiotic" -> 10
            "sanity_salt" -> 5
            else -> null
        }
        val max = bottleSize ?: capacities[id] ?: return null
        val tag = item?.getItemTag()?.get("sertraline_data")?.asCompound()?.get("durability")
        val count = (tag?.asDouble() ?: tag?.asString()?.toDoubleOrNull() ?: max.toDouble()).toInt().coerceIn(0, max)
        // One moving dose is rendered separately. Only the stock left in the bottle is grouped.
        return if (bottleSize == null) count else when {
            count <= 1 -> 0
            (count - 1) * 3 <= max -> 1
            (count - 1) * 3 <= 2 * max -> 2
            else -> 3
        }
    }

    fun gauge(left: Double, max: Double): Int = when {
        left <= 0 -> 0
        max <= 0 -> 8
        else -> kotlin.math.ceil(left * 8 / max).toInt().coerceIn(1, 8)
    }

    fun update(id: String, item: ItemStack): Boolean {
        if (id == "akacandy_medkit") {
            val data = item.getItemTag()["sertraline_data"]?.asCompound() ?: return false
            fun value(key: String) = data[key]?.let { it.asDouble() ?: it.asString()?.toDoubleOrNull() }
            val level = gauge(value("durability") ?: return false, value("maxdurability") ?: return false)
            val key = if (level == 8) NamespacedKey("kangelitem", id)
                else NamespacedKey("kangelweapon", "medicinal/$id/held_$level")
            if (item.getData(io.papermc.paper.datacomponent.DataComponentTypes.ITEM_MODEL) == key) return false
            item.editMeta { it.itemModel = key }
            return true
        }
        if (id !in capacities) return false
        val n = count(id, item) ?: return false
        val model = if (n == capacities[id]) NamespacedKey("kangelitem", id)
            else NamespacedKey("kangelweapon", "medicinal/$id/held_$n")
        if (item.getData(io.papermc.paper.datacomponent.DataComponentTypes.ITEM_MODEL) == model) return false
        item.editMeta { it.itemModel = model }
        return true
    }
}

internal class MedicinalVariant(
    val family: String,
    val parts: Map<String, String>,
    val poseTrack: String?,
    val useTicks: Int?,
) {
    companion object {
        private val variants by lazy {
            val type = object : TypeToken<Map<String, MedicinalVariant>>() {}.type
            checkNotNull(javaClass.getResourceAsStream("/medkit/variants.json")).bufferedReader().use {
                Gson().fromJson<Map<String, MedicinalVariant>>(it, type)
            }
        }

        fun find(id: String?) = variants[id]
    }
}

/** Only the owner's inventory packet carries the animation. Never mutate the treatment item. */
internal class MedkitAnimation {
    private var discardTablet: (() -> Unit)? = null
    private var tablets: Int? = null
    private var ointmentLevel: Int? = null
    private var previewSource: ItemStack? = null
    private var previewStock: Int? = null
    private var previewId: String? = null
    private val dirty = java.util.concurrent.atomic.AtomicBoolean(true)
    private var previewSlot: Int? = null
    private var lockedSlot: Int? = null
    private var itemId: String? = null
    private var identified = false
    private var failed = false
    private var opening = 1.0
    private var interrupted = 0.0

    fun startPost(state: HealingState) {
        val progress = progress(state)
        if (state.phase == HealingPhase.PRE) opening = progress
        if (state.phase == HealingPhase.HEALING && state.phaseTicks > 0) interrupted = progress
    }

    private fun progress(state: HealingState): Double =
        1.0 - state.phaseTicks.coerceAtLeast(0).toDouble() / state.duration.coerceAtLeast(1)

    // Frames 0..100 open the kit, 101..201 form a closed treatment loop.
    private fun frame(state: HealingState): Int {
        val t = progress(state)
        return when (state.phase) {
            HealingPhase.PRE -> (100 * t).roundToInt()
            HealingPhase.HEALING -> 101 + (100 * t).roundToInt()
            HealingPhase.POST -> {
                val recovery = if (interrupted > 0) .25 else 0.0
                if (t < recovery) {
                    101 + (100 * (interrupted + (1 - interrupted) * t / recovery)).roundToInt()
                } else {
                    val remaining = opening * (1 - t) / (1 - recovery)
                    val openingFrame = (100 * remaining).roundToInt()
                    if (opening == 1.0 && (itemId == "mosoon_medkit" || itemId == "akacandy_medkit")) {
                        202 + (100 - openingFrame)
                    } else {
                        openingFrame
                    }
                }
            }
        }
    }

    fun render(player: Player, state: HealingState) {
        if (!identified) {
            itemId = Sertraline.api().getId(state.item)
            identified = true
        }
        val max = state.config.maxDurability
        val quarter = state.remainingDurability * 4.0
        val stock = when {
            itemId == "akacandy_medkit" -> TabletModel.gauge(state.remainingDurability, max)
            max <= 0 -> 4
            quarter <= max -> 1
            quarter <= max * 2 -> 2
            quarter <= max * 3 -> 3
            else -> 4
        }
        render(player, state.slot, itemId, frame(state), stock)
    }

    internal fun render(player: Player, slot: Int, id: String?, index: Int, kitStock: Int? = null) {
        if (failed) return
        try {
            if (previewSlot != slot) dirty.set(true)
            previewSlot = slot
            val variant = MedicinalVariant.find(id)
            val stock = if (variant?.family == "kit") kitStock else ointmentLevel ?: tablets
            val display = GunDisplayView.renderMedkit(player, index, variant, stock)
            val held = player.inventory.getItem(slot)
            val depleted = held == null || held.type.isAir || held.amount <= 0
            if (display) {
                val uuid = player.uniqueId
                if (displayPreviews.put(uuid, dirty) !== dirty) dirty.set(true)
                val invalidated = dirty.getAndSet(false)
                if (!invalidated && previewId == id && previewStock == stock && previewSource == held) return
                previewSource = held?.clone()
                previewStock = stock
                previewId = id
            } else {
                displayPreviews.remove(player.uniqueId, dirty)
                previewSource = null
            }
            if (depleted && (display || variant == null)) {
                send(player, slot, ItemStack.empty(), display)
                return
            }
            val preview = if (depleted) ItemStack(Material.PAPER) else checkNotNull(held).clone()
            preview.editMeta { meta ->
                if (depleted) {
                    meta.itemName(Component.empty())
                    meta.setHideTooltip(true)
                }
                meta.itemModel = NamespacedKey("kangelweapon", if (variant == null) "medkit_active" else "medicinal/$id/active")
                val data = meta.customModelDataComponent
                data.floats = stock?.let { n ->
                    listOf(index.toFloat(), (if (n == 0) 0 else (n - 1) % 14 + 1).toFloat(), n.toFloat())
                } ?: listOf(index.toFloat())
                data.flags = listOf(display, depleted)
                meta.setCustomModelDataComponent(data)
            }
            send(player, slot, preview, display)
        } catch (error: Exception) {
            failed = true
            stop(player)
            devLog { "[Medkit] 动画失败: ${error.message}" }
        }
    }

    fun stop(player: Player) {
        val slot = previewSlot ?: return
        displayPreviews.remove(player.uniqueId, dirty)
        previewSource = null
        previewSlot = null
        GunDisplayView.stopMedkit(player)
        runCatching { send(player, slot, player.inventory.getItem(slot) ?: ItemStack.empty()) }
            .onFailure { player.updateInventory() }
    }

    private fun send(player: Player, slot: Int, item: ItemStack, display: Boolean = false) {
        val packet = WrapperPlayServerSetPlayerInventory(slot, SpigotConversionUtil.fromBukkitItemStack(item))
        val manager = PacketEvents.getAPI().playerManager
        // Our own temporary slot override must not invalidate itself.
        if (display) manager.sendPacketSilently(player, packet) else manager.sendPacket(player, packet)
    }

    companion object {
        private val displayPreviews = java.util.concurrent.ConcurrentHashMap<java.util.UUID, java.util.concurrent.atomic.AtomicBoolean>()
        fun invalidatePreview(uuid: java.util.UUID) { displayPreviews[uuid]?.set(true) }
        fun forgetPreview(uuid: java.util.UUID) { displayPreviews.remove(uuid) }
        fun clearPreviews() { displayPreviews.clear() }

        private val playing = mutableMapOf<java.util.UUID, MedkitAnimation>()

        fun stopConsumable(player: Player) {
            val active = playing.remove(player.uniqueId) ?: return
            syncSprintFood(player)
            active.stop(player)
        }

        fun cancelByRightClick(player: Player) {
            val active = playing.remove(player.uniqueId) ?: return
            syncSprintFood(player)
            try {
                active.discardTablet?.invoke()
            } finally {
                active.stop(player)
            }
        }

        fun lockedConsumableSlot(uuid: java.util.UUID): Int? = playing[uuid]?.lockedSlot

        fun isPlayingConsumable(player: Player): Boolean = player.uniqueId in playing

        fun playConsumable(
            player: Player,
            id: String,
            heldAtStart: ItemStack? = null,
            discard: (() -> Unit)? = null,
            complete: (() -> Unit)? = null,
        ) {
            val variant = MedicinalVariant.find(id) ?: return
            if (variant.family == "kit" || HealingManager.isInHealingOrPost(player.uniqueId)) return
            val slot = player.inventory.heldItemSlot
            val world = player.world.uid
            val animation = MedkitAnimation()
            animation.tablets = TabletModel.count(id, heldAtStart ?: player.inventory.itemInMainHand)
            if (id == "6ch_vaseline" || id == "08fq_ointment") {
                val data = (heldAtStart ?: player.inventory.itemInMainHand)
                    .getItemTag()["sertraline_data"]?.asCompound()
                fun uses(key: String): Double? = data?.get(key)?.let { it.asDouble() ?: it.asString()?.toDoubleOrNull() }
                val capacity = uses("maxdurability") ?: 6.0
                val left = uses("durability") ?: capacity
                animation.ointmentLevel = when {
                    left <= 1 -> 1
                    left <= 2 -> 2
                    else -> 2 + kotlin.math.ceil(4 * (left - 2) / (capacity - 2).coerceAtLeast(1.0)).toInt().coerceIn(1, 4)
                }
            }
            // Only right-click medical uses reserve a slot. Vanilla consumption previews do not.
            if (heldAtStart != null) animation.lockedSlot = slot
            playing.put(player.uniqueId, animation)?.stop(player)
            syncSprintFood(player)
            val duration = getConsumableConfig(id)?.durationTicks ?: variant.useTicks ?: 60
            var frame = 0
            var remaining = heldAtStart?.clone()
            // Fast path for unchanged items. Only reconcile a rendering-only change, never
            // relax the comparison of durability, amount, custom data or other components.
            fun matches(held: ItemStack): Boolean {
                val expected = remaining ?: return false
                if (held == expected) return true
                if (heldAtStart == null || held.type != expected.type || held.amount != expected.amount ||
                    Sertraline.api().getId(held) != id) return false
                val normalized = held.clone()
                if (!TabletModel.normalizeUse(id, normalized) || normalized != expected) return false
                player.inventory.setItem(slot, normalized)
                return true
            }
            if (animation.tablets != null && heldAtStart != null && discard != null) {
                animation.discardTablet = {
                    if (player.isOnline && !player.isDead && player.world.uid == world &&
                        player.inventory.heldItemSlot == slot && matches(player.inventory.itemInMainHand)) {
                        discard()
                    }
                }
            }
            submit(delay = 1, period = 1) {
                if (playing[player.uniqueId] !== animation) {
                    cancel()
                    return@submit
                }
                val held = player.inventory.itemInMainHand
                if (remaining == null && (held.type.isAir || Sertraline.api().getId(held) == id)) {
                    remaining = held.clone()
                }
                if (!player.isOnline || player.isDead || player.world.uid != world ||
                    player.inventory.heldItemSlot != slot || !matches(held) ||
                    HealingManager.isInHealingOrPost(player.uniqueId)) {
                    if (player.isOnline && !player.isDead && player.world.uid == world &&
                        player.inventory.heldItemSlot == slot && !HealingManager.isInHealingOrPost(player.uniqueId)) {
                        player.sendActionBar(Component.text("手中物品已变化，已中止使用，未扣耐久"))
                        org.bukkit.Bukkit.getLogger().info("[ChoTenTech] Medical use interrupted: item changed, id=$id slot=$slot frame=$frame")
                    }
                    playing.remove(player.uniqueId)
                    syncSprintFood(player)
                    animation.stop(player)
                    cancel()
                } else if (frame >= duration - 1) {
                    playing.remove(player.uniqueId)
                    syncSprintFood(player)
                    try {
                        complete?.invoke()
                    } finally {
                        animation.stop(player)
                        cancel()
                    }
                } else {
                    val lastPose = (variant.useTicks ?: 60) - 1
                    val index = (frame.toDouble() * lastPose / (duration - 1).coerceAtLeast(1)).roundToInt()
                    animation.render(player, slot, id, index)
                    frame++
                }
            }
        }
    }
}
