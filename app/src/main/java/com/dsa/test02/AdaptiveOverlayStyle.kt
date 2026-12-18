package com.dsa.test02

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * v1.27: 원문 위치 번역 상자 모양 설정.
 *
 * - [ADAPTIVE] (기본): 원문 블록 주변의 배경색·글자색을 샘플링해, 원문을 그 배경색으로 지우고
 *   그 자리에 번역문을 얹습니다. 카드가 둥둥 떠 보이지 않고 원래 화면의 일부처럼 보입니다.
 * - [DARK_CARD]: v1.26까지의 다크 네이비 카드(스카이블루 테두리·그림자)를 그대로 씁니다.
 */
object OverlayStyleModes {
    const val ADAPTIVE = "adaptive"
    const val DARK_CARD = "dark_card"

    val all: List<String> = listOf(ADAPTIVE, DARK_CARD)

    fun normalize(value: String?): String {
        val v = value?.trim()?.lowercase() ?: return ADAPTIVE
        return if (v in all) v else ADAPTIVE
    }

    fun isAdaptive(value: String?): Boolean = normalize(value) == ADAPTIVE
}

/**
 * 화면 맞춤(Adaptive) 오버레이의 모양 값.
 *
 * 참고: ciddwd/overlay-translator 의 `AdaptiveOverlayStyle` + `ERASE_SOURCE` 방식.
 * Android 클래스에 기대지 않는 순수 코틀린이라 JVM 단위 테스트([V127LogicTest], [V128LogicTest])로 검증합니다.
 *
 * v1.28: 원문 비침·삐져나옴을 없애기 위해 단순·복잡 배경 모두 100% 불투명으로 원문을 지우고,
 * 지우기 여백을 3.75dp로 넓혔습니다. 글자 크기(0.95)·명암비(6.0)도 함께 올렸습니다.
 *
 * v1.29: v1.28 스크린샷에서 박스가 정확히 80% 불투명으로 그려진 것을 확인했습니다. 원인은
 * 앱 코드가 아니라 Android 12+ DisplayPolicy 가 `TYPE_APPLICATION_OVERLAY` +
 * `FLAG_NOT_TOUCHABLE` 창의 `LayoutParams.alpha` 를 [SYSTEM_MAX_OBSCURING_OPACITY](0.8)로
 * 강제로 깎기 때문입니다(터치 통과의 대가, b/218777508). 그래서 [CaptureService] 는 이제
 * 이 플래그를 쓰지 않고 **블록마다 그 블록 크기만 한 작은 창**으로 띄워 100% 불투명으로 그립니다.
 * 지우기 여백도 3.75dp → 6dp 로 넓혀 OCR 상자가 타이트하게 잡은 끝 글자까지 덮습니다.
 */
object AdaptiveOverlaySpec {
    /**
     * v1.29: Android 12+ 가 SAW([android.view.WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY])
     * + NOT_TOUCHABLE 창에 강제로 씌우는 최대 불투명도(기본값 0.8).
     * 이 값보다 높은 alpha 를 그런 창에 주면 시스템이 이 값으로 깎아 버립니다.
     */
    const val SYSTEM_MAX_OBSCURING_OPACITY = 0.8f

    /** 단순 배경: 원문을 완전히 덮어 지우는 불투명 배경. */
    const val SIMPLE_BACKGROUND_ALPHA = 0xFF

    /** 복잡한 배경(사진·그라데이션): v1.28부터 원문이 비치지 않도록 100% 불투명으로 덮습니다. */
    const val BUSY_BACKGROUND_ALPHA = 0xFF

    /** 단순 배경 모서리 둥글기(dp): 0~3dp만 살짝 둥글게. */
    const val SIMPLE_CORNER_DP = 2f

    /** 복잡한 배경 모서리 둥글기(dp). */
    const val BUSY_CORNER_DP = 4f

    /** 단순 배경 여백(dp): 원문 상자에 딱 맞게 최소화. */
    const val SIMPLE_PAD_X_DP = 2f
    const val SIMPLE_PAD_Y_DP = 1f

    /** 복잡한 배경 여백(dp). */
    const val BUSY_PAD_X_DP = 4f
    const val BUSY_PAD_Y_DP = 2f

    /** 복잡한 배경에서 글자 둘레에 그리는 외곽선 두께(dp). */
    const val BUSY_STROKE_WIDTH_DP = 1.5f

    /** 글자·배경 명암비 하한. v1.28에서 4.5 → 6.0으로 올려 옅은 회색 글자가 남지 않게 합니다. */
    const val MIN_CONTRAST = 6.0

    /** 대비 보정용 어두운 글자색. */
    val DARK_TEXT: Int = 0xFF111827.toInt()

    /** 대비 보정용 밝은 글자색. */
    val LIGHT_TEXT: Int = 0xFFFFFFFF.toInt()

    /** 외곽선 흑/백. */
    val DARK_STROKE: Int = 0xFF000000.toInt()
    val LIGHT_STROKE: Int = 0xFFFFFFFF.toInt()

    /** 배경 중간 휘도에서 #111827·흰색 모두 6.0에 못 미칠 때 쓰는 순흑 보정. */
    val DEEP_DARK_TEXT: Int = 0xFF000000.toInt()

    /** 원문 자국(안티앨리어싱·삐져나온 획)까지 덮도록 상자를 바깥으로 넓히는 값(dp). v1.28: 3.75 → v1.29: 6. */
    const val ERASE_MARGIN_DP = 6f

    /** 원문 줄 높이 대비 번역 글자 최대 크기 비율. v1.28: 0.86 → 0.95. */
    const val MAX_FONT_HEIGHT_RATIO = 0.95f

    /** 번역문이 길 때 원문 상자 높이를 늘릴 수 있는 최대 배수. v1.28: 1.45 → 3.5(그보다 길면 필요한 만큼 더 늘림). */
    const val MAX_BOX_GROWTH = 3.5f

    /** 번역문 양옆으로 여유가 있을 때 상자 폭을 원문 대비 넓힐 수 있는 최대 배수. */
    const val MAX_WIDTH_GROWTH = 1.3f

    /** 폭을 넓힐 때 오른쪽 이웃 블록과 띄우는 여백(dp). */
    const val NEIGHBOR_GAP_DP = 2f

    /** v1.31: 번역 상자가 아래 블록과 겹치지 않도록 남겨 두는 최소 세로 여백(dp). */
    const val VERTICAL_SAFETY_GAP_DP = 3f

    /** 화면 오른쪽 가장자리에서 추가로 비워 두는 여백(dp). */
    const val SCREEN_EDGE_MARGIN_DP = 1f

    /** 화면 맞춤 번역문 줄 간격 배수. 작은 화면에서도 줄이 붙어 보이지 않게 1.22. */
    const val LINE_SPACING_MULT = 1.22f

    /** 화면 맞춤 모드에서는 작은 글자에 최소 폭을 강제하지 않습니다(기존 60dp → 0dp). */
    const val MIN_BOX_WIDTH_DP = 0f

    /** 배경 샘플링 링: 블록 바운딩 박스 바깥 2~4px. */
    const val RING_INNER_PX = 2
    const val RING_OUTER_PX = 4

    /** 한 블록에서 가로·세로로 뽑는 샘플 격자 최대 칸 수. */
    const val MAX_SAMPLE_GRID = 16

    /** 배경 판정에 필요한 최소 색 표본 수. */
    const val MIN_SAMPLE_COUNT = 3

    /** 단순 배경 판정 임계값: 한 색 버킷이 차지하는 비율. */
    const val SIMPLE_MIN_DOMINANCE = 0.60f

    /** 단순 배경 판정: 색의 상대 휘도 표준편차 상한. v1.28: 말풍선 테두리·안티앨리어싱이 조금 섞여도 단순 배경으로 봅니다. */
    const val SIMPLE_MAX_LUMA_STDDEV = 0.20f

    /** 단순 배경 판정: 대표색과의 평균 채널 편차 상한(0~1). */
    const val SIMPLE_MAX_CHANNEL_DEVIATION = 0.18f

    /** 단순 배경 판정: 종합 신뢰도 하한. */
    const val SIMPLE_MIN_CONFIDENCE = 0.55f

    /** 글자색 추정 시 배경과 가장 먼 상위 표본 비율. */
    const val TEXT_ESTIMATE_TOP_FRACTION = 0.125f
}

/** 한 블록 주변에서 뽑은 색 표본. */
data class AdaptiveSample(
    val edgeColors: IntArray,
    val innerColors: IntArray,
    val boxWidthPx: Int,
    val boxHeightPx: Int
)

/** 블록 하나에 적용할 화면 맞춤 스타일. */
data class AdaptiveOverlayStyle(
    /** 배경색(알파 포함: 단순 배경 0xFF, 복잡한 배경 약 0xD9). */
    val backgroundColor: Int,
    /** 번역 글자색. */
    val textColor: Int,
    /** 복잡한 배경 글자 외곽선색(단순 배경은 0). */
    val strokeColor: Int,
    /** 글자 외곽선 두께(dp). 단순 배경은 0. */
    val strokeWidthDp: Float,
    /** 상자 모서리 둥글기(dp). */
    val cornerDp: Float,
    /** 글자 좌우 여백(dp). */
    val padXDp: Float,
    /** 글자 위아래 여백(dp). */
    val padYDp: Float,
    /** 상자 최소 폭(dp). 화면 맞춤은 0(강제하지 않음). */
    val minBoxWidthDp: Float,
    /** 복잡한 배경(사진·그라데이션)으로 판정되어 반투명 배경+외곽선을 쓰는지. */
    val busy: Boolean,
    /** 배경 판정 신뢰도(0~1). */
    val confidence: Float,
    /** 비트맵에서 실제 샘플링했는지(아니면 안전 폴백). */
    val sampled: Boolean
)

/** v1.28: 최소 명암비를 만족하도록 함께 보정된 배경색·글자색 쌍. */
data class ReadableColors(
    val backgroundColor: Int,
    val textColor: Int
)

/** 주변 색 표본에서 계산한 대표 배경 통계. */
data class BackgroundEstimate(
    /** 대표 배경색(불투명 RGB). */
    val rgb: Int,
    /** 가장 많은 색 버킷의 비율(0~1). */
    val dominance: Float,
    /** 상대 휘도 표준편차. */
    val lumaStdDev: Float,
    /** 대표색과의 평균 채널 편차(0~1). */
    val channelDeviation: Float,
    /** 종합 신뢰도(0~1). */
    val confidence: Float
)

/** 샘플 좌표 한 점(비트맵 픽셀). */
data class SamplePoint(val x: Int, val y: Int)

/**
 * 비트맵에서 뽑을 샘플 좌표를 만드는 순수 계산.
 * 바깥 링(2~4px)과 블록 내부 격자로 나눕니다.
 */
object AdaptiveSampleGrid {
    /** 블록 바깥 [AdaptiveOverlaySpec.RING_INNER_PX]~[AdaptiveOverlaySpec.RING_OUTER_PX]px 링의 표본 좌표. */
    fun ringPoints(
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        innerPx: Int = AdaptiveOverlaySpec.RING_INNER_PX,
        outerPx: Int = AdaptiveOverlaySpec.RING_OUTER_PX,
        maxGrid: Int = AdaptiveOverlaySpec.MAX_SAMPLE_GRID
    ): List<SamplePoint> {
        val out = ArrayList<SamplePoint>()
        val outerL = left - outerPx
        val outerT = top - outerPx
        val outerR = right + outerPx
        val outerB = bottom + outerPx
        val outerW = outerR - outerL
        val outerH = outerB - outerT
        if (outerW <= 0 || outerH <= 0) return out
        val cutL = left - innerPx
        val cutT = top - innerPx
        val cutR = right + innerPx
        val cutB = bottom + innerPx
        val gridW = minOf(outerW, maxGrid.coerceAtLeast(1))
        val gridH = minOf(outerH, maxGrid.coerceAtLeast(1))
        for (gy in 0 until gridH) {
            val y = outerT + ((gy + 0.5f) * outerH / gridH).toInt().coerceIn(0, outerH - 1)
            for (gx in 0 until gridW) {
                val x = outerL + ((gx + 0.5f) * outerW / gridW).toInt().coerceIn(0, outerW - 1)
                val inCut = x >= cutL && x < cutR && y >= cutT && y < cutB
                if (!inCut) out.add(SamplePoint(x, y))
            }
        }
        return out
    }

    /** 블록 내부 격자 표본 좌표(배경 다수색과 글자색 추정용). */
    fun innerPoints(
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        maxGrid: Int = AdaptiveOverlaySpec.MAX_SAMPLE_GRID
    ): List<SamplePoint> {
        val out = ArrayList<SamplePoint>()
        val width = right - left
        val height = bottom - top
        if (width <= 0 || height <= 0) return out
        val gridW = minOf(width, maxGrid.coerceAtLeast(1))
        val gridH = minOf(height, maxGrid.coerceAtLeast(1))
        for (gy in 0 until gridH) {
            val y = top + ((gy + 0.5f) * height / gridH).toInt().coerceIn(0, height - 1)
            for (gx in 0 until gridW) {
                val x = left + ((gx + 0.5f) * width / gridW).toInt().coerceIn(0, width - 1)
                out.add(SamplePoint(x, y))
            }
        }
        return out
    }
}

/**
 * 색 표본으로 배경·글자색을 판정하는 순수 정책.
 *
 * - 대표 배경색: 4비트×3채널 버킷(4096개) 중 가장 많은 버킷의 평균 RGB.
 * - 분산: 상대 휘도 표준편차와 대표색과의 평균 채널 편차.
 * - 단순 배경(단색·단순 UI)이면 불투명 배경으로 원문을 덮고(ERASE_SOURCE), 모서리 0~3dp,
 *   여백 최소, 테두리·그림자 없음.
 * - 복잡한 배경(사진·그라데이션)이면 v1.28부터 100% 불투명 대표 배경색으로 원문을 완전히 지우고
 *   글자에 흑/백 외곽선으로 시안성을 보강합니다.
 * - 글자색: 블록 내부에서 배경과 가장 먼 상위 표본의 평균으로 추정하되,
 *   [BlockOverlayStyle.contrastRatio] 기준 [AdaptiveOverlaySpec.MIN_CONTRAST] 이상이 되게 보정합니다.
 *   중간 휘도 배경처럼 글자색만으로 6.0에 닿지 않으면 배경을 밝게/어둡게 당겨 쌍으로 보장합니다.
 */
object AdaptiveOverlayPolicy {

    /** 샘플에서 블록 스타일을 정합니다. */
    fun resolve(sample: AdaptiveSample): AdaptiveOverlayStyle {
        if (sample.boxWidthPx <= 0 || sample.boxHeightPx <= 0) return fallback()
        val edge = sample.edgeColors.filterOpaque()
        val inner = sample.innerColors.filterOpaque()
        val pool = if (edge.size >= AdaptiveOverlaySpec.MIN_SAMPLE_COUNT) edge else inner
        if (pool.size < AdaptiveOverlaySpec.MIN_SAMPLE_COUNT) return fallback()

        val estimate = estimateBackground(pool)
        val backgroundRgb = estimate.rgb
        val simple = estimate.dominance >= AdaptiveOverlaySpec.SIMPLE_MIN_DOMINANCE &&
            estimate.lumaStdDev <= AdaptiveOverlaySpec.SIMPLE_MAX_LUMA_STDDEV &&
            estimate.channelDeviation <= AdaptiveOverlaySpec.SIMPLE_MAX_CHANNEL_DEVIATION &&
            estimate.confidence >= AdaptiveOverlaySpec.SIMPLE_MIN_CONFIDENCE

        if (simple) {
            val estimatedText = estimateTextColor(inner, backgroundRgb)
            val colors = ensureReadablePair(estimatedText, backgroundRgb)
            return AdaptiveOverlayStyle(
                backgroundColor = opaque(colors.backgroundColor),
                textColor = opaque(colors.textColor),
                strokeColor = 0,
                strokeWidthDp = 0f,
                cornerDp = AdaptiveOverlaySpec.SIMPLE_CORNER_DP,
                padXDp = AdaptiveOverlaySpec.SIMPLE_PAD_X_DP,
                padYDp = AdaptiveOverlaySpec.SIMPLE_PAD_Y_DP,
                minBoxWidthDp = AdaptiveOverlaySpec.MIN_BOX_WIDTH_DP,
                busy = false,
                confidence = estimate.confidence,
                sampled = true
            )
        }

        val colors = ensureReadablePair(readableTextColor(backgroundRgb), backgroundRgb)
        val text = colors.textColor
        val stroke = if (text == AdaptiveOverlaySpec.LIGHT_TEXT) {
            AdaptiveOverlaySpec.DARK_STROKE
        } else {
            AdaptiveOverlaySpec.LIGHT_STROKE
        }
        return AdaptiveOverlayStyle(
            backgroundColor = (AdaptiveOverlaySpec.BUSY_BACKGROUND_ALPHA shl 24) or
                (colors.backgroundColor and 0x00FFFFFF),
            textColor = opaque(text),
            strokeColor = stroke,
            strokeWidthDp = AdaptiveOverlaySpec.BUSY_STROKE_WIDTH_DP,
            cornerDp = AdaptiveOverlaySpec.BUSY_CORNER_DP,
            padXDp = AdaptiveOverlaySpec.BUSY_PAD_X_DP,
            padYDp = AdaptiveOverlaySpec.BUSY_PAD_Y_DP,
            minBoxWidthDp = AdaptiveOverlaySpec.MIN_BOX_WIDTH_DP,
            busy = true,
            confidence = estimate.confidence,
            sampled = true
        )
    }

    /** 주변 색 표본에서 대표 배경색과 분산 통계를 계산합니다. */
    fun estimateBackground(colors: IntArray): BackgroundEstimate {
        val pool = colors.filterOpaque()
        if (pool.isEmpty()) return BackgroundEstimate(0, 0f, 1f, 1f, 0f)
        val counts = IntArray(4096)
        var bestBucket = 0
        var bestCount = 0
        for (color in pool) {
            val bucket = quantizedBucket(color)
            val count = ++counts[bucket]
            if (count > bestCount) {
                bestCount = count
                bestBucket = bucket
            }
        }
        var redSum = 0L
        var greenSum = 0L
        var blueSum = 0L
        var dominantCount = 0
        for (color in pool) {
            if (quantizedBucket(color) == bestBucket) {
                redSum += redOf(color)
                greenSum += greenOf(color)
                blueSum += blueOf(color)
                dominantCount++
            }
        }
        val count = dominantCount.coerceAtLeast(1)
        val bgR = (redSum / count).toInt()
        val bgG = (greenSum / count).toInt()
        val bgB = (blueSum / count).toInt()
        val rgb = argb(0xFF, bgR, bgG, bgB)

        var lumaSum = 0.0
        for (color in pool) lumaSum += BlockOverlayStyle.relativeLuminance(color)
        val lumaMean = lumaSum / pool.size
        var lumaVariance = 0.0
        var deviationSum = 0.0
        for (color in pool) {
            val delta = BlockOverlayStyle.relativeLuminance(color) - lumaMean
            lumaVariance += delta * delta
            deviationSum += (
                abs(redOf(color) - bgR) + abs(greenOf(color) - bgG) + abs(blueOf(color) - bgB)
                ) / (3.0 * 255.0)
        }
        val lumaStdDev = sqrt(lumaVariance / pool.size).toFloat()
        val channelDeviation = (deviationSum / pool.size).toFloat()
        val dominance = bestCount.toFloat() / pool.size
        val confidence = (
            dominance * 0.65f +
                (1f - (lumaStdDev / 0.35f).coerceIn(0f, 1f)) * 0.35f
            ).coerceIn(0f, 1f)
        return BackgroundEstimate(
            rgb = rgb,
            dominance = dominance,
            lumaStdDev = lumaStdDev,
            channelDeviation = channelDeviation,
            confidence = confidence
        )
    }

    /**
     * 블록 내부 색 중 배경과 가장 먼 상위 [AdaptiveOverlaySpec.TEXT_ESTIMATE_TOP_FRACTION] 표본의
     * 평균을 원문 글자색으로 추정합니다.
     */
    fun estimateTextColor(innerColors: IntArray, backgroundRgb: Int): Int {
        val inner = innerColors.filterOpaque()
        if (inner.isEmpty()) return readableTextColor(backgroundRgb)
        val distances = DoubleArray(inner.size) { colorDistance(inner[it], backgroundRgb) }
        val sorted = distances.clone()
        sorted.sort()
        val topCount = (inner.size * AdaptiveOverlaySpec.TEXT_ESTIMATE_TOP_FRACTION)
            .toInt().coerceAtLeast(1).coerceAtMost(inner.size)
        val cutoff = sorted[inner.size - topCount]
        var redSum = 0L
        var greenSum = 0L
        var blueSum = 0L
        var n = 0
        for (i in inner.indices) {
            if (distances[i] >= cutoff) {
                redSum += redOf(inner[i])
                greenSum += greenOf(inner[i])
                blueSum += blueOf(inner[i])
                n++
            }
        }
        if (n == 0) return readableTextColor(backgroundRgb)
        return argb(0xFF, (redSum / n).toInt(), (greenSum / n).toInt(), (blueSum / n).toInt())
    }

    /**
     * v1.28: 배경과 글자를 한 쌍으로 보정해 명암비 [AdaptiveOverlaySpec.MIN_CONTRAST] 이상을 보장합니다.
     *
     * 추정 글자색이 충분히 진하면 그대로 두고, 부족하면 밝은 배경엔 진한 먹색(#111827),
     * 어두운 배경엔 순백(#FFFFFF)으로 바꿉니다. 중간 휘도 배경은 어떤 글자색으로도 6.0에
     * 닿지 않으므로 배경을 흰색 또는 검정 쪽으로 조금 당겨 대비를 확보합니다.
     */
    fun ensureReadablePair(textColor: Int, backgroundRgb: Int): ReadableColors {
        val bg = opaque(backgroundRgb)
        val candidate = opaque(textColor)
        if (BlockOverlayStyle.contrastRatio(candidate, bg) >= AdaptiveOverlaySpec.MIN_CONTRAST) {
            return ReadableColors(bg, candidate)
        }
        val darkRatio = BlockOverlayStyle.contrastRatio(AdaptiveOverlaySpec.DARK_TEXT, bg)
        val lightRatio = BlockOverlayStyle.contrastRatio(AdaptiveOverlaySpec.LIGHT_TEXT, bg)
        if (darkRatio >= lightRatio && darkRatio >= AdaptiveOverlaySpec.MIN_CONTRAST) {
            return ReadableColors(bg, AdaptiveOverlaySpec.DARK_TEXT)
        }
        if (lightRatio > darkRatio && lightRatio >= AdaptiveOverlaySpec.MIN_CONTRAST) {
            return ReadableColors(bg, AdaptiveOverlaySpec.LIGHT_TEXT)
        }
        // 중간 휘도 구간: 배경을 흰색/검정 쪽으로 당겨 어두운 글자 또는 흰 글자와의 대비를 확보합니다.
        val lighterBg = pullBackground(bg, 0xFFFFFFFF.toInt(), AdaptiveOverlaySpec.DARK_TEXT)
        val darkerBg = pullBackground(bg, 0xFF000000.toInt(), AdaptiveOverlaySpec.LIGHT_TEXT)
        return if (lighterBg != null && darkerBg != null) {
            if (colorDistance(bg, lighterBg) <= colorDistance(bg, darkerBg)) {
                ReadableColors(lighterBg, AdaptiveOverlaySpec.DARK_TEXT)
            } else {
                ReadableColors(darkerBg, AdaptiveOverlaySpec.LIGHT_TEXT)
            }
        } else if (lighterBg != null) {
            ReadableColors(lighterBg, AdaptiveOverlaySpec.DARK_TEXT)
        } else if (darkerBg != null) {
            ReadableColors(darkerBg, AdaptiveOverlaySpec.LIGHT_TEXT)
        } else {
            ReadableColors(bg, if (lightRatio >= darkRatio) AdaptiveOverlaySpec.LIGHT_TEXT else AdaptiveOverlaySpec.DARK_TEXT)
        }
    }

    /** 배경색을 [target] 쪽으로 1%씩 섞어 [text] 와의 대비가 기준을 넘는 첫 색을 찾습니다. */
    private fun pullBackground(backgroundRgb: Int, target: Int, text: Int): Int? {
        for (step in 1..100) {
            val t = step / 100f
            val blended = argb(
                0xFF,
                (redOf(backgroundRgb) + (redOf(target) - redOf(backgroundRgb)) * t).roundToInt(),
                (greenOf(backgroundRgb) + (greenOf(target) - greenOf(backgroundRgb)) * t).roundToInt(),
                (blueOf(backgroundRgb) + (blueOf(target) - blueOf(backgroundRgb)) * t).roundToInt()
            )
            if (BlockOverlayStyle.contrastRatio(text, blended) >= AdaptiveOverlaySpec.MIN_CONTRAST) {
                return blended
            }
        }
        return null
    }

    /**
     * 고정 배경에서 쓸 수 있는 가장 진한 글자색(#111827·흰색·흑/백)을 고릅니다.
     * 배경을 바꿀 수 있으면 [ensureReadablePair] 를 쓰세요.
     */
    fun ensureContrast(textColor: Int, backgroundRgb: Int): Int {
        val bg = opaque(backgroundRgb)
        val candidate = opaque(textColor)
        if (BlockOverlayStyle.contrastRatio(candidate, bg) >= AdaptiveOverlaySpec.MIN_CONTRAST) {
            return candidate
        }
        val darkRatio = BlockOverlayStyle.contrastRatio(AdaptiveOverlaySpec.DARK_TEXT, bg)
        val lightRatio = BlockOverlayStyle.contrastRatio(AdaptiveOverlaySpec.LIGHT_TEXT, bg)
        if (darkRatio >= lightRatio && darkRatio >= AdaptiveOverlaySpec.MIN_CONTRAST) {
            return AdaptiveOverlaySpec.DARK_TEXT
        }
        if (lightRatio > darkRatio && lightRatio >= AdaptiveOverlaySpec.MIN_CONTRAST) {
            return AdaptiveOverlaySpec.LIGHT_TEXT
        }
        // 중간 휘도 구간: #111827·흰색 둘 다 6.0 미만이면 흑/백 극단으로 보정합니다.
        val blackRatio = BlockOverlayStyle.contrastRatio(AdaptiveOverlaySpec.DEEP_DARK_TEXT, bg)
        val whiteRatio = BlockOverlayStyle.contrastRatio(AdaptiveOverlaySpec.LIGHT_TEXT, bg)
        return if (blackRatio >= whiteRatio) {
            AdaptiveOverlaySpec.DEEP_DARK_TEXT
        } else {
            AdaptiveOverlaySpec.LIGHT_TEXT
        }
    }

    /** 배경 휘도에 따라 #111827(밝은 배경) 또는 #FFFFFF(어두운 배경) 중 대비가 큰 쪽. */
    fun readableTextColor(backgroundRgb: Int): Int {
        val bg = opaque(backgroundRgb)
        val darkRatio = BlockOverlayStyle.contrastRatio(AdaptiveOverlaySpec.DARK_TEXT, bg)
        val lightRatio = BlockOverlayStyle.contrastRatio(AdaptiveOverlaySpec.LIGHT_TEXT, bg)
        return if (darkRatio >= lightRatio) {
            AdaptiveOverlaySpec.DARK_TEXT
        } else {
            AdaptiveOverlaySpec.LIGHT_TEXT
        }
    }

    /** 샘플링을 못 했을 때(비트맵 없음 등)의 안전 폴백: 불투명 어두운 상자 + 흰 글씨. */
    fun fallback(): AdaptiveOverlayStyle = AdaptiveOverlayStyle(
        backgroundColor = 0xFF111827.toInt(),
        textColor = AdaptiveOverlaySpec.LIGHT_TEXT,
        strokeColor = 0,
        strokeWidthDp = 0f,
        cornerDp = AdaptiveOverlaySpec.SIMPLE_CORNER_DP,
        padXDp = AdaptiveOverlaySpec.SIMPLE_PAD_X_DP,
        padYDp = AdaptiveOverlaySpec.SIMPLE_PAD_Y_DP,
        minBoxWidthDp = AdaptiveOverlaySpec.MIN_BOX_WIDTH_DP,
        busy = false,
        confidence = 0f,
        sampled = false
    )

    fun colorDistance(a: Int, b: Int): Double {
        val dr = (redOf(a) - redOf(b)).toDouble()
        val dg = (greenOf(a) - greenOf(b)).toDouble()
        val db = (blueOf(a) - blueOf(b)).toDouble()
        return sqrt(dr * dr + dg * dg + db * db)
    }

    private fun quantizedBucket(color: Int): Int =
        ((color ushr 20 and 0xF) shl 8) or
            ((color ushr 12 and 0xF) shl 4) or
            (color ushr 4 and 0xF)

    private fun IntArray.filterOpaque(): IntArray {
        val result = IntArray(size)
        var count = 0
        forEach { color ->
            if (alphaOf(color) >= 0x80) result[count++] = color
        }
        return result.copyOf(count)
    }

    private fun alphaOf(color: Int): Int = (color ushr 24) and 0xFF

    private fun redOf(color: Int): Int = (color ushr 16) and 0xFF

    private fun greenOf(color: Int): Int = (color ushr 8) and 0xFF

    private fun blueOf(color: Int): Int = color and 0xFF

    private fun opaque(color: Int): Int = color or 0xFF000000.toInt()

    private fun argb(alpha: Int, red: Int, green: Int, blue: Int): Int =
        (alpha.coerceIn(0, 255) shl 24) or
            (red.coerceIn(0, 255) shl 16) or
            (green.coerceIn(0, 255) shl 8) or
            blue.coerceIn(0, 255)
}
