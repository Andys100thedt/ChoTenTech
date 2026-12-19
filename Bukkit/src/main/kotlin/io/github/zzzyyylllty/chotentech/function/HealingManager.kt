package io.github.zzzyyylllty.chotentech.function

import io.github.zzzyyylllty.chotentech.listener.syncSprintFood
import io.github.zzzyyylllty.sertraline.Sertraline
import io.github.zzzyyylllty.chotentech.data.*
import io.github.zzzyyylllty.chotentech.function.body.BodyHealthManager
import io.github.zzzyyylllty.chotentech.function.bleedout.BleedoutManager
import io.github.zzzyyylllty.chotentech.function.surgery.SurgeryManager
import io.github.zzzyyylllty.chotentech.util.toComponent
import io.github.zzzyyylllty.sertraline.item.rebuildDisplay
import io.papermc.paper.dialog.Dialog
import io.papermc.paper.registry.data.dialog.ActionButton
import io.papermc.paper.registry.data.dialog.DialogBase
import io.papermc.paper.registry.data.dialog.action.DialogAction
import io.papermc.paper.registry.data.dialog.body.DialogBody
import io.papermc.paper.registry.data.dialog.type.DialogType
import net.kyori.adventure.text.event.ClickCallback
import org.bukkit.Bukkit
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack
import taboolib.common.LifeCycle
import taboolib.common.platform.Awake
import taboolib.common.platform.function.submit
import taboolib.common.platform.service.PlatformExecutor
import taboolib.module.nms.getItemTag
import java.util.UUID
import kotlin.math.abs
import kotlin.math.floor

// Keep the existing listener-facing phase API.
enum class HealingPhase { PRE, HEALING, POST }
enum class PostReason { COMPLETE, CANCELLED, ITEM_LOST }

object HealingManager {
    data class HealingState(
        val config: HealConfig,
        val item: ItemStack,
        val slot: Int,
        val profile: PlayerData,
        val partId: String?,
        var totalHealed: Double = 0.0,
        var phase: HealingPhase = HealingPhase.PRE,
        var phaseTicks: Int = 0,
        var duration: Int = phaseTicks,
        var postReason: PostReason = PostReason.COMPLETE
    ) {
        internal var remainingDurability = config.durability
        internal val animation = MedkitAnimation()
    }
    private val states = mutableMapOf<UUID, HealingState>()
    private var task: PlatformExecutor.PlatformTask? = null
    fun isHealing(uuid: UUID) = states[uuid]?.phase?.let { it != HealingPhase.POST } ?: false
    fun isInHealingOrPost(uuid: UUID) = uuid in states
    fun getState(uuid: UUID) = states[uuid]

    private fun durability(item: ItemStack): Double {
        val raw = item.getItemTag()["sertraline_data"]?.asCompound()?.get("durability") ?: return 0.0
        val value = raw.asDouble() ?: raw.asString()?.toDoubleOrNull() ?: 0.0
        // NBT ints are read back as 3 decimals; healing must spend and keep fractional durability.
        return if (value == floor(value)) raw.asInt().toDouble() else value
    }
    private fun setDurability(item: ItemStack, value: Double, player: Player) {
        if (value <= 0.000001) { item.amount = 0; return }
        val tag = item.getItemTag()
        tag["sertraline_data"]?.asCompound()?.put("durability", value)
        tag.saveTo(item)
        item.rebuildDisplay(player)
        if (Sertraline.api().getId(item) == "akacandy_medkit") TabletModel.update("akacandy_medkit", item)
    }

    fun enter(player: Player, config: HealConfig, item: ItemStack) {
        if (isInHealingOrPost(player.uniqueId) || BleedoutManager.isDowned(player.uniqueId) ||
            SurgeryManager.isInSurgeryOrPost(player.uniqueId)) return
        val data = player.getData() ?: return
        val body = data.bodyHealth
        BodyHealthManager.syncMaxima(player, body)
        val slot = player.inventory.heldItemSlot
        val snapshot = item.clone()
        fun button(label: String, part: String?, quick: Boolean = false): ActionButton =
            ActionButton.builder(label.toComponent()).width(220).action(DialogAction.customClick({ _, audience ->
                if (audience == player) submit {
                    if (!player.isOnline || player.getData() !== data || player.inventory.heldItemSlot != slot ||
                        player.inventory.itemInMainHand != snapshot || BleedoutManager.isDowned(player.uniqueId)) return@submit
                    val selected = if (quick) {
                        val remaining = durability(player.inventory.itemInMainHand)
                        (body.quickTreatmentPart()?.takeIf { BodyTreatment.canTreat(it, remaining, 0.0, config) }
                            ?: body.parts.values.firstOrNull { BodyTreatment.canTreat(it, remaining, 0.0, config) })?.id
                    } else part
                    begin(player, config, player.inventory.itemInMainHand, selected)
                }
            }, ClickCallback.Options.builder().uses(1).build())).build()
        val buttons = mutableListOf<ActionButton>()
        for (part in body.parts.values) {
            val effects = part.effects.keys.joinToString("、")
            val state = if (part.destroyed) "损毁，无法治疗" else effects.ifEmpty { "正常" }
            val label = "${BodyParts.names[part.id]} ${num(part.toughness)}/${num(part.maxToughness)} $state"
            buttons += button(label, part.id)
        }
        buttons += button("快速治疗受损部位", null, true)
        player.showDialog(Dialog.create { factory -> factory.empty().apply {
            base(DialogBase.builder("选择医疗部位".toComponent()).pause(false).canCloseWithEscape(true)
                .afterAction(DialogBase.DialogAfterAction.CLOSE)
                .body(listOf(
                    DialogBody.plainMessage("结算顺序：先恢复所选部位韧性，再逐个处理可负担的伤势。".toComponent()),
                    DialogBody.plainMessage("每项伤势单独占一轮，扣除对应耐久，不占韧性治疗量。".toComponent()),
                )).build())
            type(DialogType.multiAction(buttons, null, 2))
        } })
    }

    private fun num(value: Double): String =
        if (value == Math.floor(value) && abs(value) < 1e15) value.toLong().toString() else "%.1f".format(value)

    private fun begin(player: Player, config: HealConfig, item: ItemStack, partId: String?) {
        if (isInHealingOrPost(player.uniqueId) || BleedoutManager.isDowned(player.uniqueId) ||
            SurgeryManager.isInSurgeryOrPost(player.uniqueId)) return
        val data = player.getData() ?: return
        val part = partId?.let { data.bodyHealth.parts[it] }
        if (part == null) {
            player.sendActionBar("<#EFDF8F>没有可治疗的部位".toComponent()); return
        }
        if (part.destroyed) {
            player.sendActionBar("<#E08A98>损毁肢体不能接受常规治疗".toComponent()); return
        }
        val canRemove = part.effects.keys.any { it in config.removeDebuff }
        val canRepair = part.percentage < 1 && config.maxHeal > 0 && config.healSpeed > 0
        if (!canRemove && !canRepair) {
            // 「没有可移除伤势 / 韧性已满」很常见，直接说清楚，别让人以为是物品坏了。
            player.sendActionBar("<#EFDF8F>该部位没有可治疗项目".toComponent())
            return
        }
        val remaining = durability(item)
        if (remaining <= 0) {
            // 之前这里是静默 return：玩家已经开过弹窗、选过部位，点完什么都不会发生。
            player.sendActionBar("<#E08A98>医疗包耐久已耗尽，无法使用".toComponent())
            return
        }
        if (!BodyTreatment.canTreat(part, remaining, 0.0, config)) {
            player.sendActionBar("<#E08A98>医疗包耐久不足以处理该部位伤势".toComponent())
            return
        }
        val slot = player.inventory.heldItemSlot
        val useItem = item.clone().apply { amount = 1 }
        // Exclude the selected slot while returning the rest; addItem would merge it back
        // into the unit being used and make the whole stack share durability again.
        if (item.amount > 1) {
            val remaining = item.clone().apply { amount = item.amount - 1 }
            for (index in 0 until player.inventory.storageContents.size) {
                if (index == slot || remaining.amount <= 0) continue
                val existing = player.inventory.getItem(index) ?: continue
                if (!existing.isSimilar(remaining)) continue
                val added = minOf(remaining.amount, (existing.maxStackSize - existing.amount).coerceAtLeast(0))
                existing.amount += added
                remaining.amount -= added
                player.inventory.setItem(index, existing)
            }
            for (index in 0 until player.inventory.storageContents.size) {
                if (index == slot || remaining.amount <= 0) continue
                if (player.inventory.getItem(index)?.type?.isAir == false) continue
                val placed = remaining.clone().apply { amount = minOf(remaining.amount, maxStackSize) }
                player.inventory.setItem(index, placed)
                remaining.amount -= placed.amount
            }
            if (remaining.amount > 0) player.world.dropItemNaturally(player.location, remaining)
        }
        player.isSprinting = false
        MedkitAnimation.stopConsumable(player)
        player.inventory.setItem(slot, useItem)
        val state = HealingState(config, useItem.clone(), slot, data, partId, phaseTicks = ticks(config.preTime))
        state.remainingDurability = remaining
        states[player.uniqueId] = state
        syncSprintFood(player)
        state.animation.render(player, state)
        // 理疗经验：SkillManager 里那套按物品分类给经验的实现原本没有任何调用点，
        // 注释还写着「由 HealingManager.enter 调用」。放在 begin 而不是 enter，
        // 是为了避免玩家反复开关弹窗刷经验。
        SkillManager.givePhysiotherapyXp(player, useItem)
        config.soundPre.play(player)
    }

    fun cancel(player: Player, reason: PostReason) {
        states[player.uniqueId]?.takeIf { it.phase != HealingPhase.POST }?.let { post(player, it, reason) }
    }
    private fun post(player: Player, state: HealingState, reason: PostReason) {
        state.animation.startPost(state)
        state.phase = HealingPhase.POST
        state.postReason = reason
        state.duration = ticks(state.config.postTime)
        state.phaseTicks = state.duration
        when (reason) {
            PostReason.COMPLETE -> state.config.soundComplete.play(player)
            PostReason.CANCELLED -> state.config.soundCancel.play(player)
            PostReason.ITEM_LOST -> state.config.soundExhaust.play(player)
        }
    }

    private fun ticks(seconds: Double) = (seconds * 20).toInt().coerceAtLeast(0)

    @Awake(LifeCycle.ACTIVE)
    fun startHealingTick() { task = submit(period = 1) { tick() } }
    @Awake(LifeCycle.DISABLE)
    fun stopHealingTick() {
        task?.cancel()
        states.keys.toList().forEach { cleanup(it) }
    }
    private fun cleanup(uuid: UUID) {
        val state = states.remove(uuid) ?: return
        Bukkit.getPlayer(uuid)?.let {
            syncSprintFood(it)
            state.animation.stop(it)
        }
    }
    private fun tick() {
        for ((uuid, state) in states.toMap()) {
            // 单个玩家出错不能打断整轮：treat 里会碰 NBT / 属性同步 / 音效，
            // 一次异常会让当轮剩余玩家的治疗全部漏结算。
            try {
                val player = Bukkit.getPlayer(uuid)
                if (player == null || player.isDead || player.getData() !== state.profile) { cleanup(uuid); continue }
                if (player.isSprinting) player.isSprinting = false
                val held = player.inventory.itemInMainHand
                val sameSlot = player.inventory.heldItemSlot == state.slot
                val sameItem = sameSlot && held == state.item
                if (state.phase == HealingPhase.POST) {
                    state.phaseTicks--
                } else if (!sameItem || held.amount <= 0) {
                    post(player, state, PostReason.ITEM_LOST)
                } else if (BleedoutManager.isDowned(uuid)) {
                    post(player, state, PostReason.CANCELLED)
                } else if (--state.phaseTicks <= 0) {
                    if (state.phase == HealingPhase.PRE) {
                        state.phase = HealingPhase.HEALING
                        state.config.soundStart.play(player)
                    } else {
                        treat(player, state, held)
                        if (held.amount <= 0) state.item.amount = 0 else state.item.itemMeta = held.itemMeta
                    }
                    if (state.phase == HealingPhase.HEALING) {
                        state.duration = ticks(state.config.perTime).coerceAtLeast(1)
                        state.phaseTicks = state.duration
                    }
                }
                if (state.phase == HealingPhase.POST && state.phaseTicks <= 0) {
                    cleanup(uuid)
                    state.config.soundEnd.play(player)
                } else if (sameItem || (sameSlot && state.item.amount == 0 && held.type.isAir)) {
                    state.animation.render(player, state)
                } else {
                    state.animation.stop(player)
                }
            } catch (e: Exception) {
                cleanup(uuid)
                io.github.zzzyyylllty.chotentech.util.devLog("[Medkit] 治疗 tick 异常（$uuid）: ${e.message}")
            }
        }
    }

    private fun treat(player: Player, state: HealingState, held: ItemStack) {
        val config = state.config
        val body = state.profile.bodyHealth
        val part = state.partId?.let { body.parts[it] }
        if (part == null || part.destroyed) { post(player, state, PostReason.CANCELLED); return }
        val available = durability(held)
        if (available <= 0) { post(player, state, PostReason.ITEM_LOST); return }
        val result = BodyTreatment.apply(body, state.partId, available, state.totalHealed,
            config.maxHeal, config.healSpeed, config.healRate, config.removeDebuff)
        val dur = result.durability
        val changed = result.changed
        state.totalHealed += result.treated
        BodyHealthManager.syncPenalties(player, body)
        if (changed) {
            state.remainingDurability = dur
            setDurability(held, dur, player)
            state.profile.customHunger = (state.profile.customHunger - config.costFood).coerceAtLeast(0.0)
            state.profile.sanity = (state.profile.sanity - config.costSan).coerceAtLeast(0.0)
            config.soundHeal.play(player)
        }
        val done = !changed || !BodyTreatment.canTreat(part, dur, state.totalHealed, config)
        when {
            dur <= 1e-9 -> post(player, state, PostReason.ITEM_LOST)
            // blocked 只可能来自「想移除的伤势付不起耐久」，不能当成正常完成悄悄收尾。
            done && part.effects.keys.any { it in config.removeDebuff } -> {
                player.sendActionBar("<#E08A98>耐久不足，未能移除该伤势".toComponent())
                post(player, state, PostReason.COMPLETE)
            }
            done -> post(player, state, PostReason.COMPLETE)
            else -> player.sendActionBar("<#84D1CB>治疗中 <#A9B4C3>耐久 ${"%.1f".format(dur)}，已治疗 ${"%.1f".format(state.totalHealed)}/${config.maxHeal}".toComponent())
        }
    }
}
