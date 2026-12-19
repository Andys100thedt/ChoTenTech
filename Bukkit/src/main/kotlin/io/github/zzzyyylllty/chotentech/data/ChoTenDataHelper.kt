package io.github.zzzyyylllty.chotentech.data

import io.github.zzzyyylllty.chotentech.ChoTenTech.config
import io.github.zzzyyylllty.chotentech.ChoTenTech.levelsList
import io.github.zzzyyylllty.chotentech.ChoTenTech.loadedChunk
import io.github.zzzyyylllty.chotentech.ChoTenTech.playerDataMap
import io.github.zzzyyylllty.chotentech.ChoTenTech.playerHudMap
import io.github.zzzyyylllty.chotentech.ChoTenTech.sharedNoclipSessions
import io.github.zzzyyylllty.chotentech.data.DataManager.getDataByCID
import io.github.zzzyyylllty.chotentech.data.profile.ProfileManager
import io.github.zzzyyylllty.chotentech.data.profile.ProfileManager.saveAll
import io.github.zzzyyylllty.chotentech.data.profile.ProfileManager.releaseAll
import io.github.zzzyyylllty.chotentech.function.BaseManager
import io.github.zzzyyylllty.chotentech.function.player.getPlayerLevel
import io.github.zzzyyylllty.chotentech.function.timer.cleanupNoclipState
import io.github.zzzyyylllty.chotentech.util.devLog
import io.github.zzzyyylllty.chotentech.damage.DamageTypeRegistry
import io.github.zzzyyylllty.chotentech.data.AttributeModifier
import io.github.zzzyyylllty.chotentech.data.ModifierSource
import io.github.zzzyyylllty.chotentech.data.ModifierType
import io.github.zzzyyylllty.chotentech.manager.AttributeManager
import io.github.zzzyyylllty.chotentech.util.TTLCache
import io.github.zzzyyylllty.chotentech.util.jsonUtils
import ink.ptms.chemdah.api.ChemdahAPI
import taboolib.expansion.TableName
import java.util.Optional
import java.util.UUID
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import io.github.zzzyyylllty.chotentech.util.toComponent
import net.kyori.adventure.key.Key as AdventureKey
import net.kyori.adventure.sound.Sound as AdventureSound
import net.kyori.adventure.sound.SoundStop as AdventureSoundStop
import net.kyori.adventure.title.Title
import org.bukkit.Bukkit
import org.bukkit.Chunk
import org.bukkit.Location
import org.bukkit.NamespacedKey
import org.bukkit.Sound
import org.bukkit.SoundCategory
import org.bukkit.entity.Player
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.persistence.PersistentDataType
import org.bukkit.potion.PotionEffect
import org.bukkit.potion.PotionEffectType
import taboolib.common.LifeCycle
import taboolib.common.platform.Awake
import taboolib.common.platform.event.SubscribeEvent
import taboolib.common.platform.function.submit
import taboolib.common.platform.function.submitAsync
import taboolib.common.platform.function.warning
import taboolib.common.platform.service.PlatformExecutor
import taboolib.expansion.Id
import taboolib.expansion.Length
import taboolib.expansion.db
import taboolib.expansion.mapper
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.LinkedHashSet
import kotlin.math.roundToLong

fun emptyData(player: Player, profileId: String = "1", profileName: String = "Default"): PlayerData {
    return PlayerData(
        playerName = player.name,
        uuid = player.uniqueId.toString(),
        profileId = profileId,
        profileName = profileName,
        cid = generateID(player)
    )
}

fun generateID(player: Player? = null): IDData {
    return IDData(id = CidAllocator.allocate(player?.name, player?.uniqueId?.toString()), type = "NORMAL")
}

fun Player.getData(): PlayerData? {
    return DataManager.getData(uniqueId.toString())
}

@TableName("user_data")
class UserDataRow {
    @Id
    var uuid: String = ""
    var playerName: String = ""
    var cid: String = ""
    var cidType: String = ""
    @Length(-1)
    var data: String = ""
}

object DataManager {
    // Temporarily pause chunk metadata persistence.
    internal const val CHUNK_PDC_ENABLED = false

    val userDataMapper by mapper<UserDataRow>(db("config.yml", "database", "chotentech.db"))

    /** user_data 行缓存(uuid -> 行):PapiHook 占位符每秒解析时按 name/cid 查询,缓存命中后不再发起 DB 连接。
     *  Optional 包装用于缓存"行不存在",避免不存在的 key 反复查库。
     *  固定 TTL:负数条目(行不存在)到期自动失效,新注册玩家不会被旧负数遮蔽;热点行每 TTL 周期只回源一次 */
    private val userDataCache = TTLCache<String, Optional<UserDataRow>>(USER_DATA_CACHE_TTL)
    /** name -> uuid 索引(正数缓存,写路径同步) */
    private val userNameIndex = ConcurrentHashMap<String, String>()
    /** cid -> uuid 索引(正数缓存,写路径同步) */
    private val userCidIndex = ConcurrentHashMap<String, String>()
    /** name 查无此人的负数缓存(固定短 TTL):占位符按 name 反复查询不存在玩家时不再逐次发起 DB 连接 */
    private val nameMissCache = TTLCache<String, Unit>(MISS_CACHE_TTL)
    /** cid 查无此人的负数缓存(固定短 TTL) */
    private val cidMissCache = TTLCache<String, Unit>(MISS_CACHE_TTL)

    private const val USER_DATA_CACHE_TTL = 10 * 60 * 1000L
    private const val MISS_CACHE_TTL = 30 * 1000L

    // Startup scan is drained on the server thread in small batches. Chunk objects are never
    // retained between ticks; only stable world/chunk coordinates are queued.
    private val prepareLoadChunk = Collections.synchronizedSet(LinkedHashSet<ChunkPos>())
    private var autoLoadTask: PlatformExecutor.PlatformTask? = null
    private var startupChunkScanComplete = false
    private const val STARTUP_CHUNK_LOADS_PER_TICK = 16
    private const val MAX_CHUNK_LOAD_FAILURES = 3
    private const val MAX_CHUNK_SAVE_FAILURES = 3

    /** Main-thread-owned work queue; each autosave pass consumes only a fixed-size batch. */
    private val dirtyChunkQueue = LinkedHashSet<ChunkPos>()
    private val chunkLoadFailures = HashMap<ChunkPos, Int>()
    private val chunkSaveFailures = HashMap<ChunkPos, Int>()
    /** Snapshots retained across failed unload writes and server restarts. Server-thread owned. */
    private val recoveredChunks = LinkedHashMap<ChunkPos, String>()
    private var recoveryJournalCorrupt = false
    private val recoveryJournal by lazy { File(taboolib.common.platform.function.getDataFolder(), "chunk-recovery.json") }

    private val chunkDataKey by lazy {
        NamespacedKey.fromString("choten:chunkdata") ?: error("Invalid chunk data namespaced key")
    }

    private fun requirePrimaryThread(operation: String) {
        check(Bukkit.isPrimaryThread()) { "$operation must run on the server thread" }
    }

    private fun chunkPosOf(chunk: Chunk): ChunkPos {
        requirePrimaryThread("Chunk access")
        return ChunkPos(chunk.world.name, chunk.x, chunk.z, chunk.world.uid.toString())
    }

    /** Called from ChunkLoadEvent. Read PDC immediately while the event's chunk is on the main thread. */
    fun loadChunkDataQuery(chunk: Chunk) {
        if (!CHUNK_PDC_ENABLED) return
        if (!Bukkit.isPrimaryThread()) {
            warning("区块加载数据查询必须在服务器主线程执行；拒绝跨线程保存 Chunk 引用")
            return
        }

        val pos = chunkPosOf(chunk)
        synchronized(prepareLoadChunk) { prepareLoadChunk.remove(pos) }
        try {
            loadChunkData(chunk)
        } catch (e: CorruptChunkDataException) {
            // Preserve the original PDC value for repair; retrying a structurally corrupt snapshot
            // cannot help and must never install an empty replacement in the cache.
            chunkLoadFailures.remove(pos)
            warning("区块数据快照损坏，已保留原始 PDC ${pos.world}:${pos.x},${pos.y} -> ${e.message}")
        } catch (e: Exception) {
            queueChunkLoadRetry(pos, e)
        }
    }

    /**
     * Load chunks which were already resident before this plugin registered its listeners.
     * Enumeration, chunk lookups and PDC reads all happen on the server thread.
     */
    private fun loadRecoveryJournal() {
        requirePrimaryThread("Chunk recovery journal load")
        recoveredChunks.clear()
        recoveryJournalCorrupt = false
        if (!recoveryJournal.exists()) return
        try {
            val records = jsonUtils.fromJson(recoveryJournal.readText(Charsets.UTF_8), Array<ChunkRecoveryRecord>::class.java)
                ?: emptyArray()
            records.forEach { record ->
                if (record.world.isBlank() || record.worldId.isBlank() || record.dataJson.isBlank()) return@forEach
                val pos = ChunkPos(record.world, record.x, record.z, record.worldId)
                // Validate before retaining the snapshot; corrupt recovery data must not replace PDC.
                decodeChunkDataSnapshot(record.dataJson)
                recoveredChunks[pos] = record.dataJson
            }
        } catch (e: Exception) {
            recoveryJournalCorrupt = true
            warning("区块恢复日志损坏；原文件已保留且不会被覆盖: ${e.message}")
        }
    }

    /** Durably snapshot dirty cache entries so a failed unload write survives plugin shutdown. */
    private fun persistRecoveryJournal(): Boolean {
        requirePrimaryThread("Chunk recovery journal save")
        if (recoveryJournalCorrupt) return false
        try {
            loadedChunk.forEach { (pos, province) ->
                if (province.dirty && pos.worldId != null) {
                    recoveredChunks[pos] = jsonUtils.toJson(province.data, ChunkData::class.java)
                }
            }
            val records = recoveredChunks.map { (pos, dataJson) ->
                ChunkRecoveryRecord(pos.world, pos.worldId ?: return false, pos.x, pos.y, dataJson)
            }
            recoveryJournal.parentFile?.mkdirs()
            if (records.isEmpty()) {
                if (recoveryJournal.exists()) recoveryJournal.delete()
                return !recoveryJournal.exists()
            }
            val temporary = File(recoveryJournal.parentFile, "${recoveryJournal.name}.tmp")
            temporary.writeText(jsonUtils.toJson(records.toTypedArray(), Array<ChunkRecoveryRecord>::class.java), Charsets.UTF_8)
            try {
                Files.move(temporary.toPath(), recoveryJournal.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: Exception) {
                Files.move(temporary.toPath(), recoveryJournal.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
            return true
        } catch (e: Exception) {
            warning("写入区块恢复日志失败: ${e.message}")
            return false
        }
    }

    private fun resolveChunkPos(worldName: String, x: Int, z: Int): ChunkPos? {
        val world = Bukkit.getWorld(worldName) ?: return null
        return ChunkPos(world.name, x, z, world.uid.toString())
    }

    fun autoLoadChunk() {
        if (!CHUNK_PDC_ENABLED) return
        autoLoadTask?.cancel()
        autoLoadTask = null
        loadRecoveryJournal()
        startupChunkScanComplete = false
        ensureChunkLoadTask()
    }

    private fun ensureChunkLoadTask() {
        if (autoLoadTask != null) return
        autoLoadTask = submit(period = 1) { processChunkLoadBatch() }
    }

    private fun processChunkLoadBatch() {
        if (!startupChunkScanComplete) {
            try {
                Bukkit.getWorlds().forEach { world ->
                    world.loadedChunks.forEach { chunk ->
                        val pos = chunkPosOf(chunk)
                        if (loadedChunk[pos] == null) {
                            synchronized(prepareLoadChunk) { prepareLoadChunk.add(pos) }
                        }
                    }
                }
            } catch (e: Exception) {
                // Do not repeat a potentially expensive full-world scan every tick on failure.
                warning("扫描已加载区块失败；后续 ChunkLoadEvent 仍会按需加载: ${e.message}")
            } finally {
                startupChunkScanComplete = true
            }
        }

        val batch = synchronized(prepareLoadChunk) {
            val selected = prepareLoadChunk.take(STARTUP_CHUNK_LOADS_PER_TICK)
            prepareLoadChunk.removeAll(selected.toSet())
            selected
        }
        batch.forEach { pos ->
            val world = Bukkit.getWorld(pos.world) ?: run {
                chunkLoadFailures.remove(pos)
                return@forEach
            }
            // Do not force-load a chunk as a side effect of restoring the startup cache.
            if (!world.isChunkLoaded(pos.x, pos.y)) {
                chunkLoadFailures.remove(pos)
                return@forEach
            }
            try {
                loadChunkData(world.getChunkAt(pos.x, pos.y))
            } catch (e: CorruptChunkDataException) {
                chunkLoadFailures.remove(pos)
                warning("区块数据快照损坏，已保留原始 PDC ${pos.world}:${pos.x},${pos.y} -> ${e.message}")
            } catch (e: Exception) {
                queueChunkLoadRetry(pos, e)
            }
        }

        if (startupChunkScanComplete && synchronized(prepareLoadChunk) { prepareLoadChunk.isEmpty() }) {
            autoLoadTask?.cancel()
            autoLoadTask = null
        }
    }

    /** Retry transient chunk/PDC read failures a small, fixed number of times only. */
    private fun queueChunkLoadRetry(pos: ChunkPos, error: Exception) {
        val failures = (chunkLoadFailures[pos] ?: 0) + 1
        if (failures >= MAX_CHUNK_LOAD_FAILURES) {
            chunkLoadFailures.remove(pos)
            warning("读取区块失败 ${pos.world}:${pos.x},${pos.y}，已停止重试($failures 次): ${error.message}")
            return
        }
        chunkLoadFailures[pos] = failures
        synchronized(prepareLoadChunk) { prepareLoadChunk.add(pos) }
        ensureChunkLoadTask()
    }

    fun loadChunkData(chunk: Chunk) {
        if (!CHUNK_PDC_ENABLED) return
        if (!Bukkit.isPrimaryThread()) {
            warning("区块数据读取必须在服务器主线程执行；拒绝跨线程保存 Chunk 引用")
            return
        }

        val pos = chunkPosOf(chunk)
        loadedChunk[pos]?.let { existing ->
            chunkLoadFailures.remove(pos)
            synchronized(prepareLoadChunk) { prepareLoadChunk.remove(pos) }
            if (existing.dirty) {
                // A newly loaded chunk is a fresh opportunity to persist retained dirty data.
                chunkSaveFailures.remove(pos)
                dirtyChunkQueue.add(pos)
            }
            return
        }

        devLog("[CHUNK] 区块 ${pos.world} - ${pos.x}, ${pos.y} 正在读取")
        val recoveryJson = recoveredChunks[pos]
        val data = if (recoveryJson != null) {
            decodeChunkDataSnapshot(recoveryJson)
        } else {
            chunk.persistentDataContainer.get(chunkDataKey, ChunkDataPDCType())
        }
        val province = if (data == null) {
            devLog("[CHUNK] 区块 ${pos.world} - ${pos.x}, ${pos.y} 不存在持久化数据，将创建空数据")
            ChunkProvince(pos.world, pos.x, pos.y, ChunkData(), false)
        } else {
            ChunkProvince(pos.world, pos.x, pos.y, data, recoveryJson != null)
        }
        loadedChunk[pos] = province
        chunkLoadFailures.remove(pos)
        synchronized(prepareLoadChunk) { prepareLoadChunk.remove(pos) }
        if (province.dirty) {
            chunkSaveFailures.remove(pos)
            dirtyChunkQueue.add(pos)
        }
    }

    /** 标记区块为 dirty；实际写入 chunk PDC 会在主线程完成。 */
    fun markChunkDirty(world: String, x: Int, z: Int) {
        if (!CHUNK_PDC_ENABLED) return
        if (!Bukkit.isPrimaryThread()) {
            submit { markChunkDirty(world, x, z) }
            return
        }
        val pos = resolveChunkPos(world, x, z) ?: return
        loadedChunk[pos]?.let { province ->
            province.dirty = true
            chunkSaveFailures.remove(pos)
            dirtyChunkQueue.add(pos)
            if (pos in recoveredChunks) {
                recoveredChunks[pos] = jsonUtils.toJson(province.data, ChunkData::class.java)
                if (!persistRecoveryJournal()) warning("更新区块恢复日志失败 ${pos.world}:${pos.x},${pos.y}")
            }
        }
    }
    /** Coordinates can safely cross threads; all Bukkit lookups are deferred to the main thread. */
    fun saveChunkData(world: String, x: Int, z: Int): Boolean {
        if (!CHUNK_PDC_ENABLED) return false
        if (!Bukkit.isPrimaryThread()) {
            submit { saveChunkData(world, x, z) }
            return false
        }
        val pos = resolveChunkPos(world, x, z) ?: return false
        return saveChunkData(pos)
    }

    private fun saveChunkData(pos: ChunkPos): Boolean {
        val worldId = pos.worldId?.let { runCatching { UUID.fromString(it) }.getOrNull() } ?: return false
        val world = Bukkit.getWorld(worldId) ?: return false
        if (world.name != pos.world || !world.isChunkLoaded(pos.x, pos.y)) return false
        return saveChunkData(world.getChunkAt(pos.x, pos.y))
    }
    /** Synchronously persist dirty data into the loaded chunk's PDC. */
    fun saveChunkData(chunk: Chunk): Boolean {
        if (!CHUNK_PDC_ENABLED) return false
        if (!Bukkit.isPrimaryThread()) {
            warning("区块数据保存必须在服务器主线程执行；拒绝跨线程保存 Chunk 引用")
            return false
        }

        val pos = chunkPosOf(chunk)
        val province = loadedChunk[pos] ?: return true
        if (!province.dirty) return true
        if (!chunk.isLoaded) return false

        return try {
            chunk.persistentDataContainer.set(chunkDataKey, ChunkDataPDCType(), province.data)
            // Only clear dirty after PDC serialization/write completed successfully.
            province.dirty = false
            dirtyChunkQueue.remove(pos)
            chunkSaveFailures.remove(pos)
            val recoveredSnapshot = recoveredChunks.remove(pos)
            if (recoveredSnapshot != null && !persistRecoveryJournal()) {
                recoveredChunks[pos] = jsonUtils.toJson(province.data, ChunkData::class.java)
                province.dirty = true
                dirtyChunkQueue.add(pos)
                warning("区块 PDC 已保存，但恢复日志未能清理 ${pos.world}:${pos.x},${pos.y}")
                return false
            }
            true
        } catch (e: Exception) {
            warning("保存区块失败 ${pos.world}:${pos.x},${pos.y} -> ${e.message}")
            false
        }
    }

    /** Save before unloading; retain dirty data in memory when the write fails. */
    fun unloadChunkData(chunk: Chunk): Boolean {
        if (!CHUNK_PDC_ENABLED) return true
        if (!Bukkit.isPrimaryThread()) {
            warning("卸载区块数据必须在服务器主线程执行")
            return false
        }

        val pos = chunkPosOf(chunk)
        val province = loadedChunk[pos]
        if (province != null && province.dirty && !saveChunkData(chunk)) {
            // The event cannot be cancelled on every supported Paper API. Journal before unload.
            persistRecoveryJournal()
            return false
        }
        synchronized(prepareLoadChunk) { prepareLoadChunk.remove(pos) }
        chunkLoadFailures.remove(pos)
        if (province != null && !loadedChunk.remove(pos, province)) return false
        dirtyChunkQueue.remove(pos)
        chunkSaveFailures.remove(pos)
        devLog("[CHUNK] 区块 ${pos.world} - ${pos.x}, ${pos.y} 已卸载")
        return true
    }

    fun getChunkData(chunk: Chunk): ChunkProvince? {
        if (!Bukkit.isPrimaryThread()) {
            warning("读取区块缓存必须在服务器主线程执行")
            return null
        }
        return loadedChunk[chunkPosOf(chunk)]
    }

    fun clearChunkData(chunk: Chunk): Boolean {
        if (!CHUNK_PDC_ENABLED) return false
        if (!Bukkit.isPrimaryThread()) {
            warning("清理区块数据必须在服务器主线程执行；拒绝跨线程保存 Chunk 引用")
            return false
        }
        val pos = chunkPosOf(chunk)
        devLog("[CHUNK] 区块 ${pos.world} - ${pos.x}, ${pos.y} 开始清理")

        val province = ChunkProvince(pos.world, pos.x, pos.y, ChunkData(), true)
        loadedChunk[pos] = province
        chunkSaveFailures.remove(pos)
        dirtyChunkQueue.add(pos)
        return saveChunkData(chunk)
    }

    /** Scan blocks on the main thread, then persist the snapshot to the chunk PDC on that thread. */
    fun logUnbreakChunkData(chunk: Chunk): Boolean {
        if (!CHUNK_PDC_ENABLED) return false
        if (!Bukkit.isPrimaryThread()) {
            warning("区块扫描必须在服务器主线程执行；拒绝跨线程保存 Chunk 引用")
            return false
        }
        val pos = chunkPosOf(chunk)

        val data = ChunkData()
        for (x in 0..15) {
            for (y in -64..319) {
                for (z in 0..15) {
                    val block = chunk.getBlock(x, y, z)
                    if (!block.type.isAir) {
                        data.unbreakableBlock.add(BlockPos(block.x, block.y, block.z))
                    }
                }
            }
        }

        devLog("[CHUNK] 区块 ${pos.world} - ${pos.x}, ${pos.y} 更改提交，${data.unbreakableBlock.size} 个方块被记录。")
        val province = ChunkProvince(pos.world, pos.x, pos.y, data, true)
        loadedChunk[pos] = province
        chunkSaveFailures.remove(pos)
        dirtyChunkQueue.add(pos)
        return saveChunkData(chunk)
    }

    fun getRawDataByUUID(uuid: String): String? {
        return getUserDataRow(uuid)?.data
    }

    fun getRawDataByName(name: String): String? {
        val cachedUuid = userNameIndex[name]
        if (cachedUuid != null) return getUserDataRow(cachedUuid)?.data
        if (nameMissCache.get(name) != null) return null
        val row = userDataMapper.findOne {
            "player_name" eq name
        }
        if (row != null) {
            indexUserDataRow(row)
            return row.data
        }
        nameMissCache.put(name, Unit)
        return null
    }

    /** 读 user_data 行:缓存优先,miss 时查库并填充(含"不存在"标记,避免反复连接) */
    private fun getUserDataRow(uuid: String): UserDataRow? {
        userDataCache.get(uuid)?.let { return it.orElse(null) }
        val row = userDataMapper.findById(uuid)
        if (row != null) {
            indexUserDataRow(row)
        } else {
            userDataCache.put(uuid, Optional.empty())
        }
        return row
    }

    /** 行写入内存索引(所有写/读路径统一走这里,保证缓存一致) */
    private fun indexUserDataRow(row: UserDataRow) {
        userDataCache.put(row.uuid, Optional.of(row))
        if (row.playerName.isNotBlank()) {
            userNameIndex[row.playerName] = row.uuid
            nameMissCache.remove(row.playerName)
        }
        if (row.cid.isNotBlank()) {
            userCidIndex[row.cid] = row.uuid
            cidMissCache.remove(row.cid)
        }
    }

    /** 失效某个玩家的 user_data 缓存(行被直接删除时调用) */
    fun invalidateUserData(uuid: String) {
        userDataCache.remove(uuid)
    }

    /** 完整行写入(含 data JSON)+ 同步内存索引:离线玩家数据修改等整行覆盖场景统一走这里 */
    fun saveUserDataRow(row: UserDataRow) {
        userDataMapper.insertOrUpdate(row) { "uuid" eq row.uuid }
        indexUserDataRow(row)
    }

    /** 全量已占 CID(供 CidAllocator 启动时加载内存占用集合,避免探测循环逐次查库) */
    fun getAllUserCids(): Set<String> {
        return try {
            userDataMapper.rawQuery({ rows("cid") }) { rs ->
                buildSet { while (rs.next()) add(rs.getString(1)) }
            }
        } catch (e: Exception) {
            emptySet()
        }
    }

    private fun PlayerData.fixDefaults(): PlayerData = copy(
        discoveredBases = discoveredBases ?: hashSetOf(),
        exploreredLevels = exploreredLevels ?: hashSetOf(),
        exploreredNoclips = exploreredNoclips ?: linkedMapOf(),
        achievements = achievements ?: linkedMapOf(),
        cosmetics = cosmetics ?: mutableMapOf(),
        warehouseContents = warehouseContents ?: linkedMapOf(),
        grantedStartItems = grantedStartItems ?: hashSetOf(),
        postalReceivedBases = postalReceivedBases ?: hashSetOf(),
        postalShipments = postalShipments ?: linkedMapOf(),
        warehouseBaseSlots = warehouseBaseSlots,
        secureContainer = secureContainer ?: linkedMapOf(),
        insuredItems = insuredItems ?: linkedMapOf(),
        returnedInsuranceItems = returnedInsuranceItems ?: mutableListOf(),
        deathKeepItems = deathKeepItems ?: mutableListOf(),
        inventoryContents = inventoryContents ?: mutableMapOf(),
        hideoutData = hideoutData ?: linkedMapOf(),
        stationQueues = stationQueues ?: linkedMapOf(),
        statusEffects = statusEffects ?: mutableListOf(),
        bodyHealth = (bodyHealth ?: PlayerBodyHealth()).normalize(),
        affection = affection ?: mutableMapOf(),
        reputation = reputation ?: mutableMapOf(),
        unlockedNoclips = unlockedNoclips ?: mutableSetOf(),
        unlockedShopItems = unlockedShopItems ?: mutableSetOf(),
        meta = meta ?: mutableMapOf(),
        potionEffects = potionEffects ?: mutableListOf(),
        savedBases = savedBases ?: mutableListOf(),
        playTime = playTime ?: 0L,
        activeLevelStr = activeLevelStr,
        quetiapineData = quetiapineData ?: mutableMapOf(),
    )

    fun getData(uuid: String): PlayerData? {
        playerDataMap[uuid]?.let { return it }
        // Try loading from profile system
        return ProfileManager.getActiveProfileData(uuid)
    }

    fun getDataByName(name: String): PlayerData? {
        val dataStr = getRawDataByName(name)
        val data = dataStr?.let {
            try {
                jsonUtils.fromJson(it, PlayerData::class.java)?.fixDefaults()
            } catch (e: Exception) {
                warning("Failed to deserialize player data for name $name: ${e.message}")
                null
            }
        }
        return data?.uuid?.let { playerDataMap[it] } ?: data
    }

    fun getRawDataByCID(cid: String): String? {
        val cachedUuid = userCidIndex[cid]
        if (cachedUuid != null) return getUserDataRow(cachedUuid)?.data
        if (cidMissCache.get(cid) != null) return null
        val row = userDataMapper.findOne {
            "cid" eq cid
        }
        if (row != null) {
            indexUserDataRow(row)
            return row.data
        }
        cidMissCache.put(cid, Unit)
        return null
    }

    fun saveData(player: Player) {
        saveAll(player)
    }

    /** Save PlayerData by UUID — works for both online and offline players */
    fun persistPlayerData(data: PlayerData) {
        if (playerDataMap.containsKey(data.uuid)) return // online — already tracked, saved on quit
        try {
            val shared = ProfileManager.getSharedData(data.uuid)
            ProfileManager.saveProfileData(data.uuid, shared.activeProfileId, ProfileManager.stripSharedFields(data))
        } catch (e: Exception) {
            warning("Failed to persist player data for ${data.playerName}: ${e.message}")
        }
    }

    fun getDataByCID(cid: String): PlayerData? {
        val dataStr = getRawDataByCID(cid)
        val data = dataStr?.let {
            try {
                jsonUtils.fromJson(it, PlayerData::class.java)?.fixDefaults()
            } catch (e: Exception) {
                warning("Failed to deserialize player data for CID $cid: ${e.message}")
                null
            }
        }
        return data?.uuid?.let { playerDataMap[it] } ?: data
    }

    fun modifyUserIDData(userID: IDData, playerData: PlayerData) {
        val uuid = playerData.uuid
        // 管理员强制改号不做原子预留：目标号码被他人持有时仅警告，避免静默重复 CID
        if (CidAllocator.isCidTaken(userID.id.toString()) && !CidAllocator.isReservedBy(userID.id, uuid)) {
            warning("modifyUserIDData: 将 ${playerData.playerName}($uuid) 的CID设为已被占用的 ${userID.id}")
        }
        val newData = playerData.copy(cid = userID)
        playerDataMap[uuid] = newData

        // 保持原有写库语义:仅更新 cid/cidType 列,不覆盖 data JSON
        userDataMapper.insertOrUpdate(UserDataRow().also {
            it.uuid = uuid
            it.cid = newData.cid.id.toString()
            it.cidType = newData.cid.type
        }) { "uuid" eq uuid }

        // 同步内存索引(行缓存里的 cid 字段跟上,旧 cid 索引移除)
        userCidIndex.remove(playerData.cid.id.toString())
        userCidIndex[newData.cid.id.toString()] = uuid
        cidMissCache.remove(newData.cid.id.toString())
        userDataCache.get(uuid)?.ifPresent { row ->
            row.cid = newData.cid.id.toString()
            row.cidType = newData.cid.type
        }

        // 同步到 SharedData（全 profile 共用）
        ProfileManager.getSharedData(uuid).also { shared ->
            shared.cid = userID
            ProfileManager.saveSharedData(uuid)
        }
    }

    fun modifyUserID(userID: Long, playerData: PlayerData) {
        val uuid = playerData.uuid
        val newData = playerData.copy(cid = playerData.cid.copy(id = userID))
        playerDataMap[uuid] = newData

        // 保持原有写库语义:仅更新 cid/cidType 列,不覆盖 data JSON
        userDataMapper.insertOrUpdate(UserDataRow().also {
            it.uuid = uuid
            it.cid = newData.cid.id.toString()
            it.cidType = newData.cid.type
        }) { "uuid" eq uuid }

        // 同步内存索引(行缓存里的 cid 字段跟上,旧 cid 索引移除)
        userCidIndex.remove(playerData.cid.id.toString())
        userCidIndex[newData.cid.id.toString()] = uuid
        cidMissCache.remove(newData.cid.id.toString())
        userDataCache.get(uuid)?.ifPresent { row ->
            row.cid = newData.cid.id.toString()
            row.cidType = newData.cid.type
        }

        // 同步到 SharedData（全 profile 共用）
        ProfileManager.getSharedData(uuid).also { shared ->
            shared.cid = playerData.cid.copy(id = userID)
            ProfileManager.saveSharedData(uuid)
        }
    }

    fun isIDExist(cid: String): Boolean {
        if (userCidIndex.containsKey(cid)) return true
        if (cidMissCache.get(cid) != null) return false
        val row = userDataMapper.findOne {
            "cid" eq cid
        }
        if (row != null) {
            indexUserDataRow(row)
            return true
        }
        cidMissCache.put(cid, Unit)
        return false
    }

    fun isUUIDExist(uuid: String): Boolean {
        userDataCache.get(uuid)?.let { return it.isPresent }
        val row = userDataMapper.findById(uuid)
        if (row != null) {
            indexUserDataRow(row)
            return true
        }
        userDataCache.put(uuid, Optional.empty())
        return false
    }

    fun initData(player: Player): PlayerData {
        // Use profile system to ensure player has a profile loaded
        val data = ProfileManager.ensureProfile(player)
        data.lastLoginTime = System.currentTimeMillis()
        playerDataMap[player.uniqueId.toString()] = data
        // auto-grant 基地(如 ALP)不加入也自动发放初始物资;物品构建需主线程,统一调度执行
        submit { BaseManager.grantAutoStartItems(player, data) }
        // Initialize quetiapine skill defaults ONLY after profile data is loaded,
        // so existing saved levels/exp are not overwritten by stale detached-map writes.
        io.github.zzzyyylllty.chotentech.data.QuetiapineDataBridge.initProfile(player)
        // Increment join count
        ProfileManager.getSharedData(player.uniqueId.toString()).joinCount++
        saveData(player)
        // 角色数据就绪后手动加载 Chemdah 任务数据(进服自动加载已禁用)
        ink.ptms.chemdah.core.database.Database.loadProfile(player)
        return data
    }

    fun releaseData(player: Player) {
        saveAll(player)
        playerDataMap.remove(player.uniqueId.toString())
        ProfileManager.releaseAll(player.uniqueId.toString())
    }

    /** Persist at most [maxChunks] dirty chunks; the queue is owned by the server thread. */
    fun flushDirtyChunks(maxChunks: Int = 2): Int {
        if (!CHUNK_PDC_ENABLED) return 0
        require(maxChunks > 0) { "maxChunks must be positive" }
        if (!Bukkit.isPrimaryThread()) {
            submit { flushDirtyChunks(maxChunks) }
            return 0
        }

        // Bound both successful writes and retry attempts. Taking the initial queue size also
        // ensures a missing world/chunk cannot be rotated repeatedly in one shutdown flush.
        val attempts = minOf(maxChunks, dirtyChunkQueue.size)
        var processed = 0
        repeat(attempts) {
            val pos = dirtyChunkQueue.firstOrNull() ?: return@repeat
            dirtyChunkQueue.remove(pos)
            val province = loadedChunk[pos] ?: return@repeat
            if (!province.dirty) return@repeat

            processed++
            val saved = try {
                saveChunkData(pos)
            } catch (e: Exception) {
                warning("保存区块失败 ${pos.world}:${pos.x},${pos.y} -> ${e.message}")
                false
            }
            if (!saved && loadedChunk[pos] === province && province.dirty) {
                val failures = (chunkSaveFailures[pos] ?: 0) + 1
                chunkSaveFailures[pos] = failures
                if (failures < MAX_CHUNK_SAVE_FAILURES) {
                    dirtyChunkQueue.add(pos)
                } else {
                    warning("Chunk ${pos.world}:${pos.x},${pos.y} save failed $failures times; automatic retries paused and dirty data retained in memory")
                }
            }
        }
        return processed
    }

    @SubscribeEvent
    fun onJoin(e: PlayerJoinEvent) {
        val player = e.player

        // Apply join message from rank system (condition-based, no profile data needed)
        val joinMsg = io.github.zzzyyylllty.chotentech.function.RankManager.getEligibleRankDisplay(player, "joinmessage")
        if (joinMsg.isNotEmpty()) {
            e.joinMessage(joinMsg.replace("<player>", io.github.zzzyyylllty.chotentech.function.RankManager.buildPlayerListName(player)).toComponent())
        }

        player.addPotionEffect(PotionEffect(PotionEffectType.SLOWNESS, 100, 10))
        player.addPotionEffect(PotionEffect(PotionEffectType.BLINDNESS, 100, 10))
        player.addPotionEffect(PotionEffect(PotionEffectType.WEAKNESS, 100, 127))
        player.addPotionEffect(PotionEffect(PotionEffectType.RESISTANCE, 100, 127))

        submitAsync {
            Thread.sleep(2000)
            // 等待期间已退出:中止加载链,避免对离线玩家执行 initData/loadProfile 与写库
            if (!player.isOnline) return@submitAsync
            submit { sendLoadingTips(player, "载入中...") }
            submit { sendLoadingTips(player, "正在拉取数据...") }
            // initData 失败也不能中断后续流程:否则 setPending 不会执行,玩家将跳过强制选择自由移动
            var loaded: PlayerData? = null
            try {
                loaded = initData(player)
            } catch (e: Exception) {
                warning("initData 失败 ${player.name}: ${e.message}")
            }
            // initData 执行期间玩家退出:清理 initData 重新塞回的 map 条目。
            // 引用比对后再移除,避免误删退出期间重新加入的新连接数据
            if (!player.isOnline) {
                val uuid = player.uniqueId.toString()
                playerDataMap.computeIfPresent(uuid) { _, cur -> if (cur === loaded) null else cur }
                return@submitAsync
            }
            submit {
                io.github.zzzyyylllty.chotentech.listener.ProfileListener.setPending(player)
            }
            submit {
                // 登录流程完成标记:此后才允许档案选择/传送,加载期发送的传送包会被客户端的陈旧位置包拉回
                io.github.zzzyyylllty.chotentech.listener.ProfileListener.markLoginComplete(player.uniqueId.toString())
                // 每日登录奖励:订阅生效且当天未领取时自动发放(档案/共享数据此时已就绪)
                io.github.zzzyyylllty.chotentech.function.subscription.SubscriptionManager.onDailyLogin(player)
                sendLoadingTips(player, "完成.")
                player.playSound(player, Sound.BLOCK_NOTE_BLOCK_PLING, SoundCategory.MASTER, 1f, 1.7f)
                player.showTitle(
                    Title.title(
                        "<#EFDF8F>阈限<#84D1CB>天际<#637FAF>服务器".toComponent(),
                        "<#8FD4A6>${player.name}".toComponent()
                    )
                )
            }
            Thread.sleep(400)
            submit { player.playSound(player, Sound.ENTITY_ELDER_GUARDIAN_CURSE, SoundCategory.MASTER, 1f, 1.7f) }
        }
    }

    val title = "<#bae8c9><b>道阻且长".toComponent()

    fun sendLoadingTips(player: Player, message: String) {
        player.playSound(player, Sound.BLOCK_NOTE_BLOCK_SNARE, SoundCategory.MASTER, 1f, 2f)
        player.showTitle(
            Title.title(
                title,
                "<#84D1CB>${message}<#70b3ab>...".toComponent(),
                Title.Times.times(
                    java.time.Duration.ofMillis(0),
                    java.time.Duration.ofMillis(1000),
                    java.time.Duration.ofMillis(0)
                )
            )
        )
    }

    @SubscribeEvent
    fun onQuit(e: PlayerQuitEvent) {
        val player = e.player
        val uuid = player.uniqueId.toString()

        // Apply quit message from rank system
        val quitMsg = io.github.zzzyyylllty.chotentech.function.RankManager.getEligibleRankDisplay(player, "quitmessage")
        if (quitMsg.isNotEmpty()) {
            e.quitMessage(quitMsg.replace("<player>", io.github.zzzyyylllty.chotentech.function.RankManager.buildPlayerListName(player)).toComponent())
        }

        cleanupNoclipState(uuid)
        DamageTypeRegistry.getHandler("burn")?.let { (it as? io.github.zzzyyylllty.chotentech.damage.handlers.BurnHandler)?.cancel(player) }
        io.github.zzzyyylllty.chotentech.listener.ProfileListener.onPlayerQuit(e)
        // 下线取消 consumable 延时任务，防止任务残留/重复执行
        cancelConsumableTasks(uuid)
        // 清理会话级 HUD 缓存
        playerHudMap.remove(uuid)
        // Chemdah 默认退出释放与自动保存已关闭,由本插件控制档案生命周期。
        // 显式 Player 参数保存不会访问 PlayerProfile.player 的离线懒加载属性。
        ChemdahAPI.playerProfile[player.name]?.let { profile ->
            profile.isReleased = true
            profile.push(player)
            // 触发 Released 事件,清理 Chemdah 缓存并等待其它监听器完成。
            ink.ptms.chemdah.core.database.Database.releaseProfile(player).join()
        }
        // Save synchronously — submitAsync may not execute during shutdown
        releaseData(player)
        submitAsync {
            for (session in sharedNoclipSessions.values) {
                session.playersInRange.remove(uuid)
                session.paidBy.remove(uuid)
            }
        }
    }

    @Awake(LifeCycle.DISABLE)
    fun saveAllPlayerData() {
        autoLoadTask?.cancel()
        autoLoadTask = null
        // Save from in-memory map: Bukkit.getOnlinePlayers() may be empty at shutdown
        for ((uuid, data) in playerDataMap) {
            try {
                val profileId = ProfileManager.getSharedData(uuid).activeProfileId
                ProfileManager.syncToSharedData(uuid, data)
                ProfileManager.saveSharedData(uuid)
                if (profileId.isNotEmpty()) {
                    ProfileManager.saveProfileData(uuid, profileId, ProfileManager.stripSharedFields(data))
                }
            } catch (e: Exception) {
                warning("保存玩家数据失败 $uuid: ${e.message}")
            }
        }
        if (!CHUNK_PDC_ENABLED) return

        // Save dirty chunk PDC synchronously while already-loaded chunks remain accessible.
        if (!Bukkit.isPrimaryThread()) {
            warning("停服时区块保存未执行：生命周期回调不在服务器主线程")
            return
        }
        // Reconcile any legacy/direct dirty-flag writes before the one-shot shutdown flush.
        loadedChunk.forEach { (pos, province) -> if (province.dirty) dirtyChunkQueue.add(pos) }
        val shutdownBatchSize = dirtyChunkQueue.size
        val savedOrAttempted = flushDirtyChunks(shutdownBatchSize.coerceAtLeast(1))
        val remainingDirty = loadedChunk.values.count { it.dirty }
        if (remainingDirty > 0 || recoveredChunks.isNotEmpty()) {
            val journaled = persistRecoveryJournal()
            warning("停服时仍有 $remainingDirty 个脏区块未写入（本轮尝试 $savedOrAttempted 个）；恢复日志${if (journaled) "已保存" else "保存失败"}")
        }
    }
}

class ChoTenDataHelper(val player: Player) {
    val data = playerDataMap[player.uniqueId.toString()] ?: DataManager.initData(player)

    fun addSanity(amount: Double) {
        data.sanity = minOf(maxOf(data.sanity + amount, 0.0), data.effectiveMaxSanity)
    }

    fun removeSanity(amount: Double) {
        data.sanity = maxOf(data.sanity - amount, 0.0)
    }

    fun setSanity(amount: Double) {
        data.sanity = minOf(maxOf(amount, 0.0), data.effectiveMaxSanity)
    }

    fun fullSanity() {
        data.sanity = data.effectiveMaxSanity
    }

    fun resetSanity() {
        data.sanity = minOf(maxOf(config.getDouble("default.sanity", 40.0), 0.0), data.effectiveMaxSanity)
    }

    fun addMaxSanity(amount: Double) {
        data.maxSanity = maxOf(data.maxSanity + amount, 0.0)
    }

    fun removeMaxSanity(amount: Double) {
        data.maxSanity = maxOf(data.maxSanity - amount, 0.0)
    }

    fun setMaxSanity(amount: Double) {
        data.maxSanity = maxOf(amount, 0.0)
    }

    fun resetMaxSanity() {
        data.maxSanity = maxOf(config.getDouble("default.max-sanity", 100.0), 0.0)
    }

    fun addSanityRegeneration(amount: Double) {
        val current = getSanityRegenModifierValue()
        setSanityRegenModifier(maxOf(current + amount, 0.0))
    }

    fun removeSanityRegeneration(amount: Double) {
        val current = getSanityRegenModifierValue()
        setSanityRegenModifier(maxOf(current - amount, 0.0))
    }

    fun setSanityRegeneration(amount: Double) {
        setSanityRegenModifier(maxOf(amount, 0.0))
    }

    fun resetSanityRegeneration() {
        setSanityRegenModifier(0.0)
    }

    private companion object {
        private val SANITY_REGEN_MODIFIER_UUID = UUID.fromString("00000000-0000-0000-0000-000000000001")
    }

    private fun getSanityRegenModifierValue(): Double {
        return AttributeManager.getPlayerPersistentData(player.uniqueId)
            .modifiers.firstOrNull { it.uuid == SANITY_REGEN_MODIFIER_UUID }?.value ?: 0.0
    }

    private fun setSanityRegenModifier(value: Double) {
        val uuid = player.uniqueId
        AttributeManager.removeModifierByUuid(uuid, SANITY_REGEN_MODIFIER_UUID)
        if (value > 0.0) {
            AttributeManager.addModifier(uuid, AttributeModifier(
                attributeId = "sanity_regeneration",
                value = value,
                type = ModifierType.ADD,
                source = ModifierSource.OTHER,
                uuid = SANITY_REGEN_MODIFIER_UUID
            ))
        }
    }

    fun addStress(amount: Double) {
        data.stress = minOf(maxOf(data.stress + amount, 0.0), 100.0)
    }

    fun removeStress(amount: Double) {
        data.stress = maxOf(data.stress - amount, 0.0)
    }

    fun setStress(amount: Double) {
        data.stress = minOf(maxOf(amount, 0.0), 100.0)
    }

    fun resetStress() {
        data.stress = minOf(maxOf(config.getDouble("default.stress", 0.0), 0.0), 100.0)
    }

    fun addDarkness(amount: Double) {
        data.darkness = minOf(maxOf(data.darkness + amount, 0.0), data.effectiveMaxDarkness)
    }

    fun removeDarkness(amount: Double) {
        data.darkness = maxOf(data.darkness - amount, 0.0)
    }

    fun setDarkness(amount: Double) {
        data.darkness = minOf(maxOf(amount, 0.0), data.effectiveMaxDarkness)
    }

    fun fullDarkness() {
        data.darkness = data.effectiveMaxDarkness
    }

    fun resetDarkness() {
        data.darkness = minOf(maxOf(config.getDouble("default.darkness", 15.0), 0.0), data.effectiveMaxDarkness)
    }

    fun addMaxDarkness(amount: Double) {
        data.maxDarkness = maxOf(data.maxDarkness + amount, 0.0)
    }

    fun removeMaxDarkness(amount: Double) {
        data.maxDarkness = maxOf(data.maxDarkness - amount, 0.0)
    }

    fun setMaxDarkness(amount: Double) {
        data.maxDarkness = maxOf(amount, 0.0)
    }

    fun resetMaxDarkness() {
        data.maxDarkness = maxOf(config.getDouble("default.max-darkness", 100.0), 0.0)
    }

    fun exitNoclip() {
        data.noclipCooldownEnd = System.currentTimeMillis() + ((data.noclipPoint?.cooldown ?: 10.0) * 1000).roundToLong()
        data.noclipPoint = null
        data.noclipping = false
        data.noclipTimeEnd = null
    }

    fun updateLevel() {
        val newLevelId = player.getPlayerLevel()?.id
        if (newLevelId == null || newLevelId == data.activeLevelStr) return

        val oldLevelId = data.activeLevelStr
        val isNew = data.exploreredLevels.add(newLevelId)
        data.activeLevelStr = newLevelId

        if (isNew) {
            val level = data.activeLevel
            if (level != null) {
                player.sendMessage("<#DFBD7C>■ <#8FD4A6>发现新层级: <#EFDF8F>${level.prefix}${level.name}".toComponent())
                player.sendMessage("<#A9B4C3>${level.generateLore()}".toComponent())
            }
        }

        // Reset EACH-mode random noclip selections
        if (oldLevelId != null) {
            io.github.zzzyyylllty.chotentech.function.noclip.RandomNoclipSelector.resetPlayerRandom(player.uniqueId.toString(), oldLevelId)
            data.totalLevelExits++
            io.github.zzzyyylllty.chotentech.data.profile.ProfileManager.getSharedData(data.uuid).totalLevelExits++
        }

        resetAndPlayLevelMusic(oldLevelId?.let { levelsList[it]?.music })
    }

    fun activeLevel(): Level? {
        return data.activeLevel
    }

    // 肢体状态效果接口：与 Bukkit 玩家状态一样，请在主线程修改。

    fun addStatusEffect(type: String, level: Int, durationMs: Long) {
        when {
            type == DEHYDRATION || type == SEVERE_DEHYDRATION ->
                addBodyStatusEffect(BodyParts.STOMACH, type, level, durationMs)
            type == FRACTURE -> {
                listOf(BodyParts.LLEG, BodyParts.RLEG).forEach {
                    addBodyStatusEffect(it, type, level, durationMs)
                }
            }
            else -> addBodyStatusEffect(BodyParts.HEAD, type, level, durationMs)
        }
    }

    fun addBodyStatusEffect(part: String, type: String, level: Int = 1, durationMs: Long = Long.MAX_VALUE): Boolean {
        return data.bodyHealth.applyEffect(part, type, level, durationMs)
    }

    fun removeBodyStatusEffect(part: String, type: String): Boolean = data.bodyHealth.removeEffect(part, type)
    fun bandageBodyPart(part: String): Boolean = data.bodyHealth.bandage(part)

    fun removeStatusEffect(type: String) {
        data.statusEffects.removeAll { it.type == type }
        data.bodyHealth.parts.values.forEach { it.effects.remove(type) }
    }
    fun hasStatusEffect(type: String): Boolean = data.bodyHealth.hasEffect(type) || data.statusEffects.any { it.type == type }
    fun getStatusEffectLevel(type: String): Int = (data.bodyHealth.parts.values.flatMap { it.effects.values } + data.statusEffects)
        .filter { it.type == type }.maxOfOrNull { it.level } ?: 0
    fun clearAllStatusEffects() {
        data.statusEffects.clear()
        data.bodyHealth.parts.values.forEach { it.effects.clear() }
    }
    fun addWater(amount: Double) { setWater(data.bodyHealth.water + amount) }
    fun setWater(amount: Double) {
        if (!amount.isFinite()) return
        data.bodyHealth.normalize()
        data.bodyHealth.water = amount.coerceIn(0.0, data.bodyHealth.maxWater)
        if (data.bodyHealth.water > 0) {
            data.bodyHealth.dehydrationTicks = 0
            removeStatusEffect(DEHYDRATION)
            removeStatusEffect(SEVERE_DEHYDRATION)
        }
    }

    // === 食物（自定义饥饿值/饱和度） ===

    fun addHunger(amount: Double) {
        data.customHunger = (data.customHunger + amount).coerceIn(0.0, data.maxCustomHunger)
    }
    fun removeHunger(amount: Double) {
        data.customHunger = maxOf(data.customHunger - amount, 0.0)
    }
    fun setHunger(amount: Double) {
        data.customHunger = amount.coerceIn(0.0, data.maxCustomHunger)
    }
    fun resetHunger() {
        data.customHunger = minOf(defCustomHunger, data.maxCustomHunger)
    }
    fun fullHunger() {
        data.customHunger = data.maxCustomHunger
    }

    fun addSaturation(amount: Double) {
        data.customSaturation = (data.customSaturation + amount).coerceIn(0.0, data.maxCustomSaturation)
    }
    fun removeSaturation(amount: Double) {
        data.customSaturation = maxOf(data.customSaturation - amount, 0.0)
    }
    fun setSaturation(amount: Double) {
        data.customSaturation = amount.coerceIn(0.0, data.maxCustomSaturation)
    }
    fun resetSaturation() {
        data.customSaturation = minOf(defCustomSaturation, data.maxCustomSaturation)
    }
    fun fullSaturation() {
        data.customSaturation = data.maxCustomSaturation
    }

    // === 体力 ===

    fun addStamina(amount: Double) {
        data.stamina = minOf(maxOf(data.stamina + amount, 0.0), data.maxStamina)
    }

    fun setStamina(amount: Double) {
        data.stamina = amount.coerceIn(0.0, data.maxStamina)
    }

    fun resetStamina() {
        data.stamina = minOf(defStamina, data.maxStamina)
    }

    fun fullStamina() {
        data.stamina = data.maxStamina
    }

    // === 手部体力 ===
    // 全部走 HandStamina：它会顺带刷新「最后一次消耗时间」，
    // 这样「5 秒后才开始按 5%/秒 回复」的规则对命令 / 脚本改值同样成立。

    fun addHandStamina(amount: Double) {
        if (amount >= 0.0) {
            data.handStamina = minOf(data.handStamina + amount, data.maxHandStamina)
        } else {
            player()?.let { HandStamina.spend(it, data, -amount) }
                ?: run { data.handStamina = maxOf(data.handStamina + amount, 0.0) }
        }
    }

    fun setHandStamina(amount: Double) {
        val p = player()
        if (p != null) HandStamina.set(p, data, amount) else data.handStamina = amount.coerceIn(0.0, data.maxHandStamina)
    }

    fun resetHandStamina() {
        data.handStamina = minOf(defHandStamina, data.maxHandStamina)
    }

    fun fullHandStamina() {
        data.handStamina = data.maxHandStamina
    }

    /** 这条数据对应的在线玩家（不在线就返回 null，改值走裸赋值）。 */
    private fun player(): org.bukkit.entity.Player? =
        runCatching { org.bukkit.Bukkit.getPlayer(java.util.UUID.fromString(data.uuid)) }.getOrNull()

    fun addConsumption(amount: Double) {
        data.consumption = (data.consumption + amount).coerceIn(0.0, 100.0)
    }
    fun removeConsumption(amount: Double) {
        data.consumption = maxOf(data.consumption - amount, 0.0)
    }
    fun setConsumption(amount: Double) {
        data.consumption = amount.coerceIn(0.0, 100.0)
    }
    fun resetConsumption() {
        data.consumption = 0.0
    }

    // === 信任 ===

    fun getAffection(npcId: String): Long {
        return data.affection.getOrDefault(npcId, 0L)
    }

    fun setAffection(npcId: String, value: Long) {
        data.affection[npcId] = value
    }

    fun addAffection(npcId: String, amount: Long) {
        val current = data.affection.getOrDefault(npcId, 0L)
        data.affection[npcId] = current + amount
    }

    fun removeAffection(npcId: String, amount: Long) {
        val current = data.affection.getOrDefault(npcId, 0L)
        data.affection[npcId] = maxOf(current - amount, 0L)
    }

    fun resetAffection(npcId: String) {
        data.affection.remove(npcId)
    }

    fun resetAllAffection() {
        data.affection.clear()
    }

    // === 游戏时间 ===

    fun getGameTimeHours(): Long = data.gameTimeHours

    fun setGameTimeHours(value: Long) {
        data.gameTimeHours = maxOf(value, 0L)
    }

    fun addGameTimeHours(amount: Long) {
        data.gameTimeHours = maxOf(data.gameTimeHours + amount, 0L)
    }

    fun removeGameTimeHours(amount: Long) {
        data.gameTimeHours = maxOf(data.gameTimeHours - amount, 0L)
    }

    /** 切换层级时重置并播放层级音乐;新旧层级音乐相同时不打断,继续播放 */
    fun resetAndPlayLevelMusic(previousMusic: String? = null) {
        if (previousMusic != null && previousMusic == data.activeLevel?.music) return
        data.lastMusicPlayTime = 0L
        data.musicPlayedCount = 0
        player.stopSound(AdventureSoundStop.source(AdventureSound.Source.MUSIC))
        playLevelMusic()
    }

    /** 当前层级音乐是否仍应播放(once/count 模式播完返回 false) */
    fun levelMusicCanPlay(): Boolean {
        val level = data.activeLevel ?: return false
        if (level.music == null) return false
        val repeat = ProfileManager.getSharedData(data.uuid).settings.get("levelMusicRepeat")
        return when (repeat) {
            "loop", null, "" -> true
            "once" -> data.musicPlayedCount < 1
            else -> data.musicPlayedCount < (repeat.toIntOrNull() ?: Int.MAX_VALUE)
        }
    }

    fun playLevelMusic() {
        val level = data.activeLevel ?: return
        val music = level.music ?: return
        val mode = ProfileManager.getSharedData(data.uuid).settings.get("levelMusicMode")
        if (mode == "off") return
        if (!levelMusicCanPlay()) return
        val now = System.currentTimeMillis()
        val loopInterval = io.github.zzzyyylllty.chotentech.util.OggDuration.getDuration(music)
        if (now - data.lastMusicPlayTime < loopInterval) return
        data.lastMusicPlayTime = now
        data.musicPlayedCount++
        val pitch = 0.9 + ((data.sanity / data.effectiveMaxSanity) * 0.25)
        val soundKey = if (music.contains(':')) music else "kangel:$music"
        val source = if (mode == "master") SoundCategory.MASTER else SoundCategory.MUSIC
        // 从层级区域中心点 y=320 处播放（音乐不跟随玩家）；无区域时回退到玩家位置
        val pos = level.region?.let { r ->
            val cx = (r.minimumPoint.x + r.maximumPoint.x) / 2.0
            val cz = (r.minimumPoint.z + r.maximumPoint.z) / 2.0
            level.getWorld()?.let { w -> Location(w, cx, 320.0, cz) }
        } ?: player.location
        player.playSound(pos, soundKey, source, 10000f, pitch.toFloat())
    }
}
