package com.dsa.test02

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * v1.42: My 화면번역 "약간 깜박임 · 같은 자막을 여러 번 바꿔서 번역하는 느낌" 수정 테스트.
 *
 * 원인:
 * 1. [VideoSubtitleTracker] 가 정규화 지문의 **정확 일치**만 같은 자막으로 봐서, 같은 자막이 떠 있는 동안
 *    OCR이 프레임마다 공백·문장부호·깨진 말줄임(`…`→`ーーー`)·한자/가나 1~2글자·전각/반각·줄 분할을
 *    조금씩 다르게 읽으면 새 자막으로 판정 → 네트워크 재번역 → 오버레이 교체가 반복됐습니다.
 * 2. 여러 줄 자막을 줄마다 번역되는 대로(`onUpdate`) 그려서 새 자막이 조각조각 갈아끼워졌습니다.
 * 3. OCR이 말줄임을 소리표만으로 읽은 껍데기 줄(`ーーー`, `・・・`)이 번역 대상이 되어 진짜 자막과
 *    번갈아 잡혔습니다.
 *
 * 이 테스트는
 * - [SubtitleMatchPolicy] 편집거리·길이 조건·유사도, 정규화(NFKC·연속 `ー` 제거)
 * - 같은 자막 OCR 흔들림(→ UNCHANGED, 재번역 0) vs 실제 다음 대사(→ TRANSLATE) 균형
 * - [AutoOcrPolicy.isPauseOnlyLine] 껍데기 줄 차단
 * - 캡처 제외 파이프라인에서 흔들려도 번역 1회·오버레이 유지(깜박임 0)
 * - CaptureService 배선(번역 완료 시 한 번에 갱신, 창 제거는 제자리 갱신 뒤)
 * 를 검증합니다.
 */
class V142LogicTest {

    // ------------------------------------------------------------ 버전

    @Test
    fun versionIs142() {
        // v1.43에서 버전이 올라 "142 이상 + build.gradle 일치"로 완화합니다(V125~V141과 같은 방식).
        assertTrue(AppBrand.VERSION_CODE >= 142)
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
        assertTrue((code?.toIntOrNull() ?: 0) >= 142)
        assertTrue((name?.substringAfter(".")?.toIntOrNull() ?: 0) >= 42)
        assertEquals(AppBrand.VERSION_CODE.toString(), code)
        assertEquals(AppBrand.VERSION_NAME, name)
        assertEquals("1." + (AppBrand.VERSION_CODE - 100), AppBrand.VERSION_NAME)
    }

    // ------------------------------------------------------------ 정규화

    @Test
    fun normalizeTextFoldsWidthCaseAndPunctuation() {
        assertEquals("helloworld", VideoAutoPolicy.normalizeText("Hello,  World!"))
        assertEquals("你好世界", VideoAutoPolicy.normalizeText("你好 世界。"))
        // NFKC: 전각 영숫자·전각 공백·반각 가타카나를 통일합니다.
        assertEquals("hello123", VideoAutoPolicy.normalizeText("Ｈｅｌｌｏ　１２３"))
        assertEquals("コンニチハ", VideoAutoPolicy.normalizeText("ｺﾝﾆﾁﾊ"))
        assertEquals("twitter", VideoAutoPolicy.normalizeText("Ｔｗｉｔｔｅｒ"))
    }

    @Test
    fun normalizeTextDropsProlongedRunsButKeepsSingleMark() {
        // OCR이 말줄임을 늘인 소리표로 읽은 흔들림은 지웁니다.
        assertEquals("本当に", VideoAutoPolicy.normalizeText("本当にーーー"))
        assertEquals("本当に", VideoAutoPolicy.normalizeText("本当に……"))
        assertEquals("本当に", VideoAutoPolicy.normalizeText("本当に・・・"))
        assertEquals("うわ", VideoAutoPolicy.normalizeText("うわーーー!"))
        // 한 번만 나오는 소리표는 정상 글자로 남깁니다(가타카나는 그대로, 소문자 변환만).
        assertEquals("コーヒー", VideoAutoPolicy.normalizeText("コーヒー"))
        assertEquals("コーヒー", VideoAutoPolicy.normalizeText("コ、ーヒー。"))
        assertEquals("うわー", VideoAutoPolicy.normalizeText("うわー"))
        // 지문에도 같이 반영됩니다.
        val withEllipsis = VideoAutoPolicy.signature(
            listOf(VideoAutoPolicy.TextLine("本当に…", 0, 0))
        )
        val withMarks = VideoAutoPolicy.signature(
            listOf(VideoAutoPolicy.TextLine("本当にーーー", 0, 0))
        )
        assertEquals(withEllipsis, withMarks)
    }

    // ------------------------------------------------------------ 편집 거리·유사도

    @Test
    fun editDistanceAndSimilarityAreCorrect() {
        assertEquals(0, SubtitleMatchPolicy.editDistance("abc", "abc"))
        assertEquals(3, SubtitleMatchPolicy.editDistance("kitten", "sitting"))
        assertEquals(1, SubtitleMatchPolicy.editDistance("hello", "helo"))
        assertEquals(1, SubtitleMatchPolicy.editDistance("", "a"))
        assertEquals(0, SubtitleMatchPolicy.editDistance("", ""))
        // 대칭입니다.
        assertEquals(
            SubtitleMatchPolicy.editDistance("こんにちは世界", "こんにちは世昇"),
            SubtitleMatchPolicy.editDistance("こんにちは世昇", "こんにちは世界")
        )
        // 한도를 넘는 순간 빠져나와 limit + 1 을 돌려줍니다.
        assertEquals(1, SubtitleMatchPolicy.editDistance("kitten", "sitting", limit = 0))
        assertEquals(3, SubtitleMatchPolicy.editDistance("kitten", "sitting", limit = 2))
        assertEquals(3, SubtitleMatchPolicy.editDistance("kitten", "sitting", limit = 3))
        assertEquals(1.0, SubtitleMatchPolicy.similarity("abc", "abc"), 0.0001)
        assertEquals(0.0, SubtitleMatchPolicy.similarity("abc", "xyz"), 0.0001)
        assertEquals(1.0 - 1.0 / 7.0, SubtitleMatchPolicy.similarity("こんにちは世界", "こんにちは世昇"), 0.0001)
    }

    @Test
    fun editBudgetScalesWithLengthAndShortLinesStayExact() {
        assertEquals(0, SubtitleMatchPolicy.maxEditDistance(4))
        assertEquals(1, SubtitleMatchPolicy.maxEditDistance(5))
        assertEquals(1, SubtitleMatchPolicy.maxEditDistance(11))
        assertEquals(2, SubtitleMatchPolicy.maxEditDistance(12))
        assertEquals(2, SubtitleMatchPolicy.maxEditDistance(16))
        assertEquals(3, SubtitleMatchPolicy.maxEditDistance(17))
        assertEquals(3, SubtitleMatchPolicy.maxEditDistance(22))
        assertEquals(4, SubtitleMatchPolicy.maxEditDistance(23))
        assertEquals(SubtitleMatchPolicy.MIN_FUZZY_LENGTH, 5)
        assertTrue(SubtitleMatchPolicy.MIN_SIMILARITY >= 0.80)
        assertTrue(SubtitleMatchPolicy.MAX_EDIT_RATIO in 0.10..0.25)
        assertTrue(SubtitleMatchPolicy.MIN_LENGTH_RATIO in 0.60..0.85)
    }

    // ------------------------------------------------------------ 같은 자막 vs 다음 대사

    @Test
    fun sameSubtitleWithOcrJitterIsRecognizedAsSame() {
        val trembles = listOf(
            // 공백·문장부호·전각
            "こんにちは世界" to "こんにちは 世界。",
            "Hello, world!" to "Hello  world",
            "안녕하세요" to "안녕하세요!",
            // 깨진 말줄임
            "本当に…" to "本当にーーー",
            "本当に…" to "本当に・・・",
            // 한자/가나 1글자 오인식
            "こんにちは世界" to "こんにちは世昇",
            "東京タワーに行こう" to "東京タワーに行こうよ",
            "Hello world" to "Hello worid",
            "Congratulations" to "Congratulatlons",
            // 2글자 오인식(13글자 → 2개까지 허용)
            "今日はとてもいい天気ですね" to "今日はとてもぃぃ天気ですね",
            // 전각/반각·호환 문자
            "Ｈｅｌｌｏ　ｗｏｒｌｄ" to "Hello world",
            "ｺﾝﾆﾁﾊ世界" to "コンニチハ世界",
            // 줄 나눔·줄 순서 흔들림
            "hello|world" to "helloworld",
            "hello|world" to "world|hello",
            "おはよう|ございます" to "ございます|おはよう"
        )
        for ((previous, current) in trembles) {
            assertTrue("같은 자막으로 봐야 합니다: '$previous' ↔ '$current'",
                SubtitleMatchPolicy.isSameSubtitle(previous, current))
            assertTrue("대칭이어야 합니다: '$current' ↔ '$previous'",
                SubtitleMatchPolicy.isSameSubtitle(current, previous))
            assertFalse("흔들림을 새 자막으로 보면 안 됩니다: '$previous' ↔ '$current'",
                VideoAutoPolicy.hasChanged(previous, current))
        }
    }

    @Test
    fun realNextSubtitleIsStillDetectedImmediately() {
        val nextLines = listOf(
            "Hello world" to "Hello there",
            "こんにちは世界" to "こんにちは世界です",
            "ありがとう" to "ありがとうございます",
            "I love you" to "I hate you",
            "I love you" to "I love you too",
            "안녕하세요" to "안녕히가세요",
            "これでおしまいです" to "これでおしまいでした",
            "One two three four" to "One two three four five",
            "行きます" to "行きません",
            "こんにちは世界" to "hello world"
        )
        for ((previous, current) in nextLines) {
            assertFalse("다른 대사는 새 자막이어야 합니다: '$previous' → '$current'",
                SubtitleMatchPolicy.isSameSubtitle(previous, current))
            assertTrue("다른 대사는 번역해야 합니다: '$previous' → '$current'",
                VideoAutoPolicy.hasChanged(previous, current))
        }
    }

    @Test
    fun singleCharacterDifferenceInLongLineIsToleratedAsJitter() {
        // 10글자 문장의 1글자 차이는 OCR 흔들림과 구분할 수 없으므로 같은 자막으로 봅니다.
        // (2글자 이상 차이 나거나 길이가 달라지는 실제 다음 대사는 위 테스트에서처럼 새 자막으로 감지됩니다.)
        assertTrue(SubtitleMatchPolicy.isSameSubtitle("今日はいい天気ですね", "明日はいい天気ですね"))
        assertFalse(SubtitleMatchPolicy.isSameSubtitle("今日はいい天気ですね", "明日は悪い天気ですね"))
        assertFalse(SubtitleMatchPolicy.isSameSubtitle("今日はいい天気ですね", "今日はいい天気でした"))
    }

    @Test
    fun shortSubtitlesOnlyMatchExactly() {
        // 짧은 자막은 한 글자 차이도 의미가 크므로 정확히 같을 때만 같은 자막입니다.
        assertFalse(SubtitleMatchPolicy.isSameSubtitle("はい", "よい"))
        assertFalse(SubtitleMatchPolicy.isSameSubtitle("응", "웅"))
        assertFalse(SubtitleMatchPolicy.isSameSubtitle("1234", "1235"))
        assertFalse(SubtitleMatchPolicy.isSameSubtitle("コーヒー", "コーヒ"))
        assertTrue(SubtitleMatchPolicy.isSameSubtitle("はい", "はい。"))
        // 비어 있는 쪽이 있으면 같은 자막이 아닙니다.
        assertFalse(SubtitleMatchPolicy.isSameSubtitle("", ""))
        assertFalse(SubtitleMatchPolicy.isSameSubtitle("hello world", ""))
        assertFalse(SubtitleMatchPolicy.isSameSubtitle("", "hello world"))
        assertFalse(VideoAutoPolicy.hasChanged("hello world", ""))
        assertFalse(VideoAutoPolicy.hasChanged("", ""))
        assertTrue(VideoAutoPolicy.hasChanged("", "hello world"))
    }

    // ------------------------------------------------------------ 자막 추적기

    @Test
    fun trackerSuppressesJitterButTranslatesNextLineImmediately() {
        val tracker = VideoSubtitleTracker(emptyFramesToClear = 2)

        fun sig(vararg lines: String): String = VideoAutoPolicy.signature(
            lines.mapIndexed { index, text -> VideoAutoPolicy.TextLine(text, 100, 1000 + index * 60) }
        )

        val first = sig("こんにちは世界")
        assertEquals(VideoSubtitleTracker.Decision.TRANSLATE, tracker.onOcr(first))
        assertEquals(1L, tracker.lastGeneration)

        // 같은 자막이 떠 있는 동안 OCR이 매 프레임 조금씩 다르게 읽어도 재번역하지 않습니다.
        val exact = listOf(
            sig("こんにちは世界。"),
            sig("こんにちは 世界"),
            sig("こんにちは世界ーーー"),
            sig("こんにちは", "世界") // 두 줄로 나뉘어 잡힌 경우
        )
        for (variant in exact) {
            assertEquals(
                "정규화만으로 같은 흔들림은 정확 일치여야 합니다",
                VideoSubtitleTracker.Decision.UNCHANGED, tracker.onOcr(variant)
            )
        }
        // 글자까지 다른 한자/가나 오인식은 유사도로 같은 자막이라며 재번역을 건너뜁니다.
        val fuzzy = listOf(
            sig("こんにちは世昇"),
            sig("こんにちわ世界"),
            sig("こんにちは世昇。")
        )
        for (variant in fuzzy) {
            assertEquals(
                "같은 자막의 1글자 흔들림은 재번역하지 않아야 합니다: $variant",
                VideoSubtitleTracker.Decision.UNCHANGED, tracker.onOcr(variant)
            )
        }
        assertEquals(1L, tracker.lastGeneration)
        // 기준 지문은 마지막으로 번역한 자막 그대로입니다(흔들림이 쌓여 바뀌지 않음).
        assertEquals(first, tracker.lastSignature)
        assertTrue(
            "글자 흔들림은 모두 억제 횟수에 세어져야 합니다",
            tracker.suppressedJitterRuns >= fuzzy.size
        )

        // 실제 다음 대사는 즉시 번역합니다.
        assertEquals(VideoSubtitleTracker.Decision.TRANSLATE, tracker.onOcr(sig("さようなら世界")))
        assertEquals(2L, tracker.lastGeneration)

        // 자막이 사라졌다 돌아오면 다시 번역합니다.
        assertEquals(VideoSubtitleTracker.Decision.IGNORE_EMPTY, tracker.onOcr(""))
        assertEquals(VideoSubtitleTracker.Decision.CLEAR, tracker.onOcr(""))
        assertEquals("", tracker.lastSignature)
        assertEquals(VideoSubtitleTracker.Decision.TRANSLATE, tracker.onOcr(sig("さようなら世界")))
        assertEquals(3L, tracker.lastGeneration)
    }

    @Test
    fun trackerStillDetectsShortLineChangesAndResetClearsCounters() {
        val tracker = VideoSubtitleTracker(emptyFramesToClear = 2)
        assertEquals(VideoSubtitleTracker.Decision.TRANSLATE, tracker.onOcr("はい"))
        // 짧은 자막은 1글자 차이도 다음 대사로 봅니다.
        assertEquals(VideoSubtitleTracker.Decision.TRANSLATE, tracker.onOcr("よい"))
        assertEquals(2L, tracker.lastGeneration)
        tracker.reset()
        assertEquals("", tracker.lastSignature)
        assertEquals(0, tracker.suppressedJitterRuns)
        assertEquals(VideoSubtitleTracker.Decision.TRANSLATE, tracker.onOcr("はい"))
    }

    // ------------------------------------------------------------ OCR 껍데기 줄

    @Test
    fun pauseOnlyOcrLinesAreRejectedAsNoise() {
        for (text in listOf("ーーー", "・・・", "……", "ー ー", "ーー", "…", "・ー・")) {
            assertTrue("'$text' 는 소리표/말줄임만 있어야 합니다", AutoOcrPolicy.isPauseOnlyLine(text))
            assertTrue("'$text' 는 노이즈여야 합니다", AutoOcrPolicy.isLikelyCjkNoise(text))
            assertTrue("'$text' 는 OCR 노이즈여야 합니다", AutoOcrPolicy.isLikelyOcrNoise(text))
            assertFalse("'$text' 는 번역 대상이 아니어야 합니다", AutoOcrPolicy.isMeaningful(text))
        }
        // 정상 자막은 소리표가 들어가도 그대로 통과합니다.
        for (text in listOf("コーヒー", "そうですね", "「はい」", "あーーー", "12:34", "Hello world")) {
            assertFalse("'$text' 는 껍데기 줄이 아닙니다", AutoOcrPolicy.isPauseOnlyLine(text))
        }
        assertFalse(AutoOcrPolicy.isLikelyOcrNoise("コーヒー"))
        assertTrue(AutoOcrPolicy.isMeaningful("コーヒー"))
        assertTrue(AutoOcrPolicy.isMeaningful("そうですね"))
        assertFalse(AutoOcrPolicy.isMeaningful("..."))
    }

    // ------------------------------------------------------------ 파이프라인 시뮬레이션

    @Test
    fun jitteredSubtitleTranslatesOnceWithoutClearingOverlay() {
        val motion = FrameMotionTracker()
        val delta = SubtitleChangeDetector()
        val tracker = VideoSubtitleTracker(emptyFramesToClear = 2)
        // 배경이 계속 움직이는 영상: 모션·셀 게이트는 매 회차 CHANGED → OCR은 매번 돕니다.
        val baseCells = IntArray(SubtitleChangePolicy.CELL_COLS * SubtitleChangePolicy.CELL_ROWS) { 20 }
        val baseFrame = IntArray(18) { 30 }
        var tick = 0
        fun movingCells(): IntArray = baseCells.copyOf().also { it[tick % it.size] = 200 }
        fun movingFrame(): IntArray = baseFrame.copyOf().also { it[tick % it.size] = 220 }

        var ocrRuns = 0
        var translations = 0
        var clears = 0
        var overlayShown = false
        var overlayReplacedWhileTranslating = 0

        fun run(ocrText: String) {
            tick++
            assertEquals(300L, CaptureExclusionPolicy.tickDelayMs(true, overlayShown, false))
            if (!FrameMotionTracker.needsOcr(motion.evaluate(movingFrame(), 1080, 1008))) return
            if (!SubtitleChangeDetector.needsOcr(delta.evaluate(movingCells()))) return
            ocrRuns++
            val sig = VideoAutoPolicy.signature(listOf(VideoAutoPolicy.TextLine(ocrText, 100, 1400)))
            when (tracker.onOcr(sig)) {
                VideoSubtitleTracker.Decision.TRANSLATE -> {
                    translations++
                    overlayShown = true
                }
                VideoSubtitleTracker.Decision.CLEAR -> {
                    clears++
                    overlayShown = false
                }
                VideoSubtitleTracker.Decision.UNCHANGED -> {
                    // 같은 자막 → 기존 번역 상자를 그대로 둡니다(지우거나 다시 그리지 않음).
                    if (!overlayShown) overlayReplacedWhileTranslating++
                }
                else -> {}
            }
        }

        // 같은 자막이 18프레임 동안 조금씩 다르게 OCR 되는 상황.
        val variants = listOf(
            "今日はとてもいい天気ですね",
            "今日はとてもいい天気ですね。",
            "今日はとてもぃぃ天気ですね",
            "今日は とても いい 天気ですね",
            "今日はとてもいい天気でーすね"
        )
        repeat(18) { index -> run(variants[index % variants.size]) }
        assertEquals("OCR은 매번 돌았어야 합니다", 18, ocrRuns)
        assertEquals("같은 자막은 한 번만 번역해야 합니다", 1, translations)
        assertEquals("같은 자막에서 상자를 지우면 안 됩니다", 0, clears)
        assertTrue("자막이 떠 있는 동안 상자는 계속 보여야 합니다", overlayShown)
        assertEquals(0, overlayReplacedWhileTranslating)

        // 실제 다음 대사 → 즉시 새로 번역하고 상자를 교체합니다.
        run("明日は雨が降るそうです")
        assertEquals(2, translations)
        assertEquals(2L, tracker.lastGeneration)
        assertTrue(overlayShown)
        assertEquals(0, clears)
    }

    // ------------------------------------------------------------ 배선 소스 검사

    @Test
    fun videoAutoPolicyWiresSubtitleMatchPolicy() {
        val src = mainFile("java/com/dsa/test02/VideoAutoPolicy.kt") ?: return
        for (token in listOf(
            "SubtitleMatchPolicy.isSameSubtitle(lastSignature, signature)",
            "SubtitleMatchPolicy.isSameSubtitle(previous, current)",
            "suppressedJitterRuns",
            "Normalizer.normalize(text, Normalizer.Form.NFKC)",
            "prolongedRun"
        )) {
            assertTrue("VideoAutoPolicy.kt 에 '$token' 배선이 필요합니다", src.contains(token))
        }
        val policy = mainFile("java/com/dsa/test02/SubtitleMatchPolicy.kt") ?: return
        for (token in listOf(
            "object SubtitleMatchPolicy",
            "fun editDistance(",
            "fun similarity(",
            "fun maxEditDistance(",
            "fun isSameSubtitle(",
            "MIN_LENGTH_RATIO",
            "MAX_EDIT_RATIO",
            "MIN_SIMILARITY",
            "MIN_FUZZY_LENGTH"
        )) {
            assertTrue("SubtitleMatchPolicy.kt 에 '$token' 가 필요합니다", policy.contains(token))
        }
        assertFalse("SubtitleMatchPolicy 는 순수 Kotlin 이어야 합니다", policy.contains("import android"))
        val autoOcr = mainFile("java/com/dsa/test02/AutoOcrPolicy.kt") ?: return
        for (token in listOf(
            "fun isPauseOnlyLine(text: String): Boolean",
            "if (isPauseOnlyLine(trimmed)) return true",
            "PAUSE_ONLY_CHARS"
        )) {
            assertTrue("AutoOcrPolicy.kt 에 '$token' 배선이 필요합니다", autoOcr.contains(token))
        }
    }

    @Test
    fun captureServiceSwapsSubtitleOnceOnDoneAndRemovesAfterUpdate() {
        val src = mainFile("java/com/dsa/test02/CaptureService.kt") ?: return
        val translateStart = src.indexOf("VideoSubtitleTracker.Decision.TRANSLATE")
        val clearStart = src.indexOf("VideoSubtitleTracker.Decision.CLEAR", translateStart)
        assertTrue(translateStart > 0 && clearStart > translateStart)
        val block = src.substring(translateStart, clearStart)
        // v1.42: 줄마다 중간 갱신(onUpdate)은 버리고, 번역이 모두 모인 onDone 에서 한 번만 그립니다.
        assertTrue("onUpdate 는 비워 둬야 합니다", block.contains("onUpdate = { _, _ -> }"))
        assertTrue("onDone 에서 그려야 합니다", block.contains("onDone = { blocks, _, _ ->"))
        assertEquals(
            "requestVideoRender 는 onDone 한 곳에서만 불러야 합니다",
            1,
            Regex("requestVideoRender\\(blocks, generation, session\\)").findAll(block).count()
        )
        assertFalse("번역 중에 기존 상자를 지우면 안 됩니다", block.contains("clearBlocks()"))
        // v1.41 선택 영역 엄격 제한과 기존 호출 형태는 그대로입니다.
        assertTrue(src.contains("AutoRegionPolicy.isStrictlyInside("))
        assertTrue(src.contains("Translator.translateBlocks(\n                        scoped,"))

        // 창 제거는 제자리 갱신·추가 뒤에 합니다.
        val updateFnStart = src.indexOf("private fun updateOrRebuildBlockWindows(")
        val updateFnEnd = src.indexOf("private fun applyVideoCaptureExclusion(", updateFnStart)
        assertTrue(updateFnStart > 0 && updateFnEnd > updateFnStart)
        val updateFn = src.substring(updateFnStart, updateFnEnd)
        val updateLoop = updateFn.indexOf("for (index in 0 until plan.updateCount)")
        val addBlock = updateFn.indexOf("if (plan.addCount > 0)")
        val removeBlock = updateFn.indexOf("if (plan.removeCount > 0)")
        assertTrue("제자리 갱신 루프가 있어야 합니다", updateLoop > 0)
        assertTrue("갱신 → 추가 → 제거 순서여야 합니다", updateLoop < addBlock && addBlock < removeBlock)
        assertTrue(updateFn.contains("CaptureExclusionPolicy.planWindowReuse(blockWindows.size, items.size)"))
        assertTrue(updateFn.contains("removeBlockWindowAt(i)"))
    }

    @Test
    fun v137ToV141FeaturesRemainIntact() {
        val exclusion = mainFile("java/com/dsa/test02/CaptureExclusion.kt") ?: return
        assertTrue(exclusion.contains("\"setSkipScreenshot\""))
        val capture = mainFile("java/com/dsa/test02/CaptureService.kt") ?: return
        for (token in listOf(
            "CaptureExclusionPolicy.tickDelayMs(",
            "CaptureExclusionPolicy.planWindowReuse(blockWindows.size, items.size)",
            "CaptureExclusion.applyWhenReady(",
            "private fun hideOverlaysForVideoFrame(",
            "videoDelta.forceNextOcr()",
            "videoFrameMotion.forceNextOcr()",
            "private fun videoTickExcluded(",
            "handleVideoFrame(image, session, videoArea, overlaysHidden = false)",
            "AutoRegionPolicy.isStrictlyInside(",
            "ReadableFontPolicy.scaledMinFontPx(",
            "private val tapGuard = BlockTapGuard()"
        )) {
            assertTrue("CaptureService.kt 에 '$token' 배선이 필요합니다", capture.contains(token))
        }
        // v1.41 까지의 프레임 크기·워터마크 필터와 v1.38/1.39 노이즈 필터도 그대로입니다.
        val translator = mainFile("java/com/dsa/test02/Translator.kt") ?: return
        assertTrue(translator.contains("AutoOcrPolicy.selectDetailed(candidates, targetLang, frameWidth, frameHeight)"))
        val autoOcr = mainFile("java/com/dsa/test02/AutoOcrPolicy.kt") ?: return
        assertTrue(autoOcr.contains("fun isLikelyCjkNoise(text: String): Boolean"))
        assertTrue(autoOcr.contains("fun isVideoWatermark(candidate: Candidate"))
        assertTrue(autoOcr.contains("if (c.kana > 0 || c.han > 0 || c.hangul > 0) return isLikelyCjkNoise(trimmed)"))
        val guard = mainFile("java/com/dsa/test02/AutoLanguageGuard.kt") ?: return
        assertFalse(guard.contains("import android"))
        val protection = mainFile("java/com/dsa/test02/TextProtectionPolicy.kt") ?: return
        assertTrue(protection.contains("object TextProtectionPolicy"))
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
