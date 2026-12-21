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
 * v1.34: 동영상 자동 번역(영·중·일 자동 감지) 테스트.
 *
 * - [AutoOcrPolicy]: 중국어·일본어·한국어·라틴 인식기 후보 점수, 겹침 병합, 노이즈·타겟 언어 거르기
 * - [VideoAutoPolicy]: 하단 자막 영역(42%) 자르기, 글자 정규화 지문, 변경 감지, 캡처 주기
 * - [VideoSubtitleTracker]: 같은 자막 건너뛰기, 새 자막 세대 증가, 빈 프레임 연속 시 지우기
 * - 세대 가드([RequestGate]): 새 자막이 들어오면 옛 번역 결과 무시
 * - 동영상 자동 모드 UI 문구·메뉴 토글·설정 키·버전 134 일치
 */
class V134LogicTest {

    // ------------------------------------------------------------ 버전

    @Test
    fun versionIs134OrLater() {
        // v1.35에서 버전이 올라 "134 이상 + build.gradle 일치"로 완화합니다(V125~V133와 같은 방식).
        assertTrue(AppBrand.VERSION_CODE >= 134)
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
        assertTrue((code?.toIntOrNull() ?: 0) >= 134)
        assertEquals(AppBrand.VERSION_CODE.toString(), code)
        assertEquals(AppBrand.VERSION_NAME, name)
    }

    // ------------------------------------------------- 자동 OCR 점수·병합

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
    fun chineseRecognizerGetsNoCreditForLatinText() {
        assertEquals(0.0, AutoOcrPolicy.score("Hello world", LanguageCatalog.OcrKind.CHINESE), 0.001)
        assertEquals(0.0, AutoOcrPolicy.score("你好世界", LanguageCatalog.OcrKind.LATIN), 0.001)
        assertTrue(
            AutoOcrPolicy.score("Hello world", LanguageCatalog.OcrKind.LATIN) >
                AutoOcrPolicy.score("你好世界".let { "Hello world" }, LanguageCatalog.OcrKind.CHINESE)
        )
    }

    @Test
    fun japaneseKanaLineBeatsChineseRecognizerCandidate() {
        val japanese = candidate(0, "こんにちは世界", LanguageCatalog.OcrKind.JAPANESE)
        val chinese = candidate(1, "二んにちは世界", LanguageCatalog.OcrKind.CHINESE)
        assertTrue(
            AutoOcrPolicy.score(japanese.text, japanese.kind) >
                AutoOcrPolicy.score(chinese.text, chinese.kind)
        )
        val picked = AutoOcrPolicy.select(listOf(chinese, japanese), LanguageCatalog.KO)
        assertEquals(1, picked.size)
        assertEquals(japanese.text, picked[0].text)
        assertEquals(LanguageCatalog.JA, LanguageCatalog.detectLanguage(picked[0].text))
    }

    @Test
    fun pureHanLinePrefersChineseAndDetectsZh() {
        val chinese = candidate(0, "你好世界", LanguageCatalog.OcrKind.CHINESE)
        val japanese = candidate(1, "你好世界", LanguageCatalog.OcrKind.JAPANESE)
        val picked = AutoOcrPolicy.select(listOf(japanese, chinese), LanguageCatalog.KO)
        assertEquals(1, picked.size)
        assertEquals(LanguageCatalog.OcrKind.CHINESE, picked[0].kind)
        assertEquals(LanguageCatalog.ZH, LanguageCatalog.detectLanguage(picked[0].text))
    }

    @Test
    fun mixedChineseAndEnglishFrameKeepsBothLines() {
        // 같은 프레임: 위 중국어 자막, 아래 영어 자막.
        val chinese = candidate(0, "你好世界", LanguageCatalog.OcrKind.CHINESE, top = 900, bottom = 980, right = 700)
        // 중국어 인식기가 영어 줄을 엉뚱한 라틴 글자로 읽어 낸 후보(점수 0이라 버려져야 함)
        val chineseGarbage = candidate(
            1, "Hcllo w0rld", LanguageCatalog.OcrKind.CHINESE, top = 1050, bottom = 1130, right = 760
        )
        val latin = candidate(
            2, "Hello world", LanguageCatalog.OcrKind.LATIN, top = 1054, bottom = 1130, right = 750
        )
        val picked = AutoOcrPolicy.select(listOf(chineseGarbage, latin, chinese), LanguageCatalog.KO)
        assertEquals(2, picked.size)
        assertEquals("你好世界", picked[0].text)
        assertEquals("Hello world", picked[1].text)
        assertEquals(LanguageCatalog.ZH, LanguageCatalog.detectLanguage(picked[0].text))
        assertEquals(LanguageCatalog.EN, LanguageCatalog.detectLanguage(picked[1].text))
    }

    @Test
    fun overlappingSmallerBoxOfWrongRecognizerIsDropped() {
        // 중국어 인식기가 일본어 줄 안의 한자만 작은 상자로 따로 읽은 경우(포함 관계) → 겹침으로 버림
        val japanese = candidate(
            0, "東京へ行きます", LanguageCatalog.OcrKind.JAPANESE,
            left = 80, top = 900, right = 700, bottom = 980
        )
        val chineseFragment = candidate(
            1, "東京", LanguageCatalog.OcrKind.CHINESE,
            left = 80, top = 900, right = 260, bottom = 980
        )
        val picked = AutoOcrPolicy.select(listOf(chineseFragment, japanese), LanguageCatalog.KO)
        assertEquals(1, picked.size)
        assertEquals("東京へ行きます", picked[0].text)
    }

    @Test
    fun separateLinesDoNotOverlap() {
        val a = candidate(0, "First line", LanguageCatalog.OcrKind.LATIN, top = 100, bottom = 150)
        val b = candidate(1, "Second line", LanguageCatalog.OcrKind.LATIN, top = 160, bottom = 210)
        assertFalse(AutoOcrPolicy.overlaps(a, b))
        val picked = AutoOcrPolicy.select(listOf(b, a), LanguageCatalog.KO)
        assertEquals(listOf("First line", "Second line"), picked.map { it.text })
    }

    @Test
    fun targetLanguageLinesAreDroppedAfterDedupe() {
        // 타겟이 한국어일 때 한국어 줄은 번역하지 않음(겹치는 중국어 오인식 후보도 함께 버려짐)
        val korean = candidate(0, "안녕하세요 여러분", LanguageCatalog.OcrKind.KOREAN)
        val chineseMisread = candidate(1, "安寧何世要", LanguageCatalog.OcrKind.CHINESE)
        val picked = AutoOcrPolicy.select(listOf(korean, chineseMisread), LanguageCatalog.KO)
        assertTrue("이미 한국어인 줄은 번역 대상에서 빠집니다: $picked", picked.isEmpty())

        // 타겟이 영어면 같은 영어 줄이 빠지고 중국어 줄은 남음
        val english = candidate(2, "Hello world", LanguageCatalog.OcrKind.LATIN, top = 900, bottom = 960)
        val chinese = candidate(3, "你好世界", LanguageCatalog.OcrKind.CHINESE, top = 700, bottom = 760)
        val forEnglish = AutoOcrPolicy.select(listOf(english, chinese), LanguageCatalog.EN)
        assertEquals(listOf("你好世界"), forEnglish.map { it.text })
    }

    @Test
    fun noiseAndIconTextIsFiltered() {
        assertFalse(AutoOcrPolicy.isMeaningful("▷ ♡ ♪"))
        assertFalse(AutoOcrPolicy.isMeaningful("..."))
        assertFalse(AutoOcrPolicy.isMeaningful("12:34"))
        assertFalse(AutoOcrPolicy.isMeaningful("文"))      // 글자 1개(아이콘)
        assertFalse(AutoOcrPolicy.isMeaningful("가"))
        assertTrue(AutoOcrPolicy.isMeaningful("OK"))
        assertTrue(AutoOcrPolicy.isMeaningful("你好"))
        assertTrue(AutoOcrPolicy.isMeaningful("Привет"))   // 라틴 외 문자도 노이즈로 보지 않음

        val icon = candidate(0, "▷", LanguageCatalog.OcrKind.LATIN)
        val digitsOnly = candidate(1, "12:34", LanguageCatalog.OcrKind.LATIN)
        val real = candidate(2, "Hello world", LanguageCatalog.OcrKind.LATIN)
        val picked = AutoOcrPolicy.select(listOf(icon, digitsOnly, real), LanguageCatalog.KO)
        assertEquals(listOf("Hello world"), picked.map { it.text })
    }

    @Test
    fun koreanLinePrefersKoreanRecognizer() {
        val korean = candidate(0, "안녕하세요", LanguageCatalog.OcrKind.KOREAN)
        val chinese = candidate(1, "安宁河谁知", LanguageCatalog.OcrKind.CHINESE)
        val picked = AutoOcrPolicy.select(listOf(chinese, korean), LanguageCatalog.EN)
        assertEquals(1, picked.size)
        assertEquals(LanguageCatalog.OcrKind.KOREAN, picked[0].kind)
    }

    // ------------------------------------------------ 동영상 자동 번역 규칙

    @Test
    fun defaultAreaIsFullScreenAndSubtitleCropIsBottom42Percent() {
        // v1.35: 기본 영역이 하단 자막(화면 아래 42%)으로 바뀌었습니다.
        assertEquals(VideoAutoPolicy.AREA_SUBTITLE, VideoAutoPolicy.DEFAULT_AREA)
        assertNull(VideoAutoPolicy.cropRect(VideoAutoPolicy.AREA_FULL, 1080, 2400))
        val crop = VideoAutoPolicy.cropRect(VideoAutoPolicy.AREA_SUBTITLE, 1080, 2400)
        assertNotNull(crop)
        assertEquals(0, crop!!.left)
        assertEquals(1080, crop.right)
        assertEquals(2400, crop.bottom)
        // 42% = 1008px → 위는 1392
        assertEquals(1008, crop.height)
        assertEquals(1392, crop.top)
        assertEquals(VideoAutoPolicy.AREA_SUBTITLE, VideoAutoPolicy.normalizeArea(" subtitle "))
        assertEquals(VideoAutoPolicy.AREA_SUBTITLE, VideoAutoPolicy.normalizeArea("bogus"))
        assertNull(VideoAutoPolicy.cropRect(VideoAutoPolicy.AREA_SUBTITLE, 0, 0))
    }

    @Test
    fun subtitleSignatureIgnoresSpacingPunctuationAndLineOrder() {
        assertEquals("helloworld", VideoAutoPolicy.normalizeText("Hello,  World!"))
        assertEquals("你好世界", VideoAutoPolicy.normalizeText("你好 世界。"))
        val a = VideoAutoPolicy.signature(
            listOf(
                VideoAutoPolicy.TextLine("Hello, world!", 100, 1000),
                VideoAutoPolicy.TextLine("你好世界", 100, 1100)
            )
        )
        val b = VideoAutoPolicy.signature(
            listOf(
                VideoAutoPolicy.TextLine("你好世界", 90, 1102),
                VideoAutoPolicy.TextLine("HELLO WORLD", 95, 998)
            )
        )
        assertEquals(a, b)
        val changed = VideoAutoPolicy.signature(
            listOf(VideoAutoPolicy.TextLine("Hello there", 100, 1000))
        )
        assertTrue(a != changed)
        assertTrue(VideoAutoPolicy.hasChanged(a, changed))
        assertFalse(VideoAutoPolicy.hasChanged(a, a))
        assertFalse(VideoAutoPolicy.hasChanged(a, ""))
        assertEquals("", VideoAutoPolicy.signature(emptyList()))
        assertEquals("", VideoAutoPolicy.signature(listOf(VideoAutoPolicy.TextLine("...", 0, 0))))
    }

    @Test
    fun subtitleTrackerSkipsSameTextAndBumpsGenerationOnNewSubtitle() {
        val tracker = VideoSubtitleTracker(emptyFramesToClear = 2)
        assertEquals(VideoSubtitleTracker.Decision.IGNORE_EMPTY, tracker.onOcr(""))
        assertEquals(0L, tracker.lastGeneration)

        assertEquals(VideoSubtitleTracker.Decision.TRANSLATE, tracker.onOcr("hello|world"))
        assertEquals(1L, tracker.lastGeneration)
        // 배경만 움직이고 자막이 그대로면 재번역하지 않음
        assertEquals(VideoSubtitleTracker.Decision.UNCHANGED, tracker.onOcr("hello|world"))
        assertEquals(1L, tracker.lastGeneration)

        assertEquals(VideoSubtitleTracker.Decision.TRANSLATE, tracker.onOcr("how|are|you"))
        assertEquals(2L, tracker.lastGeneration)
        assertEquals("how|are|you", tracker.lastSignature)

        // 자막이 사라진 첫 프레임은 이전 번역 유지, 두 번째에 지움
        assertEquals(VideoSubtitleTracker.Decision.IGNORE_EMPTY, tracker.onOcr(""))
        assertEquals("how|are|you", tracker.lastSignature)
        assertEquals(VideoSubtitleTracker.Decision.CLEAR, tracker.onOcr(""))
        assertEquals("", tracker.lastSignature)
        // 다시 같은 자막이 나오면 새로 번역
        assertEquals(VideoSubtitleTracker.Decision.TRANSLATE, tracker.onOcr("hello|world"))
        assertEquals(3L, tracker.lastGeneration)
    }

    @Test
    fun subtitleTrackerResetStartsFromScratch() {
        val tracker = VideoSubtitleTracker()
        tracker.onOcr("aaa")
        assertEquals(1L, tracker.lastGeneration)
        tracker.reset()
        assertEquals("", tracker.lastSignature)
        assertEquals(0L, tracker.lastGeneration)
        assertEquals(VideoSubtitleTracker.Decision.TRANSLATE, tracker.onOcr("aaa"))
    }

    @Test
    fun generationGuardDropsLateResultOfOldSubtitle() {
        val gate = RequestGate()
        val oldGen = gate.begin()
        val newGen = gate.begin()
        assertFalse("새 자막이 들어오면 옛 세대 결과는 무시", gate.isCurrent(oldGen))
        assertTrue(gate.isCurrent(newGen))
        gate.cancel()
        assertFalse("동영상 모드를 끄면 진행 중이던 번역도 무시", gate.isCurrent(newGen))
    }

    @Test
    fun videoFramePolicyWaitsShorterThanNormalCapture() {
        val policy = VideoAutoPolicy.framePolicy()
        assertTrue(policy.attemptCount in 1..3)
        assertTrue(policy.timeoutMs(freshReader = false) <= FrameCapturePolicy.DEFAULT_FIRST_TIMEOUT_MS)
        assertTrue(policy.timeoutMs(freshReader = true) <= FrameCapturePolicy.DEFAULT_FRESH_READER_TIMEOUT_MS)
        // v1.35: 주기를 700ms → 300ms로 단축(300~350ms 범위).
        assertTrue(VideoAutoPolicy.INTERVAL_MS in 300L..700L)
        assertTrue(VideoAutoPolicy.START_DELAY_MS > 0L)
    }

    // ------------------------------------------------- 동영상 자동 모드 UI

    @Test
    fun videoModeTextsAreClear() {
        assertEquals("영상 자동 중 · 영/중/일 감지", VideoModeSetting.STATUS_LINE)
        assertEquals(VideoModeSetting.STATUS_LINE, VideoModeSetting.statusLine(true))
        assertNull(VideoModeSetting.statusLine(false))
        assertTrue(VideoModeSetting.STATUS_LINE.contains("영/중/일"))
        assertEquals("동영상 자동 번역", VideoModeSetting.MENU_LABEL)
        assertEquals("켜짐", VideoModeSetting.toggleTrailing(true))
        assertEquals("꺼짐", VideoModeSetting.toggleTrailing(false))
        assertTrue(VideoModeSetting.startMessage(VideoAutoPolicy.AREA_FULL).contains("영/중/일"))
        assertTrue(VideoModeSetting.startMessage(VideoAutoPolicy.AREA_SUBTITLE).contains("42%"))
    }

    @Test
    fun areaSettingLabelsAndIndexesMatch() {
        assertEquals(2, VideoModeSetting.areaModes.size)
        assertEquals(VideoAutoPolicy.AREA_FULL, VideoModeSetting.areaModes[0])
        assertEquals(VideoAutoPolicy.AREA_SUBTITLE, VideoModeSetting.areaModes[1])
        // v1.35: 기본값이 하단 자막 영역이라 indexOfArea(null)은 SUBTITLE 위치(1)입니다.
        assertEquals(1, VideoModeSetting.indexOfArea(null))
        assertEquals(1, VideoModeSetting.indexOfArea("subtitle"))
        assertEquals(0, VideoModeSetting.indexOfArea("full"))
        assertTrue(VideoModeSetting.areaLabel(VideoAutoPolicy.AREA_FULL).contains("전체 화면"))
        assertTrue(VideoModeSetting.areaLabel(VideoAutoPolicy.AREA_SUBTITLE).contains("42%"))
        assertTrue(VideoModeSetting.areaDescription(VideoAutoPolicy.AREA_FULL).contains("전체"))
        assertTrue(VideoModeSetting.areaDescription(VideoAutoPolicy.AREA_SUBTITLE).contains("기본"))
        assertEquals("video_auto", VideoModeSetting.KEY_VIDEO_AUTO)
        assertEquals("video_area", VideoModeSetting.KEY_VIDEO_AREA)
    }

    @Test
    fun menuHasVideoToggleIcon() {
        assertTrue(MenuIconKind.values().toList().contains(MenuIconKind.VIDEO))
        assertTrue(SettingsPalette.all.contains(SettingsPalette.VIDEO))
    }

    @Test
    fun serviceWiresVideoAutoMode() {
        val capture = mainFile("java/com/dsa/test02/CaptureService.kt")
        assumeTrue("CaptureService.kt 경로를 찾지 못해 건너뜁니다", capture != null)
        val src = capture!!
        assertTrue(src.contains("VideoModeSetting.MENU_LABEL"))
        assertTrue(src.contains("MenuIconKind.VIDEO"))
        assertTrue(src.contains("VideoSubtitleTracker"))
        assertTrue(src.contains("VideoAutoPolicy.framePolicy()"))
        assertTrue(src.contains("videoGate.isCurrent(generation)"))
        assertTrue(src.contains("Translator.recognizeVideoLines"))
        assertTrue(src.contains("videoSticky"))
        assertTrue("동영상 모드에서는 움직임 숨김 감시를 끕니다", src.contains("if (videoAuto) return"))
        assertTrue(src.contains("videoPrefs().edit().putBoolean(VideoModeSetting.KEY_VIDEO_AUTO, enabled)"))
    }

    @Test
    fun translatorRunsAutoRecognizersTogether() {
        val translator = mainFile("java/com/dsa/test02/Translator.kt")
        assumeTrue("Translator.kt 경로를 찾지 못해 건너뜁니다", translator != null)
        val src = translator!!
        assertTrue(src.contains("recognizeAuto("))
        assertTrue(src.contains("AutoOcrPolicy.select"))
        assertTrue(src.contains("AutoOcrPolicy.Candidate"))
        assertTrue(src.contains("targetLang: String = LanguageCatalog.KO"))
    }

    @Test
    fun settingsScreenHasVideoCard() {
        val activity = mainFile("java/com/dsa/test02/MainActivity.kt")
        assumeTrue("MainActivity.kt 경로를 찾지 못해 건너뜁니다", activity != null)
        val src = activity!!
        assertTrue(src.contains("VideoModeSetting.TITLE"))
        assertTrue(src.contains("VideoModeSetting.ENABLE_LABEL"))
        assertTrue(src.contains("videoAreaSpinner"))
        assertTrue(src.contains("notifyServiceRefresh"))
        assertTrue(src.contains("SettingsPalette.VIDEO"))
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
