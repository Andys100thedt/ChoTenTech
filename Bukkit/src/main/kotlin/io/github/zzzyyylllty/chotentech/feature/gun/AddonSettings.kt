package io.github.zzzyyylllty.chotentech.feature.gun

import io.github.zzzyyylllty.chotentech.util.devLog
import org.bukkit.configuration.file.YamlConfiguration
import taboolib.common.platform.function.getDataFolder
import taboolib.common.platform.function.releaseResourceFile
import java.io.File
import java.util.Locale
import kotlin.random.Random

internal val ADDON_LEVELS = 0..10

internal object AddonSettings {
    private const val FILE_NAME = "addons-setting.yml"
    private val hexColor = Regex("#[0-9a-fA-F]{6}")

    private data class Provider(val name: String, val color: String)
    private data class Label(val icon: String, val prompt: String)
    private data class Quality(val name: String, val color: String, val labels: Map<String, Label>)
    private data class Settings(
        val providers: Map<String, Provider>,
        val qualities: Map<Int, Quality>,
        val weights: Map<Int, Long>,
    )

    @Volatile
    private var settings: Settings? = null
    private val defaults by lazy {
        val resource = checkNotNull(javaClass.getResourceAsStream("/$FILE_NAME"))
        resource.bufferedReader(Charsets.UTF_8).use { reader ->
            YamlConfiguration().apply { load(reader) }
        }
    }
    private val defaultSettings by lazy { parse(defaults) }

    fun load() {
        settings = try {
            val file = File(getDataFolder(), FILE_NAME)
            if (!file.exists()) releaseResourceFile(FILE_NAME, false)
            val config = YamlConfiguration().apply { load(file) }
            parse(config)
        } catch (e: Exception) {
            devLog("[Gun] 读取 $FILE_NAME 失败，沿用配件配置: ${e.message}")
            settings ?: defaultSettings
        }
    }

    fun rollLevel(): Int {
        val weights = (settings ?: defaultSettings).weights
        var roll = Random.nextLong(weights.values.sum())
        for ((level, weight) in weights) {
            if (roll < weight) return level
            roll -= weight
        }
        error("配件等级权重无效")
    }

    fun lore(providerId: String?, level: Int): List<String> {
        val current = settings ?: defaultSettings
        val provider = current.providers[providerId]
        val quality = current.qualities.getValue(level)
        val label = quality.labels[providerId]
        val rating = if (label == null) "<${quality.color}>${quality.name}"
        else "${label.icon}<${quality.color}>${label.prompt} (${quality.name})"
        return buildList {
            if (providerId != null) {
                add("<!i><yellow>所属组织: <${provider?.color ?: "#CCCCCC"}>${provider?.name ?: providerId}")
            }
            add("<!i><yellow>配件品质: $rating")
        }
    }

    private fun parse(config: YamlConfiguration): Settings {
        val providerIds = (
            defaults.getConfigurationSection("providers")?.getKeys(false).orEmpty() +
                config.getConfigurationSection("providers")?.getKeys(false).orEmpty()
            )
        fun string(path: String): String? = config.getString(path) ?: defaults.getString(path)
        fun color(path: String): String =
            string(path)?.takeIf(hexColor::matches) ?: defaults.getString(path) ?: "#CCCCCC"

        val providers = providerIds.associate { id ->
            id.uppercase(Locale.ROOT) to Provider(string("providers.$id.chinese") ?: id, color("providers.$id.color"))
        }
        val qualities = ADDON_LEVELS.associateWith { level ->
            val path = "levels.$level"
            val labels = providerIds.mapNotNull { id ->
                val providerPath = "$path.perProvider.$id"
                val prompt = string("$providerPath.prompt")?.takeIf(String::isNotBlank) ?: return@mapNotNull null
                id.uppercase(Locale.ROOT) to Label(string("$providerPath.icon").orEmpty(), prompt)
            }.toMap()
            Quality(checkNotNull(string("$path.chinese")), color("$path.color"), labels)
        }
        val weightConfig = config.getConfigurationSection("random.levels") ?: defaults.getConfigurationSection("random.levels")
        val weights = ADDON_LEVELS.associateWith { level -> (weightConfig?.getInt(level.toString()) ?: 0).toLong() }
        require(weights.values.all { it >= 0 } && weights.values.any { it > 0 }) { "random.levels 必须包含正权重，且权重不能为负" }
        return Settings(providers, qualities, weights)
    }
}
