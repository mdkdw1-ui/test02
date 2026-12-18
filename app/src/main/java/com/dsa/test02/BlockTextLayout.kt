package com.dsa.test02

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * 원문 글자 상자 위에 번역문을 얹을 때 쓸 글자 크기와 상자 높이를 계산합니다.
 *
 * 예전에는 13sp 고정 + 폭 120px 고정이라, 번역문이 길면 화면 밖으로 넘치거나
 * 원문 자리를 다 덮지 못했습니다. 여기서는 원문 줄 높이를 기준으로 최대 글자
 * 크기를 잡고, 번역문이 상자 안에 들어올 때까지 한 픽셀씩 줄입니다.
 * 상자가 너무 작으면 원문 줄 높이의 [MAX_BOX_GROWTH]배까지 세로로 늘리는 것을
 * 허용하되, 그마저도 넘치면 [Plan.fits]를 false로 돌려줍니다.
 *
 * Android 클래스에 기대지 않는 순수 코틀린이라 JVM 단위 테스트로 검증합니다.
 */
object BlockTextLayout {
    const val MIN_FONT_PX = 18f
    const val MAX_BOX_GROWTH = 1.9f

    /** 한 글자가 차지하는 대략의 폭(글자 크기 대비). CJK 1em, 라틴 0.55em의 중간값입니다. */
    const val GLYPH_WIDTH_RATIO = 0.95f
    const val LINE_SPACING = 1.18f

    data class Plan(
        val fontPx: Float,
        val lines: Int,
        val lineHeightPx: Float,
        val boxWidthPx: Int,
        val boxHeightPx: Int,
        val padXPx: Float,
        val padYPx: Float,
        val fits: Boolean
    )

    /**
     * v1.27: 화면 맞춤 오버레이는 여백([padXOverride]/[padYOverride])과 세로 성장 한도
     * ([maxBoxGrowth])를 직접 지정할 수 있습니다. 기본값은 v1.26까지의 다크 카드 계산과 같습니다.
     */
    fun plan(
        textLength: Int,
        boxWidthPx: Int,
        boxHeightPx: Int,
        maxFontPx: Float,
        minFontPx: Float = MIN_FONT_PX,
        padXOverride: Float? = null,
        padYOverride: Float? = null,
        maxBoxGrowth: Float = MAX_BOX_GROWTH
    ): Plan {
        val width = boxWidthPx.coerceAtLeast(24)
        val sourceHeight = boxHeightPx.coerceAtLeast(16)
        val growth = maxBoxGrowth.coerceAtLeast(1f)
        val budget = max(sourceHeight, (sourceHeight * growth).toInt())
        val padX = padXOverride?.coerceAtLeast(0f) ?: (width * 0.05f).coerceIn(2f, 10f)
        val padY = padYOverride?.coerceAtLeast(0f) ?: (sourceHeight * 0.10f).coerceIn(2f, 8f)
        val available = (width - padX * 2).coerceAtLeast(8f)
        val length = textLength.coerceAtLeast(1)

        val floorFont = minFontPx.coerceAtLeast(1f)
        var font = maxFontPx.coerceAtLeast(floorFont)
        while (true) {
            val perLine = max(1, (available / (font * GLYPH_WIDTH_RATIO)).toInt())
            val lines = ceil(length.toFloat() / perLine).toInt()
            val lineHeight = font * LINE_SPACING
            val textHeight = lines * lineHeight + padY * 2f
            if (textHeight <= budget || font <= floorFont) {
                val boxHeight = min(budget, max(sourceHeight, textHeight.toInt()))
                return Plan(
                    fontPx = font,
                    lines = lines,
                    lineHeightPx = lineHeight,
                    boxWidthPx = width,
                    boxHeightPx = boxHeight,
                    padXPx = padX,
                    padYPx = padY,
                    fits = textHeight <= budget
                )
            }
            font = max(floorFont, font - 1f)
        }
    }
}
