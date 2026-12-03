package io.github.zzzyyylllty.chotentech.feature.gun

import taboolib.common.platform.function.warning
import taboolib.module.configuration.Configuration
import java.util.concurrent.ConcurrentHashMap

/**
 * 枪械配置的统一读取工具：`gun-mechanism.yml`（[Configuration]）与 Sertraline 物品段（`Map`）
 * 共用同一套「宽容解析 + 正式告警」规则。
 *
 * 规则：
 * - **缺键**：静默返回缺省值（缺键是正常写法，不告警）。
 * - **写了但非法**：返回缺省值并输出**正式 warning**（正式服控制台可见）。
 *   数字一律拒绝 `NaN` / `Infinity`：`toDoubleOrNull()` 会把 `"NaN"` 解析成 NaN，
 *   以前它能一路流进散布 / 后坐计算，表现为子弹全部消失或视角乱飞。
 * - **数字类型宽容**：snakeyaml 给出的同一个数字可能是 Int / Long / Double / 字符串，统一走 `toString()`。
 *
 * 告警按内容去重（[warn]）：物品段解析器也会在**每次构建物品**时被 item/ 下的段落处理器调用，
 * 不去重的话一条写错的配置会随着每次发物品刷屏。[resetWarnings] 在整轮重载开始时清空。
 */
internal object GunConfigReader {

    /** 已输出过的告警（去重用）；上限防止异常配置把集合无限撑大。 */
    private val reported = ConcurrentHashMap.newKeySet<String>()
    private const val MAX_REPORTED = 2048

    /** 当前解析上下文（如 `gun ofn_pistol` / `gun-mechanism.yml`），拼进告警便于定位。 */
    private val context = ThreadLocal<String?>()

    /** 在 [label] 上下文中执行 [block]：期间的数值告警会带上该前缀。可嵌套，退出时恢复外层。 */
    inline fun <T> withContext(label: String, block: () -> T): T {
        val previous = enter(label)
        try {
            return block()
        } finally {
            exit(previous)
        }
    }

    @PublishedApi
    internal fun enter(label: String): String? {
        val previous = context.get()
        context.set(label)
        return previous
    }

    @PublishedApi
    internal fun exit(previous: String?) {
        if (previous == null) context.remove() else context.set(previous)
    }

    /** 正式告警（按内容去重）。配置解析 / 校验类问题一律走这里，不再只写 devLog。 */
    fun warn(message: String) {
        if (reported.size >= MAX_REPORTED) reported.clear()
        if (reported.add(message)) warning(message)
    }

    /** 整轮重载开始时调用：新一轮加载里同样的错误需要重新报出来。 */
    fun resetWarnings() {
        reported.clear()
    }

    /** 「写了但非法」的统一告警（带当前解析上下文）；解析器做额外范围校验时也走这里。 */
    fun invalid(key: String, raw: Any?, def: Any?, expect: String) {
        val where = context.get()?.let { "$it: " }.orEmpty()
        warn("[Gun] ${where}配置项 `$key` 的值 '$raw' 不是$expect，已使用缺省值 $def")
    }

    // ==================== 原始值解析 ====================

    /** 有限数字；缺失返回 [def]，非法（含 NaN / Infinity）告警后返回 [def]。 */
    fun dblOf(raw: Any?, key: String, def: Double): Double {
        val text = raw?.toString()?.trim()
        if (text.isNullOrEmpty()) return def
        val value = text.toDoubleOrNull()
        if (value == null || !value.isFinite()) {
            invalid(key, raw, def, "有限数字")
            return def
        }
        return value
    }

    fun intOf(raw: Any?, key: String, def: Int): Int {
        val text = raw?.toString()?.trim()
        if (text.isNullOrEmpty()) return def
        val value = text.toDoubleOrNull()
        if (value == null || !value.isFinite()) {
            invalid(key, raw, def, "有限数字")
            return def
        }
        return value.toInt()
    }

    fun longOf(raw: Any?, key: String, def: Long): Long {
        val text = raw?.toString()?.trim()
        if (text.isNullOrEmpty()) return def
        val value = text.toDoubleOrNull()
        if (value == null || !value.isFinite()) {
            invalid(key, raw, def, "有限数字")
            return def
        }
        return value.toLong()
    }

    fun boolOf(raw: Any?, key: String, def: Boolean): Boolean =
        when (raw?.toString()?.trim()?.lowercase()) {
            null, "" -> def
            "true", "yes", "on", "1" -> true
            "false", "no", "off", "0" -> false
            else -> {
                invalid(key, raw, def, "布尔值（true/false）")
                def
            }
        }

    /** 字符串：缺失或空串返回 [def]（与两套旧实现一致）。调用方需要 trim 时自行处理。 */
    fun strOf(raw: Any?, def: String): String {
        val text = raw?.toString() ?: return def
        return if (text.isEmpty()) def else text
    }

    // ==================== Map（Sertraline 物品段） ====================

    fun dbl(map: Map<*, *>, key: String, def: Double): Double = dblOf(map[key], key, def)

    fun int(map: Map<*, *>, key: String, def: Int): Int = intOf(map[key], key, def)

    fun bool(map: Map<*, *>, key: String, def: Boolean): Boolean = boolOf(map[key], key, def)

    fun str(map: Map<*, *>, key: String, def: String): String = strOf(map[key], def)

    // ==================== Configuration（gun-mechanism.yml） ====================

    private fun Configuration.rawOf(path: String): String? = try {
        getString(path)
    } catch (_: Exception) {
        null
    }

    fun dbl(config: Configuration, path: String, def: Double): Double = dblOf(config.rawOf(path), path, def)

    fun int(config: Configuration, path: String, def: Int): Int = intOf(config.rawOf(path), path, def)

    fun long(config: Configuration, path: String, def: Long): Long = longOf(config.rawOf(path), path, def)

    fun bool(config: Configuration, path: String, def: Boolean): Boolean = boolOf(config.rawOf(path), path, def)

    /** `gun-mechanism.yml` 的字符串：额外 trim（与旧 GunSettings 行为一致）。 */
    fun str(config: Configuration, path: String, def: String): String {
        val value = config.rawOf(path)?.trim()
        return if (value.isNullOrEmpty()) def else value
    }
}
