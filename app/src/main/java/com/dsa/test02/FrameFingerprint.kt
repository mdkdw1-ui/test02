package com.dsa.test02

/**
 * 화면 지문(dHash 계열).
 *
 * 같은 화면을 다시 번역할 때 OCR·번역 요청을 통째로 건너뛰기 위해 씁니다.
 * 9x8 격자의 밝기 평균을 이웃 칸과 비교해 64비트 지문을 만들고, 해밍 거리가
 * [DEFAULT_THRESHOLD] 이하면 같은 화면으로 봅니다.
 *
 * Android 클래스에 기대지 않는 순수 코틀린이라 JVM 단위 테스트로 검증합니다.
 */
object FrameFingerprint {
    const val GRID_WIDTH = 9
    const val GRID_HEIGHT = 8

    /**
     * v1.32: 6비트는 흰 배경 채팅 화면처럼 레이아웃이 비슷한 **다른** 화면도 같은 화면으로
     * 판정했습니다(9×8 격자 대부분이 흰 배경이라 비교 비트가 거의 0). 2비트로 좁혔습니다.
     */
    const val DEFAULT_THRESHOLD = 2

    /** ARGB 픽셀 배열에서 64비트 지문을 만듭니다. */
    fun hash(argb: IntArray, width: Int, height: Int): Long {
        require(width > 0 && height > 0) { "width/height must be positive" }
        require(argb.size >= width * height) { "pixel buffer is smaller than width*height" }

        val cells = cellAveragesArgb(argb, width, height, GRID_WIDTH, GRID_HEIGHT)

        var hash = 0L
        for (y in 0 until GRID_HEIGHT) {
            for (x in 0 until GRID_WIDTH - 1) {
                val left = cells[y * GRID_WIDTH + x]
                val right = cells[y * GRID_WIDTH + x + 1]
                hash = (hash shl 1) or (if (left > right) 1L else 0L)
            }
        }
        return hash
    }

    /** ARGB 픽셀 배열을 [cols]×[rows] 셀 평균 밝기로 접습니다. */
    fun cellAveragesArgb(argb: IntArray, width: Int, height: Int, cols: Int, rows: Int): IntArray {
        require(width > 0 && height > 0) { "width/height must be positive" }
        require(cols > 0 && rows > 0) { "cols/rows must be positive" }
        require(argb.size >= width * height) { "pixel buffer is smaller than width*height" }
        val sums = IntArray(cols * rows)
        val counts = IntArray(cols * rows)
        for (y in 0 until height) {
            val gy = (y * rows) / height
            val rowBase = y * width
            for (x in 0 until width) {
                val gx = (x * cols) / width
                val idx = gy * cols + gx
                sums[idx] += luminance(argb[rowBase + x])
                counts[idx]++
            }
        }
        for (i in sums.indices) {
            if (counts[i] > 0) sums[i] /= counts[i]
        }
        return sums
    }

    /**
     * v1.35: 이미 밝기(0~255)로 뽑아 둔 표본 배열을 [cols]×[rows] 셀 평균으로 접습니다.
     * 동영상 자막 영역 변화 감지([SubtitleChangeDetector])가 프레임에서 드물게 읽은 표본으로 씁니다.
     */
    fun cellAverages(luminance: IntArray, width: Int, height: Int, cols: Int, rows: Int): IntArray {
        require(width > 0 && height > 0) { "width/height must be positive" }
        require(cols > 0 && rows > 0) { "cols/rows must be positive" }
        require(luminance.size >= width * height) { "sample buffer is smaller than width*height" }
        val sums = IntArray(cols * rows)
        val counts = IntArray(cols * rows)
        for (y in 0 until height) {
            val gy = minOf(rows - 1, (y * rows) / height)
            val rowBase = y * width
            for (x in 0 until width) {
                val gx = minOf(cols - 1, (x * cols) / width)
                val idx = gy * cols + gx
                sums[idx] += luminance[rowBase + x]
                counts[idx]++
            }
        }
        for (i in sums.indices) {
            if (counts[i] > 0) sums[i] /= counts[i]
        }
        return sums
    }

    fun hammingDistance(a: Long, b: Long): Int = java.lang.Long.bitCount(a xor b)

    fun isSameScreen(a: Long, b: Long, threshold: Int = DEFAULT_THRESHOLD): Boolean =
        hammingDistance(a, b) <= threshold

    private fun luminance(argb: Int): Int {
        val r = (argb shr 16) and 0xFF
        val g = (argb shr 8) and 0xFF
        val b = argb and 0xFF
        return (r * 299 + g * 587 + b * 114) / 1000
    }
}
