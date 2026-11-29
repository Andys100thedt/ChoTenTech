package io.github.zzzyyylllty.chotentech.util

import io.github.zzzyyylllty.chotentech.function.CurrencyManager
import io.github.zzzyyylllty.chotentech.function.kether.evalKether
import me.clip.placeholderapi.PlaceholderAPI
import org.bukkit.Bukkit
import org.bukkit.entity.Player
import taboolib.common.platform.function.warning
import taboolib.module.configuration.Configuration

object CurrencyUtil {

    data class CurrencyEntry(
        val id: String,
        val type: String,
        val displayName: String,
        val papi: String?,
        val actionsRemove: List<String>?,
        val actionsDeny: List<String>?,
        val actionsRestore: List<String>?,
    )

    private val currencies = linkedMapOf<String, CurrencyEntry>()

    fun load(config: Configuration) {
        currencies.clear()
        for (key in config.getKeys(false)) {
            try {
                val sec = config.getConfigurationSection(key) ?: continue
                val type = sec.getString("type")?.uppercase() ?: continue
                val displayName = sec.getString("display-name") ?: key
                val papi = sec.getString("papi")
                val actionsSec = sec.getConfigurationSection("actions")
                val actionsRemove = actionsSec?.getStringList("remove")
                val actionsDeny = actionsSec?.getStringList("deny")
                val actionsRestore = actionsSec?.getStringList("restore")
                currencies[key] = CurrencyEntry(key, type, displayName, papi, actionsRemove, actionsDeny, actionsRestore)
            } catch (e: Exception) {
                warning("加载货币 $key 失败: ${e.message}")
            }
        }
    }

    fun getCurrency(id: String): CurrencyEntry? = currencies[id]

    fun currencyIds(): List<String> = currencies.keys.toList()

    /** A wipe is only allowed when it can both remove and later restore this currency. */
    fun canWipe(currencyId: String): Boolean {
        val entry = currencies[currencyId] ?: return false
        return when (entry.type) {
            "PLUGIN" -> entry.id in CurrencyManager.types
            "PAPI" -> Bukkit.getPluginManager().isPluginEnabled("PlaceholderAPI") &&
                !entry.papi.isNullOrBlank() && !entry.actionsRemove.isNullOrEmpty() &&
                !entry.actionsRestore.isNullOrEmpty()
            else -> false
        }
    }

    fun canRestore(currencyId: String): Boolean {
        val entry = currencies[currencyId] ?: return false
        return when (entry.type) {
            "PLUGIN" -> entry.id in CurrencyManager.types
            "PAPI" -> Bukkit.getPluginManager().isPluginEnabled("PlaceholderAPI") &&
                !entry.papi.isNullOrBlank() && !entry.actionsRestore.isNullOrEmpty()
            else -> false
        }
    }

    /** Returns null when a balance cannot be read, rather than silently treating it as zero. */
    fun readBalance(player: Player, currencyId: String): Double? {
        val entry = currencies[currencyId] ?: return null
        val balance = when (entry.type) {
            "PLUGIN" -> {
                if (entry.id !in CurrencyManager.types || !CurrencyManager.hasData(player)) return null
                CurrencyManager.getBalance(player, entry.id).toDouble()
            }
            "PAPI" -> {
                if (entry.papi.isNullOrBlank() || !Bukkit.getPluginManager().isPluginEnabled("PlaceholderAPI")) return null
                PlaceholderAPI.setPlaceholders(player, entry.papi).toDoubleOrNull() ?: return null
            }
            else -> return null
        }
        return balance.takeIf { it.isFinite() && it >= 0.0 }
    }

    fun getBalance(player: Player, currencyId: String): Double {
        return readBalance(player, currencyId) ?: 0.0
    }

    fun hasBalance(player: Player, currencyId: String, amount: Double): Boolean {
        return getBalance(player, currencyId) >= amount
    }

    fun remove(player: Player, currencyId: String, amount: Double): Boolean {
        val entry = currencies[currencyId] ?: return false
        if (!amount.isFinite() || amount < 0.0) return false
        if (amount == 0.0) return true
        return when (entry.type) {
            "PLUGIN" -> amount % 1.0 == 0.0 && CurrencyManager.removeBalance(player, entry.id, amount.toLong())
            "PAPI" -> {
                val scripts = entry.actionsRemove
                if (scripts.isNullOrEmpty() || readBalance(player, currencyId) == null) return false
                try {
                    scripts.evalKether(player, mapOf(
                        "amount" to amount,
                        "money" to amount,
                        "needMoney" to amount,
                        "currentMoney" to getBalance(player, currencyId),
                        "displayName" to entry.displayName,
                        "currencyId" to currencyId,
                    )).get()
                    val remaining = readBalance(player, currencyId) ?: return false
                    remaining < 0.000001
                } catch (e: Exception) {
                    warning("货币扣除失败 ($currencyId, $amount): ${e.message}")
                    false
                }
            }
            else -> false
        }
    }

    /**
     * Restores a wiped balance to its captured value. PAPI restore scripts should set the
     * balance to `amount` (idempotently), so a retry cannot duplicate currency.
     */
    fun restore(player: Player, currencyId: String, amount: Double): Boolean {
        val entry = currencies[currencyId] ?: return false
        if (!amount.isFinite() || amount < 0.0 || !canRestore(currencyId)) return false
        return when (entry.type) {
            "PLUGIN" -> {
                if (amount % 1.0 != 0.0 || amount > Long.MAX_VALUE.toDouble()) return false
                CurrencyManager.setBalance(player, entry.id, amount.toLong())
                readBalance(player, currencyId) == amount
            }
            "PAPI" -> {
                val scripts = entry.actionsRestore ?: return false
                try {
                    scripts.evalKether(player, mapOf(
                        "amount" to amount,
                        "money" to amount,
                        "needMoney" to amount,
                        "currentMoney" to amount,
                        "displayName" to entry.displayName,
                        "currencyId" to currencyId,
                    )).get()
                    val restored = readBalance(player, currencyId) ?: return false
                    kotlin.math.abs(restored - amount) < 0.000001
                } catch (e: Exception) {
                    warning("货币还原失败 ($currencyId, $amount): ${e.message}")
                    false
                }
            }
            else -> false
        }
    }

    fun formatAmount(player: Player, currencyId: String, amount: Double): String {
        val entry = currencies[currencyId] ?: return "$amount"
        return "${entry.displayName} $amount"
    }
}
