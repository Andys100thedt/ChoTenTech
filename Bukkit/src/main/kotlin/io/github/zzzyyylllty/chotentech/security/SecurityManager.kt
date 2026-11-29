package io.github.zzzyyylllty.chotentech.security

import io.github.zzzyyylllty.chotentech.ChoTenTech
import io.github.zzzyyylllty.chotentech.logger.warningS
import io.github.zzzyyylllty.chotentech.util.devLog
import org.bukkit.GameMode
import org.bukkit.entity.Player
import taboolib.common.platform.function.getDataFolder
import taboolib.library.configuration.ConfigurationSection
import taboolib.module.configuration.Configuration
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.regex.Pattern
import java.util.regex.PatternSyntaxException

/** Builds a new immutable snapshot before publishing it; a failed build leaves the old value intact. */
internal class AtomicSnapshot<T>(initial: T) {
    @Volatile private var value: T = initial
    @Volatile private var initialized = false

    fun snapshot(): T = value
    fun isInitialized(): Boolean = initialized

    @Synchronized
    fun rebuild(buildCandidate: () -> T): Exception? {
        return try {
            val candidate = buildCandidate()
            value = candidate
            initialized = true
            null
        } catch (e: Exception) {
            e
        }
    }
}
object SecurityManager {

    // ==================== 数据结构 ====================

    data class SecurityGroup(
        val name: String,
        val users: Map<String, List<String>>,
        val safemode: Boolean
    )

    data class CheckPattern(
        val pattern: Pattern,
        val relaxed: Boolean
    )

    data class PermissionLiteral(
        val raw: String,
        /** pre-lowercased 版本，避免每次 checkCommand 时重复调 lowercase() */
        val lowered: String,
        val relaxed: Boolean
    )

    data class SecurityCheck(
        val name: String,
        val commandPatterns: List<CheckPattern>,
        val permissionLiterals: List<PermissionLiteral>,
        val miscPatterns: List<CheckPattern>
    )

    data class CheckResult(
        val matched: Boolean,
        val checkName: String,
        val matchContent: String,
        val isRelaxed: Boolean,
        val safemode: Boolean,
        /** Indicates a fail-closed result caused by unavailable rules, not a player rule violation. */
        val configurationError: Boolean = false
    )

    // ==================== 状态 ====================

    private data class SecurityState(
        /** 按配置文件顺序的群组列表 */
        val groupsOrder: List<String>,
        val groups: Map<String, SecurityGroup>,
        val checks: Map<String, SecurityCheck>,
        /** groupName -> resolved checks (含继承解析后的展平结果) */
        val resolvedGroupChecks: Map<String, ResolvedGroup>,
        /** groupName -> 原始 check 名称列表 */
        val rawCheckNames: Map<String, List<String>>,
        /** president 授予 OP 的玩家名（小写），来自 president-ops.yml */
        val presidentOps: Set<String>
    ) {
        companion object {
            fun empty() = SecurityState(emptyList(), emptyMap(), emptyMap(), emptyMap(), emptyMap(), emptySet())
        }
    }

    private data class CachedPlayerGroup(
        val state: SecurityState,
        val groupName: String?
    )

    /** 单个 volatile 引用保证读者始终看到完整的新配置或完整的旧配置。 */
    private val activeState = AtomicSnapshot(SecurityState.empty())

    /** playerName -> groupName 缓存；缓存与对应状态快照绑定，避免 reload 竞态复用旧结果。 */
    private val playerGroupCache = ConcurrentHashMap<String, CachedPlayerGroup>()

    data class ResolvedGroup(
        val safemode: Boolean,
        /** (check, isRelaxed) 列表, isRelaxed 标记该条 check 是否整体宽松 */
        val items: List<ResolvedCheckItem>
    )
    data class ResolvedCheckItem(
        val check: SecurityCheck,
        /** 针对 inheritance 场景: 继承来的 check 是否被视为宽松 */
        val relaxed: Boolean
    ) {
        /** 该 check 内是否有任何非宽松的 command 模式 */
        fun hasStrictCommand(): Boolean = !relaxed && check.commandPatterns.any { !it.relaxed }
        fun hasStrictMisc(): Boolean = !relaxed && check.miscPatterns.any { !it.relaxed }
    }

    // ==================== 加载 ====================

    fun reload() {
        val failure = activeState.rebuild(::buildState)
        if (failure != null) {
            warningS("SecurityManager: failed to reload security rules; keeping the previous valid rules: ${failure.message}")
            return
        }

        // 一次引用替换即可原子发布完整、已验证的规则集合。
        playerGroupCache.clear()
        val state = activeState.snapshot()
        devLog("SecurityManager: loaded ${state.groups.size} groups, ${state.checks.size} checks, ${state.presidentOps.size} president ops")
    }

    /** True only after a complete valid configuration has been published at least once. */
    fun areRulesLoaded(): Boolean = activeState.isInitialized()
    /** 完整构建、解析并验证候选配置；此方法不修改当前运行状态。 */
    private fun buildState(): SecurityState {
        val config = loadConfiguration("security.yml")
        val checksSection = config.getConfigurationSection("checks")
            ?: throw IllegalArgumentException("security.yml is missing 'checks' section")
        val groupsSection = config.getConfigurationSection("groups")
            ?: throw IllegalArgumentException("security.yml is missing 'groups' section")

        val newChecks = LinkedHashMap<String, SecurityCheck>()
        val newGroupsOrder = mutableListOf<String>()
        val newGroups = LinkedHashMap<String, SecurityGroup>()
        val newRawCheckNames = LinkedHashMap<String, List<String>>()
        val newResolvedGroupChecks = LinkedHashMap<String, ResolvedGroup>()

        loadChecks(checksSection, newChecks)
        loadGroups(groupsSection, newGroupsOrder, newGroups, newRawCheckNames)

        for (groupName in newGroupsOrder) {
            resolveGroup(
                groupName = groupName,
                visiting = mutableSetOf(),
                groups = newGroups,
                checks = newChecks,
                rawCheckNames = newRawCheckNames,
                resolvedGroupChecks = newResolvedGroupChecks
            )
        }

        val newPresidentOps = loadPresidentOps()
        return SecurityState(
            groupsOrder = newGroupsOrder.toList(),
            groups = newGroups.toMap(),
            checks = newChecks.toMap(),
            resolvedGroupChecks = newResolvedGroupChecks.toMap(),
            rawCheckNames = newRawCheckNames.toMap(),
            presidentOps = newPresidentOps
        )
    }

    private fun loadConfiguration(fileName: String): Configuration {
        val file = File(getDataFolder(), fileName)
        if (!file.exists()) {
            val resource = ChoTenTech::class.java.classLoader.getResource(fileName)
                ?: throw IllegalStateException("default $fileName resource is missing")
            file.parentFile?.mkdirs()
            resource.openStream().use { input -> file.outputStream().use { output -> input.copyTo(output) } }
            devLog("SecurityManager: released default $fileName")
        }
        return Configuration.loadFromFile(file)
    }

    /** 加载 president OP 白名单；失败时抛出异常，使整个重载保留上一份完整状态。 */
    private fun loadPresidentOps(): Set<String> {
        val config = loadConfiguration("president-ops.yml")
        return config.getStringList("ops")
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }
            .toSet()
    }
    private fun loadChecks(section: ConfigurationSection, targetChecks: MutableMap<String, SecurityCheck>) {
        for (checkName in section.getKeys(false)) {
            val checkSection = section.getConfigurationSection(checkName)
            if (checkSection == null) {
                // 兼容忽略未被任何群组引用的旧格式；若群组引用了它，解析阶段会拒绝整份候选配置。
                warningS("SecurityManager: ignoring non-section check '$checkName'")
                continue
            }

            val commandPatterns = mutableListOf<CheckPattern>()
            val permissionLiterals = mutableListOf<PermissionLiteral>()
            val miscPatterns = mutableListOf<CheckPattern>()

            // commands 段
            for (raw in checkSection.getStringList("commands")) {
                val (patternStr, relaxed) = parseRelaxed(raw)
                val pattern = try {
                    compileCommandPattern(patternStr)
                } catch (e: PatternSyntaxException) {
                    throw IllegalArgumentException("check '$checkName' has invalid command pattern '$patternStr'", e)
                }
                commandPatterns.add(CheckPattern(pattern, relaxed))
            }

            // permissions 段 — 使用字面量包含匹配而非正则
            for (raw in checkSection.getStringList("permissions")) {
                val (literal, relaxed) = parseRelaxed(raw)
                require(literal.isNotBlank()) { "check '$checkName' has an empty permission literal" }
                permissionLiterals.add(PermissionLiteral(literal, literal.lowercase(), relaxed))
            }

            // misc 段
            for (raw in checkSection.getStringList("misc")) {
                val (patternStr, relaxed) = parseRelaxed(raw)
                miscPatterns.add(
                    CheckPattern(
                        Pattern.compile(Pattern.quote(patternStr), Pattern.CASE_INSENSITIVE),
                        relaxed
                    )
                )
            }

            targetChecks[checkName] = SecurityCheck(
                name = checkName,
                commandPatterns = commandPatterns,
                permissionLiterals = permissionLiterals,
                miscPatterns = miscPatterns
            )
        }
    }
    /**
     * 编译命令模式:
     * - 移除前导 `/`（因为命令已归一化去除了前导 /）
     * - 强制锚定到开头，防止部分匹配绕过（如 `op .+` 误匹配 `stop test`）
     */
    private fun compileCommandPattern(raw: String): Pattern {
        val stripped = if (raw.startsWith('/')) raw.substring(1) else raw
        return Pattern.compile("^$stripped.*", Pattern.CASE_INSENSITIVE)
    }

    /**
     * 解析 `_` 前缀: `_xxx` → (xxx, true), `xxx` → (xxx, false)
     */
    private fun parseRelaxed(input: String): Pair<String, Boolean> {
        return if (input.startsWith('_') && input.length > 1) {
            input.substring(1) to true
        } else {
            input to false
        }
    }

    private fun loadGroups(
        section: ConfigurationSection,
        groupsOrder: MutableList<String>,
        groups: MutableMap<String, SecurityGroup>,
        rawCheckNames: MutableMap<String, List<String>>
    ) {
        for (groupName in section.getKeys(false)) {
            val groupSection = section.getConfigurationSection(groupName)
                ?: throw IllegalArgumentException("group '$groupName' must be a section")

            val safemode = if (groupSection.contains("safemode")) {
                groupSection.getBoolean("safemode")
            } else {
                true // 默认 true
            }

            val users = LinkedHashMap<String, List<String>>()
            val usersSection = groupSection.getConfigurationSection("users")
            if (usersSection != null) {
                for (playerName in usersSection.getKeys(false)) {
                    val playerSection = usersSection.getConfigurationSection(playerName)
                    val accounts = if (playerSection != null && playerSection.contains("accounts")) {
                        playerSection.getStringList("accounts")
                    } else {
                        emptyList()
                    }
                    users[playerName] = accounts
                }
            }

            val rawChecks = groupSection.getStringList("checks")
            groupsOrder.add(groupName)
            groups[groupName] = SecurityGroup(groupName, users, safemode)
            rawCheckNames[groupName] = rawChecks
        }
    }
    /** 递归解析群组检查及继承；任何未知引用或循环都会使候选配置整体无效。 */
    private fun resolveGroup(
        groupName: String,
        visiting: MutableSet<String>,
        groups: Map<String, SecurityGroup>,
        checks: Map<String, SecurityCheck>,
        rawCheckNames: Map<String, List<String>>,
        resolvedGroupChecks: MutableMap<String, ResolvedGroup>
    ): ResolvedGroup {
        resolvedGroupChecks[groupName]?.let { return it }
        val group = groups[groupName]
            ?: throw IllegalArgumentException("unknown inherited group '$groupName'")
        require(visiting.add(groupName)) { "circular group inheritance detected involving '$groupName'" }

        try {
            val items = mutableListOf<ResolvedCheckItem>()
            for (raw in rawCheckNames[groupName].orEmpty()) {
                if (raw.startsWith('_') && raw.length > 1) {
                    val inherited = resolveGroup(
                        groupName = raw.substring(1),
                        visiting = visiting,
                        groups = groups,
                        checks = checks,
                        rawCheckNames = rawCheckNames,
                        resolvedGroupChecks = resolvedGroupChecks
                    )
                    items.addAll(inherited.items.map { it.copy(relaxed = true) })
                    continue
                }

                val direct = checks[raw]
                if (direct != null) {
                    items.add(ResolvedCheckItem(direct, relaxed = false))
                    continue
                }

                val regex = try {
                    Pattern.compile(raw, Pattern.CASE_INSENSITIVE)
                } catch (e: PatternSyntaxException) {
                    throw IllegalArgumentException("group '$groupName' has invalid check reference '$raw'", e)
                }
                val matches = checks.values.filter { regex.matcher(it.name).matches() }
                require(matches.isNotEmpty()) { "group '$groupName' references unknown check '$raw'" }
                items.addAll(matches.map { ResolvedCheckItem(it, relaxed = false) })
            }

            return ResolvedGroup(safemode = group.safemode, items = items).also {
                resolvedGroupChecks[groupName] = it
            }
        } finally {
            visiting.remove(groupName)
        }
    }

    // ==================== 查询 ====================

    /**
     * 获取玩家显式所属的第一个群组（从上到下）；默认组由规则查询单独回退，避免影响 OP 身份判断。
     */
    fun getPlayerGroup(player: Player): SecurityGroup? = getPlayerGroup(player.name, activeState.snapshot())

    /** Name-based lookup keeps callers from needing to retain a Bukkit Player in background work. */
    fun getPlayerGroup(playerName: String): SecurityGroup? = getPlayerGroup(playerName, activeState.snapshot())

    private fun getPlayerGroup(playerName: String, state: SecurityState): SecurityGroup? {
        playerGroupCache[playerName]?.takeIf { it.state === state }?.let { cached ->
            return cached.groupName?.let(state.groups::get)
        }

        for (groupName in state.groupsOrder) {
            val group = state.groups[groupName] ?: continue
            if (group.users.isEmpty()) continue

            for ((entryName, accounts) in group.users) {
                if (playerName.equals(entryName, ignoreCase = true) || accounts.any { playerName.equals(it, ignoreCase = true) }) {
                    playerGroupCache[playerName] = CachedPlayerGroup(state, groupName)
                    return group
                }
            }
        }

        playerGroupCache[playerName] = CachedPlayerGroup(state, null)
        return null
    }

    private fun getResolvedGroup(player: Player, state: SecurityState): ResolvedGroup? {
        val explicitGroup = getPlayerGroup(player.name, state)
        val group = explicitGroup ?: state.groups.values.firstOrNull { it.name.equals("default", ignoreCase = true) }
        return group?.let { state.resolvedGroupChecks[it.name] }
    }

    /** 判断玩家是否在 president OP 白名单中（president-ops.yml 的 ops 列表）。 */
    fun isPresidentOp(playerName: String): Boolean = activeState.snapshot().presidentOps.contains(playerName.lowercase())

    fun getResolvedGroup(player: Player): ResolvedGroup? = getResolvedGroup(player, activeState.snapshot())
    /**
     * 检查命令是否违反安全策略
     * @param player 执行者
     * @param command 已归一化的命令（无前导 /，空格已合并）
     * @return 匹配结果，null 表示未触发任何检查
     */
    fun checkCommand(player: Player, command: String): CheckResult? =
        checkCommandAgainst(command, getResolvedGroup(player, activeState.snapshot()))

    /** 规则解析缺失时 fail-closed；独立函数便于无 Bukkit 环境回归测试。 */
    internal fun checkCommandAgainst(command: String, resolved: ResolvedGroup?): CheckResult? {
        if (resolved == null) {
            return CheckResult(
                matched = true,
                checkName = "configuration-error",
                matchContent = "security rules unavailable",
                isRelaxed = false,
                safemode = true,
                configurationError = true
            )
        }

        // 小写化一次供后续所有权限字面量匹配复用
        val lowered = command.lowercase()

        for (item in resolved.items) {
            val check = item.check

            // Regex constructs such as lookaheads and alternatives make literal prefilters unsound.
            for (cp in check.commandPatterns) {
                if (cp.pattern.matcher(command).matches()) {
                    return CheckResult(
                        matched = true,
                        checkName = check.name,
                        matchContent = "command:$command",
                        isRelaxed = item.relaxed || cp.relaxed,
                        safemode = resolved.safemode
                    )
                }
            }

            // 检查 permission 字面量（命令中是否包含该权限字串，如 `*`, `luckperms.autoop`）
            for (pl in check.permissionLiterals) {
                if (lowered.contains(pl.lowered)) {
                    return CheckResult(
                        matched = true,
                        checkName = check.name,
                        matchContent = "permission:${pl.raw}",
                        isRelaxed = item.relaxed || pl.relaxed,
                        safemode = resolved.safemode
                    )
                }
            }
        }

        return null
    }

    /**
     * 检查游戏模式变更
     */
    fun checkGameMode(player: Player, newGameMode: GameMode): CheckResult? {
        val resolved = getResolvedGroup(player, activeState.snapshot())
            ?: return CheckResult(
                true,
                "configuration-error",
                "security rules unavailable",
                false,
                true,
                configurationError = true
            )
        val gameModeName = newGameMode.name.lowercase()

        for (item in resolved.items) {
            val check = item.check
            for (mp in check.miscPatterns) {
                if (mp.pattern.matcher(gameModeName).matches()) {
                    return CheckResult(
                        matched = true,
                        checkName = check.name,
                        matchContent = "gamemode:$gameModeName",
                        isRelaxed = item.relaxed || mp.relaxed,
                        safemode = resolved.safemode
                    )
                }
            }
        }

        return null
    }

    // ==================== 缓存管理 ====================

    fun invalidatePlayerCache(playerName: String) {
        playerGroupCache.remove(playerName)
    }

    fun invalidateAllCache() {
        playerGroupCache.clear()
    }
}
