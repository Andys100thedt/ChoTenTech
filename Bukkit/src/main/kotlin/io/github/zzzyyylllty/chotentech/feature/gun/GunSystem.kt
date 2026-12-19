package io.github.zzzyyylllty.chotentech.feature.gun

import io.github.zzzyyylllty.chotentech.feature.gun.item.GunItemProcessors
import io.github.zzzyyylllty.sertraline.event.SertralineReloadEvent
import taboolib.common.platform.event.SubscribeEvent

object GunSystem {

    @SubscribeEvent
    fun onSertralineReload(event: SertralineReloadEvent) {
        reloadAll()
    }

    /** Sertraline 管理工作区文件。两种重载都从其当前物品表重建注册表。 */
    fun reloadAll() {
        // Sertraline 重载可能清空处理器，按名称重新注册 Bukkit 扩展。
        GunItemProcessors.register()
        // 新一轮加载里同样的配置错误需要重新报出来
        GunConfigReader.resetWarnings()
        GunSettings.load()
        GunRegistry.reload()
        // 运行时状态跨代存活会把旧 GunData / 旧容量 / 旧读条带进新配置：
        // 清状态（含读条动作、对话框登记、热量镜像）并关掉所有还开着的枪械界面。
        //
        // 这一步**必须回主线程**：`/ctt reload`（`reloadCustomConfig(async = true)`）与
        // Sertraline 的重载回调都可能跑在异步线程，而 clearAll / shutdown 会
        // `setItemInMainHand`、改写属性、`closeInventory`（后者在异步线程直接抛
        // IllegalStateException，被 shutdown 吞掉 → 菜单留着、刷新会话却没了）。
        onMain {
            GunStateManager.clearAll()
            GunMenuListener.shutdown()
            // 持枪玩家列表也随运行时状态重建
            GunPacketInput.forgetAll()
        }
    }

    /** 在主线程执行；已经在主线程就直接跑（[org.bukkit.Bukkit.isPrimaryThread]）。 */
    private inline fun onMain(crossinline block: () -> Unit) {
        if (org.bukkit.Bukkit.isPrimaryThread()) {
            block()
        } else {
            taboolib.common.platform.function.submit(async = false) { block() }
        }
    }
}
