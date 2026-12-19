package io.github.zzzyyylllty.chotentech.data.profile

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import io.github.zzzyyylllty.chotentech.data.PlayerData
import io.github.zzzyyylllty.chotentech.util.jsonUtils
import java.io.StringReader

/** A present but unreadable row must never be confused with an absent row. */
internal fun readMigrationObject(raw: String): JsonObject {
    require(raw.isNotBlank()) { "Persisted player data is blank" }
    JsonReader(StringReader(raw)).use { reader ->
        reader.isLenient = false
        val value = jsonUtils.getAdapter(JsonElement::class.java).read(reader)
        require(reader.peek() == JsonToken.END_DOCUMENT && value.isJsonObject) { "Expected one JSON object" }
        return value.asJsonObject
    }
}

private fun JsonObject.present(name: String): JsonElement? = get(name)?.takeUnless { it.isJsonNull }
private fun JsonElement.isStringValue() = isJsonPrimitive && asJsonPrimitive.isString
private fun JsonElement.isBooleanValue() = isJsonPrimitive && asJsonPrimitive.isBoolean
private fun JsonElement.isLongValue(): Boolean = isJsonPrimitive && asJsonPrimitive.isNumber &&
    runCatching { asBigDecimal.longValueExact(); true }.getOrDefault(false)

private fun validateCid(root: JsonObject, required: Boolean) {
    val value = root.present("cid")
    if (value == null) {
        require(!required) { "Legacy CID is missing" }
        return
    }
    require(value.isJsonObject) { "Invalid CID object" }
    val id = value.asJsonObject.present("id")
    val type = value.asJsonObject.present("type")
    require(id != null && id.isLongValue() && id.asLong >= 0L &&
        type != null && type.isStringValue() && type.asString.isNotBlank()) { "Invalid CID fields" }
}

private fun validateMap(root: JsonObject, name: String, validValue: (JsonElement) -> Boolean) {
    val map = root.present(name) ?: return
    require(map.isJsonObject && map.asJsonObject.entrySet().all { validValue(it.value) }) { "Invalid $name map" }
}

/** Strict on persisted types; missing/null compatibility collections are normalized afterwards. */
internal fun readSharedData(raw: String): SharedData {
    val root = readMigrationObject(raw)
    validateCid(root, required = false)
    for (name in listOf("tape", "ltoken", "ptoken", "totalPlayTime", "joinCount", "totalDeaths",
        "totalLevelExits", "totalMobKills", "totalPlayerKills", "firstJoinTime", "lastJoinTime", "lastQuitTime")) {
        if (root.has(name)) require(root[name].isLongValue()) { "Invalid $name number" }
    }
    for (name in listOf("legacyProfileMigrated", "isCompletedTutorial")) {
        if (root.has(name)) require(root[name].isBooleanValue()) { "Invalid $name flag" }
    }
    root.present("activeProfileId")?.let {
        // ProfileListener persists an empty ID while the player is choosing a profile.
        require(it.isStringValue() && (it.asString.isEmpty() || it.asString.isNotBlank())) {
            "Invalid active profile ID"
        }
    }
    for (name in listOf("cosmetics", "activeRanks")) validateMap(root, name) { it.isStringValue() }
    for (name in listOf("friends", "unlockedEnds")) root.present(name)?.let { values ->
        require(values.isJsonArray && values.asJsonArray.all { it.isStringValue() }) { "Invalid $name set" }
    }
    validateMap(root, "achievements") { entry ->
        entry.isJsonObject && entry.asJsonObject.let { obj ->
            (!obj.has("completed") || obj["completed"].isBooleanValue()) &&
                (obj.present("completedTime")?.isLongValue() != false)
        }
    }
    validateMap(root, "subscriptions") { entry ->
        entry.isJsonObject && entry.asJsonObject.let { obj ->
            (obj.present("subscriptionId")?.isStringValue() != false) &&
                (!obj.has("instantGranted") || obj["instantGranted"].isBooleanValue()) &&
                listOf("expireTime", "firstPurchaseTime", "lastDailyLogin", "sixHourWindowStart", "sixHourRemaining",
                    "weekWindowStart", "weekRemaining").all { !obj.has(it) || obj[it].isLongValue() }
        }
    }
    validateMap(root, "meta") { entry ->
        entry.isJsonObject && entry.asJsonObject.let { obj ->
            (obj.present("value")?.isStringValue() != false) && (obj.present("expireAt")?.isLongValue() != false)
        }
    }
    root.present("settings")?.let {
        require(it.isJsonObject) { "Invalid settings object" }
        validateMap(it.asJsonObject, "values") { value -> value.isStringValue() }
    }
    return requireNotNull(jsonUtils.fromJson(root, SharedData::class.java)).normalize()
}

internal data class PreparedLegacyProfile(
    val profile: PlayerData,
    val profileJson: String,
    val sharedJson: String?,
)

/** All conversion and serialization finish before either database write is attempted. */
internal fun prepareLegacyProfile(
    raw: String,
    existingShared: SharedData?,
    importAssets: Boolean,
    expectedUuid: String? = null,
): PreparedLegacyProfile {
    val root = readMigrationObject(raw)
    validateCid(root, required = true)
    for (name in listOf("playerName", "uuid")) {
        require(root.present(name)?.let { it.isStringValue() && it.asString.isNotBlank() } == true) { "Missing legacy $name" }
    }
    require(expectedUuid == null || root["uuid"].asString == expectedUuid) { "Legacy player UUID does not match its row" }
    // Validate shared fields before Gson can silently coerce invalid types.
    readSharedData(root.toString())
    // Gson bypasses Kotlin defaults. Supply these in the FIRST copy, before stripping any shared fields.
    val legacy = requireNotNull(jsonUtils.fromJson(root, PlayerData::class.java)).normalize()
        .copy(profileId = "1", profileName = "Default")
    val profile = stripLegacySharedFields(legacy)
    val profileJson = jsonUtils.toJson(profile, PlayerData::class.java)
    val sharedJson = if (importAssets) {
        // Clone persisted state, including nested mutable collections, before merging assets.
        val shared = existingShared?.let { readSharedData(jsonUtils.toJson(it, SharedData::class.java)) } ?: SharedData()
        shared.tape = legacy.tape
        shared.ltoken = legacy.ltoken
        shared.ptoken = legacy.ptoken
        shared.achievements = legacy.achievements
        shared.cosmetics = legacy.cosmetics
        if (shared.cid.id == 0L) shared.cid = legacy.cid
        shared.legacyProfileMigrated = true
        jsonUtils.toJson(shared, SharedData::class.java)
    } else null
    return PreparedLegacyProfile(profile, profileJson, sharedJson)
}

internal fun stripLegacySharedFields(data: PlayerData): PlayerData = data.copy(
    tape = 0L, ltoken = 0L, ptoken = 0L, achievements = linkedMapOf(), cosmetics = mutableMapOf(),
)

/** Called under the UUID save lock; callbacks use database rows, never the shared-data cache. */
internal fun migrateLegacyProfile(
    hasProfile: () -> Boolean,
    readShared: () -> String?,
    readLegacy: () -> String?,
    importAuthorized: () -> Boolean = { false },
    expectedUuid: String? = null,
    writeShared: (String) -> Unit,
    writeProfile: (PreparedLegacyProfile) -> Unit,
) {
    val existingProfile = hasProfile()
    val shared = readShared()?.let(::readSharedData)
    if (existingProfile) {
        check(shared != null) { "Existing profiles have no shared data; manual recovery is required" }
        return // Includes archived profiles: old user_data is never authoritative again.
    }
    val raw = readLegacy()
    if (raw == null) {
        check(shared?.legacyProfileMigrated != true) { "Migrated shared data has no legacy profile to recover" }
        return // Truly new players do not require legacy import authorization.
    }
    val importAssets = shared?.legacyProfileMigrated != true
    check(!importAssets || shared == null || importAuthorized()) {
        "Unmarked shared data requires backup verification and profile.legacy-shared-import-authorized-uuids authorization"
    }
    val prepared = prepareLegacyProfile(raw, shared, importAssets, expectedUuid)
    prepared.sharedJson?.let(writeShared)
    writeProfile(prepared)
}
