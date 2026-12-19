package io.github.zzzyyylllty.chotentech.feature.gun

import io.github.zzzyyylllty.chotentech.feature.gun.GunAction.ActionType
import io.github.zzzyyylllty.chotentech.feature.gun.GunInventoryUtil.HandBack
import io.github.zzzyyylllty.chotentech.util.devLog
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack
import java.util.concurrent.ConcurrentHashMap
import java.util.UUID

/**
 * 压弹 / 退弹 / 批量链 / 检视弹匣物品（从 [GunAction] 拆出）。
 *
 * ### 回调约定
 * 单发动作 [insertRound] / [removeRound] 起读条成功后，**恰好**会回调下面两者之一：
 * - `onDone`：这一发正常结算；
 * - `onStopped`：结算失败（弹匣被换 / 背包没子弹 / 交付失败……）或读条被**中断**。
 *
 * 被新动作顶掉或被 [TimedActionRunner.cancel] 静默取消时同样回调 `onStopped`
 * （[TimedActionRunner.cancel] 会调 `onAbort`），所以 `onStopped` 里不能假设「读条已失败、玩家看过提示」。
 * 起读条前的校验失败直接返回 false，也不回调。
 *
 * ### 叠堆弹匣
 * 所有改弹匣 NBT 的路径在 `amount != 1` 时拒绝：给一整堆弹匣压一发，NBT 改的是整堆，
 * 退一发则是整堆共享同一份弹药列表 —— 复制 / 吞物都由此而来。
 */
object MagLoadingService {

    /** 缺省耗时来源（没手持枪械时，压弹 / 退弹 / 检视按 [UsageTimes] 的默认值算）。 */
    private val DEFAULT_USAGE = UsageTimes()

    /** 批量压弹 / 退弹的「代次」，代次失配即停止链式循环。 */
    private val bulkTokens = ConcurrentHashMap<UUID, Long>()

    /** 代次自增序号（只在主线程自增，无需原子）。 */
    private var bulkSeq: Long = 0L

    // ==================== 检视弹匣物品 ====================

    /**
     * 检视一个弹匣物品要多久：`mag.ammoInspectionTime`，没配置时回落到 [UsageTimes.inspectMag] 的默认值。
     *
     * 菜单 / 对话框上显示的「检视耗时」也取这里（以前那两处写死 2.0，和实际读条时长对不上）。
     */
    fun inspectSeconds(mag: MagData): Double =
        mag.ammoInspectionTime.takeIf { it > 0.0 } ?: DEFAULT_USAGE.inspectMag

    /**
     * 检视**手里这个弹匣物品**（弹匣菜单用；与枪械菜单的检视共用
     * [MagazineCore.inspectionCountText] 的判定，所以两处读数规则完全一致）。
     */
    fun inspectMagItem(player: Player, magItem: ItemStack, fromMenu: Boolean = false) {
        val mag = GunRegistry.magOf(magItem) ?: return
        TimedActionRunner.start(
            player = player,
            seconds = inspectSeconds(mag),
            onFinish = { finishInspectMagItem(player, mag.id) },
            type = ActionType.INSPECT_MAG,
            fromMenu = fromMenu,
        )
    }

    private fun finishInspectMagItem(player: Player, magId: String) {
        val target = GunInventoryUtil.resolveHeldMag(player)
        if (target == null) {
            GunText.prompt(player, "<#E08A98>弹匣已经不在主手了")
            return
        }
        if (GunRegistry.magOf(target)?.id != magId) return
        val state = GunStateManager.heldGunSnapshot(player)?.gunState?.jam?.let { it > 0 } ?: false
        GunHud.showMagazineInspection(player, GunRegistry.magOf(target), MagazineCore.readAmmo(target), fault = state)
        GunHud.update(player)
    }

    // ==================== 单发压弹 / 退弹 ====================

    /**
     * 绑定主手弹匣：拒绝叠堆，生成并写盘身份。
     *
     * @return 写盘确认后的实例身份；失败时已发提示并返回 null
     */
    private fun bindHeldMag(player: Player, magItem: ItemStack): String? {
        if (magItem.amount != 1) {
            GunText.prompt(player, GunInventoryUtil.STACKED_MAG_MESSAGE)
            return null
        }
        // ensureMagIdentity 会把 magItem **写进主手槽位**：传进来的若不是主手那只
        // （公开入口 GunAction.insertRound 等接受任意物品），就等于把它复制一份盖掉主手物品。
        if (player.inventory.itemInMainHand != magItem) {
            GunText.prompt(player, "<#E08A98>弹匣已经不在主手了")
            return null
        }
        val id = GunInventoryUtil.ensureMagIdentity(player, player.inventory.heldItemSlot, magItem)
        if (id == null) GunText.prompt(player, "<#E08A98>弹匣身份写入失败，操作已取消")
        return id
    }

    /**
     * 结算前复核主手还是起读条时那只弹匣（严格身份：非空且相等，并且仍是单个）。
     *
     * @return 通过时返回主手弹匣，否则已发提示并返回 null
     */
    private fun requireHeldMag(player: Player, magId: String, instanceId: String, label: String): ItemStack? {
        val target = GunInventoryUtil.resolveHeldMag(player)
        if (target == null) {
            GunText.prompt(player, "<#E08A98>弹匣已经不在主手了")
            return null
        }
        if (target.amount != 1) {
            GunText.prompt(player, GunInventoryUtil.STACKED_MAG_MESSAGE)
            return null
        }
        if (GunRegistry.magOf(target)?.id != magId ||
            instanceId.isEmpty() || MagazineCore.instanceIdOrNull(target) != instanceId
        ) {
            GunText.prompt(player, "<#E08A98>弹匣已被替换，${label}已取消")
            return null
        }
        return target
    }

    /**
     * 压一发子弹进弹匣。
     *
     * 时长见 [ammoMoveDuration]。回调约定见类文档。
     *
     * @return false 表示前置校验就没过（没读条）
     */
    fun insertRound(
        player: Player,
        magItem: ItemStack,
        ammoId: String,
        onDone: (() -> Unit)? = null,
        onStopped: (() -> Unit)? = null,
        fromMenu: Boolean = false,
    ): Boolean {
        val mag = GunRegistry.magOf(magItem) ?: run {
            GunText.prompt(player, "<#E08A98>这不是一个可识别的弹匣")
            return false
        }
        val ammo = GunRegistry.ammo(ammoId) ?: run {
            GunText.prompt(player, "<#E08A98>未知子弹：$ammoId")
            return false
        }
        if (!ammo.caliber.equals(mag.caliber, ignoreCase = true)) {
            GunText.prompt(
                player,
                "<#E08A98>口径不匹配（弹匣 <#EFDF8F>${mag.caliber}</#EFDF8F><#E08A98> / " +
                    "子弹 <#EFDF8F>${ammo.caliber}</#EFDF8F><#E08A98>）"
            )
            return false
        }
        val capacity = mag.capacity.coerceAtLeast(0)
        if (capacity <= 0) {
            GunText.prompt(player, "<#E08A98>这个弹匣没有容量")
            return false
        }
        if (MagazineCore.readAmmo(magItem).size >= capacity) {
            GunText.prompt(player, "<#DFBD7C>弹匣已满")
            return false
        }
        if (GunInventoryUtil.countAmmo(player, ammoId) <= 0) {
            GunText.prompt(player, "<#E08A98>背包里没有 <#EFDF8F>$ammoId</#EFDF8F><#E08A98> 了")
            return false
        }
        val seconds = ammoMoveDuration(player, mag, insert = true)
        // 必须在起读条前绑定：起读条时 TimedActionRunner 记录的起始身份要包含它
        val boundIdentity = bindHeldMag(player, magItem) ?: return false
        return TimedActionRunner.start(
            player = player,
            seconds = seconds,
            onFinish = {
                if (finishInsertRound(player, mag.id, boundIdentity, ammoId, capacity)) onDone?.invoke()
                else onStopped?.invoke()
            },
            type = ActionType.INSERT_AMMO,
            fromMenu = fromMenu,
            onAbort = onStopped,
        )
    }

    /**
     * 压弹结算。
     *
     * @param magInstanceId 起读条时那个弹匣的实例身份（严格比较）。只比 `mag.id` 不够：
     *   玩家有两个同型号弹匣时，读条期间把主手换成另一个也会通过校验，子弹就进了别的弹匣。
     */
    private fun finishInsertRound(
        player: Player,
        magId: String,
        magInstanceId: String,
        ammoId: String,
        capacity: Int,
    ): Boolean {
        val target = requireHeldMag(player, magId, magInstanceId, "压弹") ?: return false
        if (MagazineCore.readAmmo(target).size >= capacity) return false

        if (!MagazineCore.push(target, ammoId, capacity)) {
            GunText.prompt(player, "<#DFBD7C>弹匣已满")
            return false
        }
        if (!GunInventoryUtil.consumeAmmo(player, ammoId, 1)) {
            // 扣不到子弹就把刚压进去的那发退回来，绝不让玩家凭空丢子弹
            val rolledBack = MagazineCore.pop(target)
            if (rolledBack != ammoId) devLog { "[Gun] 压弹失败后回滚子弹失败 (id=$ammoId)" }
            GunInventoryUtil.writeBackMainHand(player, target, "压弹回滚")
            GunText.prompt(player, "<#E08A98>背包里没有 <#EFDF8F>$ammoId</#EFDF8F><#E08A98> 了")
            return false
        }
        GunInventoryUtil.writeBackMainHand(player, target, "压弹")
        val now = MagazineCore.readAmmo(target).size
        GunText.prompt(player, "<#8FD4A6>压入一发 <#EFDF8F>$ammoId <#A9B4C3>| <#F2F5FA>$now/$capacity")
        GunHud.update(player)
        return true
    }

    /**
     * 从弹匣退一发子弹给玩家（背包满则掉地，无拾取冷却）。回调约定见类文档。
     *
     * @return false 表示前置校验就没过（没读条）
     */
    fun removeRound(
        player: Player,
        magItem: ItemStack,
        onDone: (() -> Unit)? = null,
        onStopped: (() -> Unit)? = null,
        fromMenu: Boolean = false,
    ): Boolean {
        val mag = GunRegistry.magOf(magItem) ?: run {
            GunText.prompt(player, "<#E08A98>这不是一个可识别的弹匣")
            return false
        }
        if (MagazineCore.readAmmo(magItem).isEmpty()) {
            GunText.prompt(player, "<#DFBD7C>弹匣已经空了")
            return false
        }
        val seconds = ammoMoveDuration(player, mag, insert = false)
        val instanceId = bindHeldMag(player, magItem) ?: return false
        return TimedActionRunner.start(
            player = player,
            seconds = seconds,
            onFinish = {
                if (finishRemoveRound(player, mag.id, instanceId)) onDone?.invoke()
                else onStopped?.invoke()
            },
            type = ActionType.REMOVE_AMMO,
            fromMenu = fromMenu,
            onAbort = onStopped,
        )
    }

    /**
     * 退弹结算。
     *
     * @return true 表示可以继续批量链；子弹交付彻底失败（[HandBack.FAILED]）时返回 false，
     *   否则批量退弹会一发接一发地把子弹退进「交付失败」里。
     */
    private fun finishRemoveRound(player: Player, magId: String, instanceId: String): Boolean {
        val target = requireHeldMag(player, magId, instanceId, "退弹") ?: return false
        val before = MagazineCore.readAmmo(target)
        val ammoId = before.lastOrNull() ?: run {
            GunText.prompt(player, "<#DFBD7C>弹匣已经空了")
            return false
        }
        // 子弹物品必须先构建成功，失败时不能 pop。
        val item = GunInventoryUtil.buildAmmoItem(player, ammoId)
        if (item == null) {
            // 弹种配置已被删除、物品也造不出来：这一发在世界上不存在对应物品，留在弹匣里只会让
            // 这只弹匣永远退不出弹、也换不上枪（换弹会拒绝含无效弹药的弹匣）。直接移除，不交付任何东西。
            if (GunRegistry.ammo(ammoId) == null) return discardInvalidRound(player, target, before, magId, ammoId)
            GunText.prompt(player, "<#E08A98>子弹物品构建失败，退弹已取消")
            return false
        }
        val popped = MagazineCore.pop(target)
        if (popped == null) {
            GunText.prompt(player, "<#DFBD7C>弹匣已经空了")
            return false
        }
        if (MagazineCore.readAmmo(target) != before.dropLast(1)) {
            // MagazineCore 会吞 NBT 异常；未确认扣减前绝不能交付构建出的子弹。
            val restored = MagazineCore.writeAmmo(target, before) && MagazineCore.readAmmo(target) == before
            if (!restored) {
                devLog { "[Gun][ERROR] 退弹提交失败且无法恢复弹匣内容 (mag=$magId, ammo=$ammoId)" }
                GunText.prompt(player, "<#E08A98>退弹失败且弹匣恢复异常，请检查弹匣")
            } else {
                GunText.prompt(player, "<#E08A98>弹匣写入失败，退弹已取消")
            }
            return false
        }
        // 先把扣减后的弹匣写回主手，再交付子弹：注意子弹一旦交付就有了归属，
        // 绝不能再压回弹匣，否则就是「地上一个 + 弹匣里一个」的复制。
        GunInventoryUtil.writeBackMainHand(player, target, "退弹")
        val handBack = GunInventoryUtil.giveBack(player, item)
        GunHud.update(player)
        when (handBack) {
            HandBack.BAGGED -> {
                val now = MagazineCore.readAmmo(target).size
                val capacity = MagazineCore.capacity(target)
                GunText.prompt(player, "<#8FD4A6>退出一发 <#EFDF8F>$ammoId <#A9B4C3>| <#F2F5FA>$now/$capacity")
            }

            HandBack.OVERFLOWED -> GunText.prompt(
                player,
                "<#DFBD7C>背包已满，这发 <#EFDF8F>$ammoId</#EFDF8F><#DFBD7C> 掉在了脚下",
            )

            HandBack.FAILED -> {
                devLog { "[Gun] 退弹交付失败 (mag=$magId, ammo=$ammoId)" }
                GunText.prompt(player, "<#E08A98>这发 <#EFDF8F>$ammoId</#EFDF8F><#E08A98> 交付失败，请检查物品栏")
                return false
            }
        }
        return true
    }

    /** 移除末位一发已失效的弹药（不交付物品），并回读确认。 */
    private fun discardInvalidRound(
        player: Player,
        target: ItemStack,
        before: List<String>,
        magId: String,
        ammoId: String,
    ): Boolean {
        val expected = before.dropLast(1)
        if (!MagazineCore.writeAmmo(target, expected) || MagazineCore.readAmmo(target) != expected) {
            GunText.prompt(player, "<#E08A98>弹匣写入失败，退弹已取消")
            return false
        }
        GunInventoryUtil.writeBackMainHand(player, target, "移除失效弹药")
        devLog { "[Gun] 弹匣内失效弹药已移除 (mag=$magId, ammo=$ammoId)" }
        GunText.prompt(player, "<#DFBD7C>弹种 <#EFDF8F>$ammoId</#EFDF8F><#DFBD7C> 已失效，已从弹匣中移除")
        GunHud.update(player)
        return true
    }

    /**
     * 压弹 / 退弹的时长（两者共用同一套 ME / loadingSpeed 修正）：
     * `base * loadingSpeedFactor * (1 + (1 - MEratio) * AMMO_MOVE_ME_PENALTY)`。
     */
    private fun ammoMoveDuration(player: Player, mag: MagData, insert: Boolean): Double {
        // 耗时属于弹匣本身：压弹时主手一定是弹匣，以前读「主手的枪」永远读不到、恒为缺省值
        val base = if (insert) mag.insertAmmo else mag.removeAmmo
        val ratio = ReloadService.meRatio(player, null, mag)
        return base.coerceAtLeast(0.0) * ReloadService.loadingSpeedFactor(mag) *
            (1.0 + (1.0 - ratio) * GunActionConstants.AMMO_MOVE_ME_PENALTY)
    }

    // ==================== 批量压弹 / 退弹 ====================

    /**
     * 批量压入：从背包里找到第一种匹配口径的子弹，然后**链式**调用 [insertRound]
     * 直到「弹匣满」或「子弹用完」。
     *
     * 链式而不是一个长读条，是为了让「每一步都可打断」：打断的步不会结算、也不会继续循环，
     * 但会回调 [onStopped]。
     *
     * @param onStopped 批量链**结束时**回调一次（满 / 没子弹 / 结算失败 / 被中断都算）；对话框靠它刷新数字
     * @return false 表示一发都压不了（没子弹 / 弹匣满 / 叠堆）
     */
    fun bulkInsert(
        player: Player,
        magItem: ItemStack,
        onStopped: (() -> Unit)? = null,
        fromMenu: Boolean = false,
    ): Boolean {
        val mag = GunRegistry.magOf(magItem) ?: return false
        if (magItem.amount != 1) {
            GunText.prompt(player, GunInventoryUtil.STACKED_MAG_MESSAGE)
            return false
        }
        val capacity = mag.capacity.coerceAtLeast(0)
        if (capacity <= 0) {
            GunText.prompt(player, "<#E08A98>这个弹匣没有容量")
            return false
        }
        val ammoId = GunInventoryUtil.firstMatchingAmmo(player, mag) ?: run {
            GunText.prompt(player, "<#E08A98>背包里没有匹配 <#EFDF8F>${mag.caliber}</#EFDF8F><#E08A98> 的子弹")
            return false
        }
        // 已在读条时直接拒绝：先换代次再被拒，会把正在跑的旧链也一起掐断
        if (TimedActionRunner.isBusy(player)) {
            GunText.prompt(player, "<#E08A98>正在进行其它动作，请等它完成")
            return false
        }
        val token = nextBulkToken(player)
        stepBulkInsert(player, ammoId, capacity, token, onStopped, fromMenu)
        return true
    }

    private fun stepBulkInsert(
        player: Player,
        ammoId: String,
        capacity: Int,
        token: Long,
        onStopped: (() -> Unit)?,
        fromMenu: Boolean,
    ) {
        val stop: () -> Unit = {
            stopBulk(player, token)
            onStopped?.invoke()
        }
        if (!player.isOnline || bulkTokens[player.uniqueId] != token) {
            onStopped?.invoke()
            return
        }
        val target = GunInventoryUtil.resolveHeldMag(player) ?: run {
            stop()
            return
        }
        if (MagazineCore.readAmmo(target).size >= capacity) {
            GunText.prompt(player, "<#DFBD7C>弹匣已满")
            stop()
            return
        }
        if (GunInventoryUtil.countAmmo(player, ammoId) <= 0) {
            // 「压满」的链式循环以前锁定第一种子弹：它一用完就报「子弹已用完」并停下，
            // 哪怕背包里还有同口径的另一种子弹（FMJ 打完但 AP 还有）。
            // 这里在每一步都重新问一次「现在还有哪种匹配的子弹」，换弹种继续压。
            val next = GunRegistry.magOf(target)?.let { GunInventoryUtil.firstMatchingAmmo(player, it) }
            if (next != null && next != ammoId) {
                stepBulkInsert(player, next, capacity, token, onStopped, fromMenu)
                return
            }
            GunText.prompt(player, "<#E08A98>子弹已用完")
            stop()
            return
        }
        // 对话框连读期间续上「对话框开着」的登记，避免长链跑过登记有效期
        GunDialogSessions.touch(player)
        val started = insertRound(
            player, target, ammoId,
            onDone = { stepBulkInsert(player, ammoId, capacity, token, onStopped, fromMenu) },
            onStopped = stop,
            fromMenu = fromMenu,
        )
        // 起读条时会 cancel 旧动作及旧 token；本步成功启动后恢复当前代次。
        if (started && player.isOnline) bulkTokens[player.uniqueId] = token else stop()
    }

    /** 批量退出：链式调用 [removeRound] 直到弹匣空。 */
    fun bulkRemove(
        player: Player,
        magItem: ItemStack,
        onStopped: (() -> Unit)? = null,
        fromMenu: Boolean = false,
    ): Boolean {
        val mag = GunRegistry.magOf(magItem) ?: return false
        if (magItem.amount != 1) {
            GunText.prompt(player, GunInventoryUtil.STACKED_MAG_MESSAGE)
            return false
        }
        if (MagazineCore.readAmmo(magItem).isEmpty()) {
            GunText.prompt(player, "<#DFBD7C>弹匣已经空了")
            return false
        }
        if (TimedActionRunner.isBusy(player)) {
            GunText.prompt(player, "<#E08A98>正在进行其它动作，请等它完成")
            return false
        }
        // 链头就绑定身份：之后每一步都要求是同一只弹匣
        val instanceId = bindHeldMag(player, magItem) ?: return false
        val token = nextBulkToken(player)
        stepBulkRemove(player, mag.id, instanceId, token, onStopped, fromMenu)
        return true
    }

    private fun stepBulkRemove(
        player: Player,
        magId: String,
        instanceId: String,
        token: Long,
        onStopped: (() -> Unit)?,
        fromMenu: Boolean,
    ) {
        val stop: () -> Unit = {
            stopBulk(player, token)
            onStopped?.invoke()
        }
        if (!player.isOnline || bulkTokens[player.uniqueId] != token) {
            onStopped?.invoke()
            return
        }
        val target = GunInventoryUtil.resolveHeldMag(player) ?: run {
            stop()
            return
        }
        if (GunRegistry.magOf(target)?.id != magId || MagazineCore.instanceIdOrNull(target) != instanceId ||
            MagazineCore.readAmmo(target).isEmpty()
        ) {
            stop()
            return
        }
        GunDialogSessions.touch(player)
        val started = removeRound(
            player, target,
            onDone = { stepBulkRemove(player, magId, instanceId, token, onStopped, fromMenu) },
            onStopped = stop,
            fromMenu = fromMenu,
        )
        if (started && player.isOnline) bulkTokens[player.uniqueId] = token else stop()
    }

    /** 终止批量循环（关菜单 / 切模式 / 新动作顶掉旧动作时调用）。 */
    fun cancelBulk(player: Player) {
        bulkTokens.remove(player.uniqueId)
    }

    /** 全服终止批量循环（关服 / 卸载）。 */
    internal fun cancelAllBulk() {
        bulkTokens.clear()
    }

    /** 只停掉**自己这一代**：避免旧链的收尾误删新链刚登记的代次。 */
    private fun stopBulk(player: Player, token: Long) {
        bulkTokens.remove(player.uniqueId, token)
    }

    private fun nextBulkToken(player: Player): Long {
        val next = ++bulkSeq
        bulkTokens[player.uniqueId] = next
        return next
    }
}
