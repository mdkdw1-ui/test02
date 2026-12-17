package com.dsa.test02

import kotlin.math.abs

/**
 * v1.26: 연속으로 번역을 요청했을 때 **이전 비동기 결과가 뒤늦게 화면을 덮어쓰는 현상**을 막는 규칙.
 *
 * v1.25까지는 캡처할 때마다 OCR·번역 콜백이 그대로 살아 있었습니다. 앞선 요청이 느리면
 * 사용자가 두 번 눌러 시작한 새 요청의 결과를 옛 요청이 나중에 덮어써, 방금 본 화면과
 * 다른 번역이 뜨거나 이미 지운 상자가 되살아났습니다.
 *
 * v1.26은 캡처를 시작할 때마다 [RequestGate.begin]으로 새 토큰을 발급하고, 콜백은
 * 자기 토큰이 아직 최신일 때만([isCurrent]) 화면을 건드립니다. 새 캡처·종료·화면 크기
 * 변경은 [cancel]로 진행 중인 요청을 통째로 무효화합니다.
 *
 * 여러 스레드(캡처 스레드·번역 워커·메인)에서 쓰이므로 모든 접근을 동기화합니다.
 * Android 클래스에 기대지 않는 순수 코틀린이라 JVM 단위 테스트로 검증합니다.
 */
class RequestGate {
    private var token: Long = 0L
    private var cancelledAt: Long = 0L

    /** 새 요청을 시작하고 그 토큰을 돌려줍니다. 이전 토큰은 즉시 무효가 됩니다. */
    @Synchronized
    fun begin(): Long {
        token += 1
        return token
    }

    /** 지금 진행 중인 요청을 모두 무효화합니다. */
    @Synchronized
    fun cancel() {
        token += 1
        cancelledAt = token
    }

    /** 이 토큰이 아직 최신 요청인지. */
    @Synchronized
    fun isCurrent(candidate: Long): Boolean = candidate == token && candidate != 0L

    @Synchronized
    fun current(): Long = token

    /** 마지막 취소 토큰(테스트·로그용). */
    @Synchronized
    fun lastCancelled(): Long = cancelledAt

    @Synchronized
    fun reset() {
        token = 0L
        cancelledAt = 0L
    }
}

/**
 * v1.26: 번역이 끝나지 않아 `capturing` 이 켜진 채로 남는 것을 막는 감시 규칙.
 *
 * 네트워크가 응답 없이 끊기거나 OCR 콜백이 오지 않으면 v1.25까지는 '번역 중' 상태로
 * 굳어 다음 번역 요청이 조용히 무시됐습니다. v1.26은 캡처를 시작할 때 감시를 걸고
 * [DEFAULT_TIMEOUT_MS]가 지나면 요청을 취소하고 상태를 풀어 줍니다.
 *
 * Android 클래스에 기대지 않는 순수 코틀린이라 JVM 단위 테스트로 검증합니다.
 */
object CaptureWatchdogPolicy {
    /** 전체 화면 번역 제한(ms). OCR + 블록 번역 + 여유. */
    const val DEFAULT_TIMEOUT_MS = 30_000L

    /** 지연이 긴 AI·로컬 모델 대비 여유(ms). */
    const val EXTENDED_TIMEOUT_MS = 45_000L

    fun timeoutFor(engine: String): Long = when (TranslationEngines.normalize(engine)) {
        TranslationEngines.AI, TranslationEngines.LOCAL -> EXTENDED_TIMEOUT_MS
        else -> DEFAULT_TIMEOUT_MS
    }

    fun isExpired(startedAtMs: Long, nowMs: Long, timeoutMs: Long): Boolean =
        startedAtMs > 0L && nowMs - startedAtMs >= timeoutMs
}

/**
 * v1.26: 캡처 프레임 크기와 화면 크기가 다를 때의 판단.
 *
 * 화면을 돌리거나(회전) 분할 화면·키보드로 크기가 바뀌면 VirtualDisplay 버퍼는
 * 새 크기로 바뀌기까지 한두 프레임 늦습니다. 그 프레임을 그대로 쓰면 번역 카드가
 * 원문과 어긋나거나(늘어난 그림) 엉뚱한 자리에 그려집니다. v1.26은 크기가 다른
 * 프레임을 **한 번 버리고**(강제 리프레시로 새 프레임 요청) 다시 기다립니다.
 *
 * 마지막 시도에서도 크기가 다르면 그 프레임을 쓰고 좌표를 화면 크기로 늘려 맞춥니
 * 다(캡처를 아예 실패시키는 것보다 낫습니다).
 *
 * Android 클래스에 기대지 않는 순수 코틀린이라 JVM 단위 테스트로 검증합니다.
 */
object FrameSizePolicy {
    /** 이 정도 픽셀 차이는 같은 크기로 봅니다(일부 기기의 버퍼 정렬). */
    const val TOLERANCE_PX = 2

    fun mismatch(
        frameWidth: Int,
        frameHeight: Int,
        targetWidth: Int,
        targetHeight: Int,
        tolerancePx: Int = TOLERANCE_PX
    ): Boolean {
        if (frameWidth <= 0 || frameHeight <= 0) return false
        if (targetWidth <= 0 || targetHeight <= 0) return false
        val dw = abs(frameWidth - targetWidth)
        val dh = abs(frameHeight - targetHeight)
        return dw > tolerancePx || dh > tolerancePx
    }

    /** 프레임 → 화면 좌표 변환 비율(1,1이면 그대로). */
    fun scaleFactors(frameWidth: Int, frameHeight: Int, targetWidth: Int, targetHeight: Int): Pair<Float, Float> {
        if (frameWidth <= 0 || frameHeight <= 0 || targetWidth <= 0 || targetHeight <= 0) {
            return 1f to 1f
        }
        return targetWidth.toFloat() / frameWidth to targetHeight.toFloat() / frameHeight
    }
}
