package com.dsa.test02

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.widget.FrameLayout
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView

/**
 * 설정·권한 화면 (v1.26 카드형).
 *
 * v1.25까지는 라벨과 입력칸이 세로로 늘어선 목록이라, 지금 어떤 엔진·언어로 번역하는지,
 * 화면 공유가 살아 있는지 한눈에 보이지 않았습니다. v1.26은
 * - 맨 위에 **상태 배너 카드**(엔진 · 언어 · 화면 공유 상태 + 지금 눌러야 할 버튼),
 * - 그 아래를 **언어 / 번역 엔진 / AI 번역 / 고급 / 도구** 카드로 나눠
 * 같은 여백·같은 제목 규칙으로 정리했습니다.
 *
 * 실제 캡처와 번역은 [CaptureService]가 맡고, 여기서는 권한을 받아 서비스를 띄우는 일과
 * 설정 저장만 합니다.
 */
class MainActivity : Activity() {
    private lateinit var resultView: TextView
    private lateinit var endpointView: EditText
    private lateinit var baiduAppIdView: EditText
    private lateinit var baiduKeyView: EditText
    private lateinit var aiProviderSpinner: Spinner
    private lateinit var aiEndpointView: EditText
    private lateinit var aiModelView: EditText
    private lateinit var aiKeyView: EditText
    private lateinit var partialView: CheckBox
    private lateinit var testView: TextView
    private lateinit var modelView: TextView
    private lateinit var sourceSpinner: Spinner
    private lateinit var targetSpinner: Spinner
    private lateinit var engineSpinner: Spinner
    private lateinit var overlayStyleSpinner: Spinner
    // v1.34: 동영상 자동 번역 설정
    private lateinit var videoAreaSpinner: Spinner
    private var videoUiReady = false
    // v1.36: 외형(테마·불투명도·글자 크기·원문 함께·자동 읽기)
    private lateinit var themeSpinner: Spinner
    private lateinit var opacitySpinner: Spinner
    private lateinit var fontScaleSpinner: Spinner
    private lateinit var bilingualCheck: CheckBox
    private lateinit var autoSpeakCheck: CheckBox
    private lateinit var appearanceNote: TextView
    private var appearanceUiReady = false

    // 상태 배너(히어로 카드)에서 갱신하는 뷰들
    private lateinit var heroEngineView: TextView
    private lateinit var heroLangView: TextView
    private lateinit var heroCaptureView: TextView
    private lateinit var heroDetailView: TextView
    private lateinit var heroActionView: TextView
    private lateinit var heroDotView: View
    private lateinit var heroCacheView: TextView
    private lateinit var accessibilityStatusView: TextView

    private val handler = Handler(Looper.getMainLooper())
    // v1.43: 카드 제목 → 카드 뷰. 히어로 아래 '빠른 이동' 칩이 이 카드로 스크롤합니다.
    private val cardJumpTargets = ArrayList<Pair<View, String>>()

    // 자동 권한 흐름 단계: 0=시작 전, 1=다른 앱 위에 표시 화면으로 보냄,
    // 2=화면 공유를 이미 요청함(허용/거부 후 다시 자동으로 묻지 않음)
    private var permissionStage = 0
    // 서비스(플로팅 버튼)가 보낸 "권한 요청으로 연결" 신호
    private var pendingCaptureRequest = false
    // 제공자 Spinner 의 초기 선택 콜백과 실제 사용자 변경을 구분하기 위한 값
    private var lastAiProvider = AiTranslation.PROVIDER_OPENAI

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences(TranslationConfigStore.PREFS, MODE_PRIVATE)
        val config = TranslationConfigStore.load(prefs)
        lastAiProvider = AiTranslation.normalizeProvider(config.aiProvider)
        pendingCaptureRequest =
            intent?.getBooleanExtra(EXTRA_REQUEST_CAPTURE, false) == true

        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(
                dpInt(SettingsLayoutSpec.SCREEN_PAD_DP.toFloat()),
                dpInt(SettingsLayoutSpec.SCREEN_PAD_DP.toFloat()),
                dpInt(SettingsLayoutSpec.SCREEN_PAD_DP.toFloat()),
                dpInt(28f)
            )
            // v1.33: 아주 옅은 세로 그라데이션 배경으로 카드가 떠 보이게 합니다.
            background = screenGradient()
        }

        // ------------------------------------------------------------ 히어로
        page.addView(buildHero(config))

        // ------------------------------------------------------------ 빠른 이동 (v1.43)
        // 카드가 11개로 길어져 원하는 항목까지 스크롤이 멉니다. 제목을 누르면 그 카드로 미끄러지듯 이동합니다.
        val quickJumpBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(
                dpInt(SettingsLayoutSpec.SCREEN_PAD_DP.toFloat()), dpInt(4f),
                dpInt(SettingsLayoutSpec.SCREEN_PAD_DP.toFloat()), dpInt(4f)
            )
        }
        page.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            clipToPadding = false
            addView(quickJumpBar)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dpInt(10f) }
        })

        // ------------------------------------------------------------ 접근성 오버레이 (v1.30)
        val accessibilityCard = addCard(
            page,
            OverlayRenderPolicy.ACCESSIBILITY_CARD_TITLE,
            OverlayRenderPolicy.ACCESSIBILITY_CARD_SUBTITLE,
            SettingsPalette.ACCESSIBILITY
        )
        accessibilityStatusView = TextView(this).apply {
            val enabled = TranslationAccessibilityService.isRunning()
            text = "상태: ${OverlayRenderPolicy.accessibilityStatusLabel(enabled)}"
            textSize = SettingsLayoutSpec.CARD_BODY_SP
            setTextColor(if (enabled) SettingsLayoutSpec.OK else SettingsLayoutSpec.WARN)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dpInt(8f), 0, 0)
        }
        accessibilityCard.addView(accessibilityStatusView)
        accessibilityCard.addView(actionRow(
            primary = { openAccessibilitySettings() },
            secondary = { openAppDetailsSettings() },
            primaryLabel = "접근성 설정 열기",
            secondaryLabel = "앱 정보 열기"
        ))
        accessibilityCard.addView(TextView(this).apply {
            text = OverlayRenderPolicy.ACCESSIBILITY_GUIDE
            textSize = SettingsLayoutSpec.CAPTION_SP
            setTextColor(SettingsLayoutSpec.SUBTITLE)
            setLineSpacing(dp(2f), 1f)
            setPadding(0, dpInt(8f), 0, 0)
        })

        // ------------------------------------------------------------ 언어
        val langCard = addCard(
            page,
            "언어",
            "화면 원문 언어는 OCR 인식기 선택에, 번역 언어는 결과 언어에 쓰입니다.",
            SettingsPalette.LANGUAGE
        )
        langCard.addView(fieldLabel("화면 원문 언어 (OCR)"))
        sourceSpinner = buildSpinner(
            LanguageCatalog.sourceCodes,
            { LanguageCatalog.displayName(it) },
            LanguageCatalog.sourceCodes.indexOf(config.sourceLang)
        )
        sourceSpinner.onItemSelectedListener = persistOnSelect()
        langCard.addView(spinnerBox(sourceSpinner))
        langCard.addView(fieldLabel("번역할 언어"))
        targetSpinner = buildSpinner(
            LanguageCatalog.targetCodes,
            { LanguageCatalog.displayName(it) },
            LanguageCatalog.targetCodes.indexOf(config.targetLang)
        )
        targetSpinner.onItemSelectedListener = persistOnSelect()
        langCard.addView(spinnerBox(targetSpinner))

        // ------------------------------------------------------------ 번역 상자 모양 (v1.27)
        val overlayCard = addCard(
            page,
            OverlayStyleSetting.TITLE,
            OverlayStyleSetting.SUBTITLE,
            SettingsPalette.OVERLAY
        )
        val overlayNote = TextView(this).apply {
            text = OverlayStyleSetting.description(config.overlayStyle)
            textSize = SettingsLayoutSpec.CAPTION_SP
            setTextColor(SettingsLayoutSpec.SUBTITLE)
            setPadding(0, dpInt(6f), 0, 0)
        }
        overlayStyleSpinner = buildSpinner(
            OverlayStyleSetting.options,
            { OverlayStyleSetting.optionLabel(it) },
            OverlayStyleSetting.indexOf(config.overlayStyle)
        )
        overlayStyleSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                persistConfig()
                refreshStatus()
                overlayNote.text = OverlayStyleSetting.description(currentOverlayStyle())
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        overlayCard.addView(spinnerBox(overlayStyleSpinner))
        overlayCard.addView(overlayNote)

        // ------------------------------------------------------------ 동영상 자동 번역 (v1.34)
        val videoCard = addCard(
            page,
            VideoModeSetting.TITLE,
            VideoModeSetting.SUBTITLE,
            SettingsPalette.VIDEO
        )
        val videoNote = TextView(this).apply {
            textSize = SettingsLayoutSpec.CAPTION_SP
            setTextColor(SettingsLayoutSpec.SUBTITLE)
            setPadding(0, dpInt(6f), 0, 0)
            setLineSpacing(dp(2f), 1f)
        }
        fun refreshVideoNote() {
            val on = prefs.getBoolean(VideoModeSetting.KEY_VIDEO_AUTO, false)
            val area = VideoAutoPolicy.normalizeArea(
                prefs.getString(VideoModeSetting.KEY_VIDEO_AREA_V135, VideoAutoPolicy.DEFAULT_AREA)
            )
            videoNote.text = (if (on) "지금 켜짐 · " else "지금 꺼짐 · ") +
                VideoModeSetting.areaDescription(area) +
                " 영·중·일을 자동으로 감지해 번역하며, 플로팅 메뉴의 '동영상 자동 번역' 줄로도 바로 켜고 끌 수 있습니다."
        }
        val videoCheck = CheckBox(this).apply {
            text = VideoModeSetting.ENABLE_LABEL
            isChecked = prefs.getBoolean(VideoModeSetting.KEY_VIDEO_AUTO, false)
            setTextColor(SettingsLayoutSpec.TITLE)
            textSize = SettingsLayoutSpec.CARD_BODY_SP
            buttonTintList = ColorStateList.valueOf(SettingsLayoutSpec.ACCENT)
        }
        videoCard.addView(videoCheck)
        videoCard.addView(fieldLabel(VideoModeSetting.AREA_TITLE))
        videoAreaSpinner = buildSpinner(
            VideoModeSetting.areaModes,
            { VideoModeSetting.areaLabel(it) },
            VideoModeSetting.indexOfArea(
                prefs.getString(VideoModeSetting.KEY_VIDEO_AREA_V135, VideoAutoPolicy.DEFAULT_AREA).orEmpty()
            )
        )
        videoAreaSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val area = VideoModeSetting.areaModes.getOrElse(position) { VideoAutoPolicy.DEFAULT_AREA }
                prefs.edit().putString(VideoModeSetting.KEY_VIDEO_AREA_V135, area).apply()
                refreshVideoNote()
                if (videoUiReady) notifyServiceRefresh()
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        videoCard.addView(spinnerBox(videoAreaSpinner))
        videoCard.addView(videoNote)
        videoCard.addView(TextView(this).apply {
            text = "지정 영역 자동 번역: 플로팅 메뉴의 ‘지정 영역 자동 번역’을 누른 뒤 화면에서 원하는 네모를 드래그하면 그 영역만 0.3초마다 다시 번역합니다."
            textSize = SettingsLayoutSpec.CAPTION_SP
            setTextColor(SettingsLayoutSpec.SUBTITLE)
            setPadding(0, dpInt(8f), 0, 0)
            setLineSpacing(dp(2f), 1f)
        })
        refreshVideoNote()
        videoCheck.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean(VideoModeSetting.KEY_VIDEO_AUTO, checked).apply()
            refreshVideoNote()
            if (videoUiReady) notifyServiceRefresh()
        }

        // ------------------------------------------------------------ 외형 · 글자 · 원문 함께 (v1.36)
        val initialAppearance = AppearanceStore.load(prefs)
        val appearanceCard = addCard(
            page,
            AppearanceSetting.TITLE,
            AppearanceSetting.SUBTITLE,
            SettingsPalette.APPEARANCE
        )
        appearanceNote = TextView(this).apply {
            text = AppearanceSetting.description(initialAppearance)
            textSize = SettingsLayoutSpec.CAPTION_SP
            setTextColor(SettingsLayoutSpec.SUBTITLE)
            setPadding(0, dpInt(6f), 0, 0)
            setLineSpacing(dp(2f), 1f)
        }
        fun currentAppearance(): OverlayAppearance = OverlayAppearance(
            theme = AppearanceSetting.themes.getOrElse(themeSpinner.selectedItemPosition) { OverlayThemes.GLASS },
            bgOpacity = AppearanceSetting.opacityOptions.getOrElse(opacitySpinner.selectedItemPosition) { 100 },
            fontScale = AppearanceSetting.fontScaleOptions.getOrElse(fontScaleSpinner.selectedItemPosition) { 100 },
            bilingual = bilingualCheck.isChecked,
            autoSpeak = autoSpeakCheck.isChecked
        ).normalized()
        fun saveAppearance() {
            if (!appearanceUiReady) return
            runCatching {
                val appearance = currentAppearance()
                AppearanceStore.save(prefs, appearance)
                appearanceNote.text = AppearanceSetting.description(appearance)
                notifyServiceRefresh()
            }
        }
        appearanceCard.addView(fieldLabel(AppearanceSetting.THEME_LABEL))
        themeSpinner = buildSpinner(
            AppearanceSetting.themes,
            { AppearanceSetting.themeLabel(it) },
            AppearanceSetting.indexOfTheme(initialAppearance.theme)
        )
        themeSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) { saveAppearance() }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        appearanceCard.addView(spinnerBox(themeSpinner))
        appearanceCard.addView(fieldLabel(AppearanceSetting.OPACITY_LABEL))
        opacitySpinner = buildSpinner(
            AppearanceSetting.opacityOptions,
            { AppearanceSetting.opacityLabel(it) },
            AppearanceSetting.indexOfOpacity(initialAppearance.bgOpacity)
        )
        opacitySpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) { saveAppearance() }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        appearanceCard.addView(spinnerBox(opacitySpinner))
        appearanceCard.addView(fieldLabel(AppearanceSetting.FONT_LABEL))
        fontScaleSpinner = buildSpinner(
            AppearanceSetting.fontScaleOptions,
            { AppearanceSetting.fontScaleLabel(it) },
            AppearanceSetting.indexOfFontScale(initialAppearance.fontScale)
        )
        fontScaleSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) { saveAppearance() }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        appearanceCard.addView(spinnerBox(fontScaleSpinner))
        bilingualCheck = CheckBox(this).apply {
            text = AppearanceSetting.BILINGUAL_LABEL
            isChecked = initialAppearance.bilingual
            setTextColor(SettingsLayoutSpec.TITLE)
            textSize = SettingsLayoutSpec.CARD_BODY_SP
            buttonTintList = ColorStateList.valueOf(SettingsLayoutSpec.ACCENT)
            setPadding(0, dpInt(8f), 0, 0)
        }
        bilingualCheck.setOnCheckedChangeListener { _, _ -> saveAppearance() }
        appearanceCard.addView(bilingualCheck)
        autoSpeakCheck = CheckBox(this).apply {
            text = AppearanceSetting.AUTO_SPEAK_LABEL
            isChecked = initialAppearance.autoSpeak
            setTextColor(SettingsLayoutSpec.TITLE)
            textSize = SettingsLayoutSpec.CARD_BODY_SP
            buttonTintList = ColorStateList.valueOf(SettingsLayoutSpec.ACCENT)
        }
        autoSpeakCheck.setOnCheckedChangeListener { _, _ -> saveAppearance() }
        appearanceCard.addView(autoSpeakCheck)
        appearanceCard.addView(appearanceNote)
        appearanceUiReady = true

        // ------------------------------------------------------------ 일본어 OCR 후처리 (v1.37)
        val ocrCard = addCard(
            page,
            OcrSetting.TITLE,
            OcrSetting.SUBTITLE,
            SettingsPalette.OCR
        )
        val ocrNote = TextView(this).apply {
            textSize = SettingsLayoutSpec.CAPTION_SP
            setTextColor(SettingsLayoutSpec.SUBTITLE)
            setPadding(0, dpInt(6f), 0, 0)
            setLineSpacing(dp(2f), 1f)
        }
        val furiganaCheck = CheckBox(this).apply {
            text = OcrSetting.FURIGANA_LABEL
            isChecked = prefs.getBoolean(OcrSetting.KEY_FURIGANA_FILTER, true)
            setTextColor(SettingsLayoutSpec.TITLE)
            textSize = SettingsLayoutSpec.CARD_BODY_SP
            buttonTintList = ColorStateList.valueOf(SettingsLayoutSpec.ACCENT)
        }
        val verticalCheck = CheckBox(this).apply {
            text = OcrSetting.VERTICAL_LABEL
            isChecked = prefs.getBoolean(OcrSetting.KEY_VERTICAL_MERGE, true)
            setTextColor(SettingsLayoutSpec.TITLE)
            textSize = SettingsLayoutSpec.CARD_BODY_SP
            buttonTintList = ColorStateList.valueOf(SettingsLayoutSpec.ACCENT)
        }
        fun refreshOcrNote() {
            ocrNote.text = OcrSetting.summary(
                OcrSetting.loadOptions(furiganaCheck.isChecked, verticalCheck.isChecked)
            ) + " · 후리가나는 본문보다 현저히 작은 가나 전용 블록만 걸러 한국어·영어·중국어 문장은 건드리지 않습니다."
        }
        fun saveOcrOptions() {
            prefs.edit()
                .putBoolean(OcrSetting.KEY_FURIGANA_FILTER, furiganaCheck.isChecked)
                .putBoolean(OcrSetting.KEY_VERTICAL_MERGE, verticalCheck.isChecked)
                .apply()
            Translator.ocrOptions = OcrSetting.loadOptions(furiganaCheck.isChecked, verticalCheck.isChecked)
            refreshOcrNote()
            notifyServiceRefresh()
        }
        furiganaCheck.setOnCheckedChangeListener { _, _ -> saveOcrOptions() }
        verticalCheck.setOnCheckedChangeListener { _, _ -> saveOcrOptions() }
        ocrCard.addView(furiganaCheck)
        ocrCard.addView(verticalCheck)
        refreshOcrNote()
        ocrCard.addView(ocrNote)

        // ------------------------------------------------------------ 용어집 (v1.37)
        var glossary = GlossaryStore.load(prefs)
        val glossaryCard = addCard(
            page,
            GlossarySetting.TITLE,
            GlossarySetting.SUBTITLE,
            SettingsPalette.GLOSSARY
        )
        val glossaryEnableCheck = CheckBox(this).apply {
            text = GlossarySetting.ENABLE_LABEL
            isChecked = prefs.getBoolean(GlossaryStore.KEY_GLOSSARY_ENABLED, true)
            setTextColor(SettingsLayoutSpec.TITLE)
            textSize = SettingsLayoutSpec.CARD_BODY_SP
            buttonTintList = ColorStateList.valueOf(SettingsLayoutSpec.ACCENT)
        }
        val glossaryNote = TextView(this).apply {
            textSize = SettingsLayoutSpec.CAPTION_SP
            setTextColor(SettingsLayoutSpec.SUBTITLE)
            setPadding(0, dpInt(4f), 0, dpInt(4f))
            setLineSpacing(dp(2f), 1f)
        }
        val glossarySourceView = textField(GlossarySetting.SOURCE_HINT, "")
        val glossaryTargetView = textField(GlossarySetting.TARGET_HINT, "")
        val glossaryListContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        val glossaryBulkView = EditText(this).apply {
            hint = GlossarySetting.BULK_HINT
            textSize = SettingsLayoutSpec.CARD_BODY_SP
            setTextColor(SettingsLayoutSpec.TITLE)
            setHintTextColor(SettingsLayoutSpec.SUBTITLE)
            setSingleLine(false)
            minLines = 3
            gravity = Gravity.TOP or Gravity.START
            background = fieldBackground(focused = false)
            setPadding(dpInt(12f), dpInt(11f), dpInt(12f), dpInt(11f))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dpInt(6f) }
            setOnFocusChangeListener { view, hasFocus ->
                view.background = fieldBackground(hasFocus)
            }
        }
        fun refreshGlossaryUi() {
            glossaryNote.text = GlossarySetting.summary(glossary.size, glossaryEnableCheck.isChecked)
            glossaryListContainer.removeAllViews()
            if (glossary.isEmpty) {
                glossaryListContainer.addView(TextView(this).apply {
                    text = GlossarySetting.EMPTY_TEXT
                    textSize = SettingsLayoutSpec.CAPTION_SP
                    setTextColor(SettingsLayoutSpec.SUBTITLE)
                    setPadding(0, dpInt(6f), 0, dpInt(6f))
                })
            } else {
                glossary.entries().forEachIndexed { index, entry ->
                    val row = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(0, dpInt(4f), 0, dpInt(4f))
                    }
                    val label = TextView(this).apply {
                        text = entry.display()
                        textSize = SettingsLayoutSpec.CARD_BODY_SP
                        setTextColor(SettingsLayoutSpec.TITLE)
                        setPadding(0, dpInt(6f), 0, dpInt(6f))
                        isClickable = true
                        contentDescription = "${entry.source} → ${entry.target} 수정"
                        setOnClickListener {
                            glossarySourceView.setText(entry.source)
                            glossaryTargetView.setText(entry.target)
                            glossarySourceView.setSelection(glossarySourceView.text.length)
                        }
                    }
                    row.addView(label, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    row.addView(smallActionLabel(GlossarySetting.EDIT_LABEL, SettingsLayoutSpec.ACCENT) {
                        glossarySourceView.setText(entry.source)
                        glossaryTargetView.setText(entry.target)
                        glossaryTargetView.setSelection(glossaryTargetView.text.length)
                        glossaryNote.text = GlossarySetting.savedMessage(entry.source, entry.target)
                    })
                    row.addView(smallActionLabel(GlossarySetting.DELETE_LABEL, FloatingUiSpec.COL_CORAL) {
                        val source = entry.source
                        glossary.removeAt(index)
                        GlossaryStore.save(prefs, glossary, glossaryEnableCheck.isChecked)
                        refreshGlossaryUi()
                        notifyServiceRefresh()
                        glossaryNote.text = GlossarySetting.deletedMessage(source)
                    })
                    glossaryListContainer.addView(row)
                }
            }
        }
        fun applyGlossaryBulk() {
            val body = glossaryBulkView.text.toString()
            val parsed = Glossary.fromText(body)
            if (parsed.isEmpty && body.isNotBlank()) {
                glossaryNote.text = "읽을 수 있는 용어가 없습니다. '원문=번역' 한 줄씩 넣어 주세요."
                return
            }
            glossary = parsed
            GlossaryStore.save(prefs, glossary, glossaryEnableCheck.isChecked)
            refreshGlossaryUi()
            notifyServiceRefresh()
            glossaryNote.text = GlossarySetting.appliedMessage(glossary.size)
        }
        glossaryEnableCheck.setOnCheckedChangeListener { _, checked ->
            GlossaryStore.save(prefs, glossary, checked)
            refreshGlossaryUi()
            notifyServiceRefresh()
        }
        glossaryCard.addView(glossaryEnableCheck)
        glossaryCard.addView(fieldLabel(GlossarySetting.SOURCE_LABEL))
        glossaryCard.addView(glossarySourceView)
        glossaryCard.addView(fieldLabel(GlossarySetting.TARGET_LABEL))
        glossaryCard.addView(glossaryTargetView)
        glossaryCard.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dpInt(10f), 0, 0)
            addView(actionPill(GlossarySetting.ADD_LABEL, primary = true) {
                val entry = glossary.put(
                    glossarySourceView.text.toString(),
                    glossaryTargetView.text.toString()
                )
                if (entry == null) {
                    glossaryNote.text = "원문 용어와 고정 번역어를 모두 입력해 주세요."
                } else {
                    GlossaryStore.save(prefs, glossary, glossaryEnableCheck.isChecked)
                    refreshGlossaryUi()
                    notifyServiceRefresh()
                    glossaryNote.text = GlossarySetting.savedMessage(entry.source, entry.target)
                }
            }, LinearLayout.LayoutParams(0, dpInt(SettingsLayoutSpec.BUTTON_HEIGHT_DP.toFloat()), 1f))
            addView(actionPill(GlossarySetting.CLEAR_LABEL, primary = false) {
                glossarySourceView.setText("")
                glossaryTargetView.setText("")
            }, LinearLayout.LayoutParams(0, dpInt(SettingsLayoutSpec.BUTTON_HEIGHT_DP.toFloat()), 1f).apply {
                marginStart = dpInt(8f)
            })
        })
        glossaryCard.addView(glossaryNote)
        glossaryCard.addView(fieldLabel(GlossarySetting.LIST_LABEL))
        glossaryCard.addView(glossaryListContainer)
        glossaryCard.addView(fieldLabel(GlossarySetting.BULK_LABEL))
        glossaryCard.addView(glossaryBulkView)
        glossaryCard.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dpInt(10f), 0, 0)
            addView(actionPill(GlossarySetting.FILL_LABEL, primary = false) {
                glossaryBulkView.setText(glossary.exportText())
                glossaryBulkView.setSelection(glossaryBulkView.text.length)
            }, LinearLayout.LayoutParams(0, dpInt(SettingsLayoutSpec.BUTTON_HEIGHT_DP.toFloat()), 1f))
            addView(actionPill(GlossarySetting.APPLY_LABEL, primary = true) {
                applyGlossaryBulk()
            }, LinearLayout.LayoutParams(0, dpInt(SettingsLayoutSpec.BUTTON_HEIGHT_DP.toFloat()), 1f).apply {
                marginStart = dpInt(8f)
            })
        })
        GlossaryHolder.update(glossary, glossaryEnableCheck.isChecked)
        refreshGlossaryUi()

        // ------------------------------------------------------------ 엔진
        val engineCard = addCard(
            page,
            "번역 엔진",
            "자동은 로컬 → Edge 무료 → MyMemory 순서로 시도합니다. 키·결제는 필요 없습니다.",
            SettingsPalette.ENGINE
        )
        engineSpinner = buildSpinner(
            TranslationEngines.all,
            { TranslationEngines.displayName(it) },
            TranslationEngines.all.indexOf(config.engine)
        )
        engineSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                persistConfig()
                refreshStatus()
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        engineCard.addView(spinnerBox(engineSpinner))
        val engineNote = TextView(this).apply {
            text = "Edge 무료는 중국 망에서도 접속되며 여러 줄을 한 요청으로 묶어 번역합니다."
            textSize = SettingsLayoutSpec.CAPTION_SP
            setTextColor(SettingsLayoutSpec.SUBTITLE)
            setPadding(0, dpInt(6f), 0, 0)
        }
        engineCard.addView(engineNote)

        // ------------------------------------------------------------ AI
        val aiCard = addCard(
            page,
            "AI 번역 (선택)",
            "무료 티어 키만 넣으면 사용합니다. 키가 비어 있으면 무료 엔진으로 넘어갑니다.",
            SettingsPalette.AI
        )
        aiProviderSpinner = buildSpinner(
            AiProviders.all,
            { AiTranslation.displayName(it) },
            AiProviders.all.indexOf(AiTranslation.normalizeProvider(config.aiProvider))
        )
        aiCard.addView(spinnerBox(aiProviderSpinner))
        aiEndpointView = textField("주소 (제공자를 고르면 기본값 자동 입력)", config.aiEndpoint)
        aiCard.addView(aiEndpointView)
        aiModelView = textField("모델 (제공자를 고르면 기본값 자동 입력)", config.aiModel)
        aiCard.addView(aiModelView)
        aiKeyView = textField("API 키 (없으면 Edge 무료 번역 사용)", config.aiKey).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        aiCard.addView(aiKeyView)
        aiProviderSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val selected = AiProviders.all.getOrElse(position) { AiTranslation.PROVIDER_OPENAI }
                if (selected == lastAiProvider) return
                lastAiProvider = selected
                // 기존 값이 비어 있거나 이전 프리셋 기본값이었을 때만 새 프리셋 기본값으로 바꿉니다.
                // 사용자가 직접 입력한 주소·모델은 그대로 둡니다.
                val endpoint = AiProviders.endpointForSwitch(selected, aiEndpointView.text.toString())
                val model = AiProviders.modelForSwitch(selected, aiModelView.text.toString())
                aiEndpointView.setText(endpoint)
                aiModelView.setText(model)
                aiEndpointView.setSelection(aiEndpointView.text.length)
                aiModelView.setSelection(aiModelView.text.length)
                // 제공자를 고르면 번역 엔진도 AI 로 맞춰 바로 그 제공자를 쓰게 합니다.
                val aiIndex = TranslationEngines.all.indexOf(TranslationEngines.AI)
                if (aiIndex >= 0 && engineSpinner.selectedItemPosition != aiIndex) {
                    engineSpinner.setSelection(aiIndex)
                }
                persistConfig()
                refreshStatus()
                resultView.text = "${AiTranslation.displayName(selected)} 프리셋을 적용했습니다. " +
                    "주소·모델을 자동으로 채웠습니다(직접 고친 값은 유지)."
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        // ------------------------------------------------------------ 고급
        val advancedCard = addCard(
            page,
            "고급 · 사용자 서버 / 바이두",
            "직접 만든 번역 서버(MyMemory 형식)나 바이두 오픈플랫폼을 쓸 때만 채우세요.",
            SettingsPalette.ADVANCED
        )
        advancedCard.addView(fieldLabel("사용자 번역 서버 주소"))
        endpointView = textField("https://... (MyMemory 형식 q, langpair)", config.endpoint)
        advancedCard.addView(endpointView)
        advancedCard.addView(fieldLabel("바이두 APPID / 키"))
        baiduAppIdView = textField("APPID", config.baiduAppId)
        advancedCard.addView(baiduAppIdView)
        baiduKeyView = textField("키(secretKey)", config.baiduKey)
        advancedCard.addView(baiduKeyView)

        // ------------------------------------------------------------ 도구
        val toolsCard = addCard(
            page,
            "도구 · 확인",
            "설정을 바꾼 뒤 저장하고, 엔진이 실제로 동작하는지 바로 확인할 수 있습니다.",
            SettingsPalette.TOOLS
        )
        partialView = CheckBox(this).apply {
            text = "부분 화면만 (가운데 영역)"
            isChecked = prefs.getBoolean("partial", false)
            setTextColor(SettingsLayoutSpec.TITLE)
            textSize = SettingsLayoutSpec.CARD_BODY_SP
            buttonTintList = ColorStateList.valueOf(SettingsLayoutSpec.ACCENT)
        }
        toolsCard.addView(partialView)
        toolsCard.addView(actionRow(
            primary = { saveSettings() },
            secondary = { downloadLocalModels() },
            primaryLabel = "설정 저장",
            secondaryLabel = "로컬 모델 받기"
        ))
        modelView = captionText()
        toolsCard.addView(modelView)
        toolsCard.addView(actionRow(
            primary = { checkEndpoint() },
            secondary = { requestCapture() },
            primaryLabel = "번역 엔진 확인",
            secondaryLabel = "플로팅 버튼 띄우기"
        ))
        testView = captionText()
        toolsCard.addView(testView)
        resultView = TextView(this).apply {
            text = "플로팅 버튼을 누르고 화면 공유를 허용한 뒤, 번역할 화면으로 이동하세요."
            textSize = SettingsLayoutSpec.CARD_BODY_SP
            setTextColor(SettingsLayoutSpec.TITLE)
            setTextIsSelectable(true)
            setPadding(dpInt(12f), dpInt(10f), dpInt(12f), dpInt(10f))
            background = roundedBackground(0xFFF4F7FE.toInt(), dp(12f), 0xFFDCE6F8.toInt(), dp(1f))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dpInt(10f) }
        }
        toolsCard.addView(resultView)

        val scrollView = ScrollView(this).apply {
            background = screenGradient()
            isFillViewport = true
            addView(page)
        }
        // v1.43: 빠른 이동 칩을 카드 순서대로 붙입니다(누르면 그 카드가 맨 위로 올라옵니다).
        cardJumpTargets.forEachIndexed { index, (card, label) ->
            quickJumpBar.addView(quickJumpChip(label) {
                scrollView.post {
                    scrollView.smoothScrollTo(
                        0,
                        SettingsQuickJump.scrollYFor(
                            card.top,
                            dpInt(SettingsQuickJump.SCROLL_TOP_INSET_DP.toFloat())
                        )
                    )
                }
            }, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                dpInt(SettingsQuickJump.CHIP_HEIGHT_DP.toFloat())
            ).apply {
                if (index > 0) marginStart = dpInt(SettingsQuickJump.CHIP_GAP_DP.toFloat())
            })
        }
        setContentView(scrollView)
        videoUiReady = true
        refreshStatus()
        // 앱 실행 시 권한을 확인하고, 없으면 바로 권한 화면을 엽니다.
        handler.postDelayed({ checkPermissionsOnLaunch() }, 400)
    }

    // ------------------------------------------------------------ 카드형 UI

    private fun buildHero(config: TranslationConfig): View {
        val hero = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            // v1.33: 3색 브랜드 그라데이션 + 스카이 글로우 + 하이라이트 테두리
            background = HeroBackgroundDrawable(dp(HeroStyle.CORNER_DP.toFloat()), dp(1f))
            elevation = dp(SettingsLayoutSpec.HERO_ELEVATION_DP)
            setPadding(dpInt(20f), dpInt(20f), dpInt(20f), dpInt(18f))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dpInt(SettingsLayoutSpec.CARD_GAP_DP.toFloat()) }
        }
        hero.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(BrandTileView(context), LinearLayout.LayoutParams(
                dpInt(HeroStyle.BRAND_TILE_DP.toFloat()),
                dpInt(HeroStyle.BRAND_TILE_DP.toFloat())
            ).apply { marginEnd = dpInt(10f) })
            addView(TextView(context).apply {
                text = AppBrand.NAME
                textSize = SettingsLayoutSpec.HERO_TITLE_SP
                setTextColor(0xFFFFFFFF.toInt())
                setTypeface(typeface, Typeface.BOLD)
                letterSpacing = 0.01f
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(TextView(context).apply {
                text = "v${AppBrand.VERSION_NAME}"
                textSize = SettingsLayoutSpec.CAPTION_SP
                setTextColor(0xFFFFFFFF.toInt())
                setTypeface(typeface, Typeface.BOLD)
                setPadding(dpInt(10f), dpInt(4f), dpInt(10f), dpInt(4f))
                background = roundedBackground(0x33FFFFFF, dp(12f), 0x4DFFFFFF, dp(1f))
            })
        })
        hero.addView(TextView(this).apply {
            text = AppBrand.HEADER_SUBTITLE
            textSize = SettingsLayoutSpec.HERO_SUB_SP
            setTextColor(0xD9FFFFFF.toInt())
            setPadding(0, dpInt(4f), 0, dpInt(10f))
        })
        // v1.36: 기능 요약 알약 칩 한 줄(지정 영역 · 원문 함께/TTS · 다국어)
        hero.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, dpInt(14f))
            val chips = listOf("3×6 고속감지", "후리가나 · 용어집", "다국어 18")
            chips.forEachIndexed { index, label ->
                addView(TextView(context).apply {
                    text = label
                    textSize = 10.5f
                    maxLines = 1
                    isSingleLine = true
                    setTextColor(0xE6FFFFFF.toInt())
                    setTypeface(typeface, Typeface.BOLD)
                    setPadding(dpInt(9f), dpInt(4f), dpInt(9f), dpInt(4f))
                    background = roundedBackground(0x26FFFFFF, dp(11f), 0x40FFFFFF, dp(1f))
                    gravity = Gravity.CENTER
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (index > 0) marginStart = dpInt(6f)
                })
            }
        })

        // 상태 패널: 그라데이션 위에서 글자가 더 또렷하도록 어두운 반투명 유리 패널
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBackground(
                HeroStyle.PANEL_BG, dp(16f), HeroStyle.PANEL_STROKE, dp(1f)
            )
            setPadding(dpInt(14f), dpInt(12f), dpInt(14f), dpInt(12f))
        }
        heroDotView = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                dpInt(SettingsLayoutSpec.STATUS_DOT_DP.toFloat()),
                dpInt(SettingsLayoutSpec.STATUS_DOT_DP.toFloat())
            ).apply { marginEnd = dpInt(8f) }
            background = statusDotDrawable(FloatingUiSpec.COL_SKY, dpInt(11f), 0x80FFFFFF.toInt(), dp(1.5f))
        }
        heroCaptureView = TextView(this).apply {
            text = SettingsStatus.captureLabel(SettingsStatus.CaptureState.NEEDS_PERMISSION)
            textSize = SettingsLayoutSpec.CARD_TITLE_SP
            setTextColor(0xFFFFFFFF.toInt())
            setTypeface(typeface, Typeface.BOLD)
        }
        panel.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(heroDotView)
            addView(heroCaptureView)
        })
        heroEngineView = heroRow(panel, "번역 엔진")
        heroLangView = heroRow(panel, "언어")
        heroCacheView = heroRow(panel, "캐시")
        heroDetailView = TextView(this).apply {
            text = SettingsStatus.detail(SettingsStatus.CaptureState.NEEDS_PERMISSION)
            textSize = SettingsLayoutSpec.CAPTION_SP
            setTextColor(0xE6FFFFFF.toInt())
            setPadding(dpInt(2f), dpInt(8f), 0, 0)
        }
        panel.addView(heroDetailView)
        hero.addView(panel)

        heroActionView = TextView(this).apply {
            text = SettingsStatus.actionLabel(SettingsStatus.CaptureState.NEEDS_PERMISSION)
            textSize = SettingsLayoutSpec.CARD_TITLE_SP
            gravity = Gravity.CENTER
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(FloatingUiSpec.COL_INDIGO_DEEP)
            // v1.33: 흰색→연한 블루 그라데이션 알약 + 누름 효과 + 그림자
            background = gradientRippleBackground(
                0xFFFFFFFF.toInt(), 0xFFEAF1FF.toInt(),
                dp(SettingsLayoutSpec.BUTTON_HEIGHT_DP / 2f), 0x335B4BFF
            )
            elevation = dp(SettingsLayoutSpec.BUTTON_ELEVATION_DP + 1f)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dpInt(SettingsLayoutSpec.BUTTON_HEIGHT_DP.toFloat())
            ).apply { topMargin = dpInt(14f) }
            isClickable = true
            setOnClickListener { requestCapture() }
        }
        hero.addView(heroActionView)
        return hero
    }

    /** 히어로 상태 패널의 "항목 : 값" 한 줄. 값 뷰를 돌려줍니다. */
    private fun heroRow(parent: LinearLayout, label: String): TextView {
        val value = TextView(this).apply {
            text = "-"
            textSize = SettingsLayoutSpec.CARD_BODY_SP
            setTextColor(0xFFFFFFFF.toInt())
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        parent.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dpInt(2f), dpInt(4f), 0, 0)
            addView(TextView(context).apply {
                text = label
                textSize = SettingsLayoutSpec.CAPTION_SP
                setTextColor(0xB8FFFFFF.toInt())
            }, LinearLayout.LayoutParams(dpInt(64f), ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(value, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        })
        return value
    }

    /** 흰 카드 하나를 페이지에 추가하고, 내용을 넣을 컨테이너를 돌려줍니다. */
    private fun addCard(
        page: LinearLayout,
        title: String,
        subtitle: String?,
        accent: Pair<Int, Int> = SettingsPalette.LANGUAGE
    ): LinearLayout {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBackground(
                SettingsLayoutSpec.CARD_BG,
                dp(SettingsLayoutSpec.CARD_RADIUS_DP.toFloat()),
                SettingsLayoutSpec.CARD_STROKE,
                dp(1f)
            )
            elevation = dp(SettingsLayoutSpec.CARD_ELEVATION_DP)
            setPadding(
                dpInt(SettingsLayoutSpec.CARD_PAD_X_DP.toFloat()),
                dpInt(SettingsLayoutSpec.CARD_PAD_Y_DP.toFloat()),
                dpInt(SettingsLayoutSpec.CARD_PAD_X_DP.toFloat()),
                dpInt(SettingsLayoutSpec.CARD_PAD_Y_DP.toFloat())
            )
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dpInt(SettingsLayoutSpec.CARD_GAP_DP.toFloat()) }
        }
        // v1.33: 제목 앞 그라데이션 강조 막대로 섹션을 한눈에 구분
        card.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(View(context).apply {
                background = gradientDrawable(accent.first, accent.second, dp(3f))
            }, LinearLayout.LayoutParams(
                dpInt(SettingsLayoutSpec.ACCENT_BAR_WIDTH_DP.toFloat()),
                dpInt(SettingsLayoutSpec.ACCENT_BAR_HEIGHT_DP.toFloat())
            ).apply { marginEnd = dpInt(9f) })
            addView(TextView(context).apply {
                text = title
                textSize = SettingsLayoutSpec.CARD_TITLE_SP
                setTextColor(SettingsLayoutSpec.TITLE)
                setTypeface(typeface, Typeface.BOLD)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        })
        if (subtitle != null) {
            card.addView(TextView(this).apply {
                text = subtitle
                textSize = SettingsLayoutSpec.CAPTION_SP
                setTextColor(SettingsLayoutSpec.SUBTITLE)
                setLineSpacing(dp(1.5f), 1f)
                setPadding(0, dpInt(4f), 0, dpInt(4f))
            })
        }
        page.addView(card)
        // v1.43: 빠른 이동 칩이 이 카드로 스크롤할 수 있게 제목과 함께 기억합니다.
        cardJumpTargets.add(card to SettingsQuickJump.jumpLabel(title))
        return card
    }

    /** v1.43: 히어로 아래 '빠른 이동' 알약 칩 하나. 왼쪽 작은 그라데이션 점 + 짧은 이름. */
    private fun quickJumpChip(label: String, onClick: () -> Unit): TextView =
        TextView(this).apply {
            text = label
            textSize = SettingsQuickJump.CHIP_TEXT_SP
            gravity = Gravity.CENTER
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(SettingsLayoutSpec.TITLE)
            setPadding(
                dpInt(SettingsQuickJump.CHIP_PAD_X_DP.toFloat()), 0,
                dpInt(SettingsQuickJump.CHIP_PAD_X_DP.toFloat()), 0
            )
            background = rippleBackground(
                SettingsLayoutSpec.FIELD_BG,
                dp(SettingsQuickJump.CHIP_RADIUS_DP.toFloat()),
                0x332E6BE6,
                SettingsLayoutSpec.CARD_STROKE,
                dp(1f)
            )
            elevation = dp(1f)
            setCompoundDrawables(
                gradientDotDrawable(FloatingUiSpec.COL_INDIGO, FloatingUiSpec.COL_SKY, dpInt(7f)),
                null, null, null
            )
            compoundDrawablePadding = dpInt(5f)
            isClickable = true
            contentDescription = "$label 설정으로 이동"
            setOnClickListener { onClick() }
        }

    private fun fieldLabel(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = SettingsLayoutSpec.CAPTION_SP
        setTextColor(SettingsLayoutSpec.SUBTITLE)
        setPadding(0, dpInt(10f), 0, dpInt(3f))
    }

    private fun captionText(): TextView = TextView(this).apply {
        textSize = SettingsLayoutSpec.CAPTION_SP
        setTextColor(SettingsLayoutSpec.SUBTITLE)
        setPadding(0, dpInt(4f), 0, 0)
    }

    private fun textField(hint: String, value: String): EditText = EditText(this).apply {
        this.hint = hint
        setText(value)
        textSize = SettingsLayoutSpec.CARD_BODY_SP
        setTextColor(SettingsLayoutSpec.TITLE)
        setHintTextColor(SettingsLayoutSpec.SUBTITLE)
        setSingleLine(true)
        // v1.33: 포커스가 오면 테두리가 브랜드 색으로 바뀌어 어느 칸을 쓰는지 분명해집니다.
        background = fieldBackground(focused = false)
        setPadding(dpInt(12f), dpInt(11f), dpInt(12f), dpInt(11f))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dpInt(6f) }
        setOnFocusChangeListener { view, hasFocus ->
            view.background = fieldBackground(hasFocus)
        }
    }

    private fun fieldBackground(focused: Boolean): GradientDrawable = roundedBackground(
        if (focused) SettingsLayoutSpec.FIELD_BG_FOCUS else SettingsLayoutSpec.FIELD_BG,
        dp(12f),
        if (focused) SettingsLayoutSpec.ACCENT else SettingsLayoutSpec.CARD_STROKE,
        dp(if (focused) 1.6f else 1f)
    )

    /** v1.33: 메인 화면 전체 배경의 아주 옅은 세로 그라데이션. */
    private fun screenGradient(): GradientDrawable = GradientDrawable(
        GradientDrawable.Orientation.TOP_BOTTOM,
        intArrayOf(0xFFF7F9FE.toInt(), 0xFFEDF2FB.toInt())
    ).apply { gradientType = GradientDrawable.LINEAR_GRADIENT }

    /** v1.37: 카드 안의 알약 버튼 하나(주요=그라데이션, 보조=연한 테두리). */
    private fun actionPill(label: String, primary: Boolean, onClick: () -> Unit): TextView =
        TextView(this).apply {
            text = label
            textSize = SettingsLayoutSpec.CARD_BODY_SP
            gravity = Gravity.CENTER
            setTypeface(typeface, Typeface.BOLD)
            if (primary) {
                setTextColor(0xFFFFFFFF.toInt())
                background = gradientRippleBackground(
                    FloatingUiSpec.COL_INDIGO_DEEP, FloatingUiSpec.COL_BLUE_DEEP,
                    dp(SettingsLayoutSpec.BUTTON_HEIGHT_DP / 2f), 0x40FFFFFF
                )
                elevation = dp(SettingsLayoutSpec.BUTTON_ELEVATION_DP)
            } else {
                setTextColor(SettingsLayoutSpec.ACCENT)
                background = rippleBackground(
                    SettingsLayoutSpec.FIELD_BG,
                    dp(SettingsLayoutSpec.BUTTON_HEIGHT_DP / 2f),
                    0x332E6BE6,
                    0xFFCBD9F7.toInt(),
                    dp(1f)
                )
            }
            isClickable = true
            contentDescription = label
            setOnClickListener { onClick() }
        }

    /** v1.37: 용어집 목록의 작은 글자 버튼(수정·삭제). */
    private fun smallActionLabel(label: String, color: Int, onClick: () -> Unit): TextView =
        TextView(this).apply {
            text = label
            textSize = SettingsLayoutSpec.CAPTION_SP
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(color)
            setPadding(dpInt(10f), dpInt(8f), dpInt(4f), dpInt(8f))
            isClickable = true
            contentDescription = label
            setOnClickListener { onClick() }
        }

    /** 카드 안의 두 버튼 한 줄(왼쪽=주요, 오른쪽=보조). */
    private fun actionRow(
        primary: () -> Unit,
        secondary: () -> Unit,
        primaryLabel: String,
        secondaryLabel: String
    ): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        setPadding(0, dpInt(12f), 0, 0)
        addView(TextView(context).apply {
            text = primaryLabel
            textSize = SettingsLayoutSpec.CARD_BODY_SP
            gravity = Gravity.CENTER
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(0xFFFFFFFF.toInt())
            // v1.33: 인디고→스카이 그라데이션 알약 + 누름 잔물결 + 살짝 그림자
            background = gradientRippleBackground(
                FloatingUiSpec.COL_INDIGO_DEEP, FloatingUiSpec.COL_BLUE_DEEP,
                dp(SettingsLayoutSpec.BUTTON_HEIGHT_DP / 2f), 0x40FFFFFF
            )
            elevation = dp(SettingsLayoutSpec.BUTTON_ELEVATION_DP)
            isClickable = true
            setOnClickListener { primary() }
        }, LinearLayout.LayoutParams(0, dpInt(SettingsLayoutSpec.BUTTON_HEIGHT_DP.toFloat()), 1f))
        addView(TextView(context).apply {
            text = secondaryLabel
            textSize = SettingsLayoutSpec.CARD_BODY_SP
            gravity = Gravity.CENTER
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(SettingsLayoutSpec.ACCENT)
            background = rippleBackground(
                SettingsLayoutSpec.FIELD_BG,
                dp(SettingsLayoutSpec.BUTTON_HEIGHT_DP / 2f),
                0x332E6BE6,
                0xFFCBD9F7.toInt(),
                dp(1f)
            )
            isClickable = true
            setOnClickListener { secondary() }
        }, LinearLayout.LayoutParams(0, dpInt(SettingsLayoutSpec.BUTTON_HEIGHT_DP.toFloat()), 1f).apply {
            marginStart = dpInt(8f)
        })
    }

    /** 설정 화면의 상태 배너를 지금 상태로 다시 그립니다. */
    private fun refreshStatus() {
        if (!::heroCaptureView.isInitialized) return
        val config = runCatching { currentConfigOrNull() }.getOrNull()
            ?: TranslationConfigStore.load(getSharedPreferences(TranslationConfigStore.PREFS, MODE_PRIVATE))
        val banner = SettingsStatus.banner(
            config = config,
            overlayAllowed = Settings.canDrawOverlays(this),
            projectionActive = ProjectionHolder.projection != null,
            serviceRunning = CaptureService.isRunning
        )
        heroCaptureView.text = banner.captureLabel
        heroDotView.background = statusDotDrawable(banner.accent, dpInt(11f), 0x80FFFFFF.toInt(), dp(1.5f))
        heroEngineView.text = banner.engineLabel
        heroLangView.text = banner.languageLabel
        heroCacheView.text = SettingsStatus.cacheLine(
            TranslationClient.cacheSize(), TranslationClient.cacheHitRate()
        )
        heroDetailView.text = banner.detail
        heroActionView.text = banner.actionLabel
        if (::accessibilityStatusView.isInitialized) {
            accessibilityStatusView.text =
                "상태: ${OverlayRenderPolicy.accessibilityStatusLabel(TranslationAccessibilityService.isRunning())}"
            accessibilityStatusView.setTextColor(
                if (TranslationAccessibilityService.isRunning()) {
                    SettingsLayoutSpec.OK
                } else {
                    SettingsLayoutSpec.WARN
                }
            )
        }
    }

    /** v1.30: 접근성 서비스 설정 화면을 엽니다. */
    private fun openAccessibilitySettings() {
        runCatching { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
            .onFailure {
                if (::resultView.isInitialized) {
                    resultView.text = "접근성 설정 화면을 열지 못했습니다."
                }
            }
    }

    /** v1.30: 앱 정보 화면(제한된 설정 허용을 찾는 곳)을 엽니다. */
    private fun openAppDetailsSettings() {
        runCatching {
            startActivity(
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:$packageName")
                )
            )
        }.onFailure {
            if (::resultView.isInitialized) {
                resultView.text = "앱 정보 화면을 열지 못했습니다."
            }
        }
    }

    private fun currentConfigOrNull(): TranslationConfig? {
        if (!::sourceSpinner.isInitialized || !::targetSpinner.isInitialized ||
            !::engineSpinner.isInitialized || !::endpointView.isInitialized ||
            !::aiProviderSpinner.isInitialized || !::overlayStyleSpinner.isInitialized
        ) return null
        return currentConfig()
    }

    private fun currentOverlayStyle(): String =
        OverlayStyleSetting.options.getOrElse(overlayStyleSpinner.selectedItemPosition) {
            OverlayStyleModes.ADAPTIVE
        }

    /** v1.34: 설정을 바꾸면 실행 중인 서비스(동영상 자동 번역 스위치·영역)에 바로 반영합니다. */
    private fun notifyServiceRefresh() {
        if (!CaptureService.isRunning) return
        runCatching {
            startService(
                Intent(this, CaptureService::class.java).setAction(CaptureService.ACTION_REFRESH)
            )
        }
    }

    /** 스피너를 바꾸면 카드 상태와 설정을 바로 반영합니다. */
    private fun persistOnSelect(): AdapterView.OnItemSelectedListener =
        object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                persistConfig()
                refreshStatus()
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

    private fun <T> buildSpinner(items: List<T>, label: (T) -> String, selection: Int): Spinner =
        Spinner(this).apply {
            adapter = SpinnerTextAdapter(items.map(label))
            setSelection(selection.coerceIn(0, (items.size - 1).coerceAtLeast(0)))
            // 배경·테두리는 [spinnerBox] 가 그립니다(드롭다운 표시 ▾ 포함).
            background = null
            setPadding(dpInt(10f), dpInt(8f), dpInt(10f), dpInt(8f))
        }

    /**
     * v1.33: Spinner 선택 칸의 긴 엔진 이름이 잘려 보이지 않게 말줄임(…)을 적용하고,
     * 펼친 목록은 눌러 고르기 편하게 여백·글자색을 맞춥니다.
     */
    private inner class SpinnerTextAdapter(values: List<String>) :
        ArrayAdapter<String>(this, android.R.layout.simple_spinner_item, values) {
        init {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val view = super.getView(position, convertView, parent)
            (view as? TextView)?.let { text ->
                text.setTextColor(SettingsLayoutSpec.TITLE)
                text.textSize = SettingsLayoutSpec.CARD_BODY_SP
                text.setSingleLine(true)
                text.ellipsize = TextUtils.TruncateAt.END
            }
            return view
        }

        override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup): View {
            val view = super.getDropDownView(position, convertView, parent)
            (view as? TextView)?.let { text ->
                text.setTextColor(SettingsLayoutSpec.TITLE)
                text.textSize = SettingsLayoutSpec.CARD_BODY_SP
                text.setPadding(dpInt(14f), dpInt(11f), dpInt(14f), dpInt(11f))
            }
            return view
        }
    }

    /** 스피너를 둥근 상자에 넣고 오른쪽에 ▾ 를 붙여, 눌러서 고르는 칸임을 보이게 합니다. */
    private fun spinnerBox(spinner: Spinner): View {
        val box = FrameLayout(this).apply {
            background = roundedBackground(
                SettingsLayoutSpec.FIELD_BG,
                dp(12f),
                SettingsLayoutSpec.CARD_STROKE,
                dp(1f)
            )
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dpInt(4f) }
        }
        box.addView(
            spinner,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { rightMargin = dpInt(26f) }
        )
        box.addView(
            TextView(this).apply {
                text = "\u25BE"
                textSize = 14f
                setTextColor(SettingsLayoutSpec.SUBTITLE)
            },
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.END or Gravity.CENTER_VERTICAL
            ).apply { rightMargin = dpInt(12f) }
        )
        return box
    }

    // ------------------------------------------------------------ 설정 값

    private fun currentConfig(): TranslationConfig {
        val source = LanguageCatalog.sourceCodes.getOrElse(sourceSpinner.selectedItemPosition) {
            LanguageCatalog.AUTO
        }
        val target = LanguageCatalog.targetCodes.getOrElse(targetSpinner.selectedItemPosition) {
            LanguageCatalog.KO
        }
        val engine = TranslationEngines.all.getOrElse(engineSpinner.selectedItemPosition) {
            TranslationEngines.AUTO
        }
        return TranslationConfig(
            sourceLang = source,
            targetLang = target,
            engine = engine,
            endpoint = endpointView.text.toString().trim(),
            baiduAppId = baiduAppIdView.text.toString().trim(),
            baiduKey = baiduKeyView.text.toString().trim(),
            aiProvider = AiProviders.all.getOrElse(aiProviderSpinner.selectedItemPosition) {
                AiTranslation.PROVIDER_OPENAI
            },
            aiEndpoint = aiEndpointView.text.toString().trim(),
            aiModel = aiModelView.text.toString().trim(),
            aiKey = aiKeyView.text.toString().trim(),
            overlayStyle = currentOverlayStyle()
        )
    }

    private fun persistConfig(): TranslationConfig {
        // 카드 화면을 만드는 중(스피너 초기 선택 콜백)에는 아직 만들어지지 않은 칸이 있을 수 있어,
        // 읽을 수 있는 값만 모아 저장합니다.
        val config = runCatching { currentConfig() }.getOrElse {
            TranslationConfigStore.load(getSharedPreferences(TranslationConfigStore.PREFS, MODE_PRIVATE))
        }
        val prefs = getSharedPreferences(TranslationConfigStore.PREFS, MODE_PRIVATE)
        TranslationConfigStore.save(prefs, config)
        if (::partialView.isInitialized) {
            prefs.edit().putBoolean("partial", partialView.isChecked).apply()
        }
        ProjectionHolder.config = config
        return config
    }

    /** 화면 공유 세션이 살아 있는지(MediaProjection 객체 + 서비스 실행 중). */
    private fun hasActiveSession(): Boolean = !CaptureSessionPolicy.needsPermission(
        ProjectionHolder.projection != null,
        CaptureService.isRunning
    )

    /** 설정을 저장만 합니다. 화면 공유 세션은 건드리지 않고 유지합니다. */
    private fun saveSettings() {
        persistConfig()
        refreshStatus()
        resultView.text = if (hasActiveSession()) {
            "설정을 저장했습니다. 화면 공유는 그대로 유지됩니다."
        } else {
            "설정을 저장했습니다."
        }
    }

    private fun checkPermissionsOnLaunch() {
        if (permissionStage != 0) return
        if (!Settings.canDrawOverlays(this)) {
            permissionStage = 1
            resultView.text = "'다른 앱 위에 표시' 권한을 허용해 주세요."
            startActivity(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
            )
        } else if (hasActiveSession()) {
            // 이미 허용한 화면 공유가 살아 있으면 권한 창을 다시 띄우지 않습니다.
            pendingCaptureRequest = false
            permissionStage = 2
            resultView.text = "화면 공유가 유지되고 있습니다. 플로팅 버튼을 눌러 번역하세요."
        } else {
            permissionStage = 2
            resultView.text = "화면 공유를 허용하면 플로팅 버튼이 뜹니다."
            requestCapture()
        }
        refreshStatus()
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent?.getBooleanExtra(EXTRA_REQUEST_CAPTURE, false) == true) {
            pendingCaptureRequest = true
            permissionStage = 0
            handler.postDelayed({ checkPermissionsOnLaunch() }, 250)
        }
    }

    override fun onResume() {
        super.onResume()
        // v1.34: 설정 화면이 앞에 있을 때는 동영상 자동 번역이 이 화면을 읽지 않게 합니다.
        isVisible = true
        refreshStatus()
        // 다른 앱 위에 표시 권한 화면에서 돌아온 경우에만 다음 권한(화면 공유)으로
        // 이어갑니다. 화면 공유를 거부한 뒤 돌아올 때 다시 묻지 않습니다.
        if (permissionStage == 1 && Settings.canDrawOverlays(this) &&
            !hasActiveSession() && ::resultView.isInitialized
        ) {
            permissionStage = 2
            handler.postDelayed({
                if (!isFinishing && !isDestroyed) requestCapture()
            }, 400)
        }
    }

    override fun onPause() {
        isVisible = false
        super.onPause()
    }

    private fun requestCapture() {
        if (!Settings.canDrawOverlays(this)) {
            permissionStage = 1
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            resultView.text = "'다른 앱 위에 표시'를 허용한 뒤 다시 눌러 주세요."
            return
        }
        persistConfig()
        if (hasActiveSession()) {
            // 시작 때 한 번 허용한 화면 공유를 그대로 재사용합니다. OS 권한 창을 다시 띄우지 않습니다.
            permissionStage = 2
            pendingCaptureRequest = false
            runCatching {
                startService(
                    Intent(this, CaptureService::class.java).setAction(CaptureService.ACTION_REFRESH)
                )
            }
            resultView.text = "화면 공유가 이미 진행 중입니다. 플로팅 버튼을 눌러 번역하세요."
            refreshStatus()
            moveTaskToBack(true)
            return
        }
        pendingCaptureRequest = false
        val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE)
            as android.media.projection.MediaProjectionManager
        startActivityForResult(manager.createScreenCaptureIntent(), REQUEST_CAPTURE)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_CAPTURE) return
        if (resultCode != RESULT_OK || data == null) {
            if (!hasActiveSession()) resultView.text = "화면 공유가 허용되지 않았습니다."
            refreshStatus()
            return
        }
        // Android 14+에서는 mediaProjection 타입 포그라운드 서비스를 먼저
        // 시작(startForeground)한 뒤에 getMediaProjection을 불러야 합니다.
        // 순서가 반대면 SecurityException으로 죽어 플로팅 버튼이 뜨지 않습니다.
        // 그래서 결과 코드와 데이터를 서비스에 넘기고, 서비스가 startForeground
        // 후 객체를 만듭니다.
        persistConfig()
        val serviceIntent = Intent(this, CaptureService::class.java).apply {
            putExtra("resultCode", resultCode)
            putExtra("resultData", data)
        }
        if (Build.VERSION.SDK_INT >= 26) {
            startForegroundService(serviceIntent)
        } else {
            startService(serviceIntent)
        }
        resultView.text = "플로팅 버튼이 떴습니다. 눌러서 전체/부분/원문 위치 번역을 고르세요."
        handler.postDelayed({ refreshStatus() }, 500)
        moveTaskToBack(true)
    }

    override fun onDestroy() {
        // v1.33: 지연 권한 확인·상태 갱신 콜백이 끝난 Activity 를 붙잡지 않게 정리합니다.
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    companion object {
        const val REQUEST_CAPTURE = 1001
        const val EXTRA_REQUEST_CAPTURE = "com.dsa.test02.EXTRA_REQUEST_CAPTURE"

        /** v1.34: 설정 화면이 앞에 떠 있는지(동영상 자동 번역이 자기 화면을 읽지 않도록). */
        @Volatile
        var isVisible: Boolean = false
    }

    /** 현재 선택한 언어·엔진으로 짧은 문장을 번역해 동작을 확인합니다. */
    private fun checkEndpoint() {
        val config = persistConfig()
        refreshStatus()
        testView.text = "확인 중... (${TranslationEngines.displayName(config.engine)})"
        Thread({
            val started = System.currentTimeMillis()
            val sample = LanguageCatalog.sampleText(config.sourceLang)
            val translated = TranslationClient.translate(sample, config)
            val elapsed = System.currentTimeMillis() - started
            handler.post {
                if (isFinishing || isDestroyed || !::testView.isInitialized) return@post
                val name = TranslationEngines.displayName(config.engine)
                testView.text = if (translated == null) {
                    "번역 실패 · $name (${elapsed}ms). 설정을 확인해 주세요."
                } else {
                    val via = when (config.engine) {
                        TranslationEngines.AUTO -> " · 로컬 모델이 없으면 Edge 무료"
                        TranslationEngines.AI -> " · 키가 비면 Edge 무료"
                        else -> ""
                    }
                    "정상 · $name$via · $sample → $translated (${elapsed}ms)"
                }
            }
        }, "endpoint-check").start()
    }

    /** 현재 설정(원문 자동이면 중국어·한국어·일본어)에 필요한 로컬 모델을 내려받습니다. */
    private fun downloadLocalModels() {
        val config = persistConfig()
        val codes = LanguageCatalog.requiredDownloadLanguages(config.sourceLang, config.targetLang)
        if (codes.isEmpty()) {
            modelView.text = "받을 로컬 모델이 없습니다 (영어는 기본 포함)."
            return
        }
        modelView.text = "로컬 번역 모델 다운로드 중... (${codes.joinToString { LanguageCatalog.displayName(it) }})"
        Thread({
            val ok = MlKitLocalTranslator.downloadLanguages(codes, timeoutMs = 45_000L)
            handler.post {
                if (isFinishing || isDestroyed || !::modelView.isInitialized) return@post
                modelView.text = if (ok) {
                    "로컬 번역 모델 준비 완료 (${codes.joinToString { LanguageCatalog.displayName(it) }})"
                } else {
                    "로컬 번역 모델 다운로드 실패 · Google 접속(중국에서는 차단될 수 있음)을 확인하세요. 온라인 번역은 계속 사용할 수 있습니다."
                }
            }
        }, "mlkit-model-download-button").start()
    }
}
