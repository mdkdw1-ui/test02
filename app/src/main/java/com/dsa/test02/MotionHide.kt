package com.dsa.test02

/**
 * v1.24: 화면이 조금만 움직여도 번역 상자를 바로 지우던 문제를 잡는 규칙.
 *
 * v1.23까지는 220ms 간격 표본에서 6%만 달라져도 곧바로 숨겼습니다. 그래서 작은
 * 애니메이션(광고 배너, 커서, 시계)이나 미세한 밝기 변화에도 번역이 금방 사라졌습니다.
 *
 * v1.24는
 * - 번역이 뜬 직후 [GRACE_MS] 동안은 움직임을 무시하고(유예 시간),
 * - 임계치를 [HIDE_THRESHOLD](13%)로 올리고,
 * - 임계치를 넘는 표본이 연속 [REQUIRED_HITS]회 이어질 때만 숨깁니다(디바운스).
 *
 * 사용자가 메뉴에서 '번역 고정'을 켜면 화면이 움직여도 유지됩니다.
 *
 * Android 클래스에 기대지 않는 순수 코틀린이라 JVM 단위 테스트로 검증합니다.
 */
object MotionHidePolicy {
    /** 화면 표본 주기(ms). */
    const val POLL_MS = 220L

    /** 번역이 뜬 직후 움직임을 무시하는 유예 시간(ms). */
    const val GRACE_MS = 2_000L

    /** 한 표본에서 이 비율 넘게 바뀌어야 '화면이 움직였다'로 봅니다. */
    const val HIDE_THRESHOLD = 0.13f

    /** 임계치를 넘는 표본이 연속으로 이만큼 이어져야 숨깁니다. */
    const val REQUIRED_HITS = 2

    /** 오버레이가 덮은 칸을 뺄 때 사방으로 더 여유를 두는 픽셀. */
    const val MASK_PAD_PX = 8

    fun isMeaningfulChange(fraction: Float, threshold: Float = HIDE_THRESHOLD): Boolean =
        fraction >= threshold
}

/**
 * 유예 시간·연속 임계 횟수·고정 상태를 함께 판단하는 작은 상태 기계.
 *
 * 호출 순서: [restart] → ([evaluate] 반복). [evaluate]가 `shouldHide = true`를
 * 돌려주면 번역 상자를 숨기고, 호출한 쪽은 감시를 멈춥니다.
 */
class MotionHideTracker(
    private val graceMs: Long = MotionHidePolicy.GRACE_MS,
    private val threshold: Float = MotionHidePolicy.HIDE_THRESHOLD,
    private val requiredHits: Int = MotionHidePolicy.REQUIRED_HITS
) {
    data class Decision(
        val inGrace: Boolean,
        val streak: Int,
        val shouldHide: Boolean
    ) {
        val ignoredByGrace: Boolean get() = inGrace
    }

    private var shownAtMs = 0L
    private var streak = 0
    private var watching = false

    /** 번역이 (다시) 뜬 시각. 유예 시간과 연속 횟수를 여기서부터 셉니다. */
    fun restart(nowMs: Long) {
        shownAtMs = nowMs
        streak = 0
        watching = true
    }

    fun reset() {
        streak = 0
        watching = false
    }

    val isWatching: Boolean get() = watching

    fun evaluate(nowMs: Long, changedFraction: Float, pinned: Boolean): Decision {
        if (!watching) return Decision(inGrace = false, streak = 0, shouldHide = false)
        if (pinned) {
            // 고정 중에는 어떤 변화도 숨김으로 이어지지 않습니다.
            streak = 0
            return Decision(inGrace = false, streak = 0, shouldHide = false)
        }
        if (nowMs - shownAtMs < graceMs) {
            streak = 0
            return Decision(inGrace = true, streak = 0, shouldHide = false)
        }
        if (MotionHidePolicy.isMeaningfulChange(changedFraction, threshold)) {
            streak += 1
        } else {
            streak = 0
        }
        val hide = streak >= requiredHits
        val counted = streak
        if (hide) streak = 0
        return Decision(inGrace = false, streak = counted, shouldHide = hide)
    }
}
