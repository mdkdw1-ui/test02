package com.dsa.test02

import kotlin.math.max
import kotlin.math.min

/**
 * 화면 좌표 사각형(픽셀). 단위 테스트에서 `android.graphics.Rect` 없이 계산하려고 둡니다.
 */
data class ScreenBox(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top

    fun contains(x: Float, y: Float, paddingPx: Int = 0): Boolean =
        x >= left - paddingPx && x <= right + paddingPx &&
            y >= top - paddingPx && y <= bottom + paddingPx

    fun inset(dx: Int, dy: Int): ScreenBox =
        ScreenBox(left + dx, top + dy, right - dx, bottom - dy)

    fun clampTo(width: Int, height: Int): ScreenBox {
        val l = left.coerceIn(0, max(0, width - 1))
        val t = top.coerceIn(0, max(0, height - 1))
        val r = right.coerceIn(l + 1, max(l + 1, width))
        val b = bottom.coerceIn(t + 1, max(t + 1, height))
        return ScreenBox(l, t, r, b)
    }
}

/**
 * v1.26: 번역 카드(원문 위치 표시)를 눌렀을 때의 동작.
 *
 * v1.25의 번역 상자는 창 전체가 `FLAG_NOT_TOUCHABLE` 이라 카드를 눌러도 아무 일이
 * 없었습니다. v1.26은 카드 자리마다 **그 카드 크기만 한 투명한 터치 창**을 얹어
 * - 한 번 탭 = 번역문 복사
 * - 길게 누르기 = 원문 복사
 * - 짧은 토스트("번역문을 복사했습니다 · 2줄")
 * 를 제공합니다. 창 전체를 터치 가능하게 만들면 아래 앱을 조작할 수 없으므로,
 * 터치 영역을 카드로만 좁히는 방식입니다.
 *
 * Android 클래스에 기대지 않는 순수 코틀린이라 JVM 단위 테스트로 검증합니다.
 */
object BlockTapSpec {
    /** 길게 누르기로 인정하는 시간(ms). */
    const val LONG_PRESS_MS = 450L

    /** 탭/길게 누르기를 가르는 손가락 이동 허용치(px). */
    const val TOUCH_SLOP_PX = 24

    /** 한 번에 얹는 터치 창 최대 개수(창이 너무 많으면 시스템이 느려집니다). */
    const val MAX_LAYERS = 24

    /** 이보다 작은 카드는 터치 창을 만들지 않습니다. */
    const val MIN_LAYER_SIZE_PX = 24

    /** 카드 목록에서 터치 창을 얹을 사각형만 골라 냅니다(화면 안으로 자르고 겹침 제거). */
    fun planLayers(boxes: List<ScreenBox>, screenWidth: Int, screenHeight: Int): List<ScreenBox> {
        val out = ArrayList<ScreenBox>(boxes.size)
        for (box in boxes) {
            val clamped = box.clampTo(screenWidth, screenHeight)
            if (clamped.width < MIN_LAYER_SIZE_PX || clamped.height < MIN_LAYER_SIZE_PX) continue
            if (out.any { it == clamped }) continue
            out.add(clamped)
            if (out.size >= MAX_LAYERS) break
        }
        return out
    }

    /** 터치 지점이 들어 있는 카드의 인덱스(없으면 -1). 겹치면 가장 작은 카드를 고릅니다. */
    fun indexAt(boxes: List<ScreenBox>, x: Float, y: Float, paddingPx: Int = 0): Int {
        var best = -1
        var bestArea = Int.MAX_VALUE
        for (index in boxes.indices) {
            val box = boxes[index]
            if (!box.contains(x, y, paddingPx)) continue
            val area = box.width * box.height
            if (area < bestArea) {
                bestArea = area
                best = index
            }
        }
        return best
    }

    /** 손가락이 [TOUCH_SLOP_PX] 넘게 움직였는지(그러면 탭 아님). */
    fun moved(downX: Float, downY: Float, x: Float, y: Float): Boolean =
        kotlin.math.abs(x - downX) > TOUCH_SLOP_PX || kotlin.math.abs(y - downY) > TOUCH_SLOP_PX

    /** 손을 뗀 시각으로 탭/길게 누르기를 가릅니다. */
    fun isLongPress(downAtMs: Long, upAtMs: Long, longPressMs: Long = LONG_PRESS_MS): Boolean =
        upAtMs - downAtMs >= longPressMs

    /** 탭 결과 토스트 문구. */
    fun copyMessage(isBlocks: Boolean, lines: Int, original: Boolean): String {
        val what = if (original) "원문" else "번역문"
        return if (isBlocks && lines > 0) "${what}을 복사했습니다 · ${lines}줄" else "${what}을 복사했습니다"
    }

    /** 카드 목록에서 복사할 문자열을 만듭니다(줄바꿈으로 잇기). */
    fun joinBlocks(blocks: List<TranslatedBlock>, original: Boolean): String =
        blocks.joinToString("\n") { if (original) it.original else it.translated }
}

/**
 * v1.41: 번역 블록 탭 제스처 가드(순수 Kotlin 상태 기계).
 *
 * `ACTION_DOWN` 시점에 오버레이·히트 영역을 먼저 지워 버리면 뒤이어 오는 `ACTION_UP`
 * 탭(원문 토글·복사·확대)이 씹힙니다. 이 상태 기계는
 * - `onDown`에서 누름 상태만 기록하고 **아무것도 지우지 않습니다**.
 * - `onUp`에서 짧은 탭과 길게 누르기를 구분해 [Action]을 돌려줍니다.
 * - 손가락이 [BlockTapSpec.TOUCH_SLOP_PX] 넘게 움직였거나 취소되면 탭을 발동하지 않습니다.
 * - [isPending]이 true인 동안은 아직 `ACTION_UP`을 기다리는 중이므로 호출 쪽이 이 창을
 *   지우지 않도록 판단할 수 있습니다.
 *
 * Android 클래스에 기대지 않아 JVM 단위 테스트([V141LogicTest])로 검증합니다.
 */
class BlockTapGuard(
    private val longPressMs: Long = BlockTapSpec.LONG_PRESS_MS
) {
    enum class Action { NONE, TAP, LONG_PRESS }

    var pressed: Boolean = false
        private set

    private var downAtMs: Long = 0L
    private var downX: Float = 0f
    private var downY: Float = 0f
    private var moved: Boolean = false
    private var consumed: Boolean = false

    /** `ACTION_DOWN` — 누름 상태를 기록할 뿐 히트 영역·오버레이를 지우지 않습니다. */
    fun onDown(atMs: Long, x: Float, y: Float) {
        pressed = true
        downAtMs = atMs
        downX = x
        downY = y
        moved = false
        consumed = false
    }

    /** `ACTION_MOVE` — 탭 허용치를 넘으면 드래그로 표시합니다. */
    fun onMove(x: Float, y: Float) {
        if (!pressed) return
        if (BlockTapSpec.moved(downX, downY, x, y)) moved = true
    }

    /** `ACTION_UP` — 짧은 탭이면 [Action.TAP], 길게 누르기면 [Action.LONG_PRESS]를 돌려줍니다. */
    fun onUp(atMs: Long, x: Float, y: Float): Action {
        if (!pressed) return Action.NONE
        pressed = false
        if (consumed || moved || BlockTapSpec.moved(downX, downY, x, y)) return Action.NONE
        consumed = true
        return if (BlockTapSpec.isLongPress(downAtMs, atMs, longPressMs)) Action.LONG_PRESS else Action.TAP
    }

    /** `ACTION_CANCEL` — 탭을 버립니다. */
    fun onCancel() {
        pressed = false
        moved = false
    }

    /** 아직 손을 떼지 않아 `ACTION_UP`을 기다리는 중인지(이 창을 지우면 탭이 씹힘). */
    fun isPending(): Boolean = pressed

    fun reset() {
        pressed = false
        moved = false
        consumed = false
    }
}

/**
 * v1.26: 결과 창에서 원문 ↔ 번역문을 오가기 위한 상태.
 *
 * 전체 번역 결과 창은 번역문만 보여 주었습니다. v1.26은 OCR 원문을 함께 기억해
 * "원문 보기" 버튼으로 바로 전환합니다(원문을 확인하거나 복사할 때 유용).
 *
 * Android 클래스에 기대지 않는 순수 코틀린이라 JVM 단위 테스트로 검증합니다.
 */
class ResultViewState(
    private val original: String?,
    private val translated: String
) {
    var showingOriginal: Boolean = false
        private set

    val canToggle: Boolean
        get() = !original.isNullOrBlank() && original.trim() != translated.trim()

    fun currentText(): String =
        if (showingOriginal) original.orEmpty() else translated

    /** 전환했다면 true. 전환할 원문이 없으면 false. */
    fun toggle(): Boolean {
        if (!canToggle) return false
        showingOriginal = !showingOriginal
        return true
    }

    /** 전환 버튼 이름. */
    fun toggleLabel(): String = if (showingOriginal) "번역 보기" else "원문 보기"

    /** 결과 창 머리글. */
    fun header(): String = if (showingOriginal) "원문 (OCR)" else "번역 결과"

    /** 복사할 때 파일 이름·클립보드 라벨에 쓸 이름. */
    fun copyLabel(): String = if (showingOriginal) "원문" else "번역"
}

/**
 * v1.26: 번역 결과가 비었을 때의 안내 문구(네트워크 실패 / 글자 없음 구분).
 */
object TranslateOutcome {
    fun blocksMessage(translatedBlocks: Int, failures: Int): String = when {
        translatedBlocks > 0 -> ""
        failures > 0 -> "번역 서버에 연결하지 못했습니다 · 잠시 뒤 다시 시도해 주세요"
        else -> "글자를 찾지 못했습니다 · 번역할 화면으로 이동해 다시 시도해 주세요"
    }

    fun textMessage(translated: String, original: String): String = when {
        translated.isNotBlank() && original.isNotBlank() && translated.contains("번역 서버 연결 실패") ->
            "번역 서버 연결 실패 · 원문만 표시합니다"
        translated.isBlank() -> "글자를 찾지 못했습니다"
        else -> ""
    }

    /** 부분 성공(일부 줄만 번역됨) 안내. */
    fun partialNote(failures: Int, total: Int): String =
        if (failures in 1 until total) "${total}줄 중 ${total - failures}줄 번역" else ""
}
