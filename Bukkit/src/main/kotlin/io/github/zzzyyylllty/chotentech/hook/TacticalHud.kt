package io.github.zzzyyylllty.chotentech.hook

import io.github.zzzyyylllty.chotentech.data.BodyHealth
import io.github.zzzyyylllty.chotentech.data.BodyParts
import io.github.zzzyyylllty.chotentech.data.NutritionManager
import io.github.zzzyyylllty.chotentech.data.getData
import io.github.zzzyyylllty.chotentech.util.minimessage.mmUtil
import org.bukkit.Bukkit
import org.bukkit.entity.Player
import org.bukkit.event.player.PlayerQuitEvent
import taboolib.common.LifeCycle
import taboolib.common.platform.Awake
import taboolib.common.platform.event.SubscribeEvent
import taboolib.common.platform.function.submit
import taboolib.common.platform.service.PlatformExecutor
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt

internal object TacticalHud {
    internal const val DESTROYED_BAND = 0
    internal const val FULL_BAND = 14
    internal const val DEPLETED_BAND = 15
    private const val SLIDE_FRAMES = 8
    private const val LOOK_DOWN = 85f
    private val slideFrames = ConcurrentHashMap<UUID, Int>()
    private val effects = ConcurrentHashMap<UUID, List<EffectIcon>>()
    private val effectGlyphs by lazy {
        checkNotNull(TacticalHud::class.java.getResourceAsStream("/tactical-effect-icons.txt"))
            .bufferedReader().useLines { lines ->
                lines.mapIndexed { index, line -> line.substringBefore(' ') to (0xE500 + index) }
                    .toMap()
            }
    }
    internal data class EffectIcon(val glyph: String, val label: String)
    private val lineBreaks = Regex("[\\p{Cc}\\p{Zl}\\p{Zp}]+")
    private val partAliases = mapOf(
        "HEAD" to BodyParts.HEAD,
        "BODY" to BodyParts.BODY,
        "STOMACH" to BodyParts.STOMACH,
        "LEFT_ARM" to BodyParts.LARM,
        "RIGHT_ARM" to BodyParts.RARM,
        "LEFT_LEG" to BodyParts.LLEG,
        "RIGHT_LEG" to BodyParts.RLEG,
        "LARM" to BodyParts.LARM,
        "RARM" to BodyParts.RARM,
        "LLEG" to BodyParts.LLEG,
        "RLEG" to BodyParts.RLEG,
    )
    private var task: PlatformExecutor.PlatformTask? = null

    @Awake(LifeCycle.ACTIVE)
    fun start() {
        var effectTick = 0
        task = submit(period = 1) {
            val refreshEffects = effectTick == 0
            effectTick = (effectTick + 1) % 4
            for (player in Bukkit.getOnlinePlayers()) {
                val id = player.uniqueId
                val frame = slideFrames[id] ?: 0
                val lookingDown = !player.isDead && player.location.pitch >= LOOK_DOWN
                val next = if (lookingDown) (frame + 1).coerceAtMost(SLIDE_FRAMES) else frame - 1
                if (next > 0) slideFrames[id] = next else if (frame > 0) slideFrames.remove(id)
                if (refreshEffects) {
                    val icons = readEffects(player)
                    if (icons.isEmpty()) effects.remove(id) else effects[id] = icons
                }
            }
        }
    }

    @Awake(LifeCycle.DISABLE)
    fun stop() {
        task?.cancel()
        task = null
        slideFrames.clear()
        effects.clear()
    }

    @SubscribeEvent
    fun onQuit(event: PlayerQuitEvent) {
        slideFrames.remove(event.player.uniqueId)
        effects.remove(event.player.uniqueId)
    }

    fun frame(player: Player): Int = slideFrames[player.uniqueId] ?: 0

    fun effect(player: Player, slot: Int): EffectIcon? = effects[player.uniqueId]?.getOrNull(slot)

    private fun readEffects(player: Player): List<EffectIcon> {
        val data = player.getData() ?: return emptyList()
        if (player.isDead) return emptyList()
        val custom = data.allStatusEffects.filter { it.remainingDuration > 0 }.map { it.type }
        val covered = custom.flatMap { CUSTOM_COVERED_VANILLA[it].orEmpty() }.toSet()
        val potions = player.activePotionEffects.filter { it.type !in covered }.map { it.type.key.asString() }
        val nutrition = if (NutritionManager.isMalnourished(data)) listOf("malnutrition") else emptyList()
        return effectIcons(custom + potions + nutrition)
    }

    internal fun effectIcons(types: List<String>): List<EffectIcon> {
        val keys = types.groupingBy { it }.eachCount().entries
            .sortedWith(compareBy({ effectGlyphs[it.key] ?: Int.MAX_VALUE }, { it.key }))
        val visibleRows = 10
        val visible = if (keys.size > visibleRows) visibleRows - 1 else keys.size
        return buildList {
            for ((type, count) in keys.take(visible)) {
                val code = effectGlyphs[type] ?: effectGlyphs.getValue("unknown")
                add(EffectIcon(code.toChar().toString(), if (count > 1) count.toString() else ""))
            }
            if (keys.size > visible) {
                add(EffectIcon(effectGlyphs.getValue("overflow").toChar().toString(), "+${keys.size - visible}"))
            }
        }
    }

    fun health(player: Player, partId: String): Int = player.getData()?.bodyHealth?.let { health(it, partId) } ?: 0

    fun healthState(player: Player, partId: String): String =
        player.getData()?.bodyHealth?.let { healthState(it, partId) } ?: "missing"

    fun limbBand(player: Player, partId: String): String =
        player.getData()?.bodyHealth?.let { limbBand(it, partId) } ?: "missing"

    private fun resolvePart(partId: String): String = partAliases[partId.uppercase()] ?: partId.uppercase()

    internal fun health(body: BodyHealth, partId: String): Int {
        val part = body.parts[resolvePart(partId)] ?: return 0
        if (part.destroyed) return 0
        return (part.percentage * 100).roundToInt().coerceIn(0, 100)
    }

    internal fun healthState(body: BodyHealth, partId: String): String {
        val part = body.parts[resolvePart(partId)] ?: return "missing"
        return when {
            part.destroyed -> "destroyed"
            part.toughness <= 0.0 -> "depleted"
            part.percentage >= 1.0 -> "full"
            else -> "damaged"
        }
    }

    internal fun visualBand(body: BodyHealth, partId: String): Int {
        val part = body.parts[resolvePart(partId)] ?: return -1
        if (part.destroyed) return DESTROYED_BAND
        if (part.toughness <= 0.0) return DEPLETED_BAND
        if (part.percentage >= 1.0) return FULL_BAND
        // Bands 1–13 are injury colors; bands 0 and 15 distinguish destroyed and depleted.
        val percent = (part.percentage * 100).roundToInt().coerceIn(0, 100)
        return 1 + (percent * 13 / 101).coerceIn(0, 12)
    }

    fun visualBand(player: Player, partId: String): Int =
        player.getData()?.bodyHealth?.let { visualBand(it, partId) } ?: -1

    internal fun limbBand(body: BodyHealth, partId: String): String {
        val part = body.parts[resolvePart(partId)] ?: return "missing"
        if (part.destroyed) return "0"
        if (part.percentage >= 1.0) return "10"
        return (1 + (part.percentage * 9).toInt()).toString()
    }

    /** Keep one line inside the card. Costs bound the jpdz9x9 glyphs including spacing. */
    fun fitLine(value: String, width: Int): String {
        val line = value.replace(lineBreaks, " ").trim()
        val codePoints = line.codePoints().toArray()
        if (codePoints.sumOf(::glyphWidth) <= width) return mmUtil.escapeTags(line)
        var remaining = width - 3 * glyphWidth('.'.code)
        val clipped = buildString {
            for (codePoint in codePoints) {
                remaining -= glyphWidth(codePoint)
                if (remaining < 0) break
                appendCodePoint(codePoint)
            }
        }
        return mmUtil.escapeTags(clipped.trimEnd() + "...")
    }

    private fun glyphWidth(codePoint: Int): Int = when (codePoint) {
        ' '.code, '.'.code, 'i'.code, 'l'.code, 'I'.code, ':'.code, ','.code -> 4
        'M'.code, 'W'.code, 'm'.code, 'w'.code, '@'.code, '%'.code, '&'.code -> 9
        in 33..126 -> 7
        in 0x3400..0x9FFF, in 0xFF00..0xFFEF -> 11
        else -> 22
    }
}
