package io.github.zzzyyylllty.chotentech.security

import io.github.zzzyyylllty.chotentech.player.sendComponent
import io.github.zzzyyylllty.chotentech.punish.PunishEntry
import io.github.zzzyyylllty.chotentech.punish.PunishManager
import io.github.zzzyyylllty.chotentech.punish.PunishType
import io.github.zzzyyylllty.chotentech.util.devLog
import net.kyori.adventure.text.Component
import org.bukkit.Bukkit
import org.bukkit.entity.Player
import org.bukkit.event.player.PlayerCommandPreprocessEvent
import org.bukkit.event.player.PlayerGameModeChangeEvent
import org.bukkit.event.player.PlayerJoinEvent
import java.util.UUID
import taboolib.common.platform.event.SubscribeEvent
import taboolib.common.platform.function.submit
import taboolib.common.platform.function.submitAsync

private val MULTI_SPACE = Regex("\\s+")

/** Configuration failures reject protected actions but are never player-authored violations. */
internal fun shouldIssueSecurityAuth(result: SecurityManager.CheckResult): Boolean =
    !result.configurationError && !result.isRelaxed && result.safemode

object SecurityListener {

    /** president 授予的 OP 具有豁免权，可绕过 OP 合法性检查。 */
    private fun isPresident(playerName: String): Boolean {
        if (SecurityManager.isPresidentOp(playerName)) return true
        return SecurityManager.getPlayerGroup(playerName)?.name?.equals("president", ignoreCase = true) == true
    }

    /** 归一化命令: 移除前导 /，合并连续空格为单个空格 */
    private fun normalizeCommand(raw: String): String {
        val noSlash = if (raw.startsWith("/")) raw.substring(1) else raw
        return noSlash.replace(MULTI_SPACE, " ").trim()
    }

    /** Called from player events on the server thread; async work receives only immutable identifiers. */
    private fun handleViolation(player: Player, result: SecurityManager.CheckResult) {
        val playerId = player.uniqueId
        val playerName = player.name
        val prefix = if (result.isRelaxed) "[宽松]" else "[严格]"
        devLog("SecurityListener: $prefix $playerName triggered check '${result.checkName}' (${result.matchContent})")

        if (result.configurationError) {
            player.sendComponent("<#E08A98>安全规则暂不可用，该操作已被拦截；请联系管理员。</#E08A98>")
            return
        }

        if (shouldIssueSecurityAuth(result)) {
            issueAuthAndKick(
                playerId,
                playerName,
                reason = "尝试对服务器进行危险操作，您需要身份验证才能解除。",
                kickMessage = "§c你已被要求身份验证！\n§e理由: 尝试对服务器进行危险操作\n§6请主动联系管理员解除验证"
            )
        } else {
            player.sendComponent("<#E08A98>该操作已被安全系统拦截。</#E08A98>")
            if (!result.isRelaxed) {
                player.sendComponent("<#A9B4C3>（检查组: ${result.checkName}）</#A9B4C3>")
            }
        }
    }

    /** Only immutable player data crosses into this async DB operation. */
    private fun issueAuthAndKick(playerId: UUID, playerName: String, reason: String, kickMessage: String) {
        submitAsync {
            try {
                PunishManager.issue(
                    PunishEntry(
                        targetUuid = playerId.toString(),
                        targetName = playerName,
                        operatorUuid = null,
                        operatorName = "SYSTEM",
                        type = PunishType.AUTH,
                        reason = reason,
                        durationMs = -1L,
                        issueTime = System.currentTimeMillis(),
                        expiryTime = -1L
                    )
                )
                submit {
                    Bukkit.getPlayer(playerId)?.takeIf { it.isOnline }?.kick(Component.text(kickMessage))
                }
            } catch (e: Exception) {
                devLog("SecurityListener: failed to issue AUTH punish for $playerName: ${e.message}")
            }
        }
    }

    @SubscribeEvent
    fun onPlayerCommand(event: PlayerCommandPreprocessEvent) {
        val player = event.player

        // 归一化空格防止绕过，如有变化更新事件消息
        val normalized = normalizeCommand(event.message)
        val normalizedWithSlash = "/$normalized"
        if (event.message != normalizedWithSlash) {
            event.message = normalizedWithSlash
        }

        val result = SecurityManager.checkCommand(player, normalized)
        if (result != null && result.matched) {
            event.isCancelled = true
            handleViolation(player, result)
            return
        }

        // OP 变更检测: /op、/deop 命令
        val firstPart = normalized.split(" ").first().lowercase()
        if (firstPart == "op" || firstPart == "deop") {
            if (isPresident(player.name)) {
                devLog("SecurityListener: ${player.name} (president) used /$firstPart, exempted from OP check")
                player.sendComponent("<#8FD4A6>您的 OP 已获 president 授权，该操作已放行。</#8FD4A6>")
                return
            }
            event.isCancelled = true
            if (player.isOp) player.isOp = false
            val group = SecurityManager.getPlayerGroup(player.name)
            if (group != null) {
                devLog("SecurityListener: ${player.name} (group: ${group.name}) tried to use /$firstPart, OP revoked")
                player.sendComponent("<#E08A98>该操作已被安全系统拦截。</#E08A98>")
            } else {
                handleViolation(
                    player,
                    SecurityManager.CheckResult(
                        matched = true,
                        checkName = "opcheck",
                        matchContent = "op",
                        isRelaxed = false,
                        safemode = true
                    )
                )
            }
        }
    }

    @SubscribeEvent
    fun onGameModeChange(event: PlayerGameModeChangeEvent) {
        val result = SecurityManager.checkGameMode(event.player, event.newGameMode)
        if (result != null && result.matched) {
            event.isCancelled = true
            handleViolation(event.player, result)
        }
    }

    /** 清除玩家缓存（权限变更时外部调用） */
    fun clearPlayerCache(player: Player) {
        SecurityManager.invalidatePlayerCache(player.name)
    }

    private var periodicOpTask: taboolib.common.platform.service.PlatformExecutor.PlatformTask? = null

    /** Periodic OP checks run on the server thread so Bukkit state is never read asynchronously. */
    fun startPeriodicOpCheck() {
        stopPeriodicOpCheck()
        periodicOpTask = submit(period = 200L) { checkUnauthorizedOps() }
    }

    fun stopPeriodicOpCheck() {
        periodicOpTask?.cancel()
        periodicOpTask = null
    }

    /** Must run on the server thread. */
    private fun checkUnauthorizedOps() {
        if (!SecurityManager.areRulesLoaded()) return

        for (player in Bukkit.getOnlinePlayers()) {
            val playerId = player.uniqueId
            val playerName = player.name
            if (!player.isOp) continue
            if (isPresident(playerName)) continue
            if (SecurityManager.getPlayerGroup(playerName) != null) continue

            player.isOp = false
            devLog("SecurityListener: $playerName had unauthorized OP (periodic check), OP revoked + AUTH issued")
            issueAuthAndKick(
                playerId,
                playerName,
                reason = "未授权OP权限已被撤销，您需要身份验证才能解除。",
                kickMessage = "§c你已被要求身份验证！\n§e理由: 未授权OP权限\n§6请主动联系管理员解除验证"
            )
        }
    }

    @SubscribeEvent
    fun onPlayerJoin(event: PlayerJoinEvent) {
        // Until the first valid ruleset is loaded, don't infer that an OP has no authorized group.
        if (!SecurityManager.areRulesLoaded()) return

        val player = event.player
        if (!player.isOp) return
        val playerName = player.name
        if (isPresident(playerName)) return
        if (SecurityManager.getPlayerGroup(playerName) == null) {
            val playerId = player.uniqueId
            player.isOp = false
            devLog("SecurityListener: $playerName joined with OP but no security group, OP revoked + AUTH issued")
            issueAuthAndKick(
                playerId,
                playerName,
                reason = "未授权OP权限已被撤销，您需要身份验证才能解除。",
                kickMessage = "§c你已被要求身份验证！\n§e理由: 未授权OP权限\n§6请主动联系管理员解除验证"
            )
        }
    }
}
