package io.github.zzzyyylllty.chotentech.feature.gun

import io.github.zzzyyylllty.chotentech.util.devLog
import io.github.zzzyyylllty.chotentech.util.minimessage.legacyToMiniMessage
import io.github.zzzyyylllty.chotentech.util.minimessage.mmPlainUtil
import io.github.zzzyyylllty.chotentech.feature.gun.item.magazineCapacityLore
import io.github.zzzyyylllty.chotentech.util.minimessage.mmUtil
import net.kyori.adventure.audience.Audience
import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.InventoryHolder
import org.bukkit.inventory.ItemStack
import taboolib.common.platform.function.submit
import taboolib.module.nms.ItemTag
import taboolib.module.nms.getItemTag
import kotlin.math.roundToInt

/**
 * 枪械菜单 / 弹匣菜单的公共标记。
 *
 * [GunAction] 用它判断「玩家开的 GUI 是不是我们自己的」：我们自己的菜单开着时
 * 读条**不能**被打断（弹匣菜单的压弹、退弹就在菜单开着的时候读条），
 * 而任何第三方容器（箱子 / 工作台 / 铁砧……）都必须打断读条。
 *
 * 用接口而不是「按标题匹配」：标题是玩家可见文本，会被其它插件、被颜色代码改，
 * 对象身份骗不了人。
 */
interface CTGunMenuHolder : InventoryHolder

/**
 * 枪械操作菜单（27 格 = 3 行，固定布局）。
 *
 * | 槽 | 内容 |
 * |---|---|
 * | 0 | 预览（枪械外观 + 口径/弹匣/膛内/热量/耐久/故障/模式/配件） |
 * | 2 | 换弹匣 |
 * | 3 | 卸下弹匣 |
 * | 4 | 拉栓 / 退膛 |
 * | 5 | 检视弹仓 |
 * | 6 | 排障 |
 * | 8 | 切换开火模式 |
 * | 13 | 武器改装（P2 只发提示） |
 * | 15 | 检视弹匣 |
 * | 18 | 状态行 |
 * | 20~22 | 热量条 |
 * | 26 | 关闭 |
 *
 * **本菜单不提供压弹 / 退弹**（那是弹匣菜单的事）。
 *
 * **本菜单也没有「出枪」按钮**：出枪是切到枪械时自动触发的
 * （见 [GunListener] 的 `PlayerItemHeldEvent` 分支与 [GunAim.beginDraw]），
 * 手动重播读条只要切走再切回来即可，按钮属于纯冗余入口。
 */
object GunMenu {

    /** 菜单总格数（3 行）。 */
    const val SIZE = 27

    const val SLOT_PREVIEW = 0
    const val SLOT_RELOAD = 2
    const val SLOT_REMOVE_MAG = 3
    const val SLOT_BOLT = 4
    const val SLOT_INSPECT_CHAMBER = 5
    const val SLOT_FIX = 6
    const val SLOT_FIRE_MODE = 8
    const val SLOT_MOD = 13
    const val SLOT_INSPECT_MAG = 15
    const val SLOT_STATUS = 18
    const val SLOT_HEAT_FIRST = 20
    const val SLOT_HEAT_LAST = 22
    const val SLOT_CLOSE = 26

    /** 菜单 Holder（`inventory` 不能叫 `inventory`，会与 [InventoryHolder.getInventory] 的 JVM 签名撞车）。 */
    class Holder : CTGunMenuHolder {
        private var backing: Inventory? = null

        fun attach(inventory: Inventory) {
            backing = inventory
        }

        override fun getInventory(): Inventory = backing
            ?: throw IllegalStateException("GunMenuHolder 尚未绑定背包，说明有人在 attach 之前读取了它")
    }

    // ==================== 打开 / 渲染 ====================

    /**
     * 打开枪械菜单。
     *
     * 优先用**原生对话框**（Paper 1.21.6+）—— 不开背包、不打断读条、按钮带 tooltip；
     * 老服务端自动回退到下面的箱子界面，玩家看到的功能完全一致。
     *
     * 主线程调用；手持不是枪械时只发提示。
     */
    fun open(player: Player) {
        val held = player.inventory.itemInMainHand
        val gun = GunRegistry.gunOf(held)
        if (gun == null) {
            menuActionBar(player, "<#E08A98>主手不是枪械，无法打开武器操作")
            return
        }
        if (GunDialog.open(player)) return
        openChest(player, gun)
    }

    /** 箱子版菜单（老服务端的回退路径，也是对话框不可用时的唯一实现）。 */
    private fun openChest(player: Player, gun: GunData) {
        val holder = Holder()
        val inventory = Bukkit.createInventory(
            holder,
            SIZE,
            mmUtil.deserialize("<gold>武器操作 - ${displayName(player, gun)}</gold>"),
        )
        holder.attach(inventory)
        render(player, inventory)
        player.openInventory(inventory)
        GunMenuListener.onMenuOpened(player, inventory)
    }

    /**
     * 渲染（也用于每 10 tick 的刷新）。
     *
     * 刷新时**不重开**菜单，只是把格子里的按钮按当前状态重画一遍，
     * 所以玩家读条时看到的进度和可用状态都是实时的。
     */
    fun render(player: Player, inventory: Inventory) {
        fillBackground(inventory)

        val held = player.inventory.itemInMainHand
        val gun = GunRegistry.gunOf(held)
        if (gun == null) {
            // 手持物被换掉了：菜单已经没有意义，直接关掉（close 会清掉刷新任务）
            try {
                player.closeInventory()
            } catch (_: Exception) {
            }
            return
        }
        val state = GunInstance.readEnsured(held, gun) ?: return
        val magazine = GunRegistry.mag(state.mag)
        val capacity = magazine?.capacity ?: 0

        // ---------- 0 预览 ----------
        inventory.setItem(SLOT_PREVIEW, previewItem(player, held, gun, state, magazine, capacity))

        // ---------- 按钮（与对话框版共用 [GunButtons] 的同一份定义） ----------
        for (spec in GunButtons.build(player, held, gun, state)) {
            inventory.setItem(
                spec.key.slot,
                button(spec.key.material, spec.label, spec.enabled, spec.lines.map { "<#A9B4C3>$it" }, spec.disabledReason),
            )
        }

        // ---------- 18 状态行 ----------
        inventory.setItem(SLOT_STATUS, statusItem(player, gun, state))

        // ---------- 20~22 热量条 ----------
        drawHeatBar(inventory, gun, state.heat)

        // ---------- 26 关闭 ----------
        inventory.setItem(
            SLOT_CLOSE,
            menuItem(
                Material.BARRIER,
                "<#E08A98>关闭",
                listOf("<#A9B4C3>关闭这个界面"),
            ),
        )
    }

    // ==================== 点击派发 ====================

    /** 处理菜单内的点击（背包区域由监听器统一取消，不会走到这里）。 */
    fun handleClick(player: Player, slot: Int) {
        val held = player.inventory.itemInMainHand
        val gun = GunRegistry.gunOf(held)
        if (gun == null) {
            player.closeInventory()
            return
        }
        if (slot == SLOT_CLOSE) {
            player.closeInventory()
            return
        }
        val key = GunButtonKey.bySlot(slot) ?: return
        val state = GunInstance.readEnsured(held, gun) ?: return
        val spec = GunButtons.build(player, held, gun, state).firstOrNull { it.key == key } ?: return
        if (!spec.enabled) {
            // 与对话框版一致：不可用的按钮只提示原因，不关菜单
            menuActionBar(player, "<#E08A98>✗ ${spec.disabledReason}")
            return
        }
        // 菜单来源显式传给动作（fromMenu = true），不再靠全局标记
        closeThen(player) { GunButtons.perform(key, player, fromMenu = true) }
    }

    // ==================== 渲染小工具 ====================

    private fun fillBackground(inventory: Inventory) {
        val filler = menuItem(Material.GRAY_STAINED_GLASS_PANE, "<#2A3038> </#2A3038>")
        for (slot in 0 until SIZE) {
            inventory.setItem(slot, filler)
        }
    }

    /** 预览：把玩家手里那把枪**原样**放进第 0 格，再补上状态 Lore。 */
    private fun previewItem(
        player: Player,
        held: ItemStack,
        gun: GunData,
        state: GunState,
        magazine: MagData?,
        capacity: Int,
    ): ItemStack {
        val preview = held.clone()
        val meta = preview.itemMeta ?: return preview
        val existing = meta.lore() ?: emptyList()
        val lines = mutableListOf<String>()
        lines += "<#6E7A8C>─────────────────────"
        lines += "<#A9B4C3>口径 <#EFDF8F>${gun.caliber}"
        lines += if (state.mag.isEmpty()) {
            "<#A9B4C3>弹匣 <#6E7A8C>无弹匣"
        } else {
            magazineCapacityLore(capacity)
        }
        lines += "<#A9B4C3>膛内 <#F2F5FA>${if (state.chamber > 0) 1 else 0}<#6E7A8C>/</#6E7A8C><#F2F5FA>1</#F2F5FA>"
        lines += "<#A9B4C3>热量 <#F2F5FA>${heatTierText(gun, state.heat)}" +
            " <#6E7A8C>(${heatPercent(gun, state.heat)}%)"
        lines += "<#A9B4C3>耐久 <#F2F5FA>${GunText.num(state.durability)}" +
            "<#6E7A8C>/</#6E7A8C><#F2F5FA>${GunText.num(AddonManager.effectiveAttributes(gun, held).durability)}</#F2F5FA>" +
            if (state.durability <= 0.0) " <#E08A98>（报废）" else ""
        lines += "<#A9B4C3>故障 <#F2F5FA>${jamText(state)}"
        lines += "<#A9B4C3>射击模式 <#F2F5FA>${GunAction.fireModeName(gun, state.fireMode)}"
        lines += "<#A9B4C3>已装配件 <#F2F5FA>${addonsText(player, held)}"
        lines += "<#A9B4C3>检视精度 <#F2F5FA>${magazine?.ammoInspectionAccuracy ?: 0}"
        lines += "<#6E7A8C>─────────────────────"
        meta.lore(existing + lines.map { mmUtil.deserialize(it) })
        preview.itemMeta = meta
        // 预览只是展示：用不到数量，压到 1 避免显示堆叠数字
        preview.amount = 1
        return preview
    }

    private fun statusItem(player: Player, gun: GunData, state: GunState): ItemStack {
        val lore = mutableListOf<String>()
        val snapshot = GunAction.snapshot(player)
        if (snapshot != null) {
            lore += "<#8FD4A6>进行中：${snapshot.type.label} ${snapshot.percent}%"
        } else {
            lore += "<#8FD4A6>就绪"
        }
        if (state.jam != 0 || state.awaitingRepairBolt) {
            lore += "<#E08A98>故障：${jamText(state)}"
        }
        if (state.durability <= 0.0) {
            lore += "<#E08A98>枪械已报废：只能当钝器近战，无法修理"
        }
        if (state.mag.isEmpty()) {
            lore += "<#DFBD7C>未装弹匣"
        } else if (state.magAmmo.isEmpty() && state.chamber <= 0) {
            lore += "<#DFBD7C>弹匣与膛内都没有子弹"
        }
        lore += "<#6E7A8C>口径 ${gun.caliber} <#6E7A8C>| <#6E7A8C>模式 ${GunAction.fireModeName(gun, state.fireMode)}"
        return menuItem(Material.PAPER, "<gold>状态</gold>", lore)
    }

    /**
     * 热量条：20~22 三格，`RED_STAINED_GLASS_PANE` 的**堆叠数量**就是这一格
     * 承载的热量百分点（每格 33~34 点），空格用浅灰玻璃板占位。
     */
    private fun drawHeatBar(inventory: Inventory, gun: GunData, heat: Double) {
        val percent = heatPercent(gun, heat)
        for (index in 0..(SLOT_HEAT_LAST - SLOT_HEAT_FIRST)) {
            val bandStart = index * 100 / 3
            val bandEnd = (index + 1) * 100 / 3
            val covered = (percent - bandStart).coerceIn(0, bandEnd - bandStart)
            val slot = SLOT_HEAT_FIRST + index
            inventory.setItem(
                slot,
                if (covered > 0) {
                    menuItem(
                        Material.RED_STAINED_GLASS_PANE,
                        "<#E08A98>热量 $percent%",
                        listOf(
                            "<#A9B4C3>档位：<#F2F5FA>${heatTierText(gun, heat)}",
                            "<#A9B4C3>本格承载：<#F2F5FA>$covered%",
                        ),
                        amount = covered,
                    )
                } else {
                    menuItem(
                        Material.LIGHT_GRAY_STAINED_GLASS_PANE,
                        "<#6E7A8C>热量 $percent%",
                        listOf(
                            "<#A9B4C3>档位：<#F2F5FA>${heatTierText(gun, heat)}",
                            "<#6E7A8C>本格未达",
                        ),
                    )
                },
            )
        }
    }

    /** 这把枪的热量容量：枪械自己的 `heatCapacity`，没配（<= 0）时回落到全局容量。 */
    internal fun heatCapacityOf(gun: GunData): Double =
        if (gun.heatCapacity > 0.0) gun.heatCapacity else GunSettings.heat.capacity

    /** 热量档位文案：档位按「占这把枪容量的比例」划分（容量 100 时与旧的绝对值档位等价）。 */
    internal fun heatTierText(gun: GunData, heat: Double): String =
        GunSettings.heatTierText(GunSettings.heatTier(heat, heatCapacityOf(gun)))

    /** 热量百分比（0..100）。**对话框菜单复用**，因此是 internal。 */
    internal fun heatPercent(gun: GunData, heat: Double): Int {
        val capacity = heatCapacityOf(gun)
        if (capacity <= 0.0) return 0
        return ((heat / capacity) * 100.0).roundToInt().coerceIn(0, 100)
    }

    internal fun jamText(state: GunState): String = when {
        state.durability <= 0.0 -> "<#E08A98>已报废"
        state.awaitingRepairBolt -> "<#EFDF8F>待拉栓"
        state.jam >= GunActionConstants.JAM_SEVERE && state.severeInspected ->
            "<#EFDF8F>严重故障（已检视，待排障）"
        state.jam >= GunActionConstants.JAM_SEVERE -> "<#E08A98>严重故障（需先检视弹仓）"
        state.jam == GunActionConstants.JAM_STUCK -> "<#E08A98>卡壳"
        else -> "<#8FD4A6>正常"
    }

    /** 已装配件：直接读 `sertraline_data.gun.addons`（P0 写入的复合标签）。 */
    internal fun addonsText(player: Player, held: ItemStack): String {
        val addons = AddonManager.readAddons(held)
        if (addons.isEmpty()) return "无"
        return addons.entries.joinToString("、") { (slot, addon) ->
            val id = addon.id
            val name = try {
                io.github.zzzyyylllty.chotentech.feature.gun.item.AddonItems.build(id, player, addon.level)
                    ?.itemMeta?.displayName()?.let(mmPlainUtil::serialize)?.trim()?.ifEmpty { id } ?: id
            } catch (e: Exception) {
                devLog { "[Gun] 构建配件预览名失败 (id=$id): ${e.message}" }
                id
            }
            "$slot=$name"
        }
    }

    /** 旧入口（[GunDebugCommand] 等仍在用），统一转发到 [GunText.num]。 */
    internal fun num(value: Double): String = GunText.num(value)

    /**
     * 标题里的枪名：取物品显示名的纯文本，取不到就用 Sertraline ID。
     *
     * 同样要剥掉 [GunNameplate] 写进去的耐久后缀，否则标题会变成
     * `武器操作 - OFN-12手枪 [873/1000]`。
     */
    internal fun displayName(player: Player, gun: GunData): String {
        return try {
            val meta = player.inventory.itemInMainHand.itemMeta
            val component = meta?.displayName()
            if (component != null) {
                val plain = GunNameplate.stripDurabilitySuffix(mmPlainUtil.serialize(component).trim())
                if (plain.isNotEmpty()) return plain
            }
            gun.id
        } catch (_: Exception) {
            gun.id
        }
    }
}

// ==================== 两个菜单共用的小工具 ====================

/** 造一个带 MiniMessage 名称 / Lore 的按钮物品。 */
internal fun menuItem(
    material: Material,
    name: String,
    lore: List<String> = emptyList(),
    amount: Int = 1,
): ItemStack {
    val stack = ItemStack(material, amount.coerceIn(1, 64))
    val meta = stack.itemMeta ?: return stack
    meta.displayName(mmUtil.deserialize(name))
    if (lore.isNotEmpty()) {
        meta.lore(lore.map { mmUtil.deserialize(it) })
    }
    stack.itemMeta = meta
    return stack
}

/**
 * 造一个「可用 / 灰显」按钮：
 * 可用时名称正常 + 「点击执行」；不可用时名称变灰 + 写清不可用原因。
 */
internal fun button(
    material: Material,
    name: String,
    enabled: Boolean,
    enabledLore: List<String>,
    disabledReason: String,
): ItemStack = if (enabled) {
    menuItem(
        material,
        "<#F2F5FA>$name</#F2F5FA>",
        enabledLore + listOf("<#6E7A8C>点击执行"),
    )
} else {
    menuItem(
        material,
        "<#6E7A8C>$name</#6E7A8C>",
        listOf("<#E08A98>✗ $disabledReason"),
    )
}

/**
 * 关掉菜单，**下一 tick** 再执行动作：避免在点击事件里重开/改背包造成的时序问题。
 *
 * 以前这里会给玩家打一个「下一个动作来自菜单」的全局标记，由读条消费；动作在起读条前
 * 提前 return 时标记残留，之后 Q 键换弹会被关菜单误掐。现在菜单来源由动作自己显式传入
 * （见 [GunButtons.perform] 的 `fromMenu`），这里不再有任何跨动作状态。
 */
internal fun closeThen(player: Player, action: () -> Unit) {
    try {
        player.closeInventory()
    } catch (e: Exception) {
        devLog { "[Gun] 关闭菜单失败: ${e.message}" }
    }
    submit(delay = 1, async = false) {
        if (!player.isOnline) return@submit
        try {
            action()
        } catch (e: Exception) {
            devLog { "[Gun] 菜单按钮动作执行失败: ${e::class.simpleName}: ${e.message}" }
        }
    }
}

/** 菜单里的 ActionBar 提示（与 [GunHud] 同一个序列化入口）。 */
internal fun menuActionBar(player: Player, message: String) = GunText.prompt(player, message)

// ==================== 枪械菜单按钮：箱子版与对话框版共用的一份定义 ====================

/**
 * 枪械菜单的按钮种类。
 *
 * [slot] 是箱子版里的格子（与 [GunMenu] 的 `SLOT_*` 常量一致），[material] 是箱子版图标；
 * 对话框版按本枚举的声明顺序排列按钮。
 */
internal enum class GunButtonKey(val slot: Int, val material: Material) {
    RELOAD(GunMenu.SLOT_RELOAD, Material.IRON_HOE),
    REMOVE_MAG(GunMenu.SLOT_REMOVE_MAG, Material.TRIPWIRE_HOOK),
    BOLT(GunMenu.SLOT_BOLT, Material.LEVER),
    INSPECT_CHAMBER(GunMenu.SLOT_INSPECT_CHAMBER, Material.GLASS_PANE),
    FIX(GunMenu.SLOT_FIX, Material.ANVIL),
    FIRE_MODE(GunMenu.SLOT_FIRE_MODE, Material.REPEATER),
    INSPECT_MAG(GunMenu.SLOT_INSPECT_MAG, Material.SPYGLASS),
    MOD(GunMenu.SLOT_MOD, Material.SMITHING_TABLE),
    ;

    companion object {
        fun bySlot(slot: Int): GunButtonKey? = entries.firstOrNull { it.slot == slot }
    }
}

/**
 * 一个按钮的全部展示数据。
 *
 * @property lines 可用时的说明（每行一条，不带底色；箱子版逐行加灰色前缀，对话框版用 `<br>` 拼成 tooltip）
 * @property disabledReason 不可用原因（纯文本，渲染方自己加红色与 ✗）
 */
internal class GunButtonSpec(
    val key: GunButtonKey,
    val label: String,
    val enabled: Boolean,
    val lines: List<String>,
    val disabledReason: String,
)

/**
 * 枪械菜单按钮的**唯一**文案与可用条件来源。
 *
 * 以前 [GunMenu]（箱子版）与 [GunDialog]（对话框版）各抄了一份按钮文案和可用条件，
 * 改一处忘一处，两个界面对同一把枪给出不同的「能不能换弹」判断。
 */
internal object GunButtons {

    fun build(player: Player, held: ItemStack, gun: GunData, state: GunState): List<GunButtonSpec> {
        val reloadCandidate = ReloadService.findReloadCandidate(player, gun)
        val isBroken = state.durability <= 0.0
        val severe = state.jam >= GunActionConstants.JAM_SEVERE
        val severeNeedsInspection = GunMaintenance.severeNeedsInspection(state)
        val hasMag = state.mag.isNotEmpty()
        val canRepairWithBolt = state.awaitingRepairBolt
        val needsFix = GunMaintenance.needsFix(state)
        val capacity = GunRegistry.mag(state.mag)?.capacity ?: 0
        val modes = gun.modes.joinToString(" / ").ifEmpty { "SEMI" }
        return listOf(
            GunButtonSpec(
                GunButtonKey.RELOAD, "换弹匣",
                // 损坏 / 严重故障禁止换弹（与 ReloadService 的 reject 同源）
                enabled = reloadCandidate != null && !isBroken && !severe,
                lines = listOf(
                    "从背包里装上一个匹配口径的弹匣",
                    "当前备选：<#EFDF8F>${reloadCandidate?.mag?.id ?: "无"}" +
                        if (reloadCandidate?.ammoCount == 0) " <#DFBD7C>（空弹匣）" else "",
                ),
                disabledReason = when {
                    isBroken -> "枪械已报废，无法换弹"
                    canRepairWithBolt && severe -> "请先拉栓完成修复"
                    severeNeedsInspection -> "枪械存在严重故障，请先检视弹仓、再排障"
                    severe -> "枪械存在严重故障，请先排障"
                    // 与旧版一致：列出背包里有哪些口径 / 叠堆弹匣等具体原因
                    reloadCandidate == null -> ReloadService.reloadBlockReason(player, gun)
                    else -> "背包里没有可用的 ${gun.caliber} 弹匣"
                },
            ),
            GunButtonSpec(
                GunButtonKey.REMOVE_MAG, "卸下弹匣",
                enabled = hasMag,
                lines = listOf(
                    "把弹匣（含剩余子弹）收回背包",
                    "当前弹匣：<#EFDF8F>${state.mag.ifEmpty { "无" }}",
                ),
                disabledReason = "枪上没有弹匣",
            ),
            GunButtonSpec(
                GunButtonKey.BOLT, if (canRepairWithBolt) "拉栓（排除故障）" else "拉栓 / 退膛",
                enabled = canRepairWithBolt && !isBroken,
                lines = listOf(
                    "完成排障，空膛时尝试上膛",
                    "当前状态：<#EFDF8F>${GunMenu.jamText(state)}",
                ),
                disabledReason = when {
                    isBroken -> "耐久归零，枪械已报废"
                    needsFix -> "请先${GunMaintenance.repairPrerequisite(state)}"
                    else -> "当前无需拉栓"
                },
            ),
            GunButtonSpec(
                GunButtonKey.INSPECT_CHAMBER, "检视弹仓",
                enabled = true,
                lines = listOf(
                    "查看膛内是否有弹与故障状态",
                    "普通卡壳检视完成后即可拉栓",
                    "严重故障须先检视，才可排障",
                    "当前膛内：<#EFDF8F>${if (state.chamber > 0) "有弹" else "空膛"}",
                ),
                disabledReason = "",
            ),
            GunButtonSpec(
                GunButtonKey.FIX, "排障",
                enabled = needsFix && !severeNeedsInspection && !isBroken,
                lines = listOf(
                    "严重故障须先检视弹仓，再排障",
                    "耐久归零的枪械已报废，无法修复",
                    "不消耗材料，读条结束后<#EFDF8F>再拉栓一次<#A9B4C3>即可排除故障",
                ),
                disabledReason = when {
                    isBroken -> "耐久归零，枪械已报废"
                    state.awaitingRepairBolt -> "请拉栓完成修复"
                    severeNeedsInspection -> "请先检视弹仓，再排障"
                    else -> "当前不需要排障"
                },
            ),
            GunButtonSpec(
                GunButtonKey.FIRE_MODE, "切换开火模式",
                enabled = gun.modes.size > 1,
                lines = listOf(
                    "可用模式：<#EFDF8F>$modes",
                    "当前模式：<#EFDF8F>${GunMaintenance.fireModeName(gun, state.fireMode)}",
                ),
                disabledReason = "该枪械只有一种开火模式",
            ),
            GunButtonSpec(
                GunButtonKey.INSPECT_MAG, "检视弹匣",
                enabled = hasMag,
                lines = listOf(
                    "查看弹匣装填情况",
                    if (hasMag) magazineCapacityLore(capacity) else "当前：<#6E7A8C>无弹匣",
                ),
                disabledReason = "枪上没有弹匣",
            ),
            GunButtonSpec(
                GunButtonKey.MOD, "武器改装",
                enabled = true,
                lines = listOf("配件槽：<#EFDF8F>${gun.addonSlots.joinToString(" / ").ifEmpty { "无" }}"),
                disabledReason = "",
            ),
        )
    }

    /**
     * 执行按钮动作（主线程调用）。
     *
     * @param fromMenu 是否由箱子菜单发起：只有这类读条会在关箱子菜单时被回收
     */
    fun perform(key: GunButtonKey, player: Player, fromMenu: Boolean) {
        val held = player.inventory.itemInMainHand
        when (key) {
            GunButtonKey.RELOAD -> ReloadService.reloadStandard(player, held, fromMenu = fromMenu)
            GunButtonKey.REMOVE_MAG -> ReloadService.removeMag(player, held, fromMenu)
            GunButtonKey.BOLT -> GunMaintenance.bolt(player, held, fromMenu)
            GunButtonKey.INSPECT_CHAMBER -> GunMaintenance.inspectChamber(player, held, fromMenu)
            GunButtonKey.FIX -> GunMaintenance.fix(player, held, fromMenu)
            GunButtonKey.FIRE_MODE -> GunMaintenance.cycleFireMode(player, held, fromMenu)
            GunButtonKey.INSPECT_MAG -> GunMaintenance.inspectMag(player, held, fromMenu)
            GunButtonKey.MOD -> ModMenu.open(player)
        }
    }
}
