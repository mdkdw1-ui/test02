package com.dsa.test02

/**
 * v1.30: 원문 위치 번역 상자를 어떤 방식으로 띄울지 고르는 규칙.
 *
 * - [ACCESSIBILITY_OVERLAY]: 접근성 서비스(`TranslationAccessibilityService`)가 연결되어 있고
 *   '카드 복사'가 꺼져 있으면 **전체 화면 한 창**을 `TYPE_ACCESSIBILITY_OVERLAY` +
 *   `FLAG_NOT_TOUCHABLE` + `alpha = 1.0f` 로 띄웁니다. 접근성 오버레이는 신뢰 창이라
 *   Android 12+ 의 `maximumObscuringOpacityForTouch`(0.8) 제한을 받지 않으므로
 *   **100% 불투명 + 화면 전체 어디서나 터치·스크롤 통과**가 동시에 됩니다.
 * - [PER_BLOCK_WINDOW]: 접근성 서비스가 꺼져 있거나 '카드 복사'를 켠 상태면 v1.29의
 *   블록별 작은 창으로 폴백합니다(접근성 권한 없이도 바로 사용 가능).
 *
 * Android 클래스에 기대지 않는 순수 코틀린이라 JVM 단위 테스트([V130LogicTest])로 검증합니다.
 */
enum class OverlayRenderMode {
    /** 접근성 전체 화면 창: 100% 불투명 + 터치·스크롤 완전 통과. */
    ACCESSIBILITY_OVERLAY,

    /** v1.29 블록별 작은 창: 상자 밖 터치 통과, 상자 안 탭으로 복사 가능. */
    PER_BLOCK_WINDOW
}

object OverlayRenderPolicy {
    /** 접근성 서비스 연결 여부와 '카드 복사' 설정으로 렌더 방식을 고릅니다. */
    fun choose(accessibilityRunning: Boolean, cardCopyEnabled: Boolean): OverlayRenderMode =
        if (accessibilityRunning && !cardCopyEnabled) {
            OverlayRenderMode.ACCESSIBILITY_OVERLAY
        } else {
            OverlayRenderMode.PER_BLOCK_WINDOW
        }

    /** 메인 화면의 "스크롤 통과 오버레이 (접근성)" 상태 문구. */
    fun accessibilityStatusLabel(enabled: Boolean): String =
        if (enabled) {
            "켜짐 · 100% 불투명 + 상자 위에서도 스크롤·터치 통과"
        } else {
            "꺼짐 · 기존 블록별 창으로 동작 (상자 안 스크롤 막힘)"
        }

    /** 메인 화면 접근성 카드의 제목. */
    const val ACCESSIBILITY_CARD_TITLE = "스크롤 통과 오버레이 (접근성)"

    /** 메인 화면 접근성 카드의 부제. */
    const val ACCESSIBILITY_CARD_SUBTITLE =
        "접근성 서비스를 켜면 번역 상자가 100% 불투명하면서 상자 위에서도 스크롤·터치가 그대로 통과합니다. 끄면 기존 블록별 창으로 자동 동작합니다."

    /** 안드로이드 13 이상에서 접근성 목록이 회색으로 막혀 있을 때의 2줄 안내. */
    const val ACCESSIBILITY_GUIDE =
        "안드로이드 13 이상에서는 [앱 정보] → 우측 상단 ⋮ → '제한된 설정 허용'을 먼저 누른 뒤\n[접근성 설정]에서 'My 화면번역'을 켜 주세요."

    /** 접근성 서비스 설정 파일의 설명 문구. */
    const val ACCESSIBILITY_SERVICE_DESCRIPTION =
        "화면 번역 오버레이를 100% 불투명하고 스크롤 방해 없이 표시하기 위해 사용합니다."
}
