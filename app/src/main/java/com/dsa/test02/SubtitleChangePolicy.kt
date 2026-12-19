package com.dsa.test02

import kotlin.math.abs

/**
 * v1.35: 동영상 자막 영역의 초경량 픽셀 변화 감지 규칙.
 *
 * v1.34는 700ms마다 프레임을 얻으면 **무조건** 비트맵을 만들고 ML Kit OCR을 돌렸습니다.
 * v1.35는 프레임을 얻은 직후(오버레이를 되돌린 직후) 자막 영역에서 픽셀 표본을 아주 드물게
 * 읽어([SAMPLE_COLS]×[SAMPLE_ROWS]) 작은 셀([CELL_COLS]×[CELL_ROWS])의 평균 밝기를 만들고,
 * 직전에 **OCR까지 돌린 프레임**과 비교해 달라진 셀이 하나라도 있으면([CELL_DELTA] 이상)
 * 그때만 비트맵 생성·OCR로 들어갑니다.
 *
 * - 자막이 잠깐 사라졌다 나타나는 경우를 놓치지 않도록, 바뀜이 없어도 [FORCE_OCR_TICKS] 번
 *   연속으로 건너뛰면 한 번은 무조건 OCR합니다.
 * - 자막이 사라진 뒤 두 번째 빈 프레임을 확인해야 상자를 지우는 [VideoSubtitleTracker] 규칙을
 *   위해, 서비스가 [forceNextOcr]로 다음 회차 OCR을 강제할 수 있습니다.
 * - 동영상 배경만 움직이고 자막이 그대로인 경우엔 OCR 결과가 같을 수 있으므로,
 *   [VideoSubtitleTracker]가 번역·렌더링을 한 번 더 거릅니다.
 *
 * Android 클래스에 기대지 않는 순수 코틀린이라 JVM 단위 테스트([V135LogicTest])로 검증합니다.
 */
object SubtitleChangePolicy {
    /** 자막 영역에서 가로로 읽는 픽셀 표본 수. */
    const val SAMPLE_COLS = 192

    /** 자막 영역에서 세로로 읽는 픽셀 표본 수. */
    const val SAMPLE_ROWS = 72

    /** 비교용 셀 가로 개수(표본 6개를 한 셀로 평균). */
    const val CELL_COLS = 32

    /** 비교용 셀 세로 개수(표본 6개를 한 셀로 평균). */
    const val CELL_ROWS = 12

    /** 셀 평균 밝기(0~255)가 이만큼 달라지면 '자막 영역이 바뀜'으로 봅니다. */
    const val CELL_DELTA = 10

    /** 바뀜이 없어도 이 횟수만큼 건너뛰면 다음 회차는 무조건 OCR합니다. */
    const val FORCE_OCR_TICKS = 8
}

/**
 * 자막 영역 셀 평균 밝기 배열을 직전 OCR 프레임과 비교하는 상태 기계.
 *
 * 호출 순서: ([evaluate] 반복). [Decision]이 [Decision.UNCHANGED]일 때만 비트맵·OCR을 건너뜁니다.
 */
class SubtitleChangeDetector(
    private val cellDelta: Int = SubtitleChangePolicy.CELL_DELTA,
    private val forceEvery: Int = SubtitleChangePolicy.FORCE_OCR_TICKS
) {
    enum class Decision {
        /** 첫 프레임(기준 없음) → OCR합니다. */
        FIRST,

        /** 달라진 셀이 있음 → OCR합니다. */
        CHANGED,

        /** 직전 OCR 프레임과 사실상 같음 → 비트맵·OCR을 건너뜁니다. */
        UNCHANGED,

        /** 오래 건너뛰었거나 [forceNextOcr]로 강제 → OCR합니다. */
        FORCED
    }

    private var baseline: IntArray? = null
    private var skipped = 0
    private var forceNext = false

    /** 지금까지 연속으로 건너뛴 횟수(테스트·진단용). */
    val skippedRuns: Int get() = skipped

    fun hasBaseline(): Boolean = baseline != null

    @Synchronized
    fun evaluate(cells: IntArray): Decision {
        val previous = baseline
        if (previous == null || previous.size != cells.size) {
            baseline = cells.copyOf()
            skipped = 0
            forceNext = false
            return Decision.FIRST
        }
        if (forceNext) {
            forceNext = false
            baseline = cells.copyOf()
            skipped = 0
            return Decision.FORCED
        }
        if (changed(previous, cells)) {
            baseline = cells.copyOf()
            skipped = 0
            return Decision.CHANGED
        }
        skipped++
        if (forceEvery > 0 && skipped >= forceEvery) {
            baseline = cells.copyOf()
            skipped = 0
            return Decision.FORCED
        }
        return Decision.UNCHANGED
    }

    /** 다음 [evaluate]는 반드시 OCR로 가게 합니다(빈 자막 2회 확인·수동 복귀 등). */
    @Synchronized
    fun forceNextOcr() {
        forceNext = true
    }

    @Synchronized
    fun reset() {
        baseline = null
        skipped = 0
        forceNext = false
    }

    private fun changed(previous: IntArray, current: IntArray): Boolean {
        for (i in previous.indices) {
            if (abs(previous[i] - current[i]) >= cellDelta) return true
        }
        return false
    }

    companion object {
        fun needsOcr(decision: Decision): Boolean = decision != Decision.UNCHANGED
    }
}
