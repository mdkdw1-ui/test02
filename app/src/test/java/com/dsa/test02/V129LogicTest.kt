package com.dsa.test02

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * v1.29: OCR 문단/줄 병합 · 원문 비침 원인 제거 · 지우기 여백 확대 테스트.
 *
 * - 같은 말풍선·문단 안의 줄들을 한 문단으로 묶어 문장이 중간에 끊기지 않게 번역한다
 * - 중국어/일본어/한국어(CJK)는 공백 없이, 라틴·숫자 단어 사이는 공백으로 잇는다
 * - 제목-본문, 종결 부호, 큰 간격·글자 크기 차이, 다른 열은 갈라 둔다
 * - 병합 문단은 합집합 rect 와 개별 줄 상자(parts/sourceRects)를 함께 들고 나간다
 * - Android 12+ 의 0.8 알파 상한(SAW + FLAG_NOT_TOUCHABLE)을 피하려고 블록별 작은 창을 쓴다
 * - 지우기 여백은 5.5~6dp 로 넓혔다
 */
class V129LogicTest {

    // ------------------------------------------------------------ 버전

    @Test
    fun versionIsAtLeast129() {
        // v1.30 이후에도 통과하도록 하한만 고정합니다(v1.28이 V127 테스트에 한 방식과 동일).
        assertTrue(AppBrand.VERSION_CODE >= 129)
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

    // ------------------------------------------------------------ 문단 병합

    private fun line(
        text: String,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        block: Int = 0
    ) = OcrParagraphMerger.Line(text, left, top, right, bottom, block)

    @Test
    fun sameBubbleTwoLinesMergeIntoOneSentenceWithCjkNoSpaceJoin() {
        val first = line("您的订单已送达，如有配送问题，", 170, 330, 770, 366, block = 0)
        val second = line("可先联系骑手。", 170, 382, 370, 418, block = 0)
        val paragraphs = OcrParagraphMerger.merge(listOf(first, second))
        assertEquals("말풍선 안 두 줄은 한 문단", 1, paragraphs.size)
        assertEquals(
            "您的订单已送达，如有配送问题，可先联系骑手。",
            paragraphs[0].text
        )
        assertEquals("원문 줄 수를 보존", 2, paragraphs[0].parts.size)
        // rect 는 포함된 줄들의 합집합
        assertEquals(170, paragraphs[0].left)
        assertEquals(330, paragraphs[0].top)
        assertEquals(770, paragraphs[0].right)
        assertEquals(418, paragraphs[0].bottom)
    }

    @Test
    fun noticeCardBodyLinesMergeWhileTitleStaysSeparate() {
        val title = line("温馨提示", 60, 640, 210, 682, block = 0)
        val body1 = line("您已成功下单，可与商家及骑手在此群联系，", 60, 720, 720, 752, block = 1)
        val body2 = line("快速了解出餐进度及修改备注信息", 60, 768, 500, 800, block = 1)
        val paragraphs = OcrParagraphMerger.merge(listOf(title, body1, body2))
        assertEquals("제목은 본문과 분리해 따로", 2, paragraphs.size)
        assertEquals("温馨提示", paragraphs[0].text)
        assertEquals(
            "您已成功下单，可与商家及骑手在此群联系，快速了解出餐进度及修改备注信息",
            paragraphs[1].text
        )
        assertEquals(2, paragraphs[1].parts.size)
    }

    @Test
    fun bigFontDifferenceKeepsTitleSeparateFromBody() {
        // 간격은 가깝지만 제목(50px)이 본문(32px)보다 1.56배 커서 분리
        val title = line("温馨提示", 60, 600, 260, 650, block = 0)
        val body = line("您已成功下单", 60, 660, 400, 692, block = 1)
        val paragraphs = OcrParagraphMerger.merge(listOf(title, body))
        assertEquals(2, paragraphs.size)
        assertFalse(OcrParagraphMerger.canMergeAcrossBlocks(paragraphs[0], paragraphs[1]))
    }

    @Test
    fun sameBlockLargeGapSplitsParagraph() {
        val top = line("첫 줄입니다", 100, 100, 400, 130, block = 0)
        val bottom = line("아주 먼 줄", 100, 220, 400, 250, block = 0) // gap 90 > 30*1.15
        val paragraphs = OcrParagraphMerger.merge(listOf(top, bottom))
        assertEquals(2, paragraphs.size)
    }

    @Test
    fun crossBlockContinuationWithoutSentenceEndingMerges() {
        val upper = line("주문이 배송되었습니다. 배송 문제가 있을", 100, 100, 700, 132, block = 0)
        val lower = line("먼저 라이더에게 연락하실 수 있습니다", 100, 136, 600, 168, block = 1)
        assertFalse(OcrParagraphMerger.endsWithSentenceEnding(upper.text))
        val paragraphs = OcrParagraphMerger.merge(listOf(upper, lower))
        assertEquals("다른 블록으로 쪼개져도 이어지는 줄은 병합", 1, paragraphs.size)
        assertEquals(
            "주문이 배송되었습니다. 배송 문제가 있을먼저 라이더에게 연락하실 수 있습니다",
            paragraphs[0].text
        )
    }

    @Test
    fun crossBlockMergeStopsAfterSentenceTerminator() {
        val upper = line("您的订单已送达。", 100, 100, 600, 132, block = 0)
        val lower = line("如有问题请先联系骑手", 100, 136, 600, 168, block = 1)
        assertTrue(OcrParagraphMerger.endsWithSentenceEnding("。"))
        val paragraphs = OcrParagraphMerger.merge(listOf(upper, lower))
        assertEquals("종결 부호로 끝난 앞줄 뒤로는 다른 블록을 잇지 않음", 2, paragraphs.size)
    }

    @Test
    fun englishLinesJoinWithSpace() {
        val first = line("Please check your order", 100, 100, 500, 130, block = 0)
        val second = line("details before delivery.", 100, 134, 500, 164, block = 1)
        val paragraphs = OcrParagraphMerger.merge(listOf(first, second))
        assertEquals(1, paragraphs.size)
        assertEquals("Please check your order details before delivery.", paragraphs[0].text)
    }

    @Test
    fun sameBlockEnglishLinesJoinWithSpace() {
        val first = line("This is the first", 100, 100, 500, 130, block = 3)
        val second = line("line of a paragraph.", 100, 134, 500, 164, block = 3)
        val paragraphs = OcrParagraphMerger.merge(listOf(first, second))
        assertEquals(1, paragraphs.size)
        assertEquals("This is the first line of a paragraph.", paragraphs[0].text)
    }

    @Test
    fun sideBySideColumnsAreNotMerged() {
        val left1 = line("左列첫번째줄", 50, 100, 480, 130, block = 0)
        val left2 = line("左列두번째줄", 50, 134, 480, 164, block = 0)
        val right1 = line("右列첫번째줄", 520, 102, 1000, 132, block = 1)
        val right2 = line("右列두번째줄", 520, 136, 1000, 166, block = 1)
        val paragraphs = OcrParagraphMerger.merge(listOf(left1, right1, left2, right2))
        assertEquals("왼쪽 열과 오른쪽 열은 합쳐지지 않음", 2, paragraphs.size)
        assertEquals("左列첫번째줄左列두번째줄", paragraphs[0].text)
        assertEquals("右列첫번째줄右列두번째줄", paragraphs[1].text)
    }

    @Test
    fun joinTextUsesNoSpaceForCjkAndSpaceForLatinWords() {
        assertEquals("안녕하세요", OcrParagraphMerger.joinText("안녕", "하세요"))
        assertEquals("您的订单已送达，如有配送问题，可先联系骑手。",
            OcrParagraphMerger.joinText("您的订单已送达，如有配送问题，", "可先联系骑手。"))
        assertEquals("Hello world", OcrParagraphMerger.joinText("Hello", "world"))
        assertEquals("확인하세요 iPhone 설정", OcrParagraphMerger.joinText("확인하세요", "iPhone 설정"))
        assertEquals("版本 1.29", OcrParagraphMerger.joinText("版本", "1.29"))
    }

    @Test
    fun mergedLineCarriesSourceRectsForErasing() {
        // RawLine / TranslatedBlock 이 sourceRects 를 들고 다니는지(기본값 포함)
        val plain = RawLine("원문", android.graphics.Rect(0, 0, 10, 10))
        assertTrue(plain.sourceRects.isEmpty())
        val block = TranslatedBlock(android.graphics.Rect(0, 0, 10, 10), "원문", "번역")
        assertTrue(block.sourceRects.isEmpty())
    }

    // ------------------------------------------------------------ 비침 원인·지우기 여백

    @Test
    fun androidTwelveOpacityCapIsDocumentedAndAvoided() {
        assertEquals(0.8f, AdaptiveOverlaySpec.SYSTEM_MAX_OBSCURING_OPACITY, 0.0001f)
        assertEquals(0xFF, AdaptiveOverlaySpec.SIMPLE_BACKGROUND_ALPHA)
        assertEquals(0xFF, AdaptiveOverlaySpec.BUSY_BACKGROUND_ALPHA)
        val source = captureServiceSource() ?: return
        // 블록 창은 FLAG_NOT_TOUCHABLE 없이(시스템 알파 0.8 강제 회피), alpha 1.0 으로 띄웁니다.
        val params = Regex("private fun blockWindowParams\\([\\s\\S]*?private fun blockScreenRects")
            .find(source)?.value
        assertNotNull("blockWindowParams를 찾지 못했습니다", params)
        val code = params!!.lines()
            .filterNot { it.trimStart().startsWith("//") || it.trimStart().startsWith("*") || it.trimStart().startsWith("/*") }
            .joinToString("\n")
        assertTrue("NOT_TOUCH_MODAL 로 상자 밖 터치를 통과시킵니다", code.contains("FLAG_NOT_TOUCH_MODAL"))
        assertFalse("NOT_TOUCHABLE 을 붙이면 시스템이 alpha 를 0.8로 깎습니다",
            code.contains("FLAG_NOT_TOUCHABLE"))
        assertTrue("창 alpha 를 1.0 으로 명시합니다", code.contains("alpha = 1.0f"))
        assertTrue("창 위치가 물리 화면 (0,0) 기준이 되게 컷아웃·인셋을 끕니다",
            code.contains("LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS") && code.contains("fitInsetsTypes = 0"))
    }

    @Test
    fun eraseMarginCoversTrailingGlyphs() {
        assertTrue(
            "지우기 여백은 5.5~6dp (v1.28: 3.75dp): ${AdaptiveOverlaySpec.ERASE_MARGIN_DP}",
            AdaptiveOverlaySpec.ERASE_MARGIN_DP in 5.5f..6.0f
        )
        val source = captureServiceSource() ?: return
        // 병합 문단의 개별 원문 줄 상자(sourceRects)까지 지우기 범위에 합칩니다.
        val adaptive = Regex("private fun addAdaptiveItem\\([\\s\\S]*?private fun rightNeighborLeft")
            .find(source)?.value
        assertNotNull("addAdaptiveItem을 찾지 못했습니다", adaptive)
        assertTrue("sourceRects 를 지우기 범위에 합칩니다", adaptive!!.contains("block.sourceRects"))
        assertTrue("100% 불투명 배경", adaptive.contains("style.backgroundColor or 0xFF000000.toInt()"))
    }

    @Test
    fun blockWindowsAreSmallAndTouchableSoSystemDoesNotCapAlpha() {
        assertTrue(AdaptiveOverlaySpec.ERASE_MARGIN_DP >= 5.5f)
        val source = captureServiceSource() ?: return
        assertTrue("블록별 창 목록을 씁니다", source.contains("private val blockWindows = ArrayList<BlockWindow>()"))
        assertTrue("블록 하나가 창 하나입니다", source.contains("private class BlockCardView("))
        assertTrue("상자 좌표를 담을 창 프레임을 계산합니다", source.contains("private fun makeBlockItem("))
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
