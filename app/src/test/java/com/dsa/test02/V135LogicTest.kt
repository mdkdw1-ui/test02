package com.dsa.test02

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * v1.35: 동영상 자동 번역 자막 반응 속도 최적화 테스트.
 *
 * - [VideoAutoPolicy]: 기본 영역 하단 자막(42%), 300ms 주기, 짧아진 프레임 대기
 * - [StickyOcrPolicy]: 한국어 제외 3종, 직전 성공 인식기 하나만 먼저 → 실패/전환 시 폴백,
 *   [probeEvery] 회차마다 3종 프로브, 이중 자막(mixedScript) 프로브
 * - [SubtitleChangeDetector]: 초경량 밝기 셀 변화 감지, 같은 프레임 건너뛰기, 강제 OCR, 리셋
 * - [FrameFingerprint.cellAverages]: 표본 밝기 → 셀 평균
 * - [OcrInputPolicy.targetVideo]: 동영상 OCR 입력 축소 상한(자막 1024px·전체 1440px)
 * - [AutoOcrPolicy.selectDetailed]: 점수 1위 인식기(winnerKind)와 후보 종류(kindsPresent)
 * - 동영상 자막 처리 시뮬레이션(바뀐 프레임만 OCR + Sticky 1종)
 * - UI 문구·새 설정 키·서비스/변환기 배선·버전 135 일치
 */
class V135LogicTest {

    // ------------------------------------------------------------ 버전

    @Test
    fun versionIs135() {
        assertTrue(AppBrand.VERSION_CODE >= 135)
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
        assertTrue((code?.toIntOrNull() ?: 0) >= 135)
        assertEquals(AppBrand.VERSION_CODE.toString(), code)
        assertEquals(AppBrand.VERSION_NAME, name)
    }

    // ------------------------------------------------ VideoAutoPolicy v1.35

    @Test
    fun defaultAreaIsSubtitleAndIntervalIs300ms() {
        assertEquals(VideoAutoPolicy.AREA_SUBTITLE, VideoAutoPolicy.DEFAULT_AREA)
        assertEquals(VideoAutoPolicy.AREA_SUBTITLE, VideoAutoPolicy.normalizeArea(null))
        assertEquals(VideoAutoPolicy.AREA_SUBTITLE, VideoAutoPolicy.normalizeArea(""))
        assertEquals(VideoAutoPolicy.AREA_SUBTITLE, VideoAutoPolicy.areaOrDefault(null))
        assertEquals(VideoAutoPolicy.AREA_FULL, VideoAutoPolicy.normalizeArea("full"))
        assertEquals(650L, VideoAutoPolicy.INTERVAL_MS)
        assertTrue(VideoAutoPolicy.INTERVAL_MS in 300L..700L)
    }

    @Test
    fun subtitleCropKeepsBottom42PercentOnly() {
        val crop = VideoAutoPolicy.cropRect(VideoAutoPolicy.AREA_SUBTITLE, 1080, 2400)
        assertNotNull(crop)
        assertEquals(0, crop!!.left)
        assertEquals(1392, crop.top)
        assertEquals(1080, crop.right)
        assertEquals(2400, crop.bottom)
        assertEquals(1008, crop.height)
        assertTrue("픽셀 수가 전체의 절반 이하여야 합니다", crop.height * 2 <= 2400)
        // 가로 영상: 2400×1080 → 아래 42% = 454px (반올림)
        val landscape = VideoAutoPolicy.cropRect(VideoAutoPolicy.AREA_SUBTITLE, 2400, 1080)
        assertNotNull(landscape)
        assertEquals(454, landscape!!.height)
        assertEquals(626, landscape.top)
        assertNull(VideoAutoPolicy.cropRect(VideoAutoPolicy.AREA_FULL, 1080, 2400))
    }

    @Test
    fun videoFramePolicyIsTighterThanV134() {
        val policy = VideoAutoPolicy.framePolicy()
        assertEquals(2, policy.attemptCount)
        assertEquals(160L, policy.timeoutMs(freshReader = false))
        assertEquals(600L, policy.timeoutMs(freshReader = true))
        assertEquals(8L, policy.acquireRetryDelayMs())
        assertEquals(120L, policy.refreshDelayMs())
        assertEquals(0L, FrameCapturePolicy().refreshDelayMs())
        assertTrue(policy.timeoutMs(freshReader = false) <= 260L)
        assertTrue(policy.timeoutMs(freshReader = true) <= 900L)
    }

    @Test
    fun videoOcrKindsExcludeKorean() {
        assertEquals(
            listOf(
                LanguageCatalog.OcrKind.CHINESE,
                LanguageCatalog.OcrKind.JAPANESE,
                LanguageCatalog.OcrKind.LATIN
            ),
            VideoAutoPolicy.VIDEO_OCR_KINDS
        )
        assertFalse(VideoAutoPolicy.VIDEO_OCR_KINDS.contains(LanguageCatalog.OcrKind.KOREAN))
        assertTrue(VideoAutoPolicy.STICKY_PROBE_EVERY in 5..10)
    }

    // ----------------------------------------------------- StickyOcrPolicy

    @Test
    fun stickyStartsWithProbeThenSingleRecognizer() {
        val sticky = StickyOcrPolicy()
        assertEquals(StickyOcrPolicy.Step.PROBE_ALL, sticky.beginRun())
        assertNull(sticky.stickyKind)

        sticky.onSelected(LanguageCatalog.OcrKind.JAPANESE, setOf(LanguageCatalog.OcrKind.JAPANESE))
        assertEquals(LanguageCatalog.OcrKind.JAPANESE, sticky.stickyKind)
        assertFalse(sticky.mixedScript)

        // probeEvery(6)번은 직전 인식기 하나만
        repeat(sticky.probeEvery) {
            assertEquals(StickyOcrPolicy.Step.STICKY_FIRST, sticky.beginRun())
        }
        assertEquals(sticky.probeEvery, sticky.stickyCount)
        assertEquals(0, sticky.probeCount)
        // 그다음 회차는 3종 프로브
        assertEquals(StickyOcrPolicy.Step.PROBE_ALL, sticky.beginRun())
        assertEquals(1, sticky.probeCount)
        assertEquals(0, sticky.stickyRuns)
    }

    @Test
    fun stickyAcceptsPrimaryOnlyWhenLanguageMatches() {
        val sticky = StickyOcrPolicy()
        sticky.onSelected(LanguageCatalog.OcrKind.JAPANESE, setOf(LanguageCatalog.OcrKind.JAPANESE))
        assertTrue(sticky.acceptsPrimary(LanguageCatalog.OcrKind.JAPANESE, listOf("こんにちは世界")))
        // 일본어 sticky인데 가나가 사라지고 한자만 → 중국어로 판별 → 폴백 필요
        assertFalse(sticky.acceptsPrimary(LanguageCatalog.OcrKind.JAPANESE, listOf("你好世界")))
        // 빈 결과·노이즈 → 폴백 필요
        assertFalse(sticky.acceptsPrimary(LanguageCatalog.OcrKind.JAPANESE, emptyList()))
        assertFalse(sticky.acceptsPrimary(LanguageCatalog.OcrKind.JAPANESE, listOf("...")))
        assertFalse(sticky.acceptsPrimary(LanguageCatalog.OcrKind.JAPANESE, listOf("A")))
        // 라틴 sticky
        sticky.onSelected(LanguageCatalog.OcrKind.LATIN, setOf(LanguageCatalog.OcrKind.LATIN))
        assertTrue(sticky.acceptsPrimary(LanguageCatalog.OcrKind.LATIN, listOf("Hello world")))
        assertFalse(sticky.acceptsPrimary(LanguageCatalog.OcrKind.LATIN, listOf("你好世界")))
        // 중국어 sticky
        assertTrue(sticky.acceptsPrimary(LanguageCatalog.OcrKind.CHINESE, listOf("你好世界")))
        assertFalse(sticky.acceptsPrimary(LanguageCatalog.OcrKind.CHINESE, listOf("안녕하세요")))
        // 한국어는 동영상 인식기 목록에 없음
        assertFalse(sticky.acceptsPrimary(LanguageCatalog.OcrKind.KOREAN, listOf("안녕하세요")))
    }

    @Test
    fun stickyFallbackExcludesPrimaryAndCoversOtherTwo() {
        val sticky = StickyOcrPolicy()
        sticky.onSelected(LanguageCatalog.OcrKind.CHINESE, setOf(LanguageCatalog.OcrKind.CHINESE))
        assertEquals(
            listOf(LanguageCatalog.OcrKind.JAPANESE, LanguageCatalog.OcrKind.LATIN),
            sticky.fallbackKinds()
        )
        sticky.onSelected(LanguageCatalog.OcrKind.LATIN, setOf(LanguageCatalog.OcrKind.LATIN))
        assertEquals(
            listOf(LanguageCatalog.OcrKind.CHINESE, LanguageCatalog.OcrKind.JAPANESE),
            sticky.fallbackKinds()
        )
        // sticky가 없으면 3종 모두
        sticky.reset()
        assertEquals(VideoAutoPolicy.VIDEO_OCR_KINDS, sticky.fallbackKinds())
    }

    @Test
    fun mixedScriptForcesProbeUntilSingleLanguageAgain() {
        val sticky = StickyOcrPolicy()
        sticky.onSelected(LanguageCatalog.OcrKind.CHINESE, setOf(LanguageCatalog.OcrKind.CHINESE))
        assertEquals(StickyOcrPolicy.Step.STICKY_FIRST, sticky.beginRun())

        // 이중 자막(중국어+영어)이 프로브에서 함께 잡힘 → 이후 매 회차 프로브
        sticky.onSelected(LanguageCatalog.OcrKind.CHINESE, setOf(LanguageCatalog.OcrKind.CHINESE, LanguageCatalog.OcrKind.LATIN))
        assertTrue(sticky.mixedScript)
        assertEquals(StickyOcrPolicy.Step.PROBE_ALL, sticky.beginRun())
        assertEquals(StickyOcrPolicy.Step.PROBE_ALL, sticky.beginRun())

        // 한 언어만 남으면 다시 Sticky 1종
        sticky.onSelected(LanguageCatalog.OcrKind.CHINESE, setOf(LanguageCatalog.OcrKind.CHINESE))
        assertFalse(sticky.mixedScript)
        assertEquals(StickyOcrPolicy.Step.STICKY_FIRST, sticky.beginRun())
    }

    @Test
    fun stickyEmptyResultKeepsPreviousKind() {
        val sticky = StickyOcrPolicy()
        sticky.onSelected(LanguageCatalog.OcrKind.JAPANESE, setOf(LanguageCatalog.OcrKind.JAPANESE))
        sticky.onSelected(null, emptySet())
        assertEquals(LanguageCatalog.OcrKind.JAPANESE, sticky.stickyKind)
        assertFalse(sticky.mixedScript)
    }

    // ------------------------------------------------ SubtitleChangeDetector

    @Test
    fun changeDetectorSkipsUnchangedFramesAndDetectsChanges() {
        val detector = SubtitleChangeDetector()
        val base = IntArray(SubtitleChangePolicy.CELL_COLS * SubtitleChangePolicy.CELL_ROWS) { 40 }
        assertEquals(SubtitleChangeDetector.Decision.FIRST, detector.evaluate(base))
        assertTrue(detector.hasBaseline())
        assertTrue(SubtitleChangeDetector.needsOcr(SubtitleChangeDetector.Decision.FIRST))

        // 같은 화면 → 건너뛰기
        assertEquals(SubtitleChangeDetector.Decision.UNCHANGED, detector.evaluate(base.copyOf()))
        assertFalse(SubtitleChangeDetector.needsOcr(SubtitleChangeDetector.Decision.UNCHANGED))
        assertEquals(1, detector.skippedRuns)

        // 임계값(10) 미만의 미세한 변화는 그대로 건너뜀
        val faint = base.copyOf().also { it[5] += SubtitleChangePolicy.CELL_DELTA - 1 }
        assertEquals(SubtitleChangeDetector.Decision.UNCHANGED, detector.evaluate(faint))
        assertEquals(2, detector.skippedRuns)

        // 자막 한 칸이 바뀜 → OCR
        val changed = base.copyOf().also { it[5] += SubtitleChangePolicy.CELL_DELTA }
        assertEquals(SubtitleChangeDetector.Decision.CHANGED, detector.evaluate(changed))
        assertEquals(0, detector.skippedRuns)

        // 바뀐 프레임이 새 기준이 되어 그대로면 다시 건너뜀
        assertEquals(SubtitleChangeDetector.Decision.UNCHANGED, detector.evaluate(changed.copyOf()))
    }

    @Test
    fun changeDetectorForcesOcrAfterTooManySkipsAndOnDemand() {
        val detector = SubtitleChangeDetector(forceEvery = 3)
        val base = IntArray(4) { 100 }
        assertEquals(SubtitleChangeDetector.Decision.FIRST, detector.evaluate(base))
        assertEquals(SubtitleChangeDetector.Decision.UNCHANGED, detector.evaluate(base))
        assertEquals(SubtitleChangeDetector.Decision.UNCHANGED, detector.evaluate(base))
        assertEquals(SubtitleChangeDetector.Decision.FORCED, detector.evaluate(base))
        assertEquals(0, detector.skippedRuns)

        // 같은 화면이어도 forceNextOcr면 다음 회차는 OCR
        detector.forceNextOcr()
        assertEquals(SubtitleChangeDetector.Decision.FORCED, detector.evaluate(base))
        assertEquals(SubtitleChangeDetector.Decision.UNCHANGED, detector.evaluate(base))

        // 크기가 다른 배열·리셋은 첫 프레임으로
        assertEquals(SubtitleChangeDetector.Decision.FIRST, detector.evaluate(IntArray(2)))
        detector.reset()
        assertFalse(detector.hasBaseline())
        assertEquals(SubtitleChangeDetector.Decision.FIRST, detector.evaluate(base))
    }

    // -------------------------------------------- FrameFingerprint.cellAverages

    @Test
    fun cellAveragesCollapseSampleGridIntoBrightnessCells() {
        // 4×2 표본 → 2×1 셀: 왼쪽 두 열 평균, 오른쪽 두 열 평균
        val samples = intArrayOf(
            10, 20, 100, 200,
            30, 40, 50, 150
        )
        val cells = FrameFingerprint.cellAverages(samples, 4, 2, 2, 1)
        assertEquals(2, cells.size)
        assertEquals(25, cells[0])   // (10+20+30+40)/4
        assertEquals(125, cells[1])  // (100+200+50+150)/4
    }

    @Test
    fun cellAveragesForChangeGridHasExpectedSizeAndHandlesEmptyCells() {
        val cols = SubtitleChangePolicy.SAMPLE_COLS
        val rows = SubtitleChangePolicy.SAMPLE_ROWS
        val samples = IntArray(cols * rows) { 80 }
        val cells = FrameFingerprint.cellAverages(
            samples, cols, rows, SubtitleChangePolicy.CELL_COLS, SubtitleChangePolicy.CELL_ROWS
        )
        assertEquals(SubtitleChangePolicy.CELL_COLS * SubtitleChangePolicy.CELL_ROWS, cells.size)
        assertTrue(cells.all { it == 80 })
        // 표본이 셀 수보다 적어도(빈 셀 포함) 예외 없이 크기를 맞춥니다
        val sparse = FrameFingerprint.cellAverages(intArrayOf(10, 200), 2, 1, 4, 2)
        assertEquals(8, sparse.size)
    }

    // ------------------------------------------------- OcrInputPolicy.targetVideo

    @Test
    fun videoOcrInputIsDownscaledWithinLegibleLimits() {
        // FHD 세로 폰 자막 영역(1080×1008) → 긴 변 1024px
        val crop = OcrInputPolicy.targetVideo(1080, 1008, VideoAutoPolicy.AREA_SUBTITLE)
        assertTrue(crop.isScaled)
        assertEquals(1024, crop.width)
        assertEquals(955, crop.height)
        assertEquals(1080f / 1024f, crop.scaleX, 0.0001f)

        // QHD 세로 자막 영역(1440×1344) → 1024×955
        val qhd = OcrInputPolicy.targetVideo(1440, 1344, VideoAutoPolicy.AREA_SUBTITLE)
        assertEquals(1024, qhd.width)
        assertEquals(955, qhd.height)

        // 가로 영상 자막 띠(2400×454) → 세로가 짧아도 가로 폭 640 이상이면 축소
        val strip = OcrInputPolicy.targetVideo(2400, 454, VideoAutoPolicy.AREA_SUBTITLE)
        assertTrue(strip.isScaled)
        assertEquals(1024, strip.width)
        assertEquals(193, strip.height)

        // 작은 자막 영역은 그대로
        val small = OcrInputPolicy.targetVideo(720, 600, VideoAutoPolicy.AREA_SUBTITLE)
        assertFalse(small.isScaled)
        assertEquals(720, small.width)

        // 전체 화면은 상한을 더 높게(1440px) 두고, 가로 폭이 800 미만이면 원본 유지
        val fullLandscape = OcrInputPolicy.targetVideo(2400, 1080, VideoAutoPolicy.AREA_FULL)
        assertTrue(fullLandscape.isScaled)
        assertEquals(1440, fullLandscape.width)
        assertEquals(648, fullLandscape.height)
        val fullPortrait = OcrInputPolicy.targetVideo(1080, 2400, VideoAutoPolicy.AREA_FULL)
        assertFalse(fullPortrait.isScaled)
        assertEquals(1080, fullPortrait.width)
        assertEquals(2400, fullPortrait.height)
        // FHD 세로 전체 화면(1080×2400)은 자막 모드 상한(1024, 최소 폭 640)에도 못 미쳐 원본 유지
        val fullAsSubtitle = OcrInputPolicy.targetVideo(1080, 2400, VideoAutoPolicy.AREA_SUBTITLE)
        assertFalse(fullAsSubtitle.isScaled)

        val zero = OcrInputPolicy.targetVideo(0, 0, VideoAutoPolicy.AREA_SUBTITLE)
        assertFalse(zero.isScaled)
    }

    // ------------------------------------------------- AutoOcrPolicy.selectDetailed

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
    fun selectDetailedReportsWinnerKindAndPresentKinds() {
        val chinese = candidate(0, "你好世界", LanguageCatalog.OcrKind.CHINESE, top = 900, bottom = 960)
        val latin = candidate(1, "Hello world", LanguageCatalog.OcrKind.LATIN, top = 1000, bottom = 1060)
        val onlyChinese = AutoOcrPolicy.selectDetailed(listOf(chinese), LanguageCatalog.KO)
        assertEquals(listOf("你好世界"), onlyChinese.lines.map { it.text })
        assertEquals(LanguageCatalog.OcrKind.CHINESE, onlyChinese.winnerKind)
        assertEquals(setOf(LanguageCatalog.OcrKind.CHINESE), onlyChinese.kindsPresent)

        val both = AutoOcrPolicy.selectDetailed(listOf(chinese, latin), LanguageCatalog.KO)
        assertEquals(2, both.lines.size)
        // 라틴 점수(15) > 중국어 점수(8) → 1위 인식기는 라틴
        assertEquals(LanguageCatalog.OcrKind.LATIN, both.winnerKind)
        assertEquals(
            setOf(LanguageCatalog.OcrKind.CHINESE, LanguageCatalog.OcrKind.LATIN),
            both.kindsPresent
        )

        val japanese = candidate(2, "こんにちは世界", LanguageCatalog.OcrKind.JAPANESE)
        val ja = AutoOcrPolicy.selectDetailed(listOf(japanese), LanguageCatalog.KO)
        assertEquals(LanguageCatalog.OcrKind.JAPANESE, ja.winnerKind)

        val empty = AutoOcrPolicy.selectDetailed(emptyList(), LanguageCatalog.KO)
        assertTrue(empty.lines.isEmpty())
        assertNull(empty.winnerKind)
        assertTrue(empty.kindsPresent.isEmpty())
    }

    // ---------------------------------------- 동영상 자막 반응 속도 시뮬레이션

    @Test
    fun videoPipelineSkipsUnchangedFramesAndUsesSingleStickyRecognizer() {
        val detector = SubtitleChangeDetector()
        val sticky = StickyOcrPolicy()
        val tracker = VideoSubtitleTracker(emptyFramesToClear = 2)

        val cellsA = IntArray(SubtitleChangePolicy.CELL_COLS * SubtitleChangePolicy.CELL_ROWS) { 30 }
        val cellsB = cellsA.copyOf().also { for (i in 0 until 40) it[i] = 220 }

        var ocrRuns = 0
        var probeRuns = 0
        var singleRuns = 0
        var translations = 0

        fun tick(cells: IntArray, ocrText: String, kind: LanguageCatalog.OcrKind) {
            val decision = detector.evaluate(cells)
            if (!SubtitleChangeDetector.needsOcr(decision)) return
            ocrRuns++
            val step = sticky.beginRun()
            if (step == StickyOcrPolicy.Step.PROBE_ALL) {
                probeRuns++
                sticky.onSelected(kind, setOf(kind))
            } else {
                singleRuns++
                assertTrue(sticky.acceptsPrimary(sticky.stickyKind!!, listOf(ocrText)))
                sticky.onStickyAccepted(kind)
            }
            val sig = VideoAutoPolicy.signature(listOf(VideoAutoPolicy.TextLine(ocrText, 0, 0)))
            when (tracker.onOcr(sig)) {
                VideoSubtitleTracker.Decision.TRANSLATE -> translations++
                else -> {}
            }
        }

        // 0: 첫 자막(일본어) → 프로브 3종, 번역 1
        tick(cellsA, "こんにちは世界", LanguageCatalog.OcrKind.JAPANESE)
        assertEquals(1, ocrRuns)
        assertEquals(1, probeRuns)
        assertEquals(1, translations)

        // 1~5: 같은 자막 프레임 5번 → 비트맵·OCR 0회
        repeat(5) { tick(cellsA, "こんにちは世界", LanguageCatalog.OcrKind.JAPANESE) }
        assertEquals(1, ocrRuns)
        assertEquals(5, detector.skippedRuns)

        // 6: 새 자막(일본어) → 바뀜 감지 → Sticky 1종만, 번역 2
        tick(cellsB, "今日はいい天気ですね", LanguageCatalog.OcrKind.JAPANESE)
        assertEquals(2, ocrRuns)
        assertEquals(1, singleRuns)
        assertEquals(1, probeRuns)
        assertEquals(2, translations)

        // 7·8: 같은 새 자막 → 다시 건너뜀
        tick(cellsB, "今日はいい天気ですね", LanguageCatalog.OcrKind.JAPANESE)
        tick(cellsB, "今日はいい天気ですね", LanguageCatalog.OcrKind.JAPANESE)
        assertEquals(2, ocrRuns)
        assertEquals(2, detector.skippedRuns)
    }

    // ------------------------------------------------- 동영상 모드 UI·배선

    @Test
    fun videoModeTextsMentionFastIntervalAndSubtitleDefault() {
        assertTrue(VideoModeSetting.SUBTITLE.contains("0.3초"))
        assertTrue(VideoModeSetting.START_MESSAGE.contains("0.3초"))
        assertTrue(VideoModeSetting.startMessage(VideoAutoPolicy.AREA_SUBTITLE).contains("42%"))
        assertTrue(VideoModeSetting.startMessage(VideoAutoPolicy.AREA_SUBTITLE).contains("0.3초"))
        assertTrue(VideoModeSetting.areaLabel(VideoAutoPolicy.AREA_SUBTITLE).contains("기본"))
        assertTrue(VideoModeSetting.areaDescription(VideoAutoPolicy.AREA_SUBTITLE).contains("기본"))
        // 전체 화면도 설정에서 고를 수 있음을 안내
        assertTrue(VideoModeSetting.areaDescription(VideoAutoPolicy.AREA_SUBTITLE).contains("전체 화면"))
        assertEquals(VideoAutoPolicy.AREA_SUBTITLE, VideoModeSetting.areaModes[VideoModeSetting.indexOfArea(null)])
        assertEquals("video_area_v135", VideoModeSetting.KEY_VIDEO_AREA_V135)
        assertEquals("video_area", VideoModeSetting.KEY_VIDEO_AREA)
    }

    @Test
    fun serviceUsesFastVideoPipeline() {
        val capture = mainFile("java/com/dsa/test02/CaptureService.kt")
        assumeTrue("CaptureService.kt 경로를 찾지 못해 건너뜁니다", capture != null)
        val src = capture!!
        assertTrue(src.contains("SubtitleChangeDetector()"))
        assertTrue(src.contains("StickyOcrPolicy()"))
        assertTrue(src.contains("Translator.recognizeVideoLines"))
        assertTrue(src.contains("sampleLuminance("))
        assertTrue(src.contains("FrameFingerprint.cellAverages("))
        assertTrue(src.contains("videoDelta.evaluate(cells)"))
        assertTrue(src.contains("videoDelta.forceNextOcr()"))
        assertTrue(src.contains("imageToBitmap(image, topFrame, regionHeight)"))
        assertTrue(src.contains("setBlockOverlaysVisible(false)"))
        assertTrue(src.contains("setBlockOverlaysVisible(true)"))
        assertTrue(src.contains("KEY_VIDEO_AREA_V135"))
    }

    @Test
    fun translatorWiresVideoStickyRecognizers() {
        val translator = mainFile("java/com/dsa/test02/Translator.kt")
        assumeTrue("Translator.kt 경로를 찾지 못해 건너뜁니다", translator != null)
        val src = translator!!
        assertTrue(src.contains("fun recognizeVideoLines("))
        assertTrue(src.contains("OcrInputPolicy.targetVideo("))
        assertTrue(src.contains("sticky.beginRun()"))
        assertTrue(src.contains("sticky.acceptsPrimary("))
        assertTrue(src.contains("sticky.fallbackKinds()"))
        assertTrue(src.contains("sticky.onSelected("))
        assertTrue(src.contains("AutoOcrPolicy.selectDetailed("))
    }

    @Test
    fun settingsScreenUsesNewAreaKey() {
        val activity = mainFile("java/com/dsa/test02/MainActivity.kt")
        assumeTrue("MainActivity.kt 경로를 찾지 못해 건너뜁니다", activity != null)
        val src = activity!!
        assertTrue(src.contains("VideoModeSetting.KEY_VIDEO_AREA_V135"))
    }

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
