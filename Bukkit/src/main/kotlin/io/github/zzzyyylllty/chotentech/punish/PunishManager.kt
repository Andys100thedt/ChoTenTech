package io.github.zzzyyylllty.chotentech.punish

import io.github.zzzyyylllty.chotentech.ChoTenTech.config
import io.github.zzzyyylllty.chotentech.data.DataManager
import io.github.zzzyyylllty.chotentech.function.player.sendComponent
import io.github.zzzyyylllty.chotentech.util.CurrencyUtil
import io.github.zzzyyylllty.chotentech.util.jsonUtils
import org.bukkit.Bukkit
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack
import com.google.gson.JsonParser
import taboolib.common.LifeCycle
import taboolib.common.platform.Awake
import taboolib.common.platform.function.getDataFolder
import taboolib.common.platform.function.submit
import taboolib.common.platform.function.warning
import taboolib.common.platform.service.PlatformExecutor
import taboolib.expansion.Length
import taboolib.expansion.Id
import taboolib.expansion.db
import taboolib.expansion.mapper
import taboolib.expansion.TableName
import java.io.File
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

object PunishManager {

    // ==================== PtcObject Data Classes & Mappers ====================

    @TableName("punishment_records")
    class PunishmentRecord {
        @Id
        var id: Long = 0
        var targetUuid: String = ""
        var targetName: String = ""
        var operatorUuid: String = ""
        var operatorName: String = ""
        var type: String = ""
        @Length(-1)
        var reason: String = ""
        var durationMs: Long = 0L
        var issueTime: Long = 0L
        var expiryTime: Long = 0L
        var active: Boolean = false
        var silent: Boolean = false
        @Length(-1)
        var metaJson: String = ""
    }

    @TableName("wipe_backups")
    class WipeBackupRecord {
        // No @Id — auto-increment primary key
        var punishmentId: Long = 0L
        var targetUuid: String = ""
        var targetName: String = ""
        var scope: String = ""
        @Length(-1)
        var dataJson: String = ""
        var backupTime: Long = 0L
    }

    val punishmentMapper by mapper<PunishmentRecord>(db("config.yml", "database", "chotentech.db"))
    val wipeMapper by mapper<WipeBackupRecord>(db("config.yml", "database", "chotentech.db"))

    @Volatile
    private var activeCache = ConcurrentHashMap<String, CopyOnWriteArrayList<PunishEntry>>()

    fun clearActiveCache() {
        activeCache = ConcurrentHashMap()
    }

    /** 启动/重载时从数据库回填未过期处罚到缓存，保证重启后封禁/禁言/AUTH 仍然生效 */
    fun reloadActiveCache() {
        val rebuilt = ConcurrentHashMap<String, CopyOnWriteArrayList<PunishEntry>>()
        val records = punishmentMapper.findAll { "active" eq true }
        for (record in records) {
            val type = runCatching { PunishType.valueOf(record.type) }.getOrNull() ?: continue
            val entry = PunishEntry(
                id = record.id,
                targetUuid = record.targetUuid,
                targetName = record.targetName,
                operatorUuid = record.operatorUuid.takeIf { it != "NULL" },
                operatorName = record.operatorName,
                type = type,
                reason = record.reason,
                durationMs = record.durationMs,
                issueTime = record.issueTime,
                expiryTime = record.expiryTime,
                active = record.active,
                silent = record.silent,
                meta = runCatching { jsonUtils.fromJson(record.metaJson, Map::class.java) }.getOrNull()
                    ?.filterValues { it is String } as Map<String, String>? ?: emptyMap()
            )
            if (!entry.isExpired || type == PunishType.WIPE) {
                rebuilt.computeIfAbsent(entry.targetUuid) { CopyOnWriteArrayList() }.add(entry)
            }
        }
        activeCache = rebuilt
    }

    var maxWarnBeforeBan: Int = 5
    var muteReasons: Map<String, Long> = emptyMap()
    var durationLimits: Map<String, Long> = mapOf("default" to 2_592_000_000L)

    fun reloadConfig() {
        val section = config.getConfigurationSection("punishment") ?: return
        maxWarnBeforeBan = section.getInt("max-warn-before-ban", 5)

        muteReasons = buildMap {
            val list = section.getMapList("mute-reasons")
            for (map in list) {
                val reason = map["reason"] as? String ?: continue
                val durStr = map["duration"] as? String ?: continue
                val (durMs, _) = parseDurationTokens(durStr)
                if (durMs > 0) put(reason, durMs)
            }
        }

        durationLimits = buildMap {
            section.getConfigurationSection("duration-limits")?.getKeys(false)?.forEach { key ->
                put(key, section.getLong("duration-limits.$key", 2_592_000_000L))
            }
        }
        if (!durationLimits.containsKey("default")) {
            durationLimits = durationLimits.toMutableMap().also { it["default"] = 2_592_000_000L }
        }
    }

    fun issue(entry: PunishEntry): PunishEntry {
        val metaJson = jsonUtils.toJson(entry.meta, Map::class.java)
        val now = System.currentTimeMillis()
        val expiryTime = if (entry.durationMs == -1L || entry.type == PunishType.WIPE) -1L else now + entry.durationMs
        val finalEntry = entry.copy(issueTime = now, expiryTime = expiryTime)

        val record = PunishmentRecord().also {
            it.targetUuid = finalEntry.targetUuid
            it.targetName = finalEntry.targetName
            it.operatorUuid = finalEntry.operatorUuid ?: "NULL"
            it.operatorName = finalEntry.operatorName
            it.type = finalEntry.type.name
            it.reason = finalEntry.reason
            it.durationMs = finalEntry.durationMs
            it.issueTime = finalEntry.issueTime
            it.expiryTime = finalEntry.expiryTime
            it.active = true
            it.silent = finalEntry.silent
            it.metaJson = metaJson
        }
        val assignedId = punishmentMapper.insertAndGetKey(record)

        val withId = finalEntry.copy(id = assignedId)
        activeCache.computeIfAbsent(withId.targetUuid) { CopyOnWriteArrayList() }.add(withId)
        writeHistory(withId)
        if (withId.type == PunishType.MUTE) {
            // Deactivate previous rows only after the replacement was durably inserted.
            runCatching { deactivateAllForPlayer(withId.targetUuid, PunishType.MUTE, exceptId = withId.id) }
                .onFailure { warning("Failed to deactivate replaced mute for ${withId.targetUuid}: ${it.message}") }
        }

        if (withId.type == PunishType.BAN && withId.meta["skipAuth"] != "true") {
            val authEntry = withId.copy(
                id = 0,
                type = PunishType.AUTH,
                durationMs = -1L,
                expiryTime = -1L,
                meta = mapOf("parentBanId" to assignedId.toString())
            )
            issue(authEntry)
        }

        return withId
    }

    fun insertWipeBackup(entry: WipeBackupEntry): Long {
        val record = WipeBackupRecord().also {
            it.punishmentId = entry.punishmentId
            it.targetUuid = entry.targetUuid
            it.targetName = entry.targetName
            it.scope = entry.scope
            it.dataJson = entry.dataJson
            it.backupTime = entry.backupTime
        }
        return wipeMapper.insertAndGetKey(record)
    }

    fun getWipeBackup(punishmentId: Long): WipeBackupEntry? {
        return wipeMapper.findOne {
            "punishment_id" eq punishmentId
        }?.let {
            WipeBackupEntry(
                id = 0L,
                punishmentId = it.punishmentId,
                targetUuid = it.targetUuid,
                targetName = it.targetName,
                scope = it.scope,
                dataJson = it.dataJson,
                backupTime = it.backupTime
            )
        }
    }

    fun deactivatePunishment(id: Long) {
        punishmentMapper.findByRowId(id)?.let { record ->
            record.id = id  // populate @Id for old records that don't have it set
            record.active = false
            punishmentMapper.update(record)
        }
        activeCache.entries.removeIf { (_, entries) ->
            entries.removeIf { it.id == id }
            entries.isEmpty()
        }
    }

    fun deactivateAllForPlayer(uuid: String, type: PunishType? = null, exceptId: Long? = null) {
        val records = punishmentMapper.findAll {
            "target_uuid" eq uuid
            if (type != null) "type" eq type.name
            "active" eq true
        }
        records.filter { it.id != exceptId }.forEach { it.active = false; punishmentMapper.update(it) }
        if (type == null && exceptId == null) {
            activeCache.remove(uuid)
        } else {
            activeCache.computeIfPresent(uuid) { _, entries ->
                entries.removeIf { (type == null || it.type == type) && it.id != exceptId }
                entries.takeUnless { it.isEmpty() }
            }
        }
    }

    fun getActivePunishments(uuid: String): List<PunishEntry> {
        return activeCache[uuid]?.filter { it.active } ?: emptyList()
    }

    fun getActiveByType(uuid: String, type: PunishType): List<PunishEntry> {
        return activeCache[uuid]?.filter { it.active && it.type == type } ?: emptyList()
    }

    fun getWarnCount(uuid: String): Int {
        return activeCache[uuid]?.count { it.active && it.type == PunishType.WARN } ?: 0
    }

    fun isMuted(uuid: String): PunishEntry? {
        return activeCache[uuid]?.filter { it.active && it.type == PunishType.MUTE }?.maxByOrNull { it.issueTime }
    }

    fun isBannedOrAuthLocked(uuid: String): PunishEntry? {
        val entries = activeCache[uuid] ?: return null
        return entries.filter { it.active && it.type == PunishType.BAN }.maxByOrNull { it.issueTime }
            ?: entries.filter { it.active && it.type == PunishType.AUTH }.maxByOrNull { it.issueTime }
    }

    fun getBanEntry(uuid: String): PunishEntry? {
        return activeCache[uuid]?.filter { it.active && it.type == PunishType.BAN }?.maxByOrNull { it.issueTime }
    }

    fun getAuthEntry(uuid: String): PunishEntry? {
        return activeCache[uuid]?.filter { it.active && it.type == PunishType.AUTH }?.maxByOrNull { it.issueTime }
    }

    fun checkExpirations() {
        val now = System.currentTimeMillis()
        val expired = mutableListOf<PunishEntry>()

        for ((_, entries) in activeCache) {
            entries.filter { it.active && it.type != PunishType.WIPE && !it.isPermanent && it.expiryTime < now }.forEach {
                expired.add(it)
            }
        }

        for (entry in expired) {
            deactivatePunishment(entry.id)
            val uuid = try { UUID.fromString(entry.targetUuid) } catch (_: Exception) { null }
            val player = uuid?.let { Bukkit.getPlayer(it) }
            if (player != null && player.isOnline) {
                when (entry.type) {
                    PunishType.MUTE -> player.sendComponent("<#8FD4A6>你的禁言处罚已到期，现在可以正常发言了。")
                    PunishType.AUTH -> player.sendComponent("<#8FD4A6>你的身份验证处罚已到期。")
                    else -> {}
                }
            }
        }
    }

    data class WipeOperationResult(val success: Boolean, val error: String? = null)

    fun updateWipeBackup(punishmentId: Long, dataJson: String): Boolean {
        val matchingRows = wipeMapper.count { "punishment_id" eq punishmentId }
        if (matchingRows != 1L) {
            warning("Expected one wipe backup for punishment $punishmentId, found $matchingRows")
            return false
        }
        val backup = wipeMapper.findOne { "punishment_id" eq punishmentId } ?: return false
        backup.dataJson = dataJson
        wipeMapper.update(backup) { "punishment_id" eq punishmentId }
        return wipeMapper.findOne { "punishment_id" eq punishmentId }?.dataJson == dataJson
    }
    fun normalizeWipeScope(scope: String): String = scope.split(",").map { raw ->
        val token = raw.trim()
        when (token.lowercase()) {
            "all", "inventory" -> token.lowercase()
            else -> CurrencyUtil.currencyIds().firstOrNull { it.equals(token, ignoreCase = true) } ?: token.lowercase()
        }
    }.filter { it.isNotEmpty() }.distinct().joinToString(",")

    fun validateWipeScope(scope: String): String? {
        val scopes = normalizeWipeScope(scope).split(",").filter { it.isNotEmpty() }.distinct()
        if (scopes.isEmpty()) return "请指定清除范围"
        if ("all" in scopes) return if (scopes.size == 1) validateCurrencies(CurrencyUtil.currencyIds()) else "all 不能与其他范围组合"
        val currencyIds = CurrencyUtil.currencyIds().toSet()
        val unknown = scopes.firstOrNull { it != "inventory" && it !in currencyIds }
        if (unknown != null) return "未知作用域或货币: $unknown"
        return validateCurrencies(scopes.filter { it != "inventory" })
    }

    private fun validateCurrencies(currencyIds: List<String>): String? {
        val unsupported = currencyIds.firstOrNull { !CurrencyUtil.canWipe(it) }
        return unsupported?.let { "货币 $it 不支持可还原清除，请检查 currency.yml 的 remove/restore 配置" }
    }

    private fun wipeCurrencyIds(scope: String): List<String> {
        val scopes = normalizeWipeScope(scope).split(",")
        return if ("all" in scopes) CurrencyUtil.currencyIds() else scopes.filter { it != "inventory" }.distinct()
    }

    /** Execute pending offline wipes only after the player's profile/inventory has been loaded. */
    fun executePendingWipes(player: Player) {
        if (!Bukkit.isPrimaryThread()) {
            warning("Refusing to execute pending wipes off the server thread for ${player.uniqueId}")
            return
        }
        val uuid = player.uniqueId.toString()
        for (entry in getActiveByType(uuid, PunishType.WIPE)) {
            val backup = getWipeBackup(entry.id) ?: continue
            if (backup.dataJson == "{\"restored\":true}") {
                deactivatePunishment(entry.id)
                continue
            }

            val snapshot = if (backup.dataJson == "{}") {
                try {
                    captureWipeSnapshot(player, backup.scope)
                } catch (e: Exception) {
                    warning("Failed to capture pending wipe ${entry.id} for ${player.name}: ${e.message}")
                    player.sendComponent("<#E08A98>待执行的数据清除因备份失败而暂停；数据未清除，请联系管理员")
                    continue
                }
            } else {
                // A snapshot without a persisted state may have been captured before an older
                // partial wipe. Never replay it automatically: newly acquired data could be erased.
                if (entry.durationMs != -1L) {
                    deactivatePunishment(entry.id)
                    continue
                }
                val saved = runCatching { jsonUtils.fromJson(backup.dataJson, WipeSnapshot::class.java) }.getOrNull()
                if (saved == null) {
                    warning("Pending wipe ${entry.id} has an invalid backup; wipe skipped")
                    player.sendComponent("<#E08A98>待执行的数据清除备份损坏；数据未清除，请联系管理员")
                    continue
                }
                when (saved.wipeState) {
                    WIPE_STATE_APPLYING -> {
                        deactivatePunishment(entry.id)
                        player.sendComponent("<#E08A98>检测到此前的数据清除状态未完成；为避免重复清除，已暂停自动执行，请联系管理员核对备份")
                        continue
                    }
                    WIPE_STATE_APPLIED, WIPE_STATE_FAILED, WIPE_STATE_RESTORED -> {
                        deactivatePunishment(entry.id)
                        continue
                    }
                    null -> {
                        deactivatePunishment(entry.id)
                        player.sendComponent("<#E08A98>待执行清除的备份状态不明确；为保护新数据，已暂停自动执行，请联系管理员核对")
                        continue
                    }
                    else -> {
                        deactivatePunishment(entry.id)
                        player.sendComponent("<#E08A98>待执行清除的备份状态无效；已暂停自动执行，请联系管理员核对")
                        continue
                    }
                }
            }

            val applying = snapshot.copy(wipeState = WIPE_STATE_APPLYING)
            val applyingJson = runCatching { jsonUtils.toJson(applying, WipeSnapshot::class.java) }.getOrNull()
            if (applyingJson == null || !updateWipeBackup(entry.id, applyingJson)) {
                warning("Failed to save applying state for pending wipe ${entry.id}; wipe skipped")
                player.sendComponent("<#E08A98>待执行的数据清除状态保存失败；数据未清除")
                continue
            }

            val result = clearWipedData(player, backup.scope, applying.currencies)
            val finalState = if (result.success) WIPE_STATE_APPLIED else WIPE_STATE_FAILED
            val finalJson = runCatching {
                jsonUtils.toJson(applying.copy(wipeState = finalState), WipeSnapshot::class.java)
            }.getOrNull()
            if (finalJson == null || !updateWipeBackup(entry.id, finalJson)) {
                warning("Failed to save final state for pending wipe ${entry.id}; backup retained for manual review")
            }
            // Never auto-run an operation again after it may have partially changed player data.
            deactivatePunishment(entry.id)
            if (result.success) {
                player.sendComponent("<#E08A98>你的数据已被管理员清除！范围: ${backup.scope}，理由: ${entry.reason}")
            } else {
                player.sendComponent("<#E08A98>待执行的数据清除未完整完成，已停止自动重试并保留备份，请联系管理员核对。原因: ${result.error}")
            }
        }
    }
    fun restoreWipe(punishmentId: Long, operatorName: String, operatorUuid: String?): Boolean {
        if (!Bukkit.isPrimaryThread()) {
            warning("Refusing to restore wipe $punishmentId off the server thread")
            return false
        }
        val backup = getWipeBackup(punishmentId) ?: return false
        if (backup.dataJson == "{\"restored\":true}") {
            deactivatePunishment(punishmentId)
            return true
        }
        if (backup.dataJson == "{}") return false // Offline wipe has not captured the player's data yet.

        val snapshot = try {
            jsonUtils.fromJson(backup.dataJson, WipeSnapshot::class.java)
        } catch (e: Exception) {
            warning("Failed to deserialize wipe backup $punishmentId: ${e.message}")
            return false
        } ?: return false
        if (snapshot.wipeState == WIPE_STATE_RESTORED) {
            deactivatePunishment(punishmentId)
            return true
        }
        if (snapshot.wipeState == WIPE_STATE_RESTORING) {
            warning("Wipe $punishmentId has an incomplete restore attempt; refusing to replay it")
            return false
        }

        val uuid = try { UUID.fromString(backup.targetUuid) } catch (_: Exception) { return false }
        val player = Bukkit.getPlayer(uuid) ?: return false
        val scopes = normalizeWipeScope(backup.scope).split(",").filter { it.isNotEmpty() }.toSet()
        val expectsInventory = "all" in scopes || "inventory" in scopes
        if (expectsInventory && (snapshot.inventory == null || snapshot.enderChest == null)) {
            warning("Wipe backup $punishmentId is missing inventory data required by scope ${backup.scope}")
            return false
        }
        if (!expectsInventory && (snapshot.inventory != null || snapshot.enderChest != null)) {
            warning("Wipe backup $punishmentId contains inventory data outside scope ${backup.scope}")
            return false
        }
        val expectedCurrencyIds = if ("all" in scopes) snapshot.currencies.keys else scopes.filter { it != "inventory" }.toSet()
        if (snapshot.currencies.keys != expectedCurrencyIds) {
            warning("Wipe backup $punishmentId has an incomplete currency snapshot for scope ${backup.scope}")
            return false
        }

        val inventoryItems = try {
            snapshot.inventory?.let(::deserializeItemStacks)
        } catch (e: Exception) {
            warning("Failed to deserialize inventory in wipe backup $punishmentId: ${e.message}")
            return false
        }
        val enderChestItems = try {
            snapshot.enderChest?.let(::deserializeItemStacks)
        } catch (e: Exception) {
            warning("Failed to deserialize ender chest in wipe backup $punishmentId: ${e.message}")
            return false
        }
        if ((snapshot.inventory != null && inventoryItems == null) ||
            (snapshot.enderChest != null && enderChestItems == null)) return false
        if (snapshot.inventory == null && snapshot.enderChest == null && snapshot.currencies.isEmpty()) return false
        val currencies = snapshot.currencies
        if (currencies.any { (id, amount) -> id.isBlank() || !amount.isFinite() || amount < 0.0 || !CurrencyUtil.canRestore(id) }) {
            return false
        }

        val inventorySize = player.inventory.contents.size
        val enderChestSize = player.enderChest.contents.size
        if ((inventoryItems?.size ?: 0) > inventorySize || (enderChestItems?.size ?: 0) > enderChestSize) {
            warning("Wipe backup $punishmentId contains more item slots than the player's inventories")
            return false
        }
        if (snapshot.itemEncodingVersion == 1 &&
            (inventoryItems?.size != inventorySize || enderChestItems?.size != enderChestSize)) {
            warning("Wipe backup $punishmentId has an unexpected slot count for the current server version")
            return false
        }
        fun fitSlots(items: Array<ItemStack?>, size: Int): Array<ItemStack?> =
            Array(size) { index -> items.getOrNull(index) }

        // Persist the in-progress marker before mutation. If this process crashes after a partial
        // restore, the only snapshot remains intact and a later attempt cannot overwrite newer data.
        val restoring = snapshot.copy(wipeState = WIPE_STATE_RESTORING)
        val restoringJson = runCatching { jsonUtils.toJson(restoring, WipeSnapshot::class.java) }.getOrNull()
            ?: return false
        if (!updateWipeBackup(punishmentId, restoringJson)) return false

        try {
            for ((currencyId, amount) in currencies) {
                if (!CurrencyUtil.restore(player, currencyId, amount)) {
                    warning("Failed to restore currency $currencyId for wipe $punishmentId")
                    return false
                }
            }
            inventoryItems?.let { player.inventory.contents = fitSlots(it, inventorySize) }
            enderChestItems?.let { player.enderChest.contents = fitSlots(it, enderChestSize) }
        } catch (e: Exception) {
            warning("Failed to restore items for wipe $punishmentId: ${e.message}")
            return false
        }

        val restoredJson = runCatching {
            jsonUtils.toJson(restoring.copy(wipeState = WIPE_STATE_RESTORED), WipeSnapshot::class.java)
        }.getOrNull() ?: return false
        if (!updateWipeBackup(punishmentId, restoredJson)) return false
        deactivatePunishment(punishmentId)
        return true
    }
    fun captureWipeSnapshot(player: Player, scope: String): WipeSnapshot {
        check(Bukkit.isPrimaryThread()) { "Wipe snapshots must be captured on the server thread" }
        validateWipeScope(scope)?.let { error(it) }
        val scopes = normalizeWipeScope(scope).split(",")
        val inventory = "all" in scopes || "inventory" in scopes
        val currencies = wipeCurrencyIds(scope).associateWith { currencyId ->
            CurrencyUtil.readBalance(player, currencyId)
                ?: error("无法读取货币 $currencyId 的余额")
        }
        return WipeSnapshot(
            inventory = if (inventory) serializeInventory(player) else null,
            enderChest = if (inventory) serializeEnderChest(player) else null,
            currencies = currencies,
            playerDataFields = emptyMap(),
            itemEncodingVersion = 1
        )
    }

    private fun serializeInventory(player: Player): String = serializeItemStacks(player.inventory.contents)

    private fun serializeEnderChest(player: Player): String = serializeItemStacks(player.enderChest.contents)

    /** Gson only sees Base64 strings; Paper handles ItemStack's version-aware NBT serialization. */
    private fun serializeItemStacks(items: Array<out ItemStack?>): String {
        // Keep one entry per inventory slot so restoring an item never shifts it to another slot.
        // Gson sees only nullable strings, never ItemStack implementation fields.
        val encoded = items.map { item ->
            item?.takeUnless { it.isEmpty }?.let { Base64.getEncoder().encodeToString(it.serializeAsBytes()) }
        }.toTypedArray()
        return jsonUtils.toJson(encoded, Array<String>::class.java)
    }

    /**
     * New backups store a JSON string array containing Base64-encoded Paper item bytes.
     * Old backups may contain Bukkit ConfigurationSerializable maps; accept those without ever
     * asking Gson to reflect into an ItemStack implementation.
     */
    private fun deserializeItemStacks(serialized: String): Array<ItemStack?> {
        val root = JsonParser.parseString(serialized)
        require(root.isJsonArray) { "Item backup must be a JSON array" }
        return root.asJsonArray.map { element ->
            when {
                element.isJsonNull -> null
                element.isJsonPrimitive && element.asJsonPrimitive.isString -> {
                    val bytes = Base64.getDecoder().decode(element.asString)
                    ItemStack.deserializeBytes(bytes)
                }
                element.isJsonObject -> {
                    @Suppress("UNCHECKED_CAST")
                    val legacy = jsonUtils.fromJson(element, Map::class.java) as? Map<String, Any?>
                        ?: error("Invalid legacy item backup")
                    require("type" in legacy && "amount" in legacy) { "Unsupported legacy item backup" }
                    ItemStack.deserialize(legacy)
                }
                else -> error("Unsupported item backup entry")
            }
        }.toTypedArray()
    }

    fun clearWipedData(
        player: Player,
        scope: String,
        expectedBalances: Map<String, Double>? = null
    ): WipeOperationResult {
        check(Bukkit.isPrimaryThread()) { "Wipe operations must run on the server thread" }
        validateWipeScope(scope)?.let { return WipeOperationResult(false, it) }
        val scopes = normalizeWipeScope(scope).split(",")
        val balances = expectedBalances ?: wipeCurrencyIds(scope).associateWith { currencyId ->
            CurrencyUtil.readBalance(player, currencyId)
                ?: return WipeOperationResult(false, "无法读取货币 $currencyId 的余额，未清除数据")
        }
        val expectedCurrencyIds = wipeCurrencyIds(scope).toSet()
        if (balances.keys != expectedCurrencyIds || balances.any { (id, amount) ->
                !amount.isFinite() || amount < 0.0 || !CurrencyUtil.canWipe(id)
            }) {
            return WipeOperationResult(false, "备份中的货币数据不完整或无效，未清除数据")
        }

        // The backup is written before this call. If a currency action fails, the operation state
        // prevents an automatic replay that could erase data acquired since the snapshot.
        for ((currencyId, amount) in balances) {
            if (!CurrencyUtil.remove(player, currencyId, amount)) {
                return WipeOperationResult(false, "清除货币 $currencyId 失败；备份已保留，请联系管理员核对")
            }
        }
        if ("all" in scopes || "inventory" in scopes) {
            player.inventory.clear()
            player.enderChest.clear()
        }
        return WipeOperationResult(true)
    }
    fun getMaxDuration(sender: org.bukkit.command.CommandSender): Long {
        var maxMs = durationLimits["default"] ?: 2_592_000_000L
        for ((perm, limit) in durationLimits) {
            if (perm == "default") continue
            if (sender.hasPermission(perm)) {
                if (limit == -1L) return -1L
                if (limit > maxMs) maxMs = limit
            }
        }
        return maxMs
    }

    private val historyFile by lazy { File(getDataFolder(), "punishment_history.json") }

    private fun writeHistory(entry: PunishEntry) {
        try {
            val line = jsonUtils.toJson(entry, PunishEntry::class.java)
            historyFile.appendText(line + "\n", Charsets.UTF_8)
        } catch (e: Exception) {
            warning("Failed to write punishment history: ${e.message}")
        }
    }

    fun getPlayerPunishmentHistory(uuid: String, page: Int = 1, pageSize: Int = 10): Pair<List<PunishEntry>, Int> {
        // Read from history file since we can't easily iterate DB results
        val all = mutableListOf<PunishEntry>()
        if (historyFile.exists()) {
            try {
                historyFile.readLines().forEach { line ->
                    if (line.isBlank()) return@forEach
                    try {
                        val entry = jsonUtils.fromJson(line.trim(), PunishEntry::class.java)
                        if (entry != null && entry.targetUuid == uuid) {
                            all.add(entry)
                        }
                    } catch (_: Exception) {}
                }
            } catch (e: Exception) {
                warning("Failed to read punishment history: ${e.message}")
            }
        }
        all.sortByDescending { it.issueTime }
        val total = all.size
        val totalPages = if (total == 0) 1 else (total + pageSize - 1) / pageSize
        val p = page.coerceIn(1, totalPages)
        val start = (p - 1) * pageSize
        val end = minOf(start + pageSize, total)
        return Pair(all.subList(start, end), totalPages)
    }
}

private var punishTask: PlatformExecutor.PlatformTask? = null

@Awake(LifeCycle.ACTIVE)
fun startPunishmentTimer() {
    PunishManager.reloadActiveCache()
    punishTask = submit(period = 200) {
        PunishManager.checkExpirations()
    }
}

@Awake(LifeCycle.DISABLE)
fun cancelPunishmentTimer() {
    punishTask?.cancel()
    PunishManager.clearActiveCache()
}
