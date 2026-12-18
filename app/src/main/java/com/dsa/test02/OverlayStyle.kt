package com.dsa.test02

import kotlin.math.pow

/**
 * v1.24: 원문 글자 위에 얹는 번역 카드([CaptureService]의 블록 창 BlockCardView)의 모양값.
 *
 * v1.23까지는 배경 알파가 0xE0(88%)이라 밝은 화면·사진 위에서 뒤의 원문이 비쳐
 * 글자가 흐려 보였습니다. v1.24는 배경을 0xF4(96%)까지 올려 원문을 깔끔하게 덮고,
 * 얇은 스카이블루 테두리와 부드러운 그림자로 카드 경계를 또렷하게 만듭니다.
 *
 * Android 클래스에 기대지 않는 순수 코틀린이라 JVM 단위 테스트([V124LogicTest])로
 * 불투명도·명암비 같은 가독성 조건을 검증합니다.
 */
object BlockOverlayStyle {
    /** 카드 배경: 다크 네이비(#11 18 27), 알파 0xF7(97%) — v1.26에서 한 단계 더 덮습니다. */
    val BACKGROUND: Int = 0xF7111827.toInt()

    /**
     * v1.33: 다크 카드 세로 그라데이션(위: 살짝 푸른 네이비 → 아래: 더 깊은 네이비).
     * 두 색 모두 알파 0xF7 로 원문을 완전히 가리고, 글자색 [TEXT] 와 7:1 이상 대비를 유지합니다.
     */
    val GRADIENT_TOP: Int = 0xF7182236.toInt()
    val GRADIENT_BOTTOM: Int = 0xF70D1420.toInt()

    /** 얇은 스카이블루 테두리(알파 0x80 = 50%). */
    val BORDER: Int = 0x8060A5FA.toInt()

    /** 고대비 글자색(#F8FAFC). */
    val TEXT: Int = 0xFFF8FAFC.toInt()

    /** 카드 아래로 떨어지는 부드러운 그림자 색(검정, 알파 0x4D). */
    val SHADOW: Int = 0x4D000000

    /** 카드 모서리 둥글기(dp). 10~12dp 범위를 유지합니다. */
    const val CORNER_DP = 12

    /** 테두리 두께(dp). */
    const val BORDER_DP = 1

    /** 그림자를 몇 겹으로 그릴지(하드웨어 캔버스에서 블러 대신 겹쳐 그립니다). */
    const val SHADOW_LAYERS = 3

    /** 그림자 세로 오프셋(dp). */
    const val SHADOW_OFFSET_DP = 1.8f

    /** 그림자 한 겹이 바깥으로 퍼지는 폭(dp). */
    const val SHADOW_SPREAD_DP = 1.4f

    /** 글자 좌우 최소 여백(dp). */
    const val MIN_PAD_X_DP = 7f

    /** 글자 위아래 최소 여백(dp). */
    const val MIN_PAD_Y_DP = 3.5f

    /** 줄 사이에 더하는 여백(dp). */
    const val LINE_SPACING_EXTRA_DP = 1.5f

    /** 줄 간격 배수(원문 상자 높이 계산과 같은 값을 씁니다). v1.26에서 숨 쉬는 정도를 조금 늘렸습니다. */
    const val LINE_SPACING_MULT = 1.2f

    /** 가장 작은 읽기 좋은 글자 크기(dp). v1.28: 10.5 → 11.5. */
    const val MIN_FONT_DP = 11.5f

    /** 번역 카드의 최소 폭(dp). 짧은 낱말도 답답해 보이지 않게 합니다. */
    const val MIN_BOX_WIDTH_DP = 60f

    fun alphaOf(color: Int): Int = (color ushr 24) and 0xFF

    fun redOf(color: Int): Int = (color ushr 16) and 0xFF

    fun greenOf(color: Int): Int = (color ushr 8) and 0xFF

    fun blueOf(color: Int): Int = color and 0xFF

    /** WCAG 상대 휘도(0~1). */
    fun relativeLuminance(color: Int): Double {
        fun channel(value: Int): Double {
            val s = value / 255.0
            return if (s <= 0.03928) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * channel(redOf(color)) +
            0.7152 * channel(greenOf(color)) +
            0.0722 * channel(blueOf(color))
    }

    /** 두 색의 명암비(1~21). 일반 글자 권장치 4.5보다 훨씬 높은 값을 목표로 합니다. */
    fun contrastRatio(a: Int, b: Int): Double {
        val la = relativeLuminance(a)
        val lb = relativeLuminance(b)
        val high = maxOf(la, lb)
        val low = minOf(la, lb)
        return (high + 0.05) / (low + 0.05)
    }

    /** 배경 위에 얹었을 때 뒤의 원문이 비쳐 보이지 않을 만큼 불투명한가. */
    fun coversBackdrop(color: Int = BACKGROUND): Boolean = alphaOf(color) >= 0xF0

    /** 반투명 색을 검정 위에 합성했을 때의 실제 색(명암비 계산용). */
    fun compositeOverBlack(color: Int): Int = color or 0xFF000000.toInt()
}
