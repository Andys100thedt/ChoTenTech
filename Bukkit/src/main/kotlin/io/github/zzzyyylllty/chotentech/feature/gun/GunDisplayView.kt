package io.github.zzzyyylllty.chotentech.feature.gun

import com.github.retrooper.packetevents.PacketEvents
import com.github.retrooper.packetevents.protocol.entity.data.EntityData
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes
import com.github.retrooper.packetevents.protocol.entity.type.EntityType
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes
import com.github.retrooper.packetevents.util.Vector3d
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetPassengers
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnEntity
import com.google.gson.Gson
import io.github.retrooper.packetevents.util.SpigotConversionUtil
import io.github.zzzyyylllty.chotentech.function.MedicinalVariant
import io.github.zzzyyylllty.chotentech.util.devLog
import io.papermc.paper.raytracing.BlockCollisionMode
import io.papermc.paper.raytracing.RayTraceTarget
import org.bukkit.Bukkit
import org.bukkit.FluidCollisionMode
import org.bukkit.GameMode
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.attribute.Attribute
import org.bukkit.entity.Display
import org.bukkit.entity.Entity
import org.bukkit.entity.Interaction
import org.bukkit.entity.ItemDisplay
import org.bukkit.entity.Player
import org.bukkit.event.entity.EntityMountEvent
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.MainHand
import org.bukkit.util.Transformation
import org.joml.Quaternionf
import org.joml.Vector3f
import taboolib.common.platform.event.EventPriority
import taboolib.common.platform.event.SubscribeEvent
import java.util.Optional
import java.util.UUID
import kotlin.math.atan2
import kotlin.math.roundToInt
import kotlin.math.tan

/** AR-556 第一人称展示，只向持枪玩家发送，实体不注册到服务端世界。 */
internal object GunDisplayView {
    private class Motion(val translation: FloatArray, val rotation: FloatArray, val scale: FloatArray? = null)
    private class Frame(
        val body: Motion,
        val handle: Motion,
        val magazine: Motion?,
        val magazineIndex: Int,
        val grip: Motion,
        val support: Motion,
    )
    private class Tracks(val right: Map<String, List<Frame>>, val left: Map<String, List<Frame>>)
    private class PackedTracks(
        val poses: Array<Motion>,
        val right: Map<String, List<IntArray>>,
        val left: Map<String, List<IntArray>>,
    ) {
        // Each row retains its original tick. See DISPLAY_PARTS in the exporter.
        private fun decode(clips: Map<String, List<IntArray>>) = clips.mapValues { (_, rows) ->
            rows.map { row ->
                require(row.size == 6 && row[3] >= -1)
                Frame(poses[row[1]], poses[row[2]], if (row[3] == -1) null else poses[row[3]],
                    row[0], poses[row[4]], poses[row[5]])
            }
        }
        fun expand() = Tracks(decode(right), decode(left))
    }

    private data class PartPose(val model: String?, val transform: Transformation)
    private class Part(val display: ItemDisplay, var pose: PartPose)
    private data class Input(
        val appearance: GunModel.Appearance,
        val left: Boolean,
        val zoom: Double,
        val viewRange: Float,
        val walkDepth: Float,
    )
    private class View(val world: UUID, val anchor: Interaction, val parts: List<Part>, var input: Input) {
        var medkit = false
        var segmentDirection = 0
        var segmentUntil = 0
        var stowUntil: Int? = null
        var wallPose: WallPose? = null
        var wallRaiseStartedAt: Int? = null
        var walkDepthStep = (input.walkDepth * WALK_DEPTH_STEPS).roundToInt()
        var walkDepthTick: Int? = null
    }
    private class WallPose(val lowered: List<PartPose>, val turnEndsAt: Int, var dropped: Boolean = false)

    private val tracks: Tracks? by lazy {
        runCatching {
            GunDisplayView::class.java.getResourceAsStream("/gun-viewmodels/ar_556.json")?.bufferedReader()?.use {
                val gson = Gson()
                val tree = gson.fromJson(it, com.google.gson.JsonObject::class.java)
                if (tree.has("poses")) gson.fromJson(tree, PackedTracks::class.java).expand()
                else gson.fromJson(tree, Tracks::class.java)
            }
        }.onFailure { devLog { "[Gun] AR-556 展示动作加载失败: ${it.message}" } }.getOrNull()
    }
    private val views = mutableMapOf<UUID, View>()
    // 物品渲染能准确区分一、三人称；展示实体仅用于管理员对照测试。
    private val enabled = mutableSetOf<UUID>()
    private val hidden = Motion(floatArrayOf(0f, -1f, 0f), floatArrayOf(0f, 0f, 0f, 1f))

    private const val OWNER_VIEW_DISTANCE = .56
    private const val MAX_ENTITY_DISTANCE_SCALE = 5.0
    private const val CAMERA_MARGIN = .24
    private const val CAMERA_CLEARANCE = OWNER_VIEW_DISTANCE * MAX_ENTITY_DISTANCE_SCALE + CAMERA_MARGIN
    private const val MIN_CAMERA_VIEW_DISTANCE = .10
    private const val VIEW_RANGE_METADATA_INDEX = 17 // Display metadata in Java 26.2.
    private const val SEGMENT_TICKS = 2
    private const val WALL_LOWER_TICKS = 8
    private const val WALL_TURN_TICKS = 3
    private const val WALL_RAISE_TICKS = 20
    private const val WALL_LIFT_TICKS = 10
    private const val WALL_TURN_DROP = .20f
    private const val WALL_TURN_INSET = .15f
    private const val WALL_LOWER_DISTANCE = .95f
    private const val SLOT_STOW_DISTANCE = 1.45f
    private const val STOW_TICKS = 3
    private const val WALK_DEPTH_STEPS = 8
    private val sampledClips = setOf("draw", "inspect", "reload", "remove_mag", "bolt", "fix", "fix_jammed")

    private fun canDisplay(player: Player): Boolean =
        !player.isDead && !player.isInsideVehicle && player.passengers.isEmpty() &&
            player.gameMode != GameMode.SPECTATOR && !player.isSleeping && !player.isGliding && !player.isSwimming

    internal fun canPrepareHotbar(player: Player): Boolean =
        player.uniqueId in enabled && canDisplay(player) && tracks != null

    internal fun prepareHotbar(player: Player) {
        GunModel.prepareHotbar(player, canPrepareHotbar(player))
    }

    internal fun restoreHotbar(player: Player) {
        GunModel.clearPreparedModels(player)
    }

    private class MedicalTrack(val poses: Array<Motion> = emptyArray(), val frames: Array<Map<String, Int>> = emptyArray()) {
        private val right by lazy { arrayOfNulls<Transformation>(poses.size) }
        private val left by lazy { arrayOfNulls<Transformation>(poses.size) }

        // Rendered on the server thread. Never mutate a published transform.
        fun transform(index: Int, mirrored: Boolean): Transformation {
            val cache = if (mirrored) left else right
            cache[index]?.let { return it }
            val side = if (mirrored) -1f else 1f
            val motion = poses[index]
            val (x, y, z) = motion.translation
            val (qx, qy, qz, qw) = motion.rotation
            return Transformation(
                Vector3f(side * x, y, z),
                Quaternionf(qx, side * qy, side * qz, qw).rotateY(Math.PI.toFloat()),
                motion.scale?.let { Vector3f(it[0], it[1], it[2]) } ?: Vector3f(1f), Quaternionf()
            ).also { cache[index] = it }
        }
    }

    private val medicinalFrames = mutableMapOf<String, MedicalTrack>()
    private val emptyMedicalPart = PartPose(null, Transformation(Vector3f(), Quaternionf(), Vector3f(1f), Quaternionf()))

    private fun medicinalFrames(family: String): MedicalTrack = medicinalFrames.getOrPut(family) {
        val resource = if (family == "kit") "poses" else family
        checkNotNull(javaClass.getResourceAsStream("/medkit/$resource.json")).bufferedReader().use {
            val gson = Gson()
            it.mark(1)
            val legacy = it.read() == '['.code
            it.reset()
            if (!legacy) gson.fromJson(it, MedicalTrack::class.java)
            else {
                val type = object : com.google.gson.reflect.TypeToken<Array<Map<String, Motion>>>() {}.type
                val old = gson.fromJson<Array<Map<String, Motion>>>(it, type)
                val poses = ArrayList<Motion>()
                val frames = Array(old.size) { i -> old[i].mapValues { (_, motion) ->
                    poses.add(motion)
                    poses.lastIndex
                } }
                MedicalTrack(poses.toTypedArray(), frames)
            }
        }
    }
    internal fun stopMedkit(player: Player) {
        if (views[player.uniqueId]?.medkit == true) stop(player)
    }

    internal fun renderMedkit(player: Player, index: Int, variant: MedicinalVariant?, tablets: Int? = null): Boolean {
        val id = player.uniqueId
        val eye = player.eyeLocation
        val distance = if (id in enabled && canDisplay(player)) cameraViewDistance(player, eye) else 0.0
        if (distance < MIN_CAMERA_VIEW_DISTANCE) {
            stopMedkit(player)
            return false
        }
        val left = player.mainHand == MainHand.LEFT
        val range = viewRange(player, distance)
        val track = medicinalFrames(variant?.poseTrack ?: variant?.family ?: "kit")
        fun part(name: String, motion: Int) = PartPose(name, track.transform(motion, left))
        val frame = track.frames[index]
        val models = variant?.parts ?: mapOf("pouch" to "medkit_pouch", "lid" to "medkit_lid", "dressing" to "medkit_dressing")
        val poses = if (tablets != null && variant?.family == "tablet") {
            val pouch = models.getValue("pouch")
            val board = when {
                index < 30 -> "${pouch}_$tablets"
                tablets == 15 || tablets == 29 -> "${pouch.substringBeforeLast('/')}/opened_$tablets"
                else -> "${pouch}_${(tablets - 1).coerceAtLeast(0)}"
            }
            val slot = if (tablets > 0) (tablets - 1) % 14 + 1 else 0
            val dose = frame[if (left) "left_dose_$slot" else "dose_$slot"]
            listOf(part(board, frame.getValue("pouch")),
                if (dose == null) emptyMedicalPart
                else part("${models.getValue("dose")}_$slot", dose))
        } else frame.map { (key, motion) ->
            val name = models[key]
            if (name == null) emptyMedicalPart
            else part(if (key == "pouch" && tablets != null) "${name}_$tablets" else name, motion)
        }
        val view = views[id]
        if (view == null || !view.medkit || view.world != player.world.uid || view.parts.size != poses.size) {
            stop(player)
            val input = Input(GunModel.Appearance(GunModel.State.GENERAL), left, 1.0, range, 0f)
            spawn(player, eye, poses, input).medkit = true
        } else {
            refreshAnchor(player, view)
            applyPose(player, view, poses, range, 1)
        }
        return true
    }

    fun render(player: Player, appearance: GunModel.Appearance): Boolean {
        val id = player.uniqueId
        if (id !in enabled || !canDisplay(player)) {
            stop(player)
            return false
        }
        return try {
            val eye = player.eyeLocation
            val left = player.mainHand == MainHand.LEFT
            val session = PlayerGunSessions.peek(player)
            val zoom = session?.zoom?.takeIf { it.isFinite() && it > 1.0 } ?: 1.0
            val viewDistance = cameraViewDistance(player, eye)
            val viewRange = viewRange(player, viewDistance)
            val view = views[id]?.takeIf { !it.medkit && it.world == player.world.uid && it.stowUntil == null }
            val speed = session?.horizontalSpeed ?: 0.0
            val walking = walkDepth(view, speed)
            // The held model finishes its own wall recovery. Begin the display raise as soon as the muzzle clears.
            val displayPose = if (appearance.state == GunModel.State.BLOCKED && session?.muzzleBlocked == false) {
                appearance.copy(state = GunModel.State.GENERAL, pose = 0)
            } else {
                appearance
            }
            val walkDepth = if (displayPose.state == GunModel.State.AIMING || displayPose.aimedShot) walking else 0f
            val input = Input(displayPose, left, zoom, viewRange, walkDepth)
            val states = tracks?.let { if (left) it.left else it.right } ?: return false
            val shouldLower = displayPose.state == GunModel.State.BLOCKED || viewDistance < MIN_CAMERA_VIEW_DISTANCE
            if (shouldLower) {
                if (view == null) {
                    stop(player)
                    val turned = turnAcross(poses(states.getValue("general").first(), input), left)
                    val lowered = turned.map { lowerPose(it, WALL_LOWER_DISTANCE - WALL_TURN_DROP) }
                    spawn(player, eye, lowered, input).wallPose = WallPose(lowered, Bukkit.getCurrentTick(), dropped = true)
                } else {
                    refreshAnchor(player, view)
                    lowerAtWall(player, view, input)
                }
                return true
            }
            val clip = states[displayPose.renderState] ?: states.getValue("general")
            val frame = clip[displayPose.pose.coerceIn(0, clip.lastIndex)]
            if (view == null) {
                stop(player)
                spawn(player, eye, poses(frame, input), input)
            } else {
                refreshAnchor(player, view)
                val tick = Bukkit.getCurrentTick()
                if (view.wallPose != null) {
                    view.wallPose = null
                    view.wallRaiseStartedAt = tick
                    view.segmentDirection = 0
                    view.segmentUntil = tick
                }
                val raising = view.wallRaiseStartedAt?.let { tick - it }
                if (raising != null && raising < WALL_RAISE_TICKS) {
                    raiseFromWall(player, view, input, frame, raising)
                } else {
                    view.wallRaiseStartedAt = null
                    animate(player, view, input, clip, frame)
                }
            }
            true
        } catch (exception: Exception) {
            enabled.remove(id)
            stop(player)
            restoreHotbar(player)
            devLog { "[Gun] AR-556 展示实体失败，回退手持模型: ${exception.message}" }
            false
        }
    }

    private fun walkDepth(view: View?, speed: Double): Float {
        val target = (((speed - .025) / .10).coerceIn(0.0, 1.0) * WALK_DEPTH_STEPS).roundToInt()
        if (view == null) return target.toFloat() / WALK_DEPTH_STEPS
        val tick = Bukkit.getCurrentTick()
        if (view.walkDepthTick != tick) {
            view.walkDepthStep += (target - view.walkDepthStep).coerceIn(-1, 2)
            view.walkDepthTick = tick
        }
        return view.walkDepthStep.toFloat() / WALK_DEPTH_STEPS
    }

    private fun lowerAtWall(player: Player, view: View, input: Input) {
        val tick = Bukkit.getCurrentTick()
        val wall = view.wallPose
        view.input = input
        view.wallRaiseStartedAt = null
        if (wall == null) {
            val turned = turnAcross(view.parts.map { it.pose }, input.left)
            val lowered = turned.map { lowerPose(it, WALL_LOWER_DISTANCE - WALL_TURN_DROP) }
            view.wallPose = WallPose(lowered, tick + WALL_TURN_TICKS)
            applyPose(player, view, turned, input.viewRange, WALL_TURN_TICKS)
        } else if (!wall.dropped && tick - wall.turnEndsAt >= 0) {
            wall.dropped = true
            applyPose(player, view, wall.lowered, input.viewRange, WALL_LOWER_TICKS - WALL_TURN_TICKS)
        } else {
            refreshViewRange(player, view, input.viewRange)
        }
    }

    private fun raiseFromWall(player: Player, view: View, input: Input, frame: Frame, elapsed: Int) {
        val ready = poses(frame, input)
        val lifting = elapsed < WALL_LIFT_TICKS
        val target = if (lifting) turnAcross(ready, input.left) else ready
        val phaseEnd = if (lifting) WALL_LIFT_TICKS else WALL_RAISE_TICKS
        // Retarget the current phase when ADS or the loaded magazine changes during the raise.
        applyPose(player, view, target, input.viewRange, phaseEnd - elapsed)
        view.input = input
    }

    private fun turnAcross(parts: List<PartPose>, left: Boolean): List<PartPose> {
        val body = parts.first().transform
        val axis = body.rightRotation.transform(Vector3f(1f, 0f, 0f)).mul(body.scale)
        body.leftRotation.transform(axis)
        val yaw = atan2(-axis.z, axis.x)
        val across = Math.toRadians(if (left) 5.0 else 175.0).toFloat()
        val turn = Quaternionf().rotationY(across - yaw)
        val pivot = body.translation
        val inward = if (left) WALL_TURN_INSET else -WALL_TURN_INSET
        return parts.map { pose ->
            val transform = pose.transform
            val offset = Vector3f(transform.translation).sub(pivot)
            val translation = turn.transform(offset).add(pivot).add(inward, -WALL_TURN_DROP, 0f)
            pose.copy(transform = Transformation(
                translation, Quaternionf(turn).mul(transform.leftRotation), transform.scale, transform.rightRotation,
            ))
        }
    }

    private fun animate(player: Player, view: View, input: Input, clip: List<Frame>, frame: Frame) {
        val previous = view.input
        val appearance = input.appearance
        val stable = previous.copy(appearance = appearance) == input &&
            previous.appearance.copy(pose = appearance.pose) == appearance
        val step = appearance.pose - previous.appearance.pose
        val direction = step.compareTo(0)
        val tick = Bukkit.getCurrentTick()
        view.input = input
        if (stable && tick - view.segmentUntil < 0 && direction == view.segmentDirection) return

        // Predict one sample ahead only within a continuous clip segment. Magazine
        // swaps and disappearance are discrete, so those boundaries use the actual frame.
        val index = appearance.pose.coerceIn(0, clip.lastIndex)
        val ahead = (index + step).coerceIn(0, clip.lastIndex)
        val next = clip[ahead]
        val continuous = (minOf(index, ahead)..maxOf(index, ahead)).all {
            val sample = clip[it]
            (sample.magazine != null) == (frame.magazine != null) && sample.magazineIndex == frame.magazineIndex
        }
        val interpolate = stable && appearance.renderState in sampledClips && ahead != index && continuous
        val duration = if (interpolate) SEGMENT_TICKS else 1
        applyPose(player, view, poses(if (interpolate) next else frame, input), input.viewRange, duration)
        view.segmentDirection = direction
        view.segmentUntil = tick + duration
    }

    private fun poses(frame: Frame, input: Input): List<PartPose> {
        val appearance = input.appearance
        val magazine = if (frame.magazineIndex == 2) appearance.incomingMagazine else appearance.magazine
        val magazineModel = when (magazine) {
            "std" -> "ar_556_view_mag_std"
            "ext" -> "ar_556_view_mag_ext"
            else -> null
        }
        return listOf(
            PartPose("ar_556_view_body", transform(frame.body, input)),
            PartPose("ar_556_view_handle", transform(frame.handle, input)),
            PartPose(magazineModel.takeIf { frame.magazine != null }, transform(frame.magazine ?: hidden, input)),
            PartPose("ar_556_view_grip_hand", transform(frame.grip, input)),
            PartPose("ar_556_view_support_hand", transform(frame.support, input)),
        )
    }

    private fun applyPose(player: Player, view: View, poses: List<PartPose>, viewRange: Float, duration: Int) {
        view.parts.forEachIndexed { index, part -> update(player, part, poses[index], viewRange, duration) }
    }

    private fun cameraViewDistance(player: Player, eye: Location): Double {
        val distance = player.getAttribute(Attribute.CAMERA_DISTANCE)?.value ?: 4.0
        val scale = player.getAttribute(Attribute.SCALE)?.value ?: 1.0
        var clearance = minOf(distance * scale, CAMERA_CLEARANCE)
        // F5 是客户端状态，按前后相机可碰到的最近方块限制展示实体的可见距离。
        val forward = eye.direction
        val directions = arrayOf(forward, forward.clone().multiply(-1))
        val world = player.world
        for (corner in 0..7) {
            val start = eye.clone().add(
                if (corner and 1 == 0) -.10 else .10,
                if (corner and 2 == 0) -.10 else .10,
                if (corner and 4 == 0) -.10 else .10,
            )
            for (direction in directions) {
                if (clearance <= CAMERA_MARGIN) return 0.0
                val hit = world.rayTrace {
                    it.start(start).direction(direction).maxDistance(clearance)
                        .targets(RayTraceTarget.BLOCK).blockCollisionMode(BlockCollisionMode.VISUAL)
                        .fluidCollisionMode(FluidCollisionMode.NEVER)
                }
                if (hit != null) clearance = minOf(clearance, hit.hitPosition.distance(start.toVector()))
            }
        }
        return ((clearance - CAMERA_MARGIN) / MAX_ENTITY_DISTANCE_SCALE).coerceIn(0.0, OWNER_VIEW_DISTANCE)
    }

    private fun viewRange(player: Player, distance: Double): Float {
        val chunks = minOf(player.clientViewDistance, player.sendViewDistance)
        val distanceScale = (chunks / 8.0).coerceIn(1.0, 2.5)
        return (distance / (64 * distanceScale)).toFloat()
    }

    // Main-thread only. One exact camera setting per motion per hand bounds the cache
    // even when players continuously change zoom. Published transforms are read-only.
    private class CachedTransform(val zoom: Double, val depth: Float, val value: Transformation)
    private val leftTransforms = java.util.IdentityHashMap<Motion, CachedTransform>()
    private val rightTransforms = java.util.IdentityHashMap<Motion, CachedTransform>()

    private fun transform(motion: Motion, input: Input): Transformation {
        val cache = if (input.left) leftTransforms else rightTransforms
        val last = cache[motion]
        if (last != null && last.zoom == input.zoom && last.depth == input.walkDepth) return last.value
        return computeTransform(motion, input).also {
            cache[motion] = CachedTransform(input.zoom, input.walkDepth, it)
        }
    }

    private fun computeTransform(motion: Motion, input: Input): Transformation {
        val (x, y, z) = motion.translation
        val (qx, qy, qz, qw) = motion.rotation
        val side = if (input.left) -1f else 1f
        val itemRotation = Quaternionf().rotateY(Math.toRadians(-60.0).toFloat())
            .rotateZ(Math.toRadians(4.0).toFloat())
        val rotation = Quaternionf(qx, qy, qz, qw).mul(itemRotation).rotateY(Math.PI.toFloat())
        // Convert vanilla's fixed hand FOV into the world camera projection.
        val projection = (tan(Math.toRadians(55.0) / input.zoom) / tan(Math.toRadians(35.0))).toFloat()
        val depthScale = .55f * (1f + input.walkDepth)
        val scale = .68f * .72f
        return Transformation(
            Vector3f(
                (side * .31f + x * .68f) * projection * depthScale,
                (-.23f + .01471f + y * .68f + .68f / 16f) * projection * depthScale,
                (-.56f + z * .68f) * depthScale,
            ),
            Quaternionf(),
            Vector3f(projection, projection, 1f).mul(scale * depthScale),
            rotation,
        )
    }

    private fun spawn(player: Player, origin: Location, poses: List<PartPose>, input: Input): View {
        val mount = player.location.add(0.0, player.height, 0.0)
        val anchor = player.world.createEntity(mount, Interaction::class.java).apply {
            isInvisible = true
            setGravity(false)
            interactionWidth = 0f
            interactionHeight = eyeOffset(player)
            isResponsive = false
        }
        val parts = poses.map { pose ->
            val display = player.world.createEntity(origin, ItemDisplay::class.java).apply {
                billboard = Display.Billboard.CENTER
                viewRange = input.viewRange
                setItemStack(stack(pose.model))
                transformation = pose.transform
            }
            Part(display, pose)
        }
        val view = View(player.world.uid, anchor, parts, input)
        views[player.uniqueId] = view
        val manager = PacketEvents.getAPI().playerManager
        spawnEntity(player, anchor, EntityTypes.INTERACTION, mount)
        for (part in parts) {
            spawnEntity(player, part.display, EntityTypes.ITEM_DISPLAY, origin)
        }
        manager.sendPacket(player, WrapperPlayServerSetPassengers(player.entityId, intArrayOf(anchor.entityId)))
        manager.sendPacket(player, WrapperPlayServerSetPassengers(anchor.entityId, parts.map { it.display.entityId }.toIntArray()))
        return view
    }

    private fun eyeOffset(player: Player): Float = (player.eyeHeight - player.height).toFloat()

    private fun refreshAnchor(player: Player, view: View) {
        val offset = eyeOffset(player)
        if (view.anchor.interactionHeight == offset) return
        view.anchor.interactionHeight = offset
        sendMetadata(player, view.anchor)
    }

    private fun spawnEntity(
        player: Player,
        entity: Entity,
        type: EntityType,
        origin: Location,
    ) {
        PacketEvents.getAPI().playerManager.sendPacket(player, WrapperPlayServerSpawnEntity(
            entity.entityId, Optional.of(entity.uniqueId), type,
            Vector3d(origin.x, origin.y, origin.z), 0f, 0f, 0f, 0, Optional.empty(),
        ))
        sendMetadata(player, entity)
    }

    private fun update(player: Player, part: Part, pose: PartPose, viewRange: Float, duration: Int) {
        val previous = part.pose
        if (pose == previous || (pose.model == null && previous.model == null)) {
            if (part.display.viewRange == viewRange) return
            part.display.viewRange = viewRange
            // A range correction must not reset an in-progress client interpolation.
            val data = EntityData(VIEW_RANGE_METADATA_INDEX, EntityDataTypes.FLOAT, viewRange)
            PacketEvents.getAPI().playerManager.sendPacket(player, WrapperPlayServerEntityMetadata(part.display.entityId, listOf(data)))
            return
        }
        val rangeChanged = part.display.viewRange != viewRange
        part.display.viewRange = viewRange
        val modelChanged = pose.model != previous.model
        if (modelChanged) part.display.setItemStack(stack(pose.model))
        // 更换模型时直接定位，其余姿势交给客户端插值。
        part.display.interpolationDuration = if (modelChanged) 0 else duration
        part.display.interpolationDelay = 0
        part.display.transformation = pose.transform
        if (!modelChanged) {
            val before = previous.transform
            val after = pose.transform
            // Java 26.2 Display: reset interpolation start even when the duration is unchanged.
            val delta = ArrayList<EntityData<*>>(7)
            delta.add(EntityData(8, EntityDataTypes.INT, 0))
            delta.add(EntityData(9, EntityDataTypes.INT, duration))
            fun vector(index: Int, v: Vector3f) {
                delta.add(EntityData(index, EntityDataTypes.VECTOR3F, com.github.retrooper.packetevents.util.Vector3f(v.x, v.y, v.z)))
            }
            fun rotation(index: Int, q: Quaternionf) {
                delta.add(EntityData(index, EntityDataTypes.QUATERNION, com.github.retrooper.packetevents.util.Quaternion4f(q.x, q.y, q.z, q.w)))
            }
            if (before.translation != after.translation) vector(11, after.translation)
            if (before.scale != after.scale) vector(12, after.scale)
            if (before.leftRotation != after.leftRotation) rotation(13, after.leftRotation)
            if (before.rightRotation != after.rightRotation) rotation(14, after.rightRotation)
            if (rangeChanged) delta.add(EntityData(VIEW_RANGE_METADATA_INDEX, EntityDataTypes.FLOAT, viewRange))
            PacketEvents.getAPI().playerManager.sendPacket(player, WrapperPlayServerEntityMetadata(part.display.entityId, delta))
        } else sendMetadata(player, part.display)
        part.pose = pose
    }

    private fun stack(model: String?): ItemStack = if (model == null) {
        ItemStack.empty()
    } else {
        ItemStack(Material.PAPER).apply { editMeta { it.itemModel = NamespacedKey("kangelweapon", model) } }
    }

    private fun sendMetadata(player: Player, entity: Entity) {
        val data = SpigotConversionUtil.getEntityMetadata(entity)
        PacketEvents.getAPI().playerManager.sendPacket(player, WrapperPlayServerEntityMetadata(entity.entityId, data))
    }

    private fun refreshViewRange(player: Player, view: View, range: Float) {
        view.parts.forEach { update(player, it, it.pose, range, 0) }
    }

    private fun lowerPose(pose: PartPose, distance: Float): PartPose {
        val transform = pose.transform
        return pose.copy(transform = Transformation(
            Vector3f(transform.translation).add(0f, -distance, 0f),
            transform.leftRotation, transform.scale, transform.rightRotation,
        ))
    }

    fun stow(player: Player) {
        val view = views[player.uniqueId] ?: return
        if (view.stowUntil != null) return
        if (!canDisplay(player)) {
            stop(player)
            return
        }
        try {
            // Lower the current assembly, including whatever is in the support hand.
            val lowered = view.wallPose?.lowered ?: view.parts.map { lowerPose(it.pose, SLOT_STOW_DISTANCE) }
            val range = viewRange(player, cameraViewDistance(player, player.eyeLocation))
            applyPose(player, view, lowered, range, STOW_TICKS)
            view.stowUntil = Bukkit.getCurrentTick() + STOW_TICKS + 1
        } catch (exception: Exception) {
            stop(player)
            devLog { "[Gun] AR-556 收枪展示失败: ${exception.message}" }
        }
    }

    fun tickStow(player: Player) {
        val view = views[player.uniqueId] ?: return
        val until = view.stowUntil ?: return
        if (Bukkit.getCurrentTick() - until >= 0 || view.world != player.world.uid ||
            !canDisplay(player)
        ) {
            stop(player)
        } else {
            refreshAnchor(player, view)
            val range = viewRange(player, cameraViewDistance(player, player.eyeLocation))
            refreshViewRange(player, view, range)
        }
    }

    fun stop(player: Player) {
        val view = views.remove(player.uniqueId) ?: return
        val ids = (view.parts.map { it.display.entityId } + view.anchor.entityId).toIntArray()
        runCatching { PacketEvents.getAPI().playerManager.sendPacket(player, WrapperPlayServerDestroyEntities(*ids)) }
    }

    fun toggle(player: Player): Boolean {
        if (enabled.add(player.uniqueId)) {
            prepareHotbar(player)
            return true
        }
        enabled.remove(player.uniqueId)
        stop(player)
        restoreHotbar(player)
        prepareHotbar(player)
        return false
    }

    @SubscribeEvent(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onMount(event: EntityMountEvent) {
        (event.entity as? Player)?.let { stop(it); restoreHotbar(it) }
        (event.mount as? Player)?.let { stop(it); restoreHotbar(it) }
    }

    @SubscribeEvent
    fun onJoin(event: PlayerJoinEvent) {
        GunModel.clearPreparedModels(event.player)
    }

    @SubscribeEvent
    fun onQuit(event: PlayerQuitEvent) {
        restoreHotbar(event.player)
        views.remove(event.player.uniqueId)
        enabled.remove(event.player.uniqueId)
    }
}
