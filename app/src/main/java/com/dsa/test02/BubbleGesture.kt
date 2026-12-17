package com.dsa.test02

/**
 * v1.24: 플로팅 버블 제스처 규칙.
 *
 * 기존에는 탭 = 메뉴, 드래그 = 이동만 있었습니다. v1.24는 여기에
 * - 한 번 탭 = 메뉴(그대로),
 * - 두 번 탭 = 메뉴를 거치지 않고 바로 전체 화면 번역,
 * - 길게 누르기 = 방금 번역 다시 보기(캐시가 있을 때)
 * 를 더했습니다. 드래그(이동)는 예전과 같습니다.
 *
 * 한 번 탭은 두 번 탭일 가능성을 [DOUBLE_TAP_MS]만큼 기다린 뒤 메뉴를 엽니다.
 * 길게 누르기는 [LONG_PRESS_MS]를 넘겨 손을 떼지 않았을 때 바로 동작합니다.
 */
object BubbleGestureSpec {
    /** 두 번 탭으로 인정하는 간격(ms). 한 번 탭 메뉴도 이만큼 기다립니다. */
    const val DOUBLE_TAP_MS = 300L

    /** 길게 누르기로 인정하는 시간(ms). */
    const val LONG_PRESS_MS = 500L

    /** 이 거리(dp) 넘게 움직이면 탭이 아니라 드래그로 봅니다. */
    const val TAP_SLOP_DP = 10f
}

/**
 * 탭 두 번을 구분하는 작은 상태 기계.
 *
 * [onTap]이 `true`를 돌려주면 두 번째 탭(두 번 탭)이고, `false`면 단독 탭 후보입니다.
 * 단독 탭은 [confirmSingleTap]이 `true`를 돌려줄 때 확정됩니다.
 */
class BubbleTapTracker(private val doubleTapMs: Long = BubbleGestureSpec.DOUBLE_TAP_MS) {
    private var lastTapAt = Long.MIN_VALUE

    fun onTap(nowMs: Long): Boolean {
        val previous = lastTapAt
        if (previous != Long.MIN_VALUE && nowMs - previous <= doubleTapMs) {
            lastTapAt = Long.MIN_VALUE
            return true
        }
        lastTapAt = nowMs
        return false
    }

    fun confirmSingleTap(nowMs: Long): Boolean {
        val previous = lastTapAt
        if (previous == Long.MIN_VALUE) return false
        if (nowMs - previous >= doubleTapMs) {
            lastTapAt = Long.MIN_VALUE
            return true
        }
        return false
    }

    val hasPendingTap: Boolean get() = lastTapAt != Long.MIN_VALUE

    fun cancel() {
        lastTapAt = Long.MIN_VALUE
    }
}
