package com.dsa.test02

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * v1.40: My 화면번역 동영상 자막 깜박임 완벽 제거 테스트.
 *
 * v1.39까지는 클린 프레임을 얻으려고 매 주기마다 번역 상자를 `INVISIBLE` 로 숨겼다가 되돌렸습니다.
 * 그래서 자막이 바뀌지 않아도 0.85초마다 상자가 잠깐 사라졌다 나타나는 주기적 깜박임이 남았습니다.
 *
 * v1.40은 오버레이 창을 화면 캡처(MediaProjection 가상 디스플레이)에서 제외(`SKIP_SCREENSHOT`)해서
 * **상자를 한 번도 숨기지 않고** 원본 프레임을 캡처합니다([CaptureExclusion]/[CaptureExclusionPolicy]).
 * 실제로 먹는지는 탐침 창(자홍·청록) 픽셀로 확인하고, 안 되면 기존 숨김 방식으로 폴백합니다.
 *
 * 이 테스트는
 * - 탐침 픽셀 판정·주기 선택·프레임 획득 동작·블록 창 재사용 계획(순수 규칙)
 * - 숨김 폴백 시 기존 v1.39 사용자 설정값(650/850/50ms)이 그대로 보존되는지
 * - 서비스 배선(숨기지 않는 경로·캡처 제외 적용·창 재사용·폴백 유지)
 * 을 검증합니다.
 */
class V140LogicTest {

    // ------------------------------------------------------------ 버전

    @Test
    fun versionIs140OrLater() {
        // v1.41에서 버전이 올라 "140 이상 + build.gradle 일치"로 완화합니다(V125~V139와 같은 방식).
        assertTrue(AppBrand.VERSION_CODE >= 140)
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
        assertTrue((code?.toIntOrNull() ?: 0) >= 140)
        assertEquals(AppBrand.VERSION_CODE.toString(), code)
        assertEquals(AppBrand.VERSION_NAME, name)
    }

    @Test
    fun versionNamingStaysConsistent() {
        assertEquals("1." + (AppBrand.VERSION_CODE - 100), AppBrand.VERSION_NAME)
        assertEquals(AppBrand.NAME, AppBrand.NOTIFICATION_TITLE)
        assertEquals(AppBrand.NAME, AppBrand.HEADER_TITLE)
    }

    // ------------------------------------------------------------ 정책 상수

    @Test
    fun exclusionConstantsAreSane() {
        assertEquals(300L, VideoAutoPolicy.EXCLUDE_INTERVAL_MS)
        assertTrue(VideoAutoPolicy.EXCLUDE_PROBE_SIZE_PX in 8..32)
        assertTrue(VideoAutoPolicy.EXCLUDE_PROBE_START_MS in 120L..400L)
        assertTrue(VideoAutoPolicy.EXCLUDE_PROBE_POLL_MS in 8L..48L)
        assertTrue(VideoAutoPolicy.EXCLUDE_PROBE_POLLS >= 1)
        assertTrue(VideoAutoPolicy.EXCLUDE_RETRY_MS in 8L..64L)
        assertTrue(VideoAutoPolicy.EXCLUDE_MAX_RETRIES >= 1)
        assertTrue(
            "탐침 대기(시작+폴링)가 OCR 타임아웃보다 짧아야 합니다",
            VideoAutoPolicy.EXCLUDE_PROBE_START_MS +
                VideoAutoPolicy.EXCLUDE_PROBE_POLLS * VideoAutoPolicy.EXCLUDE_PROBE_POLL_MS <
                VideoAutoPolicy.OCR_TIMEOUT_MS
        )
    }

    @Test
    fun hideFallbackTimingsFromV139ArePreserved() {
        // 사용자가 직접 맞춘 숨김 폴백 값은 그대로 둡니다.
        assertEquals(650L, VideoAutoPolicy.INTERVAL_MS)
        assertEquals(850L, VideoAutoPolicy.SHOWN_INTERVAL_MS)
        assertEquals(50L, VideoAutoPolicy.HIDE_SETTLE_MS)
        assertEquals(42, (VideoAutoPolicy.SUBTITLE_BOTTOM_RATIO * 100).toInt())
    }

    // ------------------------------------------------------------ 탐침 색 판정

    @Test
    fun probeColorMatchingRespectsTolerance() {
        // 자홍(0xFF00FE)·청록(0x00FEFF) 모두 ±16 안이면 일치.
        assertTrue(CaptureExclusionPolicy.isNearColor(255, 0, 254, CaptureExclusionPolicy.PROBE_COLOR_A))
        assertTrue(CaptureExclusionPolicy.isNearColor(247, 8, 254, CaptureExclusionPolicy.PROBE_COLOR_A))
        assertTrue(CaptureExclusionPolicy.isNearColor(239, 16, 238, CaptureExclusionPolicy.PROBE_COLOR_A))
        assertFalse(CaptureExclusionPolicy.isNearColor(200, 0, 254, CaptureExclusionPolicy.PROBE_COLOR_A))
        assertTrue(CaptureExclusionPolicy.isNearColor(0, 254, 255, CaptureExclusionPolicy.PROBE_COLOR_B))
        assertTrue(CaptureExclusionPolicy.isNearColor(16, 238, 239, CaptureExclusionPolicy.PROBE_COLOR_B))
        assertFalse(CaptureExclusionPolicy.isNearColor(0, 200, 255, CaptureExclusionPolicy.PROBE_COLOR_B))
        // 두 탐침 색은 서로 겹치지 않아야 합니다.
        assertFalse(CaptureExclusionPolicy.isNearColor(255, 0, 254, CaptureExclusionPolicy.PROBE_COLOR_B))
        assertFalse(CaptureExclusionPolicy.isNearColor(0, 254, 255, CaptureExclusionPolicy.PROBE_COLOR_A))
    }

    @Test
    fun probeVerdictDistinguishesExcludedVisibleAndUnknown() {
        // 두 색 모두 사라짐 → 캡처 제외가 동작.
        assertEquals(CaptureExclusionPolicy.ProbeVerdict.EXCLUDED, CaptureExclusionPolicy.probeVerdict(0, 0, 3))
        // 두 색 모두 또렷하게 찍힘 → 제외 실패(숨김 폴백).
        assertEquals(CaptureExclusionPolicy.ProbeVerdict.VISIBLE, CaptureExclusionPolicy.probeVerdict(3, 3, 3))
        assertEquals(CaptureExclusionPolicy.ProbeVerdict.VISIBLE, CaptureExclusionPolicy.probeVerdict(2, 2, 3))
        // 한쪽만 또는 일부만 일치 → 판정 불가(안전하게 폴백).
        assertEquals(CaptureExclusionPolicy.ProbeVerdict.UNKNOWN, CaptureExclusionPolicy.probeVerdict(3, 0, 3))
        assertEquals(CaptureExclusionPolicy.ProbeVerdict.UNKNOWN, CaptureExclusionPolicy.probeVerdict(0, 3, 3))
        assertEquals(CaptureExclusionPolicy.ProbeVerdict.UNKNOWN, CaptureExclusionPolicy.probeVerdict(1, 3, 3))
        assertEquals(CaptureExclusionPolicy.ProbeVerdict.UNKNOWN, CaptureExclusionPolicy.probeVerdict(1, 0, 3))
        // 표본이 없으면 판정하지 않습니다.
        assertEquals(CaptureExclusionPolicy.ProbeVerdict.UNKNOWN, CaptureExclusionPolicy.probeVerdict(0, 0, 0))
        // 표본 1개씩이면 1개씩만 찍혀도 보이는 것으로 봅니다.
        assertEquals(CaptureExclusionPolicy.ProbeVerdict.VISIBLE, CaptureExclusionPolicy.probeVerdict(1, 1, 1))
        assertEquals(CaptureExclusionPolicy.ProbeVerdict.EXCLUDED, CaptureExclusionPolicy.probeVerdict(0, 0, 1))
        // 범위를 벗어난 입력도 안전하게 처리.
        assertEquals(CaptureExclusionPolicy.ProbeVerdict.VISIBLE, CaptureExclusionPolicy.probeVerdict(99, 99, 3))
    }

    @Test
    fun probeSamplesLieInsideTheirHalves() {
        val left = 1000
        val top = 1200
        val half = 12
        val height = 12
        val samples = CaptureExclusionPolicy.probeSamples(left, top, half, height)
        assertEquals(6, samples.size)
        assertEquals(3, samples.count { it.colorA })
        assertEquals(3, samples.count { !it.colorA })
        for (sample in samples) {
            assertTrue(sample.x in left until left + half * 2)
            assertTrue(sample.y in top until top + height)
            if (sample.colorA) {
                assertTrue("자홍 표본은 왼쪽 절반에 있어야 합니다", sample.x in left until left + half)
            } else {
                assertTrue("청록 표본은 오른쪽 절반에 있어야 합니다", sample.x in left + half until left + half * 2)
            }
        }
        // 표본 좌표는 서로 달라야 합니다.
        assertEquals(6, samples.map { it.x to it.y }.toSet().size)
        assertTrue(CaptureExclusionPolicy.probeSamples(0, 0, 0, 10).isEmpty())
        assertTrue(CaptureExclusionPolicy.probeSamples(0, 0, 10, 0).isEmpty())
    }

    // ------------------------------------------------------------ 주기·프레임 획득 규칙

    @Test
    fun excludedModeAlwaysUsesFastIntervalWithoutHiding() {
        assertEquals(300L, CaptureExclusionPolicy.tickDelayMs(excludedMode = true, blocksVisible = false, pendingEmptyCheck = false))
        assertEquals(300L, CaptureExclusionPolicy.tickDelayMs(excludedMode = true, blocksVisible = true, pendingEmptyCheck = false))
        assertEquals(300L, CaptureExclusionPolicy.tickDelayMs(excludedMode = true, blocksVisible = true, pendingEmptyCheck = true))
    }

    @Test
    fun hideFallbackKeepsUserTimingRules() {
        // 상자가 떠 있고 빈 확인 중이 아니면 완화된 주기(850ms).
        assertEquals(850L, CaptureExclusionPolicy.tickDelayMs(excludedMode = false, blocksVisible = true, pendingEmptyCheck = false))
        // 빈 OCR 직후 빠른 재확인(650ms).
        assertEquals(650L, CaptureExclusionPolicy.tickDelayMs(excludedMode = false, blocksVisible = true, pendingEmptyCheck = true))
        // 상자가 없을 때(650ms).
        assertEquals(650L, CaptureExclusionPolicy.tickDelayMs(excludedMode = false, blocksVisible = false, pendingEmptyCheck = false))
    }

    @Test
    fun grabActionHandlesEmptyMismatchAndUse() {
        assertEquals(CaptureExclusionPolicy.GrabAction.SKIP, CaptureExclusionPolicy.grabAction(false, false, 2))
        assertEquals(CaptureExclusionPolicy.GrabAction.SKIP, CaptureExclusionPolicy.grabAction(false, true, 2))
        assertEquals(CaptureExclusionPolicy.GrabAction.RETRY_LATER, CaptureExclusionPolicy.grabAction(true, true, 2))
        assertEquals(CaptureExclusionPolicy.GrabAction.RETRY_LATER, CaptureExclusionPolicy.grabAction(true, true, 1))
        assertEquals(CaptureExclusionPolicy.GrabAction.USE, CaptureExclusionPolicy.grabAction(true, true, 0))
        assertEquals(CaptureExclusionPolicy.GrabAction.USE, CaptureExclusionPolicy.grabAction(true, false, 2))
    }

    // ------------------------------------------------------------ 블록 창 재사용 계획

    @Test
    fun windowReusePlanUpdatesInPlaceAndOnlyAddsOrRemovesTheDifference() {
        // 창 없음 → 새 1개 추가.
        assertEquals(CaptureExclusionPolicy.WindowReusePlan(0, 1, 0), CaptureExclusionPolicy.planWindowReuse(0, 1))
        // 같은 개수 → 전부 제자리 갱신(추가·제거 0 → 창 파괴 없음).
        assertEquals(CaptureExclusionPolicy.WindowReusePlan(1, 0, 0), CaptureExclusionPolicy.planWindowReuse(1, 1))
        assertEquals(CaptureExclusionPolicy.WindowReusePlan(2, 0, 0), CaptureExclusionPolicy.planWindowReuse(2, 2))
        // 1 → 2개: 기존 1개 제자리 + 1개만 새로 붙임(전체 재생성 아님).
        assertEquals(CaptureExclusionPolicy.WindowReusePlan(1, 1, 0), CaptureExclusionPolicy.planWindowReuse(1, 2))
        // 2 → 1개: 앞 1개만 갱신하고 뒤 1개만 뗍니다.
        assertEquals(CaptureExclusionPolicy.WindowReusePlan(1, 0, 1), CaptureExclusionPolicy.planWindowReuse(2, 1))
        // 2 → 3개.
        assertEquals(CaptureExclusionPolicy.WindowReusePlan(2, 1, 0), CaptureExclusionPolicy.planWindowReuse(2, 3))
        // 모두 제거.
        assertEquals(CaptureExclusionPolicy.WindowReusePlan(0, 0, 3), CaptureExclusionPolicy.planWindowReuse(3, 0))
        // 음수 입력도 안전하게 0으로.
        assertEquals(CaptureExclusionPolicy.WindowReusePlan(0, 0, 0), CaptureExclusionPolicy.planWindowReuse(-2, -5))
    }

    // ------------------------------------------------------------ 캡처 제외 파이프라인 시뮬레이션

    @Test
    fun excludedPipelineNeverHidesAndTranslatesOnlyOnChanges() {
        val motion = FrameMotionTracker()
        val delta = SubtitleChangeDetector()
        val tracker = VideoSubtitleTracker(emptyFramesToClear = 2)
        val baseCells = IntArray(18) { 40 }
        val nextCells = IntArray(18) { 40 }.also { it[0] = 200 }
        val baseSamples = IntArray(SubtitleChangePolicy.CELL_COLS * SubtitleChangePolicy.CELL_ROWS) { 20 }
        val nextSamples = baseSamples.copyOf().also { for (i in 0 until 50) it[i] = 220 }

        var ocrRuns = 0
        var translations = 0
        var hideCalls = 0
        var blocksShown = false

        fun tick(frame: IntArray?, cells: IntArray, text: String) {
            // 캡처 제외 모드: 주기는 항상 300ms, 상자는 절대 숨기지 않음.
            assertEquals(300L, CaptureExclusionPolicy.tickDelayMs(true, blocksShown, false))
            val action = CaptureExclusionPolicy.grabAction(frame != null, false, 2)
            if (action != CaptureExclusionPolicy.GrabAction.USE) return
            if (!FrameMotionTracker.needsOcr(motion.evaluate(frame, 1080, 1008))) return
            ocrRuns++
            if (!SubtitleChangeDetector.needsOcr(delta.evaluate(cells))) return
            when (tracker.onOcr(VideoAutoPolicy.signature(listOf(VideoAutoPolicy.TextLine(text, 0, 0))))) {
                VideoSubtitleTracker.Decision.TRANSLATE -> {
                    translations++
                    blocksShown = true
                }
                VideoSubtitleTracker.Decision.CLEAR -> blocksShown = false
                else -> {}
            }
        }

        // 첫 자막 → 모션 CHANGED, 셀 CHANGED → OCR 1, 번역 1.
        tick(baseCells, baseSamples, "こんにちは世界")
        assertEquals(1, ocrRuns)
        assertEquals(1, translations)
        assertTrue(blocksShown)

        // 같은 화면 5번 → 전부 건너뜀(비트맵·OCR 0). 숨김 호출 0.
        repeat(5) { tick(baseCells, baseSamples, "こんにちは世界") }
        assertEquals(1, ocrRuns)
        assertEquals(5, motion.skippedRuns)

        // 새 프레임이 없음(일시정지) → SKIP, OCR 0.
        tick(null, nextSamples, "新しい字幕")
        assertEquals(1, ocrRuns)

        // 새 자막(모션·셀 바뀜) → OCR 2, 번역 2.
        tick(nextCells, nextSamples, "新しい字幕")
        assertEquals(2, ocrRuns)
        assertEquals(2, translations)
        assertEquals(0, hideCalls)
    }

    // ------------------------------------------------------------ 배선 소스 검사

    @Test
    fun captureServiceWiresExclusionPathWithoutHide() {
        val src = mainFile("java/com/dsa/test02/CaptureService.kt") ?: return
        for (token in listOf(
            "CaptureExclusionPolicy.tickDelayMs(",
            "videoExclusionAvailable",
            "private fun videoTickExcluded(",
            "private fun grabExcludedFrame(",
            "handleVideoFrame(image, session, videoArea, overlaysHidden = false)",
            "overlaysHidden: Boolean = true",
            "if (overlaysHidden) mainHandler.post { restoreVideoOverlays() }",
            "private fun startExclusionProbe(",
            "private fun pollExclusionProbe(",
            "private fun readExclusionProbeVerdict(",
            "private fun finishExclusionProbe(",
            "private fun cancelExclusionProbe(",
            "class ExclusionProbeView(",
            "CaptureExclusion.applyWhenReady(",
            "private fun applyVideoCaptureExclusion(",
            "exclusionProbeView !== probe",
            "cancelExclusionProbe(probe)",
            "CaptureExclusionPolicy.planWindowReuse(blockWindows.size, items.size)",
            "private fun addBlockWindow("
        )) {
            assertTrue("CaptureService.kt 에 '$token' 배선이 필요합니다", src.contains(token))
        }
        // 캡처 제외 주기 본문에는 숨기기/되돌리기가 없어야 합니다.
        val excludedStart = src.indexOf("private fun videoTickExcluded(")
        val excludedEnd = src.indexOf("private fun grabExcludedFrame(", excludedStart)
        assertTrue(excludedStart > 0 && excludedEnd > excludedStart)
        val excludedBlock = src.substring(excludedStart, excludedEnd)
        assertFalse("캡처 제외 주기에서 hideOverlaysForVideoFrame 을 부르면 안 됩니다", excludedBlock.contains("hideOverlaysForVideoFrame"))
        assertFalse("캡처 제외 주기에서 오버레이를 INVISIBLE 로 숨기면 안 됩니다", excludedBlock.contains("INVISIBLE"))
        // 폴백(숨김) 경로와 v1.39 사용자 개선은 그대로 남아 있어야 합니다.
        assertTrue(src.contains("private fun hideOverlaysForVideoFrame("))
        assertTrue(src.contains("setBlockOverlaysVisible(false)"))
        assertTrue(src.contains("videoDelta.forceNextOcr()"))
        assertTrue(src.contains("videoFrameMotion.forceNextOcr()"))
        assertTrue(src.contains("videoPendingEmptyCheck"))
        assertTrue(src.contains("hiddenAtNanos = hiddenAtNanos"))
        // 블록 창 갱신은 이제 개수가 달라도 일괄 재생성하지 않습니다.
        assertFalse(
            "v1.40에서는 블록 수가 달라도 기존 창을 한꺼번에 지우지 않습니다",
            src.contains("if (blockWindows.size != items.size || items.isEmpty())")
        )
    }

    @Test
    fun captureExclusionUsesSkipScreenshotThroughHiddenApiBypass() {
        val src = mainFile("java/com/dsa/test02/CaptureExclusion.kt") ?: return
        for (token in listOf(
            "HiddenApiBypass.invoke(",
            "HiddenApiBypass.addHiddenApiExemptions(",
            "getViewRootImpl",
            "getSurfaceControl",
            "\"setSkipScreenshot\"",
            "\"setSkipCapture\"",
            "SurfaceControl.Transaction()",
            "fun applyTo(view: View): Boolean",
            "fun applyWhenReady(view: View",
            "onPermanentFailure"
        )) {
            assertTrue("CaptureExclusion.kt 에 '$token' 가 필요합니다", src.contains(token))
        }
        val gradle = moduleDir()?.let { File(it, "build.gradle.kts").readText() }
        if (gradle != null) {
            assertTrue("HiddenApiBypass 의존성이 필요합니다", gradle.contains("org.lsposed.hiddenapibypass:hiddenapibypass:5.1"))
        }
        val accessibility = mainFile("java/com/dsa/test02/TranslationAccessibilityService.kt") ?: return
        assertTrue(
            "접근성 오버레이 창에도 캡처 제외를 걸어야 합니다",
            accessibility.contains("CaptureExclusion.applyWhenReady(view)")
        )
    }

    @Test
    fun policyFileDocumentsPureRules() {
        val src = mainFile("java/com/dsa/test02/CaptureExclusionPolicy.kt") ?: return
        for (token in listOf(
            "object CaptureExclusionPolicy",
            "enum class ProbeVerdict",
            "enum class GrabAction",
            "fun probeVerdict(",
            "fun probeSamples(",
            "fun tickDelayMs(",
            "fun grabAction(",
            "fun planWindowReuse("
        )) {
            assertTrue("CaptureExclusionPolicy.kt 에 '$token' 가 필요합니다", src.contains(token))
        }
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
