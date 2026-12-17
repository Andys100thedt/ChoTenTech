package io.github.zzzyyylllty.chotentech.shader

import org.bukkit.Bukkit
import org.bukkit.entity.Player
import java.util.Locale
import java.util.regex.Pattern

/**
 * Manages Minecraft 26.3+ post effects through ServerPlayer.
 *
 * Mutations update the server's effect list and call sendPostEffects(), which
 * sends ClientboundPostEffectsPacket immediately. Reflection keeps 26.3 NMS
 * references out of the plugin's 26.2 compile classpath.
 */
object PostEffectManager {
    const val NAMESPACE = "kangelshader"
    private val versionPattern = Pattern.compile("^(\\d+)\\.(\\d+)")

    val effects: Set<String> = linkedSetOf(
        "rotation_15", "rotation_30", "rotation_45", "letterbox", "vignette",
        "brightness_up", "brightness_down", "lightness_up", "lightness_down",
        "contrast_high", "contrast_low", "hue_warm", "hue_cool",
        "saturation_high", "saturation_low", "grayscale", "invert", "blur",
        "pixelate", "chromatic_aberration", "noise", "scanlines",
    )

    private val aliases = mapOf(
        "rotation15" to "rotation_15",
        "rotation30" to "rotation_30",
        "rotation45" to "rotation_45",
        "bars" to "letterbox",
        "blackbars" to "letterbox",
        "black_borders" to "letterbox",
        "darken" to "brightness_down",
        "brighten" to "brightness_up",
        "grey" to "grayscale",
        "chromatic" to "chromatic_aberration",
        "scanline" to "scanlines",
    )

    fun isSupported(): Boolean {
        val version = runCatching { Bukkit.getMinecraftVersion() }.getOrNull() ?: return false
        val match = versionPattern.matcher(version)
        if (!match.find()) return false
        val major = match.group(1).toIntOrNull() ?: return false
        val minor = match.group(2).toIntOrNull() ?: return false
        return major > 26 || (major == 26 && minor >= 3)
    }

    fun normalize(name: String): String? {
        val clean = name.lowercase(Locale.ROOT).removePrefix("$NAMESPACE:")
        val normalized = aliases[clean] ?: clean
        return normalized.takeIf { it in effects }
    }

    fun namespaced(name: String): String? = normalize(name)?.let { "$NAMESPACE:$it" }

    fun add(player: Player, effect: String): Boolean {
        val id = namespaced(effect) ?: return false
        return mutate(player, "addPostEffect", id)
    }

    fun remove(player: Player, effect: String): Boolean {
        val id = namespaced(effect) ?: return false
        return mutate(player, "removePostEffect", id)
    }

    fun clear(player: Player): Boolean = runOnServerPlayer(player) { handle ->
        val changed = invoke(handle, "clearPostEffects") as? Boolean ?: return@runOnServerPlayer false
        if (changed) invoke(handle, "sendPostEffects")
        changed
    } ?: false

    fun effects(player: Player): List<String>? = runOnServerPlayer(player) { handle ->
        val current = invoke(handle, "getPostEffects") as? Iterable<*> ?: return@runOnServerPlayer null
        current.mapNotNull { it?.toString() }
    }

    private fun mutate(player: Player, methodName: String, effect: String): Boolean =
        runOnServerPlayer(player) { handle ->
            val identifierClass = Class.forName("net.minecraft.resources.Identifier")
            val identifier = identifierClass.getMethod("parse", String::class.java).invoke(null, effect)
            val changed = invoke(handle, methodName, identifier) as? Boolean ?: return@runOnServerPlayer false
            if (changed) invoke(handle, "sendPostEffects")
            changed
        } ?: false

    private inline fun <T> runOnServerPlayer(player: Player, action: (Any) -> T): T? {
        if (!isSupported() || !Bukkit.isPrimaryThread()) return null
        return try {
            val craftPlayer = player.javaClass.methods.firstOrNull {
                it.name == "getHandle" && it.parameterCount == 0
            } ?: error("CraftPlayer.getHandle() is unavailable")
            val handle = craftPlayer.invoke(player) ?: error("CraftPlayer.getHandle() returned null")
            action(handle)
        } catch (exception: Throwable) {
            Bukkit.getLogger().warning(
                "[ChoTenTech] Could not send post effect packet to ${player.name}: ${exception.cause?.message ?: exception.message}"
            )
            null
        }
    }

    private fun invoke(target: Any, methodName: String, vararg arguments: Any): Any? {
        val method = target.javaClass.methods.firstOrNull { candidate ->
            candidate.name == methodName &&
                candidate.parameterCount == arguments.size &&
                candidate.parameterTypes.indices.all { index ->
                    candidate.parameterTypes[index].isAssignableFrom(arguments[index].javaClass)
                }
        } ?: error("${target.javaClass.name}.$methodName() is unavailable")
        return method.invoke(target, *arguments)
    }
}
