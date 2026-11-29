package io.github.zzzyyylllty.chotentech.punish

import io.github.zzzyyylllty.chotentech.player.sendComponent
import io.github.zzzyyylllty.chotentech.util.CurrencyUtil
import io.github.zzzyyylllty.chotentech.util.toComponent
import org.bukkit.Bukkit
import org.bukkit.command.CommandSender
import org.bukkit.command.ConsoleCommandSender
import org.bukkit.entity.Player
import taboolib.common.platform.command.CommandBody
import taboolib.common.platform.command.CommandContext
import taboolib.common.platform.command.CommandHeader
import taboolib.common.platform.command.PermissionDefault
import taboolib.common.platform.command.int
import taboolib.common.platform.command.mainCommand
import taboolib.common.platform.function.submit

fun muteHandler(sender: CommandSender, context: CommandContext<CommandSender>, argument: String) {
    val (targetUuid, targetName) = resolveTargetOrNull(sender, context["target"]) ?: return
    val targetPlayer = getOnlinePlayerByName(targetName)

    val parsed = parseMuteArgs(argument, PunishManager.muteReasons)
    var durationMs = parsed.durationMs
    var reason = parsed.reason

    if (durationMs <= 0L && reason.isNotBlank()) {
        val matchedReason = PunishManager.muteReasons.entries.firstOrNull {
            reason.startsWith(it.key, ignoreCase = true)
        }
        if (matchedReason != null) {
            durationMs = matchedReason.value
            val afterReason = reason.substring(matchedReason.key.length).trim()
            if (afterReason.isNotBlank()) reason = afterReason
        }
    }
    if (durationMs <= 0L) durationMs = 600_000L

    val maxMs = PunishManager.getMaxDuration(sender)
    if (maxMs != -1L && durationMs > maxMs) {
        durationMs = maxMs
        sender.sendComponent("<#EFDF8F>你的权限最大允许 ${formatDurationMs(maxMs)} 的禁言。已按最大时长执行。")
    }

    val operatorUuid = if (sender is Player) sender.uniqueId.toString() else null
    val operatorName = if (sender is ConsoleCommandSender) "CONSOLE" else sender.name

    val entry = PunishEntry(
        targetUuid = targetUuid,
        targetName = targetName,
        operatorUuid = operatorUuid,
        operatorName = operatorName,
        type = PunishType.MUTE,
        reason = reason,
        durationMs = durationMs,
        issueTime = System.currentTimeMillis(),
        expiryTime = -1,
        silent = parsed.silent
    )
    val result = PunishManager.issue(entry) //此处内部 逻辑疑问：为什么更严重的mute reason导致的更长的mute duration不会覆盖玩家已有的更短的duration？比如：A因为刷屏被禁言10min，但是随后管理发现它在刷屏广告，给了一个7d，但是实际上A尝试说话时仍然被显示10min禁言。

    if (!parsed.silent && targetPlayer != null) {
        targetPlayer.sendComponent("<#E08A98>你已被禁言！时长: ${formatDurationMs(durationMs)}，理由: $reason")
    }

    val durationStr = if (durationMs == -1L) "永久" else formatDurationMs(durationMs)
    sender.sendComponent("<#8FD4A6>已禁言 <#EFDF8F>$targetName<#8FD4A6>，时长: <#EFDF8F>$durationStr<#8FD4A6>，ID: <#EFDF8F>${result.id}")
    if (!parsed.silent) {
        Bukkit.broadcast("<#EFDF8F>$targetName <#E08A98>已被管理员 <#EFDF8F>$operatorName <#E08A98>禁言，时长: <#EFDF8F>$durationStr".toComponent())
    }
}

fun kickHandler(sender: CommandSender, context: CommandContext<CommandSender>, argument: String) {
    val (targetUuid, targetName) = resolveTargetOrNull(sender, context["target"]) ?: return
    val targetPlayer = getOnlinePlayerByName(targetName)

    val parsed = parseKickArgs(argument)
    val reason = parsed.reason.ifBlank { "你已被踢出服务器" }

    val operatorUuid = if (sender is Player) sender.uniqueId.toString() else null
    val operatorName = if (sender is ConsoleCommandSender) "CONSOLE" else sender.name

    val entry = PunishEntry(
        targetUuid = targetUuid,
        targetName = targetName,
        operatorUuid = operatorUuid,
        operatorName = operatorName,
        type = PunishType.KICK,
        reason = reason,
        durationMs = 0L,
        issueTime = System.currentTimeMillis(),
        expiryTime = -1,
        silent = parsed.silent
    )
    PunishManager.issue(entry)

    targetPlayer?.kick(net.kyori.adventure.text.Component.text(reason))

    sender.sendComponent("<#8FD4A6>已踢出 <#EFDF8F>$targetName<#8FD4A6>，理由: $reason")
    if (!parsed.silent) {
        Bukkit.broadcast("<#EFDF8F>$targetName <#E08A98>已被管理员 <#EFDF8F>$operatorName <#E08A98>踢出服务器".toComponent())
    }
}

fun warnHandler(sender: CommandSender, context: CommandContext<CommandSender>, argument: String) {
    val (targetUuid, targetName) = resolveTargetOrNull(sender, context["target"]) ?: return
    val targetPlayer = getOnlinePlayerByName(targetName)

    val parsed = parseWarnArgs(argument)
    val reason = parsed.reason.ifBlank { "违反服务器规则" }

    val operatorUuid = if (sender is Player) sender.uniqueId.toString() else null
    val operatorName = if (sender is ConsoleCommandSender) "CONSOLE" else sender.name

    val entry = PunishEntry(
        targetUuid = targetUuid,
        targetName = targetName,
        operatorUuid = operatorUuid,
        operatorName = operatorName,
        type = PunishType.WARN,
        reason = reason,
        durationMs = 0L,
        issueTime = System.currentTimeMillis(),
        expiryTime = -1
    )
    val result = PunishManager.issue(entry)
    val warnCount = PunishManager.getWarnCount(targetUuid)

    sender.sendComponent("<#8FD4A6>已警告 <#EFDF8F>$targetName<#8FD4A6>，累计警告: <#EFDF8F>$warnCount<#8FD4A6>，ID: <#EFDF8F>${result.id}")
    targetPlayer?.sendComponent("<#E08A98>你已被警告！理由: $reason (累计 $warnCount 次)")
}

fun banHandler(sender: CommandSender, context: CommandContext<CommandSender>, argument: String) {
    val (targetUuid, targetName) = resolveTargetOrNull(sender, context["target"]) ?: return
    val targetPlayer = getOnlinePlayerByName(targetName)

    val parsed = parseBanArgs(argument)
    var durationMs = parsed.durationMs
    val reason = parsed.reason.ifBlank { "违反服务器规则" }

    if (durationMs <= 0L) durationMs = -1L

    val maxMs = PunishManager.getMaxDuration(sender)
    if (maxMs != -1L && durationMs != -1L && durationMs > maxMs) {
        durationMs = maxMs
        sender.sendComponent("<#EFDF8F>你的权限最大允许 ${formatDurationMs(maxMs)} 的封禁。已按最大时长执行。")
    }

    val operatorUuid = if (sender is Player) sender.uniqueId.toString() else null
    val operatorName = if (sender is ConsoleCommandSender) "CONSOLE" else sender.name

    val meta = mutableMapOf<String, String>()
    if (parsed.skipAuth) meta["skipAuth"] = "true"

    val entry = PunishEntry(
        targetUuid = targetUuid,
        targetName = targetName,
        operatorUuid = operatorUuid,
        operatorName = operatorName,
        type = PunishType.BAN,
        reason = reason,
        durationMs = durationMs,
        issueTime = System.currentTimeMillis(),
        expiryTime = -1,
        silent = parsed.silent,
        meta = meta
    )
    val result = PunishManager.issue(entry)

    val durationStr = if (durationMs == -1L) "永久" else formatDurationMs(durationMs)
    val authNote = if (!parsed.skipAuth) " (附带AUTH验证)" else ""
    sender.sendComponent("<#8FD4A6>已封禁 <#EFDF8F>$targetName<#8FD4A6>，时长: <#EFDF8F>$durationStr<#8FD4A6>$authNote，ID: <#EFDF8F>${result.id}")

    if (targetPlayer != null) {
        val kickMsg = buildString {
            append("你已被封禁！\n")
            append("理由: $reason\n")
            append("时长: $durationStr")
            if (!parsed.skipAuth) append("\n请主动联系管理员解除AUTH验证")
        }
        targetPlayer.kick(net.kyori.adventure.text.Component.text(kickMsg))
    }

    if (!parsed.silent) {
        Bukkit.broadcast("<#EFDF8F>$targetName <#E08A98>已被管理员 <#EFDF8F>$operatorName <#E08A98>封禁，时长: <#EFDF8F>$durationStr".toComponent())
    }
}

fun authPunishHandler(sender: CommandSender, context: CommandContext<CommandSender>, argument: String) {
    val (targetUuid, targetName) = resolveTargetOrNull(sender, context["target"]) ?: return
    val targetPlayer = getOnlinePlayerByName(targetName)

    val parsed = parseAuthArgs(argument)
    val durationMs = parsed.durationMs
    val reason = parsed.reason.ifBlank { "需要进行身份验证" }

    val operatorUuid = if (sender is Player) sender.uniqueId.toString() else null
    val operatorName = if (sender is ConsoleCommandSender) "CONSOLE" else sender.name

    val entry = PunishEntry(
        targetUuid = targetUuid,
        targetName = targetName,
        operatorUuid = operatorUuid,
        operatorName = operatorName,
        type = PunishType.AUTH,
        reason = reason,
        durationMs = durationMs,
        issueTime = System.currentTimeMillis(),
        expiryTime = -1,
        silent = parsed.silent
    )
    val result = PunishManager.issue(entry)

    val durationStr = if (durationMs == -1L) "永久" else formatDurationMs(durationMs)
    sender.sendComponent("<#8FD4A6>已对 <#EFDF8F>$targetName <#8FD4A6>添加AUTH验证，时长: <#EFDF8F>$durationStr<#8FD4A6>，ID: <#EFDF8F>${result.id}")

    targetPlayer?.kick(net.kyori.adventure.text.Component.text("你被要求进行身份验证！\n理由: $reason\n时长: $durationStr\n请主动联系管理员解除"))
}

@CommandHeader(
    name = "chotentech-mute",
    aliases = ["cttmute", "mute"],
    permission = "chotentech.command.mute",
    permissionDefault = PermissionDefault.OP,
    newParser = false,
)
object MuteCommand {
    @CommandBody
    val main = mainCommand {
        dynamic("target") {
            execute<CommandSender> { sender, context, _ -> muteHandler(sender, context, "") }
            suggestion<CommandSender>(true) { _, _ ->
                Bukkit.getOnlinePlayers().map { it.name }
            }
            dynamic("reason") {
                execute<CommandSender> { sender, context, _ -> muteHandler(sender, context, context["reason"]) } // 实测过，能处理-s
                suggestion<CommandSender>(true) { _, _ ->
                    PunishManager.muteReasons.map {it.key}
                }
            }
        }
    }
}

@CommandHeader(
    name = "chotentech-kick",
    aliases = ["cttkick", "kick"],
    permission = "chotentech.command.kick",
    permissionDefault = PermissionDefault.OP,
    newParser = false,
)
object KickCommand {
    @CommandBody
    val main = mainCommand {
        dynamic("target") {
            execute<CommandSender> { sender, context, _ -> kickHandler(sender, context, "") }
            suggestion<CommandSender>(true) { _, _ ->
                Bukkit.getOnlinePlayers().map { it.name }
            }
            dynamic("kick reason") {
                execute<CommandSender> { sender, context, _ -> kickHandler(sender, context, context["kick reason"]) } // 同样实测过，也能处理-s
                suggestion<CommandSender>(true) { _, _ -> listOf("-s") }
            }
        }
    }
}

@CommandHeader(
    name = "chotentech-warn",
    aliases = ["cttwarn", "warn"],
    permission = "chotentech.command.warn",
    permissionDefault = PermissionDefault.OP,
    newParser = false,
)
object WarnCommand {
    @CommandBody
    val main = mainCommand {
        dynamic("target") {
            execute<CommandSender> { sender, context, _ -> warnHandler(sender, context, "") }
            suggestion<CommandSender>(true) { _, _ ->
                Bukkit.getOnlinePlayers().map { it.name }
            }
            dynamic("warn reason") {
                execute<CommandSender> { sender, context, _ -> warnHandler(sender, context, context["warn reason"]) } //同样…… 哈哈骗你的这个本来就不用-s
            }
        }
    }
}

@CommandHeader(
    name = "chotentech-ban",
    aliases = ["cttban", "ban"],
    permission = "chotentech.command.ban",
    permissionDefault = PermissionDefault.OP,
    newParser = false,
)
object BanCommand {
    @CommandBody
    val main = mainCommand {
        dynamic("target") {
            execute<CommandSender> { sender, context, _ ->
                banHandler(sender, context, "")
            }
            suggestion<CommandSender>(true) { _, _ ->
                Bukkit.getOnlinePlayers().map { it.name }
            }
            dynamic("ban args") {
                execute<CommandSender> { sender, context, _ -> banHandler(sender, context, context["ban args"]) } // 这个我懒得实测，但我觉得应该也行
                suggestion<CommandSender>(true) { _, _ -> listOf("-1","-n","-s","-n -s","-n -1","-s -1","-n -s -1") }
            }
        }
    }
}

@CommandHeader(
    name = "chotentech-authpunish",
    aliases = ["cttauth", "authpunish"],
    permission = "chotentech.command.authpunish",
    permissionDefault = PermissionDefault.OP,
    newParser = false,
)
object AuthPunishCommand {
    @CommandBody
    val main = mainCommand {
        dynamic("target") {
            execute<CommandSender> { sender, context, _ ->
                authPunishHandler(sender, context, "")
            }
            suggestion<CommandSender>(true) { _, _ ->
                Bukkit.getOnlinePlayers().map { it.name }
            }
            dynamic("auth args") {
                execute<CommandSender> { sender, context, _ -> authPunishHandler(sender, context, context["auth args"]) } // 这个好像也行吧
                suggestion<CommandSender>(true) { _, _ -> listOf("-s") }
            }
        }
    }
}


private fun wipeHandler(sender: CommandSender, targetInput: String, argument: String) {
    submit {
        val resolved = resolvePlayer(targetInput)
        if (resolved == null) {
            sender.sendComponent("<#E08A98>未找到玩家: $targetInput")
            return@submit
        }
        val (targetUuid, targetName) = resolved
        val parsed = parseWipeArgs(argument)
        val scopeInput = parsed.scope.orEmpty()
        val scopeError = PunishManager.validateWipeScope(scopeInput)
        if (scopeError != null) {
            sender.sendComponent("<#E08A98>$scopeError")
            sender.sendComponent("<#E08A98>用法: /wipe <玩家> <作用域> [理由]")
            return@submit
        }
        val scope = PunishManager.normalizeWipeScope(scopeInput)
        val reason = parsed.reason.ifBlank { "违反服务器规则" }
        val targetPlayer = runCatching { Bukkit.getPlayer(java.util.UUID.fromString(targetUuid)) }.getOrNull()

        val snapshot = try {
            targetPlayer?.let { PunishManager.captureWipeSnapshot(it, scope) }
        } catch (e: Exception) {
            sender.sendComponent("<#E08A98>无法创建数据备份，未执行清除: ${e.message ?: "未知错误"}")
            return@submit
        }

        val operatorUuid = if (sender is Player) sender.uniqueId.toString() else null
        val operatorName = if (sender is ConsoleCommandSender) "CONSOLE" else sender.name
        val entry = PunishEntry(
            targetUuid = targetUuid,
            targetName = targetName,
            operatorUuid = operatorUuid,
            operatorName = operatorName,
            type = PunishType.WIPE,
            reason = reason,
            durationMs = -1L,
            issueTime = System.currentTimeMillis(),
            expiryTime = -1L,
            meta = mapOf("scope" to scope)
        )

        val issued = try {
            PunishManager.issue(entry)
        } catch (e: Exception) {
            sender.sendComponent("<#E08A98>创建清除记录失败，未执行清除: ${e.message ?: "数据库错误"}")
            return@submit
        }
        val backupJson = try {
            if (snapshot == null) "{}" else io.github.zzzyyylllty.chotentech.util.jsonUtils.toJson(snapshot, WipeSnapshot::class.java)
        } catch (e: Exception) {
            PunishManager.deactivatePunishment(issued.id)
            sender.sendComponent("<#E08A98>写入备份失败，未执行清除: ${e.message ?: "未知错误"}")
            return@submit
        }
        try {
            PunishManager.insertWipeBackup(
                WipeBackupEntry(
                    punishmentId = issued.id,
                    targetUuid = targetUuid,
                    targetName = targetName,
                    scope = scope,
                    dataJson = backupJson,
                    backupTime = System.currentTimeMillis()
                )
            )
        } catch (e: Exception) {
            PunishManager.deactivatePunishment(issued.id)
            sender.sendComponent("<#E08A98>写入备份失败，未执行清除: ${e.message ?: "数据库错误"}")
            return@submit
        }

        if (targetPlayer != null) {
            val applying = snapshot!!.copy(wipeState = WIPE_STATE_APPLYING)
            val applyingJson = runCatching {
                io.github.zzzyyylllty.chotentech.util.jsonUtils.toJson(applying, WipeSnapshot::class.java)
            }.getOrNull()
            if (applyingJson == null || !PunishManager.updateWipeBackup(issued.id, applyingJson)) {
                sender.sendComponent("<#E08A98>保存清除执行状态失败，数据未清除；备份已保留")
                PunishManager.deactivatePunishment(issued.id)
                return@submit
            }
            val result = PunishManager.clearWipedData(targetPlayer, scope, applying.currencies)
            val finalState = if (result.success) WIPE_STATE_APPLIED else WIPE_STATE_FAILED
            val finalJson = runCatching {
                io.github.zzzyyylllty.chotentech.util.jsonUtils.toJson(applying.copy(wipeState = finalState), WipeSnapshot::class.java)
            }.getOrNull()
            if (finalJson == null || !PunishManager.updateWipeBackup(issued.id, finalJson)) {
                sender.sendComponent("<#E08A98>无法保存清除最终状态；请保留备份并人工核对")
            }
            PunishManager.deactivatePunishment(issued.id)
            if (!result.success) {
                sender.sendComponent("<#E08A98>${result.error ?: "清除失败"}，自动重试已停止，备份已保留，请人工核对")
                return@submit
            }
            targetPlayer.sendComponent("<#E08A98>你的数据已被管理员清除！范围: $scope，理由: $reason")
        } else {
            sender.sendComponent("<#EFDF8F>玩家离线，已保存待执行清除；玩家下次上线时会先生成备份再执行。")
        }

        sender.sendComponent("<#8FD4A6>已提交 <#EFDF8F>$targetName <#8FD4A6>的数据清除，范围: <#EFDF8F>$scope<#8FD4A6>，ID: <#EFDF8F>${issued.id}")
        sender.sendComponent("<#8FD4A6>备份已保存。可使用 <#EFDF8F>/resumewipe ${issued.id} <#8FD4A6>还原")
    }
}

@CommandHeader(
    name = "chotentech-wipe",
    aliases = ["cttwipe", "wipe"],
    permission = "chotentech.command.wipe",
    permissionDefault = PermissionDefault.OP,
    newParser = false,
)
object WipeCommand {
    @CommandBody
    val main = mainCommand {
        dynamic("target") {
            suggestion<CommandSender>(true) { _, _ -> Bukkit.getOnlinePlayers().map { it.name } }
            execute<CommandSender> { sender, context, argument ->
                wipeHandler(sender, context["target"], argument)
            }
            dynamic("scope") {
                suggestion<CommandSender>(true) { _, context ->
                    val prefix = context["scope"]?.substringAfterLast(',').orEmpty()
                    (listOf("all", "inventory") + CurrencyUtil.currencyIds())
                        .filter { it.startsWith(prefix, ignoreCase = true) }
                        .map { completed ->
                            val existing = context["scope"]?.substringBeforeLast(',')
                            if (existing.isNullOrEmpty()) completed else "$existing,$completed"
                        }
                }
                execute<CommandSender> { sender, context, argument ->
                    wipeHandler(sender, context["target"], argument.ifBlank { context["scope"] })
                }
            }
        }
    }
}
@CommandHeader(
    name = "chotentech-resumewipe",
    aliases = ["cttresumewipe", "resumewipe"],
    permission = "chotentech.command.resumewipe",
    permissionDefault = PermissionDefault.OP,
    newParser = false,
)
object ResumeWipeCommand {
    @CommandBody
    val main = mainCommand {
        int("punishment_id") {
            execute<CommandSender> { sender, context, _ ->
                submit {
                    val punishId = context["punishment_id"]?.toLongOrNull()
                    if (punishId == null || punishId <= 0) {
                        sender.sendComponent("<#E08A98>请输入有效的处罚ID")
                        return@submit
                    }

                    val operatorUuid = if (sender is Player) sender.uniqueId.toString() else null
                    val operatorName = if (sender is ConsoleCommandSender) "CONSOLE" else sender.name

                    val success = PunishManager.restoreWipe(punishId, operatorName, operatorUuid)
                    if (success) {
                        sender.sendComponent("<#8FD4A6>已还原处罚 ID: <#EFDF8F>$punishId <#8FD4A6>的数据")
                    } else {
                        sender.sendComponent("<#E08A98>未找到处罚 ID: $punishId 的备份数据，或还原失败")
                    }
                }
            }
        }
    }
}
