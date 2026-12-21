package com.dsa.test02

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * v1.38: 동영상 자막 OCR 라틴 노이즈 필터 테스트.
 *
 * 실제 스크린샷에서 번역 상자로 덮여 원문 자막을 가리던 깨진 라틴 OCR 줄
 * (`o EM|CH,`, `TIN2-OE-OE5` / `TIN2-0E-OE5`)을 걸러 내면서 정상 영어 문장·약어·날짜·모델명·
 * 일본어/중국어/한국어 문장은 절대 막지 않는지 검증합니다.
 *
 * - [AutoOcrPolicy.isBrokenToken] / [AutoOcrPolicy.isSerialToken] / [AutoOcrPolicy.isWordLikeToken]
 * - [AutoOcrPolicy.isLikelyOcrNoise] · [AutoOcrPolicy.isMeaningful] 보강
 * - [AutoOcrPolicy.isLatinFragment] / [AutoOcrPolicy.adjacent] / `selectDetailed` 이중 자막 방어
 * - [StickyOcrPolicy]: 노이즈만 돌아온 sticky 결과는 받아들이지 않고 다른 인식기 폴백
 * - `Translator.toLines` 사전 필터, `translateBlocks` 빈 번역문 제외, `CaptureService.planBlockItems` 제외(소스 검사)
 * - 버전 138 일치
 */
class V138LogicTest {

    // ------------------------------------------------------------ 버전

    @Test
    fun versionIs138() {
        // v1.39에서 버전이 올라 "138 이상 + build.gradle 일치"로 완화합니다(V125~V137과 같은 방식).
        assertTrue(AppBrand.VERSION_CODE >= 138)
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
        assertTrue((code?.toIntOrNull() ?: 0) >= 138)
        assertEquals(AppBrand.VERSION_CODE.toString(), code)
        assertEquals(AppBrand.VERSION_NAME, name)
    }

    @Test
    fun versionNamingStaysConsistent() {
        assertEquals("1." + (AppBrand.VERSION_CODE - 100), AppBrand.VERSION_NAME)
        assertEquals(AppBrand.NAME, AppBrand.NOTIFICATION_TITLE)
        assertEquals(AppBrand.NAME, AppBrand.HEADER_TITLE)
    }

    // ------------------------------------------------------------ 실제 스크린샷 노이즈

    @Test
    fun screenshotNoiseLinesAreFiltered() {
        // 2026-12-21 스크린샷: 일본어 자막 왼쪽·위에 덮인 라틴 OCR 깨짐 문자열
        val brokenPipe = "o EM|CH,"
        val serialLetterO = "TIN2-OE-OE5"
        val serialZero = "TIN2-0E-OE5"
        assertTrue(AutoOcrPolicy.isLikelyOcrNoise(brokenPipe))
        assertTrue(AutoOcrPolicy.isLikelyOcrNoise(serialLetterO))
        assertTrue(AutoOcrPolicy.isLikelyOcrNoise(serialZero))
        assertFalse(AutoOcrPolicy.isMeaningful(brokenPipe))
        assertFalse(AutoOcrPolicy.isMeaningful(serialLetterO))
        assertFalse(AutoOcrPolicy.isMeaningful(serialZero))
    }

    @Test
    fun screenshotNoiseIsDroppedFromSelection() {
        val japanese = candidate(
            0, "画って何するか聞いてますか？", LanguageCatalog.OcrKind.JAPANESE,
            left = 540, top = 690, right = 1520, bottom = 755
        )
        val chinese = candidate(
            1, "好像是内射相关的？", LanguageCatalog.OcrKind.CHINESE,
            left = 760, top = 770, right = 1260, bottom = 820
        )
        val noise1 = candidate(
            2, "o EM|CH,", LanguageCatalog.OcrKind.LATIN,
            left = 535, top = 695, right = 765, bottom = 755
        )
        val noise2 = candidate(
            3, "TIN2-OE-OE5", LanguageCatalog.OcrKind.LATIN,
            left = 625, top = 640, right = 920, bottom = 685
        )
        val picked = AutoOcrPolicy.select(listOf(noise1, noise2, japanese, chinese), LanguageCatalog.KO)
        assertEquals(2, picked.size)
        assertEquals(setOf("画って何するか聞いてますか？", "好像是内射相关的？"), picked.map { it.text }.toSet())
        assertTrue(picked.none { it.kind == LanguageCatalog.OcrKind.LATIN })

        val detailed = AutoOcrPolicy.selectDetailed(listOf(noise1, noise2, japanese, chinese), LanguageCatalog.KO)
        assertFalse(detailed.kindsPresent.contains(LanguageCatalog.OcrKind.LATIN))
        assertEquals(
            setOf(LanguageCatalog.OcrKind.JAPANESE, LanguageCatalog.OcrKind.CHINESE),
            detailed.kindsPresent
        )
    }

    @Test
    fun noiseOnlyFrameHasEmptySignatureAndClearsOverlay() {
        // recognizeVideoLines가 노이즈를 걸러 빈 목록을 돌려주면 지문이 비어 상자를 지웁니다.
        val noiseOnly = listOf("o EM|CH,", "TIN2-OE-OE5", "TIN2-0E-OE5")
            .filter { AutoOcrPolicy.isMeaningful(it) }
        val signature = VideoAutoPolicy.signature(noiseOnly.map { VideoAutoPolicy.TextLine(it, 0, 0) })
        assertEquals("", signature)

        val tracker = VideoSubtitleTracker(emptyFramesToClear = 2)
        assertEquals(VideoSubtitleTracker.Decision.TRANSLATE, tracker.onOcr("hello"))
        assertEquals(VideoSubtitleTracker.Decision.IGNORE_EMPTY, tracker.onOcr(signature))
        assertEquals(VideoSubtitleTracker.Decision.CLEAR, tracker.onOcr(signature))
    }

    // ------------------------------------------------------------ 깨진 기호 토큰

    @Test
    fun brokenInlineSymbolTokensAreDetected() {
        assertTrue(AutoOcrPolicy.isBrokenToken("EM|CH"))
        assertTrue(AutoOcrPolicy.isBrokenToken("A¦B"))
        assertTrue(AutoOcrPolicy.isBrokenToken("A\\B"))
        assertTrue(AutoOcrPolicy.isBrokenToken("A~B"))
        assertTrue(AutoOcrPolicy.isBrokenToken("A^B"))
        assertTrue(AutoOcrPolicy.isBrokenToken("o|o"))
        assertTrue(AutoOcrPolicy.isBrokenToken("A_B"))
        assertTrue(AutoOcrPolicy.isBrokenToken("EM_CH"))
    }

    @Test
    fun normalTokensAreNotBroken() {
        assertFalse(AutoOcrPolicy.isBrokenToken("Wi-Fi"))
        assertFalse(AutoOcrPolicy.isBrokenToken("USB-C"))
        assertFalse(AutoOcrPolicy.isBrokenToken("COVID-19"))
        assertFalse(AutoOcrPolicy.isBrokenToken("iPhone"))
        assertFalse(AutoOcrPolicy.isBrokenToken("john_doe"))
        assertFalse(AutoOcrPolicy.isBrokenToken("MAX_RETRY"))
        assertFalse(AutoOcrPolicy.isBrokenToken("Hello"))
        assertFalse(AutoOcrPolicy.isBrokenToken("12:34"))
    }

    @Test
    fun brokenTokenLineWithoutWordsIsNoiseButWithSentenceIsKept() {
        assertTrue(AutoOcrPolicy.isLikelyOcrNoise("o EM|CH,"))
        assertTrue(AutoOcrPolicy.isLikelyOcrNoise("A¦B"))
        assertTrue(AutoOcrPolicy.isLikelyOcrNoise("EM|CH OE"))
        // 깨진 토큰이 섞여도 단어다운 토큰이 있는 문장은 노이즈가 아닙니다.
        assertFalse(AutoOcrPolicy.isLikelyOcrNoise("Hello world"))
        assertTrue(AutoOcrPolicy.isMeaningful("What are you doing?"))
    }

    // ------------------------------------------------------------ 시리얼·영숫자 교차

    @Test
    fun serialLikeAlternatingTokensAreDetected() {
        assertTrue(AutoOcrPolicy.isSerialToken("TIN2-OE-OE5"))
        assertTrue(AutoOcrPolicy.isSerialToken("TIN2-0E-OE5"))
        assertTrue(AutoOcrPolicy.isSerialToken("A1B2C3"))
        assertEquals(3, AutoOcrPolicy.classTransitions("TIN2-OE-OE5"))
        assertTrue(AutoOcrPolicy.isLikelyOcrNoise("TIN2-OE-OE5"))
        assertTrue(AutoOcrPolicy.isLikelyOcrNoise("X9K2-Q7"))
    }

    @Test
    fun modelCodesAndDatesAreNotSerialTokens() {
        assertFalse(AutoOcrPolicy.isSerialToken("COVID-19"))
        assertFalse(AutoOcrPolicy.isSerialToken("USB-C"))
        assertFalse(AutoOcrPolicy.isSerialToken("Wi-Fi"))
        assertFalse(AutoOcrPolicy.isSerialToken("iPhone"))
        assertFalse(AutoOcrPolicy.isSerialToken("Episode"))
        assertFalse(AutoOcrPolicy.isSerialToken("2026-12-21"))
        assertFalse(AutoOcrPolicy.isSerialToken("MP3"))
        assertFalse(AutoOcrPolicy.isSerialToken("H2O"))        // 전환 2회
        assertFalse(AutoOcrPolicy.isSerialToken("v1.38"))      // 전환 1회
        assertFalse(AutoOcrPolicy.isSerialToken("SM-G991N"))   // 전환 2회
        assertFalse(AutoOcrPolicy.isLikelyOcrNoise("2026-12-21"))
        assertFalse(AutoOcrPolicy.isLikelyOcrNoise("SM-G991N"))
    }

    // ------------------------------------------------------------ 단어다운 토큰

    @Test
    fun wordLikeTokensAcceptCommonShortPieces() {
        assertTrue(AutoOcrPolicy.isWordLikeToken("Hello"))
        assertTrue(AutoOcrPolicy.isWordLikeToken("Hello,"))
        assertTrue(AutoOcrPolicy.isWordLikeToken("I"))
        assertTrue(AutoOcrPolicy.isWordLikeToken("a"))
        assertTrue(AutoOcrPolicy.isWordLikeToken("OK"))
        assertTrue(AutoOcrPolicy.isWordLikeToken("TV"))
        assertTrue(AutoOcrPolicy.isWordLikeToken("don't"))
        assertTrue(AutoOcrPolicy.isWordLikeToken("Wi-Fi"))
        assertTrue(AutoOcrPolicy.isWordLikeToken("USB-C"))
        assertTrue(AutoOcrPolicy.isWordLikeToken("COVID-19"))
        assertTrue(AutoOcrPolicy.isWordLikeToken("iPhone"))
    }

    @Test
    fun fragmentsAndBrokenTokensAreNotWords() {
        assertFalse(AutoOcrPolicy.isWordLikeToken("o"))
        assertFalse(AutoOcrPolicy.isWordLikeToken("EM|CH"))
        assertFalse(AutoOcrPolicy.isWordLikeToken("CH"))
        assertFalse(AutoOcrPolicy.isWordLikeToken("EM"))       // 2자 대문자 파편
        assertFalse(AutoOcrPolicy.isWordLikeToken("OE5"))
        assertFalse(AutoOcrPolicy.isWordLikeToken("TIN2-OE-OE5"))
        assertFalse(AutoOcrPolicy.isWordLikeToken("12"))
        assertFalse(AutoOcrPolicy.isWordLikeToken("..."))
    }

    // ------------------------------------------------------------ 정상 텍스트 보존

    @Test
    fun normalEnglishSentencesArePreserved() {
        val sentences = listOf(
            "What are you doing?",
            "I don't know.",
            "Hello world!",
            "Let's go!",
            "Thank you very much.",
            "Are you serious?"
        )
        for (s in sentences) {
            assertFalse("영어 문장을 노이즈로 보면 안 됩니다: $s", AutoOcrPolicy.isLikelyOcrNoise(s))
            assertTrue("영어 문장은 번역 대상이어야 합니다: $s", AutoOcrPolicy.isMeaningful(s))
        }
    }

    @Test
    fun normalNumbersModelsAndAbbreviationsArePreserved() {
        val preserved = listOf(
            "Episode 12",
            "USB-C",
            "COVID-19",
            "Wi-Fi",
            "iPhone 16",
            "OK",
            "TV",
            "Mr. Smith",
            "MP3",
            "FHD",
            "B2B",
            "H2O",
            "Galaxy S24"
        )
        for (s in preserved) {
            assertFalse("정상 텍스트를 노이즈로 보면 안 됩니다: $s", AutoOcrPolicy.isLikelyOcrNoise(s))
            assertTrue("정상 텍스트는 번역 대상이어야 합니다: $s", AutoOcrPolicy.isMeaningful(s))
        }
        // 날짜는 OCR 노이즈가 아니지만, 기존 정책대로 숫자만 있는 줄(letters < 2)은 번역 대상이 아닙니다.
        assertFalse(AutoOcrPolicy.isLikelyOcrNoise("2026-12-21"))
        assertFalse(AutoOcrPolicy.isMeaningful("2026-12-21"))
        assertFalse(AutoOcrPolicy.isLikelyOcrNoise("Episode 12 (2026-12-21)"))
        assertTrue(AutoOcrPolicy.isMeaningful("Episode 12 (2026-12-21)"))
    }

    @Test
    fun cjkAndNonLatinSentencesAreNeverNoiseFiltered() {
        val lines = listOf(
            "画って何するか聞いてますか？",
            "好像是内射相关的？",
            "안녕하세요 여러분",
            "こんにちは世界",
            "你好世界",
            "Привет",
            "東京へ行きます",
            "中文 English 혼합 문장"
        )
        for (s in lines) {
            assertFalse("라틴 밖 글자 줄은 노이즈가 아닙니다: $s", AutoOcrPolicy.isLikelyOcrNoise(s))
            assertTrue("라틴 밖 글자 줄은 번역 대상이어야 합니다: $s", AutoOcrPolicy.isMeaningful(s))
        }
    }

    @Test
    fun cjkLineIsNotLatinFragment() {
        assertFalse(AutoOcrPolicy.isLatinFragment("你好"))
        assertFalse(AutoOcrPolicy.isLatinFragment("你好世界"))
        assertFalse(AutoOcrPolicy.isLatinFragment("そうだ"))
        assertFalse(AutoOcrPolicy.isLatinFragment("Привет"))
        assertFalse(AutoOcrPolicy.isLatinFragment(""))
        assertFalse(AutoOcrPolicy.isLatinFragment("   "))
    }

    // ------------------------------------------------------------ 이중 자막 방어 (위치)

    private fun candidate(
        id: Int,
        text: String,
        kind: LanguageCatalog.OcrKind,
        left: Int = 100,
        top: Int = 100,
        right: Int = 500,
        bottom: Int = 160
    ) = AutoOcrPolicy.Candidate(id, text, left, top, right, bottom, kind)

    @Test
    fun latinFragmentNearCjkSubtitleIsExcluded() {
        val japanese = candidate(
            0, "画って何するか聞いてますか？", LanguageCatalog.OcrKind.JAPANESE,
            left = 540, top = 690, right = 1520, bottom = 755
        )
        // 텍스트 규칙은 통과하지만(13자·단어 없음) 정상 영어 문장이 아닌 1토큰 파편
        val latinFragment = candidate(
            1, "XKHTP-99QWRTY", LanguageCatalog.OcrKind.LATIN,
            left = 560, top = 700, right = 780, bottom = 755
        )
        assertTrue(AutoOcrPolicy.isMeaningful(latinFragment.text))
        assertTrue(AutoOcrPolicy.isLatinFragment(latinFragment.text))
        assertTrue(AutoOcrPolicy.adjacent(japanese, latinFragment))

        val picked = AutoOcrPolicy.select(listOf(japanese, latinFragment), LanguageCatalog.KO)
        assertEquals(listOf("画って何するか聞いてますか？"), picked.map { it.text })
    }

    @Test
    fun latinFragmentJustAboveCjkSubtitleIsExcluded() {
        val chinese = candidate(
            0, "好像是内射相关的？", LanguageCatalog.OcrKind.CHINESE,
            left = 540, top = 700, right = 1000, bottom = 760
        )
        // 바로 위(간격 10px, 줄 높이 60px 이내)에 가로 범위가 겹치는 파편
        val above = candidate(
            1, "XKHTP-99QWRTY", LanguageCatalog.OcrKind.LATIN,
            left = 600, top = 630, right = 850, bottom = 690
        )
        assertTrue(AutoOcrPolicy.adjacent(chinese, above))
        val picked = AutoOcrPolicy.select(listOf(chinese, above), LanguageCatalog.KO)
        assertEquals(listOf("好像是内射相关的？"), picked.map { it.text })
    }

    @Test
    fun latinFragmentFarFromCjkIsNotExcludedByPosition() {
        val japanese = candidate(
            0, "こんにちは世界", LanguageCatalog.OcrKind.JAPANESE,
            left = 100, top = 700, right = 700, bottom = 760
        )
        val farBelow = candidate(
            1, "XKHTP-99QWRTY", LanguageCatalog.OcrKind.LATIN,
            left = 100, top = 1000, right = 400, bottom = 1060
        )
        assertFalse(AutoOcrPolicy.adjacent(japanese, farBelow))
        val picked = AutoOcrPolicy.select(listOf(japanese, farBelow), LanguageCatalog.KO)
        assertEquals(setOf("こんにちは世界", "XKHTP-99QWRTY"), picked.map { it.text }.toSet())
    }

    @Test
    fun latinFragmentWithoutCjkSurvives() {
        // CJK 자막이 없는 화면에서는 위치 규칙을 적용하지 않습니다.
        val fragment = candidate(0, "XKHTP-99QWRTY", LanguageCatalog.OcrKind.LATIN)
        val picked = AutoOcrPolicy.select(listOf(fragment), LanguageCatalog.KO)
        assertEquals(listOf("XKHTP-99QWRTY"), picked.map { it.text })
    }

    @Test
    fun realEnglishSubtitleNextToCjkIsKept() {
        val chinese = candidate(
            0, "你好世界", LanguageCatalog.OcrKind.CHINESE,
            left = 100, top = 900, right = 700, bottom = 980
        )
        val english = candidate(
            1, "I don't know.", LanguageCatalog.OcrKind.LATIN,
            left = 100, top = 1000, right = 600, bottom = 1060
        )
        assertTrue(AutoOcrPolicy.adjacent(chinese, english))
        assertFalse(AutoOcrPolicy.isLatinFragment(english.text))
        val picked = AutoOcrPolicy.select(listOf(chinese, english), LanguageCatalog.KO)
        assertEquals(2, picked.size)
        assertTrue(picked.any { it.text == "I don't know." })
    }

    @Test
    fun shortRealWordNearCjkIsKept() {
        val japanese = candidate(
            0, "そうだね", LanguageCatalog.OcrKind.JAPANESE,
            left = 100, top = 700, right = 500, bottom = 760
        )
        val ok = candidate(
            1, "OK", LanguageCatalog.OcrKind.LATIN,
            left = 520, top = 700, right = 590, bottom = 760
        )
        assertTrue(AutoOcrPolicy.adjacent(japanese, ok))
        assertFalse(AutoOcrPolicy.isLatinFragment("OK"))
        val picked = AutoOcrPolicy.select(listOf(japanese, ok), LanguageCatalog.KO)
        assertEquals(listOf("そうだね", "OK"), picked.map { it.text })
    }

    @Test
    fun adjacentRequiresOverlapOrSmallGap() {
        val a = candidate(0, "你好世界", LanguageCatalog.OcrKind.CHINESE, left = 100, top = 100, right = 300, bottom = 160)
        // 겹침
        val overlap = candidate(1, "TIN2", LanguageCatalog.OcrKind.LATIN, left = 280, top = 110, right = 400, bottom = 160)
        assertTrue(AutoOcrPolicy.adjacent(a, overlap))
        // 같은 줄 오른쪽, 간격 = 높이(60) 이내
        val nearRight = candidate(2, "TIN2", LanguageCatalog.OcrKind.LATIN, left = 350, top = 100, right = 450, bottom = 160)
        assertTrue(AutoOcrPolicy.adjacent(a, nearRight))
        // 같은 줄이지만 간격이 높이(60)보다 큼
        val farRight = candidate(3, "TIN2", LanguageCatalog.OcrKind.LATIN, left = 380, top = 100, right = 480, bottom = 160)
        assertFalse(AutoOcrPolicy.adjacent(a, farRight))
        // 대각선(가로·세로 모두 겹침 없음)
        val diagonal = candidate(4, "TIN2", LanguageCatalog.OcrKind.LATIN, left = 340, top = 200, right = 420, bottom = 260)
        assertFalse(AutoOcrPolicy.adjacent(a, diagonal))
    }

    // ------------------------------------------------------------ Sticky OCR 폴백

    @Test
    fun stickyLatinRejectsNoiseOnlyPrimary() {
        val sticky = StickyOcrPolicy()
        sticky.onSelected(LanguageCatalog.OcrKind.LATIN, setOf(LanguageCatalog.OcrKind.LATIN))
        assertFalse(sticky.acceptsPrimary(LanguageCatalog.OcrKind.LATIN, listOf("o EM|CH,", "TIN2-OE-OE5")))
        assertFalse(sticky.acceptsPrimary(LanguageCatalog.OcrKind.LATIN, listOf("TIN2-0E-OE5")))
        // 진짜 영어 자막이면 그대로 받아들입니다.
        assertTrue(sticky.acceptsPrimary(LanguageCatalog.OcrKind.LATIN, listOf("What are you doing?")))
        // 일본어 인식기 결과에 섞인 노이즈는 일본어 판별을 방해하지 않습니다.
        sticky.onSelected(LanguageCatalog.OcrKind.JAPANESE, setOf(LanguageCatalog.OcrKind.JAPANESE))
        assertTrue(sticky.acceptsPrimary(LanguageCatalog.OcrKind.JAPANESE, listOf("画って何するか聞いてますか？", "o EM|CH,")))
    }

    @Test
    fun stickyNoiseOnlyTriggersFallbackKinds() {
        val sticky = StickyOcrPolicy()
        sticky.onSelected(LanguageCatalog.OcrKind.LATIN, setOf(LanguageCatalog.OcrKind.LATIN))
        val texts = listOf("o EM|CH,", "TIN2-OE-OE5")
        if (!sticky.acceptsPrimary(LanguageCatalog.OcrKind.LATIN, texts)) {
            assertEquals(
                listOf(LanguageCatalog.OcrKind.CHINESE, LanguageCatalog.OcrKind.JAPANESE),
                sticky.fallbackKinds()
            )
        } else {
            throw AssertionError("노이즈만 있는 라틴 결과를 받아들이면 안 됩니다")
        }
    }

    // ------------------------------------------------------------ 문단 병합·오버레이 제외

    @Test
    fun paragraphMergerIgnoresBlankLinesAndKeepsRealSubtitle() {
        val lines = listOf(
            OcrParagraphMerger.Line("", 100, 100, 200, 160, 0),
            OcrParagraphMerger.Line("   ", 100, 200, 200, 260, 0),
            OcrParagraphMerger.Line("こんにちは世界", 100, 700, 500, 760, 1)
        )
        val merged = OcrParagraphMerger.merge(lines)
        assertEquals(listOf("こんにちは世界"), merged.map { it.text })
    }

    @Test
    fun translatorFiltersNoiseBeforeParagraphMergeAndSkipsBlankTranslations() {
        val translator = mainFile("java/com/dsa/test02/Translator.kt") ?: return
        assertTrue(translator.contains("AutoOcrPolicy.isLikelyOcrNoise(body)"))
        assertTrue(translator.contains("if (translated.isBlank()) continue"))
        // 문단 병합 전에 노이즈를 걸러야 옆의 정상 자막과 한 문단으로 묶여 살아남지 않습니다.
        val noiseFilterAt = translator.indexOf("AutoOcrPolicy.isLikelyOcrNoise(body)")
        val mergeCallAt = translator.indexOf("OcrParagraphMerger.merge(input, ocrOptions)")
        assertTrue(noiseFilterAt in 0 until mergeCallAt)
    }

    @Test
    fun captureServiceSkipsBlankAndNoiseBlocksInOverlayPlan() {
        val capture = mainFile("java/com/dsa/test02/CaptureService.kt") ?: return
        assertTrue(capture.contains("if (block.translated.isBlank()) continue"))
        assertTrue(capture.contains("AutoOcrPolicy.isLikelyOcrNoise(block.original)"))
        val planAt = capture.indexOf("private fun planBlockItems(")
        val blankAt = capture.indexOf("if (block.translated.isBlank()) continue")
        assertTrue(planAt in 0 until blankAt)
    }

    @Test
    fun autoOcrPolicyWiresV138Filter() {
        val source = mainFile("java/com/dsa/test02/AutoOcrPolicy.kt") ?: return
        assertTrue(source.contains("fun isLikelyOcrNoise("))
        assertTrue(source.contains("fun isBrokenToken("))
        assertTrue(source.contains("fun isSerialToken("))
        assertTrue(source.contains("fun isWordLikeToken("))
        assertTrue(source.contains("fun isLatinFragment("))
        assertTrue(source.contains("fun adjacent("))
        assertTrue(source.contains("if (isLikelyOcrNoise(text)) return false"))
        assertTrue(source.contains("validCjk.any { adjacent(it, c) }"))
        assertTrue(source.contains("LATIN_NOISE_MAX_CHARS = 12"))
        assertTrue(source.contains("SERIAL_MIN_TRANSITIONS = 3"))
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
