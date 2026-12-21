package com.dsa.test02

import kotlin.math.max

/**
 * v1.41: 번역 오버레이 글자의 최소 가독성 하한선 정책(순수 Kotlin).
 *
 * 기능이 늘어나며 원문 함께 보기(보조 글씨)·글자 크기 80% 배율·작은 자막 상자에서
 * 글자 크기가 읽을 수 없을 만큼 작아지는 회귀가 있었습니다.
 * - 메인 번역 글자는 기존 11.5dp 기준(80% 배율이면 9.2dp)을 유지하되,
 *   어떤 설정에서도 절대 하한 [MIN_FONT_DP](8.5dp) 아래로 내려가지 않습니다.
 * - 원문 함께 보기의 보조 글씨는 예전에 `8f`(px, dp 아님!)까지 내려가 화면에서 3dp 남짓으로
 *   보일 수 있었습니다. 이제 보조 글씨도 [MIN_FONT_DP] 이상으로 보장합니다.
 *
 * Android 클래스에 기대지 않아 JVM 단위 테스트([V141LogicTest])로 검증합니다.
 */
object ReadableFontPolicy {
    /** v1.41: 화면에 그리는 번역 글자(본문·보조 모두)의 절대 최소 크기(dp). */
    const val MIN_FONT_DP = 8.5f

    /** 원문 함께 보기에서 보조 글씨가 본문 글자에 대해 갖는 기본 비율. */
    const val SECONDARY_SCALE = 0.72f

    /** 보조 글씨가 본문 대비 가질 수 있는 최소 비율(기존 minFontPx * 0.8 보존). */
    const val SECONDARY_MIN_SCALE = 0.80f

    /** 기기 밀도(density)를 곱해 절대 최소 글자 크기(px)를 돌려줍니다. */
    fun absoluteMinFontPx(density: Float): Float =
        MIN_FONT_DP * density.coerceAtLeast(0.1f)

    /**
     * 사용자 글자 크기 배율([fontScale])을 적용해도 절대 최소 글자 크기 밑으로 내려가지 않는
     * 최소 글자 크기(px)입니다.
     */
    fun scaledMinFontPx(baseMinFontPx: Float, density: Float, fontScale: Float): Float {
        val scaled = baseMinFontPx.coerceAtLeast(1f) * fontScale.coerceAtLeast(0.1f)
        return max(scaled, absoluteMinFontPx(density))
    }

    /**
     * 원문 함께 보기 보조 글씨 크기(px): 본문의 [SECONDARY_SCALE] 배이되
     * [minFontPx]와 절대 하한 [absoluteMinFontPx] 밑으로 내려가지 않습니다.
     */
    fun secondaryFontPx(primaryFontPx: Float, minFontPx: Float, density: Float): Float {
        val scaled = primaryFontPx.coerceAtLeast(1f) * SECONDARY_SCALE
        return max(max(scaled, minFontPx.coerceAtLeast(1f) * SECONDARY_MIN_SCALE), absoluteMinFontPx(density))
    }

    /** 임의의 글자 크기(px)가 가독 하한 이상인지. */
    fun isReadable(fontPx: Float, density: Float): Boolean =
        fontPx >= absoluteMinFontPx(density) - 0.001f
}
