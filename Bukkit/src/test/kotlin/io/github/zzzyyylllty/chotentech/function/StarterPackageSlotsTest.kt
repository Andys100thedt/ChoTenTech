package io.github.zzzyyylllty.chotentech.function

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class StarterPackageSlotsTest {
    @Test
    fun `two entries with 35 of 36 slots occupied reject the full package`() {
        val occupied = (1..35).toMutableSet()
        val before = occupied.toSet()

        val result = StarterPackageSlots.allocate(
            capacity = 36,
            occupied = occupied,
            items = listOf(1 to 64, 1 to 64),
            requireAll = true,
        )

        assertNull(result)
        assertEquals(before, occupied)
    }

    @Test
    fun `two entries with 35 of 36 slots occupied retain the legacy partial grant`() {
        val result = StarterPackageSlots.allocate(
            capacity = 36,
            occupied = (1..35).toSet(),
            items = listOf(1 to 64, 1 to 64),
            requireAll = false,
        )

        assertEquals(listOf(Triple(0, 36, 1)), result?.map { Triple(it.entryIndex, it.slot, it.amount) })
    }

    @Test
    fun `a full warehouse rejects a required package and gives no partial allocations`() {
        for (requireAll in listOf(true, false)) {
            val result = StarterPackageSlots.allocate(
                capacity = 36,
                occupied = (1..36).toSet(),
                items = listOf(1 to 64, 1 to 64),
                requireAll = requireAll,
            )

            if (requireAll) assertNull(result)
            else assertEquals(emptyList<Triple<Int, Int, Int>>(), result?.map { Triple(it.entryIndex, it.slot, it.amount) })
        }
    }

    @Test
    fun `two entries exactly fill the two remaining warehouse slots`() {
        val result = StarterPackageSlots.allocate(
            capacity = 36,
            occupied = (1..34).toSet(),
            items = listOf(64 to 64, 16 to 16),
            requireAll = true,
        )

        assertEquals(
            listOf(Triple(0, 35, 64), Triple(1, 36, 16)),
            result?.map { Triple(it.entryIndex, it.slot, it.amount) },
        )
    }

    @Test
    fun `sparse free slots are filled in ascending order without touching occupied slots`() {
        val occupied = linkedSetOf(7, 1, 5, 3)
        val before = occupied.toList()
        val result = StarterPackageSlots.allocate(
            capacity = 8,
            occupied = occupied,
            items = listOf(2 to 1, 2 to 1),
            requireAll = true,
        )

        assertEquals(
            listOf(Triple(0, 2, 1), Triple(0, 4, 1), Triple(1, 6, 1), Triple(1, 8, 1)),
            result?.map { Triple(it.entryIndex, it.slot, it.amount) },
        )
        assertEquals(before, occupied.toList())
        assertTrue(requireNotNull(result).none { it.slot in occupied })
    }

    @Test
    fun `each entry uses its own stack limit and preserves all quantities`() {
        val result = StarterPackageSlots.allocate(
            capacity = 6,
            occupied = emptySet(),
            items = listOf(130 to 64, 33 to 16),
            requireAll = true,
        )

        assertEquals(
            listOf(
                Triple(0, 1, 64), Triple(0, 2, 64), Triple(0, 3, 2),
                Triple(1, 4, 16), Triple(1, 5, 16), Triple(1, 6, 1),
            ),
            result?.map { Triple(it.entryIndex, it.slot, it.amount) },
        )
    }

    @Test
    fun `partial mode truncates a stack-split entry when it runs out of space`() {
        val result = StarterPackageSlots.allocate(
            capacity = 2,
            occupied = emptySet(),
            items = listOf(130 to 64, 1 to 1),
            requireAll = false,
        )

        assertEquals(
            listOf(Triple(0, 1, 64), Triple(0, 2, 64)),
            result?.map { Triple(it.entryIndex, it.slot, it.amount) },
        )
    }

    @Test
    fun `full mode rejects a stack-split entry if only part of it fits`() {
        val result = StarterPackageSlots.allocate(
            capacity = 2,
            occupied = emptySet(),
            items = listOf(130 to 64),
            requireAll = true,
        )

        assertNull(result)
    }

    @Test
    fun `partial grants do not mutate occupied slots or the requested quantities`() {
        val occupied = linkedSetOf(1, 3)
        val items = mutableListOf(65 to 64, 2 to 1)
        val beforeOccupied = occupied.toList()
        val beforeItems = items.toList()

        val result = StarterPackageSlots.allocate(4, occupied, items, requireAll = false)

        assertEquals(
            listOf(Triple(0, 2, 64), Triple(0, 4, 1)),
            result?.map { Triple(it.entryIndex, it.slot, it.amount) },
        )
        assertEquals(beforeOccupied, occupied.toList())
        assertEquals(beforeItems, items)
    }
}
