package io.github.zzzyyylllty.chotentech.feature.gun

import io.github.zzzyyylllty.chotentech.command.createModernHelper
import io.github.zzzyyylllty.chotentech.data.HandStamina
import io.github.zzzyyylllty.chotentech.data.getData
import io.github.zzzyyylllty.chotentech.feature.gun.item.AddonItems
import io.github.zzzyyylllty.chotentech.feature.gun.item.GunItemProcessors
import io.github.zzzyyylllty.chotentech.player.sendComponent
import io.github.zzzyyylllty.sertraline.Sertraline
import org.bukkit.command.CommandSender
import org.bukkit.entity.Player
import taboolib.common.platform.command.CommandBody
import taboolib.common.platform.command.CommandHeader
import taboolib.common.platform.command.PermissionDefault
import taboolib.common.platform.command.mainCommand
import taboolib.common.platform.command.subCommand
import taboolib.module.nms.getItemTag
import java.util.Locale

/**
 * 枪械系统 P0 调试命令。
 *
 * 注册方式与本项目其它指令一致：本对象带 [CommandHeader]，由 TabooLib 在
 * `LifeCycle.ENABLE` 阶段自动扫描注册（也可以直接用 `/cttgun ...`）；
 * 同时 `MainCommand` 里用 `@CommandBody val gun = GunDebugCommand` 把它挂到
 * `/ctt gun ...` 下（与 `val debug = ChoTenDebugCommand`、`val attribute = ...` 同一种写法）。
 *
 * 权限节点：`chotentech.command.gun`（OP 默认可用）。
 *
 * | 子命令 | 作用 |
 * |---|---|
 * | `/ctt gun info [id]` | 注册表概览 / 单个 ID 的解析结果 |
 * | `/ctt gun give <id> [n] [level]` | 用 Sertraline 构建物品 |
 * | `/ctt gun fill <ammo> [n]` | 往手持枪械的 `magAmmo` 压弹（调试） |
 * | `/ctt gun fillgun <mag> <ammo> [n]` | 给手持枪械设置弹匣和子弹，默认装满 |
 * | `/ctt gun fillmag <ammo> [n]` | 给手持弹匣设置子弹，默认装满 |
 * | `/ctt gun state` | 打印手持枪械的 NBT + 运行时状态 |
 * | `/ctt gun instantreload` | 跳过读条瞬间完成一次标准换弹（旧名 `reload` 保留为弃用别名） |
 * | `/ctt gun menu` | 打开手持物对应的菜单 |
 * | `/ctt gun migrate-crossbow [--apply]` | **P2 新增**：旧弩弹匣 `cmag` → `sertraline_data.mag` 迁移（实现见 [GunMigration]） |
 * | `/ctt gun armor` / `repairarmor` | 查看 / 维修护甲（实现见 [ArmorRepair]） |
 */
@CommandHeader(
    name = "chotentech-gun",
    aliases = ["cttgun"],
    permission = "chotentech.command.gun",
    description = "枪械系统调试指令",
    permissionMessage = "",
    permissionDefault = PermissionDefault.OP,
    newParser = false,
)
object GunDebugCommand {

    private const val PERMISSION = "chotentech.command.gun"

    @CommandBody
    val main = mainCommand { createModernHelper() }

    @CommandBody(permission = PERMISSION)
    val viewmodel = subCommand {
        execute<Player> { player, _, _ ->
            player.sendComponent(
                if (GunDisplayView.toggle(player)) "已启用 AR-556 和医疗包的展示实体渲染。"
                else "已切回 AR-556 和医疗包的原版手持渲染。"
            )
        }
    }

    // ==================== /ctt gun info ====================

    /**
     * `/ctt gun info`          → 注册表总量与各段数量
     * `/ctt gun info <id>`     → 输出该 Sertraline ID 解析后的属性表
     */
    @CommandBody(permission = PERMISSION)
    val info = subCommand {
        execute<CommandSender> { sender, _, _ ->
            sender.sendComponent(summary())
        }
        dynamic("sertraline_id") {
            execute<CommandSender> { sender, context, _ ->
                sender.sendComponent(describe(context["sertraline_id"]))
            }
            suggestion<CommandSender> { _, _ -> GunRegistry.allIds() }
        }
    }

    // ==================== /ctt gun give ====================

    /**
     * `/ctt gun processors` → 打印段落处理器的实际注册状态（排障用）。
     *
     * 「物品没有名称/描述/模型」几乎总是这一段出了问题，所以把它做成可直接查看的一行：
     * - 外部登记表里有没有全部枪械物品段落；
     * - Sertraline 的 live 处理器表里有没有同名条目（决定 `processItem` 会不会真的调用）；
     * - 现场 build 一次示例枪，报告名称/描述/模型到底有没有落上去。
     */
    @CommandBody(permission = PERMISSION)
    val processors = subCommand {
        execute<CommandSender> { sender, _, _ ->
            sender.sendComponent(processorReport())
        }
    }

    private fun processorReport(): String = buildString {
        appendLine("<#8FD4A6>== 物品段落处理器 ==")
        val plugin = try {
            org.bukkit.Bukkit.getPluginManager().getPlugin("Sertraline")
        } catch (_: Throwable) {
            null
        }
        appendLine(
            "<#A9B4C3>Sertraline <#F2F5FA>${plugin?.description?.version ?: "未安装"}" +
                " <#6E7A8C>|</#6E7A8C> <#A9B4C3>API 版本 <#F2F5FA>${runCatching { Sertraline.api().version.toString() }.getOrElse { "不可用" }}"
        )
        val external = try {
            Sertraline.api().registeredItemProcessors()
        } catch (e: Throwable) {
            appendLine("<#E08A98>读取外部登记表失败: ${e::class.simpleName}: ${e.message}")
            emptyList()
        }
        val live = try {
            Sertraline.api().itemManager().listProcessors()
        } catch (_: Throwable) {
            emptyList()
        }
        appendLine("<#A9B4C3>外部登记 <#F2F5FA>$external")
        appendLine("<#A9B4C3>live 处理器 <#F2F5FA>$live")
        val menuKind = if (GunDialog.supported()) "<#8FD4A6>对话框（Dialog）" else "<#EFDF8F>箱子界面（老服务端回退）"
        appendLine("<#A9B4C3>枪械菜单 <#F2F5FA>$menuKind")
        val missing = GunItemProcessors.segmentNames().filter { it !in live }
        if (missing.isEmpty()) {
            appendLine("<#8FD4A6>✓ 所有枪械物品段落均已注册")
        } else {
            appendLine("<#E08A98>✗ 未挂上 live 表的段落（名称/描述/模型不会生效）: $missing")
        }
        append("<#A9B4C3>现场构建探测: ")
        append(GunItemProcessors.probe("ofn_pistol"))
    }

    /**
     * `/ctt gun give <sertraline_id> [amount] [level]` → 配件省略等级时按权重随机。
     */
    @CommandBody(permission = PERMISSION)
    val give = subCommand {
        dynamic("sertraline_id") {
            execute<CommandSender> { sender, context, _ ->
                giveItem(sender, context["sertraline_id"], 1)
            }
            dynamic("amount") {
                execute<CommandSender> { sender, context, _ ->
                    giveItem(sender, context["sertraline_id"], context["amount"].toIntOrNull() ?: -1)
                }
                suggestion<CommandSender> { _, _ -> listOf("1", "8", "16", "32", "64") }
                dynamic("level") {
                    execute<CommandSender> { sender, context, _ ->
                        giveItem(
                            sender, context["sertraline_id"], context["amount"].toIntOrNull() ?: -1,
                            context["level"].toIntOrNull() ?: -1,
                        )
                    }
                    suggestion<CommandSender> { _, context ->
                        if (GunRegistry.addon(context["sertraline_id"]) == null) emptyList()
                        else ADDON_LEVELS.map(Int::toString)
                    }
                }
            }
            suggestion<CommandSender> { _, _ -> GunRegistry.allIds() }
        }
    }

    // ==================== /ctt gun fill ====================

    /**
     * `/ctt gun fill <ammo_id> [count]` → 把 count 发子弹写进手持枪械的 `magAmmo`
     * （默认 8 发）。P2 换弹系统完成前的唯一手测手段。
     */
    @CommandBody(permission = PERMISSION)
    val fill = subCommand {
        dynamic("ammo_id") {
            execute<CommandSender> { sender, context, _ ->
                fillMagazine(sender, context["ammo_id"], 8)
            }
            dynamic("count") {
                execute<CommandSender> { sender, context, _ ->
                    fillMagazine(sender, context["ammo_id"], context["count"].toIntOrNull() ?: -1)
                }
                suggestion<CommandSender> { _, _ -> listOf("1", "8", "16", "30") }
            }
            suggestion<CommandSender> { _, _ -> GunRegistry.allIds() }
        }
    }

    /** 指定弹匣和弹种，直接装填手持枪械；省略发数时装满。 */
    @CommandBody(permission = PERMISSION, aliases = ["fill-gun"])
    val fillgun = subCommand {
        dynamic("mag_id") {
            suggestion<CommandSender> { _, _ -> GunRegistry.allIds().filter { GunRegistry.mag(it) != null } }
            dynamic("ammo_id") {
                suggestion<CommandSender> { _, _ -> GunRegistry.allIds().filter { GunRegistry.ammo(it) != null } }
                execute<CommandSender> { sender, context, _ ->
                    GunQuickLoad.load(sender, context["mag_id"], context["ammo_id"], null)
                }
                dynamic("count") {
                    suggestion<CommandSender> { _, _ -> listOf("1", "8", "16", "30") }
                    execute<CommandSender> { sender, context, _ ->
                        GunQuickLoad.load(sender, context["mag_id"], context["ammo_id"], context["count"].toIntOrNull() ?: -1)
                    }
                }
            }
        }
    }

    /** 指定弹种，直接装填手持弹匣；省略发数时装满。 */
    @CommandBody(permission = PERMISSION, aliases = ["fill-mag"])
    val fillmag = subCommand {
        dynamic("ammo_id") {
            suggestion<CommandSender> { _, _ -> GunRegistry.allIds().filter { GunRegistry.ammo(it) != null } }
            execute<CommandSender> { sender, context, _ ->
                GunQuickLoad.load(sender, null, context["ammo_id"], null)
            }
            dynamic("count") {
                suggestion<CommandSender> { _, _ -> listOf("1", "8", "16", "30") }
                execute<CommandSender> { sender, context, _ ->
                    GunQuickLoad.load(sender, null, context["ammo_id"], context["count"].toIntOrNull() ?: -1)
                }
            }
        }
    }

    // ==================== /ctt gun state ====================

    /**
     * `/ctt gun state` → 打印手持枪械的原始 NBT、解析后的 [GunState] 与 [PlayerGunState]。
     */
    @CommandBody(permission = PERMISSION)
    val state = subCommand {
        execute<CommandSender> { sender, _, _ ->
            dumpState(sender)
        }
    }

    // ==================== /ctt gun instantreload ====================

    /**
     * `/ctt gun instantreload` → 对手持枪械**瞬间完成一次**标准换弹。
     *
     * 这里的「跳过读条」是**调试专用**：正常玩法里 Q 换弹要走 `usage.reload` 的读条，
     * 手测「枪械 ↔ 弹匣」之间那套 NBT 往返时没必要每次都等两秒。
     *
     * 旧名 `reload` 容易被误认为「重载配置」，已改名；`reload` 仍保留为弃用别名（见 [reload]）。
     */
    @CommandBody(permission = PERMISSION, aliases = ["instant-reload"])
    val instantreload = subCommand {
        execute<CommandSender> { sender, _, _ ->
            instantReload(sender)
        }
    }

    /** **已弃用**：`/ctt gun reload` 是 [instantreload] 的旧名，执行同样的瞬间换弹并提示改用新名。 */
    @CommandBody(permission = PERMISSION)
    val reload = subCommand {
        execute<CommandSender> { sender, _, _ ->
            sender.sendComponent(
                "<#DFBD7C>/cttgun reload 已弃用（它是瞬间换弹，不是重载配置），请改用 " +
                    "<#EFDF8F>/cttgun instantreload<#DFBD7C>；重载配置请用 <#EFDF8F>/ctt reload"
            )
            instantReload(sender)
        }
    }

    // ==================== /ctt gun menu ====================

    /**
     * `/ctt gun menu` → 打开当前手持物对应的菜单（枪 → 武器操作，弹匣 → 弹匣操作）。
     *
     * 等价于按 F，但不用真的去按（写文档截图、排查 GUI 时很方便）。
     */
    @CommandBody(permission = PERMISSION)
    val menu = subCommand {
        execute<CommandSender> { sender, _, _ ->
            openMenu(sender)
        }
    }

    // ==================== /ctt gun migrate-crossbow ====================

    /**
     * `/ctt gun migrate-crossbow [--apply]` —— 旧弩弹匣 → 新 `sertraline_data.mag` 的迁移。
     *
     * 命令名：Kotlin 属性名不能带 `-`，所以属性叫 [migrate]，
     * 由 `@CommandBody(aliases = ["migrate-crossbow", "migratecrossbow"])` 提供 kebab-case 写法。
     * 参数 `--apply` 也接受裸写 `apply`（防止个别客户端 / 输入法把 `--` 吃掉）。
     *
     * 默认 **dry-run**：只统计、只打印，**不碰任何物品**；
     * 加 `--apply` 才写回 NBT 并 `updateInventory()`。
     */
    @CommandBody(permission = PERMISSION, aliases = ["migrate-crossbow", "migratecrossbow"])
    val migrate = subCommand {
        execute<CommandSender> { sender, _, _ ->
            GunMigration.migrateLegacyMagazines(sender, apply = false)
        }
        dynamic("flag") {
            execute<CommandSender> { sender, context, _ ->
                GunMigration.migrateLegacyMagazines(sender, apply = GunMigration.isApplyFlag(context["flag"]))
            }
            suggestion<CommandSender> { _, _ -> listOf("--apply") }
        }
    }

    // ==================== /ctt gun armor / repairarmor ====================

    @CommandBody(permission = PERMISSION)
    val armor = subCommand {
        execute<CommandSender> { sender, _, _ -> ArmorRepair.show(sender) }
    }

    @CommandBody(permission = PERMISSION)
    val repairarmor = subCommand {
        execute<CommandSender> { sender, _, _ -> ArmorRepair.repair(sender) }
    }

    // ==================== 输出 ====================

    /** 注册表概览：总条目 + 各段数量。 */
    private fun summary(): String {
        if (GunRegistry.size() == 0) {
            return buildString {
                appendLine("<#84D1CB>■ <#EFDF8F>枪械注册表 <#A9B4C3>| <#E08A98>空")
                append("<#A9B4C3>还没有任何 gun / mag / ammo / addon / armor 段被加载：")
                append("确认 Sertraline 已加载物品，然后执行 <#EFDF8F>/ctt reload<#A9B4C3> 重建注册表。")
            }
        }
        return buildString {
            appendLine("<#84D1CB>■ <#EFDF8F>枪械注册表 <#A9B4C3>| 总条目 <#F2F5FA>${GunRegistry.size()}")
            appendLine("  <#A9B4C3>gun   <#F2F5FA>${GunRegistry.gunCount()}")
            appendLine("  <#A9B4C3>mag   <#F2F5FA>${GunRegistry.magCount()}")
            appendLine("  <#A9B4C3>ammo  <#F2F5FA>${GunRegistry.ammoCount()}")
            appendLine("  <#A9B4C3>addon <#F2F5FA>${GunRegistry.addonCount()}")
            append("  <#A9B4C3>armor <#F2F5FA>${GunRegistry.armorCount()}")
        }
    }

    /**
     * 输出某个 Sertraline ID 的解析结果。同一个 ID 可能同时命中多段（理论上），
     * 所以这里逐段追加而不是「命中即返回」。
     */
    private fun describe(id: String): String {
        val lines = mutableListOf<String>()
        GunRegistry.gun(id)?.let { lines += gunLines(it) }
        GunRegistry.mag(id)?.let { lines += magLines(it) }
        GunRegistry.ammo(id)?.let { lines += ammoLines(it) }
        GunRegistry.addon(id)?.let { lines += addonLines(it) }
        GunRegistry.armor(id)?.let { lines += armorLines(it) }

        if (lines.isEmpty()) {
            return "<#E08A98>未找到 <#EFDF8F>$id <#E08A98>的 gun / mag / ammo / addon / armor 配置" +
                "<#A9B4C3>（若刚改过物品配置，请重载 <#EFDF8F>Sertraline<#A9B4C3>，注册表会自动更新）"
        }
        return lines.joinToString("\n")
    }

    private fun gunLines(gun: GunData): String {
        val a = gun.attributes
        val u = gun.usage
        val ticksPerShot = if (a.fireRate > 0.0) 1200.0 / a.fireRate else -1.0
        return buildString {
            appendLine("<#84D1CB>■ <#EFDF8F>GUN <#A9B4C3>| <#F2F5FA>${gun.id}")
            appendLine(
                "  <#A9B4C3>口径 <#EFDF8F>${gun.caliber}" +
                    " <#6E7A8C>|</#6E7A8C> <#A9B4C3>类别 <#EFDF8F>${gun.category}" +
                    " <#6E7A8C>|</#6E7A8C> <#A9B4C3>枪型 <#EFDF8F>${gun.gunType}" +
                    " <#6E7A8C>|</#6E7A8C> <#A9B4C3>全自动 <#EFDF8F>${gun.auto}"
            )
            appendLine(
                "  <#A9B4C3>射速 <#EFDF8F>${num(a.fireRate)} RPM" +
                    " <#6E7A8C>(≈${if (ticksPerShot < 0.0) "N/A" else num(ticksPerShot)} tick/发)</#6E7A8C>" +
                    " <#6E7A8C>|</#6E7A8C> <#A9B4C3>弹速 <#EFDF8F>${num(a.bulletSpeed)}"
            )
            appendLine(
                "  <#A9B4C3>精度 <#EFDF8F>${num(a.accuracy)}" +
                    " <#6E7A8C>|</#6E7A8C> <#A9B4C3>射程 <#EFDF8F>${num(a.range)}" +
                    " <#6E7A8C>|</#6E7A8C> <#A9B4C3>枪管 <#EFDF8F>${num(a.barrelLength)}" +
                    " <#6E7A8C>|</#6E7A8C> <#A9B4C3>机械效率 <#EFDF8F>${num(a.machineEfficiency)}"
            )
            appendLine(
                "  <#A9B4C3>垂直后坐 <#EFDF8F>${num(a.recoilV)}" +
                    " <#6E7A8C>|</#6E7A8C> <#A9B4C3>水平后坐 <#EFDF8F>${num(a.recoilH)}" +
                    " <#6E7A8C>|</#6E7A8C> <#A9B4C3>耐久 <#EFDF8F>${num(a.durability)}"
            )
            appendLine("  <#A9B4C3>后坐曲线 <#F2F5FA>${patternText(gun.recoilPattern)}")
            appendLine("  <#A9B4C3>水平抖动 <#F2F5FA>${patternText(gun.shakePattern)}")
            appendLine(
                "  <#A9B4C3>模式 <#F2F5FA>${listText(gun.modes)}" +
                    " <#6E7A8C>|</#6E7A8C> <#A9B4C3>点射发数 <#EFDF8F>${gun.burst}"
            )
            appendLine("  <#A9B4C3>配件槽 <#F2F5FA>${listText(gun.addonSlots)}")
            appendLine(
                "  <#A9B4C3>过热 容量 <#EFDF8F>${num(gun.heatCapacity)}" +
                    " <#6E7A8C>|</#6E7A8C> <#A9B4C3>每发 <#EFDF8F>${num(heatAfterShot(0.0, gun.heatPerShot, gun.heatCapacity))}" +
                    " <#6E7A8C>|</#6E7A8C> <#A9B4C3>每tick冷却 <#EFDF8F>${num(gun.heatCoolPerTick * GunHeatTracker.COOLING_MULTIPLIER)}" +
                    " <#6E7A8C>|</#6E7A8C> <#A9B4C3>卡壳率 <#EFDF8F>${num(gun.jamChance)}%"
            )
            appendLine(
                "  <#A9B4C3>usage(s) <#F2F5FA>装填 ${num(u.reload)} / 快速装填 ${num(u.reloadFast)}" +
                    " / 卸弹匣 ${num(u.removeMag)} / 拉栓 ${num(u.bolt)}"
            )
            appendLine(
                "  <#A9B4C3>usage(s) <#F2F5FA>查膛 ${num(u.inspectChamber)} / 检视弹匣 ${num(u.inspectMag)}" +
                    " / 空枪装匣 ${num(u.insertMag)}"
            )
            append(
                "  <#A9B4C3>usage(s) <#F2F5FA>修理 ${num(u.fix)} / 切模式 ${num(u.fireMode)}" +
                    " / 拔枪 ${num(u.draw)}"
            )
        }
    }

    private fun magLines(mag: MagData): String = buildString {
        appendLine("<#84D1CB>■ <#EFDF8F>MAG <#A9B4C3>| <#F2F5FA>${mag.id}")
        appendLine(
            "  <#A9B4C3>口径 <#EFDF8F>${mag.caliber}" +
                " <#6E7A8C>|</#6E7A8C> <#A9B4C3>容量 <#EFDF8F>${mag.capacity}" +
                " <#6E7A8C>|</#6E7A8C> <#A9B4C3>装填速度 <#EFDF8F>${num(mag.loadingSpeed)}"
        )
        appendLine(
            "  <#A9B4C3>机械效率 <#EFDF8F>${num(mag.machineEfficiency)}" +
                " <#6E7A8C>|</#6E7A8C> <#A9B4C3>检视精度 <#EFDF8F>${mag.ammoInspectionAccuracy}" +
                " <#6E7A8C>|</#6E7A8C> <#A9B4C3>检视耗时 <#EFDF8F>${num(mag.ammoInspectionTime)}s" +
                " <#6E7A8C>|</#6E7A8C> <#A9B4C3>压弹 <#EFDF8F>${num(mag.insertAmmo)}s" +
                " <#6E7A8C>|</#6E7A8C> <#A9B4C3>退弹 <#EFDF8F>${num(mag.removeAmmo)}s"
        )
        append("  <#A9B4C3>允许快速装填 <#EFDF8F>${mag.allowFastReload}")
    }

    private fun ammoLines(ammo: AmmoData): String = buildString {
        appendLine("<#84D1CB>■ <#EFDF8F>AMMO <#A9B4C3>| <#F2F5FA>${ammo.id}")
        appendLine(
            "  <#A9B4C3>口径 <#EFDF8F>${ammo.caliber}" +
                " <#6E7A8C>|</#6E7A8C> <#A9B4C3>伤害 <#EFDF8F>${num(ammo.damage)}" +
                " <#6E7A8C>|</#6E7A8C> <#A9B4C3>穿甲 <#EFDF8F>${num(ammo.penetration)}" +
                " <#6E7A8C>|</#6E7A8C> <#A9B4C3>破甲伤害 <#EFDF8F>${num(ammo.armorDamage)}"
        )
        appendLine(
            "  <#A9B4C3>精度修正 <#EFDF8F>${num(ammo.accuracy)}" +
                " <#6E7A8C>|</#6E7A8C> <#A9B4C3>后坐 <#EFDF8F>${num(ammo.recoil)}%" +
                " <#6E7A8C>|</#6E7A8C> <#A9B4C3>弹速系数 <#EFDF8F>${num(ammo.speedMult)}"
        )
        appendLine(
            "  <#A9B4C3>卡壳率 <#EFDF8F>${num(ammo.stuckChance)}" +
                " <#6E7A8C>|</#6E7A8C> <#A9B4C3>暴击率 <#EFDF8F>${num(ammo.critChance)}"
        )
        append("  <#A9B4C3>弹丸数 <#EFDF8F>${ammo.pellets}")
    }

    private fun addonLines(addon: AddonData): String = buildString {
        appendLine("<#84D1CB>■ <#EFDF8F>ADDON <#A9B4C3>| <#F2F5FA>${addon.id}")
        appendLine(
            "  <#A9B4C3>槽位 <#EFDF8F>${addon.slot}" +
                " <#6E7A8C>|</#6E7A8C> <#A9B4C3>适配枪型 <#F2F5FA>${listText(addon.gunType)}" +
                " <#6E7A8C>|</#6E7A8C> <#A9B4C3>口径 <#EFDF8F>${addon.caliber ?: "不限"}"
        )
        appendLine(
            "  <#A9B4C3>属性加成 <#F2F5FA>${if (addon.attributes.isEmpty()) "无" else addon.attributes.entries.joinToString(", ") { "${it.key}=${num(it.value)}" }}"
        )
        append(
            "  <#A9B4C3>消音 <#EFDF8F>${num(addon.suppressor)}" +
                " <#6E7A8C>|</#6E7A8C> <#A9B4C3>倍率 <#EFDF8F>${num(addon.zoom)}" +
                " <#6E7A8C>|</#6E7A8C> <#A9B4C3>热成像 <#EFDF8F>${addon.thermal}"
        )
    }

    private fun armorLines(armor: ArmorData): String = buildString {
        appendLine("<#84D1CB>■ <#EFDF8F>ARMOR <#A9B4C3>| <#F2F5FA>${armor.id}")
        appendLine(
            "  <#A9B4C3>防御 <#EFDF8F>${num(armor.defense)}" +
                " <#6E7A8C>|</#6E7A8C> <#A9B4C3>防护等级 <#EFDF8F>${num(armor.defenseLevel)}" +
                " <#6E7A8C>|</#6E7A8C> <#A9B4C3>耐久 <#EFDF8F>${num(armor.durability)}"
        )
        appendLine(
            "  <#A9B4C3>移速修正 <#EFDF8F>${num(armor.speed)}" +
                " <#6E7A8C>|</#6E7A8C> <#A9B4C3>机械效率 <#EFDF8F>${num(armor.machineEfficiency)}" +
                " <#6E7A8C>|</#6E7A8C> <#A9B4C3>材质 <#EFDF8F>${armor.material}"
        )
        append("  <#A9B4C3>部位 <#F2F5FA>${listText(armor.part)}")
    }

    // ==================== 发物品 ====================

    private fun giveItem(sender: CommandSender, id: String, amount: Int, level: Int? = null) {
        val player = sender as? Player
        if (player == null) {
            sender.sendComponent("<#E08A98>该指令只能由玩家执行（需要把物品放进你的背包）")
            return
        }
        if (amount <= 0) {
            sender.sendComponent("<#E08A98>数量必须是正整数")
            return
        }
        val count = amount.coerceAtMost(36 * 64)
        val isAddon = GunRegistry.addon(id) != null
        if (level != null && (!isAddon || level !in ADDON_LEVELS)) {
            sender.sendComponent(
                if (isAddon) "<#E08A98>配件等级必须为 0 到 10 的整数"
                else "<#E08A98>只有配件可以指定等级",
            )
            return
        }

        val items = try {
            // 枪 / 弹匣是**带实例身份**的物品：构建时就会写死一个 instanceId 和 NBT 状态。
            // 以前非配件一律 `buildItem(id, amount = count)` 构建成一叠（最多 2268 个），
            // 整叠共享同一个 instanceId —— 弹匣菜单的身份绑定、读条的中断判定全都会错乱，
            // 没有 setMaxStackSize 的服务端上还能真的叠在一起。这类物品必须逐个构建。
            val sample = Sertraline.api().buildItem(id, player, amount = 1)
            val instanced = sample != null && (GunRegistry.gunOf(sample) != null || GunRegistry.magOf(sample) != null)
            when {
                isAddon -> List(count) { AddonItems.build(id, player, level) }
                instanced -> List(count) { Sertraline.api().buildItem(id, player, amount = 1) }
                sample == null -> listOf(null)
                else -> {
                    // 普通物品按最大堆叠拆成多叠：以前直接 buildItem(amount = count) 造出一叠 2304 个，
                    // 超出堆叠上限的 ItemStack 掉在地上 / 进背包都是非法状态（客户端显示错乱、存档时被截断）。
                    val stackSize = sample.maxStackSize.coerceAtLeast(1)
                    (0 until count step stackSize).map { start ->
                        sample.clone().also { it.amount = minOf(stackSize, count - start) }
                    }
                }
            }
        } catch (e: Exception) {
            sender.sendComponent("<#E08A98>构建物品失败: ${e.message}")
            return
        }
        if (items.any { it == null }) {
            sender.sendComponent(
                "<#E08A98>未能构建物品 <#EFDF8F>$id <#A9B4C3>" +
                    "（Sertraline 里没有这个 ID，或该物品构建失败）"
            )
            return
        }

        // 构建后立刻核对「名称 / 描述」有没有真的落上去：没落上就说明段落处理器没生效，
        // 当场把原因写在聊天栏，而不是等玩家发现物品是「一堆白板」再来问。
        val report = GunItemProcessors.probeBuilt(checkNotNull(items.first()))
        if (report != null) {
            sender.sendComponent("<#E08A98>⚠ $id 的段落处理器似乎没生效：$report")
            sender.sendComponent(
                "<#A9B4C3>执行 <#EFDF8F>/ctt gun processors <#A9B4C3>查看注册状态；" +
                    "通常是 Sertraline 版本低于 <#EFDF8F>3.13.0.2 <#A9B4C3>或未重启服务端"
            )
        }

        val leftover = player.inventory.addItem(*items.filterNotNull().toTypedArray())
        for (rest in leftover.values) {
            player.world.dropItemNaturally(player.location, rest)
        }

        val typeName = when {
            GunRegistry.gun(id) != null -> "枪械"
            GunRegistry.mag(id) != null -> "弹匣"
            GunRegistry.ammo(id) != null -> "子弹"
            GunRegistry.addon(id) != null -> "配件"
            GunRegistry.armor(id) != null -> "护甲"
            else -> "未登记枪械段的物品"
        }
        sender.sendComponent(
            "<#8FD4A6>已给予 <#EFDF8F>$count<#A9B4C3> 个 <#EFDF8F>$id " +
            "<#A9B4C3>($typeName${level?.let { "，等级 $it" }.orEmpty()})" +
                if (leftover.isNotEmpty()) " <#A9B4C3>（背包已满，多余掉落在地上）" else ""
        )
    }

    // ==================== 调试：装弹 / 状态 ====================

    /** `/ctt gun fill` 的实现。 */
    private fun fillMagazine(sender: CommandSender, ammoId: String, count: Int) {
        val player = sender as? Player
        if (player == null) {
            sender.sendComponent("<#E08A98>该指令只能由玩家执行（需要手持枪械）")
            return
        }
        if (count <= 0) {
            sender.sendComponent("<#E08A98>发数必须是正整数")
            return
        }
        val item = player.inventory.itemInMainHand
        val gun = GunRegistry.gunOf(item)
        if (gun == null) {
            sender.sendComponent("<#E08A98>主手不是枪械")
            return
        }
        val ammo = GunRegistry.ammo(ammoId)
        if (ammo == null) {
            sender.sendComponent(
                "<#E08A98>没有这个子弹 ID：<#EFDF8F>$ammoId " +
                    "<#A9B4C3>（先用 <#EFDF8F>/ctt gun info <#A9B4C3>确认已加载的 ammo）"
            )
            return
        }
        // 口径不符的子弹写进去能直接打出来（开火只认 magAmmo 里的 ID），
        // 卸弹匣时还会把错口径子弹塞进弹匣物品，污染后续的压弹 / 退弹。
        if (!ammo.caliber.equals(gun.caliber, ignoreCase = true)) {
            sender.sendComponent(
                "<#E08A98>口径不符：子弹 <#EFDF8F>${ammo.caliber}<#E08A98>，枪械 <#EFDF8F>${gun.caliber}"
            )
            return
        }
        GunInstance.ensureDefaults(item, gun)
        // 没装弹匣时写 magAmmo 会造出「无弹匣却有子弹」的状态，装上弹匣后这些子弹凭空并入；
        // 超过弹匣容量的部分卸弹匣时会被原样带进弹匣物品（超容）。
        val current = GunInstance.read(item)
        val mag = GunRegistry.mag(current?.mag)
        if (current == null || current.mag.isEmpty() || mag == null) {
            sender.sendComponent("<#E08A98>枪上没有（有效的）弹匣，先装上弹匣再 fill")
            return
        }
        val clamped = count.coerceAtMost(mag.capacity)
        if (clamped < count) {
            sender.sendComponent("<#DFBD7C>弹匣容量只有 ${mag.capacity} 发，已按容量写入")
        }
        val written = GunInstance.setMagAmmo(item, ammoId, clamped)
        if (written < 0) {
            sender.sendComponent("<#E08A98>写入弹匣失败（物品缺少 sertraline_data.gun 段）")
            return
        }
        player.inventory.setItemInMainHand(item)

        val state = GunInstance.read(item)
        val magText = if (state == null || state.mag.isEmpty()) {
            "<#6E7A8C>无弹匣"
        } else {
            "<#F2F5FA>${state.magAmmo.size} <#A9B4C3>发"
        }
        sender.sendComponent(
            "<#8FD4A6>已装填 <#EFDF8F>$written<#A9B4C3> 发 <#EFDF8F>$ammoId " +
                "<#A9B4C3>→ <#EFDF8F>${gun.id}<#A9B4C3>，弹匣 $magText " +
                "<#A9B4C3>；热量 <#F2F5FA>${num(state?.heat ?: 0.0)} " +
                "<#A9B4C3>耐久 <#F2F5FA>${num(state?.durability ?: 0.0)}"
        )
    }

    /**
     * `/ctt gun instantreload` 的实现：**瞬间**跑完一次标准换弹（调试用，跳过读条）。
     *
     * 先 [GunAction.cancel] 停掉可能正在跑的读条，避免它稍后再结算一次、
     * 把这次瞬间换弹的结果顶掉。
     */
    private fun instantReload(sender: CommandSender) {
        val player = sender as? Player
        if (player == null) {
            sender.sendComponent("<#E08A98>该指令只能由玩家执行（需要手持枪械）")
            return
        }
        val held = player.inventory.itemInMainHand
        val gun = GunRegistry.gunOf(held)
        if (gun == null) {
            sender.sendComponent("<#E08A98>主手不是枪械")
            return
        }
        GunAction.cancel(player)
        GunAction.reloadStandard(player, held, instant = true)

        val state = GunInstance.read(held)
        sender.sendComponent(
            "<#8FD4A6>（调试）已瞬间完成一次换弹：<#EFDF8F>${gun.id} " +
                "<#A9B4C3>弹匣 <#F2F5FA>${state?.mag?.ifEmpty { "无" } ?: "无"} " +
                "<#A9B4C3>发数 <#F2F5FA>${state?.magAmmo?.size ?: 0} " +
                "<#A9B4C3>膛内 <#F2F5FA>${state?.chamber ?: 0}"
        )
    }

    /** `/ctt gun menu` 的实现：按手持物打开对应菜单。 */
    private fun openMenu(sender: CommandSender) {
        val player = sender as? Player
        if (player == null) {
            sender.sendComponent("<#E08A98>该指令只能由玩家执行（需要手持枪械或弹匣）")
            return
        }
        val held = player.inventory.itemInMainHand
        when {
            GunRegistry.gunOf(held) != null -> GunMenu.open(player)
            GunRegistry.magOf(held) != null -> MagMenu.open(player)
            else -> sender.sendComponent("<#E08A98>主手既不是枪械也不是弹匣")
        }
    }

    /** `/ctt gun state` 的实现。 */
    private fun dumpState(sender: CommandSender) {
        val player = sender as? Player
        if (player == null) {
            sender.sendComponent("<#E08A98>该指令只能由玩家执行（需要手持枪械）")
            return
        }
        val item = player.inventory.itemInMainHand
        val gun = GunRegistry.gunOf(item)
        if (gun == null) {
            sender.sendComponent("<#E08A98>主手不是枪械")
            return
        }
        val rawTag = try {
            item.getItemTag().toJsonSimplified()
        } catch (e: Exception) {
            "读取失败: ${e.message}"
        }

        val gunState = GunInstance.read(item)
        val playerState = GunStateManager.state(player)

        sender.sendComponent(
            buildString {
                appendLine("<#84D1CB>■ <#EFDF8F>GUN STATE <#A9B4C3>| <#F2F5FA>${gun.id}")
                if (gunState == null) {
                    appendLine("<#E08A98>  物品上没有 sertraline_data.gun 段（NBT 未初始化）")
                } else {
                    appendLine(
                        "  <#A9B4C3>耐久 <#F2F5FA>${num(gunState.durability)}/${num(gun.attributes.durability)}" +
                            " <#6E7A8C>|</#6E7A8C> <#A9B4C3>热量 <#F2F5FA>${num(gunState.heat)}" +
                            " <#6E7A8C>|</#6E7A8C> <#A9B4C3>档位 <#F2F5FA>${GunSettings.heatTierText(GunSettings.heatTier(gunState.heat, gun.heatCapacity))}"
                    )
                    appendLine(
                        "  <#A9B4C3>卡壳 <#F2F5FA>${gunState.jam}" +
                            " <#6E7A8C>|</#6E7A8C> <#A9B4C3>膛内 <#F2F5FA>${gunState.chamber}" +
                            " <#6E7A8C>|</#6E7A8C> <#A9B4C3>弹匣 <#F2F5FA>${gunState.mag.ifEmpty { "无" }}" +
                            " <#6E7A8C>|</#6E7A8C> <#A9B4C3>模式 <#F2F5FA>${gunState.fireMode}"
                    )
                    appendLine(
                        "  <#A9B4C3>弹匣内容(${gunState.magAmmo.size}) <#F2F5FA>" +
                            if (gunState.mag.isEmpty()) {
                                "<#6E7A8C>无弹匣"
                            } else {
                                gunState.magAmmo.joinToString(", ").ifEmpty { "空" }
                            }
                    )
                    appendLine("  <#A9B4C3>磨损 <#F2F5FA>${num(gunState.worn)}")
                }
                appendLine(
                    "  <#A9B4C3>举枪 <#F2F5FA>${playerState.drawing}/${playerState.drawTicks}t" +
                        " <#6E7A8C>|</#6E7A8C> <#A9B4C3>已出枪过 <#F2F5FA>${playerState.drawApplied}" +
                        " <#6E7A8C>|</#6E7A8C> <#A9B4C3>ADS <#F2F5FA>${playerState.ads}" +
                        " <#6E7A8C>|</#6E7A8C> <#A9B4C3>连发序号 <#F2F5FA>${playerState.shotIndex}"
                )
                appendLine(
                    "  <#A9B4C3>后坐 <#F2F5FA>pitch=${num(playerState.recoilPitch)} " +
                        "yaw=${num(playerState.recoilYaw)} vel=(${num(playerState.recoilVelP)}, " +
                        "${num(playerState.recoilVelY)})"
                )
                appendLine(
                    "  <#A9B4C3>lastShotTick=<#F2F5FA>${playerState.lastShotTick}" +
                        " <#6E7A8C>|</#6E7A8C> <#A9B4C3>jammedUntil=<#F2F5FA>${playerState.jammedUntil}"
                )
                appendLine("  <#A9B4C3>飞行中子弹 <#F2F5FA>${GunBallistics.size()}")
                // 命中链路计数：哪一环是 0，就断在哪一环
                appendLine(
                    "  <#A9B4C3>弹道 发射=<#F2F5FA>${GunBallistics.spawned}" +
                        " <#6E7A8C>|</#6E7A8C> <#A9B4C3>命中实体 <#F2F5FA>${GunBallistics.entityHits}" +
                        " <#6E7A8C>|</#6E7A8C> <#A9B4C3>命中方块 <#F2F5FA>${GunBallistics.blockHits}" +
                        " <#6E7A8C>|</#6E7A8C> <#A9B4C3>结算 <#F2F5FA>${GunDamage.settlements}" +
                        " <#6E7A8C>|</#6E7A8C> <#A9B4C3>生效 <#F2F5FA>${GunDamage.appliedCount}" +
                        " <#6E7A8C>|</#6E7A8C> <#A9B4C3>伤害为0 <#F2F5FA>${GunDamage.droppedZero}"
                )
                // 移速诊断：ADS 减速修饰符正常只该是 0 或 1 个；数量 > 1 就是历史遗留的叠加
                // （旧版按名字删不掉 → 每次瞄准/每秒刷新都再挂一个，玩家会被叠到走不动）
                val moveAttr = try {
                    player.getAttribute(org.bukkit.attribute.Attribute.MOVEMENT_SPEED)
                } catch (_: Throwable) {
                    null
                }
                appendLine(
                    "  <#A9B4C3>移速 <#F2F5FA>base=${GunMenu.num(moveAttr?.baseValue ?: 0.0)}" +
                        " <#6E7A8C>|</#6E7A8C> <#F2F5FA>当前=${GunMenu.num(moveAttr?.value ?: 0.0)}" +
                        " <#6E7A8C>|</#6E7A8C> <#A9B4C3>本系统减速修饰符 <#F2F5FA>${GunAim.adsModifierCount(player)}" +
                        " <#6E7A8C>(应 0 或 1)</#6E7A8C>"
                )
                appendLine(
                    "  <#A9B4C3>上次开火 <#F2F5FA>${GunShoot.lastResultText(player)}" +
                        " <#6E7A8C>|</#6E7A8C> <#A9B4C3>距上次 <#F2F5FA>" +
                        (if (playerState.lastShotMs > 0L) {
                            "${System.currentTimeMillis() - playerState.lastShotMs}ms"
                        } else {
                            "从未开火"
                        }) +
                        " <#6E7A8C>|</#6E7A8C> <#A9B4C3>射速间隔 <#F2F5FA>${GunShoot.shotIntervalTicks(gun, GunSettings.heatTier(gunState?.heat ?: 0.0, gun.heatCapacity))}t" +
                        " <#6E7A8C>|</#6E7A8C> <#A9B4C3>世界 fullTime <#F2F5FA>${player.world.fullTime}"
                )
                // 输入计数：全是 0 = 监听器没注册 / 事件被别的插件挡在前面；
                // 有增长 = 事件到了，问题在判定里。这是「按键没反应」最快的一条线索。
                appendLine(
                    "  <#A9B4C3>输入事件 <#F2F5FA>交互=${GunListener.interactEvents}" +
                        " <#6E7A8C>|</#6E7A8C> <#F2F5FA>丢弃=${GunListener.dropEvents}" +
                        " <#6E7A8C>|</#6E7A8C> <#F2F5FA>换手=${GunListener.swapEvents}" +
                        " <#6E7A8C>|</#6E7A8C> <#F2F5FA>切栏=${GunListener.heldChangeEvents}" +
                        " <#6E7A8C>|</#6E7A8C> <#F2F5FA>攻击=${GunListener.attackEvents}"
                )
                appendLine(
                    "  <#A9B4C3>连发序号 <#F2F5FA>${playerState.shotIndex}" +
                        " <#6E7A8C>|</#6E7A8C> <#A9B4C3>本发曲线 <#F2F5FA>垂直×" +
                        "${GunMenu.num(GunShoot.samplePattern(gun.recoilPattern, playerState.shotIndex + 1))}" +
                        " <#6E7A8C>|</#6E7A8C> <#F2F5FA>水平×" +
                        "${GunMenu.num(if (gun.shakePattern.isEmpty()) 0.0 else GunShoot.samplePattern(gun.shakePattern, playerState.shotIndex))}" +
                        " <#6E7A8C>|</#6E7A8C> <#A9B4C3>重置窗口 <#F2F5FA>${GunShoot.effectiveResetMs(gun)}ms"
                )
                append("  <#A9B4C3>后坐曲线 <#F2F5FA>${patternText(gun.recoilPattern)} " +
                    "<#6E7A8C>(键=第几发)</#6E7A8C>").append("\n")
                append("  <#A9B4C3>水平抖动 <#F2F5FA>${patternText(gun.shakePattern)} " +
                    "<#6E7A8C>(键=第几发，正=右 负=左)</#6E7A8C>").append("\n")
                // 手部体力：上限来自属性 hand_stamina_max，回复速率 = 上限 × 5%/s × 属性倍率，
                // 且最后一次消耗后要等恢复冷却结束（gun-mechanism.yml: stamina.regen-*）
                val data = player.getData()
                if (data != null) {
                    val stamMax = HandStamina.max(data)
                    val wait = HandStamina.secondsUntilRegen(player)
                    val perSec = HandStamina.regenPerSecond(player, data)
                    appendLine(
                        "  <#A9B4C3>手部体力 <#F2F5FA>${GunMenu.num(data.handStamina)}/${GunMenu.num(stamMax)}" +
                            " <#6E7A8C>|</#6E7A8C> <#A9B4C3>回复 <#F2F5FA>" +
                            (if (wait > 0.0) "等待 ${GunMenu.num(wait)}s" else "进行中") +
                            " <#6E7A8C>(+${GunMenu.num(perSec)}/s，倍率×" +
                            "${GunMenu.num(HandStamina.regenMultiplier(player))})"
                    )
                }
                append("  <#A9B4C3>NBT <#6E7A8C>").append(rawTag)
            }
        )
    }

    // ==================== 文本工具 ====================

    /** 无 locale 依赖的两位小数格式化：整数不带小数点（[ArmorRepair] 共用）。 */
    internal fun num(value: Double): String {
        if (!value.isFinite()) return value.toString()
        val rounded = Math.round(value * 100.0) / 100.0
        val integral = rounded.toLong().toDouble()
        return if (rounded == integral) {
            rounded.toLong().toString()
        } else {
            String.format(Locale.US, "%.2f", rounded).trimEnd('0').trimEnd('.')
        }
    }

    private fun listText(values: List<String>): String =
        if (values.isEmpty()) "空" else values.joinToString(", ")

    private fun patternText(pattern: Map<Int, Double>): String =
        if (pattern.isEmpty()) "空" else pattern.entries.joinToString(", ") { "${it.key}→${num(it.value)}" }
}
