package io.github.zzzyyylllty.chotentech.feature.gun

import io.github.zzzyyylllty.chotentech.feature.gun.GunAction.ActionType
import io.github.zzzyyylllty.chotentech.feature.gun.GunActionConstants.JAM_SEVERE
import io.github.zzzyyylllty.chotentech.feature.gun.GunInventoryUtil.HandBack
import io.github.zzzyyylllty.chotentech.util.devLog
import io.github.zzzyyylllty.chotentech.util.minimessage.mmUtil
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack

/**
 * 快捷栏 / 背包里的一个候选弹匣（[ReloadService.findReloadCandidate] 的返回值，菜单预览要用到 [mag] 的 id）。
 *
 * @property instanceId 弹匣实例身份。扫描阶段是**只读**结果（可能为空）；
 *   真正起读条前由 [ReloadService] 生成并写盘后替换成非空值，结算时严格比较。
 */
data class MagCandidate(
    val slot: Int,
    val mag: MagData,
    val ammoCount: Int,
    val instanceId: String,
    val ammoSnapshot: List<String>,
)

/**
 * 换弹 / 卸弹匣（从 [GunAction] 拆出）。
 *
 * ### 塔科夫 +1（膛内那发）
 * 换弹结算时：
 * - 新弹匣**非空**且 `chamber >= 1` → 弹匣一发不少，膛内仍为 1；
 * - 新弹匣**非空**且 `chamber == 0` → 弹匣移除末位并 `chamber = 1`（这一发被推进膛）；
 * - 新弹匣**为空** → 膛内保持原状，只提示「空弹匣」。
 *
 * ### 弹匣身份
 * 候选弹匣在**起读条前**就生成并写盘实例身份（[GunInventoryUtil.ensureMagIdentity]），
 * 结算时用只读的 [MagazineCore.instanceIdOrNull] 严格比较。以前扫描用只读、结算用「没有就生成」，
 * 新弹匣第一次换弹时结算现场生成了一个新 UUID，与扫描时的空串对不上，必定失败。
 */
object ReloadService {

    // ==================== 候选弹匣 ====================

    /**
     * 在背包里找匹配弹匣：快捷栏 0..8 优先，其次主背包 9..35。
     *
     * 护甲槽（36..39）与副手槽（40）**不在**扫描范围内，见 [GunInventorySlots.storageSlots]。
     * 排序依次为：**有没有子弹** → 是否在快捷栏 → 子弹数降序 → `machineEfficiency` 降序 → 槽位靠前。
     *
     * 只有空弹匣可用时也允许换匣。有弹的候选优先，以免快捷栏里的空匣盖过背包里的有弹匣。
     *
     * 叠堆弹匣（amount != 1）不作为候选：换弹会把整堆当成一只删掉（吞物）。
     * 内含无效 / 口径不符弹药的弹匣也不作为候选：结算时 [performReload] 必定拒绝它，
     * 以前它照样参与排序 —— 只要它排第一（比如在快捷栏），背包里其它好弹匣永远轮不到，Q 永远失败。
     * 这里是扫描路径（菜单开着时每 10 tick 跑一遍），身份只读、绝不写盘。
     */
    fun findReloadCandidate(player: Player, gun: GunData): MagCandidate? {
        val handSlot = player.inventory.heldItemSlot
        val candidates = GunInventoryUtil.storageStacks(player).mapNotNull { (slot, item) ->
            if (slot == handSlot || item.amount != 1) return@mapNotNull null
            val mag = GunRegistry.magOf(item) ?: return@mapNotNull null
            if (!mag.caliber.equals(gun.caliber, ignoreCase = true)) return@mapNotNull null
            val ammoSnapshot = MagazineCore.readAmmo(item).toList()
            MagCandidate(
                slot = slot,
                mag = mag,
                ammoCount = ammoSnapshot.size,
                instanceId = MagazineCore.instanceIdOrNull(item).orEmpty(),
                ammoSnapshot = ammoSnapshot,
            )
        }.filter { ammoValidFor(gun, it.ammoSnapshot) }.toList()
        return candidates.sortedWith(
            compareByDescending<MagCandidate> { it.ammoCount > 0 }
                .thenByDescending { it.slot < 9 }
                .thenByDescending { it.ammoCount }
                .thenByDescending { it.mag.machineEfficiency }
                .thenBy { it.slot }
        ).firstOrNull()
    }

    /** 弹匣里的每一发都已注册且与枪口径一致（与 [performReload] 的结算校验同源）。 */
    private fun ammoValidFor(gun: GunData, ammo: List<String>): Boolean = ammo.all { ammoId ->
        val data = GunRegistry.ammo(ammoId)
        data != null && data.caliber.equals(gun.caliber, ignoreCase = true)
    }

    /**
     * 去掉配置已被删除的弹种（旧版子弹）：它们造不出物品、也打不出去，按「空」处理。
     *
     * 以前卸匣 / 换弹遇到这种子弹会整体取消，这把枪就永远卡着那只旧弹匣。
     * 只丢「注册表里查不到」的弹种；已注册但物品构建失败的仍按失败处理，避免误吞。
     *
     * @return 保留的弹种列表 与 丢弃的发数
     */
    private fun dropObsoleteAmmo(ammo: List<String>): Pair<List<String>, Int> {
        val kept = ammo.filter { GunRegistry.ammo(it) != null }
        return kept to (ammo.size - kept.size)
    }

    /** 走聊天栏而不是副标题：副标题会被紧随其后的「换弹完成 / 已卸下」顶掉。 */
    private fun obsoleteNotice(player: Player, count: Int) {
        if (count <= 0) return
        try {
            player.sendMessage(mmUtil.deserialize("<#DFBD7C>匣内 <#EFDF8F>$count</#EFDF8F><#DFBD7C> 发子弹的配置已失效，已按空处理"))
        } catch (e: Exception) {
            devLog { "[Gun] 发送提示失败: ${e.message}" }
        }
    }

    /**
     * 换弹失败时给玩家的**具体**原因（Q 没反应时最容易一头雾水）。
     *
     * 扫描范围必须与 [findReloadCandidate] 一致：否则弹匣只放在护甲槽时会提示
     * 「背包里有 XX 口径弹匣」，而换弹实际上永远不会用它。
     */
    fun reloadBlockReason(player: Player, gun: GunData): String {
        val calibers = HashSet<String>()
        var stackedMatching = false
        var invalidMatching = false
        val handSlot = player.inventory.heldItemSlot
        for ((slot, item) in GunInventoryUtil.storageStacks(player)) {
            if (slot == handSlot) continue
            val mag = GunRegistry.magOf(item) ?: continue
            calibers += mag.caliber
            if (!mag.caliber.equals(gun.caliber, ignoreCase = true)) continue
            if (item.amount != 1) {
                stackedMatching = true
            } else if (!ammoValidFor(gun, MagazineCore.readAmmo(item))) {
                invalidMatching = true
            }
        }
        if (stackedMatching) return GunInventoryUtil.STACKED_MAG_MESSAGE
        if (invalidMatching) {
            return "<#E08A98>背包里的 ${gun.caliber} 弹匣内含无效或口径不符的弹药 <#A9B4C3>| <#EFDF8F>先在弹匣菜单里退弹"
        }
        if (calibers.isEmpty()) {
            return "<#E08A98>背包里没有弹匣 <#A9B4C3>| <#EFDF8F>需要 ${gun.caliber} 口径"
        }
        return "<#E08A98>没有 ${gun.caliber} 口径的弹匣 <#A9B4C3>| <#EFDF8F>背包里有：${calibers.joinToString("、")}"
    }

    // ==================== 耗时 ====================

    /**
     * 换弹时长：`usage.reload * (基数 - 斜率*MEratio) * loadingSpeedFactor`（常量见 [GunActionConstants]）。
     *
     * 枪上没有弹匣时只有「插入」一步，基数改用 `usage.insertMag`（快速与否没有区别：没有旧匣可丢）。
     */
    private fun reloadDuration(player: Player, gun: GunData, mag: MagData, fast: Boolean, hasMag: Boolean): Double {
        val base = when {
            !hasMag -> gun.usage.insertMag
            fast -> gun.usage.reloadFast
            else -> gun.usage.reload
        }
        val meFactor = GunActionConstants.RELOAD_ME_BASE - GunActionConstants.RELOAD_ME_SLOPE * meRatio(player, gun, mag)
        return base.coerceAtLeast(0.0) * meFactor * loadingSpeedFactor(mag)
    }

    /** 人机功效比（枪 + 护甲 + 弹匣），换弹 / 压弹 / 退弹共用。 */
    internal fun meRatio(player: Player, gun: GunData?, mag: MagData): Double {
        val effectiveMe = gun?.let {
            // 带 player：层级环境会改人机功效，换弹/拉栓耗时应当跟着环境走。
            AddonManager.effectiveAttributes(it, player.inventory.itemInMainHand, player).machineEfficiency
        } ?: GunActionConstants.ME_FULL
        val gunMe = (effectiveMe + ArmorManager.totalMachineEfficiencyModifier(player))
            .coerceIn(0.0, GunActionConstants.ME_FULL)
        return ((gunMe + mag.machineEfficiency) / GunActionConstants.ME_FULL)
            .coerceIn(0.0, GunActionConstants.ME_RATIO_MAX)
    }

    /** 弹匣 `loadingSpeed` 带来的耗时系数。 */
    internal fun loadingSpeedFactor(mag: MagData): Double =
        (1.0 - mag.loadingSpeed * GunActionConstants.LOADING_SPEED_STEP)
            .coerceIn(GunActionConstants.LOADING_FACTOR_MIN, GunActionConstants.LOADING_FACTOR_MAX)

    // ==================== 换弹 ====================

    /**
     * 标准换弹（Q）。
     *
     * @param instant 仅调试命令 `/ctt gun reload` 使用：跳过读条，直接结算
     * @param fromMenu 是否由箱子菜单按钮发起
     */
    fun reloadStandard(player: Player, held: ItemStack, instant: Boolean = false, fromMenu: Boolean = false) {
        startReload(player, held, fast = false, instant = instant, fromMenu = fromMenu)
    }

    /**
     * 快速换弹（SHIFT+Q）：旧弹匣**直接丢在脚下**并打上拾取冷却。
     *
     * `mag.allowFastReload == false` 时回落到 [reloadStandard] 并提示。
     */
    fun reloadFast(player: Player, held: ItemStack, fromMenu: Boolean = false) {
        startReload(player, held, fast = true, instant = false, fromMenu = fromMenu)
    }

    private fun startReload(player: Player, held: ItemStack, fast: Boolean, instant: Boolean, fromMenu: Boolean) {
        val gun = GunRegistry.gunOf(held) ?: return
        val initialState = GunInstance.readEnsured(held, gun) ?: return

        val scanned = findReloadCandidate(player, gun)
        if (scanned == null) {
            GunText.prompt(player, reloadBlockReason(player, gun))
            return
        }
        if (fast && !scanned.mag.allowFastReload) {
            GunText.prompt(player, "<#DFBD7C>这个弹匣不支持快速换弹，改用标准换弹")
            startReload(player, held, fast = false, instant = instant, fromMenu = fromMenu)
            return
        }
        // 起读条前把候选弹匣的身份生成并写盘：结算时只读比较，规则与扫描一致。
        val slotItem = try {
            player.inventory.getItem(scanned.slot)
        } catch (_: Exception) {
            null
        }
        val boundId = slotItem?.let { GunInventoryUtil.ensureMagIdentity(player, scanned.slot, it) }
        if (boundId == null) {
            GunText.prompt(
                player,
                if (slotItem != null && slotItem.amount != 1) GunInventoryUtil.STACKED_MAG_MESSAGE
                else "<#E08A98>弹匣身份写入失败，换弹已取消",
            )
            return
        }
        val candidate = scanned.copy(instanceId = boundId)

        val finish = { performReload(player, gun, initialState.instanceId, candidate, fast) }
        if (instant) {
            finish()
            return
        }
        TimedActionRunner.start(
            player = player,
            seconds = reloadDuration(player, gun, candidate.mag, fast, hasMag = initialState.mag.isNotEmpty()),
            onFinish = { finish() },
            type = if (fast) ActionType.RELOAD_FAST else ActionType.RELOAD,
            reject = { reloadReject(player, gun) },
            fromMenu = fromMenu,
            incomingMagazine = candidate.mag.id,
        )
    }

    private fun reloadReject(player: Player, gun: GunData): String? {
        val held = player.inventory.itemInMainHand
        if (GunRegistry.gunOf(held)?.id != gun.id) return "<#E08A98>主手已经不是这把枪了"
        val state = GunInstance.read(held) ?: return "<#E08A98>枪械数据丢失，无法换弹"
        return brokenReason(state)
    }

    /** 报废 / 严重故障时不能换弹（菜单的可用条件与这里同源）。 */
    private fun brokenReason(state: GunState): String? = when {
        state.durability <= 0.0 -> "<#E08A98>枪械已报废，无法换弹"
        state.awaitingRepairBolt && state.jam >= JAM_SEVERE -> "<#E08A98>请先拉栓完成修复"
        state.jam >= JAM_SEVERE && !state.severeInspected ->
            "<#E08A98>枪械存在严重故障，请先检视弹仓、再排障"
        state.jam >= JAM_SEVERE -> "<#E08A98>枪械存在严重故障，请先排障"
        else -> null
    }

    private fun performReload(
        player: Player,
        gun: GunData,
        instanceId: String,
        candidate: MagCandidate,
        fast: Boolean,
    ) {
        val held = GunInventoryUtil.requireHeldGun(player, gun, instanceId, "换弹") ?: return
        // 结算前重新读一次：读条期间可能开过火（热量/弹匣内容都变了）
        val state = GunInstance.readEnsured(held, gun) ?: return
        brokenReason(state)?.let {
            GunText.prompt(player, it)
            return
        }

        // 复核新弹匣还在不在那个槽位、是不是同一只（严格身份）、有没有被叠成一堆
        val slotItem = try {
            player.inventory.getItem(candidate.slot)
        } catch (_: Exception) {
            null
        }
        val slotMag = if (slotItem == null) null else GunRegistry.magOf(slotItem)
        if (slotItem == null || slotMag == null || slotMag.id != candidate.mag.id) {
            GunText.prompt(player, "<#E08A98>弹匣已经不在原来的格子里了")
            return
        }
        if (slotItem.amount != 1) {
            GunText.prompt(player, GunInventoryUtil.STACKED_MAG_MESSAGE)
            return
        }
        if (candidate.instanceId.isEmpty() || MagazineCore.instanceIdOrNull(slotItem) != candidate.instanceId) {
            GunText.prompt(player, "<#E08A98>弹匣已被替换，换弹已取消")
            return
        }
        val currentAmmo = MagazineCore.readAmmo(slotItem).toList()
        if (currentAmmo != candidate.ammoSnapshot) {
            GunText.prompt(player, "<#E08A98>弹匣内容已改变，换弹已取消")
            return
        }
        if (!ammoValidFor(gun, currentAmmo)) {
            GunText.prompt(player, "<#E08A98>弹匣内含无效或口径不匹配的弹药，换弹已取消")
            return
        }

        val capacity = candidate.mag.capacity.coerceAtLeast(0)
        val newAmmo = currentAmmo.toMutableList()
        val overflowAmmo = if (newAmmo.size > capacity) newAmmo.take(newAmmo.size - capacity) else emptyList()
        val overflowItems = overflowAmmo.map { GunInventoryUtil.buildAmmoItem(player, it) }
        if (overflowItems.any { it == null }) {
            GunText.prompt(player, "<#E08A98>超容量弹药无法构建，换弹已取消")
            return
        }
        val retainedAmmo = if (capacity > 0) newAmmo.takeLast(capacity) else emptyList()
        newAmmo.clear()
        newAmmo.addAll(retainedAmmo)

        val emptyMag = newAmmo.isEmpty()
        // 与拉栓同一规则：chamber=1 却没有弹种属于损坏状态，按空膛处理。否则 GunInstance.write
        // 会把它归一成空膛，下面的回读比较必然不等，这把枪就永远「枪械状态写入失败」换不了弹。
        var chamber = if (state.chamber > 0 && !state.chamberAmmoId.isNullOrBlank()) 1 else 0
        var chamberAmmoId = state.chamberAmmoId.takeIf { chamber > 0 }
        if (!emptyMag && chamber == 0) {
            // 只有空膛才从新弹匣取一发；已有膛内弹时新弹匣必须完整保留。
            chamberAmmoId = newAmmo.removeAt(newAmmo.lastIndex)
            chamber = 1
        }

        // 旧弹匣的剩余子弹要先读出来，否则造回物品后就是空匣
        val oldMagId = state.mag
        val oldMag = GunRegistry.mag(oldMagId)
        // 旧弹匣的配置从 gun-mechanism / 物品 YAML 里被删掉时，不能把枪锁死：
        // 以前这里直接取消换弹，而卸匣同样造不出弹匣物品 —— 这把枪从此既换不了弹也卸不下匣。
        // 现在的降级路径：旧弹匣按「散装子弹」归还（先全部构建成功再提交），枪照常换上新弹匣。
        val oldMagMissing = oldMagId.isNotEmpty() && oldMag == null
        val oldCapacity = oldMag?.capacity?.coerceAtLeast(0) ?: 0
        val (oldAmmo, oldObsolete) = dropObsoleteAmmo(state.magAmmo.toList())
        val looseRoundItems: List<ItemStack> = if (oldMagMissing) {
            val built = oldAmmo.map { GunInventoryUtil.buildAmmoItem(player, it) }
            if (built.any { it == null }) {
                GunText.prompt(player, "<#E08A98>旧弹匣已失效且其中的子弹无法构建，换弹已取消")
                return
            }
            built.filterNotNull()
        } else {
            emptyList()
        }
        val oldOverflow = if (!oldMagMissing && oldAmmo.size > oldCapacity) {
            oldAmmo.take(oldAmmo.size - oldCapacity)
        } else {
            emptyList()
        }
        val oldOverflowItems = oldOverflow.map { GunInventoryUtil.buildAmmoItem(player, it) }
        if (oldOverflowItems.any { it == null }) {
            GunText.prompt(player, "<#E08A98>旧弹匣超容量弹药无法构建，换弹已取消")
            return
        }
        val oldAmmoForMag = if (oldMagMissing) emptyList() else oldAmmo.takeLast(oldCapacity)

        // 事务第一步：旧弹匣及其 ammo NBT 必须先完整构建成功，失败则枪和背包都不动。
        val oldItem = if (oldMagId.isNotEmpty() && !oldMagMissing) {
            GunInventoryUtil.buildMagItem(player, oldMagId, oldAmmoForMag)
        } else {
            null
        }
        if (oldMagId.isNotEmpty() && !oldMagMissing && oldItem == null) {
            GunText.prompt(player, "<#E08A98>旧弹匣构建失败，换弹已取消")
            return
        }

        // 第二步提交枪状态并回读确认，第三步才消耗槽位里的新弹匣。
        val newDurability = (state.durability - GunSettings.wear.magazineAction).coerceAtLeast(0.0)
        val newState = state.copy(
            chamber = chamber,
            chamberAmmoId = chamberAmmoId,
            mag = candidate.mag.id,
            magAmmo = newAmmo,
            durability = newDurability,
        )
        if (!GunInstance.write(held, newState) || GunInstance.read(held) != newState) {
            GunInstance.write(held, state)
            GunText.prompt(player, "<#E08A98>枪械状态写入失败，换弹已取消")
            return
        }
        try {
            player.inventory.setItemInMainHand(held)
            player.inventory.setItem(candidate.slot, null)
        } catch (e: Exception) {
            devLog { "[Gun] 提交换弹物品事务失败: ${e.message}" }
            GunInstance.write(held, state)
            try {
                player.inventory.setItemInMainHand(held)
                player.inventory.setItem(candidate.slot, slotItem)
            } catch (rollback: Exception) {
                devLog { "[Gun][ERROR] 换弹事务回滚失败，请检查物品栏: ${rollback.message}" }
            }
            GunText.prompt(player, "<#E08A98>换弹物品提交失败，换弹已取消")
            return
        }

        if (oldItem != null) {
            val handBack = if (fast) {
                // 快速换弹：旧弹匣直接掉在脚下（带冷却），不占背包。
                if (GunInventoryUtil.dropAtFeet(player, oldItem, withCooldown = true)) HandBack.OVERFLOWED else HandBack.FAILED
            } else {
                GunInventoryUtil.giveBack(player, oldItem)
            }
            if (handBack == HandBack.FAILED) {
                // 只有「一点都没交出去」才走兜底。此时新枪状态和候选弹匣已经提交，
                // 不能再盲目回滚：回滚可能与已经发生的背包/掉落副作用叠加，造成弹匣复制。
                val recovered = GunInventoryUtil.dropAtFeet(player, oldItem, withCooldown = fast)
                if (!recovered) {
                    GunText.prompt(player, "<#E08A98>旧弹匣交付失败，请立即检查物品栏")
                    devLog { "[Gun] 换弹后旧弹匣无法交付 (gun=${gun.id}, mag=$oldMagId)" }
                }
            } else if (handBack == HandBack.OVERFLOWED && !fast) {
                GunText.prompt(player, "<#DFBD7C>背包已满，旧弹匣掉在了脚下")
            }
        }
        for (item in oldOverflowItems.filterNotNull() + overflowItems.filterNotNull() + looseRoundItems) {
            if (GunInventoryUtil.giveBack(player, item) == HandBack.FAILED) {
                // 不回滚已经提交的枪械状态；再次尝试掉落，避免溢出弹药静默丢失。
                val recovered = try {
                    player.world.dropItemNaturally(player.location, item)
                    true
                } catch (_: Exception) {
                    false
                }
                if (!recovered) {
                    GunText.prompt(player, "<#E08A98>超容量弹药交付失败，请管理员检查日志")
                    devLog { "[Gun] 换弹后溢出弹药无法交付 (gun=${gun.id}, ammo=${item.type})" }
                }
            }
        }

        obsoleteNotice(player, oldObsolete)
        GunSounds.play(player, GunSettings.sounds.magazineInsert, volume = 0.9f)
        GunNameplate.refreshHeld(player, held, gun, newState)
        if (oldMagMissing) {
            GunText.prompt(
                player,
                "<#DFBD7C>旧弹匣的配置已失效，匣内 <#EFDF8F>${looseRoundItems.size}</#EFDF8F> 发子弹按散装归还",
            )
        }
        if (emptyMag) {
            GunText.prompt(player, "<#DFBD7C>已装入空弹匣 <#A9B4C3>| <#6E7A8C>膛内 $chamber")
        } else {
            GunText.prompt(
                player,
                "<#8FD4A6>换弹完成 <#A9B4C3>| <#EFDF8F>${candidate.mag.id} " +
                    "<#A9B4C3>${newAmmo.size}/${capacity} <#6E7A8C>(膛内 $chamber)"
            )
        }
        GunHud.update(player)
    }

    // ==================== 卸弹匣 ====================

    /** 卸下弹匣（`usage.removeMag`），弹匣连同剩余子弹进背包（满则掉地，无拾取冷却）。 */
    fun removeMag(player: Player, held: ItemStack, fromMenu: Boolean = false) {
        val gun = GunRegistry.gunOf(held) ?: return
        val state = GunInstance.readEnsured(held, gun) ?: return
        if (state.mag.isEmpty()) {
            GunText.prompt(player, "<#E08A98>枪上没有弹匣")
            return
        }
        TimedActionRunner.start(
            player = player,
            seconds = gun.usage.removeMag,
            onFinish = { finishRemoveMag(player, gun, state.instanceId) },
            type = ActionType.REMOVE_MAG,
            fromMenu = fromMenu,
        )
    }

    private fun finishRemoveMag(player: Player, gun: GunData, instanceId: String) {
        val held = GunInventoryUtil.requireHeldGun(player, gun, instanceId, "卸弹匣") ?: return
        val state = GunInstance.readEnsured(held, gun) ?: return
        if (state.mag.isEmpty()) {
            GunText.prompt(player, "<#E08A98>枪上没有弹匣")
            return
        }

        val magId = state.mag
        val (ammo, obsolete) = dropObsoleteAmmo(state.magAmmo.toList())
        // 弹匣配置被删掉时弹匣物品造不出来：退化成「把匣里的子弹按散装归还」并清空弹匣，
        // 否则这把枪会永远卡着这个坏弹匣（换弹同样会被挡住）。
        val magMissing = GunRegistry.mag(magId) == null
        val looseRounds = if (magMissing) {
            val built = ammo.map { GunInventoryUtil.buildAmmoItem(player, it) }
            if (built.any { it == null }) {
                GunText.prompt(player, "<#E08A98>弹匣已失效且其中的子弹无法构建，卸匣已取消")
                return
            }
            built.filterNotNull()
        } else {
            emptyList()
        }
        // 先造出带完整 ammo NBT 的旧弹匣，构建失败绝不清空枪上的弹匣。
        val item = if (magMissing) null else GunInventoryUtil.buildMagItem(player, magId, ammo)
        if (!magMissing && item == null) {
            GunText.prompt(player, "<#E08A98>弹匣物品构建失败，卸匣已取消")
            return
        }

        val removedState = state.copy(
            mag = "",
            magAmmo = mutableListOf(),
            durability = (state.durability - GunSettings.wear.magazineAction).coerceAtLeast(0.0),
        )
        GunInstance.write(held, removedState)
        if (GunInstance.read(held) != removedState) {
            GunInstance.write(held, state)
            GunText.prompt(player, "<#E08A98>枪械状态写入失败，卸匣已取消")
            return
        }
        if (!GunInventoryUtil.writeBackMainHand(player, held, "卸匣")) {
            GunInstance.write(held, state)
            GunText.prompt(player, "<#E08A98>卸匣提交失败，已保留原弹匣")
            return
        }

        obsoleteNotice(player, obsolete)
        GunSounds.play(player, GunSettings.sounds.magazineRemove, volume = 0.9f)
        GunNameplate.refreshHeld(player, held, gun, removedState)
        if (magMissing) {
            for (round in looseRounds) {
                if (GunInventoryUtil.giveBack(player, round) == HandBack.FAILED) {
                    val recovered = try {
                        player.world.dropItemNaturally(player.location, round)
                        true
                    } catch (_: Exception) {
                        false
                    }
                    if (!recovered) devLog { "[Gun] 卸匣（配置失效）散装子弹交付失败 mag=$magId" }
                }
            }
            GunText.prompt(
                player,
                "<#DFBD7C>弹匣 <#EFDF8F>$magId</#EFDF8F><#DFBD7C> 的配置已失效，" +
                    "匣内 <#EFDF8F>${looseRounds.size}</#EFDF8F> 发子弹已按散装归还",
            )
            GunHud.update(player)
            return
        }
        when (GunInventoryUtil.giveBack(player, item!!)) {
            HandBack.BAGGED -> GunText.prompt(player, "<#8FD4A6>已卸下弹匣 <#EFDF8F>$magId")
            // 溢出部分已经掉在脚下：弹匣有归宿，只是没全进背包。
            HandBack.OVERFLOWED -> GunText.prompt(player, "<#DFBD7C>背包已满，弹匣 <#EFDF8F>$magId</#EFDF8F><#DFBD7C> 掉在了脚下")
            // 枪上的 mag/magAmmo 已经在上面清空了：归还与掉落兜底双失败时弹匣是真的没了，不能还报「已卸下」。
            HandBack.FAILED -> {
                devLog { "[Gun] 卸匣归还失败，弹匣丢失 id=$magId" }
                GunText.prompt(player, "<#E08A98>背包已满且掉落失败，弹匣 <#EFDF8F>$magId</#EFDF8F><#E08A98> 已丢失")
            }
        }
        GunHud.update(player)
    }
}
