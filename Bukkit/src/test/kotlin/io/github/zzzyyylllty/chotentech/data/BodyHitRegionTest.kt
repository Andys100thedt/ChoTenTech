package io.github.zzzyyylllty.chotentech.data

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class BodyHitRegionTest {
    @Test
    fun regionsAndParents() {
        fun check(height: Double, side: Double, front: Double, name: String, part: String) {
            val region = BodyHitRegion.resolve(height, side, front)
            assertEquals(name, region.displayName)
            assertEquals(part, region.part)
        }
        check(.96, .0, .0, "头顶", "HEAD")
        check(.92, .0, .3, "眼部", "HEAD")
        check(.89, .0, .3, "面部", "HEAD")
        check(.92, -.3, .0, "颞部", "HEAD")
        check(.84, .0, .3, "下颚", "HEAD")
        check(.80, .0, .3, "脖子", "HEAD")
        check(.92, .0, -.3, "后脑勺", "HEAD")
        check(.58, .0, .3, "上身", "BODY")
        check(.55, .0, .3, "胃部", "STOMACH")
        check(.65, .0, -.3, "背部", "BODY")
        check(.76, .20, .3, "肩膀", "BODY")
        check(.40, .0, .3, "胃部", "STOMACH")
        check(.76, .21, .3, "左臂", "LARM")
        check(.50, -.21, .3, "右臂", "RARM")
        check(.39, .1, .3, "左腿", "LLEG")
        check(.39, -.1, .3, "右腿", "RLEG")
        assertEquals(BodyParts.defaults.keys, BodyHitRegion.values().map { it.part }.toSet())
    }
}
