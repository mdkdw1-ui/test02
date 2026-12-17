package com.dsa.test02

/**
 * OCR에 넘길 이미지 크기를 정합니다.
 *
 * 폰 해상도가 커지면 ML Kit이 읽는 픽셀 수가 그대로 늘어 인식 시간이 길어집니다.
 * 아주 큰 스크린샷만 긴 변 기준으로 줄이고, 너무 좁아져 글자가 뭉개질 것 같으면
 * 원본을 그대로 씁니다. 줄인 비율은 [Result.scaleX]/[Result.scaleY]로 돌려주어
 * 인식된 좌표를 원본 좌표로 되돌릴 수 있게 합니다.
 */
object OcrInputPolicy {
    const val MAX_DIMENSION = 2560
    const val MIN_WIDTH = 1000

    /** scaleX/scaleY는 축소본 좌표에 곱하면 원본 좌표가 되는 값입니다. */
    data class Result(
        val width: Int,
        val height: Int,
        val scaleX: Float,
        val scaleY: Float
    ) {
        val isScaled: Boolean get() = scaleX != 1f || scaleY != 1f
    }

    fun target(
        width: Int,
        height: Int,
        maxDimension: Int = MAX_DIMENSION,
        minWidth: Int = MIN_WIDTH
    ): Result {
        if (width <= 0 || height <= 0) return Result(width, height, 1f, 1f)
        val longest = maxOf(width, height)
        if (longest <= maxDimension) return Result(width, height, 1f, 1f)
        val factor = maxDimension.toFloat() / longest
        val scaledWidth = (width * factor).toInt().coerceAtLeast(1)
        val scaledHeight = (height * factor).toInt().coerceAtLeast(1)
        if (minOf(scaledWidth, scaledHeight) < minWidth) return Result(width, height, 1f, 1f)
        return Result(
            width = scaledWidth,
            height = scaledHeight,
            scaleX = width.toFloat() / scaledWidth,
            scaleY = height.toFloat() / scaledHeight
        )
    }
}
