package io.github.zzzyyylllty.chotentech.punish

import io.github.zzzyyylllty.chotentech.player.sendComponent
import org.bukkit.Bukkit
import org.bukkit.command.CommandSender
import org.bukkit.entity.Player
import taboolib.common.platform.command.CommandBody
import taboolib.common.platform.command.CommandHeader
import taboolib.common.platform.command.PermissionDefault
import taboolib.common.platform.command.mainCommand
import taboolib.common.platform.function.submit
import java.util.UUID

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
            suggestion<CommandSender>(true) { _, _ -> Bukkit.getOnlinePlayers().map { it.name } }
            execute<CommandSender> { sender, context, _ ->
                submit {
                    unpunish(sender, context["target"], null)
                }
            }
            dynamic("type") {
                suggestion<CommandSender>(true) { _, _ -> PunishType.entries.map { it.name } }
                execute<CommandSender> { sender, context, argument ->
                    submit {
                        unpunish(sender, context["target"], context["type"] ?: argument)
                    }
                }
            }
        }
    }

    private fun unpunish(sender: CommandSender, targetInput: String?, typeInput: String?) {
        val (targetUuid, targetName) = resolveTargetOrNull(sender, targetInput) ?: return
        val typeName = typeInput?.trim().orEmpty()
        val type = if (typeName.isEmpty()) null else runCatching {
            PunishType.valueOf(typeName.uppercase())
        }.getOrNull()

        if (typeName.isNotEmpty() && type == null) {
            sender.sendComponent(
                "<#E08A98>未知处罚类型: $typeName <#A9B4C3>(可用: ${PunishType.entries.joinToString(", ") { it.name }}, 留空则解除全部)"
            )
            return
        }

        PunishManager.deactivateAllForPlayer(targetUuid, type)
        val typeLabel = type?.displayName ?: "全部"
        sender.sendComponent("<#8FD4A6>已解除 <#EFDF8F>$targetName <#8FD4A6>的${typeLabel}处罚")
        if (type == null) {
            val targetPlayer = runCatching { Bukkit.getPlayer(UUID.fromString(targetUuid)) }.getOrNull()
            targetPlayer?.sendComponent("<#8FD4A6>管理员已解除你的全部处罚")
        }
    }
}
