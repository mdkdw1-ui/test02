package com.dsa.test02

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * v1.32: 화면 전환 시 이전 번역 잔상·캐시 문제 수정 테스트.
 *
 * - 이전 화면(그룹 채팅)에서 1:1 채팅으로 옮긴 뒤 번역했는데 새 화면은 번역되지 않고
 *   이전 화면의 번역 상자들이 그대로 다시 떴습니다.
 * - 원인 1: 캡처 전 `hideChromeForCapture()` 가 `removeView()` 로 창을 떼어 다음 트래버설까지
 *   오버레이 창이 합성에 남았고, `hiddenAtNanos` 도 가리기 **전에** 기록되어 그 사이 만들어진
 *   프레임(오버레이 포함)이 "가린 뒤 프레임"으로 통과했습니다.
 * - 원인 2: 수동 번역 요청도 `force=false` 라 dHash 지문(63비트, 임계 6비트)이 비슷한 다른
 *   채팅 화면을 "같은 화면"으로 오판하면 이전 캐시(`showCachedResult`)를 그대로 그렸습니다.
 * - 원인 3: `clearBlocks()` 가 debounce 중인 `blockRenderRunnable` 을 취소하지 않고,
 *   캡처 시작 시 이전 `cachedBlocks`/`lastFingerprint` 도 살려 두었습니다.
 */
class V132LogicTest {

    // ------------------------------------------------------------ 버전

    @Test
    fun versionIs132OrLater() {
        // v1.33에서 버전이 올라 "132 이상 + build.gradle 일치"로 완화합니다(V125~V131과 같은 방식).
        assertTrue(AppBrand.VERSION_CODE >= 132)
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
        assertTrue("132 이상", (code?.toIntOrNull() ?: 0) >= 132)
        assertEquals(AppBrand.VERSION_CODE.toString(), code)
        assertEquals(AppBrand.VERSION_NAME, name)
    }

    // ------------------------------------------------------------ 캐시 오판 방지

    @Test
    fun manualRequestNeverReusesCachedResultEvenWhenFingerprintMatches() {
        assertFalse(
            "사용자가 직접 누른 번역(force=true)은 지문이 같아도 캐시를 쓰면 안 됩니다",
            FrameCapturePolicy.canReuseCachedResult(
                force = true,
                hasFingerprint = true,
                sameBlockMode = true,
                sameRegion = true,
                sameScreen = true
            )
        )
    }

    @Test
    fun cachedResultRequiresAllConditionsWhenNotForced() {
        assertTrue(
            FrameCapturePolicy.canReuseCachedResult(
                force = false,
                hasFingerprint = true,
                sameBlockMode = true,
                sameRegion = true,
                sameScreen = true
            )
        )
        assertFalse(FrameCapturePolicy.canReuseCachedResult(false, false, true, true, true))
        assertFalse(FrameCapturePolicy.canReuseCachedResult(false, true, false, true, true))
        assertFalse(FrameCapturePolicy.canReuseCachedResult(false, true, true, false, true))
        assertFalse(FrameCapturePolicy.canReuseCachedResult(false, true, true, true, false))
    }

    @Test
    fun fingerprintThresholdIsStrictEnoughForSimilarChatScreens() {
        // 예전 임계 6비트는 3비트만 다른 화면도 같은 화면으로 봤습니다.
        assertTrue("v1.32 임계는 2비트 이하", FrameFingerprint.DEFAULT_THRESHOLD <= 2)
        assertFalse(
            "3비트 차이는 다른 화면으로 봐야 합니다",
            FrameFingerprint.isSameScreen(0L, 0b111L)
        )
        assertTrue(
            "1비트 차이는 같은 화면으로 봐도 됩니다",
            FrameFingerprint.isSameScreen(0L, 0b1L)
        )
    }

    // ------------------------------------------------------------ 캡처 대기·stale 프레임

    @Test
    fun settleDelayIsLongEnoughForOverlayRemoval() {
        assertTrue(
            "v1.32 settle 대기는 120~150ms 범위: ${FrameCapturePolicy.DEFAULT_SETTLE_MS}",
            FrameCapturePolicy.DEFAULT_SETTLE_MS in 120L..150L
        )
    }

    @Test
    fun frameComposedBeforeHideCompletedIsRejected() {
        val hiddenAt = 20_000_000_000L
        val policy = FrameCapturePolicy()
        policy.onWaitStarted()
        // 가리기가 끝난 뒤에 기록한 hiddenAt 보다 10ms 전 프레임 = 오버레이가 찍혀 있을 수 있음
        assertEquals(
            FrameCapturePolicy.Action.REFRESH_AND_RETRY,
            policy.onFrame(hiddenAt - 10_000_000L, hiddenAt)
        )
    }

    @Test
    fun frameComposedAfterHideCompletedIsUsed() {
        val hiddenAt = 20_000_000_000L
        val policy = FrameCapturePolicy()
        policy.onWaitStarted()
        assertEquals(
            FrameCapturePolicy.Action.USE_FRAME,
            policy.onFrame(hiddenAt + 5_000_000L, hiddenAt)
        )
    }

    // ------------------------------------------------------------ 오버레이 즉시 제거

    @Test
    fun accessibilityServiceHidesOverlayWithInvisibleAndRemoveViewImmediate() {
        val source = mainFile("java/com/dsa/test02/TranslationAccessibilityService.kt") ?: return
        val body = functionBody(source, "fun hideOverlay()")
        assertNotNull("hideOverlay()를 찾지 못했습니다", body)
        assertTrue("먼저 INVISIBLE 로 그리기를 멈춥니다", body!!.contains("View.INVISIBLE"))
        assertTrue("즉시 창을 뗍니다", body.contains("removeViewImmediate("))
        assertTrue("실패 시 removeView 폴백", body.contains("removeView("))
    }

    @Test
    fun captureServiceRemovesCaptureChromeImmediately() {
        val source = captureServiceSource() ?: return
        val immediate = functionBody(source, "private fun removeOverlayImmediate(")
        assertNotNull("removeOverlayImmediate()를 찾지 못했습니다", immediate)
        assertTrue("INVISIBLE 처리", immediate!!.contains("View.INVISIBLE"))
        assertTrue("removeViewImmediate 사용", immediate.contains("removeViewImmediate("))

        val clearWindows = functionBody(source, "private fun clearBlockWindows()")
        assertNotNull(clearWindows)
        assertTrue(
            "블록별 창도 즉시 제거",
            clearWindows!!.contains("removeOverlayImmediate(")
        )
    }

    // ------------------------------------------------------------ hideChromeForCapture

    @Test
    fun hideChromeClearsBlocksAndResetsCacheBeforeCapture() {
        val source = captureServiceSource() ?: return
        val hide = functionBody(source, "private fun hideChromeForCapture()")
        assertNotNull(hide)
        assertTrue("플로팅 버튼 숨김", hide!!.contains("floatButton?.visibility = View.INVISIBLE"))
        assertTrue("결과 창 즉시 제거", hide.contains("removeOverlayImmediate(resultView)"))
        assertTrue("이전 블록 정리", hide.contains("clearBlocks()"))
        assertTrue("이전 캐시 초기화", hide.contains("resetCaptureCache()"))
        assertTrue("강제 리프레시 창 정리", hide.contains("releaseScreenRefresh()"))

        val reset = functionBody(source, "private fun resetCaptureCache()")
        assertNotNull("resetCaptureCache()를 찾지 못했습니다", reset)
        listOf(
            "lastFingerprint = 0L",
            "hasFingerprint = false",
            "cachedRegion = null",
            "cachedBlockMode = false",
            "cachedBlocks = null",
            "cachedText = null"
        ).forEach { assertTrue("resetCaptureCache: $it", reset!!.contains(it)) }
    }

    @Test
    fun clearBlocksCancelsPendingBlockRenderAndClearsState() {
        val source = captureServiceSource() ?: return
        val clear = functionBody(source, "private fun clearBlocks()")
        assertNotNull(clear)
        assertTrue("대기 중 렌더 콜백 취소", clear!!.contains("removeCallbacks(blockRenderRunnable)"))
        assertTrue("queued 플래그 초기화", clear.contains("blockRenderQueued = false"))
        assertTrue("pendingBlockRender 초기화", clear.contains("pendingBlockRender = null"))
        assertTrue("blockWindows 정리", clear.contains("clearBlockWindows()"))
        assertTrue("접근성 오버레이 정리", clear.contains("hideAccessibilityOverlay()"))
        assertTrue("lastBlocks 초기화", clear.contains("lastBlocks = emptyList()"))

        val schedule = functionBody(source, "private fun scheduleBlocks(")
        assertNotNull(schedule)
        assertTrue("scheduleBlocks 는 취소 가능한 blockRenderRunnable 사용",
            schedule!!.contains("postDelayed(blockRenderRunnable"))
    }

    @Test
    fun captureRecordsHiddenTimeAfterHideAndDrainsThenRefreshes() {
        val source = captureServiceSource() ?: return
        val capture = functionBody(source, "private fun capture(")
        assertNotNull(capture)
        assertTrue("기본 force = true", capture!!.contains("force: Boolean = true"))
        val hideIndex = capture.indexOf("hideChromeForCapture()")
        val hiddenIndex = capture.indexOf("val hiddenAtNanos = System.nanoTime()")
        assertTrue("가리기 호출이 있어야 합니다", hideIndex >= 0)
        assertTrue("hiddenAtNanos 기록이 있어야 합니다", hiddenIndex >= 0)
        assertTrue("hiddenAtNanos 는 hideChromeForCapture() 이후에 기록", hiddenIndex > hideIndex)
        assertTrue("settle 대기 후 캡처", capture.contains("FrameCapturePolicy.DEFAULT_SETTLE_MS"))

        val start = functionBody(source, "fun start()")
        assertNotNull("FrameWaiter.start()를 찾지 못했습니다", start)
        assertTrue("가린 뒤 큐 비우기", start!!.contains("drainReader()"))
        assertTrue("새 프레임 강제 리프레시", start.contains("waitAgain(refresh = true)"))
    }

    @Test
    fun processCaptureUsesCachePolicyAndManualTriggersForceFresh() {
        val source = captureServiceSource() ?: return
        val process = functionBody(source, "private fun processCapture(")
        assertNotNull(process)
        assertTrue("캐시 재사용 판단은 공용 정책 사용", process!!.contains("FrameCapturePolicy.canReuseCachedResult("))

        val trigger = functionBody(source, "private fun triggerFullTranslate()")
        assertNotNull(trigger)
        assertTrue("버블 두 번 탭은 강제 새 번역", trigger!!.contains("capture(null, force = true)"))

        val menuCalls = Regex("capture\\(null, force = true\\)").findAll(source).count()
        assertTrue("메뉴 전체 번역·원문 위치 표시도 force=true (개수=$menuCalls)", menuCalls >= 3)
        assertTrue("부분 번역도 force=true", source.contains("capture(rect, force = true)"))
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

    private fun captureServiceSource(): String? = mainFile("java/com/dsa/test02/CaptureService.kt")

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
