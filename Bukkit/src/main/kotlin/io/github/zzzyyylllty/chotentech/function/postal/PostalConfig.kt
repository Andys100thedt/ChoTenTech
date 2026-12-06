package io.github.zzzyyylllty.chotentech.function.postal

import io.github.zzzyyylllty.chotentech.ChoTenTech.config
import org.bukkit.entity.Player
import taboolib.library.configuration.ConfigurationSection
import java.math.BigDecimal

/** Read live configuration; existing consignments retain their paid currency and arrival time. */
object PostalConfig {
    private const val ROOT = "warehouse-postal"
    val enabled get() = config.getBoolean("$ROOT.enabled", true)

    fun currency(faction: String): String? = currency(
        config.getConfigurationSection("$ROOT.factions"),
        config.getConfigurationSection("$ROOT.currencies"),
        faction,
    )

    internal fun currency(factions: ConfigurationSection?, currencies: ConfigurationSection?, faction: String): String? {
        val raw = factions?.getString(faction.uppercase())?.trim() ?: return null
        val currency = currencies?.getKeys(false)?.firstOrNull { it.equals(raw, true) } ?: return null
        return currency.takeIf { it == "money" || it == "point" }
    }

    fun baseFee(currency: String): Long = config.getConfigurationSection("$ROOT.currencies.$currency")
        ?.getLong("base-fee", -1) ?: -1

    fun unitFee(id: String?, tier: String?, currency: String): Long? = unitFee(config, id, tier, currency)

    internal fun unitFee(settings: ConfigurationSection, id: String?, tier: String?, currency: String): Long? {
        fun lookup(path: String, key: String?): Long? {
            if (key.isNullOrBlank()) return null
            // TabooLib resolves dotted item IDs using the same dotted paths as its YAML loader.
            val entry = settings.getConfigurationSection("$path.$key") ?: return null
            return if (entry.contains(currency)) entry.getLong(currency, -1) else null
        }
        return lookup("$ROOT.items", id) ?: lookup("$ROOT.qualities", tier?.uppercase())
    }

    internal fun capacity(
        base: String,
        baseConfig: ConfigurationSection?,
        defaultSlots: Int,
        maxTotalSlots: Int,
        expansionConfig: ConfigurationSection?,
        hasPermission: (String) -> Boolean,
    ): Int {
        val baseSection = baseConfig?.getConfigurationSection(base)
        val initial = (baseSection?.getInt("default-slots", defaultSlots) ?: defaultSlots).coerceAtLeast(0)
        val limit = (baseSection?.getInt("max-total-slots", maxTotalSlots) ?: maxTotalSlots).coerceAtLeast(initial)
        var slots = initial.toLong()
        for (scope in listOf("default", base)) {
            val section = expansionConfig?.getConfigurationSection(scope) ?: continue
            for (key in section.getKeys(false)) {
                val expansion = section.getConfigurationSection(key) ?: continue
                val permission = expansion.getString("permission") ?: continue
                if (hasPermission(permission)) slots += expansion.getInt("slots", 0).coerceAtLeast(0)
            }
        }
        return slots.coerceAtMost(limit.toLong()).toInt()
    }

    fun capacity(player: Player, base: String): Int = capacity(
        base,
        config.getConfigurationSection("$ROOT.base"),
        config.getInt("$ROOT.default-slots", 18),
        config.getInt("$ROOT.max-total-slots", 54),
        config.getConfigurationSection("$ROOT.expansions"),
        player::hasPermission,
    )

    data class Modifiers(val feeMultiplier: BigDecimal, val delayMultiplier: BigDecimal, val slotAdjustment: Int)

    fun modifiers(player: Player): Modifiers = modifiers(config, player::hasPermission)

    internal fun modifiers(settings: ConfigurationSection, hasPermission: (String) -> Boolean): Modifiers {
        var fee = BigDecimal.ONE
        var delay = BigDecimal.ONE
        var adjustment = 0L
        val section = settings.getConfigurationSection("$ROOT.permission-modifiers")
            ?: return Modifiers(fee, delay, 0)
        for (key in section.getKeys(false)) {
            val node = section.getConfigurationSection(key) ?: continue
            val permission = node.getString("permission") ?: continue
            if (!hasPermission(permission)) continue
            fun multiplier(field: String): BigDecimal {
                val parsed = (node.getString(field, "1") ?: "1").toBigDecimalOrNull()
                require(parsed != null && parsed.signum() >= 0) { "邮递倍率 $key.$field 必须是非负有限数值。" }
                return parsed
            }
            fee = fee.multiply(multiplier("fee-multiplier"))
            delay = delay.multiply(multiplier("delay-multiplier"))
            adjustment = Math.addExact(adjustment, node.getInt("delay-slot-adjustment", 0).toLong())
        }
        require(adjustment in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong()) { "邮递计时格数调整溢出。" }
        return Modifiers(fee, delay, adjustment.toInt())
    }

    fun delay(slots: Int, modifiers: Modifiers): Long = PostalMath.delayMillis(
        slots, config.getDouble("$ROOT.delivery.base-minutes", 30.0),
        config.getInt("$ROOT.delivery.included-slots", 5),
        config.getDouble("$ROOT.delivery.extra-minutes-per-slot", 3.0),
        modifiers.slotAdjustment, modifiers.delayMultiplier,
    )

    fun overdue(shipment: PostalShipment, now: Long): Long = PostalMath.overdueFee(
        shipment.fee, shipment.arrivalAt, now,
        config.getDouble("$ROOT.overdue.free-days", 3.0),
        config.getDouble("$ROOT.overdue.daily-rate", 0.1),
        config.getDouble("$ROOT.overdue.max-rate", 1.0),
    )
}
