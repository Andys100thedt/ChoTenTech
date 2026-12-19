package io.github.zzzyyylllty.chotentech.data.profile

import io.github.zzzyyylllty.chotentech.data.PlayerData
import io.github.zzzyyylllty.chotentech.util.jsonUtils
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class LegacyProfileMigrationTest {
    private val uuid = "00000000-0000-0000-0000-000000000001"
    private fun legacy(extra: String = "") = """{
        "playerName":"Legacy","uuid":"$uuid","cid":{"id":42,"type":"NORMAL"},
        "money":123,"point":45,"tape":100,"ltoken":10,"ptoken":5,
        "achievements":{"old":{"completed":true}},"cosmetics":{"hat":"old-hat"},
        "warehouseContents":{"ALP":{"1":"cargo"}}$extra
    }"""

    private class Store(var shared: String? = null) {
        var profile: String? = null
        var sharedWrites = 0
        var profileWrites = 0
        var failShared = false
        var failAfterSharedCommit = false
        var failProfile = false
        fun run(raw: () -> String?, authorized: Boolean = false) = migrateLegacyProfile(
            hasProfile = { profile != null }, readShared = { shared }, readLegacy = raw,
            importAuthorized = { authorized },
            writeShared = {
                sharedWrites++
                if (failShared) error("shared write failed")
                shared = it
                if (failAfterSharedCommit) error("response lost after commit")
            },
            writeProfile = {
                profileWrites++
                if (failProfile) error("profile write failed")
                profile = it.profileJson
            },
        )
    }

    @Test
    fun `first copy repairs missing and explicit null profile fields using real legacy Gson`() {
        for (extra in listOf("", ",\"profileId\":null,\"profileName\":null", ",\"profileId\":\"old\"", ",\"profileName\":\"old\"")) {
            val prepared = prepareLegacyProfile(legacy(extra), null, true)
            val profile = jsonUtils.fromJson(prepared.profileJson, PlayerData::class.java)
            assertEquals("1", profile.profileId)
            assertEquals("Default", profile.profileName)
            assertEquals(123L, profile.money)
            assertEquals(45L, profile.point)
            assertEquals("cargo", profile.warehouseContents["ALP"]?.get(1))
            assertEquals(42L, profile.cid.id)
            assertEquals(0L, profile.tape)
            assertEquals(0L, profile.ltoken)
            assertEquals(0L, profile.ptoken)
            assertTrue(profile.achievements.isEmpty())
            assertTrue(profile.cosmetics.isEmpty())
            val shared = readSharedData(requireNotNull(prepared.sharedJson))
            assertEquals(100L, shared.tape)
            assertTrue(shared.legacyProfileMigrated)
        }
    }

    @Test
    fun `legacy lookup failure aborts before any writes`() {
        val store = Store()
        assertThrows(IllegalStateException::class.java) { store.run({ error("legacy unavailable") }) }
        assertEquals(0, store.sharedWrites)
        assertEquals(0, store.profileWrites)
    }

    @Test
    fun `new players with absent legacy do not require shared import authorization`() {
        for (shared in listOf(null, "{}", """{"friends":["friend"]}""")) {
            val store = Store(shared)
            store.run({ null })
            assertEquals(0, store.sharedWrites)
            assertEquals(0, store.profileWrites)
        }
    }

    @Test
    fun `shared insertion failure cannot leave a migrated profile and retry imports fully`() {
        val store = Store().also { it.failShared = true }
        assertThrows(IllegalStateException::class.java) { store.run({ legacy() }) }
        assertEquals(0, store.profileWrites)
        assertNull(store.shared)
        store.failShared = false
        store.run({ legacy() })
        assertEquals(100L, readSharedData(store.shared!!).tape)
        assertNotNull(store.profile)
    }

    @Test
    fun `restart after profile write failure retains marked assets and subsequent spending`() {
        val store = Store().also { it.failProfile = true }
        assertThrows(IllegalStateException::class.java) { store.run({ legacy() }) }
        val committed = readSharedData(store.shared!!)
        assertTrue(committed.legacyProfileMigrated)
        committed.tape = 7L
        committed.friends.add("new-friend")
        // Only serialized DB rows survive the simulated restart.
        val restarted = Store(jsonUtils.toJson(committed))
        restarted.run({ legacy() })
        assertEquals(0, restarted.sharedWrites)
        assertEquals(7L, readSharedData(restarted.shared!!).tape)
        assertTrue("new-friend" in readSharedData(restarted.shared!!).friends)
        assertNotNull(restarted.profile)
    }

    @Test
    fun `uncertain committed shared write is recognized by persistent marker on retry`() {
        val store = Store().also { it.failAfterSharedCommit = true }
        assertThrows(IllegalStateException::class.java) { store.run({ legacy() }) }
        assertEquals(0, store.profileWrites)
        val restarted = Store(store.shared)
        restarted.run({ legacy() })
        assertEquals(0, restarted.sharedWrites)
        assertNotNull(restarted.profile)
    }

    @Test
    fun `unknown unmarked shared rows require explicit authorization even with zero assets`() {
        for (row in listOf("{}", """{"tape":0,"friends":["friend"]}""", """{"tape":99}""")) {
            val store = Store(row)
            assertThrows(IllegalStateException::class.java) { store.run({ legacy() }) }
            assertEquals(row, store.shared)
            assertEquals(0, store.sharedWrites)
            assertEquals(0, store.profileWrites)
        }
    }

    @Test
    fun `authorized import replaces only legacy assets and preserves unrelated shared progress`() {
        val row = """{
            "activeProfileId":"1","tape":3,"ltoken":2,"ptoken":1,
            "friends":["friend"],"subscriptions":{"vip":{"subscriptionId":"vip","expireTime":999}},
            "meta":{"flag":{"value":"keep"}},"settings":{"values":{"soundEnabled":"false"}},
            "activeRanks":{"title":"rank"},"unlockedEnds":["ending"],"joinCount":8,
            "cid":{"id":88,"type":"CUSTOM"},"cosmetics":{"hat":"new-hat"}
        }"""
        val original = readSharedData(row)
        val prepared = prepareLegacyProfile(legacy(), original, true)
        assertEquals(3L, original.tape)
        assertFalse(original.legacyProfileMigrated)
        val store = Store(row)
        store.run({ legacy() }, authorized = true)
        val result = readSharedData(store.shared!!)
        assertEquals(100L, result.tape)
        assertEquals(10L, result.ltoken)
        assertEquals(5L, result.ptoken)
        assertTrue(result.achievements.getValue("old").completed)
        assertEquals(mapOf("hat" to "old-hat"), result.cosmetics)
        assertEquals(setOf("friend"), result.friends)
        assertEquals(999L, result.subscriptions.getValue("vip").expireTime)
        assertEquals("keep", result.meta.getValue("flag").value)
        assertFalse(result.settings.getBoolean("soundEnabled"))
        assertEquals("rank", result.activeRanks["title"])
        assertEquals(setOf("ending"), result.unlockedEnds)
        assertEquals(8, result.joinCount)
        assertEquals(88L, result.cid.id)
        assertEquals("CUSTOM", result.cid.type)
        assertTrue(result.legacyProfileMigrated)
        assertNotNull(prepared.sharedJson)
        // Retaining the authorization cannot make existing profiles import again.
        store.run({ error("must not read legacy after profile commit") }, authorized = true)
        assertEquals(1, store.sharedWrites)
    }

    @Test
    fun `authorized missing CID is seeded without discarding friends`() {
        val store = Store("""{"cid":null,"friends":["friend"]}""")
        store.run({ legacy() }, authorized = true)
        assertEquals(42L, readSharedData(store.shared!!).cid.id)
        assertEquals(setOf("friend"), readSharedData(store.shared!!).friends)
    }

    @Test
    fun `existing and archived profiles bypass legacy and preserve even unmarked shared data`() {
        val store = Store("""{"tape":7}""").also { it.profile = "archived or active" }
        store.run({ error("must not read stale legacy") }, authorized = true)
        assertEquals(7L, readSharedData(store.shared!!).tape)
        assertEquals(0, store.sharedWrites)
        assertEquals(0, store.profileWrites)
    }

    @Test
    fun `existing profiles require a readable shared row`() {
        for (shared in listOf(null, "", "null", "[]", "{broken", """{"cid":{}}""")) {
            val store = Store(shared).also { it.profile = "existing" }
            assertThrows(Exception::class.java) { store.run({ error("must not read legacy") }) }
            assertEquals(0, store.sharedWrites)
        }
    }

    @Test
    fun `marked retry still requires intact legacy and never creates a blank profile`() {
        for (raw in listOf(null, "", "null", "[]", "{broken", "{}")) {
            val store = Store("""{"legacyProfileMigrated":true}""")
            assertThrows(Exception::class.java) { store.run({ raw }) }
            assertEquals(0, store.sharedWrites)
            assertEquals(0, store.profileWrites)
        }
    }

    @Test
    fun `invalid legacy never writes shared assets before profile conversion completes`() {
        for (raw in listOf("", "null", "[]", "{broken", "{}", legacy(",\"inventoryContents\":42"))) {
            val store = Store()
            assertThrows(Exception::class.java) { store.run({ raw }) }
            assertEquals(0, store.sharedWrites)
            assertEquals(0, store.profileWrites)
        }
    }

    @Test
    fun `mismatched legacy identity fails before the first write`() {
        var writes = 0
        assertThrows(IllegalArgumentException::class.java) {
            migrateLegacyProfile(
                hasProfile = { false }, readShared = { null }, readLegacy = { legacy() },
                expectedUuid = "another-uuid", writeShared = { writes++ }, writeProfile = { writes++ },
            )
        }
        assertEquals(0, writes)
    }

    @Test
    fun `pending selection survives a shared data reload with existing profiles`() {
        val row = jsonUtils.toJson(SharedData(activeProfileId = "", tape = 7L), SharedData::class.java)
        val store = Store(row).also { it.profile = "existing" }

        store.run({ error("must not read legacy for an existing profile") })

        val shared = readSharedData(store.shared!!)
        assertEquals("", shared.activeProfileId)
        assertEquals(7L, shared.tape)
        assertEquals(0, store.sharedWrites)
        assertEquals(0, store.profileWrites)
    }

    @Test
    fun `shared compatibility fields normalize but malformed types fail closed`() {
        val shared = readSharedData("""{"cid":null,"activeRanks":null,"settings":{"values":null},"friends":null}""")
        assertEquals(0L, shared.cid.id)
        assertTrue(shared.activeRanks.isEmpty())
        shared.settings.values["test"] = "value"
        assertTrue(shared.friends.isEmpty())
        assertFalse(shared.legacyProfileMigrated)
        val invalid = listOf(
            "", "null", "[]", "{} {}", "{unquoted:1}", """{"cid":{}}""",
            """{"cid":{"id":"42","type":"NORMAL"}}""", """{"cid":{"id":1,"type":""}}""",
            """{"activeRanks":[]}""", """{"activeRanks":{"title":1}}""",
            """{"tape":"0"}""", """{"tape":1.5}""", """{"legacyProfileMigrated":"true"}""",
            """{"activeProfileId":1}""", """{"activeProfileId":" "}""",
            """{"friends":[null]}""", """{"settings":{"values":{"x":1}}}""",
            """{"achievements":{"x":null}}""",
        )
        for (raw in invalid) assertThrows(Exception::class.java, { readSharedData(raw) }, raw)
    }

    @Test
    fun `strict shared lookup failure cannot be replaced by a default row`() {
        var writes = 0
        assertThrows(IllegalStateException::class.java) {
            migrateLegacyProfile(
                hasProfile = { false }, readShared = { error("shared database unavailable") },
                readLegacy = { legacy() }, writeShared = { writes++ }, writeProfile = { writes++ },
            )
        }
        assertEquals(0, writes)
    }
}
