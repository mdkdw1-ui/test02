package com.dsa.test02

import android.content.SharedPreferences

/**
 * v1.36: 번역 상자 외형 설정 — 색상 테마·배경 불투명도·글자 크기·원문 함께 보기·자동 읽기.
 *
 * - 테마([OverlayThemes]): 글래스 네이비(기본)·미드나잇 블랙·오션 블루·바이올렛·라이트 카드.
 *   모든 테마는 어두운 배경 위 흰 글자 또는 밝은 배경 위 진한 글자로 4.5:1 이상 대비를 유지합니다.
 * - 배경 불투명도(60~100%): 다크 카드 모드의 배경 알파를 조절합니다.
 *   (원문을 지우는 '화면 맞춤' 모드는 원문 비침을 막기 위해 항상 100% 불투명을 유지합니다.)
 * - 글자 크기(80~140%): 번역 카드 글자 크기 배수.
 * - 원문 함께 보기([OverlayAppearance.bilingual]): 카드와 결과 창에 원문을 번역문과 함께 표시합니다.
 * - 번역 읽어주기([OverlayAppearance.autoSpeak]): 번역이 끝나면 자동으로 소리 내어 읽습니다.
 *
 * Android 클래스에 기대지 않는 순수 코틀린이라 JVM 단위 테스트([V136LogicTest])로 검증합니다.
 */
data class OverlayAppearance(
    val theme: String = OverlayThemes.GLASS,
    val bgOpacity: Int = OverlayAppearancePolicy.DEFAULT_OPACITY,
    val fontScale: Int = OverlayAppearancePolicy.DEFAULT_FONT_SCALE,
    val bilingual: Boolean = false,
    val autoSpeak: Boolean = false
) {
    fun normalized(): OverlayAppearance = copy(
        theme = OverlayThemes.normalize(theme),
        bgOpacity = OverlayAppearancePolicy.clampOpacity(bgOpacity),
        fontScale = OverlayAppearancePolicy.clampFontScale(fontScale)
    )

    /** 렌더 서명 비교용 문자열. 이 값이 바뀌면 번역 상자를 다시 그립니다. */
    fun signature(): String =
        "${OverlayThemes.normalize(theme)}|${OverlayAppearancePolicy.clampOpacity(bgOpacity)}|" +
            "${OverlayAppearancePolicy.clampFontScale(fontScale)}|$bilingual"
}

/** 번역 카드 색 팔레트 한 벌. */
data class OverlayPalette(
    val top: Int,
    val bottom: Int,
    val border: Int,
    val text: Int,
    val dimText: Int,
    val accent: Int
)

object OverlayThemes {
    const val GLASS = "glass"
    const val MIDNIGHT = "midnight"
    const val OCEAN = "ocean"
    const val VIOLET = "violet"
    const val LIGHT = "light"

    val all: List<String> = listOf(GLASS, MIDNIGHT, OCEAN, VIOLET, LIGHT)

    fun normalize(value: String?): String {
        val v = value?.trim()?.lowercase() ?: return GLASS
        return if (v in all) v else GLASS
    }

    fun displayName(theme: String): String = when (normalize(theme)) {
        MIDNIGHT -> "미드나잇 블랙"
        OCEAN -> "오션 블루"
        VIOLET -> "바이올렛"
        LIGHT -> "라이트 카드"
        else -> "글래스 네이비"
    }

    /**
     * 테마별 불투명 기준 색. 실제 그릴 때는 [OverlayAppearancePolicy.cardColors] 가
     * 배경 알파에 설정 불투명도를 입혀 돌려줍니다.
     */
    fun palette(theme: String): OverlayPalette = when (normalize(theme)) {
        MIDNIGHT -> OverlayPalette(
            top = 0xFF0B0F1A.toInt(), bottom = 0xFF05070D.toInt(),
            border = 0x80A5B4FC.toInt(), text = 0xFFF8FAFC.toInt(),
            dimText = 0xFFA7B0C8.toInt(), accent = 0xFF818CF8.toInt()
        )
        OCEAN -> OverlayPalette(
            top = 0xFF0C2C3E.toInt(), bottom = 0xFF061622.toInt(),
            border = 0x8038BDF8.toInt(), text = 0xFFE0F7FF.toInt(),
            dimText = 0xFF9CC7DC.toInt(), accent = 0xFF38BDF8.toInt()
        )
        VIOLET -> OverlayPalette(
            top = 0xFF241645.toInt(), bottom = 0xFF120B29.toInt(),
            border = 0x80C4B5FD.toInt(), text = 0xFFF5F3FF.toInt(),
            dimText = 0xFFC0B6DC.toInt(), accent = 0xFFA78BFA.toInt()
        )
        LIGHT -> OverlayPalette(
            top = 0xFFFFFFFF.toInt(), bottom = 0xFFF1F5F9.toInt(),
            border = 0x802563EB.toInt(), text = 0xFF0F172A.toInt(),
            dimText = 0xFF475569.toInt(), accent = 0xFF2563EB.toInt()
        )
        else -> OverlayPalette(
            top = 0xFF182236.toInt(), bottom = 0xFF0D1420.toInt(),
            border = 0x8060A5FA.toInt(), text = 0xFFF8FAFC.toInt(),
            dimText = 0xFFB8C4DC.toInt(), accent = 0xFF60A5FA.toInt()
        )
    }
}

object OverlayAppearancePolicy {
    const val MIN_OPACITY = 60
    const val MAX_OPACITY = 100
    const val DEFAULT_OPACITY = 100
    const val MIN_FONT_SCALE = 80
    const val MAX_FONT_SCALE = 140
    const val DEFAULT_FONT_SCALE = 100

    /** v1.36: 원문과 번역문 사이 간격(dp). */
    const val BILINGUAL_GAP_DP = 2f

    val opacityOptions: List<Int> = listOf(100, 90, 80, 70, 60)
    val fontScaleOptions: List<Int> = listOf(80, 100, 120, 140)

    fun clampOpacity(percent: Int): Int = percent.coerceIn(MIN_OPACITY, MAX_OPACITY)

    fun clampFontScale(percent: Int): Int = percent.coerceIn(MIN_FONT_SCALE, MAX_FONT_SCALE)

    fun opacityLabel(percent: Int): String {
        val p = clampOpacity(percent)
        return when (p) {
            100 -> "100% · 완전 불투명 (기본)"
            60 -> "60% · 많이 비침"
            else -> "${p}% · 살짝 비침"
        }
    }

    fun fontScaleLabel(percent: Int): String = when (clampFontScale(percent)) {
        80 -> "80% · 작게"
        100 -> "100% · 기본"
        120 -> "120% · 크게"
        140 -> "140% · 아주 크게"
        else -> "${clampFontScale(percent)}%"
    }

    /** 불투명도 퍼센트(60~100) → 알파(0x99~0xFF). */
    fun alphaForOpacity(percent: Int): Int {
        val p = clampOpacity(percent)
        return ((p * 255 + 50) / 100).coerceIn(0x99, 0xFF)
    }

    /** [color] 의 RGB 는 두고 알파만 [percent] 불투명도로 바꿉니다. */
    fun withOpacity(color: Int, percent: Int): Int =
        (alphaForOpacity(percent) shl 24) or (color and 0x00FFFFFF)

    /** 테마+불투명도를 반영한 카드 색 한 벌. */
    fun cardColors(theme: String, opacityPercent: Int): OverlayPalette {
        val base = OverlayThemes.palette(theme)
        return base.copy(
            top = withOpacity(base.top, opacityPercent),
            bottom = withOpacity(base.bottom, opacityPercent)
        )
    }

    /** 원문 함께 보기용 보조 글자색(테마 보조색을 충분히 밝게/어둡게 유지). */
    fun secondaryTextColor(theme: String): Int = OverlayThemes.palette(theme).dimText

    fun fontScaleFactor(percent: Int): Float = clampFontScale(percent) / 100f

    /**
     * 테마의 불투명 배경과 글자색 명암비(1~21).
     * 카드가 화면 위에서 읽히는지 테스트가 확인합니다.
     */
    fun contrastRatio(theme: String): Double {
        val palette = OverlayThemes.palette(theme)
        val top = BlockOverlayStyle.contrastRatio(palette.text, palette.top)
        val bottom = BlockOverlayStyle.contrastRatio(palette.text, palette.bottom)
        return minOf(top, bottom)
    }

    /** 설정 화면·상태 표시용 요약: `글래스 네이비 · 100% · 글자 100% · 원문 함께`. */
    fun summary(appearance: OverlayAppearance): String {
        val a = appearance.normalized()
        val parts = ArrayList<String>(4)
        parts.add(OverlayThemes.displayName(a.theme))
        parts.add("불투명 ${a.bgOpacity}%")
        parts.add("글자 ${a.fontScale}%")
        if (a.bilingual) parts.add("원문 함께")
        if (a.autoSpeak) parts.add("자동 읽기")
        return parts.joinToString(" · ")
    }
}

/**
 * v1.43: 플로팅 메뉴의 '상자 투명도' 한 줄로 다크 카드 배경 불투명도를 빠르게 돌리는 규칙.
 *
 * 설정 화면을 열지 않고도 번역 상자 뒤의 내용이 살짝 보이는지를
 * 100% → 80% → 60% → 100% 순서로 한 번 누를 때마다 낮춥니다.
 * 원문을 지우는 '화면 맞춤' 모드는 원문 비침 방지를 위해 항상 100% 불투명이므로,
 * 그 모드에서는 저장값만 바꿔 두고 왜 지금 안 보이는지 안내합니다.
 */
object OverlayQuickOpacity {
    /** 한 번 누를 때 돌아가는 불투명도 단계(%). */
    val steps: List<Int> = listOf(100, 80, 60)

    /** 지금 값의 다음 단계. 목록에 없는 값(90·70 등)은 그보다 낮은 가장 가까운 단계로 갑니다. */
    fun next(current: Int): Int {
        val clamped = OverlayAppearancePolicy.clampOpacity(current)
        val index = steps.indexOf(clamped)
        if (index < 0) return steps.firstOrNull { it < clamped } ?: steps.first()
        return steps[(index + 1) % steps.size]
    }

    /** 메뉴 줄 오른쪽에 붙는 짧은 표시(`80%`). */
    fun label(percent: Int): String = "${OverlayAppearancePolicy.clampOpacity(percent)}%"

    /** 바꿨을 때 잠깐 띄우는 안내 문구. */
    fun appliedMessage(percent: Int, styleMode: String): String {
        val p = OverlayAppearancePolicy.clampOpacity(percent)
        return if (OverlayStyleModes.isAdaptive(styleMode)) {
            "화면 맞춤 상자는 항상 100% 불투명 · 다크 카드로 바꾸면 투명도 ${p}%가 보여요"
        } else {
            "번역 상자 투명도 ${p}% · 다시 누르면 다음 단계"
        }
    }
}

/** SharedPreferences 저장소(키 이름만 모아 둔 순수 상수 + 읽기/쓰기). */
object AppearanceStore {
    const val KEY_THEME = "overlay_theme"
    const val KEY_OPACITY = "overlay_bg_opacity"
    const val KEY_FONT_SCALE = "overlay_font_scale"
    const val KEY_BILINGUAL = "overlay_bilingual"
    const val KEY_AUTO_SPEAK = "tts_auto_speak"

    fun load(prefs: SharedPreferences): OverlayAppearance = OverlayAppearance(
        theme = OverlayThemes.normalize(prefs.getString(KEY_THEME, OverlayThemes.GLASS)),
        bgOpacity = OverlayAppearancePolicy.clampOpacity(
            prefs.getInt(KEY_OPACITY, OverlayAppearancePolicy.DEFAULT_OPACITY)
        ),
        fontScale = OverlayAppearancePolicy.clampFontScale(
            prefs.getInt(KEY_FONT_SCALE, OverlayAppearancePolicy.DEFAULT_FONT_SCALE)
        ),
        bilingual = prefs.getBoolean(KEY_BILINGUAL, false),
        autoSpeak = prefs.getBoolean(KEY_AUTO_SPEAK, false)
    ).normalized()

    fun save(prefs: SharedPreferences, appearance: OverlayAppearance) {
        val a = appearance.normalized()
        prefs.edit()
            .putString(KEY_THEME, a.theme)
            .putInt(KEY_OPACITY, a.bgOpacity)
            .putInt(KEY_FONT_SCALE, a.fontScale)
            .putBoolean(KEY_BILINGUAL, a.bilingual)
            .putBoolean(KEY_AUTO_SPEAK, a.autoSpeak)
            .apply()
    }
}
