package io.github.zzzyyylllty.chotentech.feature.gun

import io.github.zzzyyylllty.chotentech.feature.gun.item.armorLore
import io.github.zzzyyylllty.chotentech.feature.gun.item.armorLevelText
import io.github.zzzyyylllty.chotentech.data.BodyHitRegion
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ArmorLoreTest {
    @Test
    fun levelBoundaries() {
        for ((raw, expected) in listOf(
            0.0 to "1", 4.0 to "1", 9.9 to "1", 10.0 to "1", 13.0 to "1+",
            40.0 to "4", 42.99 to "4", 43.0 to "4+", 44.99 to "4+", 45.0 to "5", 49.0 to "5"
        )) assertEquals(expected, armorLevelText(raw), "defenseLevel=$raw")
    }


    @Test
    fun vestLore() {
        val vest = ArmorData("vest", defense = 40.0, defenseLevel = 40.0, speed = -5.0,
            machineEfficiency = -4.0, part = listOf("UPPER_TORSO", "STOMACH"), partConfigured = true)
        val lines = armorLore(vest, "BODY", "陶瓷").map { it.replace(Regex("<[^>]+>"), "") }
        assertEquals(listOf("材料: 陶瓷", "防护部位: 上身、胃部", "防护等级: 4", "防御: 40",
            "人机功效: -4.00%", "移动速度: -5.00%"), lines)
    }

    @Test
    fun combinesPairedLimbsAndFullBodyCoverage() {
        assertEquals(
            listOf("双臂", "双腿"),
            formatArmorCoverage(listOf(
                BodyHitRegion.LEFT_ARM, BodyHitRegion.RIGHT_ARM,
                BodyHitRegion.LEFT_LEG, BodyHitRegion.RIGHT_LEG,
            )),
        )
        assertEquals(listOf("左臂", "右腿"), formatArmorCoverage(listOf(
            BodyHitRegion.LEFT_ARM, BodyHitRegion.RIGHT_LEG,
        )))
        assertEquals(listOf("全身"), formatArmorCoverage(BodyHitRegion.values().toList()))
    }
}
