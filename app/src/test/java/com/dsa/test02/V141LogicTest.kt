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
 * v1.41: 회귀 방지 3종 보강 테스트.
 *
 * 1. 짧은 영문/라틴 UI 라벨 언어 오판 방지 가드([AutoLanguageGuard])
 *    - `OK`, `Save`, `Menu`, `Cancel` 같은 짧은 라틴 라벨은 절대 희귀 언어가 되지 않습니다.
 *    - 외부 언어 감지기(ML Kit Language-ID 등)의 낮은 신뢰도·희귀 언어 결과를 되돌립니다.
 *    - 같은 화면의 긴 라틴 줄로 지배 언어를 구해 짧은 라벨이 그것을 따르게 합니다(배치 스무딩).
 *    - 정상적인 긴 영문 문장과 사용자가 직접 고른 원문 언어는 영향이 없습니다.
 * 2. 선택 영역(Region) 번역 엄격 제한([AutoRegionPolicy])
 *    - 지정 영역 밖으로 삐져나온 OCR 블록·중심이 밖인 블록은 번역하지 않습니다.
 *    - 지정 영역(custom)은 잘못된 값이어도 전체 화면으로 폴백하지 않습니다(하단 자막 폴백).
 *    - 전체 화면 모드([VideoAutoPolicy.AREA_FULL])는 그대로 유지됩니다.
 * 3. 작은 글씨 최소 폰트 가독성([ReadableFontPolicy]) + 탭 제스처 가드([BlockTapGuard])
 *    - 80% 배율·보조 글씨·작은 상자에서도 8.5dp 절대 하한을 지킵니다.
 *    - `ACTION_DOWN`은 누름만 기록하고 아무것도 지우지 않으며, `ACTION_UP`에서 탭/길게 누르기가
 *      발동합니다. 누르고 있는 창은 보류 목록으로 옮겨 탭이 씹히지 않게 합니다.
 */
class V141LogicTest {

    // ------------------------------------------------------------ 버전

    @Test
    fun versionIs141() {
        // v1.42에서 버전이 올라 "141 이상 + build.gradle 일치"로 완화합니다(V125~V140과 같은 방식).
        assertTrue(AppBrand.VERSION_CODE >= 141)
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
        assertTrue((code?.toIntOrNull() ?: 0) >= 141)
        assertTrue((name?.substringAfter(".")?.toIntOrNull() ?: 0) >= 41)
        assertEquals(AppBrand.VERSION_CODE.toString(), code)
        assertEquals(AppBrand.VERSION_NAME, name)
        assertEquals("1." + (AppBrand.VERSION_CODE - 100), AppBrand.VERSION_NAME)
    }

    // ------------------------------------------------------------ 1. 자동 언어 감지 가드

    @Test
    fun shortLatinUiLabelsAreNeverRareLanguages() {
        val labels = listOf("OK", "Save", "Menu", "Cancel", "Sign in", "Settings", "Hello world")
        for (label in labels) {
            assertTrue("'$label' 은 짧은 라틴 라벨이어야 합니다", AutoLanguageGuard.isShortLatin(label))
            val d = AutoLanguageGuard.detect(label)
            assertEquals("'$label' 은 EN 으로 가둡니다", LanguageCatalog.EN, d.language)
            assertTrue("'$label' 은 가드되어야 합니다", d.guarded)
            assertEquals(AutoLanguageGuard.REASON_SHORT_LATIN, d.reason)
            assertTrue("'$label' 신뢰도는 낮은 기본값", d.confidence < AutoLanguageGuard.EXTERNAL_MIN_CONFIDENCE)
            // 희귀 언어 코드는 카탈로그에 없으므로 나올 수조차 없습니다.
            assertEquals(LanguageCatalog.EN, AutoLanguageGuard.resolve(LanguageCatalog.AUTO, label))
        }
        // 긴 단어·문장은 짧은 라벨이 아닙니다.
        assertFalse(AutoLanguageGuard.isShortLatin("The quick brown fox jumps over the lazy dog"))
        assertFalse(AutoLanguageGuard.isShortLatin("안녕하세요"))
        assertFalse(AutoLanguageGuard.isShortLatin("你好世界"))
        assertFalse(AutoLanguageGuard.isShortLatin(""))
    }

    @Test
    fun externalLanguageIdResultIsGuardedForShortLatin() {
        // ML Kit Language-ID 가 짧은 라벨을 Esperanto/Romanian 등 희귀 언어로 오판한 경우
        val eo = AutoLanguageGuard.sanitizeExternal("OK", "eo", 0.41f)
        assertEquals(LanguageCatalog.EN, eo.language)
        assertTrue(eo.guarded)
        assertEquals(AutoLanguageGuard.REASON_EXTERNAL_GUARD, eo.reason)

        val ro = AutoLanguageGuard.sanitizeExternal("Cancel", "ro", 0.55f)
        assertEquals(LanguageCatalog.EN, ro.language)
        assertTrue(ro.guarded)

        // 낮은 신뢰도의 비영어 카탈로그 언어도 덮어씁니다.
        val frLow = AutoLanguageGuard.sanitizeExternal("Save", "fr", 0.45f)
        assertEquals(LanguageCatalog.EN, frLow.language)
        assertTrue(frLow.guarded)

        // 지배 언어가 있으면 그 언어로 스무딩합니다.
        val smoothed = AutoLanguageGuard.sanitizeExternal("OK", "eo", 0.30f, dominantLatin = LanguageCatalog.DE)
        assertEquals(LanguageCatalog.DE, smoothed.language)
        assertTrue(smoothed.guarded)

        // 아주 높은 신뢰도로 온 비영어 감지라도 지배 언어와 어긋나면 가드합니다.
        val conflict = AutoLanguageGuard.sanitizeExternal(
            "Menu", "fr", 0.90f, dominantLatin = LanguageCatalog.DE
        )
        assertEquals(LanguageCatalog.DE, conflict.language)
        assertTrue(conflict.guarded)

        // EN 결과는 그대로 받아들입니다.
        val en = AutoLanguageGuard.sanitizeExternal("OK", "en", 0.70f)
        assertEquals(LanguageCatalog.EN, en.language)
        assertFalse(en.guarded)

        // 충분히 긴 라틴 문장에 높은 신뢰도로 온 카탈로그 언어는 신뢰합니다.
        val frLong = AutoLanguageGuard.sanitizeExternal(
            "Le réglage des paramètres est dans le menu", "fr", 0.93f
        )
        assertEquals(LanguageCatalog.FR, frLong.language)
        assertFalse(frLong.guarded)
        assertEquals(AutoLanguageGuard.REASON_EXTERNAL_TRUST, frLong.reason)

        // 희귀 언어 결과는 긴 라틴 줄에서도 받아들이지 않습니다.
        val rareLong = AutoLanguageGuard.sanitizeExternal(
            "Le réglage des paramètres est dans le menu", "eo", 0.99f
        )
        assertTrue(rareLong.guarded)
        assertEquals(LanguageCatalog.EN, rareLong.language)
    }

    @Test
    fun normalEnglishSentencesRemainEnglish() {
        val sentences = listOf(
            "The quick brown fox jumps over the lazy dog.",
            "Please save your changes and restart the application.",
            "This screen is not available right now, please try again later.",
            "Hello world"
        )
        for (sentence in sentences) {
            val d = AutoLanguageGuard.detect(sentence)
            assertEquals("'$sentence' 는 EN 이어야 합니다", LanguageCatalog.EN, d.language)
            assertEquals(LanguageCatalog.EN, AutoLanguageGuard.resolve(LanguageCatalog.AUTO, sentence))
        }
        // 기존 스크립트 감지는 바꾸지 않습니다.
        assertEquals(LanguageCatalog.EN, LanguageCatalog.detectLanguage("hello world"))
        assertEquals(LanguageCatalog.ZH, LanguageCatalog.detectLanguage("你好 hello"))
        assertEquals(LanguageCatalog.KO, LanguageCatalog.detectLanguage("안녕하세요"))
    }

    @Test
    fun confidentLatinLanguagesAreDetectedConservatively() {
        assertEquals(LanguageCatalog.FR, AutoLanguageGuard.detect("Le réglage des paramètres est dans le menu").language)
        assertEquals(LanguageCatalog.DE, AutoLanguageGuard.detect("Die Einstellungen sind nicht korrekt").language)
        assertEquals(LanguageCatalog.ES, AutoLanguageGuard.detect("El ajuste de la pantalla está en el menú").language)
        // 짧은 단일 외국어 단어는 근거가 부족하므로 EN 가드에 막힙니다(희귀 언어 오판 방지).
        val bonjour = AutoLanguageGuard.detect("Bonjour")
        assertEquals(LanguageCatalog.EN, bonjour.language)
        assertTrue(bonjour.guarded)
    }

    @Test
    fun selectedSourceLanguageIsAlwaysRespected() {
        // 사용자가 직접 고른 원문 언어는 가드가 절대 바꾸지 않습니다.
        assertEquals(LanguageCatalog.FR, AutoLanguageGuard.resolve(LanguageCatalog.FR, "OK"))
        assertEquals(LanguageCatalog.ES, AutoLanguageGuard.resolve(LanguageCatalog.ES, "Save"))
        assertEquals(LanguageCatalog.JA, AutoLanguageGuard.resolve(LanguageCatalog.JA, "OK"))
        assertEquals(LanguageCatalog.ZH, AutoLanguageGuard.resolve(LanguageCatalog.ZH, "OK"))
        assertEquals(
            listOf(LanguageCatalog.FR, LanguageCatalog.FR),
            AutoLanguageGuard.resolveBatch(LanguageCatalog.FR, listOf("OK", "Menu"))
        )
    }

    @Test
    fun batchDominantLanguageSmoothsShortLabels() {
        // 근거가 충분한 긴 라틴 줄들만 투표합니다.
        val batch = listOf("Die Einstellungen sind nicht korrekt", "OK", "Cancel")
        assertEquals(LanguageCatalog.DE, AutoLanguageGuard.dominantLatinLanguage(batch))
        assertEquals(LanguageCatalog.DE, AutoLanguageGuard.resolve(LanguageCatalog.AUTO, "OK", LanguageCatalog.DE))
        assertEquals(
            listOf(LanguageCatalog.DE, LanguageCatalog.DE, LanguageCatalog.DE),
            AutoLanguageGuard.resolveBatch(LanguageCatalog.AUTO, batch)
        )
        // 짧은 라벨만 있으면 지배 언어 없음 → 기본 EN.
        assertNull(AutoLanguageGuard.dominantLatinLanguage(listOf("OK", "Save", "Menu")))
        // CJK 화면은 라틴 지배 언어 없음 → 짧은 라틴 라벨은 EN.
        assertNull(AutoLanguageGuard.dominantLatinLanguage(listOf("你好世界", "こんにちは世界")))
        assertEquals(LanguageCatalog.EN, AutoLanguageGuard.resolve(LanguageCatalog.AUTO, "OK", null))
        // 프랑스어 문장 묶음에서는 짧은 라벨이 FR 을 따릅니다.
        val frBatch = listOf("Le réglage des paramètres est dans le menu", "OK")
        assertEquals(LanguageCatalog.FR, AutoLanguageGuard.dominantLatinLanguage(frBatch))
        assertEquals(
            listOf(LanguageCatalog.FR, LanguageCatalog.FR),
            AutoLanguageGuard.resolveBatch(LanguageCatalog.AUTO, frBatch)
        )
    }

    @Test
    fun mixedShortLatinWithStrayCjkNoiseStillGuardsToLatin() {
        // 짧은 라틴 라벨에 OCR 잡음 한 글자가 섞인 경우.
        val d = AutoLanguageGuard.detect("OK 日")
        assertEquals(LanguageCatalog.EN, d.language)
        assertTrue(d.guarded)
        // 진짜 한자 줄은 그대로 ZH 입니다.
        assertEquals(LanguageCatalog.ZH, AutoLanguageGuard.resolve(LanguageCatalog.AUTO, "你好世界"))
        assertEquals(LanguageCatalog.JA, AutoLanguageGuard.resolve(LanguageCatalog.AUTO, "こんにちは世界"))
        assertEquals(LanguageCatalog.KO, AutoLanguageGuard.resolve(LanguageCatalog.AUTO, "안녕하세요"))
    }

    @Test
    fun languageGuardIsWiredIntoTranslationPaths() {
        val client = mainFile("java/com/dsa/test02/TranslationClient.kt") ?: return
        assertTrue(client.contains("AutoLanguageGuard.resolve(config.sourceLang, trimmed)"))
        assertTrue(client.contains("AutoLanguageGuard.dominantLatinLanguage(pending)"))
        assertTrue(client.contains("AutoLanguageGuard.resolve(config.sourceLang, text, dominantLatin)"))
        val translator = mainFile("java/com/dsa/test02/Translator.kt") ?: return
        assertTrue(translator.contains("AutoLanguageGuard.resolve(config.sourceLang, text)"))
        val autoOcr = mainFile("java/com/dsa/test02/AutoOcrPolicy.kt") ?: return
        assertTrue(autoOcr.contains("AutoLanguageGuard.dominantLatinLanguage(kept.map { it.text })"))
        assertTrue(autoOcr.contains("AutoLanguageGuard.resolve(LanguageCatalog.AUTO, candidate.text, dominantLatin)"))
        val sticky = mainFile("java/com/dsa/test02/StickyOcrPolicy.kt") ?: return
        assertTrue(sticky.contains("AutoLanguageGuard.resolve(LanguageCatalog.AUTO, joined)"))
        val mlKit = mainFile("java/com/dsa/test02/MlKitLocalTranslator.kt") ?: return
        // ML Kit 은 'auto' 태그를 지원하지 않으므로 빈 태그로 바로 null 을 돌려줍니다.
        assertTrue(mlKit.contains("LanguageCatalog.mlKitTag(sourceCode)"))
        assertTrue(mlKit.contains("if (source.isEmpty() || target.isEmpty()) return null"))
        // 기존 v1.37 TextProtection·Glossary 배선은 그대로 남아 있어야 합니다.
        assertTrue(client.contains("TextProtectionPolicy.hasTranslatableContent"))
        val capture = mainFile("java/com/dsa/test02/CaptureService.kt") ?: return
        assertTrue(capture.contains("AutoLanguageGuard.resolve(ProjectionHolder.config.sourceLang"))
    }

    // ------------------------------------------------------------ 2. 선택 영역 엄격 제한

    @Test
    fun strictRegionFilterRejectsBlocksOutsideOrMostlyOutside() {
        val region = VideoAutoPolicy.Box(200, 400, 800, 1200)
        // 완전히 안.
        assertTrue(AutoRegionPolicy.isStrictlyInside(300, 500, 700, 700, region))
        // 완전히 밖.
        assertFalse(AutoRegionPolicy.isStrictlyInside(0, 0, 150, 100, region))
        assertFalse(AutoRegionPolicy.isStrictlyInside(850, 500, 1000, 600, region))
        // 중심이 밖 → 제외.
        assertFalse(AutoRegionPolicy.isStrictlyInside(50, 500, 300, 600, region))
        // 중심은 안이지만 절반 미만만 안 → 제외.
        assertFalse(AutoRegionPolicy.isStrictlyInside(150, 350, 700, 450, region))
        // 경계에 걸쳐도 중심이 안이고 절반 가까이 안이면 기준을 낮췄을 때 통과.
        assertTrue(AutoRegionPolicy.isStrictlyInside(150, 350, 700, 450, region, minInsideRatio = 0.4f))
        // 크기가 0 이하인 상자·영역은 제외.
        assertFalse(AutoRegionPolicy.isStrictlyInside(300, 500, 300, 700, region))
        assertFalse(AutoRegionPolicy.isStrictlyInside(300, 500, 700, 700, VideoAutoPolicy.Box(0, 0, 0, 0)))
        // 완전 포함 판정.
        assertTrue(AutoRegionPolicy.isFullyInside(300, 500, 700, 700, region))
        assertFalse(AutoRegionPolicy.isFullyInside(150, 500, 700, 700, region))
    }

    @Test
    fun strictInsideIndicesKeepsOnlyRegionBlocks() {
        val region = VideoAutoPolicy.Box(100, 100, 600, 600)
        val blocks = listOf(
            ScreenBox(150, 150, 300, 220),   // 안
            ScreenBox(0, 0, 80, 60),         // 밖
            ScreenBox(520, 200, 720, 260),   // 중심 밖
            ScreenBox(200, 300, 500, 380)    // 안
        )
        assertEquals(listOf(0, 3), AutoRegionPolicy.strictInsideIndices(blocks, region))
        assertEquals(0.0f, AutoRegionPolicy.insideRatio(0, 0, 50, 50, region), 0.001f)
        assertTrue(AutoRegionPolicy.insideRatio(150, 150, 300, 220, region) == 1f)
    }

    @Test
    fun customRegionNeverFallsBackToFullScreen() {
        val custom = RegionFraction(0.2f, 0.3f, 0.7f, 0.6f)
        val box = AutoRegionPolicy.cropRect(VideoAutoPolicy.AREA_CUSTOM, 1000, 2000, custom)
        assertNotNull(box)
        assertEquals(VideoAutoPolicy.Box(200, 600, 700, 1200), box)
        // 잘못된 저장값이면 하단 자막 영역으로 안전 폴백(전체 화면이 아님).
        val invalid = AutoRegionPolicy.cropRect(VideoAutoPolicy.AREA_CUSTOM, 1000, 2000, null)
        assertEquals(VideoAutoPolicy.cropRect(VideoAutoPolicy.AREA_SUBTITLE, 1000, 2000), invalid)
        val tiny = AutoRegionPolicy.cropRect(
            VideoAutoPolicy.AREA_CUSTOM, 1000, 2000, RegionFraction(0.5f, 0.5f, 0.51f, 0.51f)
        )
        assertEquals(VideoAutoPolicy.cropRect(VideoAutoPolicy.AREA_SUBTITLE, 1000, 2000), tiny)
        // 전체 화면 모드는 그대로 null(자르지 않음).
        assertNull(AutoRegionPolicy.cropRect(VideoAutoPolicy.AREA_FULL, 1000, 2000, custom))
    }

    @Test
    fun regionFractionsAreClampedAndNormalized() {
        val inverted = RegionFraction(0.8f, 0.9f, 0.2f, 0.1f).normalized()
        assertEquals(RegionFraction(0.2f, 0.1f, 0.8f, 0.9f), inverted)
        val outOfBounds = RegionFraction(-0.5f, 1.5f, 1.5f, -0.5f).normalized()
        assertEquals(RegionFraction(0f, 0f, 1f, 1f), outOfBounds)
        val box = inverted.toBox(1000, 2000)
        assertEquals(VideoAutoPolicy.Box(200, 200, 800, 1800), box)
        // CSV 왕복.
        val parsed = AutoRegionPolicy.parse(AutoRegionPolicy.format(inverted))
        assertEquals(inverted, parsed)
        assertNull(AutoRegionPolicy.parse("nope"))
        assertNull(AutoRegionPolicy.parse("0.1,0.2,0.3"))
        // 요청 영역은 화면 안으로 자릅니다.
        val clamped = AutoRegionPolicy.effectiveCropForRequest(ScreenBox(-50, -50, 1200, 3000), 1000, 2000)
        assertEquals(VideoAutoPolicy.Box(0, 0, 1000, 2000), clamped)
        assertNull(AutoRegionPolicy.effectiveCropForRequest(null, 1000, 2000))
    }

    @Test
    fun paragraphMergerNeverExpandsBeyondInputBounds() {
        val lines = listOf(
            OcrParagraphMerger.Line("첫 줄입니다", 220, 500, 600, 540, 0),
            OcrParagraphMerger.Line("둘째 줄입니다", 220, 550, 600, 590, 0)
        )
        val merged = OcrParagraphMerger.merge(lines)
        assertEquals(1, merged.size)
        for (paragraph in merged) {
            assertTrue(paragraph.left >= 220 && paragraph.top >= 500)
            assertTrue(paragraph.right <= 600 && paragraph.bottom <= 590)
            for (part in paragraph.parts) {
                assertTrue(
                    AutoRegionPolicy.isStrictlyInside(
                        part.left, part.top, part.right, part.bottom,
                        VideoAutoPolicy.Box(200, 480, 650, 620)
                    )
                )
            }
        }
    }

    @Test
    fun regionStrictnessIsWiredIntoCaptureService() {
        val src = mainFile("java/com/dsa/test02/CaptureService.kt") ?: return
        for (token in listOf(
            "val regionScope = if (region != null)",
            "AutoRegionPolicy.isStrictlyInside(",
            "regionScope",
            "val scoped = if (regionScope != null)",
            "Translator.translateBlocks(\n                    scoped,",
            "var scopeBounds: VideoAutoPolicy.Box? = if (customCrop) cropFrame else null",
            "if (customCrop) scopeBounds = scaledCrop",
            "when (videoTracker.onOcr(scopedSignature))",
            "Translator.translateBlocks(\n                        scoped,"
        )) {
            assertTrue("CaptureService.kt 에 '$token' 배선이 필요합니다", src.contains(token))
        }
        // 전체 화면 모드·부분 번역 설정 경로는 그대로 유지합니다.
        assertTrue(src.contains("val region = requestedRegion ?: if (partialPref) centerRegion(full.width, full.height) else null"))
        assertTrue(src.contains("AutoRegionPolicy.cropRect(cropMode, frameWidth, frameHeight, cropRegion)"))
    }

    // ------------------------------------------------------------ 3. 최소 폰트 가독성

    @Test
    fun readableFontFloorIsAtLeast85Dp() {
        assertTrue(ReadableFontPolicy.MIN_FONT_DP >= 8.5f)
        // 80% 배율이라도 8.5dp 밑으로 내려가지 않습니다.
        val density = 3f
        val baseMin = BlockOverlayStyle.MIN_FONT_DP * density // 34.5px
        val scaled = ReadableFontPolicy.scaledMinFontPx(baseMin, density, 0.8f)
        assertEquals(baseMin * 0.8f, scaled, 0.01f)
        assertTrue(ReadableFontPolicy.isReadable(scaled, density))
        // 아주 작은 기본값을 넘겨도 절대 하한(8.5dp)을 보장합니다.
        val floored = ReadableFontPolicy.scaledMinFontPx(4f, density, 0.8f)
        assertEquals(8.5f * density, floored, 0.01f)
        // 보조 글씨(원문 함께 보기)도 절대 하한 이상입니다.
        val secondary = ReadableFontPolicy.secondaryFontPx(20f, 18f, density)
        assertTrue("보조 글씨 ${secondary}px 는 8.5dp(25.5px) 이상", secondary >= 8.5f * density - 0.01f)
        val secondary2 = ReadableFontPolicy.secondaryFontPx(60f, 30f, density)
        assertEquals(60f * ReadableFontPolicy.SECONDARY_SCALE, secondary2, 0.01f)
        assertTrue(ReadableFontPolicy.isReadable(secondary2, density))
    }

    @Test
    fun blockTextLayoutStillRespectsMinimumFont() {
        val floor = ReadableFontPolicy.absoluteMinFontPx(3f) * 0.8f
        val plan = BlockTextLayout.plan(
            textLength = 200,
            boxWidthPx = 80,
            boxHeightPx = 30,
            maxFontPx = 40f,
            minFontPx = ReadableFontPolicy.scaledMinFontPx(34.5f, 3f, 0.8f),
            maxBoxGrowth = 1.2f
        )
        assertTrue("본문 글자 ${plan.fontPx}px 가 최소 ${plan.fontPx} 이상이어야 합니다",
            plan.fontPx >= ReadableFontPolicy.scaledMinFontPx(34.5f, 3f, 0.8f) - 0.01f)
        assertTrue(plan.fontPx >= floor)
        // 기존 기본 최소값(18px) 보존.
        val defaultPlan = BlockTextLayout.plan(
            textLength = 100, boxWidthPx = 60, boxHeightPx = 20, maxFontPx = 30f
        )
        assertTrue(defaultPlan.fontPx >= BlockTextLayout.MIN_FONT_PX)
    }

    @Test
    fun readableFontPolicyIsWiredIntoOverlayLayout() {
        val src = mainFile("java/com/dsa/test02/CaptureService.kt") ?: return
        for (token in listOf(
            "ReadableFontPolicy.scaledMinFontPx(",
            "ReadableFontPolicy.secondaryFontPx(plan.fontPx, minFontPx, resources.displayMetrics.density)",
            "ReadableFontPolicy.secondaryFontPx(fontPx, minFontPx, resources.displayMetrics.density)"
        )) {
            assertTrue("CaptureService.kt 에 '$token' 배선이 필요합니다", src.contains(token))
        }
        // 예전 px 하드코딩(8f)은 사라져야 합니다.
        assertFalse("보조 글씨에 8f px 하드코딩이 남으면 안 됩니다", src.contains("max(fontPx * 0.72f, 8f)"))
        assertFalse("보조 글씨에 minFontPx * 0.8f 만 쓰면 8.5dp 하한이 깨집니다", src.contains("max(plan.fontPx * 0.72f, minFontPx * 0.8f)"))
        // 기존 v1.28 최소 글자 기준은 유지합니다.
        assertTrue(BlockOverlayStyle.MIN_FONT_DP >= 11.5f)
    }

    // ------------------------------------------------------------ 3. 탭 제스처 가드

    @Test
    fun tapGuardFiresOnUpAndNeverOnDown() {
        val guard = BlockTapGuard()
        guard.onDown(1_000L, 100f, 100f)
        assertTrue("ACTION_DOWN 직후에는 아직 탭이 끝나지 않았습니다", guard.isPending())
        guard.onMove(103f, 102f)
        assertEquals(BlockTapGuard.Action.TAP, guard.onUp(1_080L, 104f, 103f))
        assertFalse(guard.isPending())
        // 같은 UP 을 두 번 처리해도 한 번만 탭됩니다.
        assertEquals(BlockTapGuard.Action.NONE, guard.onUp(1_090L, 104f, 103f))
        // DOWN 없이 UP 은 무시.
        val fresh = BlockTapGuard()
        assertEquals(BlockTapGuard.Action.NONE, fresh.onUp(1_100L, 0f, 0f))
    }

    @Test
    fun tapGuardDistinguishesLongPressDragAndCancel() {
        val long = BlockTapGuard()
        long.onDown(1_000L, 50f, 50f)
        assertEquals(BlockTapGuard.Action.LONG_PRESS, long.onUp(1_000L + BlockTapSpec.LONG_PRESS_MS + 1, 51f, 51f))

        val drag = BlockTapGuard()
        drag.onDown(1_000L, 50f, 50f)
        drag.onMove(50f + BlockTapSpec.TOUCH_SLOP_PX + 1f, 50f)
        assertEquals(BlockTapGuard.Action.NONE, drag.onUp(1_050L, 50f, 50f))
        assertFalse(drag.isPending())

        // UP 에서 크게 움직인 경우도 탭 아님.
        val dragUp = BlockTapGuard()
        dragUp.onDown(1_000L, 50f, 50f)
        assertEquals(BlockTapGuard.Action.NONE, dragUp.onUp(1_050L, 50f + BlockTapSpec.TOUCH_SLOP_PX + 1f, 50f))

        val cancel = BlockTapGuard()
        cancel.onDown(1_000L, 50f, 50f)
        cancel.onCancel()
        assertFalse(cancel.isPending())
        assertEquals(BlockTapGuard.Action.NONE, cancel.onUp(1_050L, 50f, 50f))

        // DOWN 을 다시 받으면 이전 상태를 초기화합니다.
        val again = BlockTapGuard()
        again.onDown(1_000L, 50f, 50f)
        again.onDown(2_000L, 100f, 100f)
        assertEquals(BlockTapGuard.Action.TAP, again.onUp(2_050L, 100f, 100f))
    }

    @Test
    fun tapGuardIsWiredIntoBlockCardViewWithoutClearingOnDown() {
        val src = mainFile("java/com/dsa/test02/CaptureService.kt") ?: return
        for (token in listOf(
            "private val tapGuard = BlockTapGuard()",
            "fun hasPendingTap(): Boolean = tapGuard.isPending()",
            "tapGuard.onDown(SystemClock.uptimeMillis(), event.rawX, event.rawY)",
            "pressedBlock = item?.block",
            "tapGuard.onUp(SystemClock.uptimeMillis(), event.rawX, event.rawY)",
            "BlockTapGuard.Action.LONG_PRESS",
            "onTouchFinished?.invoke()",
            "private fun removeBlockWindowAt(index: Int)",
            "private val pendingTapRemoval = ArrayList<BlockCardView>()",
            "if (view.hasPendingTap())",
            "removeBlockWindowAt(i)"
        )) {
            assertTrue("CaptureService.kt 에 '$token' 배선이 필요합니다", src.contains(token))
        }
        // ACTION_DOWN 분기(BlockCardView) 안에서 창·오버레이를 지우는 호출이 있으면 안 됩니다.
        val cardStart = src.indexOf("private class BlockCardView(")
        assertTrue(cardStart > 0)
        val downStart = src.indexOf("MotionEvent.ACTION_DOWN -> {", cardStart)
        val downEnd = src.indexOf("MotionEvent.ACTION_MOVE -> {", downStart)
        assertTrue(downStart > 0 && downEnd > downStart)
        val downBlock = src.substring(downStart, downEnd)
        assertFalse("ACTION_DOWN 에서 창을 지우면 탭이 씹힙니다", downBlock.contains("removeOverlayImmediate"))
        assertFalse("ACTION_DOWN 에서 블록을 지우면 탭이 씹힙니다", downBlock.contains("clearBlocks"))
        assertFalse("ACTION_DOWN 에서 블록 창을 지우면 탭이 씹힙니다", downBlock.contains("clearBlockWindows"))
        assertTrue("ACTION_DOWN 은 누름만 기록해야 합니다", downBlock.contains("tapGuard.onDown"))
        // v1.40 창 제자리 갱신·캡처 제외는 그대로 보존합니다.
        assertTrue(src.contains("CaptureExclusionPolicy.planWindowReuse(blockWindows.size, items.size)"))
        assertTrue(src.contains("CaptureExclusion.applyWhenReady(view)"))
    }

    // ------------------------------------------------------------ 기존 기능 보존 확인

    @Test
    fun v137ToV140FeaturesRemainIntact() {
        val exclusion = mainFile("java/com/dsa/test02/CaptureExclusion.kt") ?: return
        assertTrue(exclusion.contains("\"setSkipScreenshot\""))
        val capture = mainFile("java/com/dsa/test02/CaptureService.kt") ?: return
        assertTrue(capture.contains("CaptureExclusionPolicy.tickDelayMs("))
        val autoOcr = mainFile("java/com/dsa/test02/AutoOcrPolicy.kt") ?: return
        assertTrue(autoOcr.contains("fun isLikelyOcrNoise(text: String): Boolean"))
        assertTrue(autoOcr.contains("fun isLikelyCjkNoise(text: String): Boolean"))
        assertTrue(autoOcr.contains("fun isVideoWatermark(candidate: Candidate"))
        val protection = mainFile("java/com/dsa/test02/TextProtectionPolicy.kt") ?: return
        assertTrue(protection.contains("object TextProtectionPolicy"))
        val glossary = mainFile("java/com/dsa/test02/Glossary.kt") ?: return
        assertTrue(glossary.contains("object Glossary"))
        // v1.41 새 파일이 순수 Kotlin(Android import 없음)인지 확인합니다.
        val guard = mainFile("java/com/dsa/test02/AutoLanguageGuard.kt") ?: return
        assertFalse(guard.contains("import android"))
        val font = mainFile("java/com/dsa/test02/ReadableFontPolicy.kt") ?: return
        assertFalse(font.contains("import android"))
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
