package com.dsa.test02

import java.text.Normalizer

/**
 * 동영상 재생 중 화면·자막을 일정 주기로 자동 번역하는 모드의 순수 규칙(v1.34 → v1.35 속도 개선).
 *
 * 동작 요약:
 * - 동영상 자동 모드를 켜면 [INTERVAL_MS] 마다 화면 한 장을 읽어 OCR(영·중·일 자동 감지) 후,
 *   읽은 글자가 직전에 번역한 자막과 **같으면** 다시 번역하지 않습니다([normalizeText], [signature]).
 * - v1.35: 기본 영역을 `하단 자막 영역`(화면 아래 42%)으로 두어 OCR 픽셀량을 절반 이하로 줄입니다.
 *   동영상 속 간판·메시지까지 읽고 싶으면 설정에서 `전체 화면`을 고를 수 있습니다([cropRect]).
 * - v1.35: 폴링 주기를 700ms → [INTERVAL_MS](300ms)로 줄이고, 매 주기 OCR 전에
 *   자막 영역의 초경량 밝기 변화를 먼저 봅니다([SubtitleChangeDetector]).
 * - v1.35: 동영상 OCR은 한국어 인식기를 빼고 중국어·일본어·라틴 3종만 쓰며,
 *   직전에 성공한 인식기 하나만 먼저 돌리는 Sticky 전략([StickyOcrPolicy])을 씁니다.
 * - 새 자막이 들어오면 세대 번호([VideoSubtitleTracker.lastGeneration])가 올라가고,
 *   늦게 끝난 옛 자막 번역은 서비스가 세대 비교로 버립니다.
 * - 자막이 사라진 화면이 [EMPTY_CLEAR_FRAMES] 번 이어지면 오버레이를 지웁니다([VideoSubtitleTracker.onOcr]).
 * - v1.42: 같은 자막인데 OCR이 공백·문장부호·깨진 말줄임·1~2글자 오인식으로 매 프레임 조금씩
 *   다르게 읽는 흔들림은 [SubtitleMatchPolicy] 로 "같은 자막"으로 묶어 재번역·오버레이 교체를 막습니다.
 *
 * Android 클래스에 기대지 않는 순수 코틀린이라 JVM 단위 테스트([V134LogicTest], [V135LogicTest])로 검증합니다.
 */
object VideoAutoPolicy {
    const val AREA_FULL = "full"
    const val AREA_SUBTITLE = "subtitle"
    /** v1.36: 사용자가 화면에서 드래그해 지정한 네모 영역만 자동 감시합니다. */
    const val AREA_CUSTOM = "custom"
    /** 설정 화면 드롭다운에 보이는 두 선택지(전체 화면 / 하단 자막 42%). 지정 영역은 플로팅 메뉴에서 고릅니다. */
    val areaModes: List<String> = listOf(AREA_FULL, AREA_SUBTITLE)

    /** v1.35 기본 영역: 하단 자막 영역(화면 아래 42%). OCR 픽셀량을 절반 이하로 줄여 반응이 빠릅니다. */
    const val DEFAULT_AREA = AREA_SUBTITLE

    /** v1.35 자동 캡처 주기(ms). v1.34의 700ms에서 300ms로 단축합니다. */
    const val INTERVAL_MS = 650L

    /** 오버레이를 숨긴 뒤 SurfaceFlinger가 숨겨진 프레임을 합성할 최소 대기 시간(ms). */
    const val HIDE_SETTLE_MS = 50L

    /** 번역 상자가 이미 떠 있을 때의 확인 주기(ms). 깜빡임을 크게 줄입니다. (숨김 폴백 모드) */
    const val SHOWN_INTERVAL_MS = 850L

    /**
     * v1.40: 오버레이를 캡처에서 제외(SKIP_SCREENSHOT)할 수 있는 기기에서의 확인 주기(ms).
     * 상자를 한 번도 숨기지 않으므로 깜박임이 없고, 자막 반응만 0.3초로 빠르게 유지합니다.
     */
    const val EXCLUDE_INTERVAL_MS = 300L

    /** v1.40: 캡처 제외 확인용 탐침 창 조각의 한 변(px). 창은 가로 `EXCLUDE_PROBE_SIZE_PX*2` × 세로 `EXCLUDE_PROBE_SIZE_PX`. */
    const val EXCLUDE_PROBE_SIZE_PX = 12

    /** v1.40: 탐침 창을 붙인 뒤 캡처 제외 트랜잭션·서피스가 반영될 때까지 기다리는 시간(ms). */
    const val EXCLUDE_PROBE_START_MS = 220L

    /** v1.40: 탐침 프레임을 확인하는 간격(ms). */
    const val EXCLUDE_PROBE_POLL_MS = 24L

    /** v1.40: 탐침 프레임 확인 최대 횟수(약 0.8초). */
    const val EXCLUDE_PROBE_POLLS = 32

    /** v1.40: 탐침 판정 뒤 첫 동영상 주기까지의 지연(ms). */
    const val EXCLUDE_PROBE_NEXT_MS = 40L

    /** v1.40: 캡처 제외 모드에서 프레임 크기가 화면과 다를 때(회전 직후) 다시 꺼내기 전 지연(ms). */
    const val EXCLUDE_RETRY_MS = 32L

    /** v1.40: 캡처 제외 모드에서 크기가 다른 옛 프레임을 버리고 다시 꺼내는 최대 횟수. */
    const val EXCLUDE_MAX_RETRIES = 2

    /** 하단 자막 영역의 높이 비율(화면 아래쪽 42%). */
    const val SUBTITLE_BOTTOM_RATIO = 0.42f

    /** OCR 결과가 비어 있는 프레임이 이만큼 이어지면 이전 번역 상자를 지웁니다. */
    const val EMPTY_CLEAR_FRAMES = 2

    /** 동영상 모드 첫 캡처까지 여유(켜짐 안내를 읽을 시간). */
    const val START_DELAY_MS = 900L

    /** OCR 콜백이 끝내 오지 않을 때 동영상 주기를 풀어 주는 제한(ms). */
    const val OCR_TIMEOUT_MS = 8_000L

    /**
     * v1.35: 동영상 자막 OCR에 쓰는 인식기 3종(한국어 인식기는 제외 — 영상 자막은 영·중·일).
     */
    val VIDEO_OCR_KINDS: List<LanguageCatalog.OcrKind> = listOf(
        LanguageCatalog.OcrKind.CHINESE,
        LanguageCatalog.OcrKind.JAPANESE,
        LanguageCatalog.OcrKind.LATIN
    )

    /** v1.35: Sticky 인식기가 이 횟수만큼 연달아 성공하면 다음 회차는 3종 모두 확인합니다. */
    const val STICKY_PROBE_EVERY = 6

    /**
     * 저장값이 없거나 알 수 없는 값이면 v1.35 기본값(하단 자막 영역)으로 읽습니다.
     * v1.36: 사용자가 드래그해 지정한 영역([AREA_CUSTOM])은 그대로 유지합니다.
     */
    fun normalizeArea(mode: String?): String {
        val value = mode?.trim()?.lowercase()
        return when (value) {
            AREA_FULL -> AREA_FULL
            AREA_CUSTOM -> AREA_CUSTOM
            else -> DEFAULT_AREA
        }
    }

    fun areaOrDefault(mode: String?): String = normalizeArea(mode)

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

    /**
     * 비교용 글자: 유니코드 호환 정규화(NFKC)로 전각/반각·호환 문자를 통일하고 소문자로 바꾼 뒤
     * 글자·숫자만 남깁니다(공백·문장부호·줄바꿈 무시).
     *
     * v1.42: OCR이 말줄임(`…`, `...`)을 길게 늘인 소리표(`ーーー`)로 읽는 흔들림은 비교에서 지웁니다.
     * 두 번 이상 연속된 `ー` 는 떼어 내고, 한 번만 나오는 `ー`(`コーヒー`)는 그대로 둡니다.
     */
    fun normalizeText(text: String): String {
        val folded = runCatching { Normalizer.normalize(text, Normalizer.Form.NFKC) }.getOrDefault(text)
        val builder = StringBuilder(folded.length)
        var prolongedRun = 0
        for (ch in folded) {
            if (ch == 'ー') {
                prolongedRun++
                continue
            }
            if (prolongedRun == 1) builder.append('ー')
            prolongedRun = 0
            when {
                ch.isLetterOrDigit() -> builder.append(ch.lowercaseChar())
                else -> {}
            }
        }
        if (prolongedRun == 1) builder.append('ー')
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

    /**
     * 새 지문이 비어 있지 않고 직전 지문과 다를 때만 번역합니다.
     * v1.42: 문자 하나까지 같은지가 아니라 [SubtitleMatchPolicy.isSameSubtitle] 로 본질적으로
     * 같은 자막(OCR 흔들림 포함)인지 봅니다.
     */
    fun hasChanged(previous: String, current: String): Boolean =
        current.isNotEmpty() && !SubtitleMatchPolicy.isSameSubtitle(previous, current)

    /**
     * 동영상 모드 프레임 대기 규칙.
     * 동영상은 프레임이 계속 오므로 일반 캡처(900ms×3)보다 짧게 기다리고 빨리 다음 주기로 넘어갑니다.
     * 일시정지된 동영상은 강제 리프레시(1×1 투명 창)로 한 장을 만들어 냅니다.
     */
    fun framePolicy(): FrameCapturePolicy = FrameCapturePolicy(
        attempts = 2,
        // v1.35: 동영상은 프레임이 계속 흐르므로 대기·재시도 제한을 더 짧게 잡습니다.
        firstTimeoutMs = 160L,
        freshReaderTimeoutMs = 600L,
        retryTimeoutMs = 120L,
        maxAcquireRetries = 2,
        acquireRetryDelayMs = 8L,
        // 재생 중 동영상은 다음 프레임이 곧 오므로 1×1 리프레시 창은 40ms 뒤에만 붙입니다.
        refreshDelayMs = 120L
    )
}

/**
 * 동영상 자동 번역의 자막 변화·세대 번호를 관리하는 작은 상태 기계.
 *
 * 호출 순서: [reset] → ([onOcr] 반복). [onOcr] 결과
 * - `TRANSLATE`: 새 자막 → [lastGeneration]이 1 올라가고 그 번호로 번역을 요청합니다.
 * - `UNCHANGED`: 같은 자막(배경만 움직임, 또는 v1.42 OCR 문자 흔들림) → 재번역·재렌더링을 건너뜁니다.
 * - `IGNORE_EMPTY`: 글자가 안 읽힌 첫 프레임 → 이전 번역을 그대로 둡니다.
 * - `CLEAR`: 빈 프레임이 연속으로 이어짐 → 자막이 사라진 것이라 상자를 지우고 지문을 비웁니다.
 *
 * v1.42: `UNCHANGED` 판정은 문자 하나까지 같은지가 아니라 [SubtitleMatchPolicy.isSameSubtitle] 로
 * 본질적으로 같은 자막인지 봅니다. 기준 지문([lastSignature])은 마지막으로 **번역한** 자막의
 * 원래 지문을 그대로 둬, 흔들림이 쌓여 다른 대사로 둔갑하지 않게 합니다.
 */
class VideoSubtitleTracker(private val emptyFramesToClear: Int = VideoAutoPolicy.EMPTY_CLEAR_FRAMES) {
    enum class Decision { TRANSLATE, UNCHANGED, IGNORE_EMPTY, CLEAR }

    var lastSignature: String = ""
        private set
    var lastGeneration: Long = 0L
        private set
    private var emptyStreak = 0

    /** v1.42: 같은 자막의 OCR 흔들림이라며 재번역을 건너뛴 횟수(진단·테스트용). */
    var suppressedJitterRuns: Int = 0
        private set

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
        if (SubtitleMatchPolicy.isSameSubtitle(lastSignature, signature)) {
            // 본질적으로 같은 자막(OCR 흔들림) → 재번역·오버레이 교체 없이 기존 번역 유지
            suppressedJitterRuns++
            return Decision.UNCHANGED
        }
        lastSignature = signature
        lastGeneration++
        return Decision.TRANSLATE
    }

    fun reset() {
        lastSignature = ""
        lastGeneration = 0L
        emptyStreak = 0
        suppressedJitterRuns = 0
    }
}
