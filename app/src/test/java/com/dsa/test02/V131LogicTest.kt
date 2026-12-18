package com.dsa.test02

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max

/**
 * v1.31: 병합 문단 글자 크기 원문 1줄 기준 · 아래 블록 겹침 방지 테스트.
 *
 * - v1.30 스크린샷에서 2줄 병합 문단이 전체 높이(rect.height()) 기준으로 폰트를 잡아
 *   글자가 원문의 약 2배로 커지고, 아래 날짜·다음 제목 블록까지 덮었습니다.
 * - v1.31은 병합 문단의 개별 원문 줄 상자(sourceRects) 높이 평균을 "원문 1줄 높이"로 써서
 *   maxFontPx = 1줄 높이 × 0.95 로 계산합니다(한 줄이면 rect.height() 그대로).
 * - 번역문이 길어 상자가 세로로 커질 때는 바로 아래 블록과의 가용 높이(안전 여백 2~4dp)를
 *   계산해 그 예산 안에서 글자 크기를 줄입니다. 가용 높이가 원문 1줄보다 작은 극단적인 경우에만
 *   기존 성장 예산을 그대로 씁니다(최소 글자 + 전체 문장 표시 우선).
 */
class V131LogicTest {

    // ------------------------------------------------------------ 버전

    @Test
    fun versionIs131OrLater() {
        // v1.32에서 버전이 올라 "131 이상 + build.gradle 일치"로 완화합니다(V125~V130과 같은 방식).
        assertTrue(AppBrand.VERSION_CODE >= 131)
        assertEquals("1." + (AppBrand.VERSION_CODE - 100), AppBrand.VERSION_NAME)
        assertEquals("My 화면번역 v${AppBrand.VERSION_NAME}", AppBrand.titleWithVersion())
    }

    @Test
    fun versionMatchesBuildGradle() {
        val dir = moduleDir()
        assumeTrue("app module 경로를 찾지 못해 버전 검사를 건너뜁니다", dir != null)
        val gradle = File(dir!!, "build.gradle.kts").readText()
        val code = Regex("versionCode\\s*=\\s*(\\d+)").find(gradle)?.groupValues?.get(1)
        val name = Regex("versionName\\s*=\\s*\"([^\"]+)\"").find(gradle)?.groupValues?.get(1)
        assertEquals(AppBrand.VERSION_CODE.toString(), code)
        assertEquals(AppBrand.VERSION_NAME, name)
    }

    // ------------------------------------------------------------ 원문 1줄 높이

    @Test
    fun twoLineMergedParagraphUsesAverageSingleLineHeightNotTotalRectHeight() {
        // 2줄 병합: 각 줄 50px, 합집합 rect 높이 130px (줄 간격 포함)
        val rectHeight = 130
        val lineHeight = BlockTextLayout.sourceLineHeightPx(
            rectHeightPx = rectHeight,
            sourceHeightsPx = listOf(50, 50)
        )
        assertEquals(50f, lineHeight, 0.001f)

        val maxFont = BlockTextLayout.maxFontPxForLine(lineHeight, minFontPx = 18f)
        assertEquals(50f * AdaptiveOverlaySpec.MAX_FONT_HEIGHT_RATIO, maxFont, 0.001f)
        // 예전(v1.30)은 전체 높이 130 × 0.95 = 123.5px → 약 2.5배 과대
        val oldFont = rectHeight * AdaptiveOverlaySpec.MAX_FONT_HEIGHT_RATIO
        assertTrue("1줄 기준 글자 크기가 전체 높이 기준보다 훨씬 작아야 합니다", maxFont < oldFont * 0.5f)
        assertTrue("글자 크기가 1줄 원문 높이를 넘지 않습니다", maxFont <= 50f)
    }

    @Test
    fun threeLineMergedParagraphUsesAverageOfLineHeights() {
        val lineHeight = BlockTextLayout.sourceLineHeightPx(
            rectHeightPx = 200,
            sourceHeightsPx = listOf(48, 52, 50)
        )
        assertEquals(50f, lineHeight, 0.001f)
        val maxFont = BlockTextLayout.maxFontPxForLine(lineHeight, minFontPx = 18f)
        assertEquals(47.5f, maxFont, 0.001f)
        assertTrue(maxFont < 200f * AdaptiveOverlaySpec.MAX_FONT_HEIGHT_RATIO / 2f)
    }

    @Test
    fun singleLineOrEmptySourceRectsFallsBackToRectHeight() {
        assertEquals(
            "한 줄(병합 없음)은 rect.height() 그대로",
            44f,
            BlockTextLayout.sourceLineHeightPx(rectHeightPx = 44, sourceHeightsPx = emptyList()),
            0.001f
        )
        val maxFont = BlockTextLayout.maxFontPxForLine(44f, minFontPx = 18f)
        assertEquals(44f * AdaptiveOverlaySpec.MAX_FONT_HEIGHT_RATIO, maxFont, 0.001f)
    }

    @Test
    fun invalidSourceHeightsAreIgnored() {
        val lineHeight = BlockTextLayout.sourceLineHeightPx(
            rectHeightPx = 150,
            sourceHeightsPx = listOf(0, 50, -4, 50)
        )
        assertEquals(50f, lineHeight, 0.001f)
        // 모두 무효면 rect 높이로 폴백
        assertEquals(
            150f,
            BlockTextLayout.sourceLineHeightPx(150, listOf(0, -1)),
            0.001f
        )
    }

    @Test
    fun maxFontNeverGoesBelowMinimumFont() {
        val small = BlockTextLayout.maxFontPxForLine(10f, minFontPx = 31.6f)
        assertEquals(31.6f, small, 0.001f)
    }

    // ------------------------------------------------------------ 아래 블록 겹침 방지

    @Test
    fun availableHeightIsSpaceDownToBelowBlockMinusSafetyGap() {
        // 상자 윗변 300, 아래 블록 상자 윗변 450, 안전 여백 8 → 142
        val available = BlockTextLayout.availableHeightPx(
            boxTopPx = 300f,
            belowBoxTopPx = 450f,
            safetyGapPx = 8f,
            fallbackPx = 999f
        )
        assertEquals(142f, available, 0.001f)
        // 아래 블록이 없으면 성장 예산(폴백)을 그대로 씁니다.
        assertEquals(
            999f,
            BlockTextLayout.availableHeightPx(300f, null, 8f, fallbackPx = 999f),
            0.001f
        )
        // 아래 블록이 위에 겹쳐 들어와도 음수가 아니라 0으로 바닥 처리
        assertEquals(0f, BlockTextLayout.availableHeightPx(300f, 250f, 8f, 999f), 0.001f)
    }

    @Test
    fun verticalBudgetUsesAvailableHeightAndShrinksFontSoBoxNeverReachesBelowBlock() {
        val baseHeight = 120f
        val lineHeight = 50f
        val maxFont = BlockTextLayout.maxFontPxForLine(lineHeight, minFontPx = 18f) // 47.5
        val boxTop = 300f
        val belowBoxTop = 450f
        val safetyGap = 8f
        val available = BlockTextLayout.availableHeightPx(
            boxTop, belowBoxTop, safetyGap, fallbackPx = baseHeight * AdaptiveOverlaySpec.MAX_BOX_GROWTH
        )
        assertEquals(142f, available, 0.001f)

        val budget = BlockTextLayout.verticalBudgetPx(baseHeight, lineHeight, available)
        assertEquals("가용 높이가 성장 예산(420)보다 좁으면 가용 높이를 예산으로 씁니다", 142f, budget, 0.001f)

        // 실제 레이아웃 측정을 흉내 낸다: 폭 400px, 60자, 줄 간격 1.22, 여백 4px
        val textLength = 60
        val textWidth = 400f
        val padY = 4f
        fun layoutHeight(font: Float): Float {
            val perLine = max(1, floor(textWidth / (font * BlockTextLayout.GLYPH_WIDTH_RATIO)).toInt())
            val lines = ceil(textLength.toFloat() / perLine).toInt()
            return lines * font * 1.22f
        }

        val fitted = BlockTextLayout.fitFontPx(
            maxFontPx = maxFont,
            minFontPx = 18f,
            budgetHeightPx = budget
        ) { font -> layoutHeight(font) + padY * 2f }
        assertTrue("예산 안에 들어오도록 글자가 줄어듭니다: $fitted", fitted < maxFont)
        assertTrue("줄인 글자 높이가 가용 높이 안", layoutHeight(fitted) + padY * 2f <= 142f)

        val boxHeight = BlockTextLayout.boxHeightFor(layoutHeight(fitted).toInt(), padY, baseHeight)
        val boxBottom = boxTop + boxHeight
        assertTrue(
            "상자 아래끝($boxBottom)이 아래 블록 상단($belowBoxTop) - 안전 여백($safetyGap)을 넘지 않습니다",
            boxBottom <= belowBoxTop - safetyGap + 0.001f
        )
    }

    @Test
    fun noBlockBelowAllowsFullGrowthBudgetAndKeepsMaxFontForShortText() {
        val baseHeight = 120f
        val lineHeight = 50f
        val growthBudget = baseHeight * AdaptiveOverlaySpec.MAX_BOX_GROWTH
        val available = BlockTextLayout.availableHeightPx(
            boxTopPx = 300f,
            belowBoxTopPx = null,
            safetyGapPx = 8f,
            fallbackPx = growthBudget
        )
        val budget = BlockTextLayout.verticalBudgetPx(baseHeight, lineHeight, available)
        assertEquals(growthBudget, budget, 0.001f)

        val maxFont = BlockTextLayout.maxFontPxForLine(lineHeight, minFontPx = 18f)
        val fitted = BlockTextLayout.fitFontPx(maxFont, 18f, budget) { font -> font * 2f }
        assertEquals("짧은 문장은 원문 1줄 크기 그대로", maxFont, fitted, 0.001f)
    }

    @Test
    fun extremelyTightSpaceFallsBackToGrowthBudgetSoTextIsNeverClipped() {
        val baseHeight = 120f
        val lineHeight = 50f
        // 아래 블록 상자 윗변이 20px 아래 → 가용 12px < 원문 1줄 50px: 극단적인 경우
        val available = BlockTextLayout.availableHeightPx(
            boxTopPx = 300f,
            belowBoxTopPx = 320f,
            safetyGapPx = 8f,
            fallbackPx = baseHeight * AdaptiveOverlaySpec.MAX_BOX_GROWTH
        )
        assertTrue(available < lineHeight)
        val budget = BlockTextLayout.verticalBudgetPx(baseHeight, lineHeight, available)
        assertEquals(
            "극단적으로 좁으면 기존 성장 예산(전체 문장 표시 우선)",
            baseHeight * AdaptiveOverlaySpec.MAX_BOX_GROWTH,
            budget,
            0.001f
        )
    }

    @Test
    fun tightButUsableSpaceNeverGoesBelowBaseBoxHeight() {
        val baseHeight = 140f
        val lineHeight = 50f
        // 가용 높이 130px: 1줄(50)보다 크지만 원문을 지우는 기본 상자(140)보다 작음
        val budget = BlockTextLayout.verticalBudgetPx(baseHeight, lineHeight, 130f)
        assertEquals("원문을 지우는 기본 상자 높이 밑으로는 줄이지 않습니다", 140f, budget, 0.001f)
    }

    // ------------------------------------------------------------ 화면 시나리오

    @Test
    fun screenshotScenarioTwoLineBubbleNoLongerDoublesFontAndStaysAboveDate() {
        // 말풍선 원문 2줄(각 52px) → 합집합 rect 132px, 지우기 여백 16px
        val eraseMargin = 16
        val rectTop = 300
        val rectBottom = 432
        val sourceHeights = listOf(52, 52)
        val lineHeight = BlockTextLayout.sourceLineHeightPx(rectBottom - rectTop, sourceHeights)
        assertEquals(52f, lineHeight, 0.001f)
        val maxFont = BlockTextLayout.maxFontPxForLine(lineHeight, minFontPx = 32f)
        assertEquals(49.4f, maxFont, 0.001f)
        // v1.30 방식(전체 높이 132 × 0.95 = 125.4)의 절반 이하
        assertTrue(maxFont < (rectBottom - rectTop) * 0.95f / 2f)

        val boxTop = rectTop - eraseMargin
        val baseHeight = (rectBottom - rectTop) + eraseMargin * 2 // 164
        val dateTop = 470 // 바로 아래 '수요일 23:39' 블록
        val dateBoxTop = dateTop - eraseMargin
        val safetyGap = 8f
        val available = BlockTextLayout.availableHeightPx(
            boxTopPx = boxTop.toFloat(),
            belowBoxTopPx = dateBoxTop.toFloat(),
            safetyGapPx = safetyGap,
            fallbackPx = baseHeight * AdaptiveOverlaySpec.MAX_BOX_GROWTH
        )
        val budget = BlockTextLayout.verticalBudgetPx(baseHeight.toFloat(), lineHeight, available)

        val textLength = 45
        val textWidth = 680f
        val padY = 3f
        fun layoutHeight(font: Float): Float {
            val perLine = max(1, floor(textWidth / (font * BlockTextLayout.GLYPH_WIDTH_RATIO)).toInt())
            val lines = ceil(textLength.toFloat() / perLine).toInt()
            return lines * font * 1.22f
        }
        val fitted = BlockTextLayout.fitFontPx(maxFont, 32f, budget) { font ->
            layoutHeight(font) + padY * 2f
        }
        val boxHeight = BlockTextLayout.boxHeightFor(layoutHeight(fitted).toInt(), padY, baseHeight.toFloat())
        assertTrue("폰트는 원문 1줄 기준을 넘지 않습니다", fitted <= maxFont + 0.001f)
        assertTrue(
            "상자 아래끝(${boxTop + boxHeight})이 날짜 상자 윗변($dateBoxTop)을 넘지 않습니다",
            boxTop + boxHeight <= dateBoxTop + 0.001f
        )
    }

    // ------------------------------------------------------------ 소스·상수 검증

    @Test
    fun safetyGapConstantIsTwoToFourDp() {
        assertTrue(
            "세로 안전 여백 2~4dp: ${AdaptiveOverlaySpec.VERTICAL_SAFETY_GAP_DP}",
            AdaptiveOverlaySpec.VERTICAL_SAFETY_GAP_DP in 2f..4f
        )
    }

    @Test
    fun captureServiceUsesSingleLineHeightAndBelowBlockBudget() {
        val source = captureServiceSource() ?: return
        val adaptive = Regex("private fun addAdaptiveItem\\([\\s\\S]*?private fun nearestBelowTop")
            .find(source)?.value
        assertNotNull("addAdaptiveItem을 찾지 못했습니다", adaptive)
        val code = adaptive!!.lines()
            .filterNot { it.trimStart().startsWith("//") || it.trimStart().startsWith("*") || it.trimStart().startsWith("/*") }
            .joinToString("\n")

        assertTrue("원문 1줄 높이 계산", code.contains("BlockTextLayout.sourceLineHeightPx"))
        assertTrue("sourceRects 높이를 넘깁니다", code.contains("block.sourceRects.map { it.height() }"))
        assertTrue("1줄 기준 최대 글자 크기", code.contains("BlockTextLayout.maxFontPxForLine"))
        assertTrue("아래 블록과 겹침 방지 예산", code.contains("BlockTextLayout.availableHeightPx"))
        assertTrue("세로 예산", code.contains("BlockTextLayout.verticalBudgetPx"))
        assertTrue("바로 아래 블록 찾기", code.contains("nearestBelowTop("))
        assertFalse(
            "v1.30의 전체 rect 높이 기준 폰트 계산이 남아 있으면 안 됩니다",
            code.contains("rect.height() * AdaptiveOverlaySpec.MAX_FONT_HEIGHT_RATIO")
        )

        val card = Regex("private fun addCardItem\\([\\s\\S]*?\\n    \\}")
            .find(source)?.value
        assertNotNull("addCardItem을 찾지 못했습니다", card)
        assertTrue("다크 카드 모드도 1줄 높이 기준", card!!.contains("BlockTextLayout.sourceLineHeightPx"))
        assertTrue("다크 카드 모드도 아래 블록 예산 적용", card.contains("BlockTextLayout.verticalBudgetPx"))
        assertFalse(card.contains("maxFontPx = rect.height() * 0.82f"))

        assertTrue("아래 블록 탐색 함수", source.contains("private fun nearestBelowTop("))
    }

    // ------------------------------------------------------------ 도우미

    private fun captureServiceSource(): String? {
        val dir = moduleDir() ?: return null
        val file = File(dir, "src/main/java/com/dsa/test02/CaptureService.kt")
        assumeTrue("CaptureService.kt를 찾지 못해 건너뜁니다", file.exists())
        return file.readText()
    }

    private fun moduleDir(): File? {
        var current: File? = File(".").absoluteFile
        var guard = 0
        while (current != null && guard < 8) {
            val strings = File(current, "src/main/res/values/strings.xml")
            if (strings.exists()) return current
            val nested = File(current, "app/src/main/res/values/strings.xml")
            if (nested.exists()) return File(current, "app")
            current = current.parentFile
            guard++
        }
        return null
    }
}
