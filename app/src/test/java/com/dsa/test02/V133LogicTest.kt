package com.dsa.test02

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * v1.33: 5회 심층 점검에서 찾은 버그 수정 + 화면 고급화(그라데이션·그림자·패널) 테스트.
 *
 * - 히어로·다크 카드·상태 칩의 그라데이션 색이 글자 대비를 지키는지
 * - 패널 높이 제한([PanelLayoutPolicy])과 기록 필터/전체 복사([TranslationHistory.Filter])
 * - 캡처 파이프라인 엣지케이스 수정(프레임 대기 취소, 화면 공유 종료 정리, 지우기 취소,
 *   blockMode 소비 순서, ImageReader 동시 접근 방지, 워커→메인 스레드 기록 갱신)
 * - UI 고급화 요소(히어로 그라데이션, 다크 글래스 패널, 그림자 여백, 스크롤 제한, 상태 필)
 * - 버전 133 / 1.33 일치
 */
class V133LogicTest {

    // ------------------------------------------------------------ 버전

    @Test
    fun versionIs133OrLater() {
        // v1.34에서 버전이 올라 "133 이상 + build.gradle 일치"로 완화합니다(V125~V132와 같은 방식).
        assertTrue(AppBrand.VERSION_CODE >= 133)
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
        assertTrue("133 이상", (code?.toIntOrNull() ?: 0) >= 133)
        assertEquals(AppBrand.VERSION_CODE.toString(), code)
        assertEquals(AppBrand.VERSION_NAME, name)
    }

    // ------------------------------------------------------------ 색·대비

    @Test
    fun heroGradientKeepsWhiteTextReadableEverywhere() {
        val stops = listOf(HeroStyle.START, HeroStyle.MID, HeroStyle.END)
        assertEquals("히어로 그라데이션은 3색", 3, stops.toSet().size)
        for (stop in stops) {
            val ratio = HeroStyle.whiteContrast(stop)
            assertTrue("히어로 색 ${Integer.toHexString(stop)} 흰 글자 대비 $ratio >= 4.5", ratio >= 4.5)
        }
        // 어두운 반투명 상태 패널을 얹은 뒤에도 흰 글자가 읽혀야 합니다.
        for (stop in stops) {
            val panel = MenuStyle.compositeOver(HeroStyle.PANEL_BG, stop)
            val ratio = BlockOverlayStyle.contrastRatio(0xFFFFFFFF.toInt(), panel)
            assertTrue("상태 패널 위 흰 글자 대비 $ratio >= 4.5", ratio >= 4.5)
        }
    }

    @Test
    fun darkCardGradientIsOpaqueDarkBlueAndHighContrast() {
        val top = BlockOverlayStyle.GRADIENT_TOP
        val bottom = BlockOverlayStyle.GRADIENT_BOTTOM
        assertTrue(top != bottom)
        for (color in listOf(top, bottom)) {
            assertTrue("다크 카드 그라데이션은 충분히 불투명", BlockOverlayStyle.alphaOf(color) >= 0xF5)
            val r = BlockOverlayStyle.redOf(color)
            val g = BlockOverlayStyle.greenOf(color)
            val b = BlockOverlayStyle.blueOf(color)
            assertTrue("어두운 네이비 계열이어야 합니다", r < 0x30 && g < 0x38 && b < 0x48)
            assertTrue("푸른 기가 있어야 합니다", b > g && g >= r)
            val ratio = BlockOverlayStyle.contrastRatio(
                BlockOverlayStyle.TEXT, BlockOverlayStyle.compositeOverBlack(color)
            )
            assertTrue("다크 카드 글자 대비 $ratio >= 7.0", ratio >= 7.0)
        }
    }

    @Test
    fun menuStatusChipsHaveDistinctReadableColors() {
        val states = FloatingUiSpec.BubbleState.values().toList()
        val texts = states.map { MenuStyle.statusChipText(it) }
        assertEquals("상태마다 다른 글자색", states.size, texts.toSet().size)
        for (state in states) {
            val bg = MenuStyle.compositeOver(
                MenuStyle.statusChipBg(state), FloatingUiSpec.COL_PANEL_BOTTOM
            )
            val ratio = BlockOverlayStyle.contrastRatio(MenuStyle.statusChipText(state), bg)
            assertTrue("$state 상태 칩 대비 $ratio >= 4.5", ratio >= 4.5)
            assertTrue(MenuStyle.statusChipBg(state) != MenuStyle.statusChipStroke(state))
        }
    }

    @Test
    fun accessibilityStatusColorsAreReadableOnWhiteCard() {
        assertTrue(SettingsLayoutSpec.contrast(SettingsLayoutSpec.OK, SettingsLayoutSpec.CARD_BG) >= 4.5)
        assertTrue(SettingsLayoutSpec.contrast(SettingsLayoutSpec.WARN, SettingsLayoutSpec.CARD_BG) >= 4.5)
        assertTrue(SettingsLayoutSpec.HERO_ELEVATION_DP > SettingsLayoutSpec.CARD_ELEVATION_DP)
        assertTrue(SettingsLayoutSpec.CARD_ELEVATION_DP > 0f)
        assertTrue(SettingsLayoutSpec.ACCENT_BAR_WIDTH_DP in 2..8)
    }

    @Test
    fun settingsPalettePairsAreAllGradients() {
        assertTrue(SettingsPalette.all.size >= 6)
        for (pair in SettingsPalette.all) {
            assertTrue("강조 막대는 두 색 그라데이션", pair.first != pair.second)
        }
        assertEquals(SettingsPalette.LANGUAGE.first, FloatingUiSpec.COL_INDIGO)
        assertEquals(SettingsPalette.OVERLAY.second, FloatingUiSpec.COL_MAGENTA)
    }

    // ------------------------------------------------------------ 패널 레이아웃 정책

    @Test
    fun panelHeightIsCappedToScreenRatio() {
        val screen = 2000
        val max = PanelLayoutPolicy.maxHeight(screen, PanelLayoutPolicy.MENU_MAX_RATIO, 300)
        assertEquals((2000 * 0.86f).toInt(), max)
        assertEquals("한도보다 작으면 내용 높이 그대로", 500, PanelLayoutPolicy.cappedHeight(500, max))
        assertEquals("한도보다 크면 한도로 자름", max, PanelLayoutPolicy.cappedHeight(5000, max))
        assertTrue(PanelLayoutPolicy.needsScroll(5000, max))
        assertFalse(PanelLayoutPolicy.needsScroll(500, max))
    }

    @Test
    fun panelMaxHeightNeverExceedsScreenAndKeepsMinimum() {
        assertEquals(100, PanelLayoutPolicy.maxHeight(100, 0.9f, 500))
        assertEquals(1, PanelLayoutPolicy.maxHeight(0, 0.8f, 1))
        // 아주 작은 화면(가로 모드)에서도 최소 높이는 유지하되 화면을 넘지 않습니다.
        val max = PanelLayoutPolicy.maxHeight(720, PanelLayoutPolicy.MENU_MAX_RATIO, 240)
        assertTrue(max in 240..720)
    }

    @Test
    fun historyHeightUsesSmallerOfRatioAndDpLimit() {
        assertEquals(720, PanelLayoutPolicy.historyHeight(2000, 720))
        assertEquals(1440, PanelLayoutPolicy.historyHeight(2000, 3000))
        assertEquals(1, PanelLayoutPolicy.historyHeight(0, 0))
    }

    @Test
    fun equalButtonWidthSplitsRowMinusGaps() {
        assertEquals(100, PanelLayoutPolicy.equalButtonWidth(312, 3, 6))
        assertEquals(50, PanelLayoutPolicy.equalButtonWidth(100, 2, 0))
        assertEquals(1, PanelLayoutPolicy.equalButtonWidth(10, 4, 6))
        assertEquals(0, PanelLayoutPolicy.equalButtonWidth(100, 0, 6))
    }

    // ------------------------------------------------------------ 최근 번역 기록 필터·전체 복사

    private fun block(translated: String, original: String = "원문") =
        TranslatedBlock(android.graphics.Rect(0, 0, 10, 10), original, translated)

    @Test
    fun historyFiltersByKindAndKeepsNewestFirst() {
        val history = TranslationHistory()
        history.addText("전체 번역문", "full", 1_000L)
        history.addBlocks(listOf(block("블록 번역 1"), block("블록 번역 2")), 2_000L)
        assertEquals(2, history.entries(TranslationHistory.Filter.ALL).size)
        val blocks = history.entries(TranslationHistory.Filter.BLOCKS)
        assertEquals(1, blocks.size)
        assertEquals(TranslationHistory.Kind.BLOCKS, blocks[0].kind)
        val texts = history.entries(TranslationHistory.Filter.TEXT)
        assertEquals(1, texts.size)
        assertEquals("전체 번역문", texts[0].translated)
        assertEquals("블록 번역 1\n블록 번역 2", history.allTranslatedText(TranslationHistory.Filter.BLOCKS))
        assertEquals("블록 번역 1\n블록 번역 2\n\n전체 번역문", history.allTranslatedText())
    }

    @Test
    fun historyFilterLabelsAndEmptyState() {
        val labels = TranslationHistory.Filter.values().map { it.label }
        assertEquals(listOf("전체", "원문 위치", "전체 화면"), labels)
        val history = TranslationHistory()
        history.addText("문장", "x", 1L)
        assertTrue(history.entries(TranslationHistory.Filter.BLOCKS).isEmpty())
        assertEquals("", history.allTranslatedText(TranslationHistory.Filter.BLOCKS))
    }

    // ------------------------------------------------------------ 캡처 파이프라인 버그 수정

    @Test
    fun frameWaiterCanBeCancelledSoLateCallbacksDoNotStealNewListener() {
        val source = captureServiceSource() ?: return
        val waiter = Regex("private inner class FrameWaiter\\([\\s\\S]*?private fun drainReader\\(\\)")
            .find(source)?.value
        assertNotNull("FrameWaiter 를 찾지 못했습니다", waiter)
        val code = waiter!!
            .lines()
            .filterNot { it.trimStart().startsWith("//") || it.trimStart().startsWith("*") || it.trimStart().startsWith("/*") }
            .joinToString("\n")
        assertTrue("취소 메서드", code.contains("fun cancel()"))
        assertTrue("finished CAS 로 한 번만", code.contains("finished.compareAndSet(false, true)"))
        assertTrue("대기 타이머 제거", code.contains("captureHandler.removeCallbacks(onTimeout)"))
        assertTrue("리스너 해제", code.contains("setOnImageAvailableListener(null, null)"))
        assertTrue("강제 리프레시 창 정리", code.contains("releaseScreenRefresh()"))
        assertTrue("진행 중 대기를 들고 있는 필드", source.contains("private var activeFrameWaiter: FrameWaiter?"))
        assertTrue("대기 취소 헬퍼", source.contains("private fun cancelActiveFrameWaiter()"))
        // 새 캡처가 시작될 때 이전 대기를 취소합니다.
        val capture = functionBody(source, "private fun capture(")
        assertNotNull(capture)
        assertTrue("새 캡처 시작 시 이전 프레임 대기 취소", capture!!.contains("cancelActiveFrameWaiter()"))
    }

    @Test
    fun projectionStopCancelsCaptureAndClearsStaleOverlays() {
        val source = captureServiceSource() ?: return
        val body = functionBody(source, "private fun onProjectionStopped(")
        assertNotNull(body)
        val code = body!!
        assertTrue("진행 중 요청 취소", code.contains("gate.cancel()"))
        assertTrue("캡처 시간 감시 제거", code.contains("removeCallbacks(captureTimeoutRunnable)"))
        assertTrue("프레임 대기 취소", code.contains("cancelActiveFrameWaiter()"))
        assertTrue("남은 번역 상자 정리", code.contains("clearBlocks()"))
        assertTrue("메뉴 정리", code.contains("removeMenu()"))
        assertTrue("영역 선택 창 정리", code.contains("removeOverlayImmediate(regionView)"))
        assertTrue("캐시 초기화", code.contains("resetCaptureCache()"))
        assertTrue("플로팅 버튼 복구", code.contains("restoreChromeAfterCapture()"))
    }

    @Test
    fun clearMenuItemCancelsInFlightTranslation() {
        val source = captureServiceSource() ?: return
        val menu = functionBody(source, "private fun toggleMenu()")
        assertNotNull(menu)
        assertTrue(
            "메뉴의 '번역 상자 지우기'는 진행 중 요청까지 취소",
            menu!!.contains("cancelActiveCaptureAndClear()")
        )
        val helper = functionBody(source, "private fun cancelActiveCaptureAndClear()")
        assertNotNull(helper)
        assertTrue("요청 토큰 취소", helper!!.contains("gate.cancel()"))
        assertTrue("캡처 중 표시 해제", helper.contains("capturing = false"))
        assertTrue("프레임 대기 취소", helper.contains("cancelActiveFrameWaiter()"))
        assertTrue("버튼 복구", helper.contains("restoreChromeAfterCapture()"))
        assertTrue("상자 정리", helper.contains("clearBlocks()"))
    }

    @Test
    fun captureConsumesBlockModeOnlyAfterRequestIsAccepted() {
        val source = captureServiceSource() ?: return
        val body = functionBody(source, "private fun capture(")
        assertNotNull(body)
        val code = body!!
        val busyIndex = code.indexOf("if (capturing)")
        val projectionIndex = code.indexOf("if (ProjectionHolder.projection == null)")
        val consumeIndex = code.indexOf("val blockRequest = blockMode")
        assertTrue(busyIndex >= 0 && projectionIndex >= 0 && consumeIndex >= 0)
        assertTrue("번역 중 무시될 때는 blockMode 를 소비하지 않아야 합니다",
            consumeIndex > busyIndex && consumeIndex > projectionIndex)
    }

    @Test
    fun showLastTranslationStopsMotionWatchAndSkipsWhileCapturing() {
        val source = captureServiceSource() ?: return
        val body = functionBody(source, "private fun showLastTranslation()")
        assertNotNull(body)
        val code = body!!
        assertTrue("번역 중에는 다시 보기 대신 안내", code.contains("if (capturing)"))
        val stopIndex = code.indexOf("stopMotionWatch()")
        val sampleIndex = code.indexOf("sampleLiveFrame()")
        assertTrue("stopMotionWatch 존재", stopIndex >= 0)
        assertTrue("sampleLiveFrame 존재", sampleIndex >= 0)
        assertTrue("ImageReader 를 잡기 전에 움직임 감시를 먼저 멈춥니다", stopIndex < sampleIndex)
    }

    @Test
    fun geometryChangeClosesMenuAndRegionPicker() {
        val source = captureServiceSource() ?: return
        val body = functionBody(source, "private fun onScreenGeometryChanged()")
        assertNotNull(body)
        val code = body!!
        assertTrue("프레임 대기 취소", code.contains("cancelActiveFrameWaiter()"))
        assertTrue("메뉴 닫기", code.contains("removeMenu()"))
        assertTrue("영역 선택 창 즉시 제거", code.contains("removeOverlayImmediate(regionView)"))
    }

    @Test
    fun workerThreadResultsUpdateHistoryOnMainThread() {
        val source = captureServiceSource() ?: return
        val process = functionBody(source, "private fun processCapture(")
        assertNotNull(process)
        val code = process!!
        assertTrue("최근 번역 기록 갱신이 메인 스레드 post 안에 있어야 합니다",
            Regex("mainHandler\\.post \\{[\\s\\S]*?history\\.addBlocks\\(").containsMatchIn(code))
        assertTrue("문자열 번역 기록 갱신도 메인 스레드 post 안",
            Regex("mainHandler\\.post \\{[\\s\\S]*?history\\.addText\\(").containsMatchIn(code))
        // recordBlocks/recordText 호출이 mainHandler.post 바깥의 워커 콜백에 남아 있지 않아야 합니다.
        val onDone = code.substringAfter("onDone = { blocks, failures, translateMs ->")
        val mainPost = onDone.indexOf("mainHandler.post {")
        val recordIndex = onDone.indexOf("recall.recordBlocks(")
        assertTrue("recordBlocks 는 메인 post 뒤에", mainPost >= 0 && recordIndex > mainPost)
        val textCallback = code.substringAfter("Translator.translateText(text, config)")
        val textPost = textCallback.indexOf("mainHandler.post {")
        val textRecord = textCallback.indexOf("recall.recordText(")
        assertTrue("recordText 는 메인 post 뒤에", textPost >= 0 && textRecord > textPost)
    }

    @Test
    fun blockRenderSchedulingIsPostedToMainThread() {
        val source = captureServiceSource() ?: return
        val process = functionBody(source, "private fun processCapture(")
        assertNotNull(process)
        assertTrue(
            "onUpdate 는 mainHandler.post 안에서 scheduleBlocks 호출",
            Regex("onUpdate = \\{ blocks, _ ->[\\s\\S]*?mainHandler\\.post \\{[\\s\\S]*?scheduleBlocks\\(blocks\\)")
                .containsMatchIn(process!!)
        )
        val show = functionBody(source, "private fun showBlocks(")
        assertNotNull(show)
        assertTrue("접근성 창은 내용만 갱신", show!!.contains("accessibilityOverlayView?.setItems(items)"))
    }

    @Test
    fun darkCardDrawsGradientInBothOverlayViews() {
        val source = captureServiceSource() ?: return
        val topCount = Regex("BlockOverlayStyle\\.GRADIENT_TOP").findAll(source).count()
        assertTrue("두 뷰 모두 다크 카드 그라데이션을 그립니다 (개수=$topCount)", topCount >= 2)
        assertTrue("그라데이션 Paint 를 분리해 adaptive 색과 섞이지 않게 합니다",
            source.contains("private val cardPaint = Paint("))
        assertTrue("그라데이션 shader 해제", source.contains("cardPaint.shader = null"))
    }

    @Test
    fun bubbleDragUsesFreshScreenSizeAfterRotation() {
        val source = captureServiceSource() ?: return
        val body = functionBody(source, "private fun showFloatButton()")
        assertNotNull(body)
        val code = body!!
        assertTrue("제스처 시작마다 화면 크기 갱신", code.contains("screen = physicalDisplaySize()"))
        assertTrue("초기 크기는 별도 변수", code.contains("val initialScreen = physicalDisplaySize()"))
    }

    @Test
    fun clearBlocksDropsAnchorGridAndMotionMask() {
        val source = captureServiceSource() ?: return
        val body = functionBody(source, "private fun clearBlocks()")
        assertNotNull(body)
        assertTrue(body!!.contains("blockAnchorGrid = null"))
        assertTrue(body.contains("motionVisible = null"))
    }

    @Test
    fun ocrDispatchSurvivesSynchronousProcessExceptionAndPreloadsOnce() {
        val translator = mainFile("java/com/dsa/test02/Translator.kt") ?: return
        val tryCount = Regex("runCatching \\{ candidates\\[index\\]\\.process\\(image\\) \\}").findAll(translator).count()
        assertTrue("인식기 process 동기 예외를 감쌉니다 (개수=$tryCount)", tryCount >= 2)
        assertTrue("미리 올리기는 한 번만", translator.contains("preloaded"))
    }

    @Test
    fun httpResponseBodiesAreClosedWithUse() {
        val client = mainFile("java/com/dsa/test02/TranslationClient.kt") ?: return
        val body = functionBody(client, "private fun readBody(")
        assertNotNull(body)
        assertTrue(body!!.contains(".use { it.readText() }"))
        val edge = mainFile("java/com/dsa/test02/MicrosoftEdgeTranslator.kt") ?: return
        val edgeBody = functionBody(edge, "private fun readBody(")
        assertNotNull(edgeBody)
        assertTrue(edgeBody!!.contains(".use { it.readText() }"))
    }

    // ------------------------------------------------------------ UI 고급화 소스 검증

    @Test
    fun mainActivityUsesHeroGradientCardsAndCleanup() {
        val source = mainFile("java/com/dsa/test02/MainActivity.kt") ?: return
        assertTrue("히어로 전용 그라데이션 배경", source.contains("HeroBackgroundDrawable("))
        assertTrue("히어로 대비 값 사용", source.contains("HeroStyle.PANEL_BG"))
        assertTrue("주요 버튼 그라데이션+잔물결", source.contains("gradientRippleBackground("))
        assertTrue("카드 그림자 높이", source.contains("SettingsLayoutSpec.CARD_ELEVATION_DP"))
        assertTrue("섹션 강조 막대", source.contains("SettingsPalette."))
        assertTrue("배경 그라데이션", source.contains("private fun screenGradient()"))
        assertTrue("포커스 테두리", source.contains("setOnFocusChangeListener"))
        assertTrue("상태 점", source.contains("statusDotDrawable("))
        val onDestroy = functionBody(source, "override fun onDestroy()")
        assertNotNull(onDestroy)
        assertTrue(onDestroy!!.contains("handler.removeCallbacksAndMessages(null)"))
    }

    @Test
    fun floatingUiHasPremiumPanelShadowAndGradientHelpers() {
        val source = mainFile("java/com/dsa/test02/FloatingUi.kt") ?: return
        assertTrue("다크 글래스 패널 그라데이션", source.contains("fun Context.panelBackground("))
        assertTrue("그라데이션 잔물결 배경", source.contains("fun gradientRippleBackground("))
        assertTrue("히어로 그라데이션 Drawable", source.contains("class HeroBackgroundDrawable("))
        assertTrue("상태 점 Drawable", source.contains("fun Context.statusDotDrawable("))
        assertTrue("패널 그림자 여백", source.contains("PANEL_SHADOW_PAD_DP"))
        assertTrue("버블 상태 링", source.contains("stateRingPaint"))
        assertTrue("숨겨진 버블은 회전 갱신 중단", source.contains("visibility == View.VISIBLE"))
        assertTrue("메뉴 폭 확장(224dp)", FloatingUiSpec.MENU_WIDTH_DP >= 220)
    }

    @Test
    fun captureServiceUsesGradientPanelsShadowsAndScrollCaps() {
        val source = captureServiceSource() ?: return
        val menu = functionBody(source, "private fun toggleMenu()")
        assertNotNull(menu)
        assertTrue("메뉴 패널 그라데이션", menu!!.contains("panelBackground("))
        assertTrue("메뉴 그림자 여백", menu.contains("PANEL_SHADOW_PAD_DP"))
        assertTrue("메뉴 높이 제한", menu.contains("PanelLayoutPolicy.maxHeight("))
        assertTrue("메뉴가 넘치면 스크롤", menu.contains("PanelLayoutPolicy.needsScroll("))
        assertTrue("메뉴 스크롤 뷰", menu.contains("ScrollView(this)"))

        val header = functionBody(source, "private fun menuHeader()")
        assertNotNull(header)
        assertTrue("상태별 필 배지", header!!.contains("MenuStyle.statusChipBg("))
        assertTrue("상태 점 표시", header.contains("statusDotDrawable("))

        val status = functionBody(source, "private fun showStatus(")
        assertNotNull(status)
        assertTrue("상태 필 그라데이션", status!!.contains("panelBackground("))
        assertTrue("긴 문구 줄바꿈", status.contains("maxWidth"))
        assertTrue("상태 점", status.contains("statusDotDrawable("))

        val result = functionBody(source, "private fun showResult(")
        assertNotNull(result)
        assertTrue("결과 패널 그라데이션", result!!.contains("panelBackground("))
        assertTrue("결과 높이 제한", result.contains("PanelLayoutPolicy.maxHeight("))
        assertTrue("길면 스크롤", result.contains("PanelLayoutPolicy.needsScroll("))
        assertTrue("전환 버튼은 머리글", result.contains("state.canToggle"))
        assertTrue("버튼 3개 같은 폭", result.contains("LinearLayout.LayoutParams(0, dpInt(40f), 1f)"))

        val history = functionBody(source, "private fun showHistoryPanel()")
        assertNotNull(history)
        assertTrue("기록 패널 그라데이션", history!!.contains("panelBackground("))
        assertTrue("종류별 필터 칩", history.contains("TranslationHistory.Filter.values()"))
        assertTrue("전체 복사", history.contains("전체 복사") && history.contains("allTranslatedText("))
        assertTrue("기록 높이 정책", history.contains("PanelLayoutPolicy.historyHeight("))
    }

    @Test
    fun settingsAccessibilityStatusUsesReadableColor() {
        val source = mainFile("java/com/dsa/test02/MainActivity.kt") ?: return
        assertTrue("켜짐 상태 색", source.contains("SettingsLayoutSpec.OK"))
        assertTrue("꺼짐 상태 색", source.contains("SettingsLayoutSpec.WARN"))
    }

    // ------------------------------------------------------------ 도우미

    private fun functionBody(source: String, signature: String): String? {
        val start = source.indexOf(signature)
        if (start < 0) return null
        val open = source.indexOf('{', start)
        if (open < 0) return null
        var depth = 0
        var i = open
        while (i < source.length) {
            when (source[i]) {
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return source.substring(start, i + 1)
                }
            }
            i++
        }
        return null
    }

    private fun mainFile(relative: String): String? {
        val dir = moduleDir() ?: return null
        val file = File(dir, "src/main/$relative")
        assumeTrue("$relative 파일을 찾지 못해 건너뜁니다", file.exists())
        return file.readText()
    }

    private fun captureServiceSource(): String? = mainFile("java/com/dsa/test02/CaptureService.kt")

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
