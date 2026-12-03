package io.github.zzzyyylllty.chotentech.feature.gun

/**
 * 枪械系统的统一重载入口。
 *
 * 以前 `/ctt reload`（ChoTenTech.reloadCustomConfig）与 Sertraline 重载
 * （[GunExampleItems.onSertralineReload]）各写一份流程，且都有问题：
 * - `/ctt reload` 先 [GunRegistry.reload] 后 [GunSettings.load]，枪械段缺 `heatCapacity` 等键时
 *   取到的是**上一份**全局热量配置；
 * - Sertraline 重载只重建注册表，不清运行时状态，旧 GunData / 旧容量 / 旧读条跨代存活。
 *
 * 现在两处都只调用 [reloadAll]，顺序固定。
 */
object GunSystem {

    /**
     * 按固定顺序重载枪械系统：
     * 1. [GunSettings.load]（含 GunTuning 的 combat 段）—— 注册表解析依赖其中的全局缺省；
     * 2. [GunRegistry.reload]（含 addons-setting.yml）；
     * 3. 清运行时状态（读条、对话框登记、热量镜像等）并关闭所有还开着的枪械界面；
     * 4. 清包输入限流窗口。
     *
     * 调用前应已完成 Sertraline 物品的加载（示例物品 [GunExampleItems.load]）。
     */
    fun reloadAll() {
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
            // 限流窗口也属于运行时状态，重载时一并清掉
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
