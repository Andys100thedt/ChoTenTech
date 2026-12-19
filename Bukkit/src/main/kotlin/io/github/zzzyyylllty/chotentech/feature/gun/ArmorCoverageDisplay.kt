package io.github.zzzyyylllty.chotentech.feature.gun

import io.github.zzzyyylllty.chotentech.data.BodyHitRegion

/** 合并护甲覆盖范围的显示文案，不影响实际命中和防护判定。 */
internal fun formatArmorCoverage(regions: Collection<BodyHitRegion>): List<String> {
    val covered = regions.toSet()
    if (covered.containsAll(BodyHitRegion.values().toSet())) return listOf("全身")

    val grouped = mutableListOf<String>()
    var armsAdded = false
    var legsAdded = false
    for (region in BodyHitRegion.values()) {
        when (region) {
            BodyHitRegion.LEFT_ARM, BodyHitRegion.RIGHT_ARM -> {
                if (!armsAdded) {
                    val arms = covered.contains(BodyHitRegion.LEFT_ARM) && covered.contains(BodyHitRegion.RIGHT_ARM)
                    if (arms) grouped += "双臂"
                    else {
                        if (BodyHitRegion.LEFT_ARM in covered) grouped += BodyHitRegion.LEFT_ARM.displayName
                        if (BodyHitRegion.RIGHT_ARM in covered) grouped += BodyHitRegion.RIGHT_ARM.displayName
                    }
                    armsAdded = true
                }
            }
            BodyHitRegion.LEFT_LEG, BodyHitRegion.RIGHT_LEG -> {
                if (!legsAdded) {
                    val legs = covered.contains(BodyHitRegion.LEFT_LEG) && covered.contains(BodyHitRegion.RIGHT_LEG)
                    if (legs) grouped += "双腿"
                    else {
                        if (BodyHitRegion.LEFT_LEG in covered) grouped += BodyHitRegion.LEFT_LEG.displayName
                        if (BodyHitRegion.RIGHT_LEG in covered) grouped += BodyHitRegion.RIGHT_LEG.displayName
                    }
                    legsAdded = true
                }
            }
            else -> if (region in covered) grouped += region.displayName
        }
    }
    return grouped
}
