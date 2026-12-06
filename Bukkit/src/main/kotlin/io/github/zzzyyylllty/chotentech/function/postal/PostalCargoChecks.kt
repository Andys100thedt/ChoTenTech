package io.github.zzzyyylllty.chotentech.function.postal

import org.bukkit.inventory.meta.CrossbowMeta

/** Charged projectiles must be mailed separately so their restrictions and prices are checked. */
internal fun requireUnchargedCrossbow(meta: CrossbowMeta?) {
    require(meta?.hasChargedProjectiles() != true) { "请先取出弩中的投射物，再分别托运。" }
}
