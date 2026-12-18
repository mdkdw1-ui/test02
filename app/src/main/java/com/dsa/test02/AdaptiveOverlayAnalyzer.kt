package com.dsa.test02

import android.graphics.Bitmap
import android.graphics.Rect

/**
 * v1.27: 캡처 비트맵에서 번역 블록별 적응 스타일을 계산합니다.
 *
 * - 블록 바운딩 박스 바깥 2~4px 링을 샘플링해 주변 배경색·분산을 구하고,
 * - 블록 내부 격자를 샘플링해 원문 글자색을 추정합니다.
 * 판정 규칙 자체는 Android 에 기대지 않는 [AdaptiveOverlayPolicy] 에 있고,
 * 이 객체는 비트맵 픽셀을 읽어 [AdaptiveSample] 을 만들어 줄 뿐입니다.
 */
object AdaptiveOverlayAnalyzer {

    /** OCR 줄 목록에 각 줄의 스타일을 붙여 돌려줍니다. 비트맵은 읽기만 합니다. */
    fun attachStyles(bitmap: Bitmap, lines: List<RawLine>): List<RawLine> {
        if (lines.isEmpty()) return lines
        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) return lines
        return lines.map { line ->
            line.copy(style = analyze(bitmap, line.rect, line.sourceRects))
        }
    }

    /**
     * 사각형 하나의 주변·내부 색을 샘플링해 스타일을 정합니다.
     *
     * v1.29: [sourceRects] 는 문단으로 병합된 개별 원문 줄 상자들입니다. 있으면 바깥 링 표본을
     * 개별 줄마다 돌려(문단 사이 빈틈이 아니라 실제 원문 줄 주변의 배경을 읽게) 모읍니다.
     */
    fun analyze(
        bitmap: Bitmap,
        rect: Rect,
        sourceRects: List<Rect> = emptyList()
    ): AdaptiveOverlayStyle {
        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) {
            return AdaptiveOverlayPolicy.fallback()
        }
        val width = rect.width()
        val height = rect.height()
        if (width <= 0 || height <= 0) return AdaptiveOverlayPolicy.fallback()
        val boxes = sourceRects.filter { it.width() > 0 && it.height() > 0 }.ifEmpty { listOf(rect) }
        val edgePoints = ArrayList<SamplePoint>()
        for (box in boxes) {
            edgePoints.addAll(
                AdaptiveSampleGrid.ringPoints(box.left, box.top, box.right, box.bottom)
            )
        }
        val innerPoints = AdaptiveSampleGrid.innerPoints(
            rect.left, rect.top, rect.right, rect.bottom
        )
        val edgeColors = sampleColors(bitmap, edgePoints)
        val innerColors = sampleColors(bitmap, innerPoints)
        return AdaptiveOverlayPolicy.resolve(
            AdaptiveSample(
                edgeColors = edgeColors,
                innerColors = innerColors,
                boxWidthPx = width,
                boxHeightPx = height
            )
        )
    }

    private fun sampleColors(bitmap: Bitmap, points: List<SamplePoint>): IntArray {
        val out = IntArray(points.size)
        var count = 0
        for (point in points) {
            if (point.x < 0 || point.y < 0 ||
                point.x >= bitmap.width || point.y >= bitmap.height
            ) {
                continue
            }
            out[count++] = bitmap.getPixel(point.x, point.y)
        }
        return out.copyOf(count)
    }
}
