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

    /** v1.35: 동영상 자막 영역 OCR의 축소 상한(긴 변 1024px). 자막 글자 가독성은 유지하며 픽셀을 줄입니다. */
    const val VIDEO_MAX_DIMENSION = 1024
    const val VIDEO_MIN_WIDTH = 640

    /** v1.35: 동영상 '전체 화면'을 고른 경우의 축소 상한(작은 간판·메시지 글자를 더 살립니다). */
    const val VIDEO_FULL_MAX_DIMENSION = 1440
    const val VIDEO_FULL_MIN_WIDTH = 800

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

    /**
     * v1.35: 동영상 자막 OCR은 가로 해상도만 [minWidth] 이상 남기고 긴 변을 [maxDimension]까지 줄입니다.
     * 가로로 긴 가로 영상의 자막 띠(예: 2400×454)도 줄일 수 있게, 세로 길이가 아니라 **가로 폭**을
     * 기준으로 최소 해상도를 검사합니다.
     */
    fun targetVideo(
        width: Int,
        height: Int,
        areaMode: String = VideoAutoPolicy.AREA_SUBTITLE
    ): Result {
        val normalized = VideoAutoPolicy.normalizeArea(areaMode)
        // v1.36: 지정 영역(custom)은 사용자가 큰 영역을 고를 수도 있어 전체 화면과 같은 상한을 씁니다.
        val subtitle = normalized == VideoAutoPolicy.AREA_SUBTITLE
        val maxDimension = if (subtitle) VIDEO_MAX_DIMENSION else VIDEO_FULL_MAX_DIMENSION
        val minWidth = if (subtitle) VIDEO_MIN_WIDTH else VIDEO_FULL_MIN_WIDTH
        if (width <= 0 || height <= 0) return Result(width, height, 1f, 1f)
        val longest = maxOf(width, height)
        if (longest <= maxDimension) return Result(width, height, 1f, 1f)
        val factor = maxDimension.toFloat() / longest
        val scaledWidth = (width * factor).toInt().coerceAtLeast(1)
        val scaledHeight = (height * factor).toInt().coerceAtLeast(1)
        if (scaledWidth < minWidth) return Result(width, height, 1f, 1f)
        return Result(
            width = scaledWidth,
            height = scaledHeight,
            scaleX = width.toFloat() / scaledWidth,
            scaleY = height.toFloat() / scaledHeight
        )
    }
}
