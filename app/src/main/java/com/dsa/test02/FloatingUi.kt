package com.dsa.test02

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.SystemClock
import android.view.View

/**
 * 앱 이름·버전처럼 화면과 알림, strings.xml 이 함께 쓰는 값.
 *
 * `res/values/strings.xml` 의 `app_name` 과 반드시 같은 값을 유지합니다
 * (V123LogicTest 가 두 값을 비교합니다).
 */
object AppBrand {
    const val NAME = "My 화면번역"
    const val VERSION_NAME = "1.43"
    const val VERSION_CODE = 143
    const val NOTIFICATION_TITLE = NAME
    const val NOTIFICATION_TEXT = "플로팅 버튼을 눌러 화면을 번역하세요"
    const val NOTIFICATION_CHANNEL = "화면 번역 실행 중"
    const val HEADER_TITLE = NAME
    const val HEADER_SUBTITLE = "화면 글자 인식 + 자동 번역"

    /** 메인 화면 제목: `My 화면번역 v1.34` */
    fun titleWithVersion(): String = "$NAME v$VERSION_NAME"
}

/**
 * 플로팅 버블·메뉴·번역 상자의 디자인 값과 배치 규칙.
 *
 * Android 클래스에 기대지 않는 순수 코틀린이라 JVM 단위 테스트로 규칙을 검증합니다.
 */
object FloatingUiSpec {
    const val BUBBLE_SIZE_DP = 62
    const val BUBBLE_MARGIN_DP = 10
    const val BUBBLE_EDGE_SNAP_DP = 16
    const val BUBBLE_DRAG_SLOP_DP = 8

    const val MENU_WIDTH_DP = 224
    const val MENU_CORNER_DP = 22
    const val MENU_ROW_HEIGHT_DP = 44
    const val MENU_GAP_DP = 10
    const val MENU_MARGIN_DP = 8

    const val OVERLAY_CORNER_DP = 10
    const val OVERLAY_STROKE_DP = 1
    const val STATUS_CORNER_DP = 18

    // 색: 인디고 → 스카이 그라데이션 위에 다크 글래스 카드
    val COL_INDIGO: Int = 0xFF5B4BFF.toInt()
    val COL_SKY: Int = 0xFF2CB2F8.toInt()
    val COL_CARD: Int = 0xF2181D2B.toInt()
    val COL_CARD_STROKE: Int = 0x33FFFFFF
    val COL_TEXT: Int = 0xFFF2F5FF.toInt()
    val COL_TEXT_DIM: Int = 0xFF9AA6C4.toInt()
    val COL_CORAL: Int = 0xFFFF6B6B.toInt()
    val COL_READY: Int = 0xFF3DDC97.toInt()
    val COL_WORKING: Int = 0xFFFFC24B.toInt()
    val COL_IDLE: Int = 0x80FFFFFF.toInt()
    val COL_OVERLAY_BG: Int = 0xE0141A26.toInt()
    val COL_OVERLAY_STROKE: Int = 0x38FFFFFF

    // v1.33: 화면 고급화 팔레트 — 패널 그라데이션·그림자 여백·상태별 강조색
    val COL_INDIGO_DEEP: Int = 0xFF4338CA.toInt()
    val COL_BLUE_DEEP: Int = 0xFF2563EB.toInt()
    val COL_VIOLET: Int = 0xFF7C3AED.toInt()
    val COL_MAGENTA: Int = 0xFFC026D3.toInt()
    val COL_TEAL: Int = 0xFF0D9488.toInt()
    val COL_EMERALD: Int = 0xFF059669.toInt()
    val COL_AMBER: Int = 0xFFD97706.toInt()
    val COL_ORANGE: Int = 0xFFEA580C.toInt()

    /** v1.33: 플로팅 패널(메뉴·기록·결과)의 다크 글래스 세로 그라데이션. */
    val COL_PANEL_TOP: Int = 0xF51B2336.toInt()
    val COL_PANEL_BOTTOM: Int = 0xF5111726.toInt()
    val COL_PANEL_STROKE: Int = 0x33FFFFFF

    /** v1.33: 패널 그림자가 창 밖으로 잘리지 않도록 두는 바깥 여백(dp). */
    const val PANEL_SHADOW_PAD_DP = 14

    enum class BubbleState { IDLE, READY, WORKING }

    data class Position(val x: Int, val y: Int)

    /** 화면 밖으로 나가지 않게 자르고, 가장자리 [snapPx] 안이면 가장자리에 붙입니다. */
    fun settle(
        x: Int,
        y: Int,
        viewWidth: Int,
        viewHeight: Int,
        screenWidth: Int,
        screenHeight: Int,
        marginPx: Int,
        snapPx: Int
    ): Position {
        val maxX = (screenWidth - viewWidth - marginPx).coerceAtLeast(marginPx)
        val maxY = (screenHeight - viewHeight - marginPx).coerceAtLeast(marginPx)
        var nx = x.coerceIn(marginPx, maxX)
        var ny = y.coerceIn(marginPx, maxY)
        if (nx - marginPx <= snapPx) nx = marginPx
        if (maxX - nx <= snapPx) nx = maxX
        if (ny - marginPx <= snapPx) ny = marginPx
        if (maxY - ny <= snapPx) ny = maxY
        return Position(nx, ny)
    }

    /** 화면 밖으로 나가지 않게만 자릅니다(드래그 중). */
    fun clamp(
        x: Int,
        y: Int,
        viewWidth: Int,
        viewHeight: Int,
        screenWidth: Int,
        screenHeight: Int,
        marginPx: Int
    ): Position {
        val maxX = (screenWidth - viewWidth - marginPx).coerceAtLeast(marginPx)
        val maxY = (screenHeight - viewHeight - marginPx).coerceAtLeast(marginPx)
        return Position(x.coerceIn(marginPx, maxX), y.coerceIn(marginPx, maxY))
    }

    /** 버블 옆에 메뉴를 띄울 위치(버블이 오른쪽에 있으면 메뉴는 왼쪽으로). */
    fun menuPosition(
        bubble: Position,
        bubbleSize: Int,
        menuWidth: Int,
        menuHeight: Int,
        screenWidth: Int,
        screenHeight: Int,
        gapPx: Int,
        marginPx: Int
    ): Position {
        val leftCandidate = bubble.x - menuWidth - gapPx
        val rightCandidate = bubble.x + bubbleSize + gapPx
        val spaceLeft = bubble.x
        val spaceRight = screenWidth - (bubble.x + bubbleSize)
        val x = when {
            spaceRight >= menuWidth + gapPx -> rightCandidate
            spaceLeft >= menuWidth + gapPx -> leftCandidate
            spaceLeft > spaceRight -> leftCandidate
            else -> rightCandidate
        }
        val maxX = (screenWidth - menuWidth - marginPx).coerceAtLeast(marginPx)
        val maxY = (screenHeight - menuHeight - marginPx).coerceAtLeast(marginPx)
        return Position(
            x.coerceIn(marginPx, maxX),
            bubble.y.coerceIn(marginPx, maxY)
        )
    }

    fun badgeColor(state: BubbleState): Int = when (state) {
        BubbleState.READY -> COL_READY
        BubbleState.WORKING -> COL_WORKING
        BubbleState.IDLE -> COL_IDLE
    }

    fun statusLabel(state: BubbleState): String = when (state) {
        BubbleState.READY -> "준비됨"
        BubbleState.WORKING -> "번역 중"
        BubbleState.IDLE -> "대기"
    }
}

/**
 * v1.36: 플로팅 버블 가장자리 도킹·접기 규칙(순수 코틀린).
 *
 * 참고 오픈소스: `ciddwd/overlay-translator`·`Arimacose/ScreenTranslation` 의
 * 가장자리로 붙는 플로팅 버블. 드래그를 놓으면 가까운 왼쪽/오른쪽 가장자리로 붙고,
 * 접으면 화면 옆에 얇은 손잡이(탭)로 줄어번 영상을 가리지 않습니다. 손잡이를 누르면 원래 크기로 펴집니다.
 */
object BubbleDockPolicy {
    enum class Edge { LEFT, RIGHT }

    /** 접혔을 때의 손잡이 크기(dp). */
    const val COLLAPSED_WIDTH_DP = 26

    /** 접혔을 때의 손잡이 높이(dp). */
    const val COLLAPSED_HEIGHT_DP = 56

    /** 가장자리로 미끄러지는 애니메이션 시간(ms). */
    const val DOCK_ANIM_MS = 190L

    /** 버블 중심이 화면 왼쪽 절반 안이면 왼쪽 가장자리, 아니면 오른쪽 가장자리. */
    fun nearestEdge(x: Int, viewWidth: Int, screenWidth: Int): Edge =
        if (x + viewWidth / 2 < screenWidth / 2) Edge.LEFT else Edge.RIGHT

    /** 지정한 가장자리에 붙인 상태로 화면 안에 자른 위치. */
    fun dockPosition(
        edge: Edge,
        y: Int,
        viewWidth: Int,
        viewHeight: Int,
        screenWidth: Int,
        screenHeight: Int,
        marginPx: Int
    ): FloatingUiSpec.Position {
        val maxY = (screenHeight - viewHeight - marginPx).coerceAtLeast(marginPx)
        val ny = y.coerceIn(marginPx, maxY)
        val maxX = (screenWidth - viewWidth - marginPx).coerceAtLeast(marginPx)
        val nx = when (edge) {
            Edge.LEFT -> marginPx
            Edge.RIGHT -> maxX
        }
        return FloatingUiSpec.Position(nx, ny)
    }

    /** 지금 위치에서 가까운 가장자리로 붙인 위치. */
    fun dockFrom(
        x: Int,
        y: Int,
        viewWidth: Int,
        viewHeight: Int,
        screenWidth: Int,
        screenHeight: Int,
        marginPx: Int
    ): FloatingUiSpec.Position =
        dockPosition(
            nearestEdge(x, viewWidth, screenWidth), y, viewWidth, viewHeight,
            screenWidth, screenHeight, marginPx
        )

    /** 접힌 손잡이 위치 — 가장자리에 바싹 붙입니다(여백 없음). */
    fun collapsePosition(
        edge: Edge,
        y: Int,
        collapsedWidthPx: Int,
        collapsedHeightPx: Int,
        screenWidth: Int,
        screenHeight: Int,
        marginPx: Int
    ): FloatingUiSpec.Position {
        val maxY = (screenHeight - collapsedHeightPx - marginPx).coerceAtLeast(0)
        val ny = y.coerceIn(0, maxY)
        val nx = when (edge) {
            Edge.LEFT -> 0
            Edge.RIGHT -> (screenWidth - collapsedWidthPx).coerceAtLeast(0)
        }
        return FloatingUiSpec.Position(nx, ny)
    }

    /** 접힌 손잡이를 눌렀을 때 원래 버블 크기로 펴질 위치(가장자리에 붙은 상태). */
    fun expandPosition(
        edge: Edge,
        y: Int,
        bubbleSizePx: Int,
        screenWidth: Int,
        screenHeight: Int,
        marginPx: Int
    ): FloatingUiSpec.Position =
        dockPosition(edge, y, bubbleSizePx, bubbleSizePx, screenWidth, screenHeight, marginPx)

    /** 접힌 상태알파(주위를 덜 가리도록 살짝 투명). */
    const val COLLAPSED_ALPHA = 0.92f
}

/**
 * v1.26: 플로팅 메뉴의 시각 규칙.
 *
 * 메뉴를 한 줄씩 늘리는 대신 머리글에 **엔진·언어 요약**을 넣고, 고정처럼 자주 쓰는
 * 두 가지는 알약 칩 둘로 묶어 세로 길이를 줄였습니다. 단위 테스트가 글자 크기·대비·
 * 줄 높이 하한을 검사합니다.
 */
object MenuStyle {
    const val HEADER_TITLE_SP = 13.5f
    const val HEADER_SUB_SP = 10.5f
    const val ROW_LABEL_SP = 13.5f
    const val CHIP_SP = 11f

    /** 메뉴 줄 높이 하한(dp) — 손가락으로 누르기 편한 크기. */
    const val MIN_ROW_HEIGHT_DP = 40

    /** v1.43: 메뉴 줄 아이콘 뒤에 까는 작은 유리 타일 한 변(dp)과 아이콘 크기(dp). */
    const val ROW_ICON_TILE_DP = 30
    const val ROW_ICON_SIZE_DP = 18

    /** v1.43: 메뉴 머리글 앞 브랜드 타일 한 변(dp). */
    const val HEADER_TILE_DP = 28

    /** 구분선 색(아주 옅은 흰색). */
    const val DIVIDER: Int = 0x1AFFFFFF

    /** 강조(종료) 줄 배경. */
    const val DANGER_BG: Int = 0x14FF6B6B
    const val DANGER_STROKE: Int = 0x33FF6B6B

    /** 기본 줄 배경. */
    const val ROW_BG: Int = 0x00000000
    const val ROW_STROKE: Int = 0x2EFFFFFF

    /** 켜짐 칩 배경. */
    const val CHIP_ON_BG: Int = 0x2E2CB2F8
    const val CHIP_OFF_BG: Int = 0x1FFFFFFF

    /** 흐리게 표시한 색(알파 0x66). */
    fun dim(color: Int): Int = (color and 0x00FFFFFF) or 0x66000000

    /** 메뉴 머리글 둘째 줄: `Edge 무료 · 자동 감지 → 한국어`. */
    fun summary(engine: String, sourceLang: String, targetLang: String): String =
        SettingsStatus.engineShortLabel(engine) + " · " +
            SettingsStatus.languageLabel(sourceLang, targetLang)

    // ---------------------------------------------------------- v1.33 상태 칩

    /** 상태 칩 배경(반투명 상태색). */
    fun statusChipBg(state: FloatingUiSpec.BubbleState): Int = when (state) {
        FloatingUiSpec.BubbleState.READY -> 0x333DDC97
        FloatingUiSpec.BubbleState.WORKING -> 0x33FFC24B
        FloatingUiSpec.BubbleState.IDLE -> 0x22FFFFFF
    }

    /** 상태 칩 테두리(조금 진한 같은 계열). */
    fun statusChipStroke(state: FloatingUiSpec.BubbleState): Int = when (state) {
        FloatingUiSpec.BubbleState.READY -> 0x883DDC97.toInt()
        FloatingUiSpec.BubbleState.WORKING -> 0x88FFC24B.toInt()
        FloatingUiSpec.BubbleState.IDLE -> 0x44FFFFFF
    }

    /** 상태 칩 글자색 — 어두운 패널 위에서 4.5:1 이상 읽히는 밝은 색. */
    fun statusChipText(state: FloatingUiSpec.BubbleState): Int = when (state) {
        FloatingUiSpec.BubbleState.READY -> 0xFF7DF0BE.toInt()
        FloatingUiSpec.BubbleState.WORKING -> 0xFFFFD66B.toInt()
        FloatingUiSpec.BubbleState.IDLE -> 0xFFD5DDEB.toInt()
    }

    /** 반투명 [fg] 를 불투명 [bg] 위에 알파 합성한 불투명 색(대비 검증용). */
    fun compositeOver(fg: Int, bg: Int): Int {
        val a = ((fg ushr 24) and 0xFF) / 255f
        val inv = 1f - a
        val r = (((fg ushr 16) and 0xFF) * a + ((bg ushr 16) and 0xFF) * inv).toInt().coerceIn(0, 255)
        val g = (((fg ushr 8) and 0xFF) * a + ((bg ushr 8) and 0xFF) * inv).toInt().coerceIn(0, 255)
        val b = ((fg and 0xFF) * a + (bg and 0xFF) * inv).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }
}

/**
 * v1.33: 메인 화면 히어로 카드의 브랜드 그라데이션 값.
 * 흰 글자가 그라데이션 어느 지점에서도 읽히도록(4.5:1 이상) 짙은 인디고~블루로 맞춥니다.
 */
object HeroStyle {
    val START: Int = 0xFF4F46E5.toInt()
    val MID: Int = 0xFF4338CA.toInt()
    val END: Int = 0xFF2563EB.toInt()
    val GLOW: Int = 0x332CB2F8
    val PANEL_BG: Int = 0x33101422
    val PANEL_STROKE: Int = 0x26FFFFFF
    const val CORNER_DP = 24

    /** v1.43: 히어로 제목 앞 브랜드 타일 한 변(dp). */
    const val BRAND_TILE_DP = 36

    /** 흰 글자와 이 색의 명암비(1~21). */
    fun whiteContrast(color: Int): Double =
        BlockOverlayStyle.contrastRatio(0xFFFFFFFF.toInt(), color)
}

/**
 * 런처 아이콘 자산 크기. 밀도별 px 은 `mipmap-<density>/ic_launcher*.png` 와 같습니다.
 */
object LauncherIconSpec {
    val densities: List<String> = listOf("mdpi", "hdpi", "xhdpi", "xxhdpi", "xxxhdpi")
    val launcherPx: Map<String, Int> = mapOf(
        "mdpi" to 48, "hdpi" to 72, "xhdpi" to 96, "xxhdpi" to 144, "xxxhdpi" to 192
    )
    val adaptiveCanvasPx: Map<String, Int> = mapOf(
        "mdpi" to 108, "hdpi" to 162, "xhdpi" to 216, "xxhdpi" to 324, "xxxhdpi" to 432
    )
    /** Adaptive Icon 세이프존: 108dp 캔버스에서 가운데 66dp 지름. */
    const val SAFE_ZONE_RATIO = 66f / 108f

    /** 세이프존 지름 안에 들어가는 최대 모티프 지름(px). */
    fun safeCircleDiameter(canvasPx: Int): Float = canvasPx * SAFE_ZONE_RATIO

    /** 512px 이상 미리보기 요구사항. */
    const val PREVIEW_MIN_PX = 512
}

// ------------------------------------------------------------------ helpers

internal fun Context.dp(value: Float): Float =
    value * resources.displayMetrics.density

internal fun Context.dp(value: Int): Float = dp(value.toFloat())

internal fun Context.dpInt(value: Float): Int = dp(value).toInt().coerceAtLeast(1)

/** 둥근 모서리 배경([radiusPx] 픽셀). */
internal fun roundedBackground(
    color: Int,
    radiusPx: Float,
    strokeColor: Int = Color.TRANSPARENT,
    strokeWidthPx: Float = 0f
): GradientDrawable = GradientDrawable().apply {
    shape = GradientDrawable.RECTANGLE
    cornerRadius = radiusPx
    setColor(color)
    if (strokeWidthPx > 0f) setStroke(strokeWidthPx.toInt().coerceAtLeast(1), strokeColor)
}

/** 눌림 표시(잔물결)까지 있는 둥근 배경. */
internal fun Context.rippleBackground(
    color: Int,
    radiusPx: Float,
    rippleColor: Int = 0x33FFFFFF,
    strokeColor: Int = Color.TRANSPARENT,
    strokeWidthPx: Float = 0f
): RippleDrawable {
    val content = roundedBackground(color, radiusPx, strokeColor, strokeWidthPx)
    return RippleDrawable(ColorStateList.valueOf(rippleColor), content, null)
}

/** 인디고 → 스카이 그라데이션. */
internal fun gradientDrawable(
    startColor: Int = FloatingUiSpec.COL_INDIGO,
    endColor: Int = FloatingUiSpec.COL_SKY,
    radiusPx: Float = 0f
): GradientDrawable = GradientDrawable(
    GradientDrawable.Orientation.TL_BR, intArrayOf(startColor, endColor)
).apply {
    gradientType = GradientDrawable.LINEAR_GRADIENT
    cornerRadius = radiusPx
}

/** v1.33: 누른 표시(잔물결)가 있는 그라데이션 배경 — 주요 버튼용. */
internal fun gradientRippleBackground(
    startColor: Int = FloatingUiSpec.COL_INDIGO,
    endColor: Int = FloatingUiSpec.COL_SKY,
    radiusPx: Float = 0f,
    rippleColor: Int = 0x40FFFFFF
): RippleDrawable {
    val content = gradientDrawable(startColor, endColor, radiusPx)
    return RippleDrawable(ColorStateList.valueOf(rippleColor), content, null)
}

/** v1.33: 다크 글래스 패널 배경(세로 그라데이션 + 얇은 테두리). */
internal fun Context.panelBackground(
    radiusPx: Float,
    topColor: Int = FloatingUiSpec.COL_PANEL_TOP,
    bottomColor: Int = FloatingUiSpec.COL_PANEL_BOTTOM,
    strokeColor: Int = FloatingUiSpec.COL_PANEL_STROKE,
    strokePx: Float = dp(1f)
): GradientDrawable = GradientDrawable(
    GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(topColor, bottomColor)
).apply {
    gradientType = GradientDrawable.LINEAR_GRADIENT
    cornerRadius = radiusPx
    if (strokePx > 0f) setStroke(strokePx.toInt().coerceAtLeast(1), strokeColor)
}

/** v1.43: 작은 원형 그라데이션 점(빠른 이동 칩·강조 표시용). TextView 의 compoundDrawable 로 씁니다. */
internal fun Context.gradientDotDrawable(
    startColor: Int = FloatingUiSpec.COL_INDIGO,
    endColor: Int = FloatingUiSpec.COL_SKY,
    sizePx: Int = dpInt(8f)
): GradientDrawable = GradientDrawable(
    GradientDrawable.Orientation.TL_BR, intArrayOf(startColor, endColor)
).apply {
    shape = GradientDrawable.OVAL
    setSize(sizePx, sizePx)
    setBounds(0, 0, sizePx, sizePx)
}

/** v1.33: 작은 상태 점(원형, 필요하면 얇은 링). TextView 의 compoundDrawable 로도 씁니다. */
internal fun Context.statusDotDrawable(
    color: Int,
    sizePx: Int = dpInt(9f),
    ringColor: Int = Color.TRANSPARENT,
    ringPx: Float = 0f
): GradientDrawable = GradientDrawable().apply {
    shape = GradientDrawable.OVAL
    setColor(color)
    if (ringPx > 0f && ringColor != Color.TRANSPARENT) {
        setStroke(ringPx.toInt().coerceAtLeast(1), ringColor)
    }
    setSize(sizePx, sizePx)
    setBounds(0, 0, sizePx, sizePx)
}

/**
 * v1.33: 히어로 카드 배경 — 3색 브랜드 그라데이션 + 오른쪽 위 은은한 스카이 글로우 +
 * 안쪽 하이라이트 테두리. GradientDrawable 하나로는 다층 효과를 낼 수 없어 직접 그립니다.
 */
class HeroBackgroundDrawable(
    private val radiusPx: Float,
    private val borderPx: Float = 1f
) : Drawable() {
    private val basePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0x40FFFFFF
    }
    private val rect = RectF()
    private val clipPath = Path()

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        rect.set(b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat())
        basePaint.shader = LinearGradient(
            b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat(),
            intArrayOf(HeroStyle.START, HeroStyle.MID, HeroStyle.END),
            floatArrayOf(0f, 0.48f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(rect, radiusPx, radiusPx, basePaint)
        basePaint.shader = null

        // 오른쪽 위 부드러운 스카이 글로우
        clipPath.reset()
        clipPath.addRoundRect(rect, radiusPx, radiusPx, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(clipPath)
        glowPaint.shader = RadialGradient(
            b.left + b.width() * 0.88f, b.top + b.height() * 0.06f,
            b.width() * 0.72f,
            intArrayOf(HeroStyle.GLOW, 0x002CB2F8),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(rect, glowPaint)
        glowPaint.shader = null
        // 아래쪽 살짝 어두운 깊이감
        glowPaint.shader = LinearGradient(
            b.left.toFloat(), b.bottom - b.height() * 0.45f,
            b.left.toFloat(), b.bottom.toFloat(),
            intArrayOf(0x00000000, 0x1F0B1020),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(rect, glowPaint)
        glowPaint.shader = null
        canvas.restore()

        // 안쪽 얇은 하이라이트 테두리
        borderPaint.strokeWidth = borderPx
        val inset = borderPx / 2f
        rect.inset(inset, inset)
        canvas.drawRoundRect(rect, (radiusPx - inset).coerceAtLeast(0f),
            (radiusPx - inset).coerceAtLeast(0f), borderPaint)
        rect.inset(-inset, -inset)
    }

    override fun setAlpha(alpha: Int) {
        basePaint.alpha = alpha
        glowPaint.alpha = alpha
        borderPaint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) {
        basePaint.colorFilter = colorFilter
        glowPaint.colorFilter = colorFilter
        borderPaint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT
}

// ------------------------------------------------------------ bubble view

/**
 * v1.43: 앱 브랜드 타일.
 *
 * 인디고→스카이 그라데이션 둥근 사각형 위에 플로팅 버블·런처 아이콘과 같은
 * 흰 카드 + `文|가` 모티프를 그립니다. 메인 화면 히어로 카드와 플로팅 메뉴 머리글에 써서
 * 두 화면이 같은 브랜드로 이어져 보이게 합니다.
 */
class BrandTileView(context: Context) : View(context) {
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0x40FFFFFF
    }
    private val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
    private val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.DEFAULT_BOLD, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    private val dividerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x335B4BFF }
    private val rect = RectF()
    private val cardRect = RectF()

    init {
        contentDescription = AppBrand.NAME
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val side = minOf(w, h)
        val left = (w - side) / 2f
        val top = (h - side) / 2f
        val radius = side * 0.30f
        rect.set(left, top, left + side, top + side)
        bgPaint.shader = LinearGradient(
            rect.left, rect.top, rect.right, rect.bottom,
            FloatingUiSpec.COL_INDIGO, FloatingUiSpec.COL_SKY, Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(rect, radius, radius, bgPaint)
        bgPaint.shader = null

        rimPaint.strokeWidth = (side * 0.035f).coerceAtLeast(1f)
        val inset = rimPaint.strokeWidth / 2f
        canvas.drawRoundRect(
            RectF(rect.left + inset, rect.top + inset, rect.right - inset, rect.bottom - inset),
            (radius - inset).coerceAtLeast(0f), (radius - inset).coerceAtLeast(0f), rimPaint
        )

        val cardW = side * 0.62f
        val cardH = side * 0.44f
        val cx = rect.centerX()
        val cy = rect.centerY()
        cardRect.set(cx - cardW / 2f, cy - cardH / 2f, cx + cardW / 2f, cy + cardH / 2f)
        canvas.drawRoundRect(cardRect, cardH * 0.34f, cardH * 0.34f, cardPaint)

        val glyphSize = cardH * 0.64f
        glyphPaint.textSize = glyphSize
        glyphPaint.color = FloatingUiSpec.COL_INDIGO
        canvas.drawText("文", cx - cardW * 0.22f, cy + glyphSize * 0.36f, glyphPaint)
        glyphPaint.color = FloatingUiSpec.COL_SKY
        canvas.drawText("가", cx + cardW * 0.22f, cy + glyphSize * 0.36f, glyphPaint)

        dividerPaint.strokeWidth = (side * 0.018f).coerceAtLeast(1f)
        canvas.drawLine(cx, cy - cardH * 0.24f, cx, cy + cardH * 0.24f, dividerPaint)
    }
}

// ------------------------------------------------------------ bubble view

/**
 * 플로팅 번역 버블.
 *
 * 앱 아이콘과 같은 색·모티프(흰 카드 위 文|가)를 쓴 원형 버튼으로,
 * - 바깥에는 은은한 그림자 헤일로
 * - 안쪽에는 인디고→스카이 그라데이션과 얇은 흰 테두리
 * - 오른쪽 위 배지로 상태(대기/준비됨/번역 중)를 보여 주고
 * - 번역 중에는 테두리를 따라 도는 링을 그립니다.
 */
class TranslateBubbleView(context: Context) : View(context) {
    private val circlePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0x59FFFFFF
    }
    private val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
    private val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.DEFAULT_BOLD, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    private val dividerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x335B4BFF }
    private val badgeRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xFFFFFFFF.toInt()
    }
    private val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val spinnerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xE6FFFFFF.toInt()
        strokeCap = Paint.Cap.ROUND
    }
    private val pressedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x1FFFFFFF }
    private val stateRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val cardRect = RectF()

    var state: FloatingUiSpec.BubbleState = FloatingUiSpec.BubbleState.IDLE
        set(value) {
            if (field == value) return
            field = value
            if (value == FloatingUiSpec.BubbleState.WORKING) startSpin() else stopSpin()
            invalidate()
        }

    /** 메뉴가 열려 있는 동안 살짝 밝게 표시합니다. */
    var menuOpen: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    /** v1.36: 가장자리 손잡이로 접힌 상태. */
    var collapsed: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    /** v1.36: 접힌 손잡이가 화면 오른쪽 가장자리에 붙어 있는지(화살표 방향). */
    var dockRight: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    private fun startSpin() {
        postInvalidateOnAnimation()
    }

    private fun stopSpin() {
        invalidate()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == View.VISIBLE && state == FloatingUiSpec.BubbleState.WORKING) {
            postInvalidateOnAnimation()
        }
    }

    override fun setVisibility(visibility: Int) {
        super.setVisibility(visibility)
        if (visibility == View.VISIBLE && state == FloatingUiSpec.BubbleState.WORKING) {
            postInvalidateOnAnimation()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val size = minOf(width, height).toFloat()
        if (size <= 0f) return
        val cx = width / 2f
        val cy = height / 2f
        if (collapsed) {
            drawCollapsedTab(canvas, cx, cy)
            return
        }
        val haloPad = size * 0.10f
        val r = size / 2f - haloPad

        // 1) 부드러운 그림자 헤일로
        circlePaint.shader = RadialGradient(
            cx, cy + size * 0.02f, r + haloPad,
            intArrayOf(0x38000000, 0x1A000000, 0x00000000),
            floatArrayOf(0.72f, 0.88f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy + size * 0.02f, r + haloPad, circlePaint)

        // 1.5) v1.33: 상태가 살아 있으면 은은한 상태색 링(준비됨=초록, 번역 중=호박)
        if (state != FloatingUiSpec.BubbleState.IDLE) {
            val stateColor = FloatingUiSpec.badgeColor(state)
            stateRingPaint.strokeWidth = size * 0.024f
            stateRingPaint.color = (stateColor and 0x00FFFFFF) or 0x66000000
            canvas.drawCircle(cx, cy, r + size * 0.036f, stateRingPaint)
        }

        // 2) 그라데이션 본체
        circlePaint.shader = LinearGradient(
            cx - r, cy - r, cx + r, cy + r,
            FloatingUiSpec.COL_INDIGO, FloatingUiSpec.COL_SKY, Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, r, circlePaint)
        circlePaint.shader = null

        // 3) 유리 같은 테두리와 위쪽 하이라이트
        rimPaint.strokeWidth = size * 0.022f
        canvas.drawCircle(cx, cy, r - rimPaint.strokeWidth / 2f, rimPaint)
        rimPaint.color = 0x33FFFFFF
        canvas.drawArc(
            RectF(cx - r * 0.86f, cy - r * 0.86f, cx + r * 0.86f, cy + r * 0.86f),
            205f, 130f, false, rimPaint
        )
        rimPaint.color = 0x59FFFFFF

        // 4) 가운데 흰 카드 + 文 | 가 (앱 아이콘과 같은 모티프)
        val cardW = size * 0.58f
        val cardH = size * 0.40f
        cardRect.set(cx - cardW / 2f, cy - cardH / 2f, cx + cardW / 2f, cy + cardH / 2f)
        canvas.drawRoundRect(cardRect, cardH * 0.36f, cardH * 0.36f, cardPaint)

        val glyphSize = cardH * 0.62f
        glyphPaint.textSize = glyphSize
        glyphPaint.color = FloatingUiSpec.COL_INDIGO
        canvas.drawText("文", cardRect.left + cardW * 0.28f, cy + glyphSize * 0.36f, glyphPaint)
        glyphPaint.color = FloatingUiSpec.COL_SKY
        canvas.drawText("가", cardRect.left + cardW * 0.72f, cy + glyphSize * 0.36f, glyphPaint)

        dividerPaint.strokeWidth = size * 0.008f
        canvas.drawLine(
            cx, cy - cardH * 0.26f, cx, cy + cardH * 0.26f, dividerPaint
        )

        // 5) 상태 배지
        val badgeR = size * 0.095f
        val bx = cx + r * 0.62f
        val by = cy - r * 0.62f
        badgeRingPaint.strokeWidth = size * 0.028f
        canvas.drawCircle(bx, by, badgeR + badgeRingPaint.strokeWidth * 0.5f, badgeRingPaint)
        badgePaint.color = FloatingUiSpec.badgeColor(state)
        canvas.drawCircle(bx, by, badgeR, badgePaint)

        // 6) 번역 중 회전 링
        if (state == FloatingUiSpec.BubbleState.WORKING) {
            spinnerPaint.strokeWidth = size * 0.045f
            val angle = (SystemClock.uptimeMillis() % 1100L) / 1100f * 360f
            val ringRect = RectF(cx - r, cy - r, cx + r, cy + r)
            canvas.drawArc(ringRect, angle, 96f, false, spinnerPaint)
            canvas.drawArc(ringRect, angle + 180f, 48f, false, spinnerPaint)
            // v1.33: 캡처 중 숨겨진 버튼(window INVISIBLE)까지 매 프레임 다시 그리지 않게 합니다.
            if (isAttachedToWindow && visibility == View.VISIBLE && windowVisibility == View.VISIBLE) {
                postInvalidateOnAnimation()
            }
        }

        // 7) 눌림/메뉴 열림 표시
        if (menuOpen || isPressed) {
            canvas.drawCircle(cx, cy, r, pressedPaint)
        }
    }

    override fun setPressed(pressed: Boolean) {
        super.setPressed(pressed)
        invalidate()
    }

    /**
     * v1.36: 접힌 가장자리 손잡이 — 화면 옆에 붙는 얇은 그라데이션 알약.
     * 화면 안쪽(왼쪽 가장자리면 `›`, 오른쪽 가장자리면 `‹`)을 향하는 화살표와 상태 점을 그립니다.
     */
    private fun drawCollapsedTab(canvas: Canvas, cx: Float, cy: Float) {
        val w = width.toFloat()
        val h = height.toFloat()
        val rect = RectF(0f, 0f, w, h)
        // 그림자
        circlePaint.shader = null
        circlePaint.color = 0x33000000
        canvas.drawRoundRect(RectF(1f, 2f, w + 1f, h + 2f), w * 0.5f, w * 0.5f, circlePaint)
        // 그라데이션 본체
        cardPaint.shader = LinearGradient(
            0f, 0f, w, h,
            FloatingUiSpec.COL_INDIGO, FloatingUiSpec.COL_SKY, Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(rect, w * 0.5f, w * 0.5f, cardPaint)
        cardPaint.shader = null
        // 안쪽 하이라이트 테두리
        rimPaint.strokeWidth = w * 0.06f
        canvas.drawRoundRect(
            RectF(1f, 1f, w - 1f, h - 1f), (w - 2f) * 0.5f, (w - 2f) * 0.5f, rimPaint
        )
        // 상태 점 (위쪽)
        badgePaint.color = FloatingUiSpec.badgeColor(state)
        canvas.drawCircle(cx, h * 0.2f, w * 0.13f, badgePaint)
        // 화살표(가운데 아래)
        val dir = if (dockRight) -1f else 1f
        val arrow = Path().apply {
            moveTo(cx - dir * w * 0.14f, cy - h * 0.02f)
            lineTo(cx + dir * w * 0.14f, cy + h * 0.09f)
            lineTo(cx - dir * w * 0.14f, cy + h * 0.20f)
        }
        spinnerPaint.strokeWidth = w * 0.11f
        canvas.drawPath(arrow, spinnerPaint)
        if (state == FloatingUiSpec.BubbleState.WORKING && isAttachedToWindow && windowVisibility == View.VISIBLE) {
            postInvalidateOnAnimation()
        }
    }
}

// -------------------------------------------------------------- menu icons

enum class MenuIconKind {
    FULL, AREA, TEXT, VIDEO, CLEAR, RECALL, HISTORY, COPY, PIN, SETTINGS, POWER, CLOSE,
    // v1.36: 지정 영역 자동 번역 · 읽어주기(TTS) · 단어장/메모 · 버블 접기
    CUSTOM_REGION, SPEAK, BOOK, COLLAPSE,
    // v1.43: 번역 상자 투명도 빠른 조절
    OPACITY
}

/** 메뉴 줄 앞에 놓는 작은 선 아이콘(이모지·기본 버튼 대신 직접 그립니다). */
class MenuIconView(context: Context) : View(context) {
    var kind: MenuIconKind = MenuIconKind.FULL
        set(value) {
            field = value
            invalidate()
        }
    var color: Int = FloatingUiSpec.COL_TEXT
        set(value) {
            field = value
            invalidate()
        }

    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glyph = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.DEFAULT_BOLD, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val s = minOf(width, height).toFloat()
        val cx = width / 2f
        val cy = height / 2f
        stroke.color = color
        stroke.strokeWidth = s * 0.09f
        fill.color = color
        when (kind) {
            MenuIconKind.FULL -> {
                val inset = s * 0.20f
                val arm = s * 0.14f
                val l = cx - s / 2 + inset
                val r = cx + s / 2 - inset
                val t = cy - s / 2 + inset
                val b = cy + s / 2 - inset
                canvas.drawLine(l, t, l + arm, t, stroke)
                canvas.drawLine(l, t, l, t + arm, stroke)
                canvas.drawLine(r, t, r - arm, t, stroke)
                canvas.drawLine(r, t, r, t + arm, stroke)
                canvas.drawLine(l, b, l + arm, b, stroke)
                canvas.drawLine(l, b, l, b - arm, stroke)
                canvas.drawLine(r, b, r - arm, b, stroke)
                canvas.drawLine(r, b, r, b - arm, stroke)
            }
            MenuIconKind.AREA -> {
                val inset = s * 0.18f
                canvas.drawRoundRect(
                    RectF(cx - s / 2 + inset, cy - s / 2 + inset, cx + s / 2 - inset, cy + s / 2 - inset),
                    s * 0.12f, s * 0.12f, stroke
                )
                val dot = s * 0.075f
                canvas.drawCircle(cx - s / 2 + inset, cy - s / 2 + inset, dot, fill)
                canvas.drawCircle(cx + s / 2 - inset, cy + s / 2 - inset, dot, fill)
            }
            MenuIconKind.TEXT -> {
                glyph.color = color
                glyph.textSize = s * 0.78f
                canvas.drawText("文", cx, cy + s * 0.28f, glyph)
            }
            MenuIconKind.VIDEO -> {
                // v1.34: 동그라미 안 재생 삼각형 — 동영상 자동 번역
                val r = s * 0.32f
                canvas.drawRoundRect(
                    RectF(cx - r * 1.16f, cy - r * 0.82f, cx + r * 1.16f, cy + r * 0.82f),
                    s * 0.14f, s * 0.14f, stroke
                )
                val path = Path().apply {
                    moveTo(cx - s * 0.09f, cy - s * 0.17f)
                    lineTo(cx - s * 0.09f, cy + s * 0.17f)
                    lineTo(cx + s * 0.19f, cy)
                    close()
                }
                canvas.drawPath(path, fill)
            }
            MenuIconKind.RECALL -> {
                // 시계를 거꾸로 도는 화살표: 방금 번역 다시 보기
                val rr = s * 0.30f
                canvas.drawArc(RectF(cx - rr, cy - rr, cx + rr, cy + rr), 40f, 280f, false, stroke)
                val tipX = cx + rr * 0.78f
                val tipY = cy - rr * 0.62f
                canvas.drawLine(tipX, tipY, tipX - s * 0.16f, tipY, stroke)
                canvas.drawLine(tipX, tipY, tipX, tipY + s * 0.16f, stroke)
                canvas.drawLine(cx, cy, cx, cy - s * 0.16f, stroke)
                canvas.drawLine(cx, cy, cx + s * 0.13f, cy, stroke)
            }
            MenuIconKind.HISTORY -> {
                // 점 세 개 + 가로줄: 최근 번역 기록
                for (i in 0 until 3) {
                    val y = cy - s * 0.26f + i * s * 0.26f
                    canvas.drawCircle(cx - s * 0.30f, y, s * 0.055f, fill)
                    canvas.drawLine(cx - s * 0.15f, y, cx + s * 0.32f, y, stroke)
                }
            }
            MenuIconKind.COPY -> {
                // 겹친 종이 두 장: 복사
                val w = s * 0.34f
                val h = s * 0.40f
                canvas.drawRoundRect(
                    RectF(cx - w * 0.95f, cy - h * 0.78f, cx + w * 0.35f, cy + h * 0.55f),
                    s * 0.07f, s * 0.07f, stroke
                )
                canvas.drawRoundRect(
                    RectF(cx - w * 0.35f, cy - h * 0.45f, cx + w * 0.95f, cy + h * 0.88f),
                    s * 0.07f, s * 0.07f, stroke
                )
            }
            MenuIconKind.PIN -> {
                canvas.save()
                canvas.rotate(35f, cx, cy)
                canvas.drawRoundRect(
                    RectF(cx - s * 0.13f, cy - s * 0.34f, cx + s * 0.13f, cy + s * 0.16f),
                    s * 0.13f, s * 0.13f, stroke
                )
                canvas.drawLine(cx, cy + s * 0.16f, cx, cy + s * 0.36f, stroke)
                canvas.restore()
            }
            MenuIconKind.CLEAR -> {
                canvas.save()
                canvas.rotate(-35f, cx, cy)
                canvas.drawRoundRect(
                    RectF(cx - s * 0.26f, cy - s * 0.13f, cx + s * 0.26f, cy + s * 0.13f),
                    s * 0.10f, s * 0.10f, stroke
                )
                canvas.restore()
                canvas.drawLine(cx - s * 0.34f, cy + s * 0.30f, cx + s * 0.34f, cy + s * 0.30f, stroke)
            }
            MenuIconKind.SETTINGS -> {
                canvas.drawCircle(cx, cy, s * 0.16f, stroke)
                for (i in 0 until 6) {
                    val a = Math.toRadians((i * 60).toDouble())
                    val inner = s * 0.27f
                    val outer = s * 0.36f
                    canvas.drawLine(
                        cx + (Math.cos(a) * inner).toFloat(),
                        cy + (Math.sin(a) * inner).toFloat(),
                        cx + (Math.cos(a) * outer).toFloat(),
                        cy + (Math.sin(a) * outer).toFloat(),
                        stroke
                    )
                }
            }
            MenuIconKind.POWER -> {
                val rr = s * 0.30f
                canvas.drawArc(
                    RectF(cx - rr, cy - rr, cx + rr, cy + rr), -60f, 300f, false, stroke
                )
                canvas.drawLine(cx, cy - s * 0.42f, cx, cy - s * 0.04f, stroke)
            }
            MenuIconKind.CLOSE -> {
                val d = s * 0.24f
                canvas.drawLine(cx - d, cy - d, cx + d, cy + d, stroke)
                canvas.drawLine(cx + d, cy - d, cx - d, cy + d, stroke)
            }
            MenuIconKind.CUSTOM_REGION -> {
                // v1.36: 점선 느낌의 네모 + 안쪽 십자(지정 영역 자동 번역)
                val inset = s * 0.17f
                val l = cx - s / 2 + inset
                val r = cx + s / 2 - inset
                val t = cy - s / 2 + inset
                val b = cy + s / 2 - inset
                val corner = s * 0.16f
                val dash = stroke.apply { pathEffect = DashPathEffect(floatArrayOf(s * 0.10f, s * 0.08f), 0f) }
                canvas.drawRoundRect(RectF(l, t, r, b), corner, corner, dash)
                dash.pathEffect = null
                canvas.drawLine(cx, cy - s * 0.12f, cx, cy + s * 0.12f, stroke)
                canvas.drawLine(cx - s * 0.12f, cy, cx + s * 0.12f, cy, stroke)
            }
            MenuIconKind.SPEAK -> {
                // v1.36: 스피커 + 소리 파동(번역 읽어주기)
                val left = cx - s * 0.30f
                val box = Path().apply {
                    moveTo(left, cy - s * 0.09f)
                    lineTo(cx - s * 0.12f, cy - s * 0.09f)
                    lineTo(cx + s * 0.04f, cy - s * 0.24f)
                    lineTo(cx + s * 0.04f, cy + s * 0.24f)
                    lineTo(cx - s * 0.12f, cy + s * 0.09f)
                    lineTo(left, cy + s * 0.09f)
                    close()
                }
                canvas.drawPath(box, stroke)
                val rr = s * 0.12f
                canvas.drawArc(
                    RectF(cx + s * 0.02f - rr, cy - rr, cx + s * 0.02f + rr, cy + rr),
                    -55f, 110f, false, stroke
                )
                val rr2 = s * 0.24f
                canvas.drawArc(
                    RectF(cx - s * 0.02f - rr2 + s * 0.12f, cy - rr2, cx - s * 0.02f + rr2 + s * 0.12f, cy + rr2),
                    -55f, 110f, false, stroke
                )
            }
            MenuIconKind.BOOK -> {
                // v1.36: 펼친 책 두 쪽(단어장·메모)
                val w = s * 0.30f
                val h = s * 0.36f
                canvas.drawRoundRect(
                    RectF(cx - w, cy - h * 0.5f, cx - s * 0.03f, cy + h * 0.6f),
                    s * 0.05f, s * 0.05f, stroke
                )
                canvas.drawRoundRect(
                    RectF(cx + s * 0.03f, cy - h * 0.5f, cx + w, cy + h * 0.6f),
                    s * 0.05f, s * 0.05f, stroke
                )
                canvas.drawLine(cx, cy - h * 0.56f, cx, cy + h * 0.68f, stroke)
            }
            MenuIconKind.COLLAPSE -> {
                // v1.36: 옆 가장자리로 접기 — 세로 막대 + 안쪽을 향하는 화살표
                canvas.drawLine(cx - s * 0.30f, cy - s * 0.30f, cx - s * 0.30f, cy + s * 0.30f, stroke)
                val arrow = Path().apply {
                    moveTo(cx + s * 0.20f, cy - s * 0.18f)
                    lineTo(cx - s * 0.06f, cy)
                    lineTo(cx + s * 0.20f, cy + s * 0.18f)
                }
                canvas.drawPath(arrow, stroke)
            }
            MenuIconKind.OPACITY -> {
                // v1.43: 반투명 — 원 테두리 안에서 왼쪽 절반만 채운 모양
                val rr = s * 0.30f
                canvas.drawCircle(cx, cy, rr, stroke)
                val half = Path().apply {
                    moveTo(cx, cy - rr)
                    arcTo(RectF(cx - rr, cy - rr, cx + rr, cy + rr), -90f, -180f, false)
                    close()
                }
                canvas.drawPath(half, fill)
            }
        }
    }
}
