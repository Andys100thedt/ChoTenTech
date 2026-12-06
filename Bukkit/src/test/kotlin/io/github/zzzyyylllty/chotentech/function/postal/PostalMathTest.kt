package io.github.zzzyyylllty.chotentech.function.postal

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class PostalMathTest {
    private val day = 86_400_000L
    private val arrival = 1_000L

    @Test
    fun `fees multiply each unit fee by quantity before applying multiplier`() {
        assertEquals(78L, PostalMath.fee(10L, listOf(3L to 4, 7L to 8), 1.0))
        assertEquals(39L, PostalMath.fee(10L, listOf(3L to 4, 7L to 8), 0.5))
        assertEquals(0L, PostalMath.fee(0L, emptyList(), 1.0))
        assertEquals(10L, PostalMath.fee(10L, listOf(Long.MAX_VALUE to 0), 1.0))
    }

    @Test
    fun `fees round up only once after applying multiplier`() {
        assertEquals(2L, PostalMath.fee(1L, listOf(1L to 2), 0.5))
        assertEquals(1L, PostalMath.fee(1L, emptyList(), 0.01))
        assertEquals(3L, PostalMath.fee(100L, emptyList(), 0.03))
        assertEquals(0L, PostalMath.fee(10L, emptyList(), 0.0))
        assertEquals(Long.MAX_VALUE, PostalMath.fee(Long.MAX_VALUE, emptyList(), 1.0))
        // Above Double's exact integer range: do not silently round the input fee down.
        assertEquals(9_007_199_254_740_993L, PostalMath.fee(9_007_199_254_740_993L, emptyList(), 1.0))
    }

    @Test
    fun `default delivery adds three minutes for each slot beyond five`() {
        assertEquals(1_800_000L, PostalMath.delayMillis(5, 30.0, 5, 3.0))
        assertEquals(1_980_000L, PostalMath.delayMillis(6, 30.0, 5, 3.0))
        assertEquals(2_160_000L, PostalMath.delayMillis(7, 30.0, 5, 3.0))
    }

    @Test
    fun `five and six slots are included but seventh adds time`() {
        assertEquals(600_000L, PostalMath.delayMillis(5, 10.0, 6, 2.0))
        assertEquals(600_000L, PostalMath.delayMillis(6, 10.0, 6, 2.0))
        assertEquals(720_000L, PostalMath.delayMillis(7, 10.0, 6, 2.0))
        assertEquals(840_000L, PostalMath.delayMillis(8, 10.0, 6, 2.0))
    }

    @Test
    fun `permission slot adjustments precede threshold and time multiplier`() {
        assertEquals(300_000L, PostalMath.delayMillis(7, 10.0, 6, 2.0, -1, 0.5))
        assertEquals(360_000L, PostalMath.delayMillis(6, 10.0, 6, 2.0, 1, 0.5))
        assertEquals(600_000L, PostalMath.delayMillis(7, 10.0, 6, 2.0, Int.MIN_VALUE))
        assertEquals(1_440_000L, PostalMath.delayMillis(7, 10.0, 6, 2.0, multiplier = 2.0))
        assertEquals(0L, PostalMath.delayMillis(7, 10.0, 6, 2.0, multiplier = 0.0))
    }

    @Test
    fun `delay rounds fractional milliseconds up only after multiplying`() {
        assertEquals(1L, PostalMath.delayMillis(0, 0.000001, 0, 0.0))
        assertEquals(3L, PostalMath.delayMillis(0, 0.0001, 0, 0.0, multiplier = 0.5))
        assertEquals(0L, PostalMath.delayMillis(0, 0.0, 0, 0.0))
        assertEquals(60_000L, PostalMath.delayMillis(1, 0.0, 0, 1.0))
    }

    @Test
    fun `slot adjustments use widened arithmetic instead of wrapping`() {
        assertEquals(
            257_698_037_640_000L,
            PostalMath.delayMillis(Int.MAX_VALUE, 0.0, 0, 1.0, Int.MAX_VALUE)
        )
    }

    @Test
    fun `overdue fee is zero before arrival and through exactly three days`() {
        for (now in listOf(0L, arrival - 1, arrival, arrival + 3 * day - 1, arrival + 3 * day)) {
            assertEquals(0L, PostalMath.overdueFee(100L, arrival, now), "now=$now")
        }
        assertEquals(10L, PostalMath.overdueFee(100L, arrival, arrival + 3 * day + 1))
    }

    @Test
    fun `each commenced overdue day charges without advancing at exact day end`() {
        assertEquals(10L, PostalMath.overdueFee(100L, arrival, arrival + 4 * day - 1))
        assertEquals(10L, PostalMath.overdueFee(100L, arrival, arrival + 4 * day))
        assertEquals(20L, PostalMath.overdueFee(100L, arrival, arrival + 4 * day + 1))
        assertEquals(30L, PostalMath.overdueFee(100L, arrival, arrival + 6 * day))
    }

    @Test
    fun `overdue fees round up and cap at the original fee by default`() {
        assertEquals(11L, PostalMath.overdueFee(101L, arrival, arrival + 3 * day + 1))
        assertEquals(90L, PostalMath.overdueFee(100L, arrival, arrival + 12 * day))
        assertEquals(100L, PostalMath.overdueFee(100L, arrival, arrival + 12 * day + 1))
        assertEquals(100L, PostalMath.overdueFee(100L, arrival, Long.MAX_VALUE))
        assertEquals(Long.MAX_VALUE, PostalMath.overdueFee(Long.MAX_VALUE, 0L, Long.MAX_VALUE))
        assertEquals(0L, PostalMath.overdueFee(0L, arrival, Long.MAX_VALUE))
    }

    @Test
    fun `overdue configuration supports fractional free days custom rates and zeroes`() {
        val freeEnd = arrival + day / 2
        assertEquals(0L, PostalMath.overdueFee(100L, arrival, freeEnd, freeDays = 0.5))
        assertEquals(25L, PostalMath.overdueFee(100L, arrival, freeEnd + 1, 0.5, 0.25, 0.4))
        assertEquals(40L, PostalMath.overdueFee(100L, arrival, freeEnd + day + 1, 0.5, 0.25, 0.4))
        assertEquals(10L, PostalMath.overdueFee(100L, arrival, arrival + 1, freeDays = 0.0))
        assertEquals(0L, PostalMath.overdueFee(100L, arrival, Long.MAX_VALUE, dailyRate = 0.0))
        assertEquals(0L, PostalMath.overdueFee(100L, arrival, Long.MAX_VALUE, maxRate = 0.0))
    }

    @Test
    fun `overdue free window does not overflow when arrival is near Long max`() {
        assertEquals(0L, PostalMath.overdueFee(100L, Long.MAX_VALUE - 1, Long.MAX_VALUE))
        assertEquals(0L, PostalMath.overdueFee(100L, 0L, Long.MAX_VALUE, freeDays = Double.MAX_VALUE))
        assertEquals(100L, PostalMath.overdueFee(100L, 0L, Long.MAX_VALUE, dailyRate = Double.MAX_VALUE))
    }

    @Test
    fun `fees reject negative prices quantities and invalid multipliers`() {
        invalid { PostalMath.fee(-1L, emptyList(), 1.0) }
        invalid { PostalMath.fee(0L, listOf(-1L to 0), 1.0) }
        invalid { PostalMath.fee(0L, listOf(0L to -1), 1.0) }
        for (value in invalidDoubles()) {
            invalid { PostalMath.fee(0L, emptyList(), value) }
        }
    }

    @Test
    fun `delay rejects negative slots thresholds and invalid configuration doubles`() {
        invalid { PostalMath.delayMillis(-1, 0.0, 0, 0.0) }
        invalid { PostalMath.delayMillis(0, 0.0, -1, 0.0) }
        for (value in invalidDoubles()) {
            invalid { PostalMath.delayMillis(0, value, 0, 0.0) }
            invalid { PostalMath.delayMillis(0, 0.0, 0, value) }
            invalid { PostalMath.delayMillis(0, 0.0, 0, 0.0, multiplier = value) }
        }
    }

    @Test
    fun `overdue validates all configuration even before arrival`() {
        invalid { PostalMath.overdueFee(-1L, 0L, 0L) }
        invalid { PostalMath.overdueFee(0L, -1L, 0L) }
        invalid { PostalMath.overdueFee(0L, 0L, -1L) }
        for (value in invalidDoubles()) {
            invalid { PostalMath.overdueFee(0L, 1L, 0L, freeDays = value) }
            invalid { PostalMath.overdueFee(0L, 1L, 0L, dailyRate = value) }
            invalid { PostalMath.overdueFee(0L, 1L, 0L, maxRate = value) }
        }
    }

    @Test
    fun `fee rejects product subtotal and rounded result overflow`() {
        overflow { PostalMath.fee(0L, listOf(Long.MAX_VALUE to 2), 1.0) }
        overflow { PostalMath.fee(Long.MAX_VALUE, listOf(1L to 1), 1.0) }
        overflow { PostalMath.fee(Long.MAX_VALUE, listOf(1L to 1), 0.0) }
        overflow { PostalMath.fee(Long.MAX_VALUE, emptyList(), 2.0) }
        overflow { PostalMath.fee(1L, emptyList(), Double.MAX_VALUE) }
    }

    @Test
    fun `delay and overdue fees reject overflowing final results`() {
        overflow { PostalMath.delayMillis(0, Double.MAX_VALUE, 0, 0.0) }
        overflow { PostalMath.delayMillis(Int.MAX_VALUE, 0.0, 0, Double.MAX_VALUE) }
        overflow { PostalMath.delayMillis(0, 1.0, 0, 0.0, multiplier = Double.MAX_VALUE) }
        overflow { PostalMath.overdueFee(Long.MAX_VALUE, 0L, 1L, 0.0, 2.0, 2.0) }
    }

    private fun invalidDoubles() = listOf(-1.0, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)

    private fun invalid(block: () -> Unit) {
        assertThrows(IllegalArgumentException::class.java) { block() }
    }

    private fun overflow(block: () -> Unit) {
        assertThrows(ArithmeticException::class.java) { block() }
    }
}
