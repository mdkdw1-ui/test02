package com.dsa.test02

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * v1.36: 대규모 업그레이드 테스트.
 *
 * - 버전 136 일치
 * - [LanguageCatalog] 다국어 확장(스페인어·프랑스어 등) + 엔진별 코드 + 문자권 감지
 * - [OverlayAppearance]/[OverlayAppearancePolicy]/[OverlayThemes] 테마·불투명도·글자 배율·명암비
 * - [AutoRegionPolicy]/[RegionFraction] 커스텀 드래그 영역 변환·저장·복원·cropRect
 * - [MemoBook] 단어장·메모 추가/중복/용량/검색/삭제/JSON 직렬화
 * - [TranslationHistory] 검색·필터+검색·검색 전체 복사
 * - [SpeechTextPolicy] TTS 글자 정리·로케일·문구
 * - [BubbleDockPolicy] 가장자리 도킹·접기·펴기
 * - 설정/서비스 배선(소스 검사)과 UI 문구
 */
class V136LogicTest {

    // ------------------------------------------------------------ 버전

    @Test
    fun versionIs136() {
        // v1.37에서 버전이 올라 "136 이상 + build.gradle 일치"로 완화합니다(V125~V135와 같은 방식).
        assertTrue(AppBrand.VERSION_CODE >= 136)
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
        assertTrue((code?.toIntOrNull() ?: 0) >= 136)
        assertEquals(AppBrand.VERSION_CODE.toString(), code)
        assertEquals(AppBrand.VERSION_NAME, name)
    }

    @Test
    fun versionNamingStaysConsistent() {
        assertEquals("1." + (AppBrand.VERSION_CODE - 100), AppBrand.VERSION_NAME)
        assertEquals(AppBrand.NAME, AppBrand.NOTIFICATION_TITLE)
        assertEquals(AppBrand.NAME, AppBrand.HEADER_TITLE)
    }

    // ------------------------------------------------------------ 다국어 확장

    @Test
    fun sourceAndTargetListsCoverMajorLanguages() {
        val sources = LanguageCatalog.sourceCodes
        for (code in listOf("auto", "zh", "en", "ja", "ko", "es", "fr", "de", "it", "pt", "vi", "id", "tr", "nl", "pl")) {
            assertTrue("원문 목록에 $code 가 있어야 합니다", code in sources)
        }
        val targets = LanguageCatalog.targetCodes
        for (code in listOf("ko", "en", "ja", "zh", "es", "fr", "de", "it", "pt", "ru", "vi", "th", "id", "ar", "hi", "tr", "nl", "pl")) {
            assertTrue("대상 목록에 $code 가 있어야 합니다", code in targets)
        }
        assertTrue("대상 언어는 18개 이상", targets.size >= 18)
        assertEquals(LanguageCatalog.KO, targets.first())
        assertEquals(LanguageCatalog.AUTO, sources.first())
        assertEquals(LanguageCatalog.allCodes.toSet().size, LanguageCatalog.allCodes.size)
    }

    @Test
    fun newLanguageDisplayNamesAreKorean() {
        val names = mapOf(
            "es" to "스페인어", "fr" to "프랑스어", "de" to "독일어", "it" to "이탈리아어",
            "pt" to "포르투갈어", "ru" to "러시아어", "vi" to "베트남어", "th" to "태국어",
            "id" to "인도네시아어", "ar" to "아랍어", "hi" to "힌디어", "tr" to "튀르키예어",
            "nl" to "네덜란드어", "pl" to "폴란드어"
        )
        for ((code, name) in names) {
            assertEquals(name, LanguageCatalog.displayName(code))
        }
        assertEquals("자동 감지", LanguageCatalog.displayName("auto"))
        assertEquals("한국어", LanguageCatalog.displayName("ko"))
    }

    @Test
    fun normalizesExpandedLanguageAliasesAndKeepsUnknownFallback() {
        assertEquals(LanguageCatalog.ES, LanguageCatalog.normalizeSource("es-ES"))
        assertEquals(LanguageCatalog.ES, LanguageCatalog.normalizeSource("SPANISH"))
        assertEquals(LanguageCatalog.PT, LanguageCatalog.normalizeSource("pt-BR"))
        assertEquals(LanguageCatalog.ID, LanguageCatalog.normalizeSource("in"))
        assertEquals(LanguageCatalog.FR, LanguageCatalog.normalizeSource("fre"))
        assertEquals(LanguageCatalog.DE, LanguageCatalog.normalizeSource("ger"))
        assertEquals(LanguageCatalog.RU, LanguageCatalog.normalizeSource("rus"))
        assertEquals(LanguageCatalog.AUTO, LanguageCatalog.normalizeSource("nonsense"))
        assertEquals(LanguageCatalog.ES, LanguageCatalog.normalizeTarget("es"))
        assertEquals(LanguageCatalog.RU, LanguageCatalog.normalizeTarget("ru"))
        assertEquals(LanguageCatalog.AR, LanguageCatalog.normalizeTarget("ar"))
        assertEquals(LanguageCatalog.KO, LanguageCatalog.normalizeTarget("bogus"))
    }

    @Test
    fun expandedSourceLanguagesUseLatinOcr() {
        for (code in listOf("es", "fr", "de", "it", "pt", "vi", "id", "tr", "nl", "pl")) {
            assertEquals("$code 는 라틴 인식기", LanguageCatalog.OcrKind.LATIN, LanguageCatalog.ocrKind(code))
        }
        assertEquals(LanguageCatalog.OcrKind.CHINESE, LanguageCatalog.ocrKind("zh"))
        assertEquals(LanguageCatalog.OcrKind.JAPANESE, LanguageCatalog.ocrKind("ja"))
        assertEquals(LanguageCatalog.OcrKind.KOREAN, LanguageCatalog.ocrKind("ko"))
        assertEquals(LanguageCatalog.OcrKind.AUTO, LanguageCatalog.ocrKind("auto"))
    }

    @Test
    fun engineLanguageCodesCoverExpandedLanguages() {
        assertEquals("es|ko", LanguageCatalog.myMemoryPair("es", "ko"))
        assertEquals("fr", LanguageCatalog.googleCode("fr"))
        assertEquals("zh-CN", LanguageCatalog.googleCode("zh"))
        assertEquals("spa", LanguageCatalog.baiduCode("es"))
        assertEquals("fra", LanguageCatalog.baiduCode("fr"))
        assertEquals("jp", LanguageCatalog.baiduCode("ja"))
        assertEquals("es", LanguageCatalog.mlKitTag("es"))
        assertEquals("ar", LanguageCatalog.mlKitTag("ar"))
        assertEquals("", LanguageCatalog.mlKitTag("auto"))
        // Edge
        assertEquals("es", EdgeTranslation.code("es"))
        assertEquals("zh-Hans", EdgeTranslation.code("zh"))
        assertEquals("", EdgeTranslation.code("auto"))
        val url = EdgeTranslation.buildUrl("", LanguageCatalog.ES, LanguageCatalog.FR)
        assertTrue(url.contains("from=es"))
        assertTrue(url.contains("to=fr"))
    }

    @Test
    fun detectsExpandedScripts() {
        assertEquals(LanguageCatalog.RU, LanguageCatalog.detectLanguage("Привет мир"))
        assertEquals(LanguageCatalog.TH, LanguageCatalog.detectLanguage("สวัสดีครับ"))
        assertEquals(LanguageCatalog.AR, LanguageCatalog.detectLanguage("مرحبا بالعالم"))
        assertEquals(LanguageCatalog.HI, LanguageCatalog.detectLanguage("नमस्ते दुनिया"))
        // 기존 규칙 보존
        assertEquals(LanguageCatalog.ZH, LanguageCatalog.detectLanguage("你好 hello"))
        assertEquals(LanguageCatalog.EN, LanguageCatalog.detectLanguage("hello world"))
        assertEquals(LanguageCatalog.KO, LanguageCatalog.detectLanguage("안녕하세요"))
    }

    @Test
    fun downloadLanguagesWorkWithExpandedLanguages() {
        assertEquals(listOf("es", "ko"), LanguageCatalog.requiredDownloadLanguages("es", "ko"))
        assertEquals(listOf("ko"), LanguageCatalog.requiredDownloadLanguages("en", "ko"))
        assertEquals(listOf("zh", "ko"), LanguageCatalog.requiredDownloadLanguages("zh", "ko"))
        val auto = LanguageCatalog.requiredDownloadLanguages("auto", "ko")
        assertTrue(auto.containsAll(listOf("zh", "ja", "ko")))
        assertFalse(auto.contains("en"))
    }

    @Test
    fun sampleTextsAndEnglishNamesExistForAllLanguages() {
        for (code in LanguageCatalog.allCodes) {
            if (code == LanguageCatalog.AUTO) continue
            assertTrue("$code 샘플 문장이 비어 있습니다", LanguageCatalog.sampleText(code).isNotBlank())
            assertTrue("$code 영어 이름이 비어 있습니다", LanguageCatalog.englishName(code).isNotBlank())
        }
        assertEquals("Spanish", AiTranslation.languageName("es"))
        assertEquals("Korean", AiTranslation.languageName("auto"))
        val instruction = AiTranslation.instruction("fr", "ko")
        assertTrue(instruction.contains("French"))
        assertTrue(instruction.contains("Korean"))
    }

    // ------------------------------------------------------------ 외형 설정

    @Test
    fun appearanceDefaultsAndClamping() {
        val a = OverlayAppearance()
        assertEquals(OverlayThemes.GLASS, a.theme)
        assertEquals(100, a.bgOpacity)
        assertEquals(100, a.fontScale)
        assertFalse(a.bilingual)
        assertFalse(a.autoSpeak)
        assertEquals(60, OverlayAppearancePolicy.clampOpacity(5))
        assertEquals(100, OverlayAppearancePolicy.clampOpacity(180))
        assertEquals(85, OverlayAppearancePolicy.clampOpacity(85))
        assertEquals(80, OverlayAppearancePolicy.clampFontScale(10))
        assertEquals(140, OverlayAppearancePolicy.clampFontScale(999))
        assertEquals(120, OverlayAppearancePolicy.clampFontScale(120))
        val normalized = OverlayAppearance(theme = "bogus", bgOpacity = 20, fontScale = 500).normalized()
        assertEquals(OverlayThemes.GLASS, normalized.theme)
        assertEquals(60, normalized.bgOpacity)
        assertEquals(140, normalized.fontScale)
    }

    @Test
    fun opacityMapsToAlphaAndKeepsRgb() {
        assertEquals(0xFF, OverlayAppearancePolicy.alphaForOpacity(100))
        assertEquals(0xCC, OverlayAppearancePolicy.alphaForOpacity(80))
        assertEquals(0x99, OverlayAppearancePolicy.alphaForOpacity(60))
        val base = 0xFF123456.toInt()
        val dim = OverlayAppearancePolicy.withOpacity(base, 80)
        assertEquals(0xCC, (dim ushr 24) and 0xFF)
        assertEquals(base and 0x00FFFFFF, dim and 0x00FFFFFF)
        assertEquals(1.2f, OverlayAppearancePolicy.fontScaleFactor(120), 0.001f)
        assertEquals(0.8f, OverlayAppearancePolicy.fontScaleFactor(80), 0.001f)
    }

    @Test
    fun themesHaveDistinctNamesAndReadableContrast() {
        val themes = OverlayThemes.all
        assertEquals(5, themes.size)
        val names = themes.map { OverlayThemes.displayName(it) }.toSet()
        assertEquals(themes.size, names.size)
        assertEquals(OverlayThemes.GLASS, OverlayThemes.normalize("nope"))
        for (theme in themes) {
            val palette = OverlayThemes.palette(theme)
            assertNotEquals("$theme 위아래 그라데이션이 같습니다", palette.top, palette.bottom)
            val ratio = OverlayAppearancePolicy.contrastRatio(theme)
            assertTrue("$theme 글자 명암비 $ratio >= 4.5", ratio >= 4.5)
        }
        // 라이트 테마는 어두운 글자, 다크 테마는 밝은 글자
        val lightText = BlockOverlayStyle.relativeLuminance(OverlayThemes.palette(OverlayThemes.LIGHT).text)
        val darkText = BlockOverlayStyle.relativeLuminance(OverlayThemes.palette(OverlayThemes.GLASS).text)
        assertTrue(lightText < 0.1)
        assertTrue(darkText > 0.8)
    }

    @Test
    fun cardColorsApplyOpacityToThemeGradient() {
        val full = OverlayAppearancePolicy.cardColors(OverlayThemes.GLASS, 100)
        val dim = OverlayAppearancePolicy.cardColors(OverlayThemes.GLASS, 80)
        assertEquals(0xFF, (full.top ushr 24) and 0xFF)
        assertEquals(0xCC, (dim.top ushr 24) and 0xFF)
        assertEquals(0xCC, (dim.bottom ushr 24) and 0xFF)
        assertEquals(full.top and 0x00FFFFFF, dim.top and 0x00FFFFFF)
        assertEquals(full.bottom and 0x00FFFFFF, dim.bottom and 0x00FFFFFF)
        assertEquals(full.border, dim.border)
    }

    @Test
    fun appearanceSignatureChangesWithRenderingFields() {
        val base = OverlayAppearance()
        assertNotEquals(base.signature(), base.copy(theme = OverlayThemes.OCEAN).signature())
        assertNotEquals(base.signature(), base.copy(bgOpacity = 80).signature())
        assertNotEquals(base.signature(), base.copy(fontScale = 120).signature())
        assertNotEquals(base.signature(), base.copy(bilingual = true).signature())
        // 자동 읽기는 그리기와 무관하므로 서명이 같습니다.
        assertEquals(base.signature(), base.copy(autoSpeak = true).signature())
        assertEquals(base.signature(), base.copy(bgOpacity = 500).normalized().signature())
    }

    @Test
    fun appearanceOptionsAndLabelsAreUserFriendly() {
        assertEquals(listOf(100, 90, 80, 70, 60), OverlayAppearancePolicy.opacityOptions)
        assertEquals(listOf(80, 100, 120, 140), OverlayAppearancePolicy.fontScaleOptions)
        assertTrue(OverlayAppearancePolicy.opacityLabel(100).contains("100%"))
        assertTrue(OverlayAppearancePolicy.opacityLabel(80).contains("80%"))
        assertTrue(OverlayAppearancePolicy.fontScaleLabel(120).contains("120%"))
        val summary = OverlayAppearancePolicy.summary(
            OverlayAppearance(theme = OverlayThemes.OCEAN, bgOpacity = 90, fontScale = 120, bilingual = true)
        )
        assertTrue(summary.contains("오션 블루"))
        assertTrue(summary.contains("90%"))
        assertTrue(summary.contains("120%"))
        assertTrue(summary.contains("원문 함께"))
        assertEquals("overlay_theme", AppearanceStore.KEY_THEME)
        assertEquals("overlay_bg_opacity", AppearanceStore.KEY_OPACITY)
        assertEquals("overlay_font_scale", AppearanceStore.KEY_FONT_SCALE)
        assertEquals("overlay_bilingual", AppearanceStore.KEY_BILINGUAL)
        assertEquals("tts_auto_speak", AppearanceStore.KEY_AUTO_SPEAK)
    }

    @Test
    fun appearanceSettingLabelsMatchPolicy() {
        assertEquals(OverlayThemes.all, AppearanceSetting.themes)
        assertEquals(OverlayAppearancePolicy.opacityOptions, AppearanceSetting.opacityOptions)
        assertEquals(OverlayAppearancePolicy.fontScaleOptions, AppearanceSetting.fontScaleOptions)
        assertTrue(AppearanceSetting.TITLE.contains("외형"))
        assertTrue(AppearanceSetting.BILINGUAL_LABEL.contains("원문"))
        assertTrue(AppearanceSetting.AUTO_SPEAK_LABEL.contains("읽어주기"))
        assertEquals(2, AppearanceSetting.indexOfTheme(OverlayThemes.OCEAN))
        assertEquals(0, AppearanceSetting.indexOfTheme("bogus"))
        assertEquals(0, AppearanceSetting.indexOfOpacity(100))
        assertEquals(0, AppearanceSetting.indexOfOpacity(95))
        assertEquals(2, AppearanceSetting.indexOfFontScale(120))
        assertEquals(1, AppearanceSetting.indexOfFontScale(110))
        val description = AppearanceSetting.description(OverlayAppearance())
        assertTrue(description.contains("글래스 네이비"))
        assertTrue(description.contains("100%"))
    }

    // ------------------------------------------------------ 커스텀 드래그 영역

    @Test
    fun regionFractionFromScreenRectAndBack() {
        val fraction = AutoRegionPolicy.fromScreenRect(108, 240, 540, 960, 1080, 2400)
        assertEquals(0.1f, fraction.left, 0.001f)
        assertEquals(0.1f, fraction.top, 0.001f)
        assertEquals(0.5f, fraction.right, 0.001f)
        assertEquals(0.4f, fraction.bottom, 0.001f)
        val box = fraction.toBox(1080, 2400)
        assertEquals(108, box.left)
        assertEquals(240, box.top)
        assertEquals(540, box.right)
        assertEquals(960, box.bottom)
        assertEquals(432, box.width)
        assertEquals(720, box.height)
    }

    @Test
    fun regionFractionNormalizesReversedAndOutOfRange() {
        val fixed = RegionFraction(0.8f, -0.2f, 0.2f, 1.4f).normalized()
        assertEquals(0.2f, fixed.left, 0.0001f)
        assertEquals(0f, fixed.top, 0.0001f)
        assertEquals(0.8f, fixed.right, 0.0001f)
        assertEquals(1f, fixed.bottom, 0.0001f)
        assertTrue(fixed.isValid())
        assertFalse(RegionFraction(0.1f, 0.1f, 0.12f, 0.5f).isValid())
        assertFalse(RegionFraction(0.5f, 0.5f, 0.5f, 0.5f).isValid())
        val box = RegionFraction(0.25f, 0.25f, 0.75f, 0.75f).toBox(1000, 2000)
        assertEquals(250, box.left)
        assertEquals(500, box.top)
        assertEquals(750, box.right)
        assertEquals(1500, box.bottom)
    }

    @Test
    fun regionFractionFormatParseRoundTrip() {
        val region = RegionFraction(0.125f, 0.25f, 0.625f, 0.75f)
        val text = AutoRegionPolicy.format(region)
        val parsed = AutoRegionPolicy.parse(text)
        assertNotNull(parsed)
        assertEquals(region.left, parsed!!.left, 0.0002f)
        assertEquals(region.top, parsed.top, 0.0002f)
        assertEquals(region.right, parsed.right, 0.0002f)
        assertEquals(region.bottom, parsed.bottom, 0.0002f)
        assertEquals(AutoRegionPolicy.format(parsed), AutoRegionPolicy.format(region))
    }

    @Test
    fun regionParseRejectsBrokenOrTinyValues() {
        assertNull(AutoRegionPolicy.parse(null))
        assertNull(AutoRegionPolicy.parse(""))
        assertNull(AutoRegionPolicy.parse("0.1,0.2,0.3"))
        assertNull(AutoRegionPolicy.parse("a,b,c,d"))
        assertNull(AutoRegionPolicy.parse("0.5,0.5,0.5,0.5"))
        assertNull(AutoRegionPolicy.parse("0.1,0.1,0.11,0.5"))
        val clamped = AutoRegionPolicy.parse(" -0.5 , 0.2 , 1.5 , 2 ")
        assertNotNull(clamped)
        assertTrue(clamped!!.isValid())
        assertEquals(0f, clamped.left, 0.0001f)
        assertEquals(1f, clamped.right, 0.0001f)
        assertEquals(1f, clamped.bottom, 0.0001f)
    }

    @Test
    fun regionDescriptionShowsSizeAndOriginPercent() {
        val text = RegionFraction(0.3f, 0.5f, 0.7f, 0.75f).describe()
        assertTrue(text.contains("가로 40%"))
        assertTrue(text.contains("세로 25%"))
        assertTrue(text.contains("왼쪽 30%"))
        assertTrue(text.contains("위 50%"))
    }

    @Test
    fun cropRectChoosesAreaPerModeIncludingCustom() {
        assertNull(AutoRegionPolicy.cropRect(VideoAutoPolicy.AREA_FULL, 1080, 2400, null))
        val subtitle = AutoRegionPolicy.cropRect(VideoAutoPolicy.AREA_SUBTITLE, 1080, 2400, null)
        assertNotNull(subtitle)
        assertEquals(1392, subtitle!!.top)
        assertEquals(1008, subtitle.height)
        val custom = AutoRegionPolicy.cropRect(
            VideoAutoPolicy.AREA_CUSTOM, 1080, 2400, RegionFraction(0.25f, 0.1f, 0.75f, 0.3f)
        )
        assertNotNull(custom)
        assertEquals(270, custom!!.left)
        assertEquals(240, custom.top)
        assertEquals(810, custom.right)
        assertEquals(720, custom.bottom)
        // 지정 영역이 없으면 하단 자막으로 안전 폴백
        val fallback = AutoRegionPolicy.cropRect(VideoAutoPolicy.AREA_CUSTOM, 1080, 2400, null)
        assertNotNull(fallback)
        assertEquals(1392, fallback!!.top)
    }

    @Test
    fun customAreaModeIntegratesWithVideoAndOcrPolicies() {
        assertEquals(VideoAutoPolicy.AREA_CUSTOM, VideoAutoPolicy.normalizeArea("custom"))
        assertEquals(2, VideoAutoPolicy.areaModes.size)
        assertEquals(VideoAutoPolicy.AREA_FULL, VideoAutoPolicy.areaModes[0])
        assertEquals(VideoAutoPolicy.AREA_SUBTITLE, VideoAutoPolicy.areaModes[1])
        assertEquals(VideoAutoPolicy.AREA_SUBTITLE, VideoAutoPolicy.DEFAULT_AREA)
        // custom 은 전체 화면과 같은 OCR 상한(1440px)을 씁니다.
        val scaled = OcrInputPolicy.targetVideo(2400, 1080, VideoAutoPolicy.AREA_CUSTOM)
        assertTrue(scaled.isScaled)
        assertEquals(1440, scaled.width)
        assertTrue(AutoRegionPolicy.STATUS_LINE.contains("지정 영역"))
        assertTrue(AutoRegionPolicy.STATUS_LINE.contains("0.3초"))
        assertEquals(AutoRegionPolicy.MENU_TRAILING_IDLE, AutoRegionPolicy.trailing(false))
        assertEquals(AutoRegionPolicy.MENU_TRAILING_ON, AutoRegionPolicy.trailing(true))
        val start = AutoRegionPolicy.startMessage(RegionFraction(0f, 0f, 1f, 0.5f))
        assertTrue(start.contains("0.3초"))
        assertTrue(start.contains("50%"))
        assertEquals(AutoRegionPolicy.START_MESSAGE, AutoRegionPolicy.startMessage(null))
        assertEquals("custom_region_v136", AutoRegionPolicy.KEY_CUSTOM_REGION)
        assertEquals("지정 영역 자동 번역", AutoRegionPolicy.MENU_LABEL)
    }

    // ------------------------------------------------------------ 단어장·메모

    @Test
    fun memoBookAddsNewestFirstAndDeduplicates() {
        val book = MemoBook(capacity = 3)
        assertNotNull(book.add("Hello", "안녕", atMs = 1L))
        book.add("World", "세계", atMs = 2L)
        assertEquals(2, book.size)
        assertEquals("World", book.entries()[0].original)
        // 같은 원문+번역은 맨 위로
        book.add("Hello", "안녕", note = "인사", atMs = 3L)
        assertEquals(2, book.size)
        assertEquals("Hello", book.entries()[0].original)
        assertEquals("인사", book.entries()[0].note)
        // 용량 제한
        book.add("A", "가", atMs = 4L)
        book.add("B", "나", atMs = 5L)
        assertEquals(3, book.size)
        assertEquals("B", book.entries()[0].original)
        // 둘 다 비면 저장하지 않음
        assertNull(book.add("   ", "  ", atMs = 6L))
    }

    @Test
    fun memoBookSearchAndRemoveWork() {
        val book = MemoBook()
        book.add("Good morning", "좋은 아침", note = "인사말", atMs = 1L)
        book.add("Thank you", "감사합니다", source = "전체 화면", atMs = 2L)
        assertEquals(2, book.search("").size)
        assertEquals(1, book.search("MORNING").size)
        assertEquals(1, book.search("감사").size)
        assertEquals(1, book.search("인사말").size)
        assertEquals(0, book.search("없는단어").size)
        assertTrue(book.removeAt(0))
        assertFalse(book.removeAt(5))
        assertEquals(1, book.size)
        assertEquals("Good morning", book.entries()[0].original)
        book.clear()
        assertTrue(book.isEmpty)
    }

    @Test
    fun memoEntryPreviewAndCombinedText() {
        val entry = MemoEntry("Hello", "안녕하세요", note = "메모", source = "원문 위치", savedAtMs = 1L)
        assertEquals("Hello\n안녕하세요\n메모: 메모", entry.combined())
        assertEquals("안녕하세요", MemoEntry("Hello", "안녕하세요").combined().substringAfter("\n"))
        val long = MemoEntry("x", "가".repeat(80))
        assertTrue(long.preview(maxChars = 20).endsWith("…"))
        assertEquals(21, long.preview(maxChars = 20).length)
        assertTrue(MemoEntry("", "번역만").preview().contains("번역만"))
        assertTrue(bookAllTextJoinsWithBlankLine())
    }

    private fun bookAllTextJoinsWithBlankLine(): Boolean {
        val book = MemoBook()
        book.add("A", "가", atMs = 2L)
        book.add("B", "나", atMs = 1L)
        val all = book.allText()
        assertTrue(all.contains("A\n가"))
        assertTrue(all.contains("B\n나"))
        // 나중에 저장한 B 가 맨 위(최신 먼저)
        assertTrue(all.indexOf("B") < all.indexOf("A"))
        return true
    }

    @Test
    fun memoBookEncodesAndDecodesJson() {
        val book = MemoBook()
        book.add("Hello \"quoted\"", "안녕\n줄바꿈", note = "메모\\역슬래시", source = "원문 위치", atMs = 123456L)
        book.add("Second", "둘째", atMs = 200000L)
        val encoded = book.encode()
        assertTrue(encoded.startsWith("["))
        assertTrue(encoded.endsWith("]"))
        val restored = MemoBook.decode(encoded)
        assertEquals(2, restored.size)
        val first = restored.entries()[0]
        assertEquals("Second", first.original)
        assertEquals("둘째", first.translated)
        assertEquals(200000L, first.savedAtMs)
        val second = restored.entries()[1]
        assertEquals("Hello \"quoted\"", second.original)
        assertEquals("안녕\n줄바꿈", second.translated)
        assertEquals("메모\\역슬래시", second.note)
        assertEquals("원문 위치", second.source)
        assertEquals(123456L, second.savedAtMs)
    }

    @Test
    fun memoBookDecodeHandlesBrokenJsonAndCapacity() {
        assertTrue(MemoBook.decode(null).isEmpty)
        assertTrue(MemoBook.decode("not json").isEmpty)
        assertTrue(MemoBook.decode("{\"a\":1}").isEmpty)
        val many = MemoBook(capacity = 2)
        many.add("1", "a", atMs = 1L)
        many.add("2", "b", atMs = 2L)
        many.add("3", "c", atMs = 3L)
        val capped = MemoBook.decode(many.encode(), capacity = 2)
        assertEquals(2, capped.size)
        assertEquals("3", capped.entries()[0].original)
        assertEquals("2", capped.entries()[1].original)
        // 빈 항목은 건너뜀
        val skipped = MemoBook.decode("[{\"o\":\"\",\"t\":\"\"},{\"o\":\"x\",\"t\":\"y\"}]")
        assertEquals(1, skipped.size)
        assertEquals("x", skipped.entries()[0].original)
    }

    // ------------------------------------------------------ 기록 검색

    private fun block(translated: String, original: String = "원문") =
        TranslatedBlock(android.graphics.Rect(0, 0, 10, 10), original, translated)

    @Test
    fun historySearchMatchesOriginalAndTranslation() {
        val history = TranslationHistory(capacity = 10)
        history.addText("안녕하세요 세계", "Hello world", 1L)
        history.addBlocks(listOf(block("감사합니다", "Thank you")), 2L)
        history.addText("좋은 아침", "Good morning", 3L)
        assertEquals(3, history.search("").size)
        assertEquals(1, history.search("hello").size)
        assertEquals("안녕하세요 세계", history.search("HELLO")[0].translated)
        assertEquals(1, history.search("감사").size)
        assertEquals(1, history.search("morning").size)
        assertEquals(0, history.search("zzz").size)
    }

    @Test
    fun historySearchWorksWithFilterAndCopyText() {
        val history = TranslationHistory(capacity = 10)
        history.addText("번역 하나", "원문 alpha", 1L)
        history.addBlocks(listOf(block("번역 둘", "원문 beta")), 2L)
        history.addText("다른 문장", "원문 gamma", 3L)
        val blockOnly = history.search("번역", TranslationHistory.Filter.BLOCKS)
        assertEquals(1, blockOnly.size)
        assertEquals("번역 둘", blockOnly[0].translated)
        val textOnly = history.entries(TranslationHistory.Filter.TEXT, "번역")
        assertEquals(1, textOnly.size)
        assertEquals("번역 하나", textOnly[0].translated)
        val all = history.searchTranslatedText("번역")
        assertTrue(all.contains("번역 하나"))
        assertTrue(all.contains("번역 둘"))
        assertFalse(all.contains("다른 문장"))
        // 기존 전체 복사는 그대로 동작
        assertTrue(history.allTranslatedText().contains("다른 문장"))
    }

    // ------------------------------------------------------------ TTS 규칙

    @Test
    fun speechTextIsCleanedAndBounded() {
        assertEquals("", SpeechTextPolicy.prepare("   "))
        assertEquals("Hello world next", SpeechTextPolicy.prepare("Hello   world\nnext"))
        val short = "짧은 번역문입니다."
        assertEquals(short, SpeechTextPolicy.prepare(short))
        assertTrue(SpeechTextPolicy.canSpeak(short))
        assertFalse(SpeechTextPolicy.canSpeak("  "))
        assertFalse(SpeechTextPolicy.canSpeak(null))
        val longSentence = "A".repeat(3400) + ". " + "B".repeat(500)
        val prepared = SpeechTextPolicy.prepare(longSentence)
        assertTrue(prepared.length <= SpeechTextPolicy.MAX_SPEECH_CHARS)
        assertTrue(prepared.endsWith("."))
        val noBoundary = "가".repeat(5000)
        val cut = SpeechTextPolicy.prepare(noBoundary)
        assertEquals(SpeechTextPolicy.MAX_SPEECH_CHARS, cut.length)
    }

    @Test
    fun speechLocalesAndLabelsCoverLanguages() {
        assertEquals("ko-KR", SpeechTextPolicy.localeTag("ko"))
        assertEquals("en-US", SpeechTextPolicy.localeTag("en"))
        assertEquals("ja-JP", SpeechTextPolicy.localeTag("ja"))
        assertEquals("zh-CN", SpeechTextPolicy.localeTag("zh"))
        assertEquals("es-ES", SpeechTextPolicy.localeTag("es"))
        assertEquals("fr-FR", SpeechTextPolicy.localeTag("fr"))
        assertEquals("de-DE", SpeechTextPolicy.localeTag("de"))
        assertEquals("ko-KR", SpeechTextPolicy.localeTag("bogus"))
        assertEquals("한국어로 읽기", SpeechTextPolicy.label("ko"))
        assertEquals("스페인어로 읽기", SpeechTextPolicy.label("es"))
        assertTrue(SpeechTextPolicy.EMPTY_MESSAGE.isNotBlank())
        assertTrue(SpeechTextPolicy.UNAVAILABLE_MESSAGE.isNotBlank())
        assertTrue(SpeechTextPolicy.READ_MESSAGE.contains("읽"))
    }

    // -------------------------------------------------- 버블 도킹·접기

    @Test
    fun bubbleNearestEdgeAndDockPosition() {
        assertEquals(BubbleDockPolicy.Edge.LEFT, BubbleDockPolicy.nearestEdge(0, 60, 1080))
        assertEquals(BubbleDockPolicy.Edge.LEFT, BubbleDockPolicy.nearestEdge(480, 60, 1080))
        assertEquals(BubbleDockPolicy.Edge.RIGHT, BubbleDockPolicy.nearestEdge(520, 60, 1080))
        assertEquals(BubbleDockPolicy.Edge.RIGHT, BubbleDockPolicy.nearestEdge(1000, 60, 1080))
        val left = BubbleDockPolicy.dockPosition(
            BubbleDockPolicy.Edge.LEFT, 900, 60, 60, 1080, 2400, 24
        )
        assertEquals(24, left.x)
        assertEquals(900, left.y)
        val right = BubbleDockPolicy.dockPosition(
            BubbleDockPolicy.Edge.RIGHT, 9999, 60, 60, 1080, 2400, 24
        )
        assertEquals(1080 - 60 - 24, right.x)
        assertEquals(2400 - 60 - 24, right.y)
        val from = BubbleDockPolicy.dockFrom(900, 400, 60, 60, 1080, 2400, 24)
        assertEquals(1080 - 60 - 24, from.x)
    }

    @Test
    fun bubbleCollapseAndExpandStayInsideScreen() {
        val collapsed = BubbleDockPolicy.collapsePosition(
            BubbleDockPolicy.Edge.LEFT, 800, 26, 56, 1080, 2400, 24
        )
        assertEquals(0, collapsed.x)
        assertEquals(800, collapsed.y)
        val rightCollapsed = BubbleDockPolicy.collapsePosition(
            BubbleDockPolicy.Edge.RIGHT, 2390, 26, 56, 1080, 2400, 24
        )
        assertEquals(1080 - 26, rightCollapsed.x)
        assertTrue(rightCollapsed.y <= 2400 - 56)
        val expanded = BubbleDockPolicy.expandPosition(
            BubbleDockPolicy.Edge.RIGHT, rightCollapsed.y, 62, 1080, 2400, 24
        )
        assertEquals(1080 - 62 - 24, expanded.x)
        assertTrue(expanded.y <= 2400 - 62)
        assertTrue(BubbleDockPolicy.COLLAPSED_WIDTH_DP < FloatingUiSpec.BUBBLE_SIZE_DP)
        assertTrue(BubbleDockPolicy.COLLAPSED_HEIGHT_DP < FloatingUiSpec.BUBBLE_SIZE_DP)
        assertTrue(BubbleDockPolicy.DOCK_ANIM_MS in 100L..400L)
        assertTrue(BubbleDockPolicy.COLLAPSED_ALPHA < 1f)
    }

    @Test
    fun menuHasNewFeatureIcons() {
        val kinds = MenuIconKind.values().toList()
        assertTrue(kinds.contains(MenuIconKind.CUSTOM_REGION))
        assertTrue(kinds.contains(MenuIconKind.SPEAK))
        assertTrue(kinds.contains(MenuIconKind.BOOK))
        assertTrue(kinds.contains(MenuIconKind.COLLAPSE))
    }

    // ------------------------------------------------------- 소스 배선 검사

    @Test
    fun captureServiceWiresV136Features() {
        val capture = mainFile("java/com/dsa/test02/CaptureService.kt")
        assumeTrue("CaptureService.kt 경로를 찾지 못해 건너뜁니다", capture != null)
        val src = capture!!
        for (token in listOf(
            "AutoRegionPolicy.MENU_LABEL",
            "selectRegion(watchMode = true)",
            "onCustomRegionSelected(",
            "imageToBitmapRegion(",
            "sampleLuminance(image, topFrame, regionHeight, leftFrame, regionWidth)",
            "imageToBitmap(image, topFrame, regionHeight)",
            "MemoBook.decode(",
            "KEY_MEMO_BOOK",
            "showMemoPanel()",
            "TranslationSpeaker(",
            "speakTranslation(",
            "speakLatestTranslation()",
            "OverlayAppearancePolicy.cardColors(",
            "AppearanceStore.load(",
            "appearance.bilingual",
            "originalLayout",
            "BubbleDockPolicy.dockPosition(",
            "BubbleDockPolicy.collapsePosition(",
            "collapseBubble()",
            "expandBubble()",
            "history.search(historyQuery, historyFilter)",
            "searchTranslatedText(",
            "HistoryPanelScroll",
            "focusable = historySearchOpen",
            "autoSpeak"
        )) {
            assertTrue("CaptureService.kt 에 '$token' 배선이 필요합니다", src.contains(token))
        }
        // 이미지·비트맵 정리
        assertTrue(src.contains("band.recycle()") || src.contains("runCatching { band.recycle() }"))
        assertTrue(src.contains("speaker?.shutdown()"))
    }

    @Test
    fun floatingUiDrawsCollapsedBubbleTab() {
        val floating = mainFile("java/com/dsa/test02/FloatingUi.kt")
        assumeTrue("FloatingUi.kt 경로를 찾지 못해 건너뜁니다", floating != null)
        val src = floating!!
        assertTrue(src.contains("drawCollapsedTab"))
        assertTrue(src.contains("var collapsed: Boolean"))
        assertTrue(src.contains("var dockRight: Boolean"))
        assertTrue(src.contains("MenuIconKind.CUSTOM_REGION"))
        assertTrue(src.contains("object BubbleDockPolicy"))
    }

    @Test
    fun mainActivityWiresAppearanceSettings() {
        val activity = mainFile("java/com/dsa/test02/MainActivity.kt")
        assumeTrue("MainActivity.kt 경로를 찾지 못해 건너뜁니다", activity != null)
        val src = activity!!
        for (token in listOf(
            "AppearanceSetting.TITLE",
            "AppearanceSetting.THEME_LABEL",
            "AppearanceSetting.OPACITY_LABEL",
            "AppearanceSetting.FONT_LABEL",
            "AppearanceSetting.BILINGUAL_LABEL",
            "AppearanceSetting.AUTO_SPEAK_LABEL",
            "themeSpinner",
            "opacitySpinner",
            "fontScaleSpinner",
            "bilingualCheck",
            "autoSpeakCheck",
            "AppearanceStore.load",
            "AppearanceStore.save",
            "SettingsPalette.APPEARANCE",
            "지정 영역 자동 번역"
        )) {
            assertTrue("MainActivity.kt 에 '$token' 배선이 필요합니다", src.contains(token))
        }
    }

    @Test
    fun paletteAndMenuStyleKeepExistingTokens() {
        assertTrue(SettingsPalette.all.contains(SettingsPalette.APPEARANCE))
        assertTrue(SettingsPalette.all.contains(SettingsPalette.VIDEO))
        assertTrue(SettingsPalette.all.contains(SettingsPalette.LANGUAGE))
        // 기존 메뉴 규칙 유지
        assertTrue(FloatingUiSpec.BUBBLE_SIZE_DP in 48..72)
        assertTrue(MenuStyle.MIN_ROW_HEIGHT_DP >= 40)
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
