package com.dsa.test02

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * v1.39: 동영상 유령 자막(배경 CJK 오인식)·기형 기호·워터마크 차단 테스트.
 *
 * 자막이 전혀 없는 야외 길거리 영상에서 중국어/일본어 인식기가 배경을
 * `128 初期の場合。小西ペアタイプ 0}` 같은 줄로 오인식해
 * `128 초창기의 경우. 샤오 시 페어 타입 0}` 번역 상자가 뜨던 문제(2026-12-21 스크린샷)를 검증합니다.
 *
 * - [AutoOcrPolicy.isLikelyCjkNoise] / [AutoOcrPolicy.isIsolatedCjkFragment]
 * - [AutoOcrPolicy.hasUnbalancedAsciiBrackets] / [AutoOcrPolicy.hasUnbalancedCjkBrackets]
 * - [AutoOcrPolicy.isVideoWatermark] 와 `selectDetailed(..., frameWidth, frameHeight)` 워터마크 제외
 * - 정상 일본어·중국어·영어·한국어 자막(1~2줄, 이중 자막, 숫자·따옴표 포함) 보존
 * - 노이즈만 남은 프레임 → 빈 지문 → [VideoSubtitleTracker] 상자 제거, Sticky 폴백
 * - `Translator`·`CaptureService` 배선(워터마크 프레임 크기 전달·빈 프레임 강제 OCR·오버레이 숨김) 소스 검사
 * - 버전 139 일치
 */
class V139LogicTest {

    // ------------------------------------------------------------ 버전

    @Test
    fun versionIs139() {
        // v1.40에서 버전이 올라 "139 이상 + build.gradle 일치"로 완화합니다(V125~V138과 같은 방식).
        assertTrue(AppBrand.VERSION_CODE >= 139)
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
        assertTrue((code?.toIntOrNull() ?: 0) >= 139)
        assertEquals(AppBrand.VERSION_CODE.toString(), code)
        assertEquals(AppBrand.VERSION_NAME, name)
    }

    @Test
    fun versionNamingStaysConsistent() {
        assertEquals("1." + (AppBrand.VERSION_CODE - 100), AppBrand.VERSION_NAME)
        assertEquals(AppBrand.NAME, AppBrand.NOTIFICATION_TITLE)
        assertEquals(AppBrand.NAME, AppBrand.HEADER_TITLE)
    }

    // ------------------------------------------------------------ 유령 자막(스크린샷) 필터

    @Test
    fun ghostSubtitleLinesAreFilteredAsCjkNoise() {
        val japaneseGhost = "128 初期の場合。小西ペアタイプ 0}"
        val chineseGhost = "128 初期的情况。小西佩尔类型 0}"
        val koreanTranslation = "128 초창기의 경우. 샤오 시 페어 타입 0}"
        for (line in listOf(japaneseGhost, chineseGhost, koreanTranslation)) {
            assertTrue("스크린샷 유령 자막은 노이즈여야 합니다: $line", AutoOcrPolicy.isLikelyOcrNoise(line))
            assertTrue("스크린샷 유령 자막은 isLikelyCjkNoise: $line", AutoOcrPolicy.isLikelyCjkNoise(line))
            assertFalse("스크린샷 유령 자막은 번역 대상에서 빠져야 합니다: $line", AutoOcrPolicy.isMeaningful(line))
        }
        // 인식기 점수 자체는 양수라서(일본어/중국어 인식기) isMeaningful 필터가 꼭 필요합니다.
        assertTrue(AutoOcrPolicy.score(japaneseGhost, LanguageCatalog.OcrKind.JAPANESE) > 0.0)
        assertTrue(AutoOcrPolicy.score(chineseGhost, LanguageCatalog.OcrKind.CHINESE) > 0.0)
    }

    @Test
    fun malformedCodeSymbolsInCjkAreNoise() {
        val lines = listOf(
            "128 初期の場合。小西ペアタイプ 0}",
            "{こんにちは世界",
            "こんにちは世界}",
            "你好|世界",
            "你好\\世界",
            "東京へ行きます^",
            "128 초창기의 경우 0}"
        )
        for (line in lines) {
            assertTrue("기형 기호 줄은 노이즈여야 합니다: $line", AutoOcrPolicy.isLikelyOcrNoise(line))
            assertFalse("기형 기호 줄은 번역 대상이 아닙니다: $line", AutoOcrPolicy.isMeaningful(line))
        }
    }

    @Test
    fun unbalancedBracketsAreNoise() {
        // ASCII 괄호 짝 불일치
        assertTrue(AutoOcrPolicy.hasUnbalancedAsciiBrackets("128 初期 (0"))
        assertTrue(AutoOcrPolicy.hasUnbalancedAsciiBrackets("你好世界]"))
        assertTrue(AutoOcrPolicy.hasUnbalancedAsciiBrackets("(こんにちは"))
        assertFalse(AutoOcrPolicy.hasUnbalancedAsciiBrackets("(笑) こんにちは"))
        assertFalse(AutoOcrPolicy.hasUnbalancedAsciiBrackets("【速報】[1]"))

        assertTrue(AutoOcrPolicy.isLikelyOcrNoise("128 初期 (0"))
        assertTrue(AutoOcrPolicy.isLikelyOcrNoise("你好世界]"))
        assertTrue(AutoOcrPolicy.isLikelyOcrNoise("128 初期 「0"))
        assertTrue(AutoOcrPolicy.isLikelyOcrNoise("128 初期 （0"))

        // JSON/코드처럼 짝이 맞는 괄호는 ASCII 쪽은 통과(내용이 CJK라도 균형이 맞으면 노이즈 규칙 아님).
        assertFalse(AutoOcrPolicy.isLikelyOcrNoise("函数 f(x) を呼ぶ"))
        assertFalse(AutoOcrPolicy.isLikelyOcrNoise("(笑) こんにちは"))
    }

    @Test
    fun splitJapaneseQuoteAcrossTwoLinesIsPreserved() {
        // 일본어 2줄 자막에서 한 줄은 여는 「, 다른 줄은 닫는 」만 있을 수 있습니다.
        val first = "「そんなの嫌だよ"
        val second = "　僕は行くから」"
        assertFalse(AutoOcrPolicy.isLikelyOcrNoise(first))
        assertFalse(AutoOcrPolicy.isLikelyOcrNoise(second))
        assertTrue(AutoOcrPolicy.isMeaningful(first))
        assertTrue(AutoOcrPolicy.isMeaningful(second))
        // 짝이 맞는 한 줄 따옴표·괄호도 그대로.
        for (line in listOf("「ちょっと待って」", "（大笑い）", "『大事なこと』", "【速報】明日は晴れ")) {
            assertFalse("정상 따옴표 줄을 노이즈로 보면 안 됩니다: $line", AutoOcrPolicy.isLikelyOcrNoise(line))
            assertTrue("정상 따옴표 줄은 번역 대상: $line", AutoOcrPolicy.isMeaningful(line))
        }
    }

    // ------------------------------------------------------------ 숫자 + 고립 CJK 파편

    @Test
    fun isolatedCjkFragmentsWithDigitsAreNoise() {
        val lines = listOf(
            "128 初期 0",
            "12 ああ 34",
            "128初 0",
            "128初期0",
            "01 口田 128",
            "999 カナ 0"
        )
        for (line in lines) {
            assertTrue("숫자+고립 CJK 파편: $line", AutoOcrPolicy.isIsolatedCjkFragment(line))
            assertTrue("숫자+고립 CJK 파편은 노이즈: $line", AutoOcrPolicy.isLikelyOcrNoise(line))
        }
        assertFalse("고립 CJK 파편은 번역 대상 제외: 128 初 0", AutoOcrPolicy.isMeaningful("128 初 0"))
        assertFalse("고립 CJK 파편은 번역 대상 제외: 128 初期 0", AutoOcrPolicy.isMeaningful("128 初期 0"))
    }

    @Test
    fun normalNumbersAndDatesInCjkArePreserved() {
        val preserved = listOf(
            "2026年12月21日",
            "12月20日 12:00",
            "1月2日",
            "第12話",
            "1 月 2 日",
            "3年前に戻りたい",
            "50%オフ",
            "128秒経過",
            "100 均一",
            "10~20分かかる",
            "2人で行こう",
            "第3回大会"
        )
        for (line in preserved) {
            assertFalse("정상 숫자 포함 CJK 줄을 노이즈로 보면 안 됩니다: $line", AutoOcrPolicy.isLikelyOcrNoise(line))
            assertTrue("정상 숫자 포함 CJK 줄은 번역 대상이어야 합니다: $line", AutoOcrPolicy.isMeaningful(line))
        }
    }

    // ------------------------------------------------------------ 정상 자막 보존

    @Test
    fun normalSubtitlesAreNeverFiltered() {
        val lines = listOf(
            "画って何するか聞いてますか？",
            "好像是内射相关的？",
            "こんにちは世界",
            "你好世界",
            "你好",
            "東京へ行きます",
            "ありがとうございます",
            "今天天气真好",
            "안녕하세요 여러분",
            "中文 English 혼합 문장",
            "Привет"
        )
        for (line in lines) {
            assertFalse("정상 자막을 노이즈로 보면 안 됩니다: $line", AutoOcrPolicy.isLikelyOcrNoise(line))
            assertTrue("정상 자막은 번역 대상이어야 합니다: $line", AutoOcrPolicy.isMeaningful(line))
        }
    }

    @Test
    fun dualSubtitlesAndTwoLineJapaneseSurviveSelection() {
        val japanese = candidate(
            0, "画って何するか聞いてますか？", LanguageCatalog.OcrKind.JAPANESE,
            left = 540, top = 690, right = 1520, bottom = 735
        )
        val chinese = candidate(
            1, "好像是内射相关的？", LanguageCatalog.OcrKind.CHINESE,
            left = 760, top = 745, right = 1260, bottom = 790
        )
        val english = candidate(
            2, "What are you doing?", LanguageCatalog.OcrKind.LATIN,
            left = 620, top = 800, right = 1300, bottom = 845
        )
        val picked = AutoOcrPolicy.select(listOf(japanese, chinese, english), LanguageCatalog.KO, 2048, 945)
        assertEquals(3, picked.size)
        assertEquals(
            setOf("画って何するか聞いてますか？", "好像是内射相关的？", "What are you doing?"),
            picked.map { it.text }.toSet()
        )
    }

    @Test
    fun ghostAndNoiseCandidatesAreDroppedFromSelection() {
        val ghost = candidate(
            0, "128 初期の場合。小西ペアタイプ 0}", LanguageCatalog.OcrKind.JAPANESE,
            left = 700, top = 790, right = 1280, bottom = 835
        )
        val noise = candidate(
            1, "o EM|CH,", LanguageCatalog.OcrKind.LATIN,
            left = 560, top = 740, right = 780, bottom = 790
        )
        val detailed = AutoOcrPolicy.selectDetailed(listOf(ghost, noise), LanguageCatalog.KO, 2048, 945)
        assertTrue(detailed.lines.isEmpty())
        assertTrue(detailed.kindsPresent.isEmpty())
        assertEquals(null, detailed.winnerKind)
    }

    @Test
    fun stickyRejectsGhostCjkPrimaryAndFallsBack() {
        val sticky = StickyOcrPolicy()
        sticky.onSelected(LanguageCatalog.OcrKind.JAPANESE, setOf(LanguageCatalog.OcrKind.JAPANESE))
        assertFalse(sticky.acceptsPrimary(LanguageCatalog.OcrKind.JAPANESE, listOf("128 初期の場合。小西ペアタイプ 0}")))
        assertFalse(sticky.acceptsPrimary(LanguageCatalog.OcrKind.JAPANESE, listOf("128 初期 0")))
        assertTrue(sticky.acceptsPrimary(LanguageCatalog.OcrKind.JAPANESE, listOf("画って何するか聞いてますか？")))

        sticky.onSelected(LanguageCatalog.OcrKind.CHINESE, setOf(LanguageCatalog.OcrKind.CHINESE))
        assertFalse(sticky.acceptsPrimary(LanguageCatalog.OcrKind.CHINESE, listOf("128 初期的情况。小西佩尔类型 0}")))
        assertTrue(sticky.acceptsPrimary(LanguageCatalog.OcrKind.CHINESE, listOf("好像是内射相关的？")))
    }

    @Test
    fun noiseOnlyFrameClearsOverlayThroughEmptySignature() {
        val ghostLines = listOf(
            "128 初期の場合。小西ペアタイプ 0}",
            "128 初期 0",
            "12 ああ 34"
        ).filter { AutoOcrPolicy.isMeaningful(it) }
        assertTrue(ghostLines.isEmpty())
        val signature = VideoAutoPolicy.signature(ghostLines.map { VideoAutoPolicy.TextLine(it, 700, 790) })
        assertEquals("", signature)

        val tracker = VideoSubtitleTracker(emptyFramesToClear = 2)
        assertEquals(VideoSubtitleTracker.Decision.TRANSLATE, tracker.onOcr("hello"))
        assertEquals(VideoSubtitleTracker.Decision.IGNORE_EMPTY, tracker.onOcr(signature))
        assertEquals(VideoSubtitleTracker.Decision.CLEAR, tracker.onOcr(signature))
        assertEquals("", tracker.lastSignature)
    }

    // ------------------------------------------------------------ 워터마크 필터

    @Test
    fun cornerSmallWatermarksAreDetected() {
        val frameW = 2048
        val frameH = 945
        // 2026-12-21 스크린샷 상단 왼쪽 Jable.tv / 오른쪽 IPPA 010054
        val jable = candidate(
            0, "Jable.tv", LanguageCatalog.OcrKind.LATIN,
            left = 260, top = 25, right = 330, bottom = 40
        )
        val ippa = candidate(
            1, "IPPA 010054", LanguageCatalog.OcrKind.LATIN,
            left = 1770, top = 40, right = 1860, bottom = 55
        )
        assertTrue(AutoOcrPolicy.isVideoWatermark(jable, frameW, frameH))
        assertTrue(AutoOcrPolicy.isVideoWatermark(ippa, frameW, frameH))
    }

    @Test
    fun centeredSubtitlesAndLargeLogosAreNotWatermarks() {
        val frameW = 2048
        val frameH = 945
        val subtitle = candidate(
            0, "好像是内射相关的？", LanguageCatalog.OcrKind.CHINESE,
            left = 740, top = 790, right = 1280, bottom = 836
        )
        val shortCenter = candidate(
            1, "えっ？", LanguageCatalog.OcrKind.JAPANESE,
            left = 950, top = 800, right = 1090, bottom = 842
        )
        val largeLogo = candidate(
            2, "BIG CORNER LOGO", LanguageCatalog.OcrKind.LATIN,
            left = 50, top = 30, right = 250, bottom = 120
        )
        val mergedTop = candidate(
            3, "Jable.tv IPPA 010054", LanguageCatalog.OcrKind.LATIN,
            left = 200, top = 20, right = 1600, bottom = 40
        )
        assertFalse(AutoOcrPolicy.isVideoWatermark(subtitle, frameW, frameH))
        assertFalse(AutoOcrPolicy.isVideoWatermark(shortCenter, frameW, frameH))
        assertFalse(AutoOcrPolicy.isVideoWatermark(largeLogo, frameW, frameH))
        assertFalse(AutoOcrPolicy.isVideoWatermark(mergedTop, frameW, frameH))
        // 프레임 크기를 모르면 워터마크 판정을 하지 않습니다.
        assertFalse(AutoOcrPolicy.isVideoWatermark(subtitle, 0, 0))
    }

    @Test
    fun watermarkIsExcludedOnlyWhenFrameSizeIsProvided() {
        // IPPA 010054 는 라틴 노이즈 필터(v1.38)는 통과하지만 모서리 워터마크 규칙에 걸립니다.
        val watermark = candidate(
            0, "IPPA 010054", LanguageCatalog.OcrKind.LATIN,
            left = 1770, top = 40, right = 1860, bottom = 55
        )
        assertFalse(AutoOcrPolicy.isLikelyOcrNoise(watermark.text))
        assertTrue(AutoOcrPolicy.isMeaningful(watermark.text))
        val subtitle = candidate(
            1, "こんにちは世界", LanguageCatalog.OcrKind.JAPANESE,
            left = 740, top = 790, right = 1280, bottom = 836
        )
        val videoPicked = AutoOcrPolicy.selectDetailed(listOf(watermark, subtitle), LanguageCatalog.KO, 2048, 945)
        assertEquals(listOf("こんにちは世界"), videoPicked.lines.map { it.text })
        assertFalse(videoPicked.kindsPresent.contains(LanguageCatalog.OcrKind.LATIN))

        // 수동(전체 화면 자동 감지) 선택은 프레임 크기 없이 호출되므로 워터마크 규칙을 적용하지 않습니다.
        val manualPicked = AutoOcrPolicy.selectDetailed(listOf(watermark, subtitle), LanguageCatalog.KO)
        assertTrue(manualPicked.lines.any { it.text == "IPPA 010054" })
    }

    @Test
    fun selfOverlayKoreanLineIsDroppedAsTargetLanguage() {
        // 우리 오버레이(한국어)가 다시 잡혀도 타겟 언어 필터로 번역/렌더링되지 않습니다.
        val overlay = candidate(
            0, "128 초창기의 경우. 샤오 시 페어 타입 0}", LanguageCatalog.OcrKind.KOREAN,
            left = 740, top = 790, right = 1280, bottom = 836
        )
        val picked = AutoOcrPolicy.select(listOf(overlay), LanguageCatalog.KO, 2048, 945)
        assertTrue(picked.isEmpty())
        // 애초에 유령 자막 문자열 자체도 isMeaningful 에서 걸러집니다.
        assertFalse(AutoOcrPolicy.isMeaningful(overlay.text))
    }

    // ------------------------------------------------------------ 배선 소스 검사

    @Test
    fun autoOcrPolicyWiresV139Filter() {
        val source = mainFile("java/com/dsa/test02/AutoOcrPolicy.kt") ?: return
        for (token in listOf(
            "fun isLikelyCjkNoise(",
            "fun isIsolatedCjkFragment(",
            "fun isVideoWatermark(",
            "fun hasUnbalancedAsciiBrackets(",
            "fun hasUnbalancedCjkBrackets(",
            "BROKEN_CJK_SYMBOLS",
            "ISOLATED_CJK_MAX_LETTERS = 3",
            "ISOLATED_CJK_MIN_DIGIT_TOKENS = 2",
            "WATERMARK_MAX_HEIGHT_RATIO = 0.06f",
            "WATERMARK_EDGE_X_RATIO = 0.22f",
            "WATERMARK_EDGE_Y_RATIO = 0.15f",
            "WATERMARK_MAX_WIDTH_RATIO = 0.35f",
            "if (c.kana > 0 || c.han > 0 || c.hangul > 0) return isLikelyCjkNoise(trimmed)",
            "if (isWatermark(c)) continue",
            "frameWidth: Int = 0,",
            "frameHeight: Int = 0"
        )) {
            assertTrue("AutoOcrPolicy.kt 에 '$token' 배선이 필요합니다", source.contains(token))
        }
    }

    @Test
    fun translatorPassesVideoFrameSizeForWatermarkFilter() {
        val translator = mainFile("java/com/dsa/test02/Translator.kt") ?: return
        for (token in listOf(
            "frameWidth: Int = 0",
            "frameHeight: Int = 0",
            "AutoOcrPolicy.selectDetailed(candidates, targetLang, frameWidth, frameHeight)",
            "selectKindLines(flat, targetLang, wmFullWidth, wmFullHeight, wmOffsetX, wmOffsetY)",
            "wmFullWidth, wmFullHeight, wmOffsetX, wmOffsetY",
            "primaryFlat + otherFlat, targetLang, wmFullWidth, wmFullHeight, wmOffsetX, wmOffsetY"
        )) {
            assertTrue("Translator.kt 에 '$token' 배선이 필요합니다", translator.contains(token))
        }
    }

    @Test
    fun captureServiceForcesEmptyClearOcrAndHidesOverlays() {
        val capture = mainFile("java/com/dsa/test02/CaptureService.kt") ?: return
        val ignoreStart = capture.indexOf("VideoSubtitleTracker.Decision.IGNORE_EMPTY")
        val ignoreEnd = capture.indexOf("VideoSubtitleTracker.Decision.UNCHANGED", ignoreStart)
        assertTrue(ignoreStart > 0 && ignoreEnd > ignoreStart)
        val ignoreBlock = capture.substring(ignoreStart, ignoreEnd)
        assertTrue("빈 결과 다음 회차에 셀 변화 감지를 강제해야 합니다", ignoreBlock.contains("videoDelta.forceNextOcr()"))
        assertTrue("빈 결과 다음 회차에 3×6 모션 게이트도 강제해야 합니다", ignoreBlock.contains("videoFrameMotion.forceNextOcr()"))

        val hideStart = capture.indexOf("private fun hideOverlaysForVideoFrame(")
        val hideEnd = capture.indexOf("private fun setBlockOverlaysVisible", hideStart)
        assertTrue(hideStart > 0 && hideEnd > hideStart)
        val hideBlock = capture.substring(hideStart, hideEnd)
        assertTrue("캡처 전에 번역 상자 창을 숨겨야 합니다", hideBlock.contains("setBlockOverlaysVisible(false)"))
        assertTrue("캡처 전에 플로팅 버튼을 숨겨야 합니다", hideBlock.contains("floatButton?.visibility = View.INVISIBLE"))
        assertTrue(capture.contains("hiddenAtNanos = hiddenAtNanos"))
        assertTrue(capture.contains("AutoOcrPolicy.isLikelyOcrNoise(block.original)"))
    }

    // ------------------------------------------------------------ 도우미

    private fun candidate(
        id: Int,
        text: String,
        kind: LanguageCatalog.OcrKind,
        left: Int = 100,
        top: Int = 100,
        right: Int = 500,
        bottom: Int = 160
    ) = AutoOcrPolicy.Candidate(id, text, left, top, right, bottom, kind)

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
