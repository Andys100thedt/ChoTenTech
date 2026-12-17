package io.github.zzzyyylllty.chotentech.command

import io.github.zzzyyylllty.chotentech.player.sendComponent
import io.github.zzzyyylllty.chotentech.shader.PostEffectManager
import org.bukkit.command.CommandSender
import org.bukkit.entity.Player
import taboolib.common.platform.command.CommandBody
import taboolib.common.platform.command.CommandHeader
import taboolib.common.platform.command.PermissionDefault
import taboolib.common.platform.command.mainCommand
import taboolib.common.platform.command.player
import taboolib.common.platform.command.subCommand

@CommandHeader(
    name = "chotentechshader",
    aliases = ["cttshader", "shader"],
    permission = "chotentech.command.shader",
    permissionMessage = "",
    permissionDefault = PermissionDefault.OP,
    description = "Minecraft 26.3+ post effect manager",
    newParser = false,
)
object ShaderCommand {
    @CommandBody
    val main = mainCommand {
        execute<CommandSender> { sender, _, _ ->
            sender.sendComponent("<#A9B4C3>用法: /cttshader <add|remove|clear|list> <玩家> [效果]")
            sender.sendComponent("<#A9B4C3>支持效果: ${PostEffectManager.effects.joinToString(", ")}")
        }
    }

    @CommandBody
    val add = subCommand {
        player("player") {
            dynamic("effect") {
                suggestion<CommandSender> { _, _ -> PostEffectManager.effects.toList() }
                execute<CommandSender> { sender, context, _ ->
                    val target = context.player("player").castSafely<Player>()
                    if (target == null) {
                        sender.sendComponent("<#E08A98>目标不是在线玩家")
                        return@execute
                    }
                    if (!PostEffectManager.isSupported()) {
                        sender.sendComponent("<#E08A98>后处理管理器仅在 Minecraft 26.3+ 启用")
                        return@execute
                    }
                    val effect = context["effect"]
                    if (PostEffectManager.add(target, effect)) {
                        sender.sendComponent("<#A9B4C3>已为 ${target.name} 添加后处理: ${PostEffectManager.namespaced(effect)}")
                    } else sender.sendComponent("<#E08A98>效果无效、已启用，或当前服务端无法发送后处理包: $effect")
                }
            }
        }
    }

    @CommandBody
    val remove = subCommand {
        player("player") {
            dynamic("effect") {
                suggestion<CommandSender> { _, _ -> PostEffectManager.effects.toList() }
                execute<CommandSender> { sender, context, _ ->
                    val target = context.player("player").castSafely<Player>()
                    if (target == null) {
                        sender.sendComponent("<#E08A98>目标不是在线玩家")
                        return@execute
                    }
                    if (!PostEffectManager.isSupported()) {
                        sender.sendComponent("<#E08A98>后处理管理器仅在 Minecraft 26.3+ 启用")
                        return@execute
                    }
                    val effect = context["effect"]
                    if (PostEffectManager.remove(target, effect)) {
                        sender.sendComponent("<#A9B4C3>已为 ${target.name} 移除后处理: ${PostEffectManager.namespaced(effect)}")
                    } else sender.sendComponent("<#E08A98>效果无效、未启用，或当前服务端无法发送后处理包: $effect")
                }
            }
        }
    }

    @CommandBody
    val clear = subCommand {
        player("player") {
            execute<CommandSender> { sender, context, _ ->
                val target = context.player("player").castSafely<Player>()
                if (target == null) {
                    sender.sendComponent("<#E08A98>目标不是在线玩家")
                    return@execute
                }
                if (!PostEffectManager.isSupported()) {
                    sender.sendComponent("<#E08A98>后处理管理器仅在 Minecraft 26.3+ 启用")
                } else if (PostEffectManager.clear(target)) {
                    sender.sendComponent("<#A9B4C3>已清除 ${target.name} 的全部后处理")
                } else if (PostEffectManager.effects(target) != null) {
                    sender.sendComponent("<#A9B4C3>${target.name} 当前没有启用后处理")
                } else {
                    sender.sendComponent("<#E08A98>发送后处理包失败，请检查服务端日志")
                }
            }
        }
    }

    @CommandBody
    val list = subCommand {
        player("player") {
            execute<CommandSender> { sender, context, _ ->
                val target = context.player("player").castSafely<Player>()
                if (target == null) {
                    sender.sendComponent("<#E08A98>目标不是在线玩家")
                    return@execute
                }
                val current = PostEffectManager.effects(target)
                if (current == null) {
                    sender.sendComponent("<#E08A98>读取后处理列表失败；请确认服务端为 Minecraft 26.3+")
                } else if (current.isEmpty()) {
                    sender.sendComponent("<#A9B4C3>${target.name} 当前没有启用后处理")
                } else {
                    sender.sendComponent("<#A9B4C3>${target.name} 的后处理: ${current.joinToString(", ")}")
                }
            }
        }
    }
}
