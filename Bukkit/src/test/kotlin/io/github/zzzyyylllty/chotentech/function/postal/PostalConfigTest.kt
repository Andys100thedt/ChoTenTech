package io.github.zzzyyylllty.chotentech.function.postal

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import taboolib.library.configuration.ConfigurationSection
import java.lang.reflect.Proxy
import java.math.BigDecimal

class PostalConfigTest {
    @Test
    fun `destination faction selects configured profile currency`() {
        val settings = settings("money", mapOf(
            "factions" to mapOf("MEG" to "money", "BNTG" to "point", "UEC" to "tape"),
            "currencies" to mapOf("money" to mapOf("base-fee" to 5000), "point" to mapOf("base-fee" to 500)),
        ))
        val factions = settings.getConfigurationSection("factions")
        val currencies = settings.getConfigurationSection("currencies")
        assertEquals("money", PostalConfig.currency(factions, currencies, "meg"))
        assertEquals("point", PostalConfig.currency(factions, currencies, "BNTG"))
        assertNull(PostalConfig.currency(factions, currencies, "UEC"))
        assertNull(PostalConfig.currency(factions, currencies, "UNKNOWN"))
    }

    @Test
    fun `dotted item IDs take priority over a different quality fallback`() {
        val settings = settings("money", mapOf(
            "warehouse-postal" to mapOf(
                "items" to mapOf("weapon" to mapOf("pistol" to mapOf("money" to 1000L))),
                "qualities" to mapOf("D" to mapOf("money" to 20L, "point" to 2L)),
            ),
        ))
        assertEquals(1000L, PostalConfig.unitFee(settings, "weapon.pistol", "D", "money"))
        assertEquals(2L, PostalConfig.unitFee(settings, "weapon.pistol", "D", "point"))
        assertEquals(20L, PostalConfig.unitFee(settings, "unknown", "d", "money"))
        assertNull(PostalConfig.unitFee(settings, "unknown", null, "money"))
        assertNull(PostalConfig.unitFee(settings, "unknown", "UNKNOWN", "money"))
    }

    @Test
    fun `partial base capacity override inherits global defaults and expansions`() {
        val settings = settings("money", mapOf("warehouse-postal" to mapOf(
            "default-slots" to 18,
            "max-total-slots" to 54,
            "base" to mapOf("ALP" to mapOf("max-total-slots" to 72)),
            "expansions" to mapOf("default" to mapOf(
                "vip" to mapOf("permission" to "postal.vip", "slots" to 9),
            )),
        )))
        val root = settings.getConfigurationSection("warehouse-postal")!!
        fun capacity(base: String, permitted: Boolean): Int = PostalConfig.capacity(
            base, root.getConfigurationSection("base"), root.getInt("default-slots"),
            root.getInt("max-total-slots"), root.getConfigurationSection("expansions"),
        ) { permitted && it == "postal.vip" }
        assertEquals(27, capacity("ALP", true))
        assertEquals(18, capacity("ALP", false))
        assertEquals(27, capacity("BET", true))
    }

    @Test
    fun `zero item surcharge overrides a nonzero quality surcharge`() {
        val settings = settings("money", mapOf("warehouse-postal" to mapOf(
            "items" to mapOf("free-item" to mapOf("money" to 0L)),
            "qualities" to mapOf("D" to mapOf("money" to 20L)),
        )))
        assertEquals(0L, PostalConfig.unitFee(settings, "free-item", "D", "money"))
    }

    @Test
    fun `stacked permission multipliers stay decimal until final rounding`() {
        val settings = settings("money", mapOf("warehouse-postal" to mapOf("permission-modifiers" to mapOf(
            "first" to mapOf("permission" to "postal.first", "fee-multiplier" to 0.8, "delay-multiplier" to 0.8, "delay-slot-adjustment" to -1),
            "second" to mapOf("permission" to "postal.second", "fee-multiplier" to 0.9, "delay-multiplier" to 0.9, "delay-slot-adjustment" to -2),
            "ungranted" to mapOf("permission" to "postal.ungranted", "fee-multiplier" to 0.0, "delay-slot-adjustment" to -100),
        ))))
        val modifiers = PostalConfig.modifiers(settings) { it != "postal.ungranted" }
        assertEquals(BigDecimal("0.72"), modifiers.feeMultiplier)
        assertEquals(BigDecimal("0.72"), modifiers.delayMultiplier)
        assertEquals(-3, modifiers.slotAdjustment)
        assertEquals(72L, PostalMath.fee(100L, emptyList(), modifiers.feeMultiplier))
        assertEquals(1_296_000L, PostalMath.delayMillis(8, 30.0, 5, 3.0, modifiers.slotAdjustment, modifiers.delayMultiplier))
    }

    @Test
    fun `invalid permission multipliers are rejected instead of making shipping free`() {
        for (value in listOf("-1", "NaN", "Infinity", "not-a-number")) {
            val settings = settings("money", mapOf("warehouse-postal" to mapOf("permission-modifiers" to mapOf(
                "invalid" to mapOf("permission" to "postal.invalid", "fee-multiplier" to value),
            ))))
            assertThrows(IllegalArgumentException::class.java) { PostalConfig.modifiers(settings) { true } }
        }
    }

    // A section proxy models TabooLib's dotted-path lookup without its server-only shaded YAML runtime.
    private fun settings(defaultCurrency: String, values: Map<String, Any>): ConfigurationSection {
        fun proxy(basePath: String): ConfigurationSection = Proxy.newProxyInstance(
            ConfigurationSection::class.java.classLoader, arrayOf(ConfigurationSection::class.java),
        ) { _, method, args ->
            fun resolve(path: String?): Any? {
                val combined = listOf(basePath, path.orEmpty()).filter { it.isNotBlank() }.joinToString(".")
                if (combined == "warehouse-postal.default-currency") return defaultCurrency
                return combined.split('.').fold(values as Any?) { current, key -> (current as? Map<*, *>)?.get(key) }
            }
            when (method.name) {
                "getConfigurationSection" -> {
                    val path = args?.firstOrNull() as? String ?: ""
                    val combined = listOf(basePath, path).filter { it.isNotBlank() }.joinToString(".")
                    if (resolve(path) is Map<*, *>) proxy(combined) else null
                }
                "getKeys" -> (resolve(null) as? Map<*, *>)?.keys?.filterIsInstance<String>()?.toSet() ?: emptySet<String>()
                "contains" -> resolve(args?.firstOrNull() as? String) != null
                "getLong" -> (resolve(args?.firstOrNull() as? String) as? Number)?.toLong() ?: (args?.getOrNull(1) as? Number)?.toLong() ?: 0L
                "getInt" -> (resolve(args?.firstOrNull() as? String) as? Number)?.toInt() ?: (args?.getOrNull(1) as? Number)?.toInt() ?: 0
                "getString" -> resolve(args?.firstOrNull() as? String)?.toString() ?: args?.getOrNull(1)
                "get" -> resolve(args?.firstOrNull() as? String) ?: args?.getOrNull(1)
                "toString" -> "ConfigurationSection($basePath)"
                else -> error("Unexpected configuration operation: ${method.name}")
            }
        } as ConfigurationSection
        return proxy("")
    }
}
