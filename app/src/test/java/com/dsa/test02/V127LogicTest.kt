package com.dsa.test02

import android.content.SharedPreferences
import android.graphics.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * v1.27: 화면 맞춤 오버레이(Adaptive) 테스트.
 *
 * - 블록 주변 바깥 2~4px 링·내부 격자 샘플링 좌표([AdaptiveSampleGrid])
 * - 배경 대표색·분산·단순/복잡 판정([AdaptiveOverlayPolicy])
 * - 글자색 추정·명암비 4.5 보정
 * - 복잡한 배경의 반투명(82~88%) 배경 + 흑/백 외곽선
 * - 화면 맞춤 모드 설정 기본값·직렬화([OverlayStyleModes], [TranslationConfigStore])
 * - 버전 값이 build.gradle.kts 와 같은지
 */
class V127LogicTest {

    // ------------------------------------------------------------ 버전

    @Test
    fun versionIsAtLeast127() {
        // v1.28에서 버전이 올라가 "127 이상 + build.gradle 일치"로 완화합니다(V125·V126과 같은 방식).
        assertTrue(AppBrand.VERSION_CODE >= 127)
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

    // ------------------------------------------------------------ 스타일 모드·설정

    @Test
    fun overlayStyleDefaultsToAdaptive() {
        assertEquals(OverlayStyleModes.ADAPTIVE, OverlayStyleModes.normalize(null))
        assertEquals(OverlayStyleModes.ADAPTIVE, OverlayStyleModes.normalize(""))
        assertEquals(OverlayStyleModes.ADAPTIVE, OverlayStyleModes.normalize("nonsense"))
        assertEquals(OverlayStyleModes.ADAPTIVE, OverlayStyleModes.normalize(" ADAPTIVE "))
        assertEquals(OverlayStyleModes.DARK_CARD, OverlayStyleModes.normalize("DARK_CARD"))
        assertTrue(OverlayStyleModes.isAdaptive(OverlayStyleModes.ADAPTIVE))
        assertFalse(OverlayStyleModes.isAdaptive(OverlayStyleModes.DARK_CARD))
        assertEquals(listOf(OverlayStyleModes.ADAPTIVE, OverlayStyleModes.DARK_CARD), OverlayStyleModes.all)
        assertEquals(OverlayStyleModes.ADAPTIVE, TranslationConfig().overlayStyle)
    }

    @Test
    fun overlayStyleSettingLabelsAreClear() {
        assertEquals("화면 맞춤 (원본 배경색)", OverlayStyleSetting.optionLabel(OverlayStyleModes.ADAPTIVE))
        assertEquals("다크 카드 (기존)", OverlayStyleSetting.optionLabel(OverlayStyleModes.DARK_CARD))
        assertEquals("화면 맞춤 (원본 배경색)", OverlayStyleSetting.optionLabel("unknown"))
        assertTrue(OverlayStyleSetting.description(OverlayStyleModes.ADAPTIVE).contains("배경색"))
        assertTrue(OverlayStyleSetting.description(OverlayStyleModes.DARK_CARD).contains("다크"))
        assertEquals(0, OverlayStyleSetting.indexOf(OverlayStyleModes.ADAPTIVE))
        assertEquals(1, OverlayStyleSetting.indexOf(OverlayStyleModes.DARK_CARD))
        assertEquals(2, OverlayStyleSetting.options.size)
    }

    @Test
    fun overlayStyleSettingIsSerialized() {
        val prefs = FakeSharedPreferences()
        // 저장된 값이 없으면 기본값은 화면 맞춤입니다.
        assertEquals(OverlayStyleModes.ADAPTIVE, TranslationConfigStore.load(prefs).overlayStyle)

        val base = TranslationConfigStore.load(prefs)
        val saved = base.copy(
            sourceLang = LanguageCatalog.ZH,
            targetLang = LanguageCatalog.KO,
            engine = TranslationEngines.EDGE,
            overlayStyle = OverlayStyleModes.DARK_CARD
        )
        TranslationConfigStore.save(prefs, saved)
        val loaded = TranslationConfigStore.load(prefs)
        assertEquals(OverlayStyleModes.DARK_CARD, loaded.overlayStyle)
        assertEquals(LanguageCatalog.ZH, loaded.sourceLang)
        assertEquals(TranslationEngines.EDGE, loaded.engine)

        // 알 수 없는 값은 화면 맞춤(기본)으로 정리됩니다.
        val invalid = FakeSharedPreferences()
        invalid.edit().putString("overlay_style", "bogus").apply()
        assertEquals(OverlayStyleModes.ADAPTIVE, TranslationConfigStore.load(invalid).overlayStyle)

        // 다시 화면 맞춤으로 저장해도 그대로 읽힙니다.
        TranslationConfigStore.save(prefs, saved.copy(overlayStyle = OverlayStyleModes.ADAPTIVE))
        assertEquals(OverlayStyleModes.ADAPTIVE, TranslationConfigStore.load(prefs).overlayStyle)
    }

    @Test
    fun overlayStyleDoesNotChangeTranslationCacheKey() {
        val adaptive = TranslationConfig(overlayStyle = OverlayStyleModes.ADAPTIVE)
        val dark = adaptive.copy(overlayStyle = OverlayStyleModes.DARK_CARD)
        // 상자 모양은 번역문 내용과 무관하므로 같은 문장 캐시를 그대로 씁니다.
        assertEquals(adaptive.cacheKey(), dark.cacheKey())
    }

    // ------------------------------------------------------------ 샘플링 좌표

    @Test
    fun ringSamplingStaysInOuterBand() {
        val left = 100
        val top = 50
        val right = 200
        val bottom = 90
        val points = AdaptiveSampleGrid.ringPoints(left, top, right, bottom)
        assertTrue("링 표본이 있어야 합니다", points.isNotEmpty())
        val inner = AdaptiveOverlaySpec.RING_INNER_PX
        val outer = AdaptiveOverlaySpec.RING_OUTER_PX
        for (point in points) {
            assertTrue("바깥 링을 벗어났습니다: $point", point.x in (left - outer) until (right + outer))
            assertTrue("바깥 링을 벗어났습니다: $point", point.y in (top - outer) until (bottom + outer))
            val inInnerCut = point.x >= left - inner && point.x < right + inner &&
                point.y >= top - inner && point.y < bottom + inner
            assertFalse("상자 안쪽/안티앨리어싱 영역은 링 표본에서 빠져야 합니다: $point", inInnerCut)
        }
        assertTrue("바깥 2~4px 링 폭이 좁아야 합니다", outer - inner == 2)
    }

    @Test
    fun innerSamplingStaysInsideBoxAndIsBounded() {
        val points = AdaptiveSampleGrid.innerPoints(10, 20, 310, 220)
        assertTrue(points.isNotEmpty())
        assertTrue("격자 최대 칸 수를 넘지 않습니다", points.size <= AdaptiveOverlaySpec.MAX_SAMPLE_GRID * AdaptiveOverlaySpec.MAX_SAMPLE_GRID)
        for (point in points) {
            assertTrue(point.x in 10 until 310)
            assertTrue(point.y in 20 until 220)
        }
        // 작은 상자도 격자보다 작으면 픽셀 크기만큼만 뽑습니다.
        val tiny = AdaptiveSampleGrid.innerPoints(0, 0, 4, 3)
        assertEquals(12, tiny.size)
    }

    // ------------------------------------------------------------ 배경 판정

    @Test
    fun specTokensAreInRequestedRanges() {
        // v1.28: 복잡한 배경도 100% 불투명으로 덮어 원문 비침을 없앴습니다.
        val alpha = (AdaptiveOverlaySpec.BUSY_BACKGROUND_ALPHA * 100.0 / 255.0)
        assertTrue("복잡한 배경 알파 $alpha% 는 95~100%", alpha in 95.0..100.0)
        assertTrue(AdaptiveOverlaySpec.SIMPLE_CORNER_DP in 0f..3f)
        assertEquals(0f, AdaptiveOverlaySpec.MIN_BOX_WIDTH_DP, 0.001f)
        assertTrue(AdaptiveOverlaySpec.SIMPLE_PAD_X_DP <= 3f)
        assertTrue(AdaptiveOverlaySpec.SIMPLE_PAD_Y_DP <= 2f)
        assertTrue(AdaptiveOverlaySpec.BUSY_STROKE_WIDTH_DP > 0f)
        assertTrue("v1.28 대비 하한 6.0 이상", AdaptiveOverlaySpec.MIN_CONTRAST >= 6.0)
        assertTrue("v1.28 세로 성장 한도 3.0 이상", AdaptiveOverlaySpec.MAX_BOX_GROWTH >= 3.0f)
        assertTrue(AdaptiveOverlaySpec.ERASE_MARGIN_DP in 3.5f..6.0f)
        assertTrue(AdaptiveOverlaySpec.MAX_FONT_HEIGHT_RATIO >= 0.95f)
    }

    @Test
    fun simpleWhiteBackgroundIsErasedOpaquely() {
        val white = 0xFFFFFFFF.toInt()
        val black = 0xFF000000.toInt()
        val edge = IntArray(24) { white }
        val inner = IntArray(64) { index -> if (index % 4 == 0) black else white }
        val style = AdaptiveOverlayPolicy.resolve(
            AdaptiveSample(edge, inner, boxWidthPx = 220, boxHeightPx = 44)
        )
        assertFalse("단순 배경으로 판정되어야 합니다", style.busy)
        assertTrue(style.sampled)
        assertEquals(white, style.backgroundColor)
        assertEquals("단순 배경은 원문을 완전히 지웁니다", 0xFF, BlockOverlayStyle.alphaOf(style.backgroundColor))
        assertTrue("모서리는 0~3dp", style.cornerDp in 0f..3f)
        assertTrue("여백 최소화", style.padXDp <= 3f && style.padYDp <= 2f)
        assertEquals("최소 폭을 강제하지 않습니다", 0f, style.minBoxWidthDp, 0.001f)
        assertEquals("단순 배경은 외곽선 없음", 0f, style.strokeWidthDp, 0.001f)
        val ratio = BlockOverlayStyle.contrastRatio(style.textColor, style.backgroundColor)
        assertTrue("글자 대비 $ratio 는 ${AdaptiveOverlaySpec.MIN_CONTRAST} 이상", ratio >= AdaptiveOverlaySpec.MIN_CONTRAST)
        assertTrue("밝은 배경에는 어두운 글자", BlockOverlayStyle.relativeLuminance(style.textColor) < 0.2)
    }

    @Test
    fun simpleDarkBackgroundGetsLightText() {
        val bg = 0xFF1E2430.toInt()
        val light = 0xFFF8FAFC.toInt()
        val edge = IntArray(20) { bg }
        val inner = IntArray(64) { index -> if (index % 5 == 0) light else bg }
        val style = AdaptiveOverlayPolicy.resolve(
            AdaptiveSample(edge, inner, boxWidthPx = 180, boxHeightPx = 36)
        )
        assertFalse(style.busy)
        assertEquals(bg, style.backgroundColor)
        assertTrue("어두운 배경에는 밝은 글자", BlockOverlayStyle.relativeLuminance(style.textColor) > 0.6)
        assertTrue(BlockOverlayStyle.contrastRatio(style.textColor, style.backgroundColor) >= AdaptiveOverlaySpec.MIN_CONTRAST)
    }

    @Test
    fun estimatedTextColorKeepsOriginalHueWhenContrastIsEnough() {
        val white = 0xFFFFFFFF.toInt()
        // v1.28: 하한이 6.0으로 올라가 흰 배경과 6.0 이상 대비가 나는 진한 파랑을 씁니다.
        val blue = 0xFF1D4ED8.toInt()
        val edge = IntArray(20) { white }
        val inner = IntArray(64) { index -> if (index % 2 == 0) blue else white }
        val style = AdaptiveOverlayPolicy.resolve(
            AdaptiveSample(edge, inner, boxWidthPx = 200, boxHeightPx = 40)
        )
        assertFalse(style.busy)
        assertEquals("대비가 충분한 원문 파란 글자색을 살립니다", blue, style.textColor)
        assertTrue(BlockOverlayStyle.contrastRatio(style.textColor, style.backgroundColor) >= AdaptiveOverlaySpec.MIN_CONTRAST)
    }

    @Test
    fun lowContrastOriginalTextIsCorrectedToDark() {
        val bg = 0xFFD1D5DB.toInt()
        val gray = 0xFF9CA3AF.toInt()
        val edge = IntArray(20) { bg }
        val inner = IntArray(64) { index -> if (index % 2 == 0) gray else bg }
        val style = AdaptiveOverlayPolicy.resolve(
            AdaptiveSample(edge, inner, boxWidthPx = 200, boxHeightPx = 40)
        )
        assertFalse(style.busy)
        // 원래 회색 글자(#9CA3AF)는 배경과 대비가 6.0 미만이라 #111827로 보정됩니다.
        assertEquals(AdaptiveOverlaySpec.DARK_TEXT, style.textColor)
        val ratio = BlockOverlayStyle.contrastRatio(style.textColor, style.backgroundColor)
        assertTrue("보정 후 대비 $ratio", ratio >= AdaptiveOverlaySpec.MIN_CONTRAST)
    }

    @Test
    fun ensureReadablePairMeetsThresholdAcrossLuminanceRange() {
        // v1.28: 중간 휘도 배경은 글자색만으로 6.0에 닿지 않으므로 배경까지 함께 보정합니다.
        val mid = 0xFF7A7A7A.toInt()
        val pair = AdaptiveOverlayPolicy.ensureReadablePair(0xFF777777.toInt(), mid)
        val ratio = BlockOverlayStyle.contrastRatio(pair.textColor, pair.backgroundColor)
        assertTrue("중간 휘도 배경에서도 대비 $ratio >= ${AdaptiveOverlaySpec.MIN_CONTRAST}", ratio >= AdaptiveOverlaySpec.MIN_CONTRAST)
        assertTrue(
            "보정 글자색은 #111827·흰색·순흑 중 하나",
            pair.textColor == AdaptiveOverlaySpec.DARK_TEXT ||
                pair.textColor == AdaptiveOverlaySpec.LIGHT_TEXT ||
                pair.textColor == AdaptiveOverlaySpec.DEEP_DARK_TEXT
        )
        // 밝은 배경은 #111827, 어두운 배경은 흰색.
        assertEquals(
            AdaptiveOverlaySpec.DARK_TEXT,
            AdaptiveOverlayPolicy.readableTextColor(0xFFF8FAFC.toInt())
        )
        assertEquals(
            AdaptiveOverlaySpec.LIGHT_TEXT,
            AdaptiveOverlayPolicy.readableTextColor(0xFF111827.toInt())
        )
        // 밝은 배경·어두운 배경은 배경색을 그대로 두고 글자색만 바꿉니다.
        val lightPair = AdaptiveOverlayPolicy.ensureReadablePair(0xFFAAAAAA.toInt(), 0xFFFFFFFF.toInt())
        assertEquals(0xFFFFFFFF.toInt(), lightPair.backgroundColor)
        assertEquals(AdaptiveOverlaySpec.DARK_TEXT, lightPair.textColor)
        val darkPair = AdaptiveOverlayPolicy.ensureReadablePair(0xFF777777.toInt(), 0xFF111827.toInt())
        assertEquals(0xFF111827.toInt(), darkPair.backgroundColor)
        assertEquals(AdaptiveOverlaySpec.LIGHT_TEXT, darkPair.textColor)
    }

    @Test
    fun busyPhotoBackgroundUsesOpaqueFillAndStroke() {
        val colors = intArrayOf(
            0xFFB91C1C.toInt(), 0xFF16A34A.toInt(), 0xFF1D4ED8.toInt(), 0xFFEAB308.toInt(),
            0xFF9333EA.toInt(), 0xFF0891B2.toInt(), 0xFFEA580C.toInt(), 0xFFDB2777.toInt(),
            0xFF000000.toInt(), 0xFFFFFFFF.toInt(), 0xFF4B5563.toInt(), 0xFFA3E635.toInt()
        )
        val edge = IntArray(48) { colors[it % colors.size] }
        val inner = IntArray(64) { colors[(it * 7) % colors.size] }
        val style = AdaptiveOverlayPolicy.resolve(
            AdaptiveSample(edge, inner, boxWidthPx = 160, boxHeightPx = 60)
        )
        assertTrue("복잡한 배경으로 판정되어야 합니다", style.busy)
        val alpha = BlockOverlayStyle.alphaOf(style.backgroundColor)
        assertTrue("v1.28 원문 비침 제거: 알파 $alpha 는 100%", alpha == 0xFF)
        assertTrue("얇은 글자 외곽선을 씁니다", style.strokeWidthDp > 0f && style.strokeWidthDp <= 2f)
        assertTrue(
            "외곽선은 흑 또는 백",
            style.strokeColor == AdaptiveOverlaySpec.DARK_STROKE ||
                style.strokeColor == AdaptiveOverlaySpec.LIGHT_STROKE
        )
        assertTrue("외곽선은 글자색과 달라야 합니다", style.strokeColor != style.textColor)
        val bgOpaque = style.backgroundColor or 0xFF000000.toInt()
        assertTrue(
            "글자 대비 >= ${AdaptiveOverlaySpec.MIN_CONTRAST}",
            BlockOverlayStyle.contrastRatio(style.textColor, bgOpaque) >= AdaptiveOverlaySpec.MIN_CONTRAST
        )
        assertTrue(style.cornerDp <= 6f)
    }

    @Test
    fun gradientBackgroundIsClassifiedAsBusy() {
        val edge = IntArray(32) { index ->
            val v = index * 255 / 31
            0xFF000000.toInt() or (v shl 16) or (v shl 8) or v
        }
        val inner = IntArray(32) { index ->
            val v = index * 255 / 31
            0xFF000000.toInt() or (v shl 16) or (v shl 8) or v
        }
        val style = AdaptiveOverlayPolicy.resolve(
            AdaptiveSample(edge, inner, boxWidthPx = 200, boxHeightPx = 50)
        )
        assertTrue("그라데이션은 복잡한 배경으로 봅니다", style.busy)
    }

    @Test
    fun backgroundEstimateReportsDominanceAndVariance() {
        val white = 0xFFFFFFFF.toInt()
        val solid = AdaptiveOverlayPolicy.estimateBackground(IntArray(16) { white })
        assertEquals(1f, solid.dominance, 0.001f)
        assertEquals(0f, solid.lumaStdDev, 0.001f)
        assertEquals(0f, solid.channelDeviation, 0.001f)
        assertEquals(1f, solid.confidence, 0.001f)
        assertEquals(white, solid.rgb)

        val mixed = AdaptiveOverlayPolicy.estimateBackground(
            intArrayOf(white, 0xFF000000.toInt(), 0xFFFF0000.toInt(), 0xFF0000FF.toInt())
        )
        assertTrue(mixed.dominance < 0.5f)
        assertTrue(mixed.lumaStdDev > 0.1f)
        assertTrue(mixed.confidence < solid.confidence)
    }

    @Test
    fun fallbackStyleIsSafeWhenSamplingFails() {
        val style = AdaptiveOverlayPolicy.resolve(
            AdaptiveSample(IntArray(0), IntArray(0), boxWidthPx = 100, boxHeightPx = 30)
        )
        assertFalse(style.sampled)
        assertEquals(0xFF, BlockOverlayStyle.alphaOf(style.backgroundColor))
        assertTrue(BlockOverlayStyle.contrastRatio(style.textColor, style.backgroundColor) >= AdaptiveOverlaySpec.MIN_CONTRAST)
        assertFalse(style.busy)
        assertEquals("샘플 실패 기본값", AdaptiveOverlayPolicy.fallback(), style)
    }

    // ------------------------------------------------------------ 레이아웃·데이터 전달

    @Test
    fun adaptiveLayoutUsesSmallPaddingAndCappedGrowth() {
        val plan = BlockTextLayout.plan(
            textLength = 80,
            boxWidthPx = 60,
            boxHeightPx = 20,
            maxFontPx = 17f,
            minFontPx = 10f,
            padXOverride = 2f,
            padYOverride = 1f,
            maxBoxGrowth = AdaptiveOverlaySpec.MAX_BOX_GROWTH
        )
        assertEquals(2f, plan.padXPx, 0.001f)
        assertEquals(1f, plan.padYPx, 0.001f)
        assertTrue(
            "세로 성장은 ${AdaptiveOverlaySpec.MAX_BOX_GROWTH}배 안: ${plan.boxHeightPx}",
            plan.boxHeightPx <= (20 * AdaptiveOverlaySpec.MAX_BOX_GROWTH).toInt()
        )
        // 기본값(다크 카드)은 기존과 같은 여백 계산을 유지합니다.
        val legacy = BlockTextLayout.plan(
            textLength = 80, boxWidthPx = 60, boxHeightPx = 20, maxFontPx = 17f, minFontPx = 10f
        )
        assertEquals((60 * 0.05f), legacy.padXPx, 0.001f)
        assertEquals((20 * 0.10f), legacy.padYPx, 0.001f)
    }

    @Test
    fun translatedBlockCarriesAdaptiveStyle() {
        val style = AdaptiveOverlayPolicy.fallback()
        val raw = RawLine("원문", Rect(0, 0, 10, 10))
        assertNull(raw.style)
        val styledRaw = RawLine("원문", Rect(0, 0, 10, 10), style)
        assertEquals(style, styledRaw.style)
        val plain = TranslatedBlock(Rect(0, 0, 10, 10), "원문", "번역")
        assertNull(plain.style)
        val styled = TranslatedBlock(Rect(0, 0, 10, 10), "원문", "번역", style)
        assertEquals(style, styled.style)
        assertNotNull(styled.style)
    }

    // ------------------------------------------------------------ 도우미

    /** 안드로이드 SharedPreferences 를 흉내 내는 메모리 구현(직렬화 테스트용). */
    private class FakeSharedPreferences : SharedPreferences {
        private val values = HashMap<String, Any?>()

        override fun getAll(): MutableMap<String, *> = HashMap(values)

        override fun getString(key: String?, defValue: String?): String? =
            values[key] as? String ?: defValue

        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            (values[key] as? Set<String>)?.toMutableSet() ?: defValues

        override fun getInt(key: String?, defValue: Int): Int =
            values[key] as? Int ?: defValue

        override fun getLong(key: String?, defValue: Long): Long =
            values[key] as? Long ?: defValue

        override fun getFloat(key: String?, defValue: Float): Float =
            values[key] as? Float ?: defValue

        override fun getBoolean(key: String?, defValue: Boolean): Boolean =
            values[key] as? Boolean ?: defValue

        override fun contains(key: String?): Boolean = values.containsKey(key)

        override fun edit(): SharedPreferences.Editor = FakeEditor(values)

        override fun registerOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?
        ) = Unit

        override fun unregisterOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?
        ) = Unit
    }

    private class FakeEditor(
        private val values: MutableMap<String, Any?>
    ) : SharedPreferences.Editor {
        private val pending = HashMap<String, Any?>()
        private val removals = HashSet<String>()
        private var cleared = false

        override fun putString(key: String?, value: String?): SharedPreferences.Editor {
            pending[key!!] = value
            return this
        }

        override fun putStringSet(
            key: String?,
            values: MutableSet<String>?
        ): SharedPreferences.Editor {
            pending[key!!] = values?.toSet()
            return this
        }

        override fun putInt(key: String?, value: Int): SharedPreferences.Editor {
            pending[key!!] = value
            return this
        }

        override fun putLong(key: String?, value: Long): SharedPreferences.Editor {
            pending[key!!] = value
            return this
        }

        override fun putFloat(key: String?, value: Float): SharedPreferences.Editor {
            pending[key!!] = value
            return this
        }

        override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor {
            pending[key!!] = value
            return this
        }

        override fun remove(key: String?): SharedPreferences.Editor {
            removals.add(key!!)
            pending.remove(key)
            return this
        }

        override fun clear(): SharedPreferences.Editor {
            cleared = true
            pending.clear()
            removals.clear()
            return this
        }

        override fun commit(): Boolean {
            applyChanges()
            return true
        }

        override fun apply() {
            applyChanges()
        }

        private fun applyChanges() {
            if (cleared) values.clear()
            for (key in removals) values.remove(key)
            values.putAll(pending)
            pending.clear()
            removals.clear()
            cleared = false
        }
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
