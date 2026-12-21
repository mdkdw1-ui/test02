package com.dsa.test02

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class V120LogicTest {

    // ------------------------------------------------------------ 언어 선택

    @Test
    fun detectsLanguageByScript() {
        assertEquals(LanguageCatalog.ZH, LanguageCatalog.detectLanguage("你好世界"))
        assertEquals(LanguageCatalog.JA, LanguageCatalog.detectLanguage("こんにちは世界"))
        assertEquals(LanguageCatalog.KO, LanguageCatalog.detectLanguage("안녕하세요"))
        assertEquals(LanguageCatalog.EN, LanguageCatalog.detectLanguage("hello world"))
        assertEquals(LanguageCatalog.ZH, LanguageCatalog.detectLanguage("你好 hello"))
    }

    @Test
    fun autoSourceResolvesByTextButExplicitSourceWins() {
        assertEquals(LanguageCatalog.ZH, LanguageCatalog.resolveSource(LanguageCatalog.AUTO, "你好"))
        assertEquals(LanguageCatalog.JA, LanguageCatalog.resolveSource(LanguageCatalog.AUTO, "テキスト"))
        assertEquals(LanguageCatalog.EN, LanguageCatalog.resolveSource(LanguageCatalog.EN, "你好"))
    }

    @Test
    fun normalizesLanguageCodes() {
        assertEquals(LanguageCatalog.ZH, LanguageCatalog.normalizeSource("zh-CN"))
        assertEquals(LanguageCatalog.JA, LanguageCatalog.normalizeSource("JP"))
        assertEquals(LanguageCatalog.AUTO, LanguageCatalog.normalizeSource("nonsense"))
        assertEquals(LanguageCatalog.KO, LanguageCatalog.normalizeTarget("bogus"))
        assertEquals(LanguageCatalog.EN, LanguageCatalog.normalizeTarget("en"))
    }

    @Test
    fun ocrKindFollowsSourceLanguage() {
        assertEquals(LanguageCatalog.OcrKind.AUTO, LanguageCatalog.ocrKind("auto"))
        assertEquals(LanguageCatalog.OcrKind.CHINESE, LanguageCatalog.ocrKind("zh"))
        assertEquals(LanguageCatalog.OcrKind.JAPANESE, LanguageCatalog.ocrKind("ja"))
        assertEquals(LanguageCatalog.OcrKind.KOREAN, LanguageCatalog.ocrKind("ko"))
        assertEquals(LanguageCatalog.OcrKind.LATIN, LanguageCatalog.ocrKind("en"))
    }

    @Test
    fun engineSpecificLanguageCodes() {
        assertEquals("zh-CN|ko", LanguageCatalog.myMemoryPair("zh", "ko"))
        assertEquals("ja|en", LanguageCatalog.myMemoryPair("ja", "en"))
        assertEquals("zh-CN", LanguageCatalog.googleCode("zh"))
        assertEquals("ko", LanguageCatalog.googleCode("ko"))
        assertEquals("kor", LanguageCatalog.baiduCode("ko"))
        assertEquals("jp", LanguageCatalog.baiduCode("ja"))
        assertEquals("zh", LanguageCatalog.baiduCode("zh"))
        assertEquals("ja", LanguageCatalog.mlKitTag("ja"))
        assertEquals("", LanguageCatalog.mlKitTag("auto"))
    }

    @Test
    fun downloadLanguagesSkipEnglish() {
        assertEquals(listOf("zh", "ko"), LanguageCatalog.requiredDownloadLanguages("zh", "ko"))
        assertEquals(listOf("ko"), LanguageCatalog.requiredDownloadLanguages("en", "ko"))
        assertEquals(listOf("zh"), LanguageCatalog.requiredDownloadLanguages("zh", "en"))
        val auto = LanguageCatalog.requiredDownloadLanguages("auto", "ko")
        assertTrue(auto.containsAll(listOf("zh", "ja", "ko")))
        assertFalse(auto.contains("en"))
    }

    @Test
    fun engineNamesAreStable() {
        assertEquals(TranslationEngines.AUTO, TranslationEngines.normalize("bogus"))
        assertEquals(TranslationEngines.LOCAL, TranslationEngines.normalize(" LOCAL "))
        for (engine in TranslationEngines.all) {
            assertTrue(TranslationEngines.displayName(engine).isNotBlank())
        }
    }

    @Test
    fun cacheKeyChangesWithLanguageOrEngine() {
        val base = TranslationConfig(sourceLang = "zh", targetLang = "ko", engine = "local")
        val otherTarget = base.copy(targetLang = "en")
        val otherEngine = base.copy(engine = "mymemory")
        val otherServer = base.copy(endpoint = "https://example.com/t")
        assertNotEquals(base.cacheKey(), otherTarget.cacheKey())
        assertNotEquals(base.cacheKey(), otherEngine.cacheKey())
        assertNotEquals(base.cacheKey(), otherServer.cacheKey())
        assertEquals(base.cacheKey(), base.copy().cacheKey())
    }

    @Test
    fun baiduSignatureMatchesMd5Vector() {
        // md5("appid" + "你好" + "salt" + "key")
        assertEquals(
            "c1a10f1adffed9d013b60a7942fab26c",
            TranslationSignatures.baiduSign("appid", "你好", "salt", "key")
        )
    }

    @Test
    fun customPairIsUsedByEndpointPolicy() {
        val url = EndpointPolicy.buildUrl("", "こんにちは", LanguageCatalog.myMemoryPair("ja", "ko"))
        assertTrue(url.contains("&langpair=ja|ko"))
    }

    // ------------------------------------------------------------ 화면 이동 감지

    private fun grid(values: IntArray, width: Int = 400, height: Int = 400): LuminanceGrid =
        LuminanceGrid(width, height, values)

    @Test
    fun identicalScreensHaveZeroChange() {
        val anchor = grid(IntArray(16) { 100 })
        val live = grid(IntArray(16) { 100 })
        val visible = BooleanArray(16) { true }
        assertEquals(0f, ScreenMotionPolicy.changedFraction(anchor, live, visible), 0.0001f)
        assertFalse(ScreenMotionPolicy.shouldHide(0f))
    }

    @Test
    fun changedCellsRaiseFractionAndTriggerHide() {
        val anchor = grid(IntArray(16) { 100 })
        val live = grid(IntArray(16) { if (it < 4) 250 else 100 })
        val visible = BooleanArray(16) { true }
        val fraction = ScreenMotionPolicy.changedFraction(anchor, live, visible)
        assertEquals(4f / 16f, fraction, 0.0001f)
        assertTrue(ScreenMotionPolicy.shouldHide(fraction))
    }

    @Test
    fun maskedCellsAreIgnored() {
        val anchor = grid(IntArray(16) { 100 })
        val live = grid(IntArray(16) { if (it < 4) 250 else 100 })
        val visible = BooleanArray(16) { it >= 4 }
        assertEquals(0f, ScreenMotionPolicy.changedFraction(anchor, live, visible), 0.0001f)
    }

    @Test
    fun sizeChangeCountsAsFullChange() {
        val anchor = grid(IntArray(16) { 100 }, width = 400, height = 400)
        val rotated = grid(IntArray(16) { 100 }, width = 800, height = 400)
        val visible = BooleanArray(16) { true }
        assertEquals(1f, ScreenMotionPolicy.changedFraction(anchor, rotated, visible), 0.0001f)
    }

    @Test
    fun overlayBoxesAreMaskedFromComparison() {
        // 4x4 격자, 400x400 화면: 표본 좌표는 50,150,250,350
        val rect = MotionRect(240, 0, 360, 400)
        val visible = ScreenMotionPolicy.maskForRects(4, 400, 400, listOf(rect), padPx = 8)
        var visibleCount = 0
        for (gy in 0 until 4) {
            for (gx in 0 until 4) {
                val maskedExpected = gx >= 2
                assertEquals(
                    "cell($gx,$gy)",
                    !maskedExpected,
                    visible[gy * 4 + gx]
                )
                if (visible[gy * 4 + gx]) visibleCount++
            }
        }
        assertEquals(8, visibleCount)
    }

    @Test
    fun samplePointsStayInsideScreen() {
        for (i in 0 until ScreenMotionPolicy.GRID) {
            val p = ScreenMotionPolicy.samplePoint(i, 1080)
            assertTrue(p in 0 until 1080)
        }
        assertEquals(0, ScreenMotionPolicy.samplePoint(0, 0))
    }
}
