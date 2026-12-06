package io.github.zzzyyylllty.chotentech.function.postal

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LegacyMagazinePayloadTest {
    @Test
    fun `missing legacy payload is empty`() {
        assertTrue(LegacyMagazinePayload.isEmpty(null))
    }

    @Test
    fun `blank and delimiter-only CSV strings contain no ammunition`() {
        for (payload in listOf("", " ", "\t\n", ",", ",,", " , \t,\n , ")) {
            assertTrue(LegacyMagazinePayload.isEmpty(payload), "payload=$payload")
        }
    }

    @Test
    fun `any nonblank CSV entry makes the magazine nonempty`() {
        for (payload in listOf("arrow", " arrow ", ",arrow,,", "first, second", ", ,arrow, ")) {
            assertFalse(LegacyMagazinePayload.isEmpty(payload), "payload=$payload")
        }
    }

    @Test
    fun `empty or whitespace-only string lists contain no ammunition`() {
        assertTrue(LegacyMagazinePayload.isEmpty(emptyList<String>()))
        assertTrue(LegacyMagazinePayload.isEmpty(listOf("", " ", "\t\n")))
    }

    @Test
    fun `any ammunition id in a string list makes the magazine nonempty`() {
        assertFalse(LegacyMagazinePayload.isEmpty(listOf("arrow")))
        assertFalse(LegacyMagazinePayload.isEmpty(listOf("", " arrow ", " ")))
        assertFalse(LegacyMagazinePayload.isEmpty(listOf("first", "second")))
    }

    @Test
    fun `compound filled field accepts empty legacy encodings`() {
        val payloads: List<Any> = listOf(
            emptyMap<String, Any?>(),
            mapOf("filled" to null),
            mapOf("filled" to ""),
            mapOf("filled" to " , , "),
            mapOf("filled" to emptyList<String>()),
            mapOf("filled" to listOf("", " ")),
            mapOf("capacity" to 30),
        )

        for (payload in payloads) {
            assertTrue(LegacyMagazinePayload.isEmpty(payload), "payload=$payload")
        }
    }

    @Test
    fun `compound filled field cannot hide ammunition among empty entries`() {
        val payloads = listOf(
            mapOf("filled" to "arrow"),
            mapOf("filled" to " ,arrow, "),
            mapOf("filled" to listOf("", " arrow ", " ")),
            mapOf("filled" to "arrow", "capacity" to 30),
        )

        for (payload in payloads) {
            assertFalse(LegacyMagazinePayload.isEmpty(payload), "payload=$payload")
        }
    }

    @Test
    fun `unknown payload types are rejected instead of treated as empty`() {
        val payloads: List<Any> = listOf(
            0, 1L, 0.0, false, true,
            byteArrayOf(), intArrayOf(), arrayOf<String>(), emptySet<String>(),
            object {
                override fun toString(): String = ""
            },
        )

        for (payload in payloads) {
            assertFalse(LegacyMagazinePayload.isEmpty(payload), "type=${payload.javaClass.name}")
        }
    }

    @Test
    fun `non-string list elements are rejected even if they could look empty`() {
        val payloads: List<Any> = listOf(
            listOf(null),
            listOf(0),
            listOf(false),
            listOf(emptyMap<String, String>()),
            listOf(emptyList<String>()),
            listOf("", 0),
        )

        for (payload in payloads) {
            assertFalse(LegacyMagazinePayload.isEmpty(payload), "payload=$payload")
        }
    }

    @Test
    fun `unreadable compound filled fields are rejected`() {
        val values: List<Any> = listOf(0, false, listOf(null), listOf("", 0))

        for (value in values) {
            assertFalse(LegacyMagazinePayload.isEmpty(mapOf("filled" to value)), "filled=$value")
        }
    }
}
