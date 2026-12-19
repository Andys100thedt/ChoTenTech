package io.github.zzzyyylllty.chotentech.util

import io.github.zzzyyylllty.chotentech.ChoTenTech.consoleSender
import io.github.zzzyyylllty.chotentech.ChoTenTech.devMode

/**
 * 开发日志：只在 `devMode` 打开时输出。
 *
 * 在调用线程直接输出，供插件禁用阶段的清理逻辑使用。
 */
fun devLog(input: String) {
    if (!devMode) return
    consoleSender.sendMessage(input.toComponent())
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
