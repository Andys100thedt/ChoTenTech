package io.github.zzzyyylllty.chotentech.command

import io.github.zzzyyylllty.chotentech.ChoTenTech.levelsList
import io.github.zzzyyylllty.chotentech.ChoTenTech.loadedChunk
import io.github.zzzyyylllty.chotentech.ChoTenTech.playerDataMap
import io.github.zzzyyylllty.chotentech.ChoTenTech.sdClassList
import io.github.zzzyyylllty.chotentech.data.IDData
import io.github.zzzyyylllty.chotentech.data.DataManager
import io.github.zzzyyylllty.chotentech.data.DataManager.initData
import io.github.zzzyyylllty.chotentech.data.PowerManager
import io.github.zzzyyylllty.chotentech.data.generateID
import io.github.zzzyyylllty.chotentech.player.sendComponent
import org.bukkit.Bukkit
import org.bukkit.command.CommandSender
import org.bukkit.entity.Player
import taboolib.common.platform.command.CommandBody
import taboolib.common.platform.command.CommandHeader
import taboolib.common.platform.command.PermissionDefault
import taboolib.common.platform.command.int
import taboolib.common.platform.command.mainCommand
import taboolib.common.platform.command.player
import taboolib.common.platform.command.subCommand
import taboolib.common.platform.function.submit
import taboolib.common.platform.function.submitAsync
import taboolib.common.platform.service.PlatformExecutor
import kotlin.math.max
import kotlin.math.min

private const val MAX_DEBUG_CHUNK_BATCH_SIZE = 512

@CommandHeader(
    name = "chotentech-debug",
    aliases = ["cttdebug"],
    permission = "chotentech.command.debug",
    description = "Debug Command for ChoTenTech.",
    permissionMessage = "",
    permissionDefault = PermissionDefault.OP,
    newParser = false,
)
object ChoTenDebugCommand {

    @CommandBody
    val main = mainCommand {
        createModernHelper()
    }

    @CommandBody
    val getDataMap = subCommand {
        execute<CommandSender> { sender, context, argument ->
            sender.sendComponent(playerDataMap.entries.toString())
        }
    }

    @CommandBody
    val getLevelMap = subCommand {
        execute<CommandSender> { sender, context, argument ->
            sender.sendComponent(levelsList.entries.toString())
        }
    }

    @CommandBody
    val getSDClassMap = subCommand {
        execute<CommandSender> { sender, context, argument ->
            sender.sendComponent(sdClassList.entries.toString())
        }
    }
    @CommandBody
    val getIdExists = subCommand {
        dynamic("id"){
            execute<CommandSender> { sender, context, argument ->
                sender.sendComponent("${DataManager.isIDExist(context["id"])}")
            }
        }
    }
    @CommandBody
    val getDataById = subCommand {
        dynamic("id"){
            execute<CommandSender> { sender, context, argument ->
                sender.sendComponent("${DataManager.getDataByCID(context["id"])}")
            }
        }
    }

    @CommandBody
    val chunks = subCommand {
        execute<CommandSender> { sender, context, argument ->
            sender.sendMessage(loadedChunk.toString())
        }
    }

    @CommandBody
    val powers = subCommand {
        execute<CommandSender> { sender, context, argument ->
            sender.sendMessage(PowerManager.getRuntimeMap().toString())
        }
    }

    @CommandBody
    val chunkCurrent = subCommand {
        execute<CommandSender> { sender, context, argument ->
            val chunk = (sender as Player).chunk
            sender.sendMessage(DataManager.getChunkData(chunk).toString())
        }
    }

    @CommandBody
    val chunkSave = subCommand {
        int("x1") {
            int("z1") {
                int("x2") {
                    int("z2") {
                        dynamic("mode") {
                            execute<CommandSender> { sender, context, argument ->
                                val player = sender as? Player
                                if (player == null) {
                                    sender.sendComponent("<#E08A98>该调试命令只能由玩家执行。")
                                    return@execute
                                }
                                if (!Bukkit.isPrimaryThread()) {
                                    sender.sendComponent("<#E08A98>该调试命令必须在服务器主线程启动。")
                                    return@execute
                                }

                                if (!DataManager.CHUNK_PDC_ENABLED) {
                                    sender.sendComponent("<#E08A98>区块 PDC 系统已暂停。")
                                    return@execute
                                }

                                val mode = context["mode"].toString().uppercase()
                                if (mode != "CLEAR" && mode != "LOG_UNBREAK") {
                                    sender.sendComponent("<#E08A98>未知模式：$mode（可用 CLEAR、LOG_UNBREAK）")
                                    return@execute
                                }

                                val x1 = context["x1"].toString().toIntOrNull()
                                val x2 = context["x2"].toString().toIntOrNull()
                                val z1 = context["z1"].toString().toIntOrNull()
                                val z2 = context["z2"].toString().toIntOrNull()
                                if (x1 == null || x2 == null || z1 == null || z2 == null) {
                                    sender.sendComponent("<#E08A98>坐标无效。")
                                    return@execute
                                }

                                val minChunkX = Math.floorDiv(min(x1, x2), 16)
                                val maxChunkX = Math.floorDiv(max(x1, x2), 16)
                                val minChunkZ = Math.floorDiv(min(z1, z2), 16)
                                val maxChunkZ = Math.floorDiv(max(z1, z2), 16)
                                val width = maxChunkX.toLong() - minChunkX.toLong() + 1L
                                val depth = maxChunkZ.toLong() - minChunkZ.toLong() + 1L
                                if (width > MAX_DEBUG_CHUNK_BATCH_SIZE ||
                                    depth > MAX_DEBUG_CHUNK_BATCH_SIZE ||
                                    width * depth > MAX_DEBUG_CHUNK_BATCH_SIZE
                                ) {
                                    sender.sendComponent("<#E08A98>单次最多处理 $MAX_DEBUG_CHUNK_BATCH_SIZE 个区块。")
                                    return@execute
                                }

                                val playerId = player.uniqueId
                                val worldName = player.world.name
                                var chunkX = minChunkX
                                var chunkZ = minChunkZ
                                var processed = 0
                                var pendingSaves = 0
                                var failed = 0
                                var task: PlatformExecutor.PlatformTask? = null
                                sender.sendComponent("<#84D1CB>开始逐 tick 处理 ${width * depth} 个区块（$mode）。")
                                task = submit(period = 1, delay = 1) {
                                    val currentPlayer = Bukkit.getPlayer(playerId)
                                    val world = Bukkit.getWorld(worldName)
                                    if (currentPlayer == null || world == null) {
                                        task?.cancel()
                                        task = null
                                        return@submit
                                    }

                                    val finished = chunkX == maxChunkX && chunkZ == maxChunkZ
                                    try {
                                        // Chunk exists only for this main-thread tick; never hand it to an async task.
                                        val chunk = world.getChunkAt(chunkX, chunkZ)
                                        val saved = when (mode) {
                                            "CLEAR" -> DataManager.clearChunkData(chunk)
                                            else -> DataManager.logUnbreakChunkData(chunk)
                                        }
                                        if (!saved) pendingSaves++
                                        processed++
                                    } catch (e: Exception) {
                                        failed++
                                        io.github.zzzyyylllty.chotentech.logger.warningS(
                                            "Debug chunk $worldName:$chunkX,$chunkZ failed: ${e.message}"
                                        )
                                    }

                                    if (!finished) {
                                        if (chunkZ < maxChunkZ) {
                                            chunkZ++
                                        } else {
                                            chunkX++
                                            chunkZ = minChunkZ
                                        }
                                    }

                                    if (finished) {
                                        task?.cancel()
                                        task = null
                                        currentPlayer.sendComponent(
                                            "<#8FD4A6>区块任务结束：处理 $processed，待自动保存 $pendingSaves，失败 $failed。"
                                        )
                                    }
                                }
                            }
                            suggestion<CommandSender> { sender, context ->
                                listOf("CLEAR", "LOG_UNBREAK")
                            }
                        }
                    }
                }
            }
        }
    }

    @CommandBody
    val loadData = subCommand {
        execute<CommandSender> { sender, context, argument ->
            // 转化为Bukkit的Player
            val player = sender as Player
            player?.let { initData(it) }
        }
    }
    @CommandBody
    val getDataByPlayer = subCommand {
        player("user") {
            execute<CommandSender> { sender, context, argument ->
                val user = context.player("user")
                // 转化为Bukkit的Player
                val bukkitPlayer = user.castSafely<Player>()
                sender.sendComponent("${DataManager.getData(bukkitPlayer?.uniqueId.toString())}")
            }
        }
    }
    @CommandBody
    val changePlayerId = subCommand {
        player("user") {
            dynamic("id"){
                execute<CommandSender> { sender, context, argument ->
                    val user = context.player("user")
                    // 转化为Bukkit的Player
                    val bukkitPlayer = user.castSafely<Player>()
                    if (DataManager.isIDExist(context["id"]))
                        sender.sendComponent("userId must be unique")
                    else {
                        val data = bukkitPlayer?.let { DataManager.getData(it.uniqueId.toString()) }
                        bukkitPlayer?.let {
                            val id = context["id"].toLong()
                            if (data == null) sender.sendComponent("<#E08A98>未找到玩家数据")
                            data?.let { playerData -> DataManager.modifyUserID(id, playerData) }
                        }
                    }
                }
                dynamic("type"){
                    execute<CommandSender> { sender, context, argument ->
                        val user = context.player("user")
                        // 转化为Bukkit的Player
                        val bukkitPlayer = user.castSafely<Player>()
                        if (DataManager.isIDExist(context["id"]))
                            sender.sendComponent("userId must be unique")
                        else {
                            val data = bukkitPlayer?.let { DataManager.getData(it.uniqueId.toString()) }
                            bukkitPlayer?.let {
                                val id = context["id"].toLong()
                                val type = context["type"]
                                if (data == null) sender.sendComponent("<#E08A98>未找到玩家数据")
                                data?.let { playerData -> DataManager.modifyUserIDData(IDData(id, type), playerData) }
                            }
                        }
                    }
                }
            }
        }
    }
    @CommandBody
    val randomGenerateID = subCommand {
        execute<CommandSender> { sender, context, argument ->
            submitAsync {
                repeat(10) {
                    sender.sendComponent(generateID().toString())
                }
            }
        }
    }

}
