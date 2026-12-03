package io.github.zzzyyylllty.chotentech.feature.gun

import io.github.zzzyyylllty.chotentech.util.devLog
import io.github.zzzyyylllty.chotentech.feature.gun.item.magazineCapacityLore
import io.github.zzzyyylllty.chotentech.util.minimessage.mmUtil
import io.papermc.paper.dialog.Dialog
import io.papermc.paper.registry.data.dialog.ActionButton
import io.papermc.paper.registry.data.dialog.DialogBase
import io.papermc.paper.registry.data.dialog.action.DialogAction
import io.papermc.paper.registry.data.dialog.body.DialogBody
import io.papermc.paper.registry.data.dialog.type.DialogType
import net.kyori.adventure.audience.Audience
import net.kyori.adventure.text.event.ClickCallback
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack
import taboolib.common.platform.function.submit
import java.util.UUID

/**
 * 枪械菜单的**对话框（Dialog）版**入口。
 *
 * ### 为什么要有这一层
 * Paper 1.21.6 起提供了原生对话框 API（`io.papermc.paper.dialog.Dialog`），
 * 它是客户端原生界面：不用开背包、不会打断读条、支持按钮 tooltip、中键/ESC 行为由客户端管，
 * 比「27 格箱子 + 每 10 tick 重画」自然得多。
 *
 * ### 兼容策略
 * 老服务端（< 1.21.6 或 adventure 太旧）里 `Dialog` 类根本不存在，
 * 所以这里做**两段式**：
 * 1. [GunDialog.supported] 只用反射探测能力，**不加载**任何 Dialog 类型；
 * 2. 真正的构建代码全部在 [GunDialogImpl] 里 —— 它是独立的类，
 *    只有确认支持后才会被第一次调用而加载，老服务端不会因此报 `NoClassDefFoundError`。
 *
 * 不支持时调用方回退到 [GunMenu] 的箱子界面，玩家看到的功能完全一致。
 */
object GunDialog {

    /** 能力探测结果（只算一次）。 */
    private val supportState: Boolean by lazy { probe() }

    /** 当前服务端是否支持原生对话框。 */
    fun supported(): Boolean = supportState

    /**
     * 用对话框打开枪械菜单。
     *
     * @return true = 已用对话框打开；false = 不支持或出错（调用方应回退到 [GunMenu]）
     */
    fun open(player: Player): Boolean {
        if (!supportState) return false
        val opened = try {
            GunDialogImpl.open(player)
        } catch (e: Throwable) {
            // NoClassDefFoundError / NoSuchMethodError 都走这里：版本探测漏判时不能让玩家点不动
            devLog("[Gun] 打开对话框菜单失败，回退到箱子菜单: ${e::class.simpleName}: ${e.message}")
            false
        }
        if (opened) GunDialogSessions.mark(player)
        return opened
    }

    /**
     * 探测：需要同时满足
     * - Paper 的 `Dialog` 类存在；
     * - adventure 的 `DialogLike` 存在；
     * - `Audience#showDialog(DialogLike)` 真的可调用（4.24 之前没有这个默认方法）。
     */
    private fun probe(): Boolean {
        return try {
            Class.forName("io.papermc.paper.dialog.Dialog")
            val dialogLike = Class.forName("net.kyori.adventure.dialog.DialogLike")
            Audience::class.java.getMethod("showDialog", dialogLike)
            true
        } catch (_: Throwable) {
            false
        }
    }
}

/**
 * 「屏幕上当前是我们自己弹出的原生对话框」的登记表。
 *
 * ### 为什么需要它
 * Paper 的 `Dialog` 是**纯客户端界面**：服务端只发一个 `ClientboundShowDialogPacket`
 * （`ServerPlayer#openDialog` 不动 `containerMenu`，`getOpenInventory()` 仍然是玩家自己的
 * CRAFTING 视图）。而 [TimedActionRunner] 的中断判定只认「我们自己的**箱子**菜单」
 * （`CTGunMenuHolder`），不认对话框 —— 于是**对话框开着时跑读条会被判成「打开了其它界面」**。
 *
 * 弹匣对话框（[MagDialog]）正是这个场景：它点完**不关**，`一键退空 / 一键压满`
 * 要连读好几发，全程对话框都在屏幕上，于是第一发之后的每一步都会被误判打断。
 *
 * 所以这里记一笔「我们自己弹过对话框」，让中断判定把它当自家界面豁免。作废信号（尽量用可靠信号）：
 * - **ESC 关闭**：两个对话框都配了 `exit_action`（「关闭」按钮），而原版规定 ESC 也走 exit_action，
 *   于是 ESC 会回调到 `closeQuietly` → [forget]，这是最可靠的信号；
 * - 点了枪械对话框的按钮（`afterAction = CLOSE`，对话框随之关闭）→ 立即 [forget]；
 * - 玩家真的打开了别的容器 → [GunListener] 的 `InventoryOpenEvent` 立刻作废；
 * - 切枪 / 死亡 / 退出 / 换世界 → [GunStateManager.clear] 作废；
 * - 兜底：超过 [TTL_MS] 没有任何对话框交互 → 自动作废。弹匣对话框的每次点击 / 重开都会 [mark]，
 *   批量连读的每一步会 [touch]，所以正常使用中不会过期。
 */
internal object GunDialogSessions {

    /**
     * 登记有效期（毫秒）：只做兜底。以前是 5 分钟，ESC 漏掉信号时豁免能残留很久；
     * 现在缩到 60 秒，并由点击 / 重开 / 批量步续期。
     */
    private const val TTL_MS = 60 * 1000L

    private val shownAt = java.util.concurrent.ConcurrentHashMap<UUID, Long>()

    /** 记下「刚给这个玩家弹过对话框 / 玩家刚在对话框上点过按钮」。 */
    fun mark(player: Player) {
        shownAt[player.uniqueId] = System.currentTimeMillis()
    }

    /** 若登记仍有效则续期（不会凭空创建登记：玩家已 ESC 关掉的对话框不能被续活）。 */
    fun touch(player: Player) {
        if (isShown(player)) mark(player)
    }

    /** 当前是否还算「我们自己的对话框开着」。 */
    fun isShown(player: Player): Boolean {
        val at = shownAt[player.uniqueId] ?: return false
        if (System.currentTimeMillis() - at > TTL_MS) {
            shownAt.remove(player.uniqueId)
            return false
        }
        return true
    }

    /** 作废登记（玩家开了别的界面 / 自己关掉了对话框 / 状态被清）。 */
    fun forget(player: Player) {
        shownAt.remove(player.uniqueId)
    }

    /** 全服作废（关服 / 卸载）。 */
    fun clear() {
        shownAt.clear()
    }
}

/**
 * 对话框版菜单的**实际构建**代码。
 *
 * 这个对象里的每一个类型都来自 Paper 1.21.6+ / adventure 4.24+，
 * 单独成类是为了让它只在 [GunDialog.supported] 为 true 时才被类加载器加载。
 */
private object GunDialogImpl {

    /** 按钮面板列数（2 列在客户端里最平衡，按钮不会窄到挤字）。 */
    private const val COLUMNS = 2

    /** 按钮宽度（像素，客户端默认 150）。 */
    private const val BUTTON_WIDTH = 150

    /** 状态正文宽度（像素，默认 200，留窄一点避免换行难看）。 */
    private const val BODY_WIDTH = 220

    fun open(player: Player): Boolean {
        val held = player.inventory.itemInMainHand
        val gun = GunRegistry.gunOf(held) ?: return false
        val state = GunInstance.readEnsured(held, gun) ?: return false
        val magazine = GunRegistry.mag(state.mag)
        val capacity = magazine?.capacity ?: 0
        val name = GunMenu.displayName(player, gun)

        val title = mmUtil.deserialize("<gold>武器操作</gold> <#6E7A8C>·</#6E7A8C> <#F2F5FA>$name</#F2F5FA>")
        val bodies = buildBodies(player, held, gun, state, capacity)
        // 绑定身份从**槽位里实际存着的物品**回读：readEnsured 新生成的 instanceId 若没能落回槽位，
        // 这里读到空串，按钮就不做身份校验（宁可不绑，也不能让每次点击都被误判为「换了枪」）。
        val boundInstance = GunInstance.read(player.inventory.itemInMainHand)?.instanceId.orEmpty()
        val buttons = buildButtons(player, held, gun, state, boundInstance)
        val exit = ActionButton.builder(mmUtil.deserialize("<#E08A98>关闭</#E08A98>"))
            .tooltip(mmUtil.deserialize("<#A9B4C3>关掉这个界面，回到游戏"))
            .width(BUTTON_WIDTH)
            .action(
                DialogAction.customClick(
                    { _, _ -> closeQuietly(player) },
                    ClickCallback.Options.builder().build(),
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
                        // 点完按钮就关：换弹 / 拉栓这些动作要的就是「点完立刻回游戏读条」
                        .afterAction(DialogBase.DialogAfterAction.CLOSE)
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
        gun: GunData,
        state: GunState,
        capacity: Int,
    ): List<DialogBody> {
        val bodies = mutableListOf<DialogBody>()

        // 物品本体：客户端原生渲染，带 tooltip 与装饰（耐久条等）
        try {
            val preview = held.clone()
            preview.amount = 1
            bodies += DialogBody.item(preview, null, true, true, 16, 16)
        } catch (_: Throwable) {
            // 老客户端 / 组件异常都不能让菜单打不开，正文文字还在
        }

        bodies += DialogBody.plainMessage(mmUtil.deserialize(statusText(player, held, gun, state, capacity)), BODY_WIDTH)

        val snapshot = TimedActionRunner.snapshot(player)
        val footer = if (snapshot != null) {
            "<#8FD4A6>进行中：</#8FD4A6><#EFDF8F>${snapshot.type.label} ${snapshot.percent}%</#EFDF8F>"
        } else {
            "<#6E7A8C>点下面任意按钮执行对应操作</#6E7A8C>"
        }
        bodies += DialogBody.plainMessage(mmUtil.deserialize(footer), BODY_WIDTH)
        return bodies
    }

    /** 与箱子菜单预览 Lore 同源的一段状态文本（换行由客户端处理）。 */
    private fun statusText(
        player: Player,
        held: ItemStack,
        gun: GunData,
        state: GunState,
        capacity: Int,
    ): String {
        val lines = mutableListOf<String>()
        lines += "<#A9B4C3>口径 <#F2F5FA>${gun.caliber}"
        lines += if (state.mag.isEmpty()) {
            "<#A9B4C3>弹匣 <#6E7A8C>无弹匣"
        } else {
            magazineCapacityLore(capacity)
        }
        lines += "<#A9B4C3>膛内 <#F2F5FA>${if (state.chamber > 0) 1 else 0}<#6E7A8C>/</#6E7A8C><#F2F5FA>1"
        lines += "<#A9B4C3>热量 <#F2F5FA>${GunMenu.heatTierText(gun, state.heat)}" +
            " <#6E7A8C>(${GunMenu.heatPercent(gun, state.heat)}%)"
        lines += "<#A9B4C3>耐久 <#F2F5FA>${GunText.num(state.durability)}" +
            "<#6E7A8C>/</#6E7A8C><#F2F5FA>${GunText.num(AddonManager.effectiveAttributes(gun, held).durability)}" +
            (if (state.durability <= 0.0) " <#E08A98>（损坏）" else "")
        lines += "<#A9B4C3>故障 <#F2F5FA>${GunMenu.jamText(state.jam)}"
        lines += "<#A9B4C3>射击模式 <#F2F5FA>${GunMaintenance.fireModeName(gun, state.fireMode)}" +
            " <#6E7A8C>(${gun.modes.joinToString(" / ").ifEmpty { "SEMI" }})"
        lines += "<#A9B4C3>已装配件 <#F2F5FA>${GunMenu.addonsText(player, held)}"
        // 用真正的换行符而不是 <newline> 标签：MiniMessage 会把字面换行原样保留，
        // 少一层标签解析，也避免标签在 strict 模式下被判非法。
        return lines.joinToString("\n")
    }

    // ==================== 按钮 ====================

    /** 按钮文案与可用条件全部来自 [GunButtons]（与箱子版同一份定义）。 */
    private fun buildButtons(
        player: Player,
        held: ItemStack,
        gun: GunData,
        state: GunState,
        instanceId: String,
    ): List<ActionButton> =
        GunButtons.build(player, held, gun, state).map { spec ->
            button(
                label = spec.label,
                enabled = spec.enabled,
                enabledTip = spec.lines.joinToString("<br>") { "<#A9B4C3>$it" },
                disabledTip = spec.disabledReason,
                player = player,
                instanceId = instanceId,
            ) { target -> GunButtons.perform(spec.key, target, fromMenu = false) }
        }

    /**
     * 造一个按钮。
     *
     * 对话框没有「禁用」状态，所以不可用时按钮照样能点，只是 tooltip 写清原因、
     * 点下去也用 [GunPrompt] 提示同一个原因 —— 比灰掉不给解释友好。
     */
    private fun button(
        label: String,
        enabled: Boolean,
        enabledTip: String,
        disabledTip: String,
        player: Player,
        instanceId: String,
        action: (Player) -> Unit,
    ): ActionButton {
        val tip = if (enabled) enabledTip else "<#E08A98>$disabledTip"
        val tipComponent = mmUtil.deserialize(if (tip.isEmpty()) "<#6E7A8C>点击执行" else tip)
        val labelComponent = if (enabled) {
            mmUtil.deserialize("<#F2F5FA>$label</#F2F5FA>")
        } else {
            mmUtil.deserialize("<#6E7A8C>$label</#6E7A8C>")
        }
        return ActionButton.builder(labelComponent)
            .tooltip(tipComponent)
            .width(BUTTON_WIDTH)
            .action(
                DialogAction.customClick(
                    { _, audience ->
                        runAction(audience as? Player ?: player, enabled, disabledTip, instanceId, action)
                    },
                    ClickCallback.Options.builder().build(),
                ),
            )
            .build()
    }

    /** 点击回调统一入口：不可用只提示；可用则执行（异常不外泄到客户端回调线程）。 */
    private fun runAction(
        target: Player,
        enabled: Boolean,
        disabledReason: String,
        instanceId: String,
        action: (Player) -> Unit,
    ) {
        if (!target.isOnline) return
        // 枪械对话框 afterAction = CLOSE：点了任何按钮对话框都已经关了，登记随之作废
        GunDialogSessions.forget(target)
        if (!enabled) {
            if (disabledReason.isNotEmpty()) GunText.prompt(target, "<#E08A98>✗ $disabledReason")
            return
        }
        // 回调仍要走主线程：对话框回调可能来自网络线程（不同实现不一样，统一转一次最稳）
        submit(delay = 1, async = false) {
            if (!target.isOnline) return@submit
            val held = target.inventory.itemInMainHand
            if (GunRegistry.gunOf(held) == null) {
                GunText.prompt(target, "<#E08A98>主手已经不是枪械了")
                return@submit
            }
            // 按钮绑定打开对话框时的那把枪（与弹匣对话框一致）：对话框是客户端界面，
            // 打开后主手可能已换成另一把枪，按钮文案 / 可用状态都是按旧枪算的，不能套到新枪上。
            if (instanceId.isNotEmpty() && GunInstance.read(held)?.instanceId != instanceId) {
                GunText.prompt(target, "<#E08A98>主手的枪已更换，请重新打开菜单")
                return@submit
            }
            try {
                action(target)
            } catch (e: Throwable) {
                devLog("[Gun] 对话框按钮执行失败: ${e::class.simpleName}: ${e.message}")
            }
        }
    }

    /** 「关闭」按钮与 ESC（原版 ESC 走 exit_action）都会走到这里。 */
    private fun closeQuietly(player: Player) {
        GunDialogSessions.forget(player)
        try {
            player.closeDialog()
        } catch (e: Throwable) {
            devLog { "[Gun] 关闭对话框失败: ${e::class.simpleName}: ${e.message}" }
        }
    }
}
