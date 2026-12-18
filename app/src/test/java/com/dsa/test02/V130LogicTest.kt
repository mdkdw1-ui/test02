package com.dsa.test02

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * v1.30: 접근성 오버레이(TYPE_ACCESSIBILITY_OVERLAY)로 100% 불투명 + 스크롤·터치 완전 통과 테스트.
 *
 * - 접근성 서비스가 연결되고 '카드 복사'가 꺼져 있으면 ACCESSIBILITY_OVERLAY 전략,
 *   접근성 꺼짐 또는 카드 복사 켜짐이면 PER_BLOCK_WINDOW 폴백 전략을 고른다
 * - 서비스는 TYPE_ACCESSIBILITY_OVERLAY + FLAG_NOT_FOCUSABLE | FLAG_NOT_TOUCHABLE |
 *   FLAG_LAYOUT_NO_LIMITS + alpha = 1.0f + 컷아웃/인셋 해제로 전체 화면 창을 띄운다
 * - 설정 XML은 화면 내용 읽기 없이 최소 권한만 요청한다
 * - 매니페스트에 BIND_ACCESSIBILITY_SERVICE 서비스로 등록한다
 * - 앱 화면에 접근성 상태(켜짐/꺼짐)와 접근성 설정·앱 정보 바로가기, 안내 2줄이 있다
 * - 버전 130 / 1.30 일치
 */
class V130LogicTest {

    // ------------------------------------------------------------ 버전

    @Test
    fun versionIsAtLeast130() {
        // v1.31에서 버전이 올라 "130 이상 + build.gradle 일치"로 완화합니다(V125~V129와 같은 방식).
        assertTrue(AppBrand.VERSION_CODE >= 130)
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
        assertTrue("130 이상", (code?.toIntOrNull() ?: 0) >= 130)
        assertEquals(AppBrand.VERSION_CODE.toString(), code)
        assertEquals(AppBrand.VERSION_NAME, name)
    }

    // ------------------------------------------------------------ 렌더 방식 선택

    @Test
    fun accessibilityRunningAndCardCopyOffUsesAccessibilityOverlay() {
        assertEquals(
            OverlayRenderMode.ACCESSIBILITY_OVERLAY,
            OverlayRenderPolicy.choose(accessibilityRunning = true, cardCopyEnabled = false)
        )
    }

    @Test
    fun accessibilityOffFallsBackToPerBlockWindows() {
        assertEquals(
            OverlayRenderMode.PER_BLOCK_WINDOW,
            OverlayRenderPolicy.choose(accessibilityRunning = false, cardCopyEnabled = false)
        )
    }

    @Test
    fun cardCopyOnKeepsPerBlockWindowsSoTapWorks() {
        assertEquals(
            OverlayRenderMode.PER_BLOCK_WINDOW,
            OverlayRenderPolicy.choose(accessibilityRunning = true, cardCopyEnabled = true)
        )
        assertEquals(
            OverlayRenderMode.PER_BLOCK_WINDOW,
            OverlayRenderPolicy.choose(accessibilityRunning = false, cardCopyEnabled = true)
        )
    }

    @Test
    fun statusLabelsShowEnabledAndDisabled() {
        assertTrue(OverlayRenderPolicy.accessibilityStatusLabel(true).contains("켜짐"))
        assertTrue(OverlayRenderPolicy.accessibilityStatusLabel(true).contains("스크롤"))
        assertTrue(OverlayRenderPolicy.accessibilityStatusLabel(false).contains("꺼짐"))
        assertEquals("스크롤 통과 오버레이 (접근성)", OverlayRenderPolicy.ACCESSIBILITY_CARD_TITLE)
    }

    @Test
    fun guideExplainsRestrictedSettingOnAndroid13AndAccessibilityToggle() {
        val guide = OverlayRenderPolicy.ACCESSIBILITY_GUIDE
        assertTrue(guide.contains("안드로이드 13 이상"))
        assertTrue(guide.contains("제한된 설정 허용"))
        assertTrue(guide.contains("앱 정보"))
        assertTrue(guide.contains("접근성 설정"))
        assertTrue(guide.contains("My 화면번역"))
        assertEquals("2줄 안내", 2, guide.split("\n").size)
    }

    // ------------------------------------------------------------ 소스·리소스 검증

    @Test
    fun accessibilityServiceUsesTrustedOverlayWithFullOpacityAndTouchPassThrough() {
        val source = mainFile("java/com/dsa/test02/TranslationAccessibilityService.kt") ?: return
        assertTrue("접근성 신뢰 창 타입", source.contains("TYPE_ACCESSIBILITY_OVERLAY"))
        assertTrue("포커스 안 받음", source.contains("FLAG_NOT_FOCUSABLE"))
        assertTrue("터치 완전 통과", source.contains("FLAG_NOT_TOUCHABLE"))
        assertTrue("전체 화면 좌표", source.contains("FLAG_LAYOUT_NO_LIMITS"))
        assertTrue("100% 불투명", source.contains("alpha = 1.0f"))
        assertTrue("컷아웃 영역까지 전체 화면",
            source.contains("LAYOUT_IN_DISPLAY_CUTOUT_MODE_"))
        assertTrue("인셋 해제", source.contains("fitInsetsTypes = 0"))
        assertTrue("서비스 연결 등록", source.contains("onServiceConnected"))
        assertTrue("해제 시 정리(onUnbind)", source.contains("onUnbind"))
        assertTrue("해제 시 정리(onDestroy)", source.contains("onDestroy"))
        assertTrue("연결 여부 조회", source.contains("fun isRunning()"))
        assertTrue("창 붙이기/떼기 메서드", source.contains("fun showOverlay(") && source.contains("fun hideOverlay()"))
    }

    @Test
    fun accessibilityServiceConfigRequestsMinimalCapabilities() {
        val xml = mainFile("res/xml/accessibility_service_config.xml") ?: return
        assertTrue("화면 내용 읽기 없음", xml.contains("android:canRetrieveWindowContent=\"false\""))
        assertTrue("최소 플래그", xml.contains("android:accessibilityFlags=\"flagDefault\""))
        assertTrue(xml.contains("android:accessibilityFeedbackType=\"feedbackGeneric\""))
        assertTrue(xml.contains("android:notificationTimeout=\"100\""))
        assertTrue("설명 리소스 참조", xml.contains("@string/accessibility_service_description"))
        val strings = mainFile("res/values/strings.xml") ?: return
        assertTrue(
            "설명 문구",
            strings.contains("화면 번역 오버레이를 100% 불투명하고 스크롤 방해 없이 표시하기 위해 사용합니다.")
        )
    }

    @Test
    fun manifestDeclaresAccessibilityServiceWithBindPermission() {
        val manifest = mainFile("AndroidManifest.xml") ?: return
        assertTrue(
            "서비스 선언",
            manifest.contains("android:name=\".TranslationAccessibilityService\"")
        )
        assertTrue("접근성 서비스 바인딩 권한",
            manifest.contains("android:permission=\"android.permission.BIND_ACCESSIBILITY_SERVICE\""))
        assertTrue("접근성 서비스 intent-filter",
            manifest.contains("android.accessibilityservice.AccessibilityService"))
        assertTrue("설정 XML 연결",
            manifest.contains("android:resource=\"@xml/accessibility_service_config\""))
    }

    @Test
    fun captureServiceSwitchesBetweenAccessibilityOverlayAndPerBlockFallback() {
        val source = mainFile("java/com/dsa/test02/CaptureService.kt") ?: return
        assertTrue("순수 정책으로 렌더 방식 선택", source.contains("OverlayRenderPolicy.choose("))
        assertTrue("접근성 연결 여부 확인",
            source.contains("TranslationAccessibilityService.isRunning()"))
        assertTrue("접근성 전체 화면 뷰", source.contains("private class BlockOverlayView("))
        assertTrue("움직임 숨김용 상자 목록", source.contains("fun screenRects()"))
        assertTrue("전체 화면 창 붙이기", source.contains("rebuildAccessibilityOverlay("))
        assertTrue("전체 화면 창 떼기", source.contains("hideAccessibilityOverlay()"))
        assertTrue("접근성 연결/해제 반영", source.contains("onAccessibilityStateChanged()"))
        assertTrue("블록별 창 폴백 유지", source.contains("rebuildBlockWindows("))
    }

    @Test
    fun mainActivityShowsAccessibilityStatusAndShortcuts() {
        val source = mainFile("java/com/dsa/test02/MainActivity.kt") ?: return
        assertTrue("접근성 설정 바로가기", source.contains("Settings.ACTION_ACCESSIBILITY_SETTINGS"))
        assertTrue("앱 정보 바로가기",
            source.contains("Settings.ACTION_APPLICATION_DETAILS_SETTINGS"))
        assertTrue("접근성 카드 제목", source.contains("OverlayRenderPolicy.ACCESSIBILITY_CARD_TITLE"))
        assertTrue("안내 문구", source.contains("OverlayRenderPolicy.ACCESSIBILITY_GUIDE"))
        assertTrue("켜짐/꺼짐 상태 표시",
            source.contains("OverlayRenderPolicy.accessibilityStatusLabel(TranslationAccessibilityService.isRunning())"))
    }

    // ------------------------------------------------------------ 도우미

    private fun mainFile(relative: String): String? {
        val dir = moduleDir() ?: return null
        val file = File(dir, "src/main/$relative")
        assumeTrue("$relative 파일을 찾지 못해 건너뜁니다", file.exists())
        return file.readText().also { assertNotNull(it) }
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
