package io.github.zzzyyylllty.chotentech.feature.gun

import io.papermc.paper.math.Angle
import org.bukkit.entity.Player
import kotlin.math.abs

/**
 * 后坐回中与视角施加（从 [GunStateManager] 拆出）。
 *
 * 只负责「把 [PlayerGunState] 里的后坐偏移推进一 tick 并施加到视角」，
 * 后坐的**产生**（每发 kick）在 [GunShoot] 里。
 */
object GunRecoil {

    /**
     * 单 tick 允许施加的最大后坐视角变化（度）。
     *
     * 正常一发的 kick 远小于这个值（`recoilV 10 × 系数 1 × speed 0.35 × 0.1 ≈ 0.35°/tick`），
     * 这个上限只是防「状态被改坏 / 切枪残留」时一帧把镜头甩出去。
     */
    private const val MAX_STEP_DEGREES = 4.0

    /**
     * 服务端记录的 pitch 绝对值低于这个值时，**不预先夹取**，原样把增量交给客户端。
     *
     * 见 [applyViewDelta] 的「pitch 夹取」一节。
     */
    private const val PITCH_SAFE_LIMIT = 80.0

    /**
     * 后坐回中。
     *
     * 每 tick：
     * ```
     * velP  *= (1 - damping)
     * pitch += velP
     * pitch *= (1 - recovery)          // ADS 时用 recovery-ads；「延迟回中」窗口内跳过这一步
     * ```
     * 然后把 `pitch/yaw` 的**增量**以相对角度施加到玩家视角（见 [applyViewDelta]）。
     * 用增量而不是绝对值，是为了让「玩家自己转过的视角」不被每 tick 覆盖回去；
     * 增量之和在完全回中时为 0，所以准星最终会回到开火前的落点。
     *
     * ### P3：延迟回中（`recoil.recovery-delay`）
     * 最后一发之后的 `recovery-delay` 秒内**只衰减速度、不回中**（塔科夫 / COD 手感：
     * 枪先「顶住」一下再落回来）。停火超过 `recoil.reset-seconds` 时 `shotIndex` 已归零，
     * 此时整段后坐会自然回中。
     */
    fun tick(player: Player, state: PlayerGunState) {
        val oldPitch = state.recoilPitch
        val oldYaw = state.recoilYaw
        val idle = abs(oldPitch) < 1e-4 && abs(oldYaw) < 1e-4 &&
            abs(state.recoilVelP) < 1e-4 && abs(state.recoilVelY) < 1e-4
        if (idle) return

        val damping = GunSettings.recoil.damping.coerceIn(0.0, 0.99)
        val recovery = (if (state.ads) GunSettings.recoil.recoveryAds else GunSettings.recoil.recovery)
            .coerceIn(0.0, 0.99)

        state.recoilVelP *= (1.0 - damping)
        state.recoilVelY *= (1.0 - damping)
        state.recoilPitch += state.recoilVelP
        state.recoilYaw += state.recoilVelY

        val cap = GunSettings.recoil.maxAccumulation.coerceAtLeast(0.0)
        state.recoilPitch = state.recoilPitch.coerceIn(-cap, cap)
        state.recoilYaw = state.recoilYaw.coerceIn(-cap, cap)

        if (!inRecoveryDelay(state)) {
            state.recoilPitch *= (1.0 - recovery)
            state.recoilYaw *= (1.0 - recovery)
        }

        val dPitch = (state.recoilPitch - oldPitch)
        val dYaw = (state.recoilYaw - oldYaw)
        if (abs(dPitch) < 0.001 && abs(dYaw) < 0.001) return
        // 单 tick 的最大施加量：状态被外部改坏（切枪 / 重连 / 数值异常）时也不会一帧甩镜头
        val stepPitch = dPitch.coerceIn(-MAX_STEP_DEGREES, MAX_STEP_DEGREES)
        val stepYaw = dYaw.coerceIn(-MAX_STEP_DEGREES, MAX_STEP_DEGREES)
        val actual = applyViewDelta(player, stepYaw, -stepPitch)
        // 只记录服务端真正施加的增量；pitch 撞到 ±90° 时被截掉的部分不回记。
        state.recoilYaw = oldYaw + actual.first
        state.recoilPitch = oldPitch - actual.second
    }

    /**
     * 把残留的后坐偏移还回视角（清状态 / 关服时调用）。
     *
     * 用的是**相对角度**（见 [applyViewDelta]），只在客户端当前朝向上叠加反向增量，
     * 不会把玩家这期间自己转过的视角拽回去，所以不会出现切枪时的「视角回弹」。
     */
    fun restoreView(player: Player, state: PlayerGunState) {
        if (abs(state.recoilYaw) < 1e-4 && abs(state.recoilPitch) < 1e-4) return
        applyViewDelta(player, -state.recoilYaw, state.recoilPitch)
        state.recoilYaw = 0.0
        state.recoilPitch = 0.0
        state.recoilVelP = 0.0
        state.recoilVelY = 0.0
    }

    /** 是否还处在「最后一发之后不许回中」的延迟窗口内（墙钟，理由同 [PlayerGunState.lastShotMs]）。 */
    private fun inRecoveryDelay(state: PlayerGunState): Boolean {
        val delayMs = (GunSettings.recoil.recoveryDelay * 1000.0).toLong()
        if (delayMs <= 0L) return false
        if (state.shotIndex <= 0) return false
        if (state.lastShotMs <= 0L) return false
        val since = System.currentTimeMillis() - state.lastShotMs
        return since in 0 until delayMs
    }

    /**
     * 把视角偏移增量施加到玩家（主线程）。
     *
     * `dPitch` 传的是「pitch 增量」：正数 = 视角下压。开火时后坐让 `recoilPitch` 增大，
     * 所以要传 `-dPitch`（视角上抬）。异常一律吞掉（旧版本 / 特殊载具上 setRotation 可能失败）。
     *
     * ### 为什么必须发**相对**角度
     * `setRotation(Float, Float)` 发的是**绝对**朝向包：客户端被直接拨到「服务端记录的朝向 + 增量」。
     * 但服务端记录的朝向总是落后于客户端（玩家一直在转鼠标），每调一次，玩家刚转过的那一点视角
     * 就被拽回旧位置 —— 这就是切枪 / 开火时的「视角回弹」。`Angle.relative` 让客户端在
     * **它自己的当前朝向**上叠加增量，不会覆盖玩家的鼠标输入。
     *
     * ### 为什么**不再回读** `player.location`
     * rotation 是**客户端权威**的：`setRotation` 之后再读一次位置，读到的可能是「客户端自己转了多少」，
     * 被误算成我们施加的量写回 `recoilPitch`，镜头就会每 tick 在两点之间来回弹。
     * 现在只按「我们算出来的增量」结算，状态和施加量永远一致。
     *
     * ### pitch 夹取
     * 服务端的 pitch 落后于客户端，拿它预估「会不会撞到 ±90°」本身就不准：
     * 以前每次都按服务端值预夹，玩家快速上下甩鼠标时，被夹掉（或没被夹掉）的那部分会和客户端
     * 实际情况对不上，累积成一点点「回中后准星不回原位」的漂移。
     *
     * 现在只在服务端 pitch 已经接近极限（`|pitch| >= [PITCH_SAFE_LIMIT]`）时才保守夹取；
     * 其余情况原样把增量交给客户端，由客户端自己在 ±90° 处截断（单 tick 增量最多 [MAX_STEP_DEGREES]，
     * 离极限 10° 以上时不可能越界）。残余误差只发生在「贴着天顶 / 地面开火」这种极端姿态。
     */
    private fun applyViewDelta(player: Player, dYaw: Double, dPitch: Double): Pair<Double, Double> {
        return try {
            val oldPitch = player.location.pitch.toDouble()
            val appliedPitch = if (abs(oldPitch) < PITCH_SAFE_LIMIT) {
                dPitch
            } else {
                (oldPitch + dPitch).coerceIn(-90.0, 90.0) - oldPitch
            }
            player.setRotation(Angle.relative(dYaw.toFloat()), Angle.relative(appliedPitch.toFloat()))
            dYaw to appliedPitch
        } catch (_: Throwable) {
            0.0 to 0.0
        }
    }
}
