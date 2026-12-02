package io.github.zzzyyylllty.chotentech.util

import io.github.zzzyyylllty.chotentech.ChoTenTech.consoleSender
import io.github.zzzyyylllty.chotentech.ChoTenTech.devMode
import taboolib.common.platform.function.submitAsync

/**
 * 开发日志：只在 `devMode` 打开时输出。
 *
 * 先在调用线程判断开关再 `submitAsync`：关闭调试时不再为每条日志创建一个异步任务
 * （枪械热路径每发子弹 / 每次命中都会调用，以前即使不输出也要排一次任务）。
 */
fun devLog(input: String) {
    if (!devMode) return
    submitAsync { if (devMode) consoleSender.sendMessage(input.toComponent()) }
}

/**
 * 延迟拼接版本：`devMode` 关闭时连字符串都不拼。
 *
 * 热路径（每发子弹 / 每次命中 / 每 tick）一律用这个：`devLog { "命中 $target" }`。
 */
inline fun devLog(block: () -> String) {
    if (devMode) devLog(block())
}

fun devMode(b: Boolean) {
    devMode = b
}
