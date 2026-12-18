package com.dsa.test02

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
 * v1.26: 시안성·안정성·기능 업그레이드 테스트.
 *
 * - 설정 화면 상태 배너([SettingsStatus])와 카드형 레이아웃 값([SettingsLayoutSpec])
 * - 최근 번역 기록([TranslationHistory])
 * - 연속 요청 취소([RequestGate]) · 응답 없음 감시([CaptureWatchdogPolicy])
 * - 회전·분할 화면 프레임 크기 판단([FrameSizePolicy])
 * - 카드 탭 복사([BlockTapSpec]) · 결과 창 원문/번역 전환([ResultViewState])
 * - 번역 캐시 저장/복원([CacheSnapshot]) · 빈 결과 안내([TranslateOutcome])
 * - 버전 값이 build.gradle.kts 와 같은지
 */
class V126LogicTest {

    // ------------------------------------------------------------ 버전

    // v1.27에서 버전이 올라가 "126 이상 + build.gradle 일치"로 완화합니다(V125와 같은 방식).
    @Test
    fun versionIsAtLeast126() {
        assertTrue(AppBrand.VERSION_CODE >= 126)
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

    // ------------------------------------------------------------ 상태 배너

    @Test
    fun engineLabelsAreShortAndClear() {
        assertEquals("자동", SettingsStatus.engineShortLabel(TranslationEngines.AUTO))
        assertEquals("Edge 무료", SettingsStatus.engineShortLabel(TranslationEngines.EDGE))
        assertEquals("로컬 ML Kit", SettingsStatus.engineShortLabel(TranslationEngines.LOCAL))
        assertEquals("MyMemory", SettingsStatus.engineShortLabel(TranslationEngines.MYMEMORY))
        assertEquals("바이두", SettingsStatus.engineShortLabel(TranslationEngines.BAIDU))
        assertEquals("사용자 서버", SettingsStatus.engineShortLabel(TranslationEngines.CUSTOM))
        // 모르는 값은 자동으로 정리됩니다.
        assertEquals("자동", SettingsStatus.engineShortLabel("nonsense"))
    }

    @Test
    fun aiEngineLabelShowsProvider() {
        val config = TranslationConfig(
            engine = TranslationEngines.AI,
            aiProvider = AiTranslation.PROVIDER_GROQ
        )
        val label = SettingsStatus.engineLabel(config)
        assertTrue("AI 제공자 이름이 붙어야 합니다: $label", label.startsWith("AI · "))
        assertTrue(label.contains(AiTranslation.displayName(AiTranslation.PROVIDER_GROQ)))
        // AI가 아니면 제공자 이름을 붙이지 않습니다.
        assertEquals(
            "Edge 무료",
            SettingsStatus.engineLabel(TranslationConfig(engine = TranslationEngines.EDGE))
        )
    }

    @Test
    fun languageLabelShowsBothSides() {
        assertEquals("자동 감지 → 한국어", SettingsStatus.languageLabel("auto", "ko"))
        assertEquals("중국어 → 영어", SettingsStatus.languageLabel("zh", "en"))
    }

    @Test
    fun captureStateTransitionsCoverPermissions() {
        val needsOverlay = SettingsStatus.captureState(
            overlayAllowed = false, projectionActive = true, serviceRunning = true
        )
        assertEquals(SettingsStatus.CaptureState.NEEDS_OVERLAY, needsOverlay)
        // 오버레이 권한이 없으면 다른 상태보다 우선합니다.
        assertEquals(
            SettingsStatus.CaptureState.NEEDS_OVERLAY,
            SettingsStatus.captureState(false, false, false)
        )
        assertEquals(
            SettingsStatus.CaptureState.LIVE,
            SettingsStatus.captureState(true, true, true)
        )
        // 서비스는 살아 있지만 화면 공유 토큰이 끊긴 경우.
        assertEquals(
            SettingsStatus.CaptureState.STALE,
            SettingsStatus.captureState(true, false, true)
        )
        // 아직 아무것도 허용하지 않은 경우.
        assertEquals(
            SettingsStatus.CaptureState.NEEDS_PERMISSION,
            SettingsStatus.captureState(true, false, false)
        )
    }

    @Test
    fun eachCaptureStateHasOwnLabelColorAndAction() {
        val states = SettingsStatus.CaptureState.values().toList()
        val labels = states.map { SettingsStatus.captureLabel(it) }
        val accents = states.map { SettingsStatus.accent(it) }
        val actions = states.map { SettingsStatus.actionLabel(it) }
        assertEquals("상태마다 다른 문구", states.size, labels.toSet().size)
        assertEquals("상태마다 다른 색", states.size, accents.toSet().size)
        assertEquals("상태마다 다른 버튼", states.size, actions.toSet().size)
        for (state in states) {
            assertTrue("${state} 안내가 비어 있습니다", SettingsStatus.detail(state).isNotBlank())
        }
    }

    @Test
    fun bannerReflectsConfigAndSession() {
        val config = TranslationConfig(
            sourceLang = LanguageCatalog.ZH,
            targetLang = LanguageCatalog.KO,
            engine = TranslationEngines.EDGE
        )
        val banner = SettingsStatus.banner(
            config = config,
            overlayAllowed = true,
            projectionActive = true,
            serviceRunning = true
        )
        assertEquals("Edge 무료", banner.engineLabel)
        assertEquals("중국어 → 한국어", banner.languageLabel)
        assertEquals("화면 공유 실행 중", banner.captureLabel)
        assertEquals(SettingsStatus.CaptureState.LIVE, banner.state)
        assertEquals(SettingsStatus.accent(SettingsStatus.CaptureState.LIVE), banner.accent)
        assertEquals("플로팅 버튼 띄우기", banner.actionLabel)
    }

    @Test
    fun cacheLabelDescribesEmptyAndFilled() {
        assertEquals("번역 캐시 비어 있음", SettingsStatus.cacheLabel(0))
        assertEquals("번역 캐시 12문장", SettingsStatus.cacheLabel(12))
    }

    // ------------------------------------------------------------ 카드 레이아웃 값

    @Test
    fun cardTextIsReadableOnCardAndScreen() {
        val titleOnCard = SettingsLayoutSpec.contrast(
            SettingsLayoutSpec.TITLE, SettingsLayoutSpec.CARD_BG
        )
        val bodyOnCard = SettingsLayoutSpec.contrast(
            SettingsLayoutSpec.SUBTITLE, SettingsLayoutSpec.CARD_BG
        )
        val cardOnScreen = SettingsLayoutSpec.contrast(
            SettingsLayoutSpec.CARD_BG, SettingsLayoutSpec.SCREEN_BG
        )
        assertTrue("카드 제목 대비 $titleOnCard", titleOnCard >= 10.0)
        assertTrue("카드 본문 대비 $bodyOnCard", bodyOnCard >= 4.5)
        // 배경과 카드가 완전히 같으면 카드 경계가 사라집니다.
        assertTrue("카드/배경 대비 $cardOnScreen", cardOnScreen >= 1.03)
    }

    @Test
    fun layoutTokensAreComfortable() {
        assertTrue(SettingsLayoutSpec.CARD_RADIUS_DP in 12..28)
        assertTrue(SettingsLayoutSpec.CARD_PAD_X_DP >= 14)
        assertTrue(SettingsLayoutSpec.CARD_PAD_Y_DP >= 12)
        assertTrue(SettingsLayoutSpec.CARD_GAP_DP in 8..24)
        assertTrue(SettingsLayoutSpec.SCREEN_PAD_DP in 8..24)
        assertTrue("버튼 높이", SettingsLayoutSpec.BUTTON_HEIGHT_DP >= 44)
        assertTrue(SettingsLayoutSpec.STATUS_DOT_DP in 6..16)
        assertTrue(SettingsLayoutSpec.HERO_TITLE_SP > SettingsLayoutSpec.CARD_TITLE_SP)
        assertTrue(SettingsLayoutSpec.CARD_TITLE_SP > SettingsLayoutSpec.CARD_BODY_SP)
        assertTrue(SettingsLayoutSpec.CARD_BODY_SP > SettingsLayoutSpec.CAPTION_SP)
    }

    // ------------------------------------------------------------ 최근 번역 기록

    private fun block(translated: String, original: String = "원문") =
        TranslatedBlock(Rect(0, 0, 10, 10), original, translated)

    @Test
    fun historyKeepsNewestFirst() {
        val history = TranslationHistory(capacity = 5)
        history.addText("첫 번째", "first", 1_000L)
        history.addText("두 번째", "second", 2_000L)
        assertEquals(2, history.size)
        assertEquals("두 번째", history.newest()?.translated)
        assertEquals("두 번째", history.entries()[0].translated)
        assertEquals("첫 번째", history.entries()[1].translated)
    }

    @Test
    fun historyDropsDuplicatesAndRespectsCapacity() {
        val history = TranslationHistory(capacity = 3)
        history.addText("A", "a", 1L)
        history.addText("B", "b", 2L)
        history.addText("A", "a", 3L)
        assertEquals("중복은 쌓이지 않습니다", 2, history.size)
        assertEquals("A", history.entries()[0].translated)
        history.addText("C", "c", 4L)
        history.addText("D", "d", 5L)
        assertEquals(3, history.size)
        assertEquals("D", history.entries()[0].translated)
        assertEquals("C", history.entries()[1].translated)
        assertEquals("A", history.entries()[2].translated)
    }

    @Test
    fun historyIgnoresEmptyResults() {
        val history = TranslationHistory()
        assertNull(history.addText("   ", "x", 1L))
        assertNull(history.addBlocks(emptyList(), 1L))
        assertTrue(history.isEmpty)
    }

    @Test
    fun historyBlocksJoinLinesForCopy() {
        val history = TranslationHistory()
        val blocks = listOf(block("번역1", "원문1"), block("번역2", "원문2"))
        val entry = history.addBlocks(blocks, 10L)
        assertNotNull(entry)
        assertEquals(KindOfBlocks, entry!!.kind)
        assertEquals(2, entry.lineCount)
        assertEquals("번역1\n번역2", entry.translated)
        assertEquals("원문1\n원문2", entry.original)
    }

    private val KindOfBlocks: TranslationHistory.Kind = TranslationHistory.Kind.BLOCKS

    @Test
    fun historyPreviewIsShort() {
        val history = TranslationHistory()
        val long = "가".repeat(120)
        val entry = history.addText(long, "x", 1L)!!
        val preview = entry.preview(maxChars = 20)
        assertTrue("미리보기는 짧아야 합니다: $preview", preview.length <= 21)
        assertTrue(preview.endsWith("…"))
        assertEquals("짧은 번역", history.addText("짧은 번역", "x", 2L)!!.preview())
    }

    @Test
    fun timeAgoIsHumanReadable() {
        val now = 1_000_000_000L
        assertEquals("방금", TranslationHistory.timeAgo(now, now - 1_000L))
        assertEquals("12초 전", TranslationHistory.timeAgo(now, now - 12_000L))
        assertEquals("3분 전", TranslationHistory.timeAgo(now, now - 180_000L))
        assertEquals("2시간 전", TranslationHistory.timeAgo(now, now - 7_200_000L))
        assertEquals("1일 전", TranslationHistory.timeAgo(now, now - 90_000_000L))
        // 시계가 뒤로 가도 음수가 되지 않습니다.
        assertEquals("방금", TranslationHistory.timeAgo(now, now + 5_000L))
    }

    @Test
    fun rowLabelShowsLineCountForBlocks() {
        val blocks = listOf(block("a"), block("b"), block("c"))
        val entry = TranslationHistory().addBlocks(blocks, 0L)!!
        assertEquals("3줄", TranslationHistory.rowLabel(entry, 0L).substringAfter(" · "))
        val textEntry = TranslationHistory().addText("텍스트", "x", 0L)!!
        assertEquals("방금", TranslationHistory.rowLabel(textEntry, 0L))
    }

    @Test
    fun historyClearEmptiesList() {
        val history = TranslationHistory()
        history.addText("A", "a", 1L)
        history.clear()
        assertTrue(history.isEmpty)
        assertNull(history.newest())
    }

    // ------------------------------------------------------------ 연속 요청 취소

    @Test
    fun gateRejectsLateResultsOfPreviousRequest() {
        val gate = RequestGate()
        val first = gate.begin()
        assertTrue(gate.isCurrent(first))
        val second = gate.begin()
        assertFalse("이전 요청은 무효", gate.isCurrent(first))
        assertTrue(gate.isCurrent(second))
        assertEquals(second, gate.current())
    }

    @Test
    fun gateCancelInvalidatesEverything() {
        val gate = RequestGate()
        val token = gate.begin()
        gate.cancel()
        assertFalse(gate.isCurrent(token))
        // 취소 뒤 새로 시작한 요청은 다시 유효합니다.
        val next = gate.begin()
        assertTrue(gate.isCurrent(next))
        assertFalse(gate.isCurrent(0L))
    }

    @Test
    fun gateResetClearsState() {
        val gate = RequestGate()
        val token = gate.begin()
        gate.reset()
        assertFalse(gate.isCurrent(token))
        assertEquals(0L, gate.current())
    }

    // ------------------------------------------------------------ 응답 없음 감시

    @Test
    fun watchdogTimeoutDependsOnEngine() {
        assertEquals(
            CaptureWatchdogPolicy.EXTENDED_TIMEOUT_MS,
            CaptureWatchdogPolicy.timeoutFor(TranslationEngines.AI)
        )
        assertEquals(
            CaptureWatchdogPolicy.EXTENDED_TIMEOUT_MS,
            CaptureWatchdogPolicy.timeoutFor(TranslationEngines.LOCAL)
        )
        assertEquals(
            CaptureWatchdogPolicy.DEFAULT_TIMEOUT_MS,
            CaptureWatchdogPolicy.timeoutFor(TranslationEngines.EDGE)
        )
        assertTrue(
            CaptureWatchdogPolicy.EXTENDED_TIMEOUT_MS > CaptureWatchdogPolicy.DEFAULT_TIMEOUT_MS
        )
        assertTrue(CaptureWatchdogPolicy.DEFAULT_TIMEOUT_MS in 10_000L..60_000L)
    }

    @Test
    fun watchdogExpiresOnlyAfterTimeout() {
        assertFalse(CaptureWatchdogPolicy.isExpired(1_000L, 1_999L, 1_000L))
        assertTrue(CaptureWatchdogPolicy.isExpired(1_000L, 2_000L, 1_000L))
        assertTrue(CaptureWatchdogPolicy.isExpired(1_000L, 9_000L, 1_000L))
        // 시작 시각이 없으면 만료로 보지 않습니다.
        assertFalse(CaptureWatchdogPolicy.isExpired(0L, 99_999L, 1_000L))
    }

    // ------------------------------------------------------------ 프레임 크기

    @Test
    fun frameSizeMismatchUsesTolerance() {
        assertTrue("회전처럼 가로/세로가 뒤집히면 다른 크기입니다", FrameSizePolicy.mismatch(1080, 2400, 2400, 1080, tolerancePx = 2))
        assertTrue(FrameSizePolicy.mismatch(1080, 2400, 2316, 1080))
        assertFalse(FrameSizePolicy.mismatch(1080, 2400, 1082, 2399))
        // 목표 크기를 모르면(0) 판단하지 않습니다.
        assertFalse(FrameSizePolicy.mismatch(1080, 2400, 0, 0))
        assertFalse(FrameSizePolicy.mismatch(0, 0, 1080, 2400))
    }

    @Test
    fun frameScaleFactorsMatchTarget() {
        val (sx, sy) = FrameSizePolicy.scaleFactors(1080, 2400, 540, 1200)
        assertEquals(0.5f, sx, 0.0001f)
        assertEquals(0.5f, sy, 0.0001f)
        val (dx, dy) = FrameSizePolicy.scaleFactors(0, 0, 540, 1200)
        assertEquals(1f, dx, 0.0001f)
        assertEquals(1f, dy, 0.0001f)
    }

    // ------------------------------------------------------------ 카드 탭 복사

    @Test
    fun tapLayersAreClampedToScreen() {
        val boxes = listOf(
            ScreenBox(0, 0, 400, 200),
            ScreenBox(-50, -50, 100, 100),
            ScreenBox(900, 2300, 1200, 2500)
        )
        val layers = BlockTapSpec.planLayers(boxes, 1080, 2400)
        assertEquals(3, layers.size)
        for (layer in layers) {
            assertTrue(layer.left >= 0 && layer.top >= 0)
            assertTrue(layer.right <= 1080 && layer.bottom <= 2400)
        }
    }

    @Test
    fun tapLayersSkipTinyBoxesAndDuplicates() {
        val boxes = listOf(
            ScreenBox(10, 10, 20, 20),      // 너무 작음
            ScreenBox(100, 100, 400, 200),
            ScreenBox(100, 100, 400, 200)   // 중복
        )
        val layers = BlockTapSpec.planLayers(boxes, 1080, 2400)
        assertEquals(1, layers.size)
        assertEquals(100, layers[0].left)
    }

    @Test
    fun tapLayersAreCapped() {
        val boxes = (0 until 60).map { index ->
            ScreenBox(10, 10 + index * 20, 500, 40 + index * 20)
        }
        val layers = BlockTapSpec.planLayers(boxes, 1080, 2400)
        assertEquals(BlockTapSpec.MAX_LAYERS, layers.size)
    }

    @Test
    fun hitTestPicksSmallestContainingCard() {
        val boxes = listOf(
            ScreenBox(0, 0, 800, 400),
            ScreenBox(100, 100, 200, 160)
        )
        assertEquals(1, BlockTapSpec.indexAt(boxes, 150f, 130f))
        assertEquals(0, BlockTapSpec.indexAt(boxes, 500f, 300f))
        assertEquals(-1, BlockTapSpec.indexAt(boxes, 900f, 900f))
    }

    @Test
    fun gestureRulesSeparateTapAndLongPress() {
        assertFalse(BlockTapSpec.isLongPress(1_000L, 1_100L))
        assertTrue(BlockTapSpec.isLongPress(1_000L, 1_000L + BlockTapSpec.LONG_PRESS_MS))
        assertFalse(BlockTapSpec.moved(100f, 100f, 110f, 105f))
        assertTrue(BlockTapSpec.moved(100f, 100f, 100f + BlockTapSpec.TOUCH_SLOP_PX + 1, 100f))
    }

    @Test
    fun cardTapCopyIsOptInSoScrollingStillWorks() {
        // 카드 위 터치 창은 그 자리에서 시작한 스크롤을 먹으므로, 기본은 꼬야 v1.25의 터치 통과가 유지됩니다.
        assertFalse(CaptureService.DEFAULT_CARD_TAP)
        assertTrue(BlockTapSpec.MAX_LAYERS <= 32)
    }

    @Test
    fun copyMessageNamesWhatWasCopied() {
        assertEquals("번역문을 복사했습니다 · 3줄", BlockTapSpec.copyMessage(true, 3, false))
        assertEquals("원문을 복사했습니다 · 3줄", BlockTapSpec.copyMessage(true, 3, true))
        assertEquals("번역문을 복사했습니다", BlockTapSpec.copyMessage(false, 1, false))
    }

    @Test
    fun joinBlocksProducesCopyText() {
        val blocks = listOf(block("번역1", "원문1"), block("번역2", "원문2"))
        assertEquals("번역1\n번역2", BlockTapSpec.joinBlocks(blocks, original = false))
        assertEquals("원문1\n원문2", BlockTapSpec.joinBlocks(blocks, original = true))
    }

    // ------------------------------------------------------------ 결과 창 전환

    @Test
    fun resultToggleSwitchesBetweenOriginalAndTranslation() {
        val state = ResultViewState("원문 텍스트", "번역 텍스트")
        assertTrue(state.canToggle)
        assertEquals("번역 결과", state.header())
        assertEquals("번역 텍스트", state.currentText())
        assertTrue(state.toggle())
        assertTrue(state.showingOriginal)
        assertEquals("원문 (OCR)", state.header())
        assertEquals("원문 텍스트", state.currentText())
        assertEquals("번역 보기", state.toggleLabel())
        assertTrue(state.toggle())
        assertFalse(state.showingOriginal)
        assertEquals("번역 텍스트", state.currentText())
        assertEquals("원문 보기", state.toggleLabel())
    }

    @Test
    fun resultToggleAbsentWhenNoOriginal() {
        val noOriginal = ResultViewState(null, "번역")
        assertFalse(noOriginal.canToggle)
        assertFalse(noOriginal.toggle())
        assertEquals("번역", noOriginal.currentText())

        val same = ResultViewState("같은 글", "같은 글")
        assertFalse(same.canToggle)

        val blankOriginal = ResultViewState("   ", "번역")
        assertFalse(blankOriginal.canToggle)
    }

    @Test
    fun copyLabelFollowsVisibleText() {
        val state = ResultViewState("원문", "번역")
        assertEquals("번역", state.copyLabel())
        state.toggle()
        assertEquals("원문", state.copyLabel())
    }

    // ------------------------------------------------------------ 빈 결과 안내

    @Test
    fun emptyBlockMessagesDistinguishNetworkAndNoText() {
        assertEquals("", TranslateOutcome.blocksMessage(3, 0))
        assertTrue(TranslateOutcome.blocksMessage(0, 2).contains("번역 서버"))
        assertTrue(TranslateOutcome.blocksMessage(0, 0).contains("글자를 찾지 못했습니다"))
    }

    @Test
    fun textMessagesExplainServerFailure() {
        assertTrue(
            TranslateOutcome.textMessage("번역 서버 연결 실패\n\n원문", "원문").contains("원문만 표시")
        )
        assertTrue(TranslateOutcome.textMessage("", "").contains("글자를 찾지 못했습니다"))
        assertEquals("", TranslateOutcome.textMessage("번역", "원문"))
    }

    @Test
    fun partialNoteOnlyWhenSomeLinesFailed() {
        assertEquals("", TranslateOutcome.partialNote(0, 5))
        assertEquals("", TranslateOutcome.partialNote(5, 5))
        assertEquals("5줄 중 3줄 번역", TranslateOutcome.partialNote(2, 5))
    }

    // ------------------------------------------------------------ 번역 캐시 저장

    @Test
    fun cacheSnapshotRoundTripsAwkwardKeys() {
        val entries = listOf(
            "edge|zh|ko\u0000서울" to "Seoul",
            "key with tab\tand newline\n" to "값 with 한글"
        )
        val encoded = CacheSnapshot.encode(entries)
        assertTrue(encoded.startsWith(CacheSnapshot.HEADER))
        val decoded = CacheSnapshot.decode(encoded)
        assertEquals(entries, decoded)
    }

    @Test
    fun cacheSnapshotRejectsGarbage() {
        assertTrue(CacheSnapshot.decode(null).isEmpty())
        assertTrue(CacheSnapshot.decode("").isEmpty())
        assertTrue(CacheSnapshot.decode("다른 형식\nabc").isEmpty())
        val broken = CacheSnapshot.HEADER + "\n\t\nnot-base64\t***\n"
        assertTrue(CacheSnapshot.decode(broken).isEmpty())
    }

    @Test
    fun cacheSnapshotKeepsNewestEntriesOnly() {
        val entries = (0 until 300).map { "k$it" to "v$it" }
        val decoded = CacheSnapshot.decode(CacheSnapshot.encode(entries, maxEntries = 10))
        assertEquals(10, decoded.size)
        assertEquals("k290" to "v290", decoded.first())
        assertEquals("k299" to "v299", decoded.last())
    }

    @Test
    fun translateCacheRestoresAndCountsHits() {
        val cache = TranslateCache(maxEntries = 4)
        cache.put("a", "A")
        cache.put("b", "B")
        assertEquals("A", cache.get("a"))
        assertNull(cache.get("zzz"))
        assertEquals(1, cache.hitCount())
        assertEquals(1, cache.missCount())
        assertEquals(0.5f, cache.hitRate(), 0.0001f)

        val restored = TranslateCache(maxEntries = 4)
        restored.restore(cache.snapshot())
        assertEquals("A", restored.get("a"))
        assertEquals("B", restored.get("b"))
        assertEquals(2, restored.size())
    }

    @Test
    fun translateCacheEvictsOldest() {
        val cache = TranslateCache(maxEntries = 2)
        cache.put("a", "A")
        cache.put("b", "B")
        cache.put("c", "C")
        assertEquals(2, cache.size())
        assertNull(cache.get("a"))
        assertEquals("C", cache.get("c"))
    }

    // ------------------------------------------------------------ 메뉴 · 카드 스타일

    @Test
    fun menuSummaryShowsEngineAndLanguage() {
        val summary = MenuStyle.summary(TranslationEngines.EDGE, "zh", "ko")
        assertEquals("Edge 무료 · 중국어 → 한국어", summary)
        assertTrue(MenuStyle.summary(TranslationEngines.AUTO, "auto", "ko").startsWith("자동 · "))
    }

    @Test
    fun menuTokensKeepRowsTouchable() {
        assertTrue(MenuStyle.MIN_ROW_HEIGHT_DP >= 40)
        assertTrue(FloatingUiSpec.MENU_ROW_HEIGHT_DP >= MenuStyle.MIN_ROW_HEIGHT_DP)
        assertTrue(FloatingUiSpec.MENU_WIDTH_DP in 180..260)
        assertTrue(MenuStyle.HEADER_TITLE_SP > MenuStyle.HEADER_SUB_SP)
        // 흐리게 그린 글자도 배경과 완전히 같아지지 않습니다.
        val dim = MenuStyle.dim(FloatingUiSpec.COL_TEXT)
        assertEquals(0x66, (dim ushr 24) and 0xFF)
    }

    @Test
    fun blockCardsGotMoreOpaqueAndBreathable() {
        assertTrue(BlockOverlayStyle.coversBackdrop())
        assertTrue(BlockOverlayStyle.alphaOf(BlockOverlayStyle.BACKGROUND) >= 0xF5)
        assertTrue(BlockOverlayStyle.MIN_FONT_DP >= 10.5f)
        assertTrue(BlockOverlayStyle.MIN_BOX_WIDTH_DP >= 60f)
        assertTrue(BlockOverlayStyle.MIN_PAD_X_DP >= 7f)
        assertEquals(1.2f, BlockOverlayStyle.LINE_SPACING_MULT, 0.0001f)
        // v1.24에서 정한 최소 명암비는 그대로 유지합니다.
        val ratio = BlockOverlayStyle.contrastRatio(
            BlockOverlayStyle.TEXT,
            BlockOverlayStyle.compositeOverBlack(BlockOverlayStyle.BACKGROUND)
        )
        assertTrue("명암비 $ratio", ratio >= 7.0)
    }

    private fun moduleDir(): File? {
        val candidates = listOf(
            File("app"),
            File("../app"),
            File(System.getProperty("user.dir"), "app")
        )
        return candidates.firstOrNull { File(it, "build.gradle.kts").isFile }
    }
}
