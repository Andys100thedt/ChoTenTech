package io.github.zzzyyylllty.chotentech.function.postal

import java.math.BigDecimal
import java.math.RoundingMode

/** Postal calculations independent of Bukkit, using decimal configuration values without floating-point rounding drift. */
object PostalMath {
    private val MILLIS_PER_MINUTE = BigDecimal.valueOf(60_000L)
    private val MILLIS_PER_DAY = BigDecimal.valueOf(86_400_000L)

    /**
     * Adds each unit fee times its quantity to [base], then applies [multiplier] and rounds up once.
     * Invalid inputs throw [IllegalArgumentException]; integer subtotal or result overflow throws [ArithmeticException].
     */
    fun fee(base: Long, extras: List<Pair<Long, Int>>, multiplier: Double): Long =
        fee(base, extras, nonnegativeDecimal(multiplier, "multiplier"))

    fun fee(base: Long, extras: List<Pair<Long, Int>>, multiplier: BigDecimal): Long {
        require(base >= 0) { "base must be nonnegative" }
        require(multiplier.signum() >= 0) { "multiplier must be nonnegative" }
        val factor = multiplier
        var subtotal = base
        for ((unitFee, quantity) in extras) {
            require(unitFee >= 0) { "unit fee must be nonnegative" }
            require(quantity >= 0) { "quantity must be nonnegative" }
            subtotal = Math.addExact(subtotal, Math.multiplyExact(unitFee, quantity.toLong()))
        }
        return ceilLong(BigDecimal.valueOf(subtotal).multiply(factor))
    }

    /**
     * Only effective slots above [includedSlots] add time; a negative adjustment may reduce slots to zero.
     * Inputs other than [slotAdjustment] must be nonnegative and doubles must be finite.
     * Invalid inputs throw [IllegalArgumentException]; result overflow throws [ArithmeticException].
     */
    fun delayMillis(
        slots: Int,
        baseMinutes: Double,
        includedSlots: Int,
        extraMinutes: Double,
        slotAdjustment: Int = 0,
        multiplier: Double = 1.0
    ): Long = delayMillis(slots, baseMinutes, includedSlots, extraMinutes, slotAdjustment,
        nonnegativeDecimal(multiplier, "multiplier"))

    fun delayMillis(
        slots: Int,
        baseMinutes: Double,
        includedSlots: Int,
        extraMinutes: Double,
        slotAdjustment: Int,
        multiplier: BigDecimal
    ): Long {
        require(slots >= 0) { "slots must be nonnegative" }
        require(includedSlots >= 0) { "includedSlots must be nonnegative" }
        val base = nonnegativeDecimal(baseMinutes, "baseMinutes")
        val extra = nonnegativeDecimal(extraMinutes, "extraMinutes")
        require(multiplier.signum() >= 0) { "multiplier must be nonnegative" }
        val factor = multiplier
        // Widen before adding: permission adjustments must not wrap an Int slot count.
        val effectiveSlots = (slots.toLong() + slotAdjustment.toLong()).coerceAtLeast(0L)
        val excessSlots = (effectiveSlots - includedSlots.toLong()).coerceAtLeast(0L)
        val minutes = base.add(extra.multiply(BigDecimal.valueOf(excessSlots)))
        return ceilLong(minutes.multiply(factor).multiply(MILLIS_PER_MINUTE))
    }

    /**
     * No fee is due before arrival or through the free window (inclusive). Each commenced day after
     * that window adds [dailyRate] of [originalFee], capped at [maxRate], with the final fee rounded up.
     * Timestamps are nonnegative epoch milliseconds. Invalid inputs throw [IllegalArgumentException];
     * a final fee outside Long's range throws [ArithmeticException].
     */
    fun overdueFee(
        originalFee: Long,
        arrivalAt: Long,
        now: Long,
        freeDays: Double = 3.0,
        dailyRate: Double = 0.1,
        maxRate: Double = 1.0
    ): Long {
        require(originalFee >= 0) { "originalFee must be nonnegative" }
        require(arrivalAt >= 0) { "arrivalAt must be nonnegative" }
        require(now >= 0) { "now must be nonnegative" }
        val freeWindow = nonnegativeDecimal(freeDays, "freeDays").multiply(MILLIS_PER_DAY)
        val daily = nonnegativeDecimal(dailyRate, "dailyRate")
        val cap = nonnegativeDecimal(maxRate, "maxRate")
        if (now <= arrivalAt) return 0L

        // Subtract elapsed times rather than adding the free window to the arrival timestamp.
        val overdueMillis = BigDecimal.valueOf(now - arrivalAt).subtract(freeWindow)
        if (overdueMillis.signum() <= 0) return 0L
        val commencedDays = overdueMillis.divide(MILLIS_PER_DAY, 0, RoundingMode.CEILING)
        val rate = daily.multiply(commencedDays).min(cap)
        return ceilLong(BigDecimal.valueOf(originalFee).multiply(rate))
    }

    private fun nonnegativeDecimal(value: Double, name: String): BigDecimal {
        require(value.isFinite() && value >= 0.0) { "$name must be finite and nonnegative" }
        return BigDecimal.valueOf(value)
    }

    private fun ceilLong(value: BigDecimal): Long = value.setScale(0, RoundingMode.CEILING).longValueExact()
}
