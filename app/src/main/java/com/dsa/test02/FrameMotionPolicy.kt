package com.dsa.test02

import java.nio.ByteBuffer
import kotlin.math.abs

/**
 * v1.37: `Image.Plane[0]` 바이트 버퍼에서 **직접** 읽는 3×6 그리드 고속 화면 변화 감지
 * (참고: Arimacose/ScreenTranslation 의 저해상도 표본 비교 기법).
 *
 * ### 왜 필요했나
 * v1.36 동영상 자동 번역은 프레임을 얻을 때마다 [SubtitleChangePolicy] 표본(192×72개 픽셀)을
 * 읽고, 바뀐 경우에만 `Bitmap` 을 만들어 OCR을 돌렸습니다. 하지만 정지 화면(동영상 일시정지,
 * 멈춰 있는 자막 등)에서도 매 주기마다 13,000개 넘는 픽셀을 읽어 비교했습니다.
 *
 * v1.37 은 `Bitmap` 을 만들기 **전에** `Image.Plane[0]` 의 RGBA_8888 바이트 버퍼에서
 * 3열×6행 = 18칸의 블록 평균 밝기(루마) 시그니처만 뽑아 직전 프레임과 비교합니다.
 * 칸마다 가로·세로 [SAMPLES_PER_AXIS]개(총 64점)만 표본해 평균을 내므로 한 프레임에
 * 18×64 = 1,152점만 읽습니다(전체 픽셀 복사·비트맵 할당 없음).
 * - 변화가 임계치([CELL_DELTA]) 이상인 칸이 하나라도 있으면([MIN_CHANGED_CELLS]) 바로 OCR.
 * - 정지 화면이면 [Decision.UNCHANGED] → 서비스가 `Bitmap` 생성과 OCR 호출을 모두 건너뜁니다.
 * - 너무 오랫동안 건너뛰면([FORCE_AFTER_SKIPS]) 안전하게 한 번은 OCR합니다.
 * - 해상도(프레임 크기)가 바뀌면 [Decision.RESOLUTION_CHANGED] 로 바로 OCR합니다.
 * - 사용자가 직접 누른 수동 번역은 이 정책을 거치지 않고 항상 실행됩니다([CaptureService.capture]).
 *
 * `rowStride`(행 패딩)와 `pixelStride`(픽셀 간격)를 그대로 반영해 읽으므로 패딩이 있는
 * 기기 버퍼에서도 좌표가 어긋나지 않습니다. 버퍼 위치(position)는 건드리지 않는 절대 읽기입니다.
 *
 * Android 클래스에 기대지 않는 순수 코틀린이라 JVM 단위 테스트([V137LogicTest])로 검증합니다.
 */
object FrameMotionPolicy {
    /** 그리드 가로 칸 수. */
    const val GRID_COLS = 3

    /** 그리드 세로 칸 수. */
    const val GRID_ROWS = 6

    const val CELL_COUNT = GRID_COLS * GRID_ROWS

    /** 칸 평균 밝기(0~255)가 이 이상 다르면 그 칸이 바뀐 것으로 봅니다. */
    const val CELL_DELTA = 8

    /** 바뀐 칸이 이 개수 이상이면 화면이 바뀐 것으로 봅니다. */
    const val MIN_CHANGED_CELLS = 1

    /** 바뀜이 없어도 이 횟수만큼 연속으로 건너뛰면 다음 회차는 무조건 OCR합니다. */
    const val FORCE_AFTER_SKIPS = 30

    /** 한 칸의 평균을 낼 때 가로·세로로 각각 읽는 표본 개수(8×8 = 64점). */
    const val SAMPLES_PER_AXIS = 8

    /**
     * [buffer] (RGBA_8888, `Image.Plane[0]`)에서 [gridCols]×[gridRows] 칸의 평균 밝기 시그니처를
     * 읽습니다. 읽을 수 없으면(버퍼·스트라이드 이상, 영역이 그리드보다 작음 등) `null`.
     *
     * @param top 읽을 영역의 첫 행(프레임 기준).
     * @param rows 읽을 영역의 행 수.
     * @param left 읽을 영역의 첫 열(프레임 기준).
     * @param columnsWidth 읽을 영역의 열 수.
     */
    fun signatureFromPlane(
        buffer: ByteBuffer,
        width: Int,
        height: Int,
        rowStride: Int,
        pixelStride: Int = 4,
        top: Int = 0,
        rows: Int = height,
        left: Int = 0,
        columnsWidth: Int = width,
        gridCols: Int = GRID_COLS,
        gridRows: Int = GRID_ROWS
    ): IntArray? {
        if (width <= 0 || height <= 0 || rowStride <= 0 || pixelStride < 3) return null
        if (gridCols <= 0 || gridRows <= 0) return null
        val limit = buffer.limit()
        if (limit <= 0) return null
        val safeTop = top.coerceIn(0, height - 1)
        val safeRows = rows.coerceIn(1, height - safeTop)
        val safeLeft = left.coerceIn(0, width - 1)
        val safeWidth = columnsWidth.coerceIn(1, width - safeLeft)
        // 그리드 칸보다 읽을 영역이 작으면 칸을 나눌 수 없습니다.
        if (safeRows < gridRows || safeWidth < gridCols) return null

        val out = IntArray(gridCols * gridRows)
        val samples = SAMPLES_PER_AXIS
        for (gy in 0 until gridRows) {
            val y0 = safeTop + (gy * safeRows) / gridRows
            val y1 = (safeTop + ((gy + 1) * safeRows) / gridRows)
                .coerceAtLeast(y0 + 1)
                .coerceAtMost(safeTop + safeRows)
            for (gx in 0 until gridCols) {
                val x0 = safeLeft + (gx * safeWidth) / gridCols
                val x1 = (safeLeft + ((gx + 1) * safeWidth) / gridCols)
                    .coerceAtLeast(x0 + 1)
                    .coerceAtMost(safeLeft + safeWidth)
                var sum = 0L
                var count = 0
                for (sy in 0 until samples) {
                    // 칸 안쪽에 고르게 놓인 표본점(칸의 각 소구획 가운데)을 읽습니다.
                    val y = (y0 + ((2 * sy + 1) * (y1 - y0)) / (2 * samples))
                        .coerceIn(y0, y1 - 1)
                    val rowOffset = y.toLong() * rowStride.toLong()
                    for (sx in 0 until samples) {
                        val x = (x0 + ((2 * sx + 1) * (x1 - x0)) / (2 * samples))
                            .coerceIn(x0, x1 - 1)
                        val index = rowOffset + x.toLong() * pixelStride.toLong()
                        if (index < 0 || index + 2 >= limit) continue
                        val i = index.toInt()
                        val r = buffer.get(i).toInt() and 0xFF
                        val g = buffer.get(i + 1).toInt() and 0xFF
                        val b = buffer.get(i + 2).toInt() and 0xFF
                        sum += (r * 299 + g * 587 + b * 114) / 1000
                        count++
                    }
                }
                if (count == 0) return null
                out[gy * gridCols + gx] = ((sum + count / 2) / count).toInt().coerceIn(0, 255)
            }
        }
        return out
    }

    /** 테스트·순수 호출용 [ByteArray] 편의 함수. */
    fun signatureFromBytes(
        bytes: ByteArray,
        width: Int,
        height: Int,
        rowStride: Int = width * 4,
        pixelStride: Int = 4,
        top: Int = 0,
        rows: Int = height,
        left: Int = 0,
        columnsWidth: Int = width,
        gridCols: Int = GRID_COLS,
        gridRows: Int = GRID_ROWS
    ): IntArray? = signatureFromPlane(
        ByteBuffer.wrap(bytes), width, height, rowStride, pixelStride,
        top, rows, left, columnsWidth, gridCols, gridRows
    )

    /** 두 시그니처에서 [cellDelta] 이상 달라진 칸 수. 크기가 다르면 [Int.MAX_VALUE]. */
    fun changedCellCount(
        previous: IntArray,
        current: IntArray,
        cellDelta: Int = CELL_DELTA
    ): Int {
        if (previous.size != current.size) return Int.MAX_VALUE
        var changed = 0
        for (i in previous.indices) {
            if (abs(previous[i] - current[i]) >= cellDelta) changed++
        }
        return changed
    }

    /** 시그니처가 임계치 이상 바뀌었는지. */
    fun isChanged(
        previous: IntArray?,
        current: IntArray,
        cellDelta: Int = CELL_DELTA,
        minChangedCells: Int = MIN_CHANGED_CELLS
    ): Boolean {
        if (previous == null || previous.size != current.size) return true
        return changedCellCount(previous, current, cellDelta) >= minChangedCells.coerceAtLeast(1)
    }
}

/**
 * v1.37: 프레임 시그니처를 직전 **OCR한 프레임**과 비교하는 상태 기계.
 *
 * 호출 순서: ([evaluate] 반복). [evaluate]가 [Decision.UNCHANGED]를 돌려줄 때만 서비스가
 * `Bitmap` 생성·OCR을 건너뜁니다. 나머지 결정은 모두 OCR로 이어집니다.
 */
class FrameMotionTracker(
    private val cellDelta: Int = FrameMotionPolicy.CELL_DELTA,
    private val minChangedCells: Int = FrameMotionPolicy.MIN_CHANGED_CELLS,
    private val forceAfterSkips: Int = FrameMotionPolicy.FORCE_AFTER_SKIPS
) {
    enum class Decision {
        /** 기준 프레임이 없던 첫 프레임 → OCR합니다. */
        FIRST,

        /** 달라진 칸이 임계치 이상 → 바로 OCR합니다. */
        CHANGED,

        /** 직전 OCR 프레임과 사실상 같음 → 비트맵·OCR을 건너뜁니다. */
        UNCHANGED,

        /** 오래 건너뛰었거나 [forceNextOcr]로 강제 → OCR합니다. */
        FORCED,

        /** 프레임 크기(해상도·영역)가 바뀜 → 바로 OCR합니다. */
        RESOLUTION_CHANGED
    }

    private var baseline: IntArray? = null
    private var baselineWidth = 0
    private var baselineHeight = 0
    private var skipped = 0
    private var forceNext = false

    /** 지금까지 연속으로 건너뛴 횟수(테스트·진단용). */
    val skippedRuns: Int get() = skipped

    fun hasBaseline(): Boolean = baseline != null

    /**
     * 프레임 하나를 판정합니다. [signature]가 `null` 이면(버퍼를 읽지 못함) 안전하게
     * OCR하도록 [Decision.CHANGED]를 돌려주고 기준을 비웁니다.
     */
    @Synchronized
    fun evaluate(signature: IntArray?, width: Int = 0, height: Int = 0): Decision {
        if (signature == null || signature.size != FrameMotionPolicy.CELL_COUNT) {
            baseline = null
            baselineWidth = 0
            baselineHeight = 0
            skipped = 0
            forceNext = false
            return Decision.CHANGED
        }
        val previous = baseline
        if (previous == null || previous.size != signature.size) {
            baseline = signature.copyOf()
            baselineWidth = width
            baselineHeight = height
            skipped = 0
            forceNext = false
            return Decision.FIRST
        }
        if (width != baselineWidth || height != baselineHeight) {
            baseline = signature.copyOf()
            baselineWidth = width
            baselineHeight = height
            skipped = 0
            forceNext = false
            return Decision.RESOLUTION_CHANGED
        }
        if (forceNext) {
            forceNext = false
            baseline = signature.copyOf()
            skipped = 0
            return Decision.FORCED
        }
        if (FrameMotionPolicy.isChanged(previous, signature, cellDelta, minChangedCells)) {
            baseline = signature.copyOf()
            skipped = 0
            return Decision.CHANGED
        }
        skipped++
        if (forceAfterSkips > 0 && skipped >= forceAfterSkips) {
            baseline = signature.copyOf()
            skipped = 0
            return Decision.FORCED
        }
        return Decision.UNCHANGED
    }

    /** 다음 [evaluate]는 반드시 OCR로 가게 합니다(수동 복귀·자막 지움 확인 등). */
    @Synchronized
    fun forceNextOcr() {
        forceNext = true
    }

    @Synchronized
    fun reset() {
        baseline = null
        baselineWidth = 0
        baselineHeight = 0
        skipped = 0
        forceNext = false
    }

    companion object {
        /** [Decision]이 OCR로 이어지는지. false([Decision.UNCHANGED])일 때만 건너뜁니다. */
        fun needsOcr(decision: Decision): Boolean = decision != Decision.UNCHANGED
    }
}
