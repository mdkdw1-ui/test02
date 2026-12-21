package com.dsa.test02

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer

/**
 * v1.37: 고속 화면 변화 감지(3×6 그리드) · 일본어 후리가나 필터/세로쓰기 문단 병합 ·
 * 로컬 용어집 + URL/숫자/날짜 보호 전처리 테스트.
 *
 * - 버전 137 일치
 * - [FrameMotionPolicy]/[FrameMotionTracker]: Plane 바이트 버퍼 3×6 평균 밝기 시그니처(패딩·픽셀 간격·
 *   영역 자르기·초기 프레임·해상도 변경·강제 OCR·건너뛰기 리셋)
 * - [OcrParagraphMerger]: 후리가나 필터(가로 루비·세로 루비·오탐 방지)와 세로쓰기 오른쪽→왼쪽 병합
 * - [Glossary]/[GlossaryHolder]: 추가·수정·삭제·용량·JSON/텍스트 변환·캐시 지문
 * - [TextProtectionPolicy]: URL·이메일·날짜·금액·소수·버전·시각 보호, 플레이스홀더 원복,
 *   전각/공백/괄호 변형 허용, 소실 시 안전 폴백, 용어집 마스킹/원복
 * - 서비스·번역 클라이언트·설정 화면 배선(소스 검사)
 */
class V137LogicTest {

    // ------------------------------------------------------------ 버전

    @Test
    fun versionIs137() {
        // v1.38에서 버전이 올라 "137 이상 + build.gradle 일치"로 완화합니다(V125~V136과 같은 방식).
        assertTrue(AppBrand.VERSION_CODE >= 137)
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
        assertTrue((code?.toIntOrNull() ?: 0) >= 137)
        assertEquals(AppBrand.VERSION_CODE.toString(), code)
        assertEquals(AppBrand.VERSION_NAME, name)
    }

    @Test
    fun versionNamingStaysConsistent() {
        assertEquals("1." + (AppBrand.VERSION_CODE - 100), AppBrand.VERSION_NAME)
        assertEquals(AppBrand.NAME, AppBrand.NOTIFICATION_TITLE)
        assertEquals(AppBrand.NAME, AppBrand.HEADER_TITLE)
    }

    // ------------------------------------------------------------ FrameMotionPolicy (3×6 그리드)

    private fun luma(r: Int, g: Int, b: Int): Int = (r * 299 + g * 587 + b * 114) / 1000

    private fun rgbaImage(
        width: Int,
        height: Int,
        rowStride: Int = width * 4,
        pixelStride: Int = 4,
        pixel: (Int, Int) -> IntArray
    ): ByteArray {
        val bytes = ByteArray(rowStride * height) { 0x80.toByte() }
        for (y in 0 until height) {
            for (x in 0 until width) {
                val rgb = pixel(x, y)
                val base = y * rowStride + x * pixelStride
                bytes[base] = rgb[0].toByte()
                bytes[base + 1] = rgb[1].toByte()
                bytes[base + 2] = rgb[2].toByte()
                if (base + 3 < bytes.size) bytes[base + 3] = 0xFF.toByte()
            }
        }
        return bytes
    }

    private fun flatSig(value: Int): IntArray = IntArray(FrameMotionPolicy.CELL_COUNT) { value }

    @Test
    fun gridIsThreeBySixWithEighteenCells() {
        assertEquals(3, FrameMotionPolicy.GRID_COLS)
        assertEquals(6, FrameMotionPolicy.GRID_ROWS)
        assertEquals(18, FrameMotionPolicy.CELL_COUNT)
        assertEquals(18, flatSig(0).size)
    }

    @Test
    fun signatureComputesPerCellAverageLumaFromPlaneBytes() {
        // 30×60 화면: 각 칸은 10×10 px. 칸마다 다른 회색 값.
        val bytes = rgbaImage(30, 60) { x, y ->
            val gx = x / 10
            val gy = y / 10
            val gray = (gy * 3 + gx) * 4
            intArrayOf(gray, gray, gray)
        }
        val sig = FrameMotionPolicy.signatureFromBytes(bytes, 30, 60)
        assertNotNull(sig)
        assertEquals(18, sig!!.size)
        for (gy in 0 until 6) {
            for (gx in 0 until 3) {
                assertEquals("cell($gx,$gy)", (gy * 3 + gx) * 4, sig[gy * 3 + gx])
            }
        }
    }

    @Test
    fun signatureAveragesSamplesInsideBlock() {
        // 맨 위 왼쪽 칸: 세로줄마다 번갈아 흰/검 → 표본 평균 ≈ 128.
        val bytes = rgbaImage(30, 60) { x, y ->
            if (x < 10 && y < 10) {
                if (x % 2 == 0) intArrayOf(255, 255, 255) else intArrayOf(0, 0, 0)
            } else {
                intArrayOf(0, 0, 0)
            }
        }
        val sig = FrameMotionPolicy.signatureFromBytes(bytes, 30, 60)!!
        assertTrue("평균 밝기는 120~136 사이: ${sig[0]}", sig[0] in 120..136)
        assertEquals(0, sig[1])
        assertEquals(0, sig[17])
    }

    @Test
    fun signatureUsesLumaWeightsRedGreenBlue() {
        val red = rgbaImage(6, 12) { _, _ -> intArrayOf(255, 0, 0) }
        val green = rgbaImage(6, 12) { _, _ -> intArrayOf(0, 255, 0) }
        val blue = rgbaImage(6, 12) { _, _ -> intArrayOf(0, 0, 255) }
        assertEquals(luma(255, 0, 0), FrameMotionPolicy.signatureFromBytes(red, 6, 12)!![0])
        assertEquals(luma(0, 255, 0), FrameMotionPolicy.signatureFromBytes(green, 6, 12)!![0])
        assertEquals(luma(0, 0, 255), FrameMotionPolicy.signatureFromBytes(blue, 6, 12)!![0])
        assertEquals(76, luma(255, 0, 0))
        assertEquals(149, luma(0, 255, 0))
        assertEquals(29, luma(0, 0, 255))
    }

    @Test
    fun signatureHandlesRowStridePadding() {
        // width=6, rowStride=64(한 행에 24바이트 픽셀 + 40바이트 패딩). 패딩은 0xFF 로 채워 둔다.
        val rowStride = 64
        val bytes = rgbaImage(6, 12, rowStride = rowStride) { _, _ -> intArrayOf(200, 200, 200) }
        for (y in 0 until 12) {
            for (i in y * rowStride + 6 * 4 until (y + 1) * rowStride) {
                bytes[i] = 0xFF.toByte()
            }
        }
        val sig = FrameMotionPolicy.signatureFromBytes(bytes, 6, 12, rowStride = rowStride)!!
        for (value in sig) assertEquals("패딩을 읽으면 255 가 섞입니다", 200, value)
    }

    @Test
    fun signatureHandlesPixelStrideFive() {
        val bytes = rgbaImage(6, 12, rowStride = 6 * 5, pixelStride = 5) { _, _ ->
            intArrayOf(10, 20, 30)
        }
        val sig = FrameMotionPolicy.signatureFromBytes(
            bytes, 6, 12, rowStride = 6 * 5, pixelStride = 5
        )!!
        val expected = luma(10, 20, 30)
        for (value in sig) assertEquals(expected, value)
    }

    @Test
    fun signatureReadsOnlyRequestedRegion() {
        // 왼쪽 절반(x<15)은 10, 오른쪽 절반은 200.
        val bytes = rgbaImage(30, 60) { x, _ ->
            if (x < 15) intArrayOf(10, 10, 10) else intArrayOf(200, 200, 200)
        }
        val right = FrameMotionPolicy.signatureFromBytes(
            bytes, 30, 60, left = 15, columnsWidth = 15
        )!!
        for (value in right) assertEquals(200, value)
        // 위 절반(y<30)은 10, 아래 절반은 200.
        val bottomBytes = rgbaImage(30, 60) { _, y ->
            if (y < 30) intArrayOf(10, 10, 10) else intArrayOf(200, 200, 200)
        }
        val bottom = FrameMotionPolicy.signatureFromBytes(
            bottomBytes, 30, 60, top = 30, rows = 30
        )!!
        for (value in bottom) assertEquals(200, value)
    }

    @Test
    fun signatureReturnsNullForInvalidOrTinyBuffers() {
        assertNull(FrameMotionPolicy.signatureFromBytes(ByteArray(0), 10, 10))
        val small = rgbaImage(10, 10) { _, _ -> intArrayOf(100, 100, 100) }
        assertNull("pixelStride<3 은 읽을 수 없음", FrameMotionPolicy.signatureFromBytes(small, 10, 10, pixelStride = 2))
        assertNull("가로가 그리드보다 작음", FrameMotionPolicy.signatureFromBytes(small, 2, 10))
        assertNull("세로가 그리드보다 작음", FrameMotionPolicy.signatureFromBytes(small, 10, 5))
        assertNull(
            "버퍼가 잘림",
            FrameMotionPolicy.signatureFromPlane(ByteBuffer.wrap(ByteArray(8)), 300, 300, 1200, 4)
        )
    }

    @Test
    fun signatureDoesNotMoveBufferPosition() {
        val bytes = rgbaImage(30, 60) { _, _ -> intArrayOf(100, 100, 100) }
        val buffer = ByteBuffer.wrap(bytes)
        buffer.position(7)
        val sig = FrameMotionPolicy.signatureFromPlane(buffer, 30, 60, 30 * 4, 4)
        assertNotNull(sig)
        assertEquals("절대 읽기라 buffer.position 을 건드리지 않습니다", 7, buffer.position())
    }

    @Test
    fun changedCellCountAndThresholdBoundaries() {
        val a = flatSig(100)
        val b = flatSig(100)
        b[4] = 107 // delta 7 < 8
        assertEquals(0, FrameMotionPolicy.changedCellCount(a, b))
        assertFalse(FrameMotionPolicy.isChanged(a, b))
        b[4] = 108 // delta 8 == 임계치
        assertEquals(1, FrameMotionPolicy.changedCellCount(a, b))
        assertTrue(FrameMotionPolicy.isChanged(a, b))
        val c = flatSig(100)
        c[0] = 92
        c[1] = 92
        assertEquals(2, FrameMotionPolicy.changedCellCount(a, c))
        assertFalse("바뀐 칸이 1개 필요하면 2개는 당연히 변화", FrameMotionPolicy.isChanged(a, c, minChangedCells = 3))
        assertTrue(FrameMotionPolicy.isChanged(a, c, minChangedCells = 2))
        assertEquals(Int.MAX_VALUE, FrameMotionPolicy.changedCellCount(a, IntArray(3)))
        assertTrue(FrameMotionPolicy.isChanged(a, c.copyOf(3)))
        assertTrue("기준이 없으면 바뀐 것으로 봅니다", FrameMotionPolicy.isChanged(null, a))
    }

    @Test
    fun trackerFirstFrameUnchangedAndChangedLifecycle() {
        val tracker = FrameMotionTracker()
        assertEquals(FrameMotionTracker.Decision.FIRST, tracker.evaluate(flatSig(100), 1080, 2400))
        assertTrue(tracker.hasBaseline())
        assertEquals(FrameMotionTracker.Decision.UNCHANGED, tracker.evaluate(flatSig(100), 1080, 2400))
        assertEquals(1, tracker.skippedRuns)
        assertEquals(FrameMotionTracker.Decision.UNCHANGED, tracker.evaluate(flatSig(102), 1080, 2400))
        assertEquals(2, tracker.skippedRuns)
        // 임계치 이상 바뀐 칸 → CHANGED, 건너뛰기 0으로
        val changed = flatSig(100)
        changed[5] = 115
        assertEquals(FrameMotionTracker.Decision.CHANGED, tracker.evaluate(changed, 1080, 2400))
        assertEquals(0, tracker.skippedRuns)
        // 새 기준은 changed → 같은 시그니처는 UNCHANGED
        assertEquals(FrameMotionTracker.Decision.UNCHANGED, tracker.evaluate(changed, 1080, 2400))
    }

    @Test
    fun trackerNullSignatureAlwaysOcr() {
        val tracker = FrameMotionTracker()
        assertEquals(FrameMotionTracker.Decision.FIRST, tracker.evaluate(flatSig(100), 100, 200))
        assertEquals(FrameMotionTracker.Decision.CHANGED, tracker.evaluate(null, 100, 200))
        assertFalse(tracker.hasBaseline())
        assertEquals(FrameMotionTracker.Decision.FIRST, tracker.evaluate(flatSig(100), 100, 200))
        assertEquals(FrameMotionTracker.Decision.CHANGED, tracker.evaluate(IntArray(4), 100, 200))
    }

    @Test
    fun trackerResolutionChangeForcesOcr() {
        val tracker = FrameMotionTracker()
        assertEquals(FrameMotionTracker.Decision.FIRST, tracker.evaluate(flatSig(100), 1080, 2400))
        assertEquals(FrameMotionTracker.Decision.UNCHANGED, tracker.evaluate(flatSig(100), 1080, 2400))
        assertEquals(FrameMotionTracker.Decision.RESOLUTION_CHANGED, tracker.evaluate(flatSig(100), 2400, 1080))
        assertEquals(FrameMotionTracker.Decision.UNCHANGED, tracker.evaluate(flatSig(100), 2400, 1080))
        // 영역(높이)이 바뀌어도 해상도 변경으로 봅니다.
        assertEquals(FrameMotionTracker.Decision.RESOLUTION_CHANGED, tracker.evaluate(flatSig(100), 2400, 1008))
    }

    @Test
    fun trackerForceNextOcrAndPeriodicForce() {
        val tracker = FrameMotionTracker(forceAfterSkips = 3)
        assertEquals(FrameMotionTracker.Decision.FIRST, tracker.evaluate(flatSig(50), 100, 100))
        tracker.forceNextOcr()
        assertEquals(FrameMotionTracker.Decision.FORCED, tracker.evaluate(flatSig(50), 100, 100))
        // 강제는 한 번만
        assertEquals(FrameMotionTracker.Decision.UNCHANGED, tracker.evaluate(flatSig(50), 100, 100))
        assertEquals(FrameMotionTracker.Decision.UNCHANGED, tracker.evaluate(flatSig(50), 100, 100))
        assertEquals("3번째 연속 건너뛰기에서 안전하게 OCR", FrameMotionTracker.Decision.FORCED, tracker.evaluate(flatSig(50), 100, 100))
        assertEquals(0, tracker.skippedRuns)
    }

    @Test
    fun trackerResetClearsBaselineAndCounters() {
        val tracker = FrameMotionTracker()
        tracker.evaluate(flatSig(10), 10, 10)
        tracker.evaluate(flatSig(10), 10, 10)
        assertTrue(tracker.skippedRuns > 0)
        tracker.reset()
        assertFalse(tracker.hasBaseline())
        assertEquals(0, tracker.skippedRuns)
        assertEquals(FrameMotionTracker.Decision.FIRST, tracker.evaluate(flatSig(10), 10, 10))
    }

    @Test
    fun trackerNeedsOcrOnlySkipsUnchanged() {
        assertFalse(FrameMotionTracker.needsOcr(FrameMotionTracker.Decision.UNCHANGED))
        assertTrue(FrameMotionTracker.needsOcr(FrameMotionTracker.Decision.FIRST))
        assertTrue(FrameMotionTracker.needsOcr(FrameMotionTracker.Decision.CHANGED))
        assertTrue(FrameMotionTracker.needsOcr(FrameMotionTracker.Decision.FORCED))
        assertTrue(FrameMotionTracker.needsOcr(FrameMotionTracker.Decision.RESOLUTION_CHANGED))
    }

    // ------------------------------------------------------------ 후리가나 필터

    private fun line(
        text: String,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        block: Int = 0
    ) = OcrParagraphMerger.Line(text, left, top, right, bottom, block)

    private fun bodyContext(): List<OcrParagraphMerger.Line> = listOf(
        line("漢字", 100, 100, 200, 130, block = 0),
        line("これはテストです", 100, 160, 400, 190, block = 1)
    )

    @Test
    fun furiganaAboveKanjiIsFilteredOut() {
        val furigana = line("かんじ", 110, 84, 190, 96, block = 2) // 높이 12, 한자 줄 바로 위
        val lines = bodyContext() + furigana
        val result = OcrParagraphMerger.filterFurigana(lines)
        assertEquals(listOf("かんじ"), result.filtered.map { it.text })
        assertEquals(2, result.kept.size)
        val paragraphs = OcrParagraphMerger.merge(lines)
        assertTrue(paragraphs.none { it.text.contains("かんじ") })
    }

    @Test
    fun furiganaBesideVerticalKanjiColumnIsFilteredOut() {
        val host = line("漢字", 300, 100, 340, 300, block = 0) // 세로 열: 폭 40, 높이 200
        val neighbor = line("日本語", 230, 100, 270, 300, block = 1)
        val furigana = line("かんじ", 346, 100, 361, 190, block = 2) // 폭 15, 오른쪽에 바싹
        val result = OcrParagraphMerger.filterFurigana(listOf(host, neighbor, furigana))
        assertEquals(listOf("かんじ"), result.filtered.map { it.text })
        assertEquals(2, result.kept.size)
    }

    @Test
    fun normalSizedKanaSentenceIsNotFiltered() {
        val line1 = line("これはテスト", 100, 100, 400, 130, block = 0)
        val line2 = line("ありがとうございます", 100, 140, 500, 170, block = 0)
        val result = OcrParagraphMerger.filterFurigana(listOf(line1, line2))
        assertTrue(result.filtered.isEmpty())
        assertEquals(2, result.kept.size)
    }

    @Test
    fun smallKanaLineNotAdjacentToKanjiIsKept() {
        val kanji = line("漢字", 100, 100, 200, 130, block = 0)
        val body = line("これはテストです", 100, 160, 400, 190, block = 1)
        val farAway = line("かな", 600, 600, 650, 612, block = 2) // 멀리 떨어진 작은 가나
        val result = OcrParagraphMerger.filterFurigana(listOf(kanji, body, farAway))
        assertTrue(result.filtered.isEmpty())
        assertTrue(result.kept.any { it.text == "かな" })
    }

    @Test
    fun smallKoreanEnglishChineseLinesNeverTreatedAsFurigana() {
        val host = line("漢字", 100, 100, 200, 130, block = 0)
        val body = line("これはテストです", 100, 160, 400, 190, block = 1)
        // 한자 줄 바로 위의 작은 한국어·영어·중국어 줄: 가나 전용이 아니므로 거르지 않습니다.
        val korean = line("안녕", 110, 84, 190, 96, block = 2)
        val english = line("note", 110, 84, 190, 96, block = 3)
        val chinese = line("注音", 110, 84, 190, 96, block = 4)
        val result = OcrParagraphMerger.filterFurigana(listOf(host, body, korean, english, chinese))
        assertTrue(result.filtered.isEmpty())
        assertEquals(5, result.kept.size)
        for (paragraph in OcrParagraphMerger.merge(listOf(host, body, korean))) {
            assertFalse(paragraph.text.contains("かんじ"))
        }
        // 일반 한국어·영어·중국어 문장 병합은 그대로 동작합니다.
        val ko1 = line("배송 문제가 있을", 100, 100, 700, 132, block = 0)
        val ko2 = line("먼저 연락하세요", 100, 136, 600, 168, block = 1)
        assertEquals(1, OcrParagraphMerger.merge(listOf(ko1, ko2)).size)
        val en1 = line("Please check your order", 100, 100, 500, 130, block = 0)
        val en2 = line("details before delivery.", 100, 134, 500, 164, block = 1)
        assertEquals(1, OcrParagraphMerger.merge(listOf(en1, en2)).size)
    }

    @Test
    fun kanaOnlyClassificationIsStrict() {
        assertTrue(OcrParagraphMerger.isKanaOnly("かんじ"))
        assertTrue(OcrParagraphMerger.isKanaOnly("カタカナ"))
        assertTrue(OcrParagraphMerger.isKanaOnly("かな。"))
        assertTrue(OcrParagraphMerger.isKanaOnly("カナ・ー"))
        assertFalse(OcrParagraphMerger.isKanaOnly("漢字"))
        assertFalse(OcrParagraphMerger.isKanaOnly("漢字かな"))
        assertFalse(OcrParagraphMerger.isKanaOnly("Aかな"))
        assertFalse(OcrParagraphMerger.isKanaOnly("안녕"))
        assertFalse(OcrParagraphMerger.isKanaOnly("..."))
        assertTrue(OcrParagraphMerger.hasKanji("漢字"))
        assertFalse(OcrParagraphMerger.hasKanji("かんじ"))
        assertFalse(OcrParagraphMerger.hasKanji("한국어"))
    }

    @Test
    fun furiganaFilterCanBeDisabledByOption() {
        val furigana = line("かんじ", 110, 84, 190, 96, block = 2)
        val lines = bodyContext() + furigana
        val paragraphs = OcrParagraphMerger.merge(
            lines, OcrParagraphMerger.Options(filterFurigana = false, mergeVertical = true)
        )
        assertTrue(paragraphs.any { it.text.contains("かんじ") })
    }

    @Test
    fun tooLongKanaLineIsNotFilteredAsFurigana() {
        val host = line("漢字", 100, 100, 400, 130, block = 0)
        val body = line("これはテストです", 100, 160, 400, 190, block = 1)
        val longKana = line("あいうえおかきくけこさしすせそたちつ", 110, 70, 390, 82, block = 2)
        val result = OcrParagraphMerger.filterFurigana(listOf(host, body, longKana))
        assertTrue(result.filtered.isEmpty())
    }

    @Test
    fun stackedVerticalKanaSegmentIsNotMistakenForRuby() {
        // 한 세로 열의 위·아래 조각(같은 폭)은 후리가나로 거르지 않습니다.
        val seg1 = line("今日", 300, 100, 340, 250, block = 0)
        val seg2 = line("は", 300, 260, 340, 340, block = 0)
        val other = line("いい天気", 230, 100, 270, 400, block = 1)
        val result = OcrParagraphMerger.filterFurigana(listOf(seg1, seg2, other))
        assertTrue(result.filtered.isEmpty())
        assertEquals(3, result.kept.size)
    }

    @Test
    fun shortFinalVerticalKanaColumnIsNotFurigana() {
        // "です" 처럼 폭이 본문 열과 같은 짧은 마지막 열은 후리가나가 아닙니다.
        val col1 = line("今日は", 300, 100, 340, 400, block = 0)
        val col2 = line("いい天気", 230, 100, 270, 400, block = 1)
        val col3 = line("です", 160, 100, 200, 220, block = 2)
        val result = OcrParagraphMerger.filterFurigana(listOf(col1, col2, col3))
        assertTrue(result.filtered.isEmpty())
        assertEquals(3, result.kept.size)
    }

    // ------------------------------------------------------------ 세로쓰기 병합

    @Test
    fun verticalColumnsMergeRightToLeftInReadingOrder() {
        val right = line("今日は", 300, 100, 340, 400, block = 0)
        val middle = line("いい天気", 230, 100, 270, 400, block = 1)
        val left = line("です", 160, 100, 200, 220, block = 2)
        // 일부러 뒤섞고 블록 번호도 다르게 넣습니다.
        val paragraphs = OcrParagraphMerger.merge(listOf(left, right, middle))
        assertEquals("세로 열 3개는 한 문단", 1, paragraphs.size)
        val p = paragraphs[0]
        assertEquals("오른쪽 열부터 읽습니다", "今日はいい天気です", p.text)
        assertEquals("부품 순서도 읽기 순서", listOf("今日は", "いい天気", "です"), p.parts.map { it.text })
        assertEquals(160, p.left)
        assertEquals(100, p.top)
        assertEquals(340, p.right)
        assertEquals(400, p.bottom)
    }

    @Test
    fun verticalColumnWithStackedSegmentsMergesTopToBottom() {
        val rightTop = line("今日", 300, 100, 340, 250, block = 0)
        val rightBottom = line("は", 300, 260, 340, 340, block = 0)
        val leftCol = line("いい天気", 230, 100, 270, 400, block = 1)
        val paragraphs = OcrParagraphMerger.merge(listOf(rightBottom, leftCol, rightTop))
        assertEquals(1, paragraphs.size)
        assertEquals("今日はいい天気", paragraphs[0].text)
        assertEquals(listOf("今日", "は", "いい天気"), paragraphs[0].parts.map { it.text })
    }

    @Test
    fun verticalParagraphAndHorizontalLineStaySeparate() {
        val vRight = line("今日は", 300, 100, 340, 400, block = 0)
        val vLeft = line("いい天気", 230, 100, 270, 400, block = 1)
        val horizontal = line("아래 자막입니다", 100, 600, 600, 632, block = 2)
        val paragraphs = OcrParagraphMerger.merge(listOf(vLeft, vRight, horizontal))
        assertEquals(2, paragraphs.size)
        assertTrue(paragraphs.any { it.text == "今日はいい天気" })
        assertTrue(paragraphs.any { it.text == "아래 자막입니다" })
    }

    @Test
    fun singleVerticalColumnIsNotChanged() {
        val only = line("今日はいい天気", 300, 100, 340, 500, block = 0)
        val other = line("가로 문장", 100, 600, 500, 632, block = 1)
        val paragraphs = OcrParagraphMerger.merge(listOf(only, other))
        assertEquals(2, paragraphs.size)
        assertTrue(paragraphs.any { it.text == "今日はいい天気" })
    }

    @Test
    fun tallLatinOrKoreanColumnsAreNotMergedAsVerticalJapanese() {
        val a = line("Column", 300, 100, 340, 400, block = 0)
        val b = line("Text", 230, 100, 270, 400, block = 1)
        assertFalse(OcrParagraphMerger.isVerticalColumnLine(a))
        assertFalse(OcrParagraphMerger.isVerticalColumnLine(b))
        val (paragraphs, rest) = OcrParagraphMerger.mergeVerticalColumns(listOf(a, b))
        assertTrue("라틴 세로 목록은 세로쓰기로 병합하지 않음", paragraphs.isEmpty())
        assertEquals(2, rest.size)
        val ko = line("한국어", 300, 100, 340, 400, block = 2)
        assertFalse(OcrParagraphMerger.isVerticalColumnLine(ko))
    }

    @Test
    fun verticalColumnsNeedHorizontalAdjacencyAndVerticalOverlap() {
        val near1 = line("今日は", 300, 100, 340, 400, block = 0)
        val near2 = line("いい天気", 230, 100, 270, 400, block = 1)
        assertEquals(1, OcrParagraphMerger.merge(listOf(near1, near2)).size)
        // 가로 간격이 너무 멀면(> 너비×3) 합치지 않음
        val far = line("いい天気", 20, 100, 60, 400, block = 1)
        assertTrue(OcrParagraphMerger.mergeVerticalColumns(listOf(near1, far)).first.isEmpty())
        assertEquals(2, OcrParagraphMerger.mergeVerticalColumns(listOf(near1, far)).second.size)
        // 세로 범위가 겹치지 않으면 합치지 않음
        val noOverlap = line("いい天気", 230, 500, 270, 800, block = 1)
        assertTrue(OcrParagraphMerger.mergeVerticalColumns(listOf(near1, noOverlap)).first.isEmpty())
        assertEquals(2, OcrParagraphMerger.mergeVerticalColumns(listOf(near1, noOverlap)).second.size)
    }

    @Test
    fun verticalMergeCanBeDisabledByOption() {
        val right = line("今日は", 300, 100, 340, 400, block = 0)
        val left = line("いい天気", 230, 100, 270, 400, block = 1)
        // 기본(세로 병합 켬)은 오른쪽→왼쪽 읽기 순서
        assertEquals("今日はいい天気", OcrParagraphMerger.merge(listOf(right, left))[0].text)
        // 옵션을 끄면 세로 읽기 순서로 합치지 않습니다(가로 규칙 결과).
        val paragraphs = OcrParagraphMerger.merge(
            listOf(right, left),
            OcrParagraphMerger.Options(filterFurigana = true, mergeVertical = false)
        )
        assertTrue(paragraphs.none { it.text == "今日はいい天気" })
        assertEquals("いい天気", paragraphs[0].parts.first().text)
    }

    @Test
    fun verticalColumnLineAspectBoundary() {
        assertTrue(OcrParagraphMerger.isVerticalColumnLine(line("日本", 100, 0, 120, 30))) // 30 >= 20*1.5
        assertFalse(OcrParagraphMerger.isVerticalColumnLine(line("日本", 100, 0, 120, 29)))
        assertFalse(OcrParagraphMerger.isVerticalColumnLine(line("日本", 100, 0, 200, 130))) // 가로
    }

    // ------------------------------------------------------------ Glossary

    @Test
    fun glossaryAddsUpdatesAndFindsEntries() {
        val g = Glossary()
        assertTrue(g.isEmpty)
        val first = g.put("  原神 ", " 원신 ")
        assertNotNull(first)
        assertEquals("原神", first!!.source)
        assertEquals("원신", first.target)
        assertEquals(1, g.size)
        // 같은 원문(대소문자 무시)은 수정
        g.put("genshin", "원신")
        g.put("GENSHIN", "원신 게임")
        assertEquals(2, g.size)
        assertEquals("원신 게임", g.find("genshin"))
        assertEquals("원신", g.find("原神"))
        assertNull(g.find("없는용어"))
        // 빈 값은 추가하지 않음
        assertNull(g.put("", "x"))
        assertNull(g.put("x", "   "))
        assertEquals(2, g.size)
    }

    @Test
    fun glossaryRemovesAndRespectsCapacity() {
        val g = Glossary(capacity = 3)
        g.put("a", "A")
        g.put("b", "B")
        g.put("c", "C")
        g.put("d", "D") // 오래된 a 가 밀려남
        assertEquals(3, g.size)
        assertNull(g.find("a"))
        assertEquals("D", g.find("d"))
        assertTrue(g.remove("B"))
        assertFalse(g.remove("없음"))
        assertTrue(g.removeAt(0))
        assertFalse(g.removeAt(99))
        assertEquals(1, g.size)
        g.clear()
        assertTrue(g.isEmpty)
    }

    @Test
    fun glossaryJsonEncodeDecodeRoundTripAndBrokenFallback() {
        val g = Glossary()
        g.put("原神", "원신")
        g.put("Play \"Shop\"", "플레이 상점")
        val json = g.encode()
        val decoded = Glossary.decode(json)
        assertEquals(2, decoded.size)
        assertEquals("원신", decoded.find("原神"))
        assertEquals("플레이 상점", decoded.find("Play \"Shop\""))
        assertTrue(Glossary.decode(null).isEmpty)
        assertTrue(Glossary.decode("{broken").isEmpty)
        assertTrue(Glossary.decode("[1,2,3]").isEmpty)
    }

    @Test
    fun glossaryTextExportAndImportFormats() {
        val g = Glossary()
        g.put("原神", "원신")
        g.put("Genshin", "원신")
        val text = g.exportText()
        assertEquals("原神=원신\nGenshin=원신", text)
        val roundTrip = Glossary.fromText(text)
        assertEquals(2, roundTrip.size)
        assertEquals("원신", roundTrip.find("Genshin"))
        val mixed = Glossary.fromText(
            "# 주석\n\n原神=원신\nGenshin\t원신\n星穹鐵道 → 붕괴: 스타레일\n잘못된줄\n=빈원문"
        )
        assertEquals(3, mixed.size)
        assertEquals("붕괴: 스타레일", mixed.find("星穹鐵道"))
        // JSON 도 fromText 로 읽습니다.
        assertEquals(1, Glossary.fromText("""[{"s":"原神","t":"원신"}]""").size)
        assertTrue(Glossary.fromText("  ").isEmpty)
    }

    @Test
    fun glossaryHolderSignatureChangesWithContentAndToggle() {
        GlossaryHolder.reset()
        assertEquals("g0", GlossaryHolder.signature())
        val g1 = Glossary()
        g1.put("原神", "원신")
        GlossaryHolder.update(g1, enabled = true)
        val sig1 = GlossaryHolder.signature()
        assertTrue(sig1.startsWith("g1:"))
        assertEquals("원신", GlossaryHolder.active().find("原神"))
        GlossaryHolder.update(g1, enabled = false)
        assertEquals("꺼져 있으면 캐시 지문이 빈 용어집과 같음", "g0", GlossaryHolder.signature())
        assertTrue(GlossaryHolder.active().isEmpty)
        val g2 = Glossary()
        g2.put("原神", "원신")
        g2.put("星穹", "스타레일")
        GlossaryHolder.update(g2, enabled = true)
        assertTrue("내용이 바뀌면 캐시 지문도 바뀝니다", GlossaryHolder.signature() != sig1)
        GlossaryHolder.reset()
    }

    // ------------------------------------------------------------ TextProtectionPolicy

    @Test
    fun urlIsProtectedWithPlaceholderAndRestored() {
        val text = "자세한 내용은 https://example.com/a?b=1 참고하세요."
        val prepared = TextProtectionPolicy.prepare(text)
        assertEquals(1, prepared.tokens.size)
        assertTrue(prepared.masked.contains("[[#1]]"))
        assertFalse(prepared.masked.contains("https://"))
        val restored = TextProtectionPolicy.restore(
            "See [[#1]] for details.", prepared
        )
        assertTrue(restored.restoredAll)
        assertEquals("See https://example.com/a?b=1 for details.", restored.text)
        // 문장 끝 마침표는 URL 에 포함하지 않습니다.
        val withPeriod = TextProtectionPolicy.prepare("visit www.naver.com.")
        assertEquals("www.naver.com", withPeriod.tokens[0].original)
        assertEquals("visit [[#1]].", withPeriod.masked)
    }

    @Test
    fun emailAndTimeAreProtected() {
        val email = TextProtectionPolicy.prepare("문의: help.me+1@test.co.kr 로 주세요")
        assertEquals(1, email.tokens.size)
        assertEquals("help.me+1@test.co.kr", email.tokens[0].original)
        assertEquals(
            "Please contact help.me+1@test.co.kr",
            TextProtectionPolicy.restore("Please contact [[#1]]", email).text
        )
        val time = TextProtectionPolicy.prepare("회의는 14:30:05 에 시작합니다")
        assertEquals("14:30:05", time.tokens[0].original)
        assertEquals("The meeting starts at 14:30:05", TextProtectionPolicy.restore("The meeting starts at [[#1]]", time).text)
    }

    @Test
    fun datesAreProtectedInKoreanEnglishJapaneseForms() {
        val cases = listOf(
            "2026-12-20", "2026/12/20", "2026.12.20", "2026년 12월 20일",
            "12월 20일", "2026年12月20日", "12月20日", "12/20/2026"
        )
        for (value in cases) {
            val prepared = TextProtectionPolicy.prepare("날짜 $value 확인")
            assertEquals("날짜 $value 는 보호되어야 합니다", 1, prepared.tokens.size)
            assertEquals(value, prepared.tokens[0].original)
            assertEquals("Check date $value", TextProtectionPolicy.restore("Check date [[#1]]", prepared).text)
        }
    }

    @Test
    fun amountsAndCurrencyAreProtected() {
        val cases = listOf(
            "₩1,000", "$9.99", "1,234원", "2만원", "100元", "500円", "10 USD"
        )
        for (value in cases) {
            val prepared = TextProtectionPolicy.prepare("가격 $value 입니다")
            assertEquals("$value 는 보호되어야 합니다", 1, prepared.tokens.size)
            assertEquals(value, prepared.tokens[0].original)
            assertEquals("Price $value", TextProtectionPolicy.restore("Price [[#1]]", prepared).text)
        }
    }

    @Test
    fun decimalsAndVersionsAreProtectedAsSingleTokens() {
        val version = TextProtectionPolicy.prepare("My 화면번역 v1.37.0 업데이트")
        assertEquals(1, version.tokens.size)
        assertEquals("v1.37.0", version.tokens[0].original)
        assertEquals("My Screen Translate v1.37.0 update",
            TextProtectionPolicy.restore("My Screen Translate [[#1]] update", version).text)

        val plainVersion = TextProtectionPolicy.prepare("버전 2.0.1-beta 배포")
        assertEquals(1, plainVersion.tokens.size)
        assertEquals("2.0.1-beta", plainVersion.tokens[0].original)

        val decimal = TextProtectionPolicy.prepare("비율은 3.14 입니다")
        assertEquals(1, decimal.tokens.size)
        assertEquals("3.14", decimal.tokens[0].original)
        assertEquals("The ratio is 3.14", TextProtectionPolicy.restore("The ratio is [[#1]]", decimal).text)

        val both = TextProtectionPolicy.prepare("버전 1.37.0, 비율 3.14")
        assertEquals(2, both.tokens.size)
        assertEquals(listOf("1.37.0", "3.14"), both.tokens.map { it.original })
    }

    @Test
    fun ordinaryKoreanEnglishSentencesHaveNoFalseProtection() {
        val ko = "배송 문제가 있을 때는 먼저 라이더에게 연락하실 수 있습니다"
        val en = "Please check your order details before delivery!"
        val ja = "今日はいい天気ですね。散歩に行きましょう。"
        for (text in listOf(ko, en, ja)) {
            val prepared = TextProtectionPolicy.prepare(text)
            assertEquals("오탐 없음: $text", 0, prepared.tokens.size)
            assertEquals(text, prepared.masked)
        }
        // 날짜로 오인하지 않는 단순 숫자 나열(일반 숫자 규칙으로 각각 보호)
        val numbers = TextProtectionPolicy.prepare("1 2 3 4 5")
        assertEquals(5, numbers.tokens.size)
        assertEquals("1", numbers.tokens[0].original)
    }

    @Test
    fun plainNumbersGroupedDecimalsAndPercentagesAreProtected() {
        val count = TextProtectionPolicy.prepare("사과 3개 주세요")
        assertEquals(1, count.tokens.size)
        assertEquals("3", count.tokens[0].original)
        assertEquals("사과 [[#1]]개 주세요", count.masked)
        assertEquals("Give me 3 사과", TextProtectionPolicy.restore("Give me [[#1]] 사과", count).text)

        val grouped = TextProtectionPolicy.prepare("금액은 1,234.56 입니다")
        assertEquals(1, grouped.tokens.size)
        assertEquals("1,234.56", grouped.tokens[0].original)

        val percent = TextProtectionPolicy.prepare("성공률 100% 달성")
        assertEquals(1, percent.tokens.size)
        assertEquals("100", percent.tokens[0].original)

        // 영숫자 단어 안의 숫자는 건드리지 않습니다.
        val word = TextProtectionPolicy.prepare("5G 네트워크")
        assertTrue(word.tokens.isEmpty())
        // 인용 표기 [1] 안의 숫자도 보호하지 않습니다.
        val cite = TextProtectionPolicy.prepare("원문 [1] 표기")
        assertTrue(cite.tokens.isEmpty())
    }

    @Test
    fun multiplePlaceholdersRestoreEvenWhenTranslationReordersThem() {
        val text = "2026-12-20 에 https://a.com 에서 3.14 확인"
        val prepared = TextProtectionPolicy.prepare(text)
        assertEquals(3, prepared.tokens.size)
        val restored = TextProtectionPolicy.restore(
            "At [[#2]] on [[#1]] the value was [[#3]]", prepared
        )
        assertTrue(restored.restoredAll)
        assertEquals("At https://a.com on 2026-12-20 the value was 3.14", restored.text)
    }

    @Test
    fun restoreToleratesFullWidthSpacesAndCollapsedBrackets() {
        val prepared = TextProtectionPolicy.prepare("가격 $9.99 지금")
        assertEquals(1, prepared.tokens.size)
        assertEquals("Price $9.99", TextProtectionPolicy.restore("Price ［［＃１］］", prepared).text)
        assertEquals("Price $9.99", TextProtectionPolicy.restore("Price [[ # 1 ]]", prepared).text)
        assertEquals("Price $9.99", TextProtectionPolicy.restore("Price [ #1 ]", prepared).text)
        assertEquals("Price $9.99", TextProtectionPolicy.restore("Price [#1]", prepared).text)
        assertEquals("Price $9.99", TextProtectionPolicy.restore("Price [[1]]", prepared).text)
        // 일반 인용 표기 [1]은 오치환하지 않고 누락 토큰만 끝에 보존합니다.
        assertEquals("Price [1] $9.99", TextProtectionPolicy.restore("Price [1]", prepared).text)
    }

    @Test
    fun missingPlaceholderFallsBackByAppendingOriginal() {
        val prepared = TextProtectionPolicy.prepare("가격 $9.99 입니다")
        val restored = TextProtectionPolicy.restore("The price is good", prepared)
        assertFalse(restored.restoredAll)
        assertEquals(1, restored.missing.size)
        assertEquals("The price is good $9.99", restored.text)
        assertEquals("$9.99", restored.missing[0].original)
    }

    @Test
    fun placeholderAlreadyPresentInTranslationIsNotDuplicated() {
        val prepared = TextProtectionPolicy.prepare("visit https://a.com now")
        val restored = TextProtectionPolicy.restore("visit https://a.com now", prepared)
        assertTrue(restored.restoredAll)
        assertTrue(restored.missing.isEmpty())
        assertEquals("visit https://a.com now", restored.text)
    }

    @Test
    fun literalPlaceholderInSourceDoesNotCollide() {
        val text = "원문에 [[#1]] 라는 표시와 https://a.com 가 있습니다"
        val prepared = TextProtectionPolicy.prepare(text)
        assertEquals(1, prepared.tokens.size)
        assertEquals("##", prepared.marker)
        assertTrue(prepared.masked.contains("[[##1]]"))
        val restored = TextProtectionPolicy.restore(
            "Text has [[#1]] and [[##1]] here", prepared
        )
        assertEquals("Text has [[#1]] and https://a.com here", restored.text)
    }

    @Test
    fun glossaryTermsAreMaskedAndRestoredWithFixedTranslation() {
        val glossary = Glossary()
        glossary.put("原神", "원신")
        glossary.put("星穹鐵道", "붕괴: 스타레일")
        val prepared = TextProtectionPolicy.prepare("今日は原神と星穹鐵道をします", glossary)
        assertEquals(2, prepared.tokens.size)
        assertFalse(prepared.masked.contains("原神"))
        assertTrue(prepared.masked.contains("[[#1]]"))
        assertTrue(prepared.masked.contains("[[#2]]"))
        // 번역기가 placeholder 를 그대로 두면 고정 번역어로 원복됩니다.
        val restored = TextProtectionPolicy.restore("Today I play [[#1]] and [[#2]]", prepared)
        assertTrue(restored.restoredAll)
        assertEquals("Today I play 원신 and 붕괴: 스타레일", restored.text)
    }

    @Test
    fun glossaryLongestMatchWinsAndLatinWordBoundaryIsRespected() {
        val glossary = Glossary()
        glossary.put("Google", "구글")
        glossary.put("Google Play", "구글 플레이")
        val prepared = TextProtectionPolicy.prepare("Open Google Play and Google", glossary)
        assertEquals(2, prepared.tokens.size)
        assertEquals("Google Play", prepared.tokens[0].original)
        assertEquals("Google", prepared.tokens[1].original)
        assertEquals("구글 플레이", prepared.tokens[0].replacement)

        val ram = Glossary()
        ram.put("Ram", "램")
        // "Program" 안의 "ram" 은 단어가 아니므로 바꾸지 않습니다.
        val inside = TextProtectionPolicy.prepare("Program RAM", ram)
        assertEquals(1, inside.tokens.size)
        assertEquals("RAM", inside.tokens[0].original)
        assertEquals("Program [[#1]]", inside.masked)
    }

    @Test
    fun glossaryTermContainingDigitBeatsPlainNumberProtection() {
        // "제2의나라" 처럼 숫자가 든 고유명사도 용어집이 온전히 잡아야 합니다(일반 숫자 규칙보다 우선).
        val glossary = Glossary()
        glossary.put("제2의나라", "두 번째 나라")
        val prepared = TextProtectionPolicy.prepare("제2의나라를 시작합니다", glossary)
        assertEquals(1, prepared.tokens.size)
        assertEquals("제2의나라", prepared.tokens[0].original)
        assertEquals("두 번째 나라", prepared.tokens[0].replacement)
        assertEquals("[[#1]]를 시작합니다", prepared.masked)
        assertEquals(
            "Start 두 번째 나라",
            TextProtectionPolicy.restore("Start [[#1]]", prepared).text
        )
    }

    @Test
    fun glossaryTermInsideUrlIsNotReplacedSeparately() {
        val glossary = Glossary()
        glossary.put("example", "예시")
        val prepared = TextProtectionPolicy.prepare("https://example.com/adm", glossary)
        assertEquals("URL 이 먼저 보호되어 용어집이 가로채지 않습니다", 1, prepared.tokens.size)
        assertEquals(TextProtectionPolicy.TokenKind.PROTECTED, prepared.tokens[0].kind)
        assertEquals("https://example.com/adm", prepared.tokens[0].original)
    }

    @Test
    fun glossaryPlaceholderLostFallsBackSafely() {
        val glossary = Glossary()
        glossary.put("原神", "원신")
        val prepared = TextProtectionPolicy.prepare("原神をします", glossary)
        // 번역문에 원문 고유명사가 남아 있으면 고정 번역어로 치환
        val withOriginal = TextProtectionPolicy.restore("Let's play 原神", prepared)
        assertTrue(withOriginal.restoredAll)
        assertEquals("Let's play 원신", withOriginal.text)
        assertEquals(
            TextProtectionPolicy.TokenKind.GLOSSARY,
            prepared.tokens[0].kind
        )
        // 번역문에 고정 번역어가 이미 있으면 인정
        val withTarget = TextProtectionPolicy.restore("Let's play 원신", prepared)
        assertTrue(withTarget.restoredAll)
        assertEquals("Let's play 원신", withTarget.text)
        // 둘 다 없으면 끝에 고정 번역어를 덧붙임
        val missing = TextProtectionPolicy.restore("Let's play a game", prepared)
        assertFalse(missing.restoredAll)
        assertEquals("Let's play a game 원신", missing.text)
    }

    @Test
    fun hasTranslatableContentSkipsFullyProtectedText() {
        val urlOnly = TextProtectionPolicy.prepare("https://example.com")
        assertFalse(TextProtectionPolicy.hasTranslatableContent(urlOnly))
        assertEquals(
            "https://example.com",
            TextProtectionPolicy.restore(urlOnly.masked, urlOnly).text
        )
        val sentence = TextProtectionPolicy.prepare("visit https://example.com now")
        assertTrue(TextProtectionPolicy.hasTranslatableContent(sentence))
        val glossary = Glossary()
        glossary.put("原神", "원신")
        val onlyTerm = TextProtectionPolicy.prepare("原神", glossary)
        assertFalse(TextProtectionPolicy.hasTranslatableContent(onlyTerm))
        // 용어집만 있는 원문은 번역 요청 없이도 고정 번역어로 원복됩니다.
        assertEquals("원신", TextProtectionPolicy.restore(onlyTerm.masked, onlyTerm).text)
    }

    @Test
    fun containsTranslatableLettersIgnoresPlaceholders() {
        assertFalse(TextProtectionPolicy.containsTranslatableLetters("[[#1]]"))
        assertFalse(TextProtectionPolicy.containsTranslatableLetters("[[#1]] [[#2]]."))
        assertTrue(TextProtectionPolicy.containsTranslatableLetters("[[#1]]을 클릭"))
        assertTrue(TextProtectionPolicy.containsTranslatableLetters("[[##1]] text", "##"))
        assertFalse(TextProtectionPolicy.containsTranslatableLetters("[[##1]]", "##"))
        // hasTranslatableContent 와 일치
        val url = TextProtectionPolicy.prepare("https://example.com")
        assertFalse(TextProtectionPolicy.containsTranslatableLetters(url.masked, url.marker))
    }

    @Test
    fun glossaryDisabledSkipsTermsInPrepare() {
        // prepare 에 null 을 넘기면 용어집이 적용되지 않습니다(GlossaryHolder.enabled=false 와 같은 경로).
        val glossary = Glossary()
        glossary.put("原神", "원신")
        val prepared = TextProtectionPolicy.prepare("原神をします", null)
        assertTrue(prepared.tokens.isEmpty())
        assertEquals("原神をします", prepared.masked)
        // 빈 용어집도 마찬가지입니다.
        assertTrue(TextProtectionPolicy.prepare("원문", Glossary()).tokens.isEmpty())
    }

    // ------------------------------------------------------------ 배선·UI 소스 검사

    @Test
    fun captureServiceWiresFastFrameMotionGateBeforeBitmap() {
        val src = mainFile("java/com/dsa/test02/CaptureService.kt") ?: return
        for (token in listOf(
            "FrameMotionTracker()",
            "FrameMotionPolicy.signatureFromPlane(",
            "private fun frameMotionSignature(",
            "videoFrameMotion.evaluate(motionSignature, regionWidth, regionHeight)",
            "!FrameMotionTracker.needsOcr(motion)",
            "videoFrameMotion.reset()",
            "GlossaryStore.sync(",
            "OcrSetting.loadOptions("
        )) {
            assertTrue("CaptureService.kt 에 '$token' 배선이 필요합니다", src.contains(token))
        }
        // 정지 화면 건너뛰기는 비트맵 생성(imageToBitmap)보다 앞에 있어야 합니다.
        val handleStart = src.indexOf("private fun handleVideoFrame(")
        val handleEnd = src.indexOf("private fun requestVideoRender(", handleStart)
        assertTrue(handleStart > 0 && handleEnd > handleStart)
        val handle = src.substring(handleStart, handleEnd)
        assertTrue(
            "3×6 모션 게이트가 비트맵 생성보다 앞입니다",
            handle.indexOf("FrameMotionTracker.needsOcr") in 1 until handle.indexOf("imageToBitmap(")
        )
        // 수동 번역 경로는 항상 실행됩니다(모션 게이트가 끼어들지 않음).
        val captureStart = src.indexOf("private fun capture(")
        val captureEnd = src.indexOf("private fun armCaptureWatchdog(", captureStart)
        assertTrue(captureStart > 0 && captureEnd > captureStart)
        val captureBody = src.substring(captureStart, captureEnd)
        assertFalse(captureBody.contains("videoFrameMotion"))
        val fullStart = src.indexOf("private fun triggerFullTranslate()")
        val fullEnd = src.indexOf("private fun sampleLiveFrame(", fullStart)
        assertTrue(src.substring(fullStart, fullEnd).contains("capture(null, force = true)"))
    }

    @Test
    fun translatorAndClientWireProtectionAndGlossary() {
        val translator = mainFile("java/com/dsa/test02/Translator.kt") ?: return
        assertTrue(translator.contains("var ocrOptions"))
        assertTrue(translator.contains("OcrParagraphMerger.merge(input, ocrOptions)"))
        assertTrue(translator.contains("TextProtectionPolicy.prepare(text, glossary)"))
        assertTrue(translator.contains("TextProtectionPolicy.restore(builder.toString(), prepared).text"))
        assertTrue(translator.contains("mergeOpenPlaceholderChunks("))
        assertTrue(translator.contains("TranslationClient.requestMasked("))
        val client = mainFile("java/com/dsa/test02/TranslationClient.kt") ?: return
        for (token in listOf(
            "TextProtectionPolicy.prepare(text, glossary, protectBareNumbers)",
            "TextProtectionPolicy.restore(translated, prepared).text",
            "TextProtectionPolicy.hasTranslatableContent(prepared)",
            "prepareForTranslation(",
            "restoreForTranslation(",
            "fun requestMasked(",
            "GlossaryHolder.signature()",
            "GlossaryHolder.enabled",
            "PendingOriginal",
            "byMasked"
        )) {
            assertTrue("TranslationClient.kt 에 '$token' 배선이 필요합니다", client.contains(token))
        }
    }

    @Test
    fun mainActivityWiresGlossaryAndOcrSettings() {
        val src = mainFile("java/com/dsa/test02/MainActivity.kt") ?: return
        for (token in listOf(
            "OcrSetting.TITLE",
            "OcrSetting.FURIGANA_LABEL",
            "OcrSetting.VERTICAL_LABEL",
            "OcrSetting.KEY_FURIGANA_FILTER",
            "OcrSetting.KEY_VERTICAL_MERGE",
            "OcrSetting.loadOptions(",
            "SettingsPalette.OCR",
            "GlossarySetting.TITLE",
            "GlossarySetting.ENABLE_LABEL",
            "GlossarySetting.ADD_LABEL",
            "GlossarySetting.DELETE_LABEL",
            "GlossarySetting.BULK_LABEL",
            "SettingsPalette.GLOSSARY",
            "GlossaryStore.load(prefs)",
            "GlossaryStore.save(prefs,",
            "GlossaryHolder.update(",
            "Glossary.fromText(",
            "glossary.exportText()",
            "contentDescription = label"
        )) {
            assertTrue("MainActivity.kt 에 '$token' 배선이 필요합니다", src.contains(token))
        }
        val settings = mainFile("java/com/dsa/test02/SettingsUi.kt") ?: return
        for (token in listOf(
            "object OcrSetting",
            "object GlossarySetting",
            "ocr_furigana_filter_v137",
            "ocr_vertical_merge_v137",
            "fun loadOptions(prefs: SharedPreferences)",
            "원문=번역",
            "고정 번역어"
        )) {
            assertTrue("SettingsUi.kt 에 '$token' 문구가 필요합니다", settings.contains(token))
        }
        val glossary = mainFile("java/com/dsa/test02/Glossary.kt") ?: return
        assertTrue(glossary.contains("object GlossaryStore"))
        assertTrue(glossary.contains("glossary_json_v137"))
        assertTrue(glossary.contains("object GlossaryHolder"))
        assertTrue(glossary.contains("fun signature()"))
    }

    @Test
    fun settingsPaletteAddsNewCardAccentsAndKeepsExisting() {
        assertTrue(SettingsPalette.all.contains(SettingsPalette.GLOSSARY))
        assertTrue(SettingsPalette.all.contains(SettingsPalette.OCR))
        assertTrue(SettingsPalette.GLOSSARY.first != SettingsPalette.GLOSSARY.second)
        assertTrue(SettingsPalette.OCR.first != SettingsPalette.OCR.second)
        assertTrue(SettingsPalette.all.contains(SettingsPalette.APPEARANCE))
        assertTrue(SettingsPalette.all.contains(SettingsPalette.VIDEO))
        assertEquals("g1:" + 1 + ":" + singleEntryGlossary().encode().hashCode().toString(16), singleEntrySignature())
    }

    private fun singleEntryGlossary(): Glossary {
        val g = Glossary()
        g.put("原神", "원신")
        return g
    }

    private fun singleEntrySignature(): String {
        GlossaryHolder.reset()
        GlossaryHolder.update(singleEntryGlossary(), enabled = true)
        val sig = GlossaryHolder.signature()
        GlossaryHolder.reset()
        return sig
    }

    @Test
    fun ocrSettingSummaryAndOptions() {
        assertTrue(OcrSetting.summary(OcrSetting.loadOptions(true, true)).contains("켬"))
        val off = OcrSetting.loadOptions(false, false)
        assertFalse(off.filterFurigana)
        assertFalse(off.mergeVertical)
        assertTrue(OcrSetting.summary(off).contains("끔"))
        assertEquals("등록된 용어 0개", GlossarySetting.summary(0, true))
        assertTrue(GlossarySetting.summary(3, true).contains("3개"))
        assertTrue(GlossarySetting.summary(3, false).contains("꺼짐"))
        assertTrue(GlossarySetting.savedMessage("原神", "원신").contains("原神 → 원신"))
        assertTrue(GlossarySetting.appliedMessage(4).contains("4개"))
    }

    // ------------------------------------------------------------ 도우미

    private fun mainFile(relative: String): String? {
        val dir = moduleDir() ?: return null
        val file = File(dir, "src/main/$relative")
        assumeTrue("$relative 파일을 찾지 못해 건너뜁니다", file.exists())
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
