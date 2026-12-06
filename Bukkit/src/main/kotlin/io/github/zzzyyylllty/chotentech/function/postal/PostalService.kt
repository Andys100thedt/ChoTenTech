package io.github.zzzyyylllty.chotentech.function.postal

import com.google.gson.JsonParser
import io.github.zzzyyylllty.chotentech.data.PlayerData
import io.github.zzzyyylllty.chotentech.data.WarehouseConfig
import io.github.zzzyyylllty.chotentech.data.backpack.BackpackConfig
import io.github.zzzyyylllty.chotentech.data.backpack.BackpackManager
import io.github.zzzyyylllty.chotentech.data.backpack.PlayerBackpack
import io.github.zzzyyylllty.chotentech.data.getData
import io.github.zzzyyylllty.chotentech.data.profile.ProfileManager
import io.github.zzzyyylllty.chotentech.function.BaseManager
import io.github.zzzyyylllty.chotentech.function.CurrencyManager
import io.github.zzzyyylllty.chotentech.util.ItemSerializer
import io.github.zzzyyylllty.sertraline.Sertraline
import org.bukkit.Bukkit
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.meta.CrossbowMeta
import taboolib.common.platform.function.warning
import taboolib.module.nms.ItemTag
import taboolib.module.nms.ItemTagData
import taboolib.module.nms.ItemTagType
import taboolib.module.nms.getItemTag
import java.util.UUID

/** Main-thread mutations save cargo and its profile-local payment together in one profile row. */
object PostalService {
    data class Quote(val currency: String, val fee: Long, val delayMillis: Long, val slots: Int)

    fun reservedSlots(data: PlayerData, target: String): Long = data.postalShipments.values
        .filter { it.targetBase == target }.sumOf { it.items.size.toLong() }

    fun currencyName(currency: String): String = CurrencyManager.displayName(currency)

    fun quote(player: Player, source: String, target: String, items: List<ItemStack>): Quote {
        require(PostalConfig.enabled) { "邮递功能已关闭。" }
        require(source != target) { "请选择其他基地。" }
        require(BaseManager.baseMap[source]?.enable == true) { "来源基地不可用。" }
        val destination = BaseManager.baseMap[target]
        require(destination?.enable == true) { "目标基地不可用。" }
        val currency = PostalConfig.currency(destination.faction)
        // Shared/external wallets cannot be committed atomically with this profile row.
        require(currency == "money" || currency == "point") { "目标阵营尚未配置有效的邮递货币（money/point）。" }
        require(PostalConfig.baseFee(currency) >= 0) { "目标阵营邮递基础费用配置无效。" }
        require(items.isNotEmpty()) { "请先选择托运物品。" }
        val data = player.getData() ?: error("玩家数据加载失败。")
        require(reservedSlots(data, target) + items.size <= PostalConfig.capacity(player, target)) {
            "目标邮递仓库空间不足（包含在途物品预留）。"
        }
        require(items.size <= WarehouseConfig.getMaxSlots(player, target)) { "本单物品超过目标基地仓库总容量，请拆分托运。" }
        val extras = items.map { item ->
            require(!item.type.isAir && item.amount > 0) { "托运物品无效。" }
            val id = Sertraline.api().getId(item)
            val tier = item.getItemTag().getDeep("sertraline_tier")?.asString()?.takeIf { it.isNotBlank() }
            require(Sertraline.api().getValItemStack(item, "no-storage-transfer", player) == null) {
                "物品 ${id ?: item.type.name} 带有 no-storage-transfer，禁止邮递。"
            }
            val blockState = (item.itemMeta as? org.bukkit.inventory.meta.BlockStateMeta)?.blockState
            require(blockState !is org.bukkit.inventory.InventoryHolder || blockState.inventory.contents.none { it != null && !it.type.isAir }) {
                "请先清空容器，再分别托运其中的物品。"
            }
            require((item.itemMeta as? org.bukkit.inventory.meta.BundleMeta)?.items.isNullOrEmpty()) { "请先清空收纳袋再托运。" }
            requireEmptyBackpack(item)
            requireEmptyWeapon(item)
            val price = PostalConfig.unitFee(id, tier, currency)
            require(price != null && price >= 0) { "物品 ${id ?: item.type.name} 没有可用的 ID/品质邮费，禁止托运。" }
            price to item.amount
        }
        val modifiers = PostalConfig.modifiers(player)
        return Quote(currency, PostalMath.fee(PostalConfig.baseFee(currency), extras, modifiers.feeMultiplier),
            PostalConfig.delay(items.size, modifiers), items.size)
    }

    /** Selection contains snapshots; cargo remains in the warehouse until the final validation passes. */
    fun send(player: Player, expected: PlayerData, source: String, target: String, selected: Map<Int, String>, quoted: Quote): String {
        check(Bukkit.isPrimaryThread())
        require(player.getData() === expected) { "存档已经切换，请重新打开邮递面板。" }
        val warehouse = expected.warehouseContents[source] ?: error("来源仓库为空。")
        require(selected.isNotEmpty() && selected.all { (slot, item) ->
            warehouse[slot] == item && slot in 1..WarehouseConfig.getMaxSlots(player, source)
        }) { "来源仓库已变动，请重新选择物品。" }
        val items = selected.values.map { ItemSerializer.deserializeAny(it) ?: error("物品数据无法读取，未托运。") }
        val fresh = quote(player, source, target, items)
        require(fresh == quoted) { "邮费或时效已改变，请重新确认。" }
        val now = System.currentTimeMillis()
        val arrival = Math.addExact(now, fresh.delayMillis)
        val serialized = items.map { ItemSerializer.serializeNbt(it) ?: error("物品序列化失败，未托运。") }
        val shipment = PostalShipment(UUID.randomUUID().toString(), source, target, serialized, fresh.currency, fresh.fee, now, arrival)
        val oldBalance = CurrencyManager.getBalance(player, fresh.currency)
        require(CurrencyManager.removeBalance(player, fresh.currency, fresh.fee)) { "${currencyName(fresh.currency)}不足，或扣费失败。" }
        selected.keys.forEach { warehouse.remove(it) }
        expected.postalShipments[shipment.id] = shipment
        try {
            persist(expected)
        } catch (e: Exception) {
            expected.postalShipments.remove(shipment.id)
            warehouse.putAll(selected)
            CurrencyManager.setBalance(player, fresh.currency, oldBalance)
            warning("邮递保存失败: ${e.message}")
            error("保存失败，托运已撤回，请稍后重试。")
        }
        return "托运成功：${fresh.slots} 格，支付 ${fresh.fee} ${currencyName(fresh.currency)}，约 ${kotlin.math.ceil(fresh.delayMillis / 60000.0).toLong()} 分钟送达。"
    }

    fun claim(player: Player, expected: PlayerData, id: String): String {
        check(Bukkit.isPrimaryThread())
        require(player.getData() === expected) { "存档已经切换，请重新打开邮递面板。" }
        val shipment = expected.postalShipments[id] ?: error("这份托运单已签收或不存在。")
        require(BaseManager.baseMap.containsKey(shipment.targetBase)) { "目标基地已移除，请联系管理员。" }
        val now = System.currentTimeMillis()
        require(now >= shipment.arrivalAt) { "物品尚未送达。" }
        require(shipment.currency == "money" || shipment.currency == "point") { "托运单货币无效。" }
        val fee = PostalConfig.overdue(shipment, now)
        val oldContents = expected.warehouseContents[shipment.targetBase]
        val contents = oldContents ?: linkedMapOf()
        val free = (1..WarehouseConfig.getMaxSlots(player, shipment.targetBase))
            .filter { !contents.containsKey(it) }.take(shipment.items.size)
        require(shipment.items.isNotEmpty() && free.size == shipment.items.size) { "目标基地仓库空间不足，请先腾出 ${shipment.items.size} 个空格。" }
        require(shipment.items.all { ItemSerializer.deserializeAny(it) != null }) { "托运物品数据无法读取，请联系管理员。" }
        val oldBalance = CurrencyManager.getBalance(player, shipment.currency)
        val hadPostalReceipt = shipment.targetBase in expected.postalReceivedBases
        require(CurrencyManager.removeBalance(player, shipment.currency, fee)) { "签收需支付超时费 $fee ${currencyName(shipment.currency)}，余额不足。" }
        val updated = LinkedHashMap(contents)
        free.zip(shipment.items).forEach { (slot, item) -> updated[slot] = item }
        expected.warehouseContents[shipment.targetBase] = updated
        expected.postalShipments.remove(id)
        // Only an empty, uninitialized warehouse needs protection from the legacy starter-grant heuristic.
        if (contents.isEmpty() && shipment.targetBase !in expected.grantedStartItems) {
            expected.postalReceivedBases.add(shipment.targetBase)
        }
        try {
            persist(expected)
        } catch (e: Exception) {
            if (oldContents == null) expected.warehouseContents.remove(shipment.targetBase)
            else expected.warehouseContents[shipment.targetBase] = oldContents
            expected.postalShipments[id] = shipment
            if (!hadPostalReceipt) expected.postalReceivedBases.remove(shipment.targetBase)
            CurrencyManager.setBalance(player, shipment.currency, oldBalance)
            warning("签收保存失败: ${e.message}")
            error("保存失败，签收已撤回，请稍后重试。")
        }
        return "签收成功，物品已转入 ${shipment.targetBase} 仓库；超时费 $fee ${currencyName(shipment.currency)}。"
    }

    private fun requireEmptyBackpack(item: ItemStack) {
        val tag = item.getItemTag()
        val type = tag[BackpackConfig.tag]?.asString()
        val id = tag[BackpackConfig.uuidTag]?.asString()
        if (type == null && id == null) return
        require(type != null && BackpackConfig.types.containsKey(type)) { "背包类型无法读取，禁止邮递。" }
        if (id == null) return // UUID is assigned on first opening; an unopened backpack has no cargo.
        require(!BackpackManager.activeSessions.containsKey(id)) { "背包仍在使用中，请先关闭背包。" }
        val backpack = BackpackManager.mapper.findOneByKey(PlayerBackpack(id, type, "[]", 0)) ?: return
        val contents = runCatching { JsonParser.parseString(backpack.content) }.getOrNull()
        require(contents != null && contents.isJsonArray) { "背包内容无法读取，禁止邮递。" }
        require(contents.asJsonArray.all { it.isJsonNull }) { "请先清空背包，再分别托运其中的物品。" }
    }

    /** Reject recoverable nested cargo rather than letting it bypass per-item restrictions and pricing. */
    private fun requireEmptyWeapon(item: ItemStack) {
        val tag = item.getItemTag()
        fun emptyList(value: ItemTagData?): Boolean = value == null || when (value.type) {
            ItemTagType.LIST -> value.asList().isEmpty()
            ItemTagType.STRING -> value.asString().isBlank()
            else -> false
        }
        requireUnchargedCrossbow(item.itemMeta as? CrossbowMeta)
        val gunData = tag.getDeep("sertraline_data.gun")
        if (gunData != null) {
            val gun = if (gunData.type == ItemTagType.COMPOUND) gunData.asCompound()
                else error("枪械数据无法读取，禁止邮递。")
            val addons = gun["addons"]
            require(addons == null || (addons.type == ItemTagType.COMPOUND && addons.asCompound().isEmpty())) {
                "请先卸下枪械配件，再分别托运。"
            }
            require(gun["mag"]?.asString().isNullOrBlank() && emptyList(gun["magAmmo"]) &&
                (gun["chamber"]?.asInt() ?: 0) == 0 && gun["chamberAmmoId"]?.asString().isNullOrBlank()) {
                "请先卸下枪械弹匣并退净弹药，再分别托运。"
            }
        }
        val magazine = tag.getDeep("sertraline_data.mag")
        if (magazine != null) {
            val data = if (magazine.type == ItemTagType.COMPOUND) magazine.asCompound()
                else error("弹匣数据无法读取，禁止邮递。")
            require(emptyList(data["ammo"])) { "请先退净弹匣内的子弹，再分别托运。" }
        }
        requireLegacyMagazineEmpty(tag["cmag"])
    }

    private fun requireLegacyMagazineEmpty(value: ItemTagData?) {
        fun payload(raw: ItemTagData?): Any? = when (raw?.type) {
            null -> null
            ItemTagType.STRING -> raw.asString()
            ItemTagType.LIST -> raw.asList().map { entry ->
                if (entry.type == ItemTagType.STRING) entry.asString() else entry
            }
            else -> raw // Preserve unreadable values so the pure validator fails closed.
        }
        val decoded = if (value?.type == ItemTagType.COMPOUND) {
            mapOf("filled" to payload(value.asCompound()["filled"]))
        } else payload(value)
        require(LegacyMagazinePayload.isEmpty(decoded)) { "请先退净旧版弹匣内的子弹，再分别托运。" }
    }

    private fun persist(data: PlayerData) {
        require(ProfileManager.getSharedData(data.uuid).activeProfileId == data.profileId) { "活动存档已改变。" }
        ProfileManager.saveProfileData(data.uuid, data.profileId, ProfileManager.stripSharedFields(data))
    }
}
