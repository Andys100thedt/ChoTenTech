package io.github.zzzyyylllty.chotentech.feature.gun

import io.github.zzzyyylllty.chotentech.util.devLog
import io.github.zzzyyylllty.sertraline.Sertraline
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack

/**
 * 读条动作共用的背包 / 物品工具（从 [GunAction] 拆出）。
 *
 * ### 收在这里的东西
 * - **背包遍历**：以前 `countAmmo` / `consumeAmmo` / `countMaterial` / `firstMatchingAmmo`
 *   各写了一遍「按 [GunInventorySlots.storageSlots] 逐格取、吞异常、跳过空气」，现在只有 [storageStacks]；
 * - **物品身份**：枪 / 弹匣的身份串只有 [identityOf] 一套规则（`g:<枪ID>:<实例>` / `m:<弹匣ID>:<实例>`），
 *   以前 [GunAction] 用 `m:<实例>`、[MagMenu] 用 `m:<ID>:<实例>`，两套规则比较时各说各话；
 * - **主手校验**：「主手还是不是起读条时那把枪」只有 [requireHeldGun] 一处，统一用严格规则；
 * - **构建 / 归还物品**：[buildMagItem]、[buildAmmoItem]、[giveBack]、[dropAtFeet]。
 */
object GunInventoryUtil {

    /** 叠堆弹匣的统一拒绝提示。 */
    const val STACKED_MAG_MESSAGE = "<#E08A98>弹匣叠在一起了，请先拆成单个再操作"

    // ==================== 背包遍历 ====================

    /**
     * 按槽位顺序列出可扫描范围内（快捷栏 0..8 → 主背包 9..35）的非空物品。
     *
     * 护甲槽与副手不在范围内（见 [GunInventorySlots.storageSlots]）；单格读取异常直接跳过。
     */
    fun storageStacks(player: Player): Sequence<Pair<Int, ItemStack>> {
        val inv = player.inventory
        return GunInventorySlots.storageSlots(inv.size).asSequence().mapNotNull { slot ->
            val stack = try {
                inv.getItem(slot)
            } catch (_: Exception) {
                null
            }
            if (stack == null || stack.type.isAir) null else slot to stack
        }
    }

    /** 背包里某种子弹的总发数。 */
    fun countAmmo(player: Player, ammoId: String): Int =
        storageStacks(player).filter { (_, stack) -> GunRegistry.ammoOf(stack)?.id == ammoId }
            .sumOf { (_, stack) -> stack.amount }

    /** 从背包扣掉 [amount] 发 [ammoId]（从靠前的槽位开始扣）。凑不够时已扣的不回滚，返回 false。 */
    fun consumeAmmo(player: Player, ammoId: String, amount: Int): Boolean {
        var need = amount
        if (need <= 0) return true
        val inv = player.inventory
        for ((slot, stack) in storageStacks(player)) {
            if (need <= 0) break
            if (GunRegistry.ammoOf(stack)?.id != ammoId) continue
            val take = minOf(need, stack.amount)
            stack.amount = stack.amount - take
            need -= take
            inv.setItem(slot, if (stack.amount <= 0) null else stack)
        }
        return need <= 0
    }

    /** 背包里第一种匹配该弹匣口径的子弹 ID。 */
    fun firstMatchingAmmo(player: Player, mag: MagData): String? =
        storageStacks(player).mapNotNull { (_, stack) -> GunRegistry.ammoOf(stack) }
            .firstOrNull { it.caliber.equals(mag.caliber, ignoreCase = true) }?.id

    // ==================== 身份 ====================

    /**
     * 物品身份串（**纯读，不写盘**）：枪 `g:<枪ID>:<实例>`，弹匣 `m:<弹匣ID>:<实例>`；
     * 不是枪 / 弹匣、或还没有实例身份时返回空串。
     *
     * 前缀区分种类，避免枪与弹匣的 instanceId 恰好相等时误判；带上配置 ID，
     * 换成另一种同实例号的物品（理论上不会发生）也能识别出来。
     *
     * 比较规则是**严格相等**：空串只和空串相等。需要绑定弹匣的动作必须在起读条前
     * 用 [ensureMagIdentity] 把身份生成并写盘，之后扫描 / 中断判定 / 结算都只读。
     */
    fun identityOf(item: ItemStack?): String {
        if (item == null || item.type.isAir) return ""
        val gun = GunRegistry.gunOf(item)
        if (gun != null) {
            val instance = GunInstance.read(item)?.instanceId?.takeIf { it.isNotEmpty() } ?: return ""
            return "g:${gun.id}:$instance"
        }
        val mag = GunRegistry.magOf(item) ?: return ""
        val instance = MagazineCore.instanceIdOrNull(item) ?: return ""
        return "m:${mag.id}:$instance"
    }

    /**
     * 给 [slot] 上的弹匣**生成并写盘**实例身份（已有则直接返回），写回槽位后回读确认。
     *
     * 叠堆弹匣（amount != 1）直接返回 null：给一整堆写同一个身份等于把它们绑成「一只」，
     * 之后任何改 NBT / 删除的操作都会作用在整堆上（复制 / 吞物）。
     *
     * @return 写盘确认后的实例身份；失败返回 null（调用方应拒绝起读条）
     */
    fun ensureMagIdentity(player: Player, slot: Int, item: ItemStack): String? {
        if (item.amount != 1) return null
        MagazineCore.instanceIdOrNull(item)?.let { return it }
        val created = MagazineCore.ensureInstanceIdOrNull(item) ?: return null
        val back = try {
            player.inventory.setItem(slot, item)
            player.inventory.getItem(slot)
        } catch (e: Exception) {
            devLog { "[Gun] 弹匣身份写回槽位 $slot 失败: ${e.message}" }
            null
        } ?: return null
        return if (MagazineCore.instanceIdOrNull(back) == created) created else null
    }

    /**
     * 统一的「主手还是不是起读条时那把枪」校验（结算前调用）。
     *
     * 规则（严格）：主手必须是同一种枪，且实例身份**非空并相等**。
     * 以前这段判断写了五遍：换弹 / 卸匣只在两侧都有身份时才比，拉栓 / 排障 / 切模式又直接 `!=`，
     * 宽严不一。现在所有起读条入口都先 `readEnsured`（必定生成身份），所以可以统一严格。
     *
     * @param label 动作名（提示文案用，例如「换弹」）
     * @return 通过时返回主手物品，否则已发提示并返回 null
     */
    fun requireHeldGun(player: Player, gun: GunData, instanceId: String, label: String): ItemStack? {
        val held = player.inventory.itemInMainHand
        val currentGun = GunRegistry.gunOf(held)
        if (currentGun == null) {
            GunText.prompt(player, "<#E08A98>主手已经不是枪械，${label}已取消")
            return null
        }
        if (currentGun.id != gun.id) {
            GunText.prompt(player, "<#E08A98>${label}被打断 <#6E7A8C>· 主手换成了别的武器")
            return null
        }
        val now = GunInstance.read(held)?.instanceId.orEmpty()
        if (instanceId.isEmpty() || now != instanceId) {
            GunText.prompt(player, "<#E08A98>${label}被打断 <#6E7A8C>· 这把枪已经被换掉了")
            return null
        }
        return held
    }

    /** 主手物品是弹匣时返回它，否则 null。 */
    fun resolveHeldMag(player: Player): ItemStack? {
        val held = try {
            player.inventory.itemInMainHand
        } catch (_: Exception) {
            null
        } ?: return null
        return if (GunRegistry.magOf(held) != null) held else null
    }

    /**
     * 把改过 NBT 的物品写回主手。
     *
     * 以前这里是 `catch (_: Exception) {}`：写回失败时玩家手里的物品和 NBT 状态对不上，
     * 服主却完全看不到痕迹。现在至少留一条 devLog。
     */
    fun writeBackMainHand(player: Player, item: ItemStack, context: String): Boolean = try {
        player.inventory.setItemInMainHand(item)
        true
    } catch (e: Exception) {
        devLog { "[Gun] $context 写回主手失败: ${e.message}" }
        false
    }

    // ==================== 构建 / 归还 ====================

    /** 用 Sertraline 造弹匣物品，并把剩余子弹写进去（读条换下来的旧弹匣靠这个保住弹药）。 */
    fun buildMagItem(player: Player, magId: String, ammo: List<String>): ItemStack? {
        val item = try {
            Sertraline.api().buildItem(magId, player)
        } catch (e: Exception) {
            devLog { "[Gun] 构建弹匣物品失败 (id=$magId): ${e.message}" }
            null
        } ?: return null
        // 弹匣永远是单个：模板若带了数量，归还时就会凭空多出弹匣
        item.amount = 1
        return try {
            // 空列表也要写，避免模板自带弹药；回读确认吞异常时不会误判成功。
            MagazineCore.writeAmmo(item, ammo)
            if (MagazineCore.readAmmo(item) != ammo.toList()) {
                devLog { "[Gun] 弹匣 ammo 写回校验失败 (id=$magId)" }
                null
            } else item
        } catch (e: Exception) {
            devLog { "[Gun] 写入弹匣物品失败 (id=$magId): ${e.message}" }
            null
        }
    }

    fun buildAmmoItem(player: Player, ammoId: String): ItemStack? = try {
        Sertraline.api().buildItem(ammoId, player, amount = 1)
    } catch (e: Exception) {
        devLog { "[Gun] 构建子弹物品失败 (id=$ammoId): ${e.message}" }
        null
    }

    /**
     * 归还物品的三种结果。
     *
     * 用枚举而不是 Boolean，是因为「全进背包」「进一部分、其余掉在脚下」「彻底失败」
     * 这三种情况调用方要给不同反馈，而旧的 Boolean 让调用方无法区分后两者 ——
     * 于是出现过「函数内部已经掉落、调用方又整件掉一次」的复制漏洞。
     */
    enum class HandBack {
        /** 全部进了背包。 */
        BAGGED,

        /** 进了一部分，其余已经掉在脚下（物品已有唯一归属，不要再交付）。 */
        OVERFLOWED,

        /** 一点都没交出去，调用方可以再尝试一次掉落兜底。 */
        FAILED,
    }

    /**
     * 进背包，装不下的掉在脚下（**不带**拾取冷却）。
     *
     * 走到这里的都是「标准换弹换下的旧弹匣 / 卸下的弹匣 / 退出的子弹」，设计文档要求
     * 「背包满则掉地，无拾取冷却」。以前溢出的弹匣也被打上 100 tick 冷却 —— 背包满时卸匣，
     * 玩家腾出空位后 5 秒内连自己的弹匣都捡不起来。拾取冷却只属于快速换弹的主动丢弃。
     *
     * 返回值语义见 [HandBack]：只有 [HandBack.FAILED] 才代表这件物品还没被安置、
     * 调用方可以再掉一次；其余两种情况都**不能**再交付，否则就是复制。
     */
    fun giveBack(player: Player, item: ItemStack): HandBack {
        return try {
            val leftover = player.inventory.addItem(item)
            if (leftover.isEmpty()) return HandBack.BAGGED
            var droppedAll = true
            for (rest in leftover.values) {
                if (!dropAtFeet(player, rest, withCooldown = false)) droppedAll = false
            }
            devLog {
                "[Gun] 背包已满，溢出的 ${item.type} ×${leftover.values.sumOf { it.amount }} " +
                    if (droppedAll) "已掉在脚下" else "掉落失败，需管理员检查"
            }
            // 掉落也失败说明溢出部分没有归属，交给调用方兜底；否则视为已安置。
            if (droppedAll) HandBack.OVERFLOWED else HandBack.FAILED
        } catch (e: Exception) {
            devLog { "[Gun] 归还物品失败: ${e.message}" }
            try {
                player.world.dropItemNaturally(player.location, item)
                HandBack.OVERFLOWED
            } catch (dropError: Exception) {
                devLog { "[Gun] 归还物品且掉落兜底均失败: ${dropError.message}" }
                HandBack.FAILED
            }
        }
    }

    /**
     * 掉在脚下；[withCooldown] 为 true 且物品**确实是弹匣**时打上拾取冷却标记。
     *
     * 冷却标记写的是 `sertraline_data.mag.*`。以前不看物品种类，散装子弹被
     * [giveBack] 溢出掉出时也会被打上这组 NBT —— 子弹从此带上「弹匣数据」，
     * 再也叠不回普通子弹（背包里的子弹会永久碎片化）。子弹不是弹匣，也就不需要拾取冷却。
     */
    fun dropAtFeet(player: Player, item: ItemStack, withCooldown: Boolean): Boolean {
        return try {
            if (withCooldown && GunRegistry.magOf(item) != null) {
                MagazineCore.markDropped(item, player.world.fullTime)
            }
            player.world.dropItem(player.location.clone().add(0.0, 0.5, 0.0), item)
            true
        } catch (e: Exception) {
            devLog { "[Gun] 丢出物品失败: ${e.message}" }
            false
        }
    }
}
