package com.dsa.test02

import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * v1.36: 커스텀 드래그 영역 자동 번역 — 사용자가 화면에서 손가락으로 그린 네모만
 * 반복해서 읽어 번역·고정 표시하는 규칙(순수 코틀린).
 *
 * 참고 오픈소스:
 * - `aidanpark/screen-translator` 의 Fixed Area 모드(영역을 고정해 글자가 바뀔 때마다 자동 재번역)
 * - `Arimacose/ScreenTranslation` 의 정규화 좌표 영역 저장(화면 회전·해상도가 달라도 같은 영역)
 *
 * 영역은 화면 크기 대비 비율(0~1)로 저장해 세로/가로 회전이나 다른 해상도에서도
 * 같은 자리를 가리키게 합니다. 캡처 파이프라인은 v1.35 동영상 자동 번역의
 * 변화 감지·Sticky OCR·세대 가드([AutoRegionPolicy.cropRect]가 고른 영역)를 그대로 씁니다.
 *
 * Android 클래스에 기대지 않아 JVM 단위 테스트([V136LogicTest])로 검증합니다.
 */
data class RegionFraction(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top

    /** 좌표를 0~1로 자르고 왼쪽/위가 오른쪽/아래보다 크면 바로잡습니다. */
    fun normalized(): RegionFraction {
        val l = left.coerceIn(0f, 1f)
        val r = right.coerceIn(0f, 1f)
        val t = top.coerceIn(0f, 1f)
        val b = bottom.coerceIn(0f, 1f)
        return RegionFraction(min(l, r), min(t, b), max(l, r), max(t, b))
    }

    fun isValid(
        minWidth: Float = AutoRegionPolicy.MIN_REGION_SPAN,
        minHeight: Float = AutoRegionPolicy.MIN_REGION_SPAN
    ): Boolean {
        val n = normalized()
        return n.width >= minWidth && n.height >= minHeight
    }

    /** 화면 픽셀 크기에 맞춘 캡처 영역(최소 1×1, 화면 안으로 자름). */
    fun toBox(screenWidth: Int, screenHeight: Int): VideoAutoPolicy.Box {
        val n = normalized()
        val w = screenWidth.coerceAtLeast(1)
        val h = screenHeight.coerceAtLeast(1)
        val l = (n.left * w).roundToInt().coerceIn(0, w - 1)
        val t = (n.top * h).roundToInt().coerceIn(0, h - 1)
        val r = (n.right * w).roundToInt().coerceIn(l + 1, w)
        val b = (n.bottom * h).roundToInt().coerceIn(t + 1, h)
        return VideoAutoPolicy.Box(l, t, r, b)
    }

    /** 설정·메뉴 안내용 사람이 읽는 설명: `가로 40% · 세로 25% (왼쪽 30% · 위 50%)`. */
    fun describe(): String {
        val n = normalized()
        val leftPct = (n.left * 100).roundToInt()
        val topPct = (n.top * 100).roundToInt()
        val widthPct = (n.width * 100).roundToInt().coerceAtLeast(1)
        val heightPct = (n.height * 100).roundToInt().coerceAtLeast(1)
        return "가로 ${widthPct}% · 세로 ${heightPct}% (왼쪽 ${leftPct}% · 위 ${topPct}%)"
    }
}

object AutoRegionPolicy {
    /** v1.36: 저장된 영역(정규화 비율 CSV) 키. */
    const val KEY_CUSTOM_REGION = "custom_region_v136"

    /** 저장된 video_area 가 custom 일 때 읽을 영역이 없으면 하단 자막 영역으로 대체합니다. */
    const val MIN_REGION_SPAN = 0.04f

    /** 드래그한 픽셀 사각형이 이보다 작으면 무시합니다(v1.33 부분 번역 기준과 같은 40px). */
    const val MIN_DRAG_PX = 40

    /**
     * v1.41: 지정 영역 번역 엄격 필터 — OCR 블록이 영역 안에 있어야 할 최소 면적 비율.
     * 블록 중심이 영역 밖이거나 영역 안에 절반도 들어오지 않으면 번역하지 않습니다.
     */
    const val MIN_BLOCK_INSIDE_RATIO = 0.5f

    /** v1.41: 지정 영역이 화면에서 가질 수 있는 최대 비율(1.0 = 화면 전체). */
    const val MAX_REGION_SPAN = 1.0f

    const val MENU_LABEL = "지정 영역 자동 번역"
    const val MENU_TRAILING_IDLE = "영역 지정"
    const val MENU_TRAILING_ON = "켜짐"
    const val REGION_HINT_WATCH = "자동 번역할 영역을 드래그하세요"
    const val REGION_HINT_PARTIAL = "번역할 영역을 드래그하세요"
    const val STATUS_LINE = "지정 영역 자동 중 · 0.3초마다"
    const val START_MESSAGE = "지정 영역 자동 번역 켜짐 · 0.3초마다"
    const val STOP_MESSAGE = "지정 영역 자동 번역 꺼짐"

    /** 화면 픽셀 사각형을 정규화 비율로 바꿉니다. */
    fun fromScreenRect(
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        screenWidth: Int,
        screenHeight: Int
    ): RegionFraction {
        val w = screenWidth.coerceAtLeast(1).toFloat()
        val h = screenHeight.coerceAtLeast(1).toFloat()
        return RegionFraction(left / w, top / h, right / w, bottom / h).normalized()
    }

    fun format(region: RegionFraction): String {
        val n = region.normalized()
        return String.format(Locale.US, "%.4f,%.4f,%.4f,%.4f", n.left, n.top, n.right, n.bottom)
    }

    /** `왼쪽,위,오른쪽,아래` CSV. 잘못된 값이거나 너무 작으면 null. */
    fun parse(stored: String?): RegionFraction? {
        val parts = stored?.trim()?.split(",") ?: return null
        if (parts.size != 4) return null
        val l = parts[0].trim().toFloatOrNull() ?: return null
        val t = parts[1].trim().toFloatOrNull() ?: return null
        val r = parts[2].trim().toFloatOrNull() ?: return null
        val b = parts[3].trim().toFloatOrNull() ?: return null
        if (l.isNaN() || t.isNaN() || r.isNaN() || b.isNaN()) return null
        val region = RegionFraction(l, t, r, b).normalized()
        return if (region.isValid()) region else null
    }

    /**
     * 동영상 자동 번역과 같은 파이프라인에서 읽을 영역을 정합니다.
     * - `full` → null(자르지 않음)
     * - `subtitle` → 하단 42%([VideoAutoPolicy.cropRect])
     * - `custom` → 저장한 정규화 영역(없으면 하단 자막으로 안전 폴백)
     */
    fun cropRect(
        areaMode: String,
        width: Int,
        height: Int,
        custom: RegionFraction?
    ): VideoAutoPolicy.Box? {
        val mode = VideoAutoPolicy.normalizeArea(areaMode)
        if (mode == VideoAutoPolicy.AREA_CUSTOM) {
            val region = custom?.takeIf { it.isValid() }
            return if (region != null) region.toBox(width, height) else
                VideoAutoPolicy.cropRect(VideoAutoPolicy.AREA_SUBTITLE, width, height)
        }
        return VideoAutoPolicy.cropRect(mode, width, height)
    }

    // ---------------------------------------------------- v1.41 엄격한 영역 필터

    /** 중심점이 영역 안(경계 포함)인지. */
    fun centerInside(
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        region: VideoAutoPolicy.Box
    ): Boolean {
        if (right <= left || bottom <= top) return false
        val cx = (left + right) / 2f
        val cy = (top + bottom) / 2f
        return cx >= region.left && cx <= region.right && cy >= region.top && cy <= region.bottom
    }

    /** 블록([left..right]×[top..bottom]) 면적 중 [region] 안에 들어오는 비율(0~1). */
    fun insideRatio(
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        region: VideoAutoPolicy.Box
    ): Float {
        val w = right - left
        val h = bottom - top
        if (w <= 0 || h <= 0) return 0f
        val iw = min(right, region.right) - max(left, region.left)
        val ih = min(bottom, region.bottom) - max(top, region.top)
        if (iw <= 0 || ih <= 0) return 0f
        return (iw.toLong() * ih.toLong()).toFloat() / (w.toLong() * h.toLong()).toFloat()
    }

    /**
     * v1.41: OCR 블록이 지정 영역 안 블록인지 엄격하게 판정합니다.
     * - 상자가 유효해야 하고,
     * - 상자 중심이 영역 안에 있어야 하며,
     * - 면적의 [minInsideRatio] 이상이 영역 안에 들어와야 합니다.
     * 전체 화면 모드([VideoAutoPolicy.AREA_FULL])에서는 이 필터를 쓰지 않습니다.
     */
    fun isStrictlyInside(
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        region: VideoAutoPolicy.Box,
        minInsideRatio: Float = MIN_BLOCK_INSIDE_RATIO
    ): Boolean {
        if (region.width <= 0 || region.height <= 0) return false
        if (!centerInside(left, top, right, bottom, region)) return false
        return insideRatio(left, top, right, bottom, region) >= minInsideRatio.coerceIn(0f, 1f)
    }

    /** 상자가 지정 영역 안에 완전히 들어오는지(경계 포함). */
    fun isFullyInside(
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        region: VideoAutoPolicy.Box
    ): Boolean = left >= region.left && top >= region.top && right <= region.right && bottom <= region.bottom

    /** v1.41: 블록 목록 중 지정 영역 안에 엄격히 들어오는 블록의 인덱스만 골라 냅니다. */
    fun strictInsideIndices(blocks: List<ScreenBox>, region: VideoAutoPolicy.Box, minInsideRatio: Float = MIN_BLOCK_INSIDE_RATIO): List<Int> =
        blocks.mapIndexedNotNull { index, box ->
            if (isStrictlyInside(box.left, box.top, box.right, box.bottom, region, minInsideRatio)) index else null
        }

    /**
     * v1.41: 지정 영역 번역에서 영역 밖으로 새는 것을 막기 위한 최종 확인.
     * 요청 영역([requested])이 있으면 전체 화면 설정과 무관하게 항상 그 영역을 씁니다.
     */
    fun effectiveCropForRequest(
        requestedRegion: ScreenBox?,
        fullWidth: Int,
        fullHeight: Int
    ): VideoAutoPolicy.Box? {
        if (requestedRegion == null) return null
        if (fullWidth <= 0 || fullHeight <= 0) return null
        val w = fullWidth
        val h = fullHeight
        val clamped = requestedRegion.clampTo(w, h)
        return VideoAutoPolicy.Box(clamped.left, clamped.top, clamped.right, clamped.bottom)
    }

    fun startMessage(region: RegionFraction?): String =
        if (region != null) "$START_MESSAGE · ${region.describe()}" else START_MESSAGE

    /** 메뉴 줄 오른쪽 표시: 지정 영역 자동이 켜져 있으면 `켜짐`, 아니면 `영역 지정`. */
    fun trailing(active: Boolean): String = if (active) MENU_TRAILING_ON else MENU_TRAILING_IDLE
}
