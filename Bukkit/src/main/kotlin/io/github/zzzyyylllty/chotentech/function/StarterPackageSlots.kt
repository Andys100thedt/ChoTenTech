package io.github.zzzyyylllty.chotentech.function

/** Plans free warehouse slots without changing cargo or consuming the one-time starter entitlement. */
internal object StarterPackageSlots {
    data class Allocation(val entryIndex: Int, val slot: Int, val amount: Int)

    /** [items] holds quantity to stack-limit pairs; null means the complete package cannot fit. */
    fun allocate(
        capacity: Int,
        occupied: Set<Int>,
        items: List<Pair<Int, Int>>,
        requireAll: Boolean,
    ): List<Allocation>? {
        require(capacity >= 0) { "Warehouse capacity must be nonnegative" }
        items.forEach { (quantity, stackLimit) ->
            require(quantity >= 0 && stackLimit > 0) { "Invalid starter quantity or stack limit" }
        }
        if (requireAll) {
            val freeSlots = capacity.toLong() - occupied.count { it in 1..capacity }
            val requiredSlots = items.sumOf { (quantity, stackLimit) ->
                (quantity.toLong() + stackLimit - 1L) / stackLimit
            }
            if (requiredSlots > freeSlots) return null
        }

        val allocations = mutableListOf<Allocation>()
        var slot = 1L
        for ((entryIndex, entry) in items.withIndex()) {
            val (quantity, stackLimit) = entry
            var remaining = quantity
            while (remaining > 0) {
                while (slot <= capacity && slot.toInt() in occupied) slot++
                if (slot > capacity) return if (requireAll) null else allocations
                val amount = minOf(remaining, stackLimit)
                allocations += Allocation(entryIndex, slot.toInt(), amount)
                slot++
                remaining -= amount
            }
        }
        return allocations
    }
}
