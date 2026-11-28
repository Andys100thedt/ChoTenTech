package io.github.zzzyyylllty.chotentech.punish

import io.github.zzzyyylllty.chotentech.player.sendComponent
import org.bukkit.Bukkit
import org.bukkit.command.CommandSender
import taboolib.common.platform.command.CommandBody
import taboolib.common.platform.command.CommandHeader
import taboolib.common.platform.command.PermissionDefault
import taboolib.common.platform.command.mainCommand
import taboolib.common.platform.function.submitAsync

@CommandHeader(
    name = "chotentech-unpunish",
    aliases = ["cttunpunish", "unpunish"],
    permission = "chotentech.command.unpunish",
    permissionDefault = PermissionDefault.OP,
    newParser = false,
)
object UnpunishCommand {
    @CommandBody
    val main = mainCommand {
        dynamic("target") {
            suggestion<CommandSender> { _, _ ->
                Bukkit.getOnlinePlayers().map { it.name }
            }
            execute<CommandSender> { sender, context, argument ->
                submitAsync {
                    val (targetUuid, targetName) = resolveTargetOrNull(sender, context["target"]) ?: return@submitAsync
                    sender.sendComponent("<#8FD4A6>已解除 <#EFDF8F>$targetName <#8FD4A6>的${"全部"}处罚")
                    PunishManager.deactivateAllForPlayer(targetUuid, null)
                    getOnlinePlayerByName(targetName)?.sendComponent("<#8FD4A6>管理员已解除你的全部处罚")
                }
            }
            dynamic("type", optional = true) {
                suggestion<CommandSender> { _, _ ->
                    PunishType.entries.map { it.name }
                }
                execute<CommandSender> { sender, context, argument ->
                    submitAsync {
                        val (targetUuid, targetName) = resolveTargetOrNull(sender, context["target"]) ?: return@submitAsync
                        val typeStr = context["type"]
                        val type = runCatching { PunishType.valueOf(typeStr.uppercase()) }.getOrNull()

                        if (typeStr.isNotBlank() && type == null) {
                            sender.sendComponent("<#E08A98>未知处罚类型: $typeStr <#A9B4C3>(可用: ${PunishType.entries.joinToString(", ") { it.name }},留空则解除全部)")
                            return@submitAsync
                        }

                        PunishManager.deactivateAllForPlayer(targetUuid, type)
                        val typeName = type?.displayName ?: "未知"
                        sender.sendComponent("<#8FD4A6>已解除 <#EFDF8F>$targetName <#8FD4A6>的${typeName}处罚")
                    }
                }
            }
        }
    }
}
