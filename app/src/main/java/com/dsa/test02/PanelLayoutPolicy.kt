package com.dsa.test02

/**
 * v1.33: 플로팅 패널(메뉴·기록·결과)이 작은 화면·가로 화면에서도 화면 밖으로 잘리지 않도록
 * 높이를 제한하고 스크롤로 돌리는 순수 계산입니다.
 *
 * - 메뉴는 화면 높이의 [MENU_MAX_RATIO] 안에서만 펼치고 넘치면 스크롤합니다.
 * - 결과 창은 [RESULT_MAX_RATIO] 안에서 번역문을 스크롤합니다.
 * - 기록 창은 [HISTORY_MAX_RATIO]와 [HISTORY_MAX_DP] 중 작은 쪽으로 제한합니다.
 *
 * Android 클래스에 기대지 않는 순수 코틀린이라 JVM 단위 테스트([V133LogicTest])로 검증합니다.
 */
object PanelLayoutPolicy {
    const val MENU_MAX_RATIO = 0.86f
    const val RESULT_MAX_RATIO = 0.78f
    const val HISTORY_MAX_RATIO = 0.72f
    const val HISTORY_MAX_DP = 560f

    /** 화면 높이 기준 최대 패널 높이(px). 화면이 아주 작아도 최소 [minPx] 는 남깁니다. */
    fun maxHeight(screenHeightPx: Int, ratio: Float, minPx: Int = 1): Int {
        if (screenHeightPx <= 0) return minPx.coerceAtLeast(1)
        val limit = (screenHeightPx * ratio.coerceIn(0.2f, 1f)).toInt()
        return limit.coerceAtLeast(minPx).coerceAtMost(screenHeightPx)
    }

    /** 내용 높이가 한도를 넘으면 한도로 자르고, 아니면 내용 높이 그대로. */
    fun cappedHeight(contentHeightPx: Int, maxHeightPx: Int): Int {
        val content = contentHeightPx.coerceAtLeast(0)
        val max = maxHeightPx.coerceAtLeast(1)
        return if (content > max) max else content
    }

    /** 내용이 한도를 넘어 스크롤이 필요한지. */
    fun needsScroll(contentHeightPx: Int, maxHeightPx: Int): Boolean =
        contentHeightPx > maxHeightPx.coerceAtLeast(0)

    /** 기록 창 높이: 화면 비율 한도와 dp 한도 중 작은 쪽(px). */
    fun historyHeight(screenHeightPx: Int, maxDpPx: Int): Int {
        val byRatio = maxHeight(screenHeightPx, HISTORY_MAX_RATIO)
        val byDp = maxDpPx.coerceAtLeast(1)
        return minOf(byRatio, byDp).coerceAtLeast(1)
    }

    /** 같은 줄의 버튼 [count] 개가 여백 [gapPx] 를 두고 나눠 가질 폭(px, 최소 1). */
    fun equalButtonWidth(totalWidthPx: Int, count: Int, gapPx: Int): Int {
        if (count <= 0) return 0
        val gaps = gapPx.coerceAtLeast(0) * (count - 1)
        return ((totalWidthPx.coerceAtLeast(0) - gaps) / count).coerceAtLeast(1)
    }
}
