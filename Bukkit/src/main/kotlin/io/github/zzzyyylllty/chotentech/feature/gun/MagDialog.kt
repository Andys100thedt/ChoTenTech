package io.github.zzzyyylllty.chotentech.feature.gun

import io.github.zzzyyylllty.chotentech.util.devLog
import io.github.zzzyyylllty.chotentech.util.minimessage.mmPlainUtil
import io.github.zzzyyylllty.chotentech.feature.gun.item.appendEquipmentLore
import io.github.zzzyyylllty.chotentech.feature.gun.item.magazineCapacityLore
import io.github.zzzyyylllty.chotentech.util.minimessage.mmUtil
import io.papermc.paper.dialog.Dialog
import io.papermc.paper.registry.data.dialog.ActionButton
import io.papermc.paper.registry.data.dialog.DialogBase
import io.papermc.paper.registry.data.dialog.action.DialogAction
import io.papermc.paper.registry.data.dialog.body.DialogBody
import io.papermc.paper.registry.data.dialog.type.DialogType
import net.kyori.adventure.text.event.ClickCallback
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack
import taboolib.common.platform.function.submit
import java.time.Duration

/**
 * 弹匣菜单的**对话框（Dialog）版**入口 —— 与枪械菜单（[GunDialog]）同一套能力探测与回退策略。
 *
 * ### 为什么弹匣菜单也要有对话框版
 * 箱子版菜单在 Paper 1.21.6+ 上会把背包顶掉、还要靠 10 tick 重画来保活；
 * 原生对话框不开背包、不打断读条、按钮带 tooltip，和枪械菜单手感一致。
 *
 * ### 交互模型的差别（重要）
 * 箱子版的「压弹模式 / 退弹模式」是**点击自己背包里的子弹**逐发装填的 ——
 * 对话框是客户端界面，玩家在它开着的时候没法点背包。所以对话框版把这两步做成按钮：
 *
 * | 按钮 | 行为 |
 * |---|---|
 * | 压入一发 | 从背包找第一种匹配口径的子弹压入一发（可连点） |
 * | 一键压满 | [MagLoadingService.bulkInsert]：链式压到满 / 弹尽 |
 * | 退出一发 | 退出一发到背包 |
 * | 一键退空 | [MagLoadingService.bulkRemove]：链式退到空 |
 * | 检视弹匣 | 走 `mag.ammoInspectionTime` 的检视读条 |
 *
 * 对话框**点完不关**（`afterAction = NONE`），并且在每一步读条结束后**重新弹一次**，
 * 把装填数字刷新成最新值 —— 否则连点压弹时玩家看到的永远是打开那一刻的旧数字。
 *
 * 不支持对话框的服务端（< 1.21.6 / adventure 太旧）自动回退到 [MagMenu] 的箱子界面，
 * 那里保留原来的「点背包子弹」交互模型。
 */
object MagDialog {

    /** 当前服务端是否支持原生对话框（与枪械菜单同一份探测结果）。 */
    fun supported(): Boolean = GunDialog.supported()

    /**
     * 用对话框打开弹匣菜单。
     *
     * @return true = 已用对话框打开；false = 不支持或出错（调用方应回退到 [MagMenu]）
     */
    fun open(player: Player): Boolean {
        if (!supported()) return false
        val opened = try {
            MagDialogImpl.open(player)
        } catch (e: Throwable) {
            // NoClassDefFoundError / NoSuchMethodError 都走这里：探测漏判时不能让玩家点不动
            devLog("[Gun] 打开弹匣对话框菜单失败，回退到箱子菜单: ${e::class.simpleName}: ${e.message}")
            false
        }
        // 登记「屏幕上是我们自己的对话框」：否则对话框开着时的压弹 / 退弹读条
        // 会被 GunAction 的中断判定当成「打开了其它界面」打断（一键退空会连环中招）。
        if (opened) GunDialogSessions.mark(player)
        return opened
    }
}

/**
 * 对话框版弹匣菜单的**实际构建**代码。
 *
 * 所有类型都来自 Paper 1.21.6+ / adventure 4.24+，
 * 单独成类是为了让它只在 [MagDialog.supported] 为 true 时才被类加载器加载。
 */
private object MagDialogImpl {

    /** 按钮面板列数。 */
    private const val COLUMNS = 2

    /** 按钮宽度（像素，客户端默认 150）。 */
    private const val BUTTON_WIDTH = 150

    /** 正文宽度（像素）。 */
    private const val BODY_WIDTH = 220

    /** 同一个按钮允许点的次数（点完会重开一次对话框，回调随之刷新）。 */
    private const val CLICK_USES = Int.MAX_VALUE

    fun open(player: Player): Boolean {
        val held = player.inventory.itemInMainHand
        val mag = GunRegistry.magOf(held) ?: return false
        val ammo = MagazineCore.readAmmo(held)
        val capacity = mag.capacity.coerceAtLeast(0)
        val matchingAmmo = GunInventoryUtil.firstMatchingAmmo(player, mag)
        val matchingCount = if (matchingAmmo == null) 0 else GunInventoryUtil.countAmmo(player, matchingAmmo)
        val notFull = ammo.size < capacity
        val canInsert = matchingAmmo != null && matchingCount > 0 && notFull
        val hasAmmo = ammo.isNotEmpty()

        val title = mmUtil.deserialize(
            "<gold>弹匣操作</gold> <#6E7A8C>·</#6E7A8C> <#F2F5FA>${displayName(player, mag)}</#F2F5FA>",
        )
        val bodies = buildBodies(player, held, mag, capacity, matchingAmmo, matchingCount)
        val buttons = buildButtons(
            player = player,
            mag = mag,
            canInsert = canInsert,
            hasAmmo = hasAmmo,
            notFull = notFull,
            matchingAmmo = matchingAmmo,
            matchingCount = matchingCount,
            capacity = capacity,
        )
        val exit = ActionButton.builder(mmUtil.deserialize("<#E08A98>关闭</#E08A98>"))
            .tooltip(mmUtil.deserialize("<#A9B4C3>关掉这个界面，回到游戏"))
            .width(BUTTON_WIDTH)
            .action(
                DialogAction.customClick(
                    { _, _ -> closeQuietly(player) },
                    options(),
                ),
            )
            .build()

        val dialog = Dialog.create { factory ->
            factory.empty().apply {
                base(
                    DialogBase.builder(title)
                        .externalTitle(title)
                        .canCloseWithEscape(true)
                        .pause(false)
                        // 点完**不关**：压弹是要连点的，关了就得每次重新按 F
                        .afterAction(DialogBase.DialogAfterAction.NONE)
                        .body(bodies)
                        .build(),
                )
                type(DialogType.multiAction(buttons, exit, COLUMNS))
            }
        }
        player.showDialog(dialog)
        return true
    }

    // ==================== 正文 ====================

    private fun buildBodies(
        player: Player,
        held: ItemStack,
        mag: MagData,
        capacity: Int,
        matchingAmmo: String?,
        matchingCount: Int,
    ): List<DialogBody> {
        val bodies = mutableListOf<DialogBody>()
        try {
            val preview = held.clone()
            preview.amount = 1
            preview.appendEquipmentLore(listOf(magazineCapacityLore(capacity)))
            bodies += DialogBody.item(preview, null, true, true, 16, 16)
        } catch (_: Throwable) {
            // 物品渲染失败不能连累整个菜单
        }
        bodies += DialogBody.plainMessage(
            mmUtil.deserialize(statusText(player, mag, capacity, matchingAmmo, matchingCount)),
            BODY_WIDTH,
        )
        val snapshot = TimedActionRunner.snapshot(player)
        val footer = if (snapshot != null) {
            "<#8FD4A6>进行中：</#8FD4A6><#EFDF8F>${snapshot.type.label} ${snapshot.percent}%</#EFDF8F>"
        } else {
            "<#6E7A8C>点按钮装填或退弹</#6E7A8C>"
        }
        bodies += DialogBody.plainMessage(mmUtil.deserialize(footer), BODY_WIDTH)
        return bodies
    }

    private fun statusText(
        player: Player,
        mag: MagData,
        capacity: Int,
        matchingAmmo: String?,
        matchingCount: Int,
    ): String {
        val lines = mutableListOf<String>()
        lines += "<#A9B4C3>口径 <#F2F5FA>${mag.caliber}"
        lines += magazineCapacityLore(capacity)
        lines += "<#A9B4C3>匹配子弹 <#EFDF8F>${matchingAmmo ?: "无"} <#A9B4C3>×<#EFDF8F>$matchingCount"
        lines += "<#A9B4C3>快速换弹 " + if (mag.allowFastReload) {
            "<#8FD4A6>允许"
        } else {
            "<#E08A98>不允许"
        }
        lines += "<#A9B4C3>检视耗时 <#EFDF8F>${GunText.num(MagLoadingService.inspectSeconds(mag))}s"
        // 用真正的换行符：MiniMessage 会原样保留字面换行，少一层标签解析
        return lines.joinToString("\n")
    }

    // ==================== 按钮 ====================

    private fun buildButtons(
        player: Player,
        mag: MagData,
        canInsert: Boolean,
        hasAmmo: Boolean,
        notFull: Boolean,
        matchingAmmo: String?,
        matchingCount: Int,
        capacity: Int,
    ): List<ActionButton> {
        val buttons = mutableListOf<ActionButton>()

        val insertDisabledReason = when {
            !notFull -> "弹匣已满"
            else -> "背包里没有匹配 ${mag.caliber} 的子弹"
        }

        buttons += button(
            label = "压入一发",
            enabled = canInsert,
            enabledTip = "压入一发 <#EFDF8F>${matchingAmmo ?: ""}</#EFDF8F><br>背包剩余 ×$matchingCount",
            disabledTip = insertDisabledReason,
            player = player,
        ) { target ->
            val held = target.inventory.itemInMainHand
            // 点击时重新找：界面打开时捕获的弹种可能已经用完（背包里还有同口径的另一种），
            // 沿用旧值会提示「没有 X 了」，而界面上又显示还能压。
            val ammoId = GunInventoryUtil.firstMatchingAmmo(target, mag)
            if (ammoId == null) {
                GunText.prompt(target, "<#E08A98>背包里没有匹配 ${mag.caliber} 的子弹")
                reshow(target)
                return@button
            }
            // 结算成功 / 失败 / 被中断都要重开刷新数字（回调约定见 MagLoadingService）
            val started = MagLoadingService.insertRound(
                target, held, ammoId,
                onDone = { reshow(target) },
                onStopped = { reshow(target) },
            )
            if (!started) reshow(target)
        }

        buttons += button(
            label = "一键压满",
            enabled = canInsert,
            enabledTip = "连续压入，直到弹匣满或子弹用尽<br>每一步都可被打断",
            disabledTip = insertDisabledReason,
            player = player,
        ) { target ->
            val started = MagLoadingService.bulkInsert(target, target.inventory.itemInMainHand, onStopped = { reshow(target) })
            if (!started) reshow(target)
        }

        buttons += button(
            label = "退出一发",
            enabled = hasAmmo,
            enabledTip = "把弹匣里最后一发退回背包（背包满则掉在脚下）",
            disabledTip = "弹匣里没有子弹",
            player = player,
        ) { target ->
            val started = MagLoadingService.removeRound(
                target, target.inventory.itemInMainHand,
                onDone = { reshow(target) },
                onStopped = { reshow(target) },
            )
            if (!started) reshow(target)
        }

        buttons += button(
            label = "一键退空",
            enabled = hasAmmo,
            enabledTip = "连续退出，直到弹匣空<br>每一步都可被打断",
            disabledTip = "弹匣里没有子弹",
            player = player,
        ) { target ->
            val started = MagLoadingService.bulkRemove(target, target.inventory.itemInMainHand, onStopped = { reshow(target) })
            if (!started) reshow(target)
        }

        buttons += button(
            label = "检视弹匣",
            enabled = true,
            enabledTip = magazineCapacityLore(capacity) + "<br>" +
                "检视耗时 ${GunText.num(MagLoadingService.inspectSeconds(mag))}s，读数可能有一档误差",
            disabledTip = "",
            player = player,
        ) { target ->
            MagLoadingService.inspectMagItem(target, target.inventory.itemInMainHand)
            reshow(target)
        }

        return buttons
    }

    /**
     * 造一个按钮。
     *
     * 对话框没有「禁用」状态，所以不可用时照样能点：tooltip 写清原因，
     * 点下去也用 [GunPrompt] 提示同一句 —— 比灰掉不给解释友好。
     */
    private fun button(
        label: String,
        enabled: Boolean,
        enabledTip: String,
        disabledTip: String,
        player: Player,
        action: (Player) -> Unit,
    ): ActionButton {
        val tip = if (enabled) enabledTip else "<#E08A98>$disabledTip"
        val tipComponent = mmUtil.deserialize(if (tip.isEmpty()) "<#6E7A8C>点击执行" else tip)
        val labelComponent = if (enabled) {
            mmUtil.deserialize("<#F2F5FA>$label</#F2F5FA>")
        } else {
            mmUtil.deserialize("<#6E7A8C>$label</#6E7A8C>")
        }
        // 在**构建界面时**就把绑定的弹匣身份记下来：点击时再取，拿到的是玩家此刻手里那只，
        // 等于没有绑定（玩家换过弹匣后旧按钮照样生效）。
        val bound = binding(player)
        return ActionButton.builder(labelComponent)
            .tooltip(tipComponent)
            .width(BUTTON_WIDTH)
            .action(
                DialogAction.customClick(
                    { _, audience ->
                        runAction(
                            audience as? Player ?: player, bound, enabled, disabledTip, action,
                        )
                    },
                    options(),
                ),
            )
            .build()
    }

    /**
     * 按钮绑定的弹匣身份（开界面时捕获）。
     *
     * 对话框回调的生命周期比「手里这只弹匣」长得多：界面开着、玩家把弹匣换到另一只
     * （或从箱子里拿了同型号的另一只）之后，旧按钮仍然可点。箱子版菜单用 boundIdentity
     * 挡掉了这种情况，对话框版以前只检查「主手是不是弹匣」，于是可以对着另一只弹匣执行压弹 /
     * 退弹。这里用与箱子版相同的身份串做绑定；没有实例身份时退化成弹匣 ID。
     */
    private fun binding(player: Player): String {
        val held = try {
            player.inventory.itemInMainHand
        } catch (_: Exception) {
            return ""
        }
        return GunInventoryUtil.identityOf(held).ifEmpty {
            GunRegistry.magOf(held)?.let { "mag:${it.id}" } ?: ""
        }
    }

    /** 点击回调统一入口：不可用只提示；可用则执行（异常不外泄到客户端回调线程）。 */
    private fun runAction(
        target: Player,
        expectedBinding: String,
        enabled: Boolean,
        disabledReason: String,
        action: (Player) -> Unit,
    ) {
        if (!target.isOnline) return
        // 点击是「对话框确实还开着」的可靠信号（afterAction = NONE，点完不关）：续上登记
        GunDialogSessions.mark(target)
        if (!enabled) {
            if (disabledReason.isNotEmpty()) GunText.prompt(target, "<#E08A98>✗ $disabledReason")
            return
        }
        // 回调仍要走主线程：对话框回调可能来自网络线程（不同实现不一样，统一转一次最稳）
        submit(delay = 1, async = false) {
            if (!target.isOnline) return@submit
            if (GunRegistry.magOf(target.inventory.itemInMainHand) == null) {
                GunText.prompt(target, "<#E08A98>主手已经不是弹匣了")
                return@submit
            }
            // 界面打开时绑定的那只弹匣已经不在主手：按钮作废
            if (expectedBinding.isNotEmpty() && binding(target) != expectedBinding) {
                GunText.prompt(target, "<#E08A98>这个操作属于另一只弹匣，请重新打开界面")
                return@submit
            }
            try {
                action(target)
            } catch (e: Throwable) {
                devLog("[Gun] 弹匣对话框按钮执行失败: ${e::class.simpleName}: ${e.message}")
            }
        }
    }

    /**
     * 重开一次对话框，把装填数字刷成最新（主手已经不是这个弹匣就不再弹回来）。
     *
     * 玩家已经 ESC / 点「关闭」关掉对话框（登记已作废）时**不再弹回来**：
     * 以前批量链跑完会把玩家刚关掉的界面又弹出来。
     */
    private fun reshow(player: Player) {
        if (!player.isOnline) return
        if (!GunDialogSessions.isShown(player)) return
        try {
            if (GunRegistry.magOf(player.inventory.itemInMainHand) == null) {
                // 主手已经不是弹匣：把还开着的界面关掉，别留一个点不动的死界面。
                closeQuietly(player)
                GunText.prompt(player, "<#DFBD7C>主手已不是弹匣，装填界面已关闭")
                return
            }
            // 走 MagDialog.open：它会重新登记对话框（mark）
            MagDialog.open(player)
        } catch (e: Throwable) {
            devLog { "[Gun] 重开弹匣对话框失败: ${e::class.simpleName}: ${e.message}" }
        }
    }

    private fun options(): ClickCallback.Options = ClickCallback.Options.builder()
        // 每次点击后都会 reshow 重建回调，这里的上限只是防御：
        // 取一个不可能达到的值，避免玩家对着失活的旧按钮点 8 次之后「完全没反应」。
        .uses(Int.MAX_VALUE)
        .lifetime(Duration.ofMinutes(10))
        .build()

    private fun displayName(player: Player, mag: MagData): String {
        return try {
            val component = player.inventory.itemInMainHand.itemMeta?.displayName()
            val plain = component?.let { mmPlainUtil.serialize(it).trim() }.orEmpty()
            plain.ifEmpty { mag.id }
        } catch (_: Exception) {
            mag.id
        }
    }

    /** 「关闭」按钮与 ESC（原版 ESC 走 exit_action）都会走到这里。 */
    private fun closeQuietly(player: Player) {
        GunDialogSessions.forget(player)
        try {
            player.closeDialog()
        } catch (e: Throwable) {
            devLog { "[Gun] 关闭弹匣对话框失败: ${e::class.simpleName}: ${e.message}" }
        }
    }
}
