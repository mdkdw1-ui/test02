package com.dsa.test02

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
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
    const val VERSION_NAME = "1.32"
    const val VERSION_CODE = 132
    const val NOTIFICATION_TITLE = NAME
    const val NOTIFICATION_TEXT = "플로팅 버튼을 눌러 화면을 번역하세요"
    const val NOTIFICATION_CHANNEL = "화면 번역 실행 중"
    const val HEADER_TITLE = NAME
    const val HEADER_SUBTITLE = "화면 글자 인식 + 자동 번역"

    /** 메인 화면 제목: `My 화면번역 v1.32` */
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

    const val MENU_WIDTH_DP = 210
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

    private fun startSpin() {
        postInvalidateOnAnimation()
    }

    private fun stopSpin() {
        invalidate()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val size = minOf(width, height).toFloat()
        if (size <= 0f) return
        val cx = width / 2f
        val cy = height / 2f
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
            postInvalidateOnAnimation()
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
}

// -------------------------------------------------------------- menu icons

enum class MenuIconKind { FULL, AREA, TEXT, CLEAR, RECALL, HISTORY, COPY, PIN, SETTINGS, POWER, CLOSE }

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
        }
    }
}
