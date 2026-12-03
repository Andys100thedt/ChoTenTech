package io.github.zzzyyylllty.chotentech.feature.gun

import io.github.zzzyyylllty.chotentech.player.sendComponent
import org.bukkit.Bukkit
import org.bukkit.command.CommandSender
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack
import taboolib.module.nms.ItemTag
import taboolib.module.nms.ItemTagList
import taboolib.module.nms.ItemTagType
import taboolib.module.nms.getItemTag
import java.util.Locale

/**
 * 旧弩弹匣 `cmag` → 新 `sertraline_data.mag` 的一次性迁移工具（从 [GunDebugCommand] 拆出）。
 *
 * 命令注册与权限仍在 [GunDebugCommand]：`/cttgun migrate-crossbow [--apply]`。
 */
object GunMigration {

    /**
     * 一个「可以写回去」的物品槽位。
     *
     * [writeBack] 是写回动作：`--apply` 时必须显式写回容器，
     * 只改 ItemStack 对象的 NBT 在部分容器（盔甲 / 末影箱）上不保证落盘。
     */
    private class MigrateTarget(
        val where: String,
        val item: ItemStack,
        val writeBack: (ItemStack) -> Unit,
    )

    /**
     * 扫描所有在线玩家的 主背包 36 格 + 四格盔甲 + 副手 + 末影箱，
     * 把每个旧弹匣的 `cmag` 迁移到 `sertraline_data.mag.ammo`。
     */
    fun migrateLegacyMagazines(sender: CommandSender, apply: Boolean) {
        val players = try {
            Bukkit.getOnlinePlayers().toList()
        } catch (e: Exception) {
            sender.sendComponent("<#E08A98>读取在线玩家失败: ${e.message}")
            return
        }
        if (players.isEmpty()) {
            sender.sendComponent("<#E08A98>当前没有在线玩家可以扫描")
            return
        }

        var scanned = 0          // 扫到的旧弹匣数量
        var migratable = 0       // 可迁移（ID 在 GunRegistry.ammo 里存在）的子弹数
        var discarded = 0        // 丢弃（未注册为 ammo）的子弹数
        var written = 0          // 实际写回的物品数
        var failed = 0           // 写回失败的物品数
        var skipped = 0          // 不是单个新系统弹匣 / 已有新数据而跳过的物品数
        val details = mutableListOf<String>()

        for (player in players) {
            var dirty = false
            for (target in collectMigrateTargets(player)) {
                val ids = readLegacyCmag(target.item) ?: continue
                scanned++

                // 只迁「确实是一只新系统弹匣」的物品，且必须是单个：
                // - 不是弹匣（旧储物袋 / 普通物品带了 cmag 键）→ 迁完也没有弹匣语义，跳过；
                // - amount != 1 → 整堆共享同一份 ammo 列表，写进去就是复制；
                // - sertraline_data.mag.ammo 已非空（新版数据）→ 覆盖它等于把新压进去的子弹换成旧表。
                val mag = GunRegistry.magOf(target.item)
                if (mag == null || target.item.amount != 1) {
                    skipped++
                    continue
                }
                if (hasNewMagAmmo(target.item)) {
                    skipped++
                    continue
                }

                // 逐个校验：未注册的弹种丢弃；口径与这只弹匣不符的也丢弃（否则换弹会永久拒绝这只弹匣）
                val kept = ArrayList<String>(ids.size)
                for (id in ids) {
                    val ammo = GunRegistry.ammo(id)
                    if (ammo != null && ammo.caliber.equals(mag.caliber, ignoreCase = true)) {
                        kept += id
                    } else {
                        discarded++
                        if (details.size < 5) {
                            details += "<#6E7A8C>·</#6E7A8C> <#A9B4C3>${player.name} " +
                                "${target.where} <#EFDF8F>$id"
                        }
                    }
                }

                // ★ 顺序转换：旧体系「头部 = 下一发」，新体系「末位 = 下一发」，所以整表反转。
                //   依据见 [readLegacyCmag] 的注释（旧 getFirstArrow / consumeFirstArrow 从头部取，
                //   新的 MagazineCore.pop 从 lastIndex 取）。
                val reversed = kept.asReversed()
                // 超出弹匣容量的部分不能悄悄塞进 NBT：MagazineCore 只按 capacity 显示与消耗，
                // 多出来的子弹会成为「看得见吃不着」的数据。截断并计入丢弃。
                val capacity = mag.capacity.coerceAtLeast(0)
                val migrated = if (capacity > 0 && reversed.size > capacity) {
                    discarded += reversed.size - capacity
                    reversed.subList(reversed.size - capacity, reversed.size).toList()
                } else {
                    reversed
                }
                migratable += migrated.size

                if (!apply) continue

                if (writeMigratedMagazine(target.item, migrated)) {
                    target.writeBack(target.item)
                    written++
                    dirty = true
                } else {
                    failed++
                }
            }
            if (dirty) {
                try {
                    player.updateInventory()
                } catch (_: Exception) {
                }
            }
        }

        sender.sendComponent(
            buildString {
                appendLine(
                    "<#84D1CB>■ <#EFDF8F>旧弩弹匣迁移 <#A9B4C3>| " +
                        if (apply) "<#8FD4A6>apply（写回）" else "<#EFDF8F>dry-run"
                )
                appendLine(
                    "  扫描到 <#F2F5FA>$scanned<#A9B4C3> 个旧弹匣 / " +
                        "可迁移 <#F2F5FA>$migratable<#A9B4C3> 发 / " +
                        "丢弃 <#F2F5FA>$discarded<#A9B4C3> 发 / " +
                        "跳过 <#F2F5FA>$skipped<#A9B4C3> 个物品（非单个新系统弹匣或新数据非空）"
                )
                if (details.isEmpty()) {
                    appendLine("  <#6E7A8C>没有丢弃项，全部 ID 都能在 GunRegistry.ammo 里找到")
                } else {
                    for (line in details) appendLine("  $line")
                    if (discarded > details.size) {
                        appendLine("  <#6E7A8C>…… 另有 ${discarded - details.size} 发未列出")
                    }
                }
                if (scanned == 0) {
                    appendLine("  <#A9B4C3>在线玩家身上没有带 <#EFDF8F>cmag<#A9B4C3> 的旧弹匣")
                }
                if (apply) {
                    appendLine(
                        "  <#8FD4A6>已写回 <#F2F5FA>$written<#A9B4C3> 个物品" +
                            "（已删除 <#EFDF8F>cmag<#A9B4C3>，已写入 <#EFDF8F>mag.ammo<#A9B4C3> + " +
                            "<#EFDF8F>mag.v=1<#A9B4C3>）"
                    )
                    if (failed > 0) appendLine("  <#E08A98>写回失败 <#F2F5FA>$failed<#A9B4C3> 个物品（NBT 读写异常）")
                } else {
                    append("  <#EFDF8F>dry-run，加 <#EFDF8F>--apply <#A9B4C3>生效")
                }
            }
        )
    }

    /**
     * 收集一个玩家身上全部候选槽位。
     *
     * 覆盖范围（按需求）：主背包 36 格（0..35）+ 盔甲四格（36..39）+ 副手（40）+ 末影箱。
     * `PlayerInventory` 的槽位约定：36 靴 / 37 裤 / 38 胸 / 39 头 / 40 副手，
     * 直接用 `getItem` / `setItem` 读写这四个槽位，避免 `armorContents` 数组顺序（反向）踩坑。
     */
    private fun collectMigrateTargets(player: Player): List<MigrateTarget> {
        val targets = ArrayList<MigrateTarget>()
        val inv = player.inventory

        for (slot in 0..35) {
            val item = inv.getItem(slot) ?: continue
            if (item.type.isAir || item.amount <= 0) continue
            targets += MigrateTarget("背包#$slot", item) { inv.setItem(slot, it) }
        }

        for (slot in 36..39) {
            val item = inv.getItem(slot) ?: continue
            if (item.type.isAir || item.amount <= 0) continue
            targets += MigrateTarget(armorSlotName(slot), item) { inv.setItem(slot, it) }
        }

        val offHand = inv.itemInOffHand
        if (!offHand.type.isAir && offHand.amount > 0) {
            targets += MigrateTarget("副手", offHand) { inv.setItemInOffHand(it) }
        }

        // 注意：Bukkit 的 `Player.getEnderChest()` 直接返回末影箱的 Inventory 本体，
        // 不是「方块类容器」（没有再套一层 .inventory）。
        val ender = try {
            player.enderChest
        } catch (_: Exception) {
            null
        }
        if (ender != null) {
            for (slot in 0 until ender.size) {
                val item = ender.getItem(slot) ?: continue
                if (item.type.isAir || item.amount <= 0) continue
                targets += MigrateTarget("末影箱#$slot", item) { ender.setItem(slot, it) }
            }
        }

        return targets
    }

    private fun armorSlotName(slot: Int): String = when (slot) {
        36 -> "靴子"
        37 -> "护腿"
        38 -> "胸甲"
        39 -> "头盔"
        else -> "盔甲#$slot"
    }

    /**
     * 读旧弹匣的 `cmag`，返回**按旧顺序**排列的箭矢 ID 列表（**头部 = 下一发**）；
     * 物品上没有 `cmag` 就返回 null（= 不是旧弹匣）。
     *
     * ### 顺序语义的依据（迁移时为什么要反转）
     * 被删掉的旧 `CrossbowManager`：
     * - `getMagazineContents()` = `cmag.filled.split(",")`，顺序即填装顺序；
     * - `getFirstArrow()` = `getMagazineContents(...).firstOrNull()` → **头部是下一发**；
     * - `consumeFirstArrow()` = `ids.removeAt(0)` → 从**头部**消耗；
     * - 装填（`loadArrowFromInventory` / 箭矢夹 GUI）= `contents + arrowId` → 往**尾部**追加。
     *
     * 新的 `MagazineCore`：
     * - `push()` = `ammo.add(ammoId)`；`pop()` = `ammo.removeAt(ammo.lastIndex)`
     *   → **末位是下一发**（`mag.ammo` 的文档里写死了「末位为下一发」）。
     *
     * 所以旧列表 `[a, b, c]`（下一发 a）必须写成新列表 `[c, b, a]`（末位 a），
     * 也就是 [migrateLegacyMagazines] 里的 `kept.asReversed()` 一次整表反转——
     * **不能**只把 `first` 挪到末尾（那会打乱其余几发的发射顺序）。
     *
     * ### 兼容的形状（三种都吃）
     * 1. **String**：早期直接存 `"a,b,c"`；
     * 2. **复合（Compound）**：`cmag.filled = "a,b,c"`（仓库里上一版 `CrossbowManager` 写的就是这种）；
     * 3. **列表（List）**：`cmag = ["a","b","c"]`。
     *
     * taboolib 的 `ItemTag` 在不同读取路径下把「复合 / 列表」暴露成不同的具体类型
     * （有时是 `ItemTag` / `ItemTagList` 本身，有时是装着它们的 `ItemTagData`，
     * 而 `asCompound()` / `asList()` 是**直接强转**、类型不对就抛异常），
     * 所以先按 [ItemTagType] 判形状，再各自用「本体 or 强转」两条路兜底，
     * 保证三种历史写法在任何一种底层表示下都能读出来。
     */
    private fun readLegacyCmag(item: ItemStack): List<String>? {
        val tag = try {
            item.getItemTag()
        } catch (_: Exception) {
            return null
        }
        val raw = tag["cmag"] ?: return null

        return try {
            when (raw.type) {
                // 1. 复合：cmag.filled（"a,b,c"）
                ItemTagType.COMPOUND -> {
                    val compound = if (raw is ItemTag) raw else raw.asCompound()
                    splitIds(compound["filled"]?.asString())
                }
                // 2. 列表：cmag = [...]
                ItemTagType.LIST -> {
                    val list = if (raw is ItemTagList) raw else raw.asList()
                    list.mapNotNull { data ->
                        val text = data.asString().trim()
                        if (text.isEmpty()) null else text
                    }
                }
                // 3. 字符串：cmag = "a,b,c"
                else -> splitIds(raw.asString())
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * 物品上的新版 `sertraline_data.mag.ammo` 是否**非空**（非空就不再迁移，避免覆盖新数据）。
     *
     * 只看「键存不存在」是错的：mag 段处理器在构建 / 重建弹匣时总会补一个空的 `ammo: []`，
     * 带着 `cmag` 被重建过的旧弹匣因此被当成「已有新数据」永久跳过，里面的旧子弹就再也迁不出来。
     * 新列表为空时用旧数据填充不会造成复制：新系统从不读 `cmag`，这些子弹此前从未被取出过。
     */
    private fun hasNewMagAmmo(item: ItemStack): Boolean = try {
        MagazineCore.readAmmo(item).isNotEmpty()
    } catch (_: Exception) {
        false
    }

    /** 逗号拼接的 ID 串 → 列表（空串 / 空元素一律丢掉）。 */
    private fun splitIds(text: String?): List<String> {
        if (text.isNullOrBlank()) return emptyList()
        return text.split(",").mapNotNull { part ->
            val id = part.trim()
            if (id.isEmpty()) null else id
        }
    }

    /**
     * 把迁移结果写回物品 NBT，成功返回 true。
     *
     * 一次 `saveTo` 同时完成三件事（等价于 `MagazineCore.writeAmmo` + 补版本号 + 删旧键）：
     * 1. 删除旧键 `cmag`（`ItemTag` 本身就是 `MutableMap`，直接 `remove` 即可；
     *    旧实现靠「新建 ItemTag 拷贝一遍再写回」，效果相同但要多序列化一次）；
     * 2. `sertraline_data.mag.v = 1`（与 [MagazineCore.DATA_VERSION] 一致）；
     * 3. `sertraline_data.mag.ammo = 迁移后的 ID 列表`（**末位 = 下一发**）。
     *
     * 只 `putDeep` 自己这几个子键，不会覆盖同一物品上的 `sertraline_data.gun` / `.model` 等
     * 其它模块的数据（与 [MagazineCore] 的「合并写入」约定一致）。
     */
    private fun writeMigratedMagazine(item: ItemStack, migrated: List<String>): Boolean {
        return try {
            val tag = item.getItemTag()
            tag.remove("cmag")
            tag.putDeep("sertraline_data.mag.v", MagazineCore.DATA_VERSION)
            tag.putDeep("sertraline_data.mag.ammo", migrated)
            tag.saveTo(item)
            // 回读确认：saveTo 吞异常时不能把它记成「已写回」
            MagazineCore.readAmmo(item) == migrated && item.getItemTag()["cmag"] == null
        } catch (_: Exception) {
            false
        }
    }

    /** `--apply` / `apply`（大小写不敏感）判定。 */
    fun isApplyFlag(raw: String?): Boolean {
        val flag = raw?.trim()?.lowercase(Locale.ROOT) ?: return false
        return flag == "--apply" || flag == "apply"
    }
}
