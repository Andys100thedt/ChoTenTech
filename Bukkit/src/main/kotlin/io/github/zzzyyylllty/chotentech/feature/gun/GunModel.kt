package io.github.zzzyyylllty.chotentech.feature.gun

import io.papermc.paper.datacomponent.DataComponentTypes
import io.github.zzzyyylllty.chotentech.util.devLog
import org.bukkit.Bukkit
import org.bukkit.FluidCollisionMode
import org.bukkit.NamespacedKey
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack
import taboolib.module.nms.ItemTag
import taboolib.module.nms.getItemTag
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 枪械的**多状态模型**（参考 WeaponMechanics 的 weapon state 做法）。
 *
 * YAML 里 `model:` 段的每个键就是一个状态，`modelAdapter` 会把它们原样写进
 * `sertraline_data.model`；这里负责在运行时把「当前状态」对应的模型刷到物品上。
 *
 * ### 状态优先级（高 → 低）
 * ```
 * reload / bolt  （读条中：换弹、拉栓、排障、压弹）
 *   > jammed     （卡壳）
 *   > blocked    （前方被方块挡住 → 收枪）
 *   > shoot      （开火后短暂 2 tick 的枪口模型）
 *   > aiming     （瞄准）
 *   > general    （常态）
 * ```
 * 某个状态在 YAML 里没配时，按 [State.fallbacks] 逐级回退，最终回退到 `general`；
 * 全都没配就完全不碰模型（保持物品原样，不写坏数据）。
 *
 * 取值约定与 [io.github.zzzyyylllty.chotentech.feature.gun.item.modelAdapter] 一致：
 * - 纯数字 → `custom_model_data`
 * - `namespace:path` → `item_model` 组件（1.21.4+，旧版本自动跳过）
 * - AR-556 示例用同一个命名映射，另写 `custom_model_data` 的姿势和弹匣属性。
 */
object GunModel {

    enum class State(val key: String, val fallbacks: List<String>) {
        GENERAL("general", emptyList()),
        AIMING("aiming", listOf("general")),
        SHOOT("shoot", listOf("aiming", "general")),
        BLOCKED("blocked", listOf("general")),
        JAMMED("jammed", listOf("blocked", "general")),
        RELOAD("reload", listOf("general")),
        BOLT("bolt", listOf("reload", "general")),
        REMOVE_MAG("remove_mag", listOf("general")),
        FIX("fix", listOf("general")),
        FIX_JAMMED("fix_jammed", listOf("fix", "general")),
        INSPECT("inspect", listOf("aiming", "general")),
        DRAW("draw", listOf("general")),
    }

    data class Appearance(
        val state: State,
        val pose: Int = 0,
        val magazine: String? = null,
        val incomingMagazine: String = "none",
        val aimedShot: Boolean = false,
        val displayActive: Boolean = false,
    ) {
        val renderState: String get() = if (aimedShot) "shoot_aiming" else state.key
    }

    internal const val AR556_ID = "ar_556_rifle"
    internal enum class InputPose { AIM, SHOT, TIMED_ACTION }
    private const val AR556_MODEL = "kangelweapon:ar_556"
    private val drawStandby = Appearance(State.DRAW, pose = -1)
    private val displayStandby = Appearance(State.GENERAL, displayActive = true)
    private const val WALL_LAST_POSE = 40
    private const val WALL_LOWER_STEP = 5 // 8 ticks from ready to lowered.
    private const val WALL_RAISE_STEP = 2 // 20 ticks from lowered to ready.
    private const val ACTION_LAST_POSE = 192
    private const val LEGACY_ACTION_LAST_POSE = 96f
    private const val JAM_LAST_POSE = 5
    internal const val ADS_LAST_POSE = 5
    internal const val SHOT_POSES = 4

    /** 开火后保持 `shoot` 模型的 tick 数。 */
    private const val SHOOT_LINGER_TICKS = 2L

    /** 枪口前方多长的距离被方块占住就判定为「收枪」。 */
    private const val BLOCK_DISTANCE = 1.2

    /**
     * 普通枪械的模型射线检测间隔。AR-556 的收枪姿势每 tick 更新。
     *
     * 只影响**模型表现**（最多晚 2 tick 切到 blocked）；开火闸门 [GunShoot] 调的
     * [isMuzzleBlocked] 仍是实时射线，不会因为缓存从墙里打出子弹。
     */
    const val MUZZLE_CHECK_INTERVAL = 3

    /** 清除缓存（不写物品；需要把模型写回 general 时用 [release]）。 */
    fun forget(player: Player) {
        PlayerGunSessions.peek(player)?.appliedModel = null
    }

    /** 全局清缓存（重载 / 关服）。缓存都在会话里，会话表清掉即可；保留此入口供调用方统一调用。 */
    fun clear() {
        for (session in PlayerGunSessions.all()) session.appliedModel = null
    }

    /**
     * 计算并应用当前应有的模型状态和姿势。
     *
     * 由 [GunStateManager] 的 1 tick 循环调用，只在状态变化时才改物品（改 [frame] 的物品并标脏，
     * 由 tick 末尾统一写回主手）。
     */
    fun tick(player: Player, session: PlayerGunSession, frame: HeldFrame) {
        updateMuzzleCheck(player, session, frame.gun.id == AR556_ID)
        val action = GunAction.snapshot(player)
        val state = desiredState(session, frame.gunState, action)
        val desired = if (frame.gun.id == AR556_ID) {
            val appearance = ar556Appearance(session, frame.gunState, state, action)
            renderAr556(player, session, frame.item, appearance)
        } else {
            GunDisplayView.stop(player)
            Appearance(state)
        }
        // 本 tick 内有人绕过帧直接改了主手模型（例如 tick 中自动退出瞄准走 [applyModel]）：
        // 帧里的物品是 tick 开头的副本，flush 会把那次改动盖掉，所以这里必须对帧再写一次。
        if (session.appliedModel == desired && session.appliedModel == frame.modelAtStart) return
        session.appliedModel = desired
        if (applyModelTo(frame.item, desired)) frame.markDirty()
    }

    private fun renderAr556(player: Player, session: PlayerGunSession, item: ItemStack, appearance: Appearance): Appearance {
        val eligible = session.displayEligible ?: (readModels(item)?.get(State.GENERAL.key) == AR556_MODEL)
            .also { session.displayEligible = it }
        if (!eligible || !GunDisplayView.render(player, appearance)) return appearance
        return Appearance(State.GENERAL, magazine = appearance.magazine, displayActive = true)
    }

    /** Publish a confirmed input's first pose on the main thread, before the inventory tick. */
    internal fun pushFirstPose(player: Player, input: InputPose) {
        try {
            val session = PlayerGunSessions.peek(player) ?: return
            val inventory = player.inventory
            val item = inventory.itemInMainHand
            if (GunRegistry.gunOf(item)?.id != AR556_ID || readModels(item)?.get(State.GENERAL.key) != AR556_MODEL) return
            val gunState = GunInstance.read(item) ?: return
            if (input == InputPose.TIMED_ACTION && GunAim.isAds(player) && GunAim.actionBlocksAds(player)) {
                GunAim.setAds(player, false)
            }
            val runtime = session.state
            val action = GunAction.snapshot(player)
            val tick = Bukkit.getCurrentTick()
            session.muzzleBlocked = input != InputPose.SHOT && isMuzzleBlocked(player)
            if (session.muzzleBlocked || session.wallPose > 0) return
            val state = desiredState(session, gunState, action)
            if (input == InputPose.AIM && state == State.AIMING && action == null) {
                session.adsPose = session.adsPose.coerceAtLeast(1)
                session.firstAimPoseTick = tick
            }
            val appearance = ar556Appearance(session, gunState, state, action, advance = false)
            val desired = renderAr556(player, session, item, appearance)
            if (applyAr556Model(item, desired)) {
                // CraftInventoryPlayer sends the changed hotbar slot synchronously here.
                inventory.setItemInMainHand(item)
                session.appliedModel = desired
            }
            if (input == InputPose.SHOT && appearance.state == State.SHOOT && runtime != null) {
                session.firstShotPoseTick = tick
                runtime.shotModelTicks = SHOT_POSES - 1
            }
        } catch (e: Exception) {
            devLog { "[Gun] 即时模型更新失败: ${e.message}" }
        }
    }

    private fun ar556Appearance(
        session: PlayerGunSession,
        gunState: GunState,
        state: State,
        action: GunAction.ActionSnapshot?,
        advance: Boolean = true,
    ): Appearance {
        val jammed = gunState.jam > 0
        val magazine = magazineModel(gunState.mag)
        val runtime = session.state
        val aiming = runtime?.ads == true
        val tick = Bukkit.getCurrentTick()
        val firstShot = session.firstShotPoseTick == tick
        val shotTicks = if (firstShot) SHOT_POSES else runtime?.shotModelTicks ?: 0
        if (advance) {
            val wallStep = if (session.muzzleBlocked) WALL_LOWER_STEP else -WALL_RAISE_STEP
            session.wallPose = (session.wallPose + wallStep).coerceIn(0, WALL_LAST_POSE)
            session.jamPose = if (jammed) (session.jamPose + 1).coerceAtMost(JAM_LAST_POSE) else 0
            if (session.firstAimPoseTick != tick) {
                val aimStep = if (aiming && !session.muzzleBlocked) 1 else -1
                session.adsPose = (session.adsPose + aimStep).coerceIn(0, ADS_LAST_POSE)
            }
            if (!firstShot && runtime != null && shotTicks > 0) runtime.shotModelTicks = shotTicks - 1
        }
        // Keep the wall drop in front of all poses, including long actions that
        // can continue while the gun is out of the first-person view.
        if (session.wallPose > 0) return Appearance(State.BLOCKED, session.wallPose, magazine)

        if (action != null) {
            val timedState = when (action.type) {
                GunAction.ActionType.RELOAD, GunAction.ActionType.RELOAD_FAST ->
                    State.RELOAD.takeIf { action.incomingMagazine != null }
                GunAction.ActionType.REMOVE_MAG -> State.REMOVE_MAG
                GunAction.ActionType.BOLT -> State.BOLT
                GunAction.ActionType.FIX -> if (jammed) State.FIX_JAMMED else State.FIX
                GunAction.ActionType.INSPECT_MAG, GunAction.ActionType.INSPECT_CHAMBER -> State.INSPECT
                else -> null
            }
            if (timedState != null) {
                val progress = maxOf(action.progress, action.firstPoseProgress)
                val pose = (progress * ACTION_LAST_POSE).roundToInt().coerceIn(0, ACTION_LAST_POSE)
                return Appearance(timedState, pose, magazine, magazineModel(action.incomingMagazine.orEmpty()))
            }
        }
        return when {
            state == State.DRAW && runtime != null -> {
                val total = runtime.drawTotalTicks.coerceAtLeast(1)
                val pose = ((1.0 - runtime.drawTicks.toDouble() / total) * ACTION_LAST_POSE).roundToInt()
                Appearance(State.DRAW, pose.coerceIn(0, ACTION_LAST_POSE), magazine)
            }
            shotTicks > 0 && (state in wallReturnStates || state == State.JAMMED && shotTicks == SHOT_POSES) ->
                Appearance(State.SHOOT, SHOT_POSES - shotTicks, magazine, aimedShot = aiming)
            state == State.JAMMED -> Appearance(State.JAMMED, session.jamPose, magazine)
            session.adsPose > 0 && state in wallReturnStates -> Appearance(State.AIMING, session.adsPose, magazine)
            state == State.SHOOT -> Appearance(State.GENERAL, magazine = magazine)
            else -> Appearance(state, magazine = magazine)
        }
    }

    /**
     * 按当前输入/环境算出目标状态（顺序即优先级）。
     */
    private fun desiredState(
        session: PlayerGunSession,
        gunState: GunState,
        action: GunAction.ActionSnapshot?,
    ): State {
        val runtime = session.state
        // 出枪读条期间用 draw 模型（enemy 一眼能看出还在掏枪）。
        // `State.DRAW` 以前只在枚举与 fallback 里存在、永远没人返回，属于死状态。
        if (runtime != null && runtime.drawTicks > 0) return State.DRAW

        if (action != null) {
            return when (action.type) {
                GunAction.ActionType.BOLT -> State.BOLT
                GunAction.ActionType.RELOAD, GunAction.ActionType.RELOAD_FAST -> State.RELOAD
                // 检视类动作按「举枪细看」表现，不要再和换弹混用同一个模型：
                // 切模式只有 0.2 秒，套 reload 模型会让枪每切一次模式都抖一下。
                GunAction.ActionType.INSPECT_MAG, GunAction.ActionType.INSPECT_CHAMBER -> State.AIMING
                GunAction.ActionType.FIX,
                GunAction.ActionType.INSERT_AMMO,
                GunAction.ActionType.REMOVE_AMMO,
                GunAction.ActionType.REMOVE_MAG,
                GunAction.ActionType.FIRE_MODE -> State.GENERAL
            }
        }
        if (gunState.jam >= 1) return State.JAMMED
        if (session.muzzleBlocked) return State.BLOCKED
        // 用墙钟判断「开火后的 2 tick 残留」：世界 tick 在 /tick freeze 下不走，
        // 会让模型永远卡在 shoot 状态。
        if (runtime != null && runtime.lastShotMs > 0L &&
            System.currentTimeMillis() - runtime.lastShotMs <= SHOOT_LINGER_TICKS * 50L
        ) {
            return State.SHOOT
        }
        if (runtime?.ads == true) return State.AIMING
        return State.GENERAL
    }

    private val wallReturnStates = setOf(State.GENERAL, State.SHOOT, State.AIMING)
    private val sampledActionStates = setOf(
        State.RELOAD, State.REMOVE_MAG, State.BOLT, State.FIX, State.FIX_JAMMED, State.INSPECT, State.DRAW,
    )

    private fun updateMuzzleCheck(player: Player, session: PlayerGunSession, everyTick: Boolean) {
        if (everyTick || session.muzzleCountdown <= 0) {
            session.muzzleBlocked = isMuzzleBlocked(player)
            session.muzzleCountdown = MUZZLE_CHECK_INTERVAL
        }
        session.muzzleCountdown--
    }

    /**
     * 枪口前方是否被方块挡住（「前方有方块挡住时收枪」）。
     *
     * 用视线射线前 [BLOCK_DISTANCE] 格检测，命中实体方块即视为挡住。
     */
    fun isMuzzleBlocked(player: Player): Boolean {
        return try {
            val eye = player.eyeLocation
            val direction = eye.direction.clone()
            val hit = player.world.rayTraceBlocks(eye, direction, BLOCK_DISTANCE, FluidCollisionMode.NEVER, true)
            hit?.hitBlock?.type?.isSolid == true
        } catch (_: Exception) {
            false
        }
    }

    /** 把某个状态的模型写到主手物品上（按 fallback 链取值），并立即写回主手。 */
    fun applyModel(player: Player, state: State) {
        try {
            val item = player.inventory.itemInMainHand
            if (item.type.isAir) return
            // 主手已经不是枪（枪被拖走后 tick 里自动退出瞄准会走到这里）：
            // 别把 general 模型写到别的 Sertraline 物品上，也别记一个不属于任何枪的已应用状态
            val gun = GunRegistry.gunOf(item) ?: return
            // AR-556 的状态和进度必须由同一个 tick 一起写入，避免瞄准切换覆盖动画。
            if (gun.id == AR556_ID && readModels(item)?.get(State.GENERAL.key) == AR556_MODEL) return
            // 记下已应用状态：下一 tick 的 [tick] 不会再重复写一次同样的模型
            val appearance = Appearance(state)
            PlayerGunSessions.peek(player)?.appliedModel = appearance
            if (!applyModelTo(item, appearance)) return
            player.inventory.setItemInMainHand(item)
        } catch (_: Exception) {
            // 模型切换失败不影响射击
        }
    }

    /** 只改物品、不写回背包；返回 true = 物品确实被改了。 */
    private fun applyModelTo(item: ItemStack, appearance: Appearance): Boolean {
        return try {
            if (item.type.isAir) return false
            val models = readModels(item) ?: return false
            if (models[State.GENERAL.key] == AR556_MODEL) return applyAr556Model(item, appearance)
            val raw = pickModel(models, appearance.state) ?: return false
            // 回退后实际是同一个模型（例如没配 shoot / draw，回退到 general）就不改物品：
            // 否则全自动每发都会「shoot → general」重写两次主手，白发整物品同步包。
            if (isCurrentModel(item, raw)) return false
            writeModel(item, raw)
        } catch (_: Exception) {
            false
        }
    }

    private fun magazineModel(id: String): String = when (id) {
        "" -> "none"
        "mag_ar_556_60" -> "ext"
        else -> "std"
    }

    private fun applyAr556Model(item: ItemStack, appearance: Appearance): Boolean {
        val magazine = appearance.magazine ?: magazineModel(GunInstance.read(item)?.mag.orEmpty())
        // 资源包先按状态分支，再用 floats[0] 选姿势。两种弹匣分别走 strings[1] 和 strings[2]。
        val strings = listOf(appearance.renderState, magazine, appearance.incomingMagazine)
        val pose = if (appearance.state in sampledActionStates) {
            appearance.pose * (LEGACY_ACTION_LAST_POSE / ACTION_LAST_POSE)
        } else {
            appearance.pose.toFloat()
        }
        val floats = listOf(pose)
        val flags = if (appearance.displayActive) listOf(true) else emptyList()
        // The display drives animation independently. Check the actual held components
        // before allocating ItemMeta, including immediate input and hotbar changes.
        if (appearance.displayActive && hasAr556ItemModel(item)) {
            val current = item.getData(DataComponentTypes.CUSTOM_MODEL_DATA)
            if (current != null && current.strings() == strings && current.floats() == floats && current.flags() == flags) return false
        }
        val meta = item.itemMeta ?: return false
        val data = meta.customModelDataComponent
        if (meta.itemModel == ar556ModelKey && data.strings == strings && data.floats == floats && data.flags == flags) return false
        meta.itemModel = ar556ModelKey
        data.strings = strings
        data.floats = floats
        data.flags = flags
        meta.setCustomModelDataComponent(data)
        item.itemMeta = meta
        return true
    }

    private val ar556ModelKey = NamespacedKey("kangelweapon", "ar_556")

    /** The client selects its local hotbar stack before the server receives the slot event. */
    internal fun prepareHotbar(player: Player, display: Boolean) {
        val inventory = player.inventory
        val standby = if (display) displayStandby else drawStandby
        for (slot in 0..8) {
            if (slot == inventory.heldItemSlot) continue
            val item = inventory.getItem(slot) ?: continue
            if (item.type.isAir || (!display && !hasAr556ItemModel(item)) || preparedAppearance(item) == standby) continue
            if (readModels(item)?.get(State.GENERAL.key) != AR556_MODEL) continue
            if (applyAr556Model(item, standby)) inventory.setItem(slot, item)
        }
        val offhand = inventory.itemInOffHand
        if (clearPreparation(offhand)) inventory.setItemInOffHand(offhand)
    }

    internal fun clearPreparedModels(player: Player) {
        val inventory = player.inventory
        for (slot in 0 until inventory.size) {
            val item = inventory.getItem(slot) ?: continue
            if (clearPreparation(item)) inventory.setItem(slot, item)
        }
        val cursor = player.itemOnCursor
        if (clearPreparation(cursor)) player.setItemOnCursor(cursor)
    }

    private fun hasAr556ItemModel(item: ItemStack): Boolean =
        item.getData(DataComponentTypes.ITEM_MODEL)?.asString() == AR556_MODEL

    private fun preparedAppearance(item: ItemStack): Appearance? {
        if (!hasAr556ItemModel(item)) return null
        val data = item.getData(DataComponentTypes.CUSTOM_MODEL_DATA) ?: return null
        if (data.flags().firstOrNull() == true) return displayStandby
        // The negative range value selects the fallback (draw frame zero) until the slot is selected.
        if (data.strings().firstOrNull() == State.DRAW.key && (data.floats().firstOrNull() ?: 0f) < 0f) return drawStandby
        return null
    }

    private fun clearPreparation(item: ItemStack): Boolean =
        preparedAppearance(item) != null && applyAr556Model(item, Appearance(State.GENERAL))

    /** Publish the draw pose while the slot event still points at the previous server-side item. */
    internal fun showHotbarSelection(player: Player, slot: Int, drawing: Boolean) {
        val session = PlayerGunSessions.peek(player) ?: return
        val inventory = player.inventory
        val item = inventory.getItem(slot) ?: return
        if (readModels(item)?.get(State.GENERAL.key) != AR556_MODEL) return
        val gunState = GunInstance.read(item) ?: return
        val blocked = isMuzzleBlocked(player)
        session.muzzleBlocked = blocked
        if (blocked) session.wallPose = WALL_LAST_POSE
        val state = when {
            blocked -> State.BLOCKED
            drawing -> State.DRAW
            else -> State.GENERAL
        }
        val appearance = Appearance(state, pose = session.wallPose, magazine = magazineModel(gunState.mag))
        val desired = renderAr556(player, session, item, appearance)
        if (applyAr556Model(item, desired)) inventory.setItem(slot, item)
        session.appliedModel = desired
    }

    /**
     * 枪离手（切栏 / 背包里换走 / 死亡 / 换世界 / 退出瞄准且没有状态）时，
     * 把**那把枪**写回 `general` 模型并清掉缓存。
     *
     * 以前这里只 forget 缓存，枪会带着 aiming / reload / shoot / blocked 模型留在背包或掉落物上。
     *
     * 定位那把枪：主手实例 ID 与会话里记的身份一致 → 直接改主手；
     * 否则（已被拖到背包别处 / 光标上）按实例 ID 在背包与光标里找。找不到就算了（已经离开玩家）。
     */
    fun release(player: Player, stowDisplay: Boolean = false, switchingHotbar: Boolean = false) {
        if (stowDisplay) GunDisplayView.stow(player) else GunDisplayView.stop(player)
        val session = PlayerGunSessions.peek(player) ?: return
        val applied = session.appliedModel
        session.appliedModel = null
        session.displayEligible = null
        session.wallPose = 0
        session.jamPose = 0
        session.adsPose = 0
        session.firstAimPoseTick = null
        session.firstShotPoseTick = null
        session.muzzleCountdown = 0
        session.muzzleBlocked = false
        if (!switchingHotbar && (applied == null || (applied.state == State.GENERAL && !applied.displayActive))) return
        val general = Appearance(State.GENERAL)
        val identity = session.identity
        try {
            val main = player.inventory.itemInMainHand
            if (matches(main, identity)) {
                val leaving = if (switchingHotbar && readModels(main)?.get(State.GENERAL.key) == AR556_MODEL) {
                    if (GunDisplayView.canPrepareHotbar(player)) displayStandby else drawStandby
                } else {
                    general
                }
                if (applyModelTo(main, leaving)) player.inventory.setItemInMainHand(main)
                return
            }
            if (identity == null || identity.instanceId.isEmpty()) return
            val inventory = player.inventory
            for (slot in 0 until inventory.size) {
                val item = inventory.getItem(slot) ?: continue
                if (!matches(item, identity)) continue
                if (applyModelTo(item, general)) inventory.setItem(slot, item)
                return
            }
            val cursor = player.itemOnCursor
            if (matches(cursor, identity) && applyModelTo(cursor, general)) {
                player.setItemOnCursor(cursor)
            }
        } catch (_: Exception) {
            // 复位失败不影响后续流程
        }
    }

    /**
     * 把单个物品的模型写回 `general`（死亡掉落物用：物品已经不在背包里）。
     *
     * @return true = 物品被改了
     */
    fun restoreGeneral(item: ItemStack?): Boolean {
        if (item == null || item.type.isAir) return false
        if (GunRegistry.gunOf(item) == null) return false
        return applyModelTo(item, Appearance(State.GENERAL))
    }

    /** 物品是否就是 [identity] 那把枪（实例 ID 为空的旧物品退回按枪种比）。 */
    private fun matches(item: ItemStack?, identity: HeldGunIdentity?): Boolean {
        if (item == null || item.type.isAir) return false
        val gun = GunRegistry.gunOf(item) ?: return false
        if (identity == null) return true
        if (gun.id != identity.gunId) return false
        if (identity.instanceId.isEmpty()) return true
        return GunInstance.read(item)?.instanceId == identity.instanceId
    }

    /** 读 `sertraline_data.model`（状态名 → 模型路径）。 */
    private fun readModels(item: ItemStack): Map<String, String>? {
        val tag = item.getItemTag()
        val modelTag = tag.getDeep("sertraline_data.model") as? ItemTag ?: return null
        val map = LinkedHashMap<String, String>()
        for (key in modelTag.keys) {
            val value = modelTag[key]?.asString()?.trim().orEmpty()
            if (value.isNotEmpty()) map[key] = value
        }
        return map.takeIf { it.isNotEmpty() }
    }

    private fun pickModel(models: Map<String, String>, state: State): String? {
        models[state.key]?.let { return it }
        for (fallback in state.fallbacks) {
            models[fallback]?.let { return it }
        }
        return null
    }

    /**
     * 写模型：纯数字走 CustomModelData，其余走 item_model 组件（两条通道必须互斥）。
     *
     * 构建期（[io.github.zzzyyylllty.chotentech.feature.gun.item.modelAdapter]）也走这里，
     * 保证「物品造出来时显示的模型」与运行期切状态用的是**同一套规则**：
     * 以前构建期只认 `isOrAbove12005`，在 1.20.5~1.21.1（还没有 `item_model` 组件）上
     * 一个模型都不写，物品要等被拿在手里才由运行期改成正确外观。
     *
     * @return 是否写成功
     */
    internal fun writeModel(item: ItemStack, raw: String): Boolean {
        val meta = item.itemMeta ?: return false
        val numeric = raw.toIntOrNull()
        if (numeric != null) {
            // ⚠️ 必须同时清掉 item_model：1.20.5+ 客户端优先用 item_model 组件，
            // 只写 custom_model_data 的话，物品上残留的 item_model（= general 那个）
            // 会一直覆盖数字模型，表现为「数字状态模型永远不生效」。
            meta.setCustomModelData(numeric)
            try {
                meta.setItemModel(null)
            } catch (_: Throwable) {
                // 旧版本没有 item_model 组件，无需清理
            }
        } else {
            val key = NamespacedKey.fromString(raw.lowercase())
            val applied = key != null && try {
                meta.setItemModel(key)
                true
            } catch (_: Throwable) {
                // 1.21.2 之前没有 item_model 组件
                false
            }
            if (applied) {
                // 同理：item_model 生效时把 custom_model_data 清干净，避免切回 general 时残留
                meta.setCustomModelData(null)
            } else {
                // 低版本回退：路径 hash 成正整数写进 CustomModelData。
                // 以前运行期这里直接 return false —— 于是低版本服务器上
                // aiming / reload / jammed 等状态模型**永远不会切换**。
                val hash = abs(raw.hashCode())
                meta.setCustomModelData(if (hash <= 0) 1 else hash)
            }
        }
        item.itemMeta = meta
        return true
    }

    /** 物品上现在挂着的是否已经是 [raw] 这个模型（判断不了时返回 false，照常写）。 */
    private fun isCurrentModel(item: ItemStack, raw: String): Boolean = try {
        val meta = item.itemMeta
        if (meta == null) {
            false
        } else {
            val numeric = raw.toIntOrNull()
            if (numeric != null) {
                @Suppress("DEPRECATION")
                meta.hasCustomModelData() && meta.customModelData == numeric && !meta.hasItemModel()
            } else {
                val key = NamespacedKey.fromString(raw.lowercase())
                key != null && meta.hasItemModel() && meta.itemModel == key && !meta.hasCustomModelData()
            }
        }
    } catch (_: Throwable) {
        false
    }

    /** 调试：当前状态名。 */
    fun stateOf(player: Player): String? = PlayerGunSessions.peek(player)?.appliedModel?.state?.key
}
