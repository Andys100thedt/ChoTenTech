package io.github.zzzyyylllty.chotentech.friend

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class LegacyFriendsImportTest {
    @Test
    fun `failed friend save invalidates cache and retry persists the uncommitted addition`() {
        var persisted = setOf("existing")
        var cached: MutableSet<String>? = null
        var fail = true
        var invalidations = 0
        fun runImport() = importLegacyFriends(
            friends = listOf("legacy"),
            readFriends = { cached ?: persisted.toMutableSet().also { cached = it } },
            save = {
                if (fail) error("write failed")
                persisted = cached!!.toSet()
            },
            invalidate = { cached = null; invalidations++ },
        )
        assertThrows(IllegalStateException::class.java) { runImport() }
        assertNull(cached)
        assertEquals(setOf("existing"), persisted)
        fail = false
        runImport()
        assertEquals(setOf("existing", "legacy"), persisted)
        assertEquals(1, invalidations)
        runImport()
        assertEquals(setOf("existing", "legacy"), persisted)
    }

    @Test
    fun `an uncertain friend commit can be safely retried from persisted state`() {
        var persisted = emptySet<String>()
        var cache: MutableSet<String>? = mutableSetOf()
        assertThrows(IllegalStateException::class.java) {
            importLegacyFriends(listOf("friend"), { cache!! }, {
                persisted = cache!!.toSet()
                error("response lost")
            }, { cache = null })
        }
        importLegacyFriends(listOf("friend"), { persisted.toMutableSet() },
            { error("identical persisted friends should not be rewritten") }, {})
        assertEquals(setOf("friend"), persisted)
    }

    @Test
    fun `batch failure prevents completion and preserves unprocessed source entries`() {
        val source = listOf("first", "failed", "last")
        val saved = mutableSetOf<String>()
        var completed = false
        assertThrows(IllegalStateException::class.java) {
            for (id in source) importLegacyFriends(listOf("friend"), { mutableSetOf() }, {
                if (id == "failed") error("unreadable player")
                saved.add(id)
            }, {})
            completed = true
        }
        assertFalse(completed)
        assertEquals(setOf("first"), saved)
        assertEquals(3, source.size)
    }
}
