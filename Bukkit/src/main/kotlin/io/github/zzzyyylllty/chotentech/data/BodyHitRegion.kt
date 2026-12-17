package io.github.zzzyyylllty.chotentech.data

import kotlin.math.abs

/** 仅描述命中位置。耐久、伤害和状态仍使用 part。 */
enum class BodyHitRegion(val part: String, val displayName: String) {
    CROWN(BodyParts.HEAD, "头顶"),
    EYES(BodyParts.HEAD, "眼部"),
    FACE(BodyParts.HEAD, "面部"),
    TEMPLE(BodyParts.HEAD, "颞部"),
    JAW(BodyParts.HEAD, "下颚"),
    NECK(BodyParts.HEAD, "脖子"),
    BACK_OF_HEAD(BodyParts.HEAD, "后脑勺"),
    UPPER_TORSO(BodyParts.BODY, "上身"),
    BACK(BodyParts.BODY, "背部"),
    SHOULDER(BodyParts.BODY, "肩膀"),
    STOMACH(BodyParts.STOMACH, "胃部"),
    LEFT_ARM(BodyParts.LARM, "左臂"),
    RIGHT_ARM(BodyParts.RARM, "右臂"),
    LEFT_LEG(BodyParts.LLEG, "左腿"),
    RIGHT_LEG(BodyParts.RLEG, "右腿");

    companion object {
        /** height 为脚底到头顶的比例，side 和 forward 分别为向左、向前的方块距离。 */
        fun resolve(height: Double, side: Double, forward: Double): BodyHitRegion = when {
            height >= .80 -> when {
                height >= .96 -> CROWN
                height < .83 -> NECK
                abs(side) > abs(forward) -> TEMPLE
                forward < 0 -> BACK_OF_HEAD
                height < .87 -> JAW
                height >= .90 && height < .94 -> EYES
                else -> FACE
            }
            height < .40 -> if (side < 0) RIGHT_LEG else LEFT_LEG
            abs(side) > .20 -> if (side < 0) RIGHT_ARM else LEFT_ARM
            height < .58 -> STOMACH
            height >= .74 && abs(side) >= .13 -> SHOULDER
            forward < 0 -> BACK
            else -> UPPER_TORSO
        }
    }
}
