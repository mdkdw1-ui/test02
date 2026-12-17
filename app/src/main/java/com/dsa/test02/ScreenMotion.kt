package com.dsa.test02

import android.graphics.Bitmap
import android.media.Image
import kotlin.math.abs

/**
 * 화면 밝기 격자(표본). 화면 크기와 32x32 격자의 각 칸 중심 픽셀 밝기를 담습니다.
 */
class LuminanceGrid(
    val width: Int,
    val height: Int,
    val values: IntArray
)

/** 화면 좌표계의 사각형(오버레이 상자·상태 표시 등). */
data class MotionRect(val left: Int, val top: Int, val right: Int, val bottom: Int)

/**
 * 번역 상자가 떠 있는 동안 화면이 움직였는지(스크롤·화면 전환 등)를 싸게 감지합니다.
 *
 * 참고(overlay-translator): SettledPageVisualPolicy / LoopFrameChangePolicy처럼
 * 화면을 작은 격자로 표본화해 이전 화면과 비교하고, 우리 오버레이가 그려진 칸은
 * 가려진(masked) 칸으로 빼고 비교합니다. 여기서는 32x32 칸의 중심 픽셀 하나만
 * 읽어 비교하므로 전체 비트맵 복사 없이도 매우 저렴합니다.
 * Android 클래스에 기대지 않는 계산 부분은 JVM 단위 테스트로 검증합니다.
 */
object ScreenMotionPolicy {
    const val GRID = 32
    const val CHANGE_TOLERANCE = 24
    const val HIDE_THRESHOLD = 0.06f

    /** Bitmap에서 격자 표본을 만듭니다(캡처 직후 기준 화면). */
    fun sampleBitmap(bitmap: Bitmap, grid: Int = GRID): LuminanceGrid {
        val width = bitmap.width
        val height = bitmap.height
        val values = IntArray(grid * grid)
        for (gy in 0 until grid) {
            val y = samplePoint(gy, height, grid)
            for (gx in 0 until grid) {
                val x = samplePoint(gx, width, grid)
                values[gy * grid + gx] = luminance(bitmap.getPixel(x, y))
            }
        }
        return LuminanceGrid(width, height, values)
    }

    /**
     * MediaProjection ImageReader 프레임(Image, RGBA_8888)에서 바로 격자 표본을 읽습니다.
     * Bitmap을 새로 만들지 않아 폴링 비용이 매우 적습니다.
     */
    fun sampleImage(image: Image, grid: Int = GRID): LuminanceGrid? {
        val width = image.width
        val height = image.height
        if (width <= 0 || height <= 0) return null
        val plane = image.planes.firstOrNull() ?: return null
        val buffer = plane.buffer
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        if (pixelStride < 3) return null
        val limit = buffer.limit()
        val values = IntArray(grid * grid)
        for (gy in 0 until grid) {
            val y = samplePoint(gy, height, grid)
            val rowBase = y * rowStride
            for (gx in 0 until grid) {
                val x = samplePoint(gx, width, grid)
                val index = rowBase + x * pixelStride
                if (index + 2 >= limit) {
                    values[gy * grid + gx] = 0
                    continue
                }
                val r = buffer.get(index).toInt() and 0xFF
                val g = buffer.get(index + 1).toInt() and 0xFF
                val b = buffer.get(index + 2).toInt() and 0xFF
                values[gy * grid + gx] = (r * 299 + g * 587 + b * 114) / 1000
            }
        }
        return LuminanceGrid(width, height, values)
    }

    /** 격자 칸의 중심 픽셀 좌표. 표본화와 마스크 계산이 같은 좌표를 쓰도록 한 곳에 둡니다. */
    fun samplePoint(index: Int, size: Int, grid: Int = GRID): Int {
        if (size <= 0) return 0
        return ((2 * index + 1) * size / (2 * grid)).coerceIn(0, size - 1)
    }

    /**
     * 오버레이 상자·상태 표시 등으로 가려진 칸을 비교 대상에서 뺍니다.
     * true = 비교할 수 있는(가려지지 않은) 칸.
     */
    fun maskForRects(
        grid: Int,
        screenWidth: Int,
        screenHeight: Int,
        rects: List<MotionRect>,
        padPx: Int = 8
    ): BooleanArray {
        val visible = BooleanArray(grid * grid) { true }
        if (grid <= 0 || screenWidth <= 0 || screenHeight <= 0) return visible
        for (gy in 0 until grid) {
            val y = samplePoint(gy, screenHeight, grid)
            for (gx in 0 until grid) {
                val x = samplePoint(gx, screenWidth, grid)
                for (rect in rects) {
                    if (x >= rect.left - padPx && x < rect.right + padPx &&
                        y >= rect.top - padPx && y < rect.bottom + padPx
                    ) {
                        visible[gy * grid + gx] = false
                        break
                    }
                }
            }
        }
        return visible
    }

    /**
     * 가려지지 않은 칸 중 밝기가 [tolerance] 넘게 바뀐 비율.
     * 화면 크기가 달라졌으면(회전 등) 전부 바뀐 것으로 봅니다.
     */
    fun changedFraction(
        anchor: LuminanceGrid,
        live: LuminanceGrid,
        visible: BooleanArray,
        tolerance: Int = CHANGE_TOLERANCE
    ): Float {
        if (anchor.width != live.width || anchor.height != live.height) return 1f
        val count = minOf(anchor.values.size, live.values.size, visible.size)
        if (count == 0) return 1f
        var visibleCount = 0
        var changed = 0
        for (i in 0 until count) {
            if (!visible[i]) continue
            visibleCount++
            if (abs(anchor.values[i] - live.values[i]) > tolerance) changed++
        }
        if (visibleCount == 0) return 0f
        return changed.toFloat() / visibleCount
    }

    fun shouldHide(fraction: Float, threshold: Float = HIDE_THRESHOLD): Boolean =
        fraction >= threshold

    private fun luminance(color: Int): Int {
        val r = (color shr 16) and 0xFF
        val g = (color shr 8) and 0xFF
        val b = color and 0xFF
        return (r * 299 + g * 587 + b * 114) / 1000
    }
}
