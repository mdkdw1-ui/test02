package com.dsa.test02

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/**
 * v1.43: 디자인·기능 업그레이드 테스트.
 *
 * - 번역 엔진 회복탄력성: 연속 실패 시 Edge 무료 회로 차단기(20초→최대 60초 쿨다운),
 *   오프라인(이름 풀이 실패·연결 거부) 즉시 실패, 재시도 대기 계산, 상태 문구.
 * - OCR 흔들림 재사용: [FuzzyTranslationMemo] 와 [TranslationClient] 캐시 배선
 *   (같은 줄이 1~2글자 다르게 읽혀도 방금 번역을 재사용, 목적지 언어·시간 범위 분리).
 * - 동영상 절전 백오프: [VideoIdleBackoffPolicy] 오래 정지한 화면에서 확인 주기 완화.
 * - 상태 필 피드백: [StatusFeedback] 문구 → 색/종류.
 * - 빠른 투명도: [OverlayQuickOpacity] 단계 순환·안내 문구.
 * - 설정 화면 '빠른 이동' 칩: [SettingsQuickJump] 이름·스크롤 위치, 히어로 캐시 줄.
 * - 새 디자인 자산(브랜드 타일·아이콘 타일·투명도 아이콘)과 화면 배선, 버전 143.
 */
class V143LogicTest {

    // ------------------------------------------------------------ 버전

    @Test
    fun versionIs143() {
        // v1.44에서 버전이 오르면 "143 이상 + build.gradle 일치"로 완화합니다.
        assertTrue(AppBrand.VERSION_CODE >= 143)
        assertEquals("1." + (AppBrand.VERSION_CODE - 100), AppBrand.VERSION_NAME)
        assertEquals("My 화면번역 v${AppBrand.VERSION_NAME}", AppBrand.titleWithVersion())
        assertEquals(143, AppBrand.VERSION_CODE)
        assertEquals("1.43", AppBrand.VERSION_NAME)
    }

    @Test
    fun versionMatchesBuildGradle() {
        val dir = moduleDir()
        assumeTrue("app module 경로를 찾지 못해 버전 검사를 건너뜁니다", dir != null)
        val gradle = File(dir!!, "build.gradle.kts").readText()
        val code = Regex("versionCode\\s*=\\s*(\\d+)").find(gradle)?.groupValues?.get(1)
        val name = Regex("versionName\\s*=\\s*\"([^\"]+)\"").find(gradle)?.groupValues?.get(1)
        assertEquals("143", code)
        assertEquals("1.43", name)
        assertEquals(AppBrand.VERSION_CODE.toString(), code)
        assertEquals(AppBrand.VERSION_NAME, name)
    }

    // ------------------------------------------------------------ 회로 차단기

    @Test
    fun breakerStaysClosedUntilThresholdThenOpensWithCooldown() {
        val breaker = EngineCircuitBreaker(failureThreshold = 2, baseCooldownMs = 20_000L, maxCooldownMs = 60_000L)
        assertEquals(CircuitState.CLOSED, breaker.state(0L))
        assertFalse(breaker.isBlocked(0L))
        assertEquals(0L, breaker.remainingMs(0L))

        // 첫 실패는 아직 닫힘.
        assertEquals(CircuitState.CLOSED, breaker.onFailure(1_000L))
        assertFalse(breaker.isBlocked(1_000L))
        assertEquals(1, breaker.consecutiveFailures())

        // 두 번째 연속 실패 → 열림(기본 쿨다운 20초).
        assertEquals(CircuitState.OPEN, breaker.onFailure(2_000L))
        assertTrue(breaker.isBlocked(2_000L))
        assertEquals(20_000L, breaker.remainingMs(2_000L))
        assertEquals(20_000L, breaker.cooldownMs())

        // 쿨다운 끝 1ms 전까지는 막힘, 끝나는 순간 시험 호출(HALF_OPEN).
        assertTrue(breaker.isBlocked(21_999L))
        assertEquals(CircuitState.OPEN, breaker.state(21_999L))
        assertFalse(breaker.isBlocked(22_000L))
        assertEquals(CircuitState.HALF_OPEN, breaker.state(22_000L))
        assertEquals(0L, breaker.remainingMs(22_000L))
    }

    @Test
    fun breakerHalfOpenSuccessClosesAndResetsCooldown() {
        val breaker = EngineCircuitBreaker(failureThreshold = 2, baseCooldownMs = 20_000L, maxCooldownMs = 60_000L)
        breaker.onFailure(0L)
        breaker.onFailure(0L)
        assertEquals(CircuitState.HALF_OPEN, breaker.state(20_000L))

        breaker.onSuccess()
        assertEquals(CircuitState.CLOSED, breaker.state(20_000L))
        assertEquals(0, breaker.consecutiveFailures())
        assertEquals(20_000L, breaker.cooldownMs())
        // 다시 실패하면 처음부터 두 번 쌓여야 열립니다.
        assertEquals(CircuitState.CLOSED, breaker.onFailure(30_000L))
        assertEquals(CircuitState.OPEN, breaker.onFailure(30_000L))
    }

    @Test
    fun breakerHalfOpenFailureDoublesCooldownUpToMax() {
        val breaker = EngineCircuitBreaker(failureThreshold = 2, baseCooldownMs = 20_000L, maxCooldownMs = 60_000L)
        breaker.onFailure(0L)
        breaker.onFailure(0L)
        // 20초 뒤 시험 호출이 또 실패 → 쿨다운 40초.
        assertEquals(CircuitState.OPEN, breaker.onFailure(20_000L))
        assertEquals(40_000L, breaker.cooldownMs())
        assertEquals(40_000L, breaker.remainingMs(20_000L))
        assertEquals(CircuitState.OPEN, breaker.state(59_999L))
        assertEquals(CircuitState.HALF_OPEN, breaker.state(60_000L))

        // 또 실패 → 80초가 아니라 상한 60초.
        assertEquals(CircuitState.OPEN, breaker.onFailure(60_000L))
        assertEquals(60_000L, breaker.cooldownMs())
        assertEquals(60_000L, breaker.remainingMs(60_000L))
        assertEquals(CircuitState.HALF_OPEN, breaker.state(120_000L))
    }

    @Test
    fun breakerIgnoresLateFailureWhileAlreadyOpen() {
        val breaker = EngineCircuitBreaker(failureThreshold = 2, baseCooldownMs = 20_000L, maxCooldownMs = 60_000L)
        breaker.onFailure(1_000L)
        breaker.onFailure(2_000L)
        // 동시에 떠 있던 다른 요청이 3초에 실패해도 쿨다운 시작·길이를 늘리지 않습니다.
        assertEquals(CircuitState.OPEN, breaker.onFailure(3_000L))
        assertEquals(20_000L, breaker.cooldownMs())
        assertEquals(19_000L, breaker.remainingMs(3_000L))
        assertEquals(CircuitState.HALF_OPEN, breaker.state(22_000L))
    }

    @Test
    fun breakerThresholdOneAndResetWork() {
        val breaker = EngineCircuitBreaker(failureThreshold = 1, baseCooldownMs = 5_000L, maxCooldownMs = 10_000L)
        assertEquals(CircuitState.OPEN, breaker.onFailure(100L))
        assertTrue(breaker.isBlocked(100L))
        breaker.reset()
        assertEquals(CircuitState.CLOSED, breaker.state(100L))
        assertEquals(0, breaker.consecutiveFailures())
        assertEquals(5_000L, breaker.cooldownMs())
    }

    // ------------------------------------------------------------ 네트워크 실패 분류

    @Test
    fun immediateFailuresSkipRetryWhileTimeoutsRetry() {
        assertTrue(NetworkFailurePolicy.isImmediateFailure(UnknownHostException("offline")))
        assertTrue(NetworkFailurePolicy.isImmediateFailure(ConnectException("refused")))
        assertTrue(NetworkFailurePolicy.isImmediateFailure(NoRouteToHostException("no route")))
        // 감싼 예외의 원인까지 봅니다.
        assertTrue(NetworkFailurePolicy.isImmediateFailure(RuntimeException(UnknownHostException("nested"))))
        // 시간 초과·일반 IO 는 재시도할 만한 실패입니다.
        assertFalse(NetworkFailurePolicy.isImmediateFailure(SocketTimeoutException("timeout")))
        assertFalse(NetworkFailurePolicy.isImmediateFailure(java.io.IOException("reset")))
        assertFalse(NetworkFailurePolicy.isImmediateFailure(null))
    }

    @Test
    fun retryDelayMatchesPreviousBackoffAndIsCapped() {
        assertEquals(200L, NetworkFailurePolicy.retryDelayMs(1))
        assertEquals(400L, NetworkFailurePolicy.retryDelayMs(2))
        assertEquals(600L, NetworkFailurePolicy.retryDelayMs(3))
        assertEquals(1_500L, NetworkFailurePolicy.retryDelayMs(20))
        assertEquals(0L, NetworkFailurePolicy.retryDelayMs(0))
        assertEquals(300L, NetworkFailurePolicy.retryDelayMs(1, baseMs = 300L))
    }

    @Test
    fun edgeHealthTracksCooldownAndReportsLabel() {
        val savedClock = EdgeHealth.clock
        try {
            var now = 1_000_000L
            EdgeHealth.clock = { now }
            EdgeHealth.reset()
            assertTrue(EdgeHealth.allowAttempt())
            assertNull(EdgeHealth.cooldownLabel())
            assertEquals(CircuitState.CLOSED, EdgeHealth.state())

            EdgeHealth.onTransportFailure()
            assertFalse(EdgeHealth.isOpen())
            EdgeHealth.onTransportFailure()
            assertTrue(EdgeHealth.isOpen())
            val label = EdgeHealth.cooldownLabel()
            assertNotNull(label)
            assertTrue(label!!.contains("Edge 무료"))
            assertTrue(label.contains("20초 뒤"))

            now += 5_000L
            assertTrue(EdgeHealth.cooldownLabel()!!.contains("15초 뒤"))
            assertFalse(EdgeHealth.allowAttempt())

            // 쿨다운이 끝나면 시험 호출을 허용하고, 성공하면 다시 정상.
            now += 15_000L
            assertTrue(EdgeHealth.allowAttempt())
            assertEquals(CircuitState.HALF_OPEN, EdgeHealth.state())
            EdgeHealth.onSuccess()
            assertEquals(CircuitState.CLOSED, EdgeHealth.state())
            assertNull(EdgeHealth.cooldownLabel())
        } finally {
            EdgeHealth.clock = savedClock
            EdgeHealth.reset()
        }
    }

    @Test
    fun edgeTranslatorIsWiredToBreakerAndOfflineFastFail() {
        val edge = mainFile("java/com/dsa/test02/MicrosoftEdgeTranslator.kt") ?: return
        for (token in listOf(
            "EdgeHealth.allowAttempt()",
            "EdgeHealth.onSuccess()",
            "EdgeHealth.onTransportFailure()",
            "NetworkFailurePolicy.isImmediateFailure(e)",
            "NetworkFailurePolicy.retryDelayMs(attempt)"
        )) {
            assertTrue("MicrosoftEdgeTranslator.kt 에 '$token' 배선이 필요합니다", edge.contains(token))
        }
        // 유료 번역 API 를 새로 붙이지 않았는지(기존 결정 유지).
        assertFalse(edge.contains("api.openai.com"))
        assertFalse(edge.contains("api.deepl.com"))
    }

    // ------------------------------------------------------------ OCR 흔들림 재사용 메모

    @Test
    fun memoReusesTranslationForOcrJitter() {
        val memo = FuzzyTranslationMemo(maxEntries = 8, maxAgeMs = 60_000L)
        memo.record("ko|edge", "こんにちは世界", "안녕 세상", 1_000L)
        assertEquals(1, memo.size())
        // 한 글자 오인식(世界 → 世昇).
        assertEquals("안녕 세상", memo.find("ko|edge", "こんにちは世昇", 2_000L))
        // 문장부호·공백 흔들림.
        assertEquals("안녕 세상", memo.find("ko|edge", "こんにちは 世界。", 2_000L))
        // 실제로 다른 줄은 가져오지 않습니다.
        assertNull(memo.find("ko|edge", "まったく別の文章です", 2_000L))
        // 다른 목적지 언어·엔진 묶음과는 섞이지 않습니다.
        assertNull(memo.find("ja|edge", "こんにちは世昇", 2_000L))
        // 시간이 지나면 쓰지 않습니다(경계 포함).
        assertEquals("안녕 세상", memo.find("ko|edge", "こんにちは世昇", 61_000L))
        assertNull(memo.find("ko|edge", "こんにちは世昇", 61_001L))
    }

    @Test
    fun memoShortLinesNeedExactCharacters() {
        val memo = FuzzyTranslationMemo()
        memo.record("s", "はい", "네", 0L)
        assertEquals("네", memo.find("s", "はい!", 10L))
        assertNull(memo.find("s", "はいい", 10L))
    }

    @Test
    fun memoCapsSizeIgnoresBlankAndFindsBestMatch() {
        val memo = FuzzyTranslationMemo(maxEntries = 2, maxAgeMs = 60_000L)
        memo.record("s", "こんにちは世界", "A", 1_000L)
        memo.record("s", "こんにちは世昇", "B", 2_000L)
        // 정확히 같은 쪽(유사도 1.0)이 더 비슷합니다.
        assertEquals("B", memo.find("s", "こんにちは世昇", 3_000L))
        // 한 글자씩 다른 중간 줄은 둘 다 유사도가 같아 최신(B)을 씁니다.
        assertEquals("B", memo.find("s", "こんにちは世畍", 3_000L))

        // 빈 값은 저장하지 않습니다.
        memo.record("s", "   ", "X", 4_000L)
        memo.record("s", "X", "   ", 4_000L)
        assertEquals(2, memo.size())

        // 용량을 넘으면 가장 오래된 것부터 버립니다.
        memo.record("s", "ありがとうございます", "C", 5_000L)
        assertEquals(2, memo.size())
        assertEquals("C", memo.find("s", "ありがとうございます", 6_000L))
        // "こんにちは世界"(A)는 버려졌으므로 가까운 B 로 매칭됩니다.
        assertEquals("B", memo.find("s", "こんにちは世界", 6_000L))

        memo.clear()
        assertEquals(0, memo.size())
    }

    @Test
    fun translationClientReusesRecentTranslationForOcrJitter() {
        GlossaryHolder.reset()
        TranslationClient.clearCache()
        try {
            val glossary = Glossary()
            glossary.put("Genshin Impact", "원신")
            GlossaryHolder.update(glossary, true)
            val config = TranslationConfig(
                sourceLang = LanguageCatalog.EN,
                targetLang = LanguageCatalog.KO,
                engine = TranslationEngines.EDGE
            )
            // 용어집만으로 된 줄은 네트워크 없이 고정 번역어로 원복되어 캐시·퍼지 메모에 기록됩니다.
            assertEquals("원신", TranslationClient.translate("Genshin Impact", config))
            // OCR 이 한 글자를 잘못 읽은 같은 줄 — 문자 그대로의 캐시 키는 다르지만 퍼지 메모가 재사용합니다.
            assertEquals("원신", TranslationClient.cached("Genshin Impakt", config))
            assertTrue(TranslationClient.memoSize() >= 1)
            // 목적지 언어가 다르면 재사용하지 않습니다.
            assertNull(TranslationClient.cached("Genshin Impakt", config.copy(targetLang = LanguageCatalog.JA)))
            // 실제로 다른 줄도 가져오지 않습니다.
            assertNull(TranslationClient.cached("Completely different sentence", config))

            TranslationClient.clearCache()
            assertEquals(0, TranslationClient.memoSize())
        } finally {
            GlossaryHolder.reset()
            TranslationClient.clearCache()
        }
    }

    @Test
    fun translationClientIsWiredToFuzzyMemo() {
        val client = mainFile("java/com/dsa/test02/TranslationClient.kt") ?: return
        for (token in listOf(
            "private val memo = FuzzyTranslationMemo()",
            "memo.find(memoScope(config, source)",
            "memo.record(memoScope(config, source)",
            "memoScope(config, item.source)",
            "memo.clear()",
            "fun memoSize()"
        )) {
            assertTrue("TranslationClient.kt 에 '$token' 배선이 필요합니다", client.contains(token))
        }
    }

    // ------------------------------------------------------------ 동영상 절전 백오프

    @Test
    fun idleBackoffKeepsFastPollingAtFirstThenRelaxes() {
        val base = VideoAutoPolicy.EXCLUDE_INTERVAL_MS
        assertEquals(300L, base)
        // 처음 30회(약 9초)는 기존 300ms 그대로 — 자막 반응 속도 유지.
        assertEquals(300L, VideoIdleBackoffPolicy.delayFor(base, 0))
        assertEquals(300L, VideoIdleBackoffPolicy.delayFor(base, 29))
        // 그 뒤 1.5배, 90회 뒤 2배.
        assertEquals(450L, VideoIdleBackoffPolicy.delayFor(base, 30))
        assertEquals(450L, VideoIdleBackoffPolicy.delayFor(base, 89))
        assertEquals(600L, VideoIdleBackoffPolicy.delayFor(base, 90))
        assertEquals(600L, VideoIdleBackoffPolicy.delayFor(base, 10_000))
    }

    @Test
    fun idleBackoffNeverExceedsCapAndKeepsEmptyCheckFast() {
        // 폴백 모드 기본 주기(650/850ms)도 상한 1200ms 안으로.
        assertEquals(975L, VideoIdleBackoffPolicy.delayFor(650L, 30))
        assertEquals(1_200L, VideoIdleBackoffPolicy.delayFor(650L, 90))
        assertEquals(1_200L, VideoIdleBackoffPolicy.delayFor(850L, 90))
        // 자막이 사라졌는지 확인 중이면 언제나 기본 주기.
        assertEquals(300L, VideoIdleBackoffPolicy.delayFor(300L, 5_000, pendingEmptyCheck = true))
        assertEquals(0L, VideoIdleBackoffPolicy.delayFor(0L, 100))
        assertEquals("정상", VideoIdleBackoffPolicy.stageName(0))
        assertEquals("절전1", VideoIdleBackoffPolicy.stageName(30))
        assertEquals("절전2", VideoIdleBackoffPolicy.stageName(90))
    }

    @Test
    fun captureServiceUsesIdleBackoffAndResetsOnChange() {
        val source = captureServiceSource() ?: return
        assertNotNull(functionBody(source, "private fun videoTick()"))
        assertTrue("절전 백오프 계산", source.contains("VideoIdleBackoffPolicy.delayFor("))
        assertTrue("기본 주기 계산 유지", source.contains("CaptureExclusionPolicy.tickDelayMs("))
        // 정지 감지(모션·셀 변화 없음)와 빈 프레임에서 유휴 횟수를 셉니다.
        val skipCount = Regex("videoIdleRounds\\+\\+").findAll(source).count()
        assertTrue("유휴 횟수 증가 지점(개수=$skipCount)", skipCount >= 3)
        // 화면이 바뀌면 즉시 초기화.
        assertTrue(source.contains("videoIdleRounds = 0"))
    }

    // ------------------------------------------------------------ 상태 필 피드백

    @Test
    fun statusFeedbackClassifiesMessages() {
        assertEquals(StatusFeedback.Kind.INFO, StatusFeedback.kindOf(""))
        assertEquals(StatusFeedback.Kind.WORKING, StatusFeedback.kindOf("인식 중..."))
        assertEquals(StatusFeedback.Kind.WORKING, StatusFeedback.kindOf("번역 중입니다 · 끝난 뒤 다시 눌러 주세요"))
        assertEquals(
            StatusFeedback.Kind.ERROR,
            StatusFeedback.kindOf("번역 서버에 연결하지 못했습니다 · 잠시 뒤 다시 시도해 주세요")
        )
        assertEquals(StatusFeedback.Kind.ERROR, StatusFeedback.kindOf("번역 실패 · Microsoft Edge (무료) (300ms). 설정을 확인해 주세요."))
        assertEquals(StatusFeedback.Kind.ERROR, StatusFeedback.kindOf("이 기기의 읽어주기(TTS) 엔진을 사용할 수 없습니다"))
        assertEquals(StatusFeedback.Kind.WARN, StatusFeedback.kindOf("최근 번역 기록이 없습니다 · 먼저 한 번 번역해 주세요"))
        assertEquals(StatusFeedback.Kind.WARN, StatusFeedback.kindOf("화면 공유를 허용해 주세요"))
        assertEquals(StatusFeedback.Kind.WARN, StatusFeedback.kindOf("Edge 무료 잠시 쉬는 중 · 15초 뒤 자동 재시도"))
        assertEquals(StatusFeedback.Kind.SUCCESS, StatusFeedback.kindOf("번역 고정 켜짐 · 화면이 움직여도 유지"))
        assertEquals(StatusFeedback.Kind.SUCCESS, StatusFeedback.kindOf("같은 화면 · 캐시에서 표시"))
        assertEquals(StatusFeedback.Kind.SUCCESS, StatusFeedback.kindOf("용어집에 저장했습니다: A → B"))
        assertEquals(StatusFeedback.Kind.INFO, StatusFeedback.kindOf("번역 상자 투명도 80% · 다시 누르면 다음 단계"))
    }

    @Test
    fun statusFeedbackColorsAreDistinctReadableAndMatchPalette() {
        assertEquals(FloatingUiSpec.COL_SKY, StatusFeedback.dotColor(StatusFeedback.Kind.INFO))
        assertEquals(FloatingUiSpec.COL_WORKING, StatusFeedback.dotColor(StatusFeedback.Kind.WORKING))
        assertEquals(FloatingUiSpec.COL_READY, StatusFeedback.dotColor(StatusFeedback.Kind.SUCCESS))
        assertEquals(FloatingUiSpec.COL_CORAL, StatusFeedback.dotColor(StatusFeedback.Kind.ERROR))
        assertTrue(
            StatusFeedback.dotColor(StatusFeedback.Kind.ERROR) !=
                StatusFeedback.dotColor(StatusFeedback.Kind.SUCCESS)
        )
        // 어두운 상태 필 배경 위에서 점 색이 4.5:1 이상 보입니다.
        for (kind in StatusFeedback.Kind.values()) {
            val ratio = BlockOverlayStyle.contrastRatio(
                StatusFeedback.dotColor(kind), FloatingUiSpec.COL_PANEL_BOTTOM
            )
            assertTrue("$kind 대비 부족: $ratio", ratio >= 4.5)
            assertTrue("$kind 테두리 반투명", (StatusFeedback.borderColor(kind) ushr 24) >= 0x40)
        }
        val labels = StatusFeedback.Kind.values().map { StatusFeedback.label(it) }
        assertEquals(labels.size, labels.toSet().size)
        assertTrue(labels.all { it.isNotBlank() })
    }

    @Test
    fun statusFeedbackIsWiredIntoStatusPill() {
        val source = captureServiceSource() ?: return
        val body = functionBody(source, "private fun showStatus(") ?: return
        assertTrue(body.contains("StatusFeedback.kindOf(text)"))
        assertTrue(body.contains("StatusFeedback.dotColor(feedbackKind)"))
        assertTrue(body.contains("StatusFeedback.borderColor(feedbackKind)"))
        // 기존 토큰(테스트·접근성) 유지.
        assertTrue(body.contains("panelBackground("))
        assertTrue(body.contains("statusDotDrawable("))
    }

    // ------------------------------------------------------------ 빠른 투명도

    @Test
    fun quickOpacityCyclesThroughSteps() {
        assertEquals(listOf(100, 80, 60), OverlayQuickOpacity.steps)
        assertEquals(80, OverlayQuickOpacity.next(100))
        assertEquals(60, OverlayQuickOpacity.next(80))
        assertEquals(100, OverlayQuickOpacity.next(60))
        // 목록에 없는 중간 값(설정에서 고른 90·70)은 그보다 낮은 쪽으로.
        assertEquals(80, OverlayQuickOpacity.next(90))
        assertEquals(60, OverlayQuickOpacity.next(70))
        assertEquals(100, OverlayQuickOpacity.next(0))
        assertEquals("80%", OverlayQuickOpacity.label(80))
        assertEquals("60%", OverlayQuickOpacity.label(60))

        val dark = OverlayQuickOpacity.appliedMessage(80, OverlayStyleModes.DARK_CARD)
        assertTrue(dark.contains("80%"))
        assertTrue(dark.contains("투명도"))
        val adaptive = OverlayQuickOpacity.appliedMessage(80, OverlayStyleModes.ADAPTIVE)
        assertTrue(adaptive.contains("100%"))
        assertTrue(adaptive.contains("다크 카드"))
        assertTrue(adaptive.contains("80%"))
    }

    @Test
    fun quickOpacityIsWiredIntoMenu() {
        val source = captureServiceSource() ?: return
        val menu = functionBody(source, "private fun toggleMenu()") ?: return
        assertTrue(menu.contains("MenuIconKind.OPACITY"))
        assertTrue(menu.contains("OverlayQuickOpacity.label("))
        assertTrue(menu.contains("cycleOverlayOpacity()"))
        val cycle = functionBody(source, "private fun cycleOverlayOpacity()") ?: return
        assertTrue(cycle.contains("OverlayQuickOpacity.next(current.bgOpacity)"))
        assertTrue(cycle.contains("AppearanceStore.save(videoPrefs(), updated)"))
        assertTrue(cycle.contains("showBlocks(lastBlocks)"))
        assertTrue(cycle.contains("showStatus(OverlayQuickOpacity.appliedMessage("))
    }

    // ------------------------------------------------------------ 설정 빠른 이동 · 히어로

    @Test
    fun quickJumpLabelsShortenCardTitles() {
        assertEquals("접근성", SettingsQuickJump.jumpLabel(OverlayRenderPolicy.ACCESSIBILITY_CARD_TITLE))
        assertEquals("언어", SettingsQuickJump.jumpLabel("언어"))
        assertEquals("상자 모양", SettingsQuickJump.jumpLabel(OverlayStyleSetting.TITLE))
        assertEquals("동영상", SettingsQuickJump.jumpLabel(VideoModeSetting.TITLE))
        assertEquals("외형", SettingsQuickJump.jumpLabel(AppearanceSetting.TITLE))
        assertEquals("OCR", SettingsQuickJump.jumpLabel(OcrSetting.TITLE))
        assertEquals("용어집", SettingsQuickJump.jumpLabel(GlossarySetting.TITLE))
        assertEquals("엔진", SettingsQuickJump.jumpLabel("번역 엔진"))
        assertEquals("AI", SettingsQuickJump.jumpLabel("AI 번역 (선택)"))
        assertEquals("고급", SettingsQuickJump.jumpLabel("고급 · 사용자 서버 / 바이두"))
        assertEquals("도구", SettingsQuickJump.jumpLabel("도구 · 확인"))
        // 모르는 제목은 앞 6글자(뒤 공백은 떼어 냅니다).
        assertEquals("기타 항목", SettingsQuickJump.jumpLabel("기타 항목 제목 더 길게"))
    }

    @Test
    fun quickJumpGeometryKeepsChipComfortableAndScrollSafe() {
        assertTrue(SettingsQuickJump.CHIP_HEIGHT_DP in 32..40)
        assertEquals(SettingsQuickJump.CHIP_HEIGHT_DP / 2, SettingsQuickJump.CHIP_RADIUS_DP)
        assertTrue(SettingsQuickJump.CHIP_GAP_DP in 4..10)
        assertTrue(SettingsQuickJump.CHIP_PAD_X_DP >= 10)
        assertTrue(SettingsQuickJump.SCROLL_TOP_INSET_DP in 1..24)
        assertEquals(475, SettingsQuickJump.scrollYFor(500, 25))
        assertEquals(0, SettingsQuickJump.scrollYFor(10, 25))
        assertEquals(500, SettingsQuickJump.scrollYFor(500, 0))
    }

    @Test
    fun heroCacheLineShowsReuseRate() {
        assertEquals("번역 캐시 비어 있음", SettingsStatus.cacheLine(0, 0.5f))
        assertEquals("번역 캐시 12문장", SettingsStatus.cacheLine(12, 0f))
        assertEquals("번역 캐시 12문장 · 재사용 64%", SettingsStatus.cacheLine(12, 0.64f))
        assertTrue(SettingsStatus.cacheLine(12, 1.5f).endsWith("재사용 100%"))
        assertTrue(SettingsStatus.cacheLine(12, -1f) == "번역 캐시 12문장")
    }

    // ------------------------------------------------------------ 디자인 자산 · 배선

    @Test
    fun designConstantsStayBalanced() {
        assertTrue(MenuStyle.ROW_ICON_TILE_DP in 24..36)
        assertTrue(MenuStyle.ROW_ICON_SIZE_DP in 14..24)
        assertTrue(MenuStyle.ROW_ICON_TILE_DP - MenuStyle.ROW_ICON_SIZE_DP >= 6)
        assertTrue(MenuStyle.HEADER_TILE_DP in 24..32)
        assertTrue(HeroStyle.BRAND_TILE_DP in 28..44)
        assertTrue(MenuIconKind.values().toList().contains(MenuIconKind.OPACITY))
    }

    @Test
    fun floatingUiHasBrandTileGradientDotAndOpacityIcon() {
        val floating = mainFile("java/com/dsa/test02/FloatingUi.kt") ?: return
        assertTrue(floating.contains("class BrandTileView("))
        assertTrue(floating.contains("fun Context.gradientDotDrawable("))
        assertTrue(floating.contains("MenuIconKind.OPACITY ->"))
        assertTrue(floating.contains("VERSION_NAME = \"1.43\""))
    }

    @Test
    fun mainActivityWiresBrandTileQuickJumpAndCacheLine() {
        val activity = mainFile("java/com/dsa/test02/MainActivity.kt") ?: return
        for (token in listOf(
            "BrandTileView(context)",
            "HorizontalScrollView(this)",
            "quickJumpChip(",
            "cardJumpTargets.add(",
            "SettingsQuickJump.scrollYFor(",
            "SettingsStatus.cacheLine(",
            "gradientDotDrawable("
        )) {
            assertTrue("MainActivity.kt 에 '$token' 배선이 필요합니다", activity.contains(token))
        }
    }

    @Test
    fun captureServiceWiresBrandTileIconTileAndEdgeCooldown() {
        val source = captureServiceSource() ?: return
        for (token in listOf(
            "BrandTileView(context)",
            "MenuStyle.HEADER_TILE_DP",
            "MenuStyle.ROW_ICON_TILE_DP",
            "EdgeHealth.cooldownLabel()",
            "OverlayQuickOpacity.next("
        )) {
            assertTrue("CaptureService.kt 에 '$token' 배선이 필요합니다", source.contains(token))
        }
    }

    @Test
    fun overlayAppearanceDeclaresQuickOpacityPolicy() {
        val appearance = mainFile("java/com/dsa/test02/OverlayAppearance.kt") ?: return
        assertTrue(appearance.contains("object OverlayQuickOpacity"))
        val settings = mainFile("java/com/dsa/test02/SettingsUi.kt") ?: return
        assertTrue(settings.contains("object SettingsQuickJump"))
        assertTrue(settings.contains("fun cacheLine("))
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
