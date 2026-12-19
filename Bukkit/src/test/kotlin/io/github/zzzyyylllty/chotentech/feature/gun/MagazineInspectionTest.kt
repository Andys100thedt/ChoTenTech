package io.github.zzzyyylllty.chotentech.feature.gun

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class MagazineInspectionTest {
    @Test
    fun `approximate inspection applies each boundary consistently`() {
        val magazine = MagData(id = "test", caliber = "test", capacity = 100)
        val cases = mapOf(
            0 to "空", 1 to "所剩无几", 19 to "所剩无几", 20 to "不足一半", 39 to "不足一半",
            40 to "大约一半", 59 to "大约一半", 60 to "超过一半", 79 to "超过一半",
            80 to "几乎全满", 99 to "几乎全满", 100 to "满",
        )
        for ((count, expected) in cases) {
            val ammo = List(count) { "test_ammo" }
            repeat(4) {
                assertEquals(expected, MagazineCore.inspectionCountText(magazine, ammo).substringAfter('>'), "rounds=$count")
            }
        }
    }
}
