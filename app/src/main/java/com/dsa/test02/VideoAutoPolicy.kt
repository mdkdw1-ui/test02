package com.dsa.test02

/**
 * v1.34: 동영상 재생 중 화면·자막을 일정 주기로 자동 번역하는 모드의 순수 규칙.
 *
 * 동작 요약:
 * - 동영상 자동 모드를 켜면 [INTERVAL_MS] 마다 화면 한 장을 읽어 OCR(영·중·일 자동 감지) 후,
 *   읽은 글자가 직전에 번역한 자막과 **같으면** 다시 번역하지 않습니다([normalizeText], [signature]).
 * - 기본 영역은 `전체 화면`(동영상 속 간판·자막 모두)이고, 원하면 `하단 자막 영역`(화면 아래 42%)만
 *   읽어 더 가볍고 빠르게 할 수 있습니다([cropRect]).
 * - 새 자막이 들어오면 세대 번호([VideoSubtitleTracker.lastGeneration])가 올라가고,
 *   늦게 끝난 옛 자막 번역은 서비스가 세대 비교로 버립니다.
 * - 자막이 사라진 화면이 [EMPTY_CLEAR_FRAMES] 번 이어지면 오버레이를 지웁니다([VideoSubtitleTracker.onOcr]).
 *
 * Android 클래스에 기대지 않는 순수 코틀린이라 JVM 단위 테스트([V134LogicTest])로 검증합니다.
 */
object VideoAutoPolicy {
    const val AREA_FULL = "full"
    const val AREA_SUBTITLE = "subtitle"
    val areaModes: List<String> = listOf(AREA_FULL, AREA_SUBTITLE)

    /** 기본 영역: 전체 화면(동영상 속 화면 글자와 자막을 모두 놓치지 않도록). */
    const val DEFAULT_AREA = AREA_FULL

    /** 자동 캡처 주기(ms). */
    const val INTERVAL_MS = 700L

    /** 하단 자막 영역의 높이 비율(화면 아래쪽 42%). */
    const val SUBTITLE_BOTTOM_RATIO = 0.42f

    /** OCR 결과가 비어 있는 프레임이 이만큼 이어지면 이전 번역 상자를 지웁니다. */
    const val EMPTY_CLEAR_FRAMES = 2

    /** 동영상 모드 첫 캡처까지 여유(켜짐 안내를 읽을 시간). */
    const val START_DELAY_MS = 900L

    /** OCR 콜백이 끝내 오지 않을 때 동영상 주기를 풀어 주는 제한(ms). */
    const val OCR_TIMEOUT_MS = 8_000L

    fun normalizeArea(mode: String?): String {
        val value = mode?.trim()?.lowercase()
        return if (value == AREA_SUBTITLE) AREA_SUBTITLE else AREA_FULL
    }

    /** 화면 좌표 상자(Android Rect 없이 계산하기 위한 값). */
    data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val width: Int get() = right - left
        val height: Int get() = bottom - top
    }

    /**
     * 잘라서 읽을 영역. 전체 화면이면 null(자르지 않음).
     * 하단 자막 영역이면 화면 아래 [SUBTITLE_BOTTOM_RATIO] 만큼(최소 1px).
     */
    fun cropRect(areaMode: String, width: Int, height: Int): Box? {
        if (normalizeArea(areaMode) != AREA_SUBTITLE) return null
        if (width <= 0 || height <= 0) return null
        // 부동소수점 곱(2400×0.42f=1007.99997)이 1px 모자라지 않게 반올림합니다.
        val keep = (height * SUBTITLE_BOTTOM_RATIO + 0.5f).toInt().coerceIn(1, height)
        return Box(0, height - keep, width, height)
    }

    /** 비교용 글자: 소문자로 바꾸고 글자·숫자만 남깁니다(공백·문장부호·줄바꿈 무시). */
    fun normalizeText(text: String): String {
        val builder = StringBuilder(text.length)
        for (ch in text) {
            when {
                ch.isLetterOrDigit() -> builder.append(ch.lowercaseChar())
                else -> {}
            }
        }
        return builder.toString()
    }

    data class TextLine(val text: String, val left: Int, val top: Int)

    /**
     * OCR이 읽은 줄들을 위→아래, 왼→오른쪽으로 정렬해 하나의 지문 문자열로 만듭니다.
     * 같은 자막이 배경 움직임 때문에 미세하게 흔들려도 같은 지문이 나오도록 글자만 비교합니다.
     */
    fun signature(lines: List<TextLine>): String {
        if (lines.isEmpty()) return ""
        return lines.sortedWith(compareBy({ it.top }, { it.left }))
            .map { normalizeText(it.text) }
            .filter { it.isNotEmpty() }
            .joinToString("|")
    }

    /** 새 지문이 비어 있지 않고 직전 지문과 다를 때만 번역합니다. */
    fun hasChanged(previous: String, current: String): Boolean =
        current.isNotEmpty() && current != previous

    /**
     * 동영상 모드 프레임 대기 규칙.
     * 동영상은 프레임이 계속 오므로 일반 캡처(900ms×3)보다 짧게 기다리고 빨리 다음 주기로 넘어갑니다.
     * 일시정지된 동영상은 강제 리프레시(1×1 투명 창)로 한 장을 만들어 냅니다.
     */
    fun framePolicy(): FrameCapturePolicy = FrameCapturePolicy(
        attempts = 2,
        firstTimeoutMs = 260L,
        freshReaderTimeoutMs = 900L,
        retryTimeoutMs = 220L,
        maxAcquireRetries = 2,
        acquireRetryDelayMs = 15L
    )
}

/**
 * 동영상 자동 번역의 자막 변화·세대 번호를 관리하는 작은 상태 기계.
 *
 * 호출 순서: [reset] → ([onOcr] 반복). [onOcr] 결과
 * - `TRANSLATE`: 새 자막 → [lastGeneration]이 1 올라가고 그 번호로 번역을 요청합니다.
 * - `UNCHANGED`: 같은 자막(배경만 움직임) → 재번역·재렌더링을 건너뜁니다.
 * - `IGNORE_EMPTY`: 글자가 안 읽힌 첫 프레임 → 이전 번역을 그대로 둡니다.
 * - `CLEAR`: 빈 프레임이 연속으로 이어짐 → 자막이 사라진 것이라 상자를 지우고 지문을 비웁니다.
 */
class VideoSubtitleTracker(private val emptyFramesToClear: Int = VideoAutoPolicy.EMPTY_CLEAR_FRAMES) {
    enum class Decision { TRANSLATE, UNCHANGED, IGNORE_EMPTY, CLEAR }

    var lastSignature: String = ""
        private set
    var lastGeneration: Long = 0L
        private set
    private var emptyStreak = 0

    fun onOcr(signature: String): Decision {
        if (signature.isEmpty()) {
            emptyStreak++
            if (lastSignature.isNotEmpty() && emptyStreak >= emptyFramesToClear) {
                lastSignature = ""
                emptyStreak = 0
                return Decision.CLEAR
            }
            return Decision.IGNORE_EMPTY
        }
        emptyStreak = 0
        if (signature == lastSignature) return Decision.UNCHANGED
        lastSignature = signature
        lastGeneration++
        return Decision.TRANSLATE
    }

    fun reset() {
        lastSignature = ""
        lastGeneration = 0L
        emptyStreak = 0
    }
}
