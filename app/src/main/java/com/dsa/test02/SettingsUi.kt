package com.dsa.test02

/**
 * v1.26: 설정 화면 상단의 **상태 배너** 규칙.
 *
 * v1.25까지 설정 화면은 라벨·스피너·버튼이 세로로 늘어선 목록이라, 지금 어떤 엔진으로
 * 어느 언어를 번역하는지, 화면 공유가 살아 있는지 한눈에 보이지 않았습니다.
 * v1.26은 화면 맨 위에 카드형 배너를 두고
 * - 번역 엔진, 원문 → 번역 언어, 화면 공유 상태를 한 줄씩,
 * - 상태에 맞는 색(실행 중=초록, 끊김=노랑, 권한 필요=회색/스카이)과
 * - 지금 눌러야 할 버튼 이름
 * 을 정합니다.
 *
 * Android 클래스에 기대지 않는 순수 코틀린이라 JVM 단위 테스트([V126LogicTest])로
 * 문구·색·상태 전이를 검증합니다.
 */
object SettingsStatus {
    /** 화면 공유·오버레이 권한 상태. */
    enum class CaptureState {
        /** 오버레이 권한과 화면 공유가 모두 살아 있음. */
        LIVE,

        /** 서비스는 살아 있지만 화면 공유 토큰이 끊김(프로세스 재시작 등). */
        STALE,

        /** 화면 공유를 아직 허용하지 않음. */
        NEEDS_PERMISSION,

        /** '다른 앱 위에 표시' 권한이 없음. */
        NEEDS_OVERLAY
    }

    data class Banner(
        val engineLabel: String,
        val languageLabel: String,
        val captureLabel: String,
        val state: CaptureState,
        val accent: Int,
        val actionLabel: String,
        val detail: String
    )

    /** 배너에 쓰는 짧은 엔진 이름(스피너의 긴 이름과 달리 한눈에 읽히게). */
    fun engineShortLabel(engine: String): String = when (TranslationEngines.normalize(engine)) {
        TranslationEngines.AUTO -> "자동"
        TranslationEngines.EDGE -> "Edge 무료"
        TranslationEngines.LOCAL -> "로컬 ML Kit"
        TranslationEngines.AI -> "AI"
        TranslationEngines.MYMEMORY -> "MyMemory"
        TranslationEngines.BAIDU -> "바이두"
        TranslationEngines.GOOGLE -> "Google"
        TranslationEngines.CUSTOM -> "사용자 서버"
        else -> "자동"
    }

    /** AI 엔진이면 제공자 이름까지 붙입니다(AI 번역 · Groq). */
    fun engineLabel(config: TranslationConfig): String {
        val base = engineShortLabel(config.engine)
        if (TranslationEngines.normalize(config.engine) != TranslationEngines.AI) return base
        return "$base · ${AiTranslation.displayName(config.aiProvider)}"
    }

    fun languageLabel(source: String, target: String): String =
        "${LanguageCatalog.displayName(source)} → ${LanguageCatalog.displayName(target)}"

    fun captureState(
        overlayAllowed: Boolean,
        projectionActive: Boolean,
        serviceRunning: Boolean
    ): CaptureState = when {
        !overlayAllowed -> CaptureState.NEEDS_OVERLAY
        projectionActive && serviceRunning -> CaptureState.LIVE
        serviceRunning -> CaptureState.STALE
        else -> CaptureState.NEEDS_PERMISSION
    }

    fun captureLabel(state: CaptureState): String = when (state) {
        CaptureState.LIVE -> "화면 공유 실행 중"
        CaptureState.STALE -> "화면 공유 끊김"
        CaptureState.NEEDS_PERMISSION -> "화면 공유 대기"
        CaptureState.NEEDS_OVERLAY -> "표시 권한 필요"
    }

    fun accent(state: CaptureState): Int = when (state) {
        CaptureState.LIVE -> FloatingUiSpec.COL_READY
        CaptureState.STALE -> FloatingUiSpec.COL_WORKING
        CaptureState.NEEDS_PERMISSION -> FloatingUiSpec.COL_SKY
        CaptureState.NEEDS_OVERLAY -> FloatingUiSpec.COL_CORAL
    }

    fun actionLabel(state: CaptureState): String = when (state) {
        CaptureState.LIVE -> "플로팅 버튼 띄우기"
        CaptureState.STALE -> "화면 공유 다시 연결"
        CaptureState.NEEDS_PERMISSION -> "화면 공유 허용하고 시작"
        CaptureState.NEEDS_OVERLAY -> "다른 앱 위에 표시 허용"
    }

    fun detail(state: CaptureState): String = when (state) {
        CaptureState.LIVE -> "화면 공유가 유지되고 있습니다. 플로팅 버튼을 눌러 번역하세요."
        CaptureState.STALE -> "서비스는 살아 있지만 화면 공유가 끊겼습니다. 다시 연결해 주세요."
        CaptureState.NEEDS_PERMISSION -> "화면 공유를 허용하면 플로팅 번역 버튼이 뜹니다."
        CaptureState.NEEDS_OVERLAY -> "'다른 앱 위에 표시'를 허용해야 번역 카드를 띄울 수 있습니다."
    }

    fun banner(
        config: TranslationConfig,
        overlayAllowed: Boolean,
        projectionActive: Boolean,
        serviceRunning: Boolean
    ): Banner {
        val state = captureState(overlayAllowed, projectionActive, serviceRunning)
        return Banner(
            engineLabel = engineLabel(config),
            languageLabel = languageLabel(config.sourceLang, config.targetLang),
            captureLabel = captureLabel(state),
            state = state,
            accent = accent(state),
            actionLabel = actionLabel(state),
            detail = detail(state)
        )
    }

    /** 배너 셋째 줄: 캐시에 쌓인 문장 수(재번역이 즉시 되는지 체감용). */
    fun cacheLabel(entries: Int): String =
        if (entries <= 0) "번역 캐시 비어 있음" else "번역 캐시 ${entries}문장"
}

/**
 * v1.27: 설정 화면의 "번역 상자 모양" 항목 문구.
 * 기본값은 원본 배경색에 맞추는 [OverlayStyleModes.ADAPTIVE], 원하면 기존 다크 카드로 바꿉니다.
 */
object OverlayStyleSetting {
    const val TITLE = "번역 상자 모양"
    const val SUBTITLE = "원문 자리에 번역문을 얹는 방식을 고릅니다."
    const val ADAPTIVE_LABEL = "화면 맞춤 (원본 배경색)"
    const val DARK_CARD_LABEL = "다크 카드 (기존)"

    val options: List<String> = OverlayStyleModes.all

    fun optionLabel(mode: String): String = when (OverlayStyleModes.normalize(mode)) {
        OverlayStyleModes.DARK_CARD -> DARK_CARD_LABEL
        else -> ADAPTIVE_LABEL
    }

    fun description(mode: String): String = when (OverlayStyleModes.normalize(mode)) {
        OverlayStyleModes.DARK_CARD ->
            "v1.26까지의 다크 네이비 카드·스카이블루 테두리·그림자를 그대로 사용합니다."
        else ->
            "블록 주변의 원본 배경색을 샘플링해 원문을 지우고 그 자리에 번역문을 얹습니다. " +
                "사진·복잡한 배경에서는 반투명 배경과 글자 외곽선으로 가독성을 지킵니다."
    }

    fun indexOf(mode: String): Int =
        options.indexOf(OverlayStyleModes.normalize(mode)).coerceAtLeast(0)
}

/**
 * v1.26 설정 화면의 카드형 레이아웃 값.
 *
 * 화면을 카드로 나누고, 카드마다 제목·설명·내용을 같은 여백으로 배치합니다.
 * 값은 MainActivity 가 그리고, 단위 테스트가 명암비·여백·모서리 하한을 검사합니다.
 */
object SettingsLayoutSpec {
    /** 카드 모서리(둘레) dp. */
    const val CARD_RADIUS_DP = 20

    /** 카드 안쪽 여백 dp(좌우/위아래). */
    const val CARD_PAD_X_DP = 18
    const val CARD_PAD_Y_DP = 16

    /** 카드 사이 간격 dp. */
    const val CARD_GAP_DP = 14

    /** 화면 전체 좌우 여백 dp. */
    const val SCREEN_PAD_DP = 16

    /** 카드 배경(거의 흰색 톤의 라이트 카드). */
    val CARD_BG: Int = 0xFFFFFFFF.toInt()

    /** 카드 테두리(아주 옅은 회색). */
    val CARD_STROKE: Int = 0xFFE3E8F2.toInt()

    /** 화면 배경(아주 옅은 블루그레이). */
    val SCREEN_BG: Int = 0xFFF3F5FA.toInt()

    /** 카드 제목 색. */
    val TITLE: Int = 0xFF1B1F2A.toInt()

    /** 카드 설명·보조 글자 색. */
    val SUBTITLE: Int = 0xFF5A6376.toInt()

    /** 강조 글자(링크·상태) 색. */
    val ACCENT: Int = 0xFF2E6BE6.toInt()

    // 글자 크기(sp)
    const val HERO_TITLE_SP = 21f
    const val HERO_SUB_SP = 12.5f
    const val CARD_TITLE_SP = 14.5f
    const val CARD_BODY_SP = 13f
    const val CAPTION_SP = 11.5f

    /** 상태 점 지름 dp. */
    const val STATUS_DOT_DP = 9

    /** 기본 버튼 높이 dp(누르기 편한 크기). */
    const val BUTTON_HEIGHT_DP = 46

    /** 배경 위 카드 글자 명암비(월등히 읽히는지 확인용). */
    fun contrast(a: Int, b: Int): Double = BlockOverlayStyle.contrastRatio(a, b)

    // ---------------------------------------------------------- v1.33 고급화 값

    /** 히어로 카드 모서리(dp). */
    const val HERO_RADIUS_DP = 24

    /** 상태 문구 색(흰 카드 위에서 4.5:1 이상). */
    val OK: Int = 0xFF0F7A52.toInt()
    val WARN: Int = 0xFF9A5B00.toInt()

    /** 입력칸 배경(포커스 전/후). */
    val FIELD_BG: Int = 0xFFF7F9FE.toInt()
    val FIELD_BG_FOCUS: Int = 0xFFFFFFFF.toInt()

    /** 카드·히어로·버튼 그림자 높이(dp). */
    const val CARD_ELEVATION_DP = 3f
    const val HERO_ELEVATION_DP = 8f
    const val BUTTON_ELEVATION_DP = 2f

    /** 카드 제목 앞 강조 막대 크기(dp). */
    const val ACCENT_BAR_WIDTH_DP = 4
    const val ACCENT_BAR_HEIGHT_DP = 16
}


/**
 * v1.33: 설정 카드마다 제목 앞에 두는 작은 그라데이션 강조 막대 색.
 * 같은 브랜드 계열 안에서 섹션을 색으로 구분합니다.
 */
object SettingsPalette {
    val LANGUAGE: Pair<Int, Int> = FloatingUiSpec.COL_INDIGO to FloatingUiSpec.COL_SKY
    val ACCESSIBILITY: Pair<Int, Int> = FloatingUiSpec.COL_TEAL to FloatingUiSpec.COL_EMERALD
    val OVERLAY: Pair<Int, Int> = FloatingUiSpec.COL_VIOLET to FloatingUiSpec.COL_MAGENTA
    val ENGINE: Pair<Int, Int> = FloatingUiSpec.COL_INDIGO_DEEP to FloatingUiSpec.COL_BLUE_DEEP
    val AI: Pair<Int, Int> = FloatingUiSpec.COL_VIOLET to FloatingUiSpec.COL_BLUE_DEEP
    val ADVANCED: Pair<Int, Int> = FloatingUiSpec.COL_AMBER to FloatingUiSpec.COL_ORANGE
    val TOOLS: Pair<Int, Int> = FloatingUiSpec.COL_BLUE_DEEP to FloatingUiSpec.COL_SKY
    /** v1.34: 동영상 자동 번역 카드(틸 → 에메랄드 그린). */
    val VIDEO: Pair<Int, Int> = FloatingUiSpec.COL_TEAL to FloatingUiSpec.COL_EMERALD
    /** v1.36: 외형(테마·불투명도·글자·원문 함께) 카드. */
    val APPEARANCE: Pair<Int, Int> = FloatingUiSpec.COL_MAGENTA to FloatingUiSpec.COL_VIOLET

    val all: List<Pair<Int, Int>> = listOf(
        LANGUAGE, ACCESSIBILITY, OVERLAY, VIDEO, APPEARANCE, ENGINE, AI, ADVANCED, TOOLS
    )
}

/**
 * v1.34 → v1.35: 동영상 자동 번역 모드의 설정 화면·플로팅 메뉴 문구와 기본값.
 *
 * - 플로팅 메뉴의 한 줄 토글과 설정 화면 체크박스가 같은 SharedPreferences 키([KEY_VIDEO_AUTO])를 씁니다.
 * - v1.35: 기본 영역은 [DEFAULT_AREA] = 하단 자막 영역(화면 아래 42%)입니다.
 *   v1.34에서 저장해 둔 `video_area`(= 전체 화면) 값은 쓰지 않고 새 키 [KEY_VIDEO_AREA_V135]부터 읽습니다.
 *   그래서 설정을 직접 바꾸지 않은 기존 사용자도 자막 영역 기본값(빠른 모드)을 바로 씁니다.
 */
object VideoModeSetting {
    const val KEY_VIDEO_AUTO = "video_auto"
    const val KEY_VIDEO_AREA = "video_area"

    /** v1.35: 영역 설정 새 키(기본값 하단 자막). 설정 화면에서 전체 화면을 고르면 이 키에 저장됩니다. */
    const val KEY_VIDEO_AREA_V135 = "video_area_v135"

    const val TITLE = "동영상 자동 번역"
    const val SUBTITLE = "동영상을 보는 동안 0.3초마다 자막 영역을 바뀐 만큼만 읽어 영·중·일 자막을 자동으로 번역합니다."
    const val ENABLE_LABEL = "동영상 자동 번역 켜기 (영·중·일 자동 감지)"
    const val AREA_TITLE = "읽을 영역"

    /** 플로팅 메뉴의 원탭 토글 줄 이름. */
    const val MENU_LABEL = "동영상 자동 번역"

    /** 플로팅 메뉴 헤더·상태 표시에 쓰는 켜짐 문구. */
    const val STATUS_LINE = "영상 자동 중 · 영/중/일 감지"
    const val CHIP_LABEL = "영상 자동 중"

    /** 메뉴 토글 줄 오른쪽 표시. */
    const val ON_LABEL = "켜짐"
    const val OFF_LABEL = "꺼짐"

    const val START_MESSAGE = "영상 자동 번역 켜짐 · 영/중/일 감지 · 0.3초마다"
    const val STOP_MESSAGE = "영상 자동 번역 꺼짐"

    const val AREA_FULL_LABEL = "전체 화면 (화면 글자 + 자막)"
    const val AREA_SUBTITLE_LABEL = "하단 자막 영역 (화면 아래 42% · 기본)"

    val areaModes: List<String> = VideoAutoPolicy.areaModes

    fun normalizeArea(mode: String?): String = VideoAutoPolicy.normalizeArea(mode)

    fun areaLabel(mode: String): String = when (normalizeArea(mode)) {
        VideoAutoPolicy.AREA_SUBTITLE -> AREA_SUBTITLE_LABEL
        VideoAutoPolicy.AREA_CUSTOM -> "지정 영역 (플로팅 메뉴에서 드래그)"
        else -> AREA_FULL_LABEL
    }

    fun indexOfArea(mode: String?): Int {
        val normalized = normalizeArea(mode)
        // v1.36: 지정 영역은 설정 드롭다운에 별도 항목이 없으므로 하단 자막(기본) 줄로 보여 줍니다.
        if (normalized == VideoAutoPolicy.AREA_CUSTOM) {
            return areaModes.indexOf(VideoAutoPolicy.AREA_SUBTITLE).coerceAtLeast(0)
        }
        return areaModes.indexOf(normalized).coerceAtLeast(0)
    }

    fun areaDescription(mode: String): String = when (normalizeArea(mode)) {
        VideoAutoPolicy.AREA_SUBTITLE ->
            "화면 아래 42%의 자막 영역만 읽고, 바뀐 프레임만 OCR해 번역이 빠릅니다(기본). " +
                "동영상 속 간판·메시지 같은 화면 글자까지 번역하려면 읽을 영역에서 전체 화면을 고르세요."
        VideoAutoPolicy.AREA_CUSTOM ->
            "플로팅 메뉴의 ‘지정 영역 자동 번역’에서 드래그한 네모만 0.3초마다 다시 읽어 번역합니다."
        else ->
            "화면 전체를 읽어 동영상 속 간판·메시지 같은 화면 글자와 자막을 모두 번역합니다(자막 영역보다 느립니다)."
    }

    fun toggleTrailing(running: Boolean): String = if (running) ON_LABEL else OFF_LABEL

    /** 동영상 자동 모드가 켜졌을 때만 보여 줄 상태 문구. 꺼져 있으면 null. */
    fun statusLine(running: Boolean): String? = if (running) STATUS_LINE else null

    fun startMessage(areaMode: String): String = "$START_MESSAGE · ${areaLabel(areaMode)}"
}

/**
 * v1.36: 설정 화면의 '외형 · 글자 · 원문 함께' 카드 문구.
 * 번역 상자 테마·배경 불투명도·글자 크기·원문 함께 보기·자동 읽기(TTS)를 고릅니다.
 */
object AppearanceSetting {
    const val TITLE = "외형 · 글자 · 원문 함께"
    const val SUBTITLE = "번역 상자의 색상 테마·배경 불투명도·글자 크기와 원문 함께 보기·자동 읽기를 정합니다."
    const val THEME_LABEL = "색상 테마"
    const val OPACITY_LABEL = "배경 불투명도 (다크 카드)"
    const val FONT_LABEL = "글자 크기"
    const val BILINGUAL_LABEL = "원문과 번역을 함께 보기 (원문 위치 카드 · 결과 창)"
    const val AUTO_SPEAK_LABEL = "번역이 끝나면 자동으로 읽어주기 (TTS)"

    val themes: List<String> = OverlayThemes.all
    val opacityOptions: List<Int> = OverlayAppearancePolicy.opacityOptions
    val fontScaleOptions: List<Int> = OverlayAppearancePolicy.fontScaleOptions

    fun themeLabel(theme: String): String = OverlayThemes.displayName(theme)

    fun opacityLabel(percent: Int): String = OverlayAppearancePolicy.opacityLabel(percent)

    fun fontScaleLabel(percent: Int): String = OverlayAppearancePolicy.fontScaleLabel(percent)

    fun indexOfTheme(theme: String?): Int =
        themes.indexOf(OverlayThemes.normalize(theme)).coerceAtLeast(0)

    fun indexOfOpacity(percent: Int): Int {
        val clamped = OverlayAppearancePolicy.clampOpacity(percent)
        return opacityOptions.indexOf(clamped).let { if (it >= 0) it else opacityOptions.indexOf(100) }
    }

    fun indexOfFontScale(percent: Int): Int {
        val clamped = OverlayAppearancePolicy.clampFontScale(percent)
        return fontScaleOptions.indexOf(clamped).let { if (it >= 0) it else fontScaleOptions.indexOf(100) }
    }

    fun description(appearance: OverlayAppearance): String =
        OverlayAppearancePolicy.summary(appearance) +
            " · 화면 맞춤 모드는 원문이 비치지 않도록 항상 100% 불투명을 유지하며, " +
            "불투명도·테마는 다크 카드에 적용됩니다."
}
