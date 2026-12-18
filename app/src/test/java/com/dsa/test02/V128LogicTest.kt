package com.dsa.test02

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * v1.28: 잘림 제거·원문 완전 가림·시안성 개선 테스트.
 *
 * - 문장이 말줄임(…)이나 maxLines로 잘리지 않고, 실제 레이아웃 높이로 상자 높이를 정한다
 * - 단순·복잡 배경 모두 100% 불투명 배경으로 원문을 완전히 지운다
 * - 지우기 여백 3.5~4dp·글자 크기 0.95·명암비 6.0+·굵기·줄 간격 1.22
 * - 단순 배경 판정 완화(안티앨리어싱이 조금 섞여도 단순 배경)
 * - 가로 폭 확장은 이웃 블록·화면 여백을 침범하지 않는다
 */
class V128LogicTest {

    // ------------------------------------------------------------ 버전

    @Test
    fun versionIsAtLeast128() {
        // v1.29에서 버전이 올라 "128 이상 + build.gradle 일치"로 완화합니다(V125~V127과 같은 방식).
        assertTrue(AppBrand.VERSION_CODE >= 128)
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

    // ------------------------------------------------------------ 잘림 제거

    @Test
    fun layoutBuilderNeverLimitsLinesOrEllipsizes() {
        val source = captureServiceSource() ?: return
        val builder = Regex("private fun buildLayout\\([\\s\\S]*?\\.build\\(\\)")
            .find(source)?.value
        assertNotNull("buildLayout을 찾지 못했습니다", builder)
        assertTrue(
            "setMaxLines(Int.MAX_VALUE)로 줄 수를 제한하지 않아야 합니다",
            builder!!.contains("setMaxLines(Int.MAX_VALUE)")
        )
        assertFalse("ellipsize를 걸면 안 됩니다", builder.contains("setEllipsize"))
        assertFalse("TruncateAt.END를 쓰면 안 됩니다", builder.contains("TruncateAt"))
    }

    @Test
    fun adaptiveItemFitsFontByRealMeasurementAndGrowsBoxToLayout() {
        val source = captureServiceSource() ?: return
        val adaptive = Regex("private fun addAdaptiveItem\\([\\s\\S]*?private fun rightNeighborLeft")
            .find(source)?.value
        assertNotNull("addAdaptiveItem을 찾지 못했습니다", adaptive)
        assertTrue("실제 측정으로 글자 크기를 고릅니다", adaptive!!.contains("BlockTextLayout.fitFontPx"))
        assertTrue("레이아웃 전체 높이로 상자 높이를 정합니다", adaptive.contains("BlockTextLayout.boxHeightFor"))
        assertTrue("번역문 길이만큼 폭을 확장합니다", adaptive.contains("availableWidthPx"))
        assertTrue(
            "어떤 스타일이든 배경 알파를 100%로 보장합니다",
            adaptive.contains("style.backgroundColor or 0xFF000000.toInt()")
        )
    }

    @Test
    fun fitFontShrinksOnlyWhenNeededAndStopsAtMinimum() {
        // 최대 크기가 예산 안에 들어오면 그대로 씁니다.
        assertEquals(
            40f,
            BlockTextLayout.fitFontPx(
                maxFontPx = 40f, minFontPx = 12f, budgetHeightPx = 100f,
                measureHeight = { font -> font * 2f }
            ),
            0.001f
        )
        // 예산을 넘으면 들어오는 가장 큰 크기까지 1px씩 줄입니다.
        val fitted = BlockTextLayout.fitFontPx(
            maxFontPx = 40f, minFontPx = 12f, budgetHeightPx = 60f,
            measureHeight = { font -> font * 2f }
        )
        assertEquals(30f, fitted, 0.001f)
        assertTrue("줄어든 높이가 예산 안", fitted * 2f <= 60f)
        // 최소 크기 밑으로는 내려가지 않습니다.
        val floor = BlockTextLayout.fitFontPx(
            maxFontPx = 40f, minFontPx = 12f, budgetHeightPx = 10f,
            measureHeight = { 999f }
        )
        assertEquals(12f, floor, 0.001f)
    }

    @Test
    fun boxHeightNeverClipsLongLayoutAndMayExceedGrowthBudget() {
        val sourceHeight = 40f
        val budget = sourceHeight * AdaptiveOverlaySpec.MAX_BOX_GROWTH
        // 최소 글자에서도 예산을 넘는 긴 문장이라도 레이아웃 전체 높이를 담습니다.
        val layoutHeight = 420
        val padY = 3f
        val boxHeight = BlockTextLayout.boxHeightFor(layoutHeight, padY, sourceHeight)
        assertTrue("문장 전체 높이 + 여백을 담아야 합니다", boxHeight >= layoutHeight + padY * 2f)
        assertTrue("예산을 넘어도 잘라내지 않습니다", boxHeight > budget)
        // 짧은 문장은 원문 상자보다 작아지지 않습니다.
        assertEquals(sourceHeight, BlockTextLayout.boxHeightFor(10, padY, sourceHeight), 0.001f)
    }

    // ------------------------------------------------------------ 원문 가림·시안성

    @Test
    fun visibilityConstantsMeetV128Targets() {
        assertTrue(
            "지우기 여백은 3.5dp 이상 (v1.29에서 6dp로 확대)",
            AdaptiveOverlaySpec.ERASE_MARGIN_DP in 3.5f..6.0f
        )
        assertTrue("글자 높이 비율 0.95 이상", AdaptiveOverlaySpec.MAX_FONT_HEIGHT_RATIO >= 0.95f)
        assertTrue("명암비 하한 6.0 이상", AdaptiveOverlaySpec.MIN_CONTRAST >= 6.0)
        assertTrue("세로 성장 한도 3.0배 이상", AdaptiveOverlaySpec.MAX_BOX_GROWTH >= 3.0f)
        assertTrue(
            "복잡한 배경도 0xF5~0xFF로 충분히 불투명",
            AdaptiveOverlaySpec.BUSY_BACKGROUND_ALPHA in 0xF5..0xFF
        )
        assertEquals("복잡한 배경도 100% 불투명", 0xFF, AdaptiveOverlaySpec.BUSY_BACKGROUND_ALPHA)
        assertEquals(0xFF, AdaptiveOverlaySpec.SIMPLE_BACKGROUND_ALPHA)
        assertEquals("줄 간격 1.22", 1.22f, AdaptiveOverlaySpec.LINE_SPACING_MULT, 0.0001f)
        assertTrue("최소 글자 크기 11.5dp 이상", BlockOverlayStyle.MIN_FONT_DP >= 11.5f)
        assertTrue("단순 배경 점유율 60~65% 기준", AdaptiveOverlaySpec.SIMPLE_MIN_DOMINANCE in 0.60f..0.65f)
    }

    @Test
    fun lightBackgroundWithAntialiasedEdgeIsSimpleAndOpaque() {
        val white = 0xFFFFFFFF.toInt()
        val noise = 0xFF888888.toInt()
        // 링 표본의 5%만 회색 안티앨리어싱이 섞인 흰 배경: 예전 stddev 상한 0.10은 넘지만
        // 완화된 기준(0.20)에서는 단순 배경으로 판정되어야 합니다.
        val edge = IntArray(40) { index -> if (index < 38) white else noise }
        val inner = IntArray(64) { index -> if (index % 4 == 0) 0xFF000000.toInt() else white }
        val estimate = AdaptiveOverlayPolicy.estimateBackground(edge)
        assertTrue("표본 휘도 편차가 예전 기준을 넘습니다: ${estimate.lumaStdDev}", estimate.lumaStdDev > 0.10f)
        assertTrue("완화한 기준 안입니다: ${estimate.lumaStdDev}", estimate.lumaStdDev <= AdaptiveOverlaySpec.SIMPLE_MAX_LUMA_STDDEV)
        val style = AdaptiveOverlayPolicy.resolve(
            AdaptiveSample(edge, inner, boxWidthPx = 220, boxHeightPx = 44)
        )
        assertFalse("단순 배경으로 판정되어야 합니다", style.busy)
        assertEquals("원문을 100% 불투명으로 지웁니다", 0xFF, BlockOverlayStyle.alphaOf(style.backgroundColor))
        assertEquals(white, style.backgroundColor)
        val ratio = BlockOverlayStyle.contrastRatio(style.textColor, style.backgroundColor)
        assertTrue("밝은 배경 글자 대비 $ratio >= 6.0", ratio >= AdaptiveOverlaySpec.MIN_CONTRAST)
        assertTrue(
            "밝은 배경엔 진한 먹색 글자",
            BlockOverlayStyle.relativeLuminance(style.textColor) < 0.05
        )
    }

    @Test
    fun bubbleWithBorderNoiseStillErasedOpaquely() {
        val white = 0xFFFFFFFF.toInt()
        val bubbleBorder = 0xFFD1D5DB.toInt()
        // 62% 흰색 + 38% 연회색 테두리(점유율 0.62) — 흰 말풍선 배경으로 봅니다.
        val edge = IntArray(50) { index -> if (index < 31) white else bubbleBorder }
        val inner = IntArray(64) { index -> if (index % 5 == 0) 0xFF111827.toInt() else white }
        val style = AdaptiveOverlayPolicy.resolve(
            AdaptiveSample(edge, inner, boxWidthPx = 240, boxHeightPx = 48)
        )
        assertFalse("말풍선은 단순 배경", style.busy)
        assertEquals(0xFF, BlockOverlayStyle.alphaOf(style.backgroundColor))
        assertTrue(BlockOverlayStyle.contrastRatio(style.textColor, style.backgroundColor) >= 6.0)
    }

    @Test
    fun busyPhotoBackgroundIsOpaqueWithHighContrastText() {
        val colors = intArrayOf(
            0xFFB91C1C.toInt(), 0xFF16A34A.toInt(), 0xFF1D4ED8.toInt(), 0xFFEAB308.toInt(),
            0xFF9333EA.toInt(), 0xFF0891B2.toInt(), 0xFFEA580C.toInt(), 0xFFDB2777.toInt(),
            0xFF000000.toInt(), 0xFFFFFFFF.toInt(), 0xFF4B5563.toInt(), 0xFFA3E635.toInt()
        )
        val edge = IntArray(48) { colors[it % colors.size] }
        val inner = IntArray(64) { colors[(it * 7) % colors.size] }
        val style = AdaptiveOverlayPolicy.resolve(
            AdaptiveSample(edge, inner, boxWidthPx = 160, boxHeightPx = 60)
        )
        assertTrue("사진 배경은 복잡한 배경", style.busy)
        assertEquals("사진 배경도 100% 불투명으로 원문을 지웁니다", 0xFF, BlockOverlayStyle.alphaOf(style.backgroundColor))
        val ratio = BlockOverlayStyle.contrastRatio(style.textColor, style.backgroundColor)
        assertTrue("사진 배경 글자 대비 $ratio >= 6.0", ratio >= AdaptiveOverlaySpec.MIN_CONTRAST)
        assertTrue("가독성용 외곽선을 씁니다", style.strokeWidthDp > 0f)
    }

    @Test
    fun allBackgroundLuminancesReachContrastSix() {
        val backgrounds = intArrayOf(
            0xFFFFFFFF.toInt(), 0xFFF8FAFC.toInt(), 0xFFE5E7EB.toInt(), 0xFFD1D5DB.toInt(),
            0xFF9CA3AF.toInt(), 0xFF7A7A7A.toInt(), 0xFF6B7280.toInt(), 0xFF4B5563.toInt(),
            0xFF1E2430.toInt(), 0xFF111827.toInt(), 0xFF000000.toInt()
        )
        for (bg in backgrounds) {
            val pair = AdaptiveOverlayPolicy.ensureReadablePair(0xFF777777.toInt(), bg)
            val ratio = BlockOverlayStyle.contrastRatio(pair.textColor, pair.backgroundColor)
            assertTrue(
                "배경 ${Integer.toHexString(bg)} 대비 $ratio 가 6.0 이상이어야 합니다",
                ratio >= AdaptiveOverlaySpec.MIN_CONTRAST
            )
            assertEquals(0xFF, BlockOverlayStyle.alphaOf(pair.backgroundColor))
            assertTrue(
                "글자색은 진한 먹색 또는 순백 계열",
                pair.textColor == AdaptiveOverlaySpec.DARK_TEXT ||
                    pair.textColor == AdaptiveOverlaySpec.LIGHT_TEXT ||
                    pair.textColor == AdaptiveOverlaySpec.DEEP_DARK_TEXT
            )
        }
    }

    // ------------------------------------------------------------ 폭 확장

    @Test
    fun widthExpansionRespectsNeighborAndScreenAndGrowth() {
        // 이웃이 가까우면 이웃 앞에서 멈춥니다.
        val nearNeighbor = BlockTextLayout.availableWidthPx(
            baseWidthPx = 200,
            leftPx = 100,
            screenWidthPx = 1080,
            rightEdgeMarginPx = 3,
            nextBlockLeftPx = 330,
            neighborGapPx = 6
        )
        assertTrue("이웃(left 330) - 간격(6) - left(100) = 224 안", nearNeighbor <= 224)
        assertEquals(224, nearNeighbor)

        // 이웃이 없으면 성장 한도(1.3배)까지만 넓힙니다.
        val noNeighbor = BlockTextLayout.availableWidthPx(
            baseWidthPx = 200,
            leftPx = 100,
            screenWidthPx = 1080,
            rightEdgeMarginPx = 3,
            nextBlockLeftPx = null,
            neighborGapPx = 6
        )
        assertEquals(
            kotlin.math.ceil(200 * AdaptiveOverlaySpec.MAX_WIDTH_GROWTH).toInt(),
            noNeighbor
        )

        // 화면 오른쪽 여백이 좁으면 화면 안에서 멈춥니다.
        val screenBound = BlockTextLayout.availableWidthPx(
            baseWidthPx = 200,
            leftPx = 850,
            screenWidthPx = 1080,
            rightEdgeMarginPx = 10,
            nextBlockLeftPx = null,
            neighborGapPx = 6
        )
        assertTrue("화면 오른쪽 안에서 멈춥니다: $screenBound", screenBound <= 1080 - 850 - 10)
    }

    @Test
    fun widthExpansionNeverGoesBelowBaseWidth() {
        val cramped = BlockTextLayout.availableWidthPx(
            baseWidthPx = 200,
            leftPx = 100,
            screenWidthPx = 1080,
            rightEdgeMarginPx = 3,
            nextBlockLeftPx = 150,
            neighborGapPx = 6
        )
        assertEquals("이웃이 겹쳐도 원래 폭보다 줄이지 않습니다", 200, cramped)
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
