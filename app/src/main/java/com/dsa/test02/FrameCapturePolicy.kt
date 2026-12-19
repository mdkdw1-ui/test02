package com.dsa.test02

/**
 * 화면 캡처 한 번에서 프레임 한 장을 얻는 순서를 정하는 순수 로직 (v1.25).
 *
 * ### 왜 필요했나
 * v1.24 까지는 오버레이(번역 버블·결과 창)를 숨기고 [DEFAULT_SETTLE_MS] 를 기다린 **뒤에**
 * 대기를 시작하면서, 대기 첫 줄에서 ImageReader 큐를 모두 비웠습니다(drain).
 * 움직이지 않는 화면에서는 크롬을 숨긴 직후 SurfaceFlinger 가 새 프레임을 딱 한 장 보내는데,
 * 그 한 장이 그 drain 에 버려지고 나면 화면이 그대로라 다시는 프레임이 오지 않습니다.
 * 그래서 [DEFAULT_FIRST_TIMEOUT_MS] 를 다 기다린 뒤 `null` 로 끝나
 * "캡처에 실패했습니다." 가 간헐적으로 떴습니다.
 *
 * ### v1.25 규칙
 * 1. 큐 비우기(drain)는 크롬을 가리기 **직전**에 한 번만 합니다([drainsAfterSettle] 는 항상 false).
 * 2. 가린 뒤에는 비우지 않고, 이미 도착해 있는 최신 프레임을 `acquireLatestImage()` 로 바로 씁니다.
 * 3. 큐가 비어 있거나 숨기기 전에 만들어진 프레임뿐이면(정지 화면) **강제 리프레시**를 요청하고
 *    [DEFAULT_ATTEMPTS] 번까지, 매번 정해진 시간만 기다립니다. 실패로 바로 끝내지 않습니다.
 * 4. `acquireLatestImage()` 가 `IllegalStateException`(maxImages 초과·닫힌 버퍼) 등으로 실패하면
 *    [DEFAULT_ACQUIRE_RETRY_DELAY_MS] 만큼 쉬었다 [DEFAULT_MAX_ACQUIRE_RETRIES] 번까지 다시 잡습니다.
 *
 * Android 클래스에 기대지 않으므로 JVM 단위 테스트([FrameCapturePolicyTest])로 그대로 검증합니다.
 */
class FrameCapturePolicy(
    private val attempts: Int = DEFAULT_ATTEMPTS,
    private val firstTimeoutMs: Long = DEFAULT_FIRST_TIMEOUT_MS,
    private val freshReaderTimeoutMs: Long = DEFAULT_FRESH_READER_TIMEOUT_MS,
    private val retryTimeoutMs: Long = DEFAULT_RETRY_TIMEOUT_MS,
    private val maxAcquireRetries: Int = DEFAULT_MAX_ACQUIRE_RETRIES,
    private val acquireRetryDelayMs: Long = DEFAULT_ACQUIRE_RETRY_DELAY_MS,
    private val staleToleranceMs: Long = DEFAULT_STALE_TOLERANCE_MS,
    private val trustWindowMs: Long = DEFAULT_TRUST_WINDOW_MS,
    private val refreshDelayMs: Long = DEFAULT_REFRESH_DELAY_MS
) {
    /** 대기 결과에 따라 서비스가 할 일. */
    enum class Action {
        /** 받은 프레임을 그대로 씁니다. */
        USE_FRAME,

        /** 프레임은 못 받았지만 강제 리프레시를 요청하고 다시 기다릴 수 있습니다. */
        REFRESH_AND_RETRY,

        /** 획득 자체가 실패했으니 짧게 쉬었다 같은 대기를 다시 합니다. */
        RETRY_LATER,

        /** 더 시도하지 않고 실패로 끝냅니다. */
        GIVE_UP
    }

    /** 지금까지 시작한 대기 횟수(첫 대기 = 1). */
    var waits: Int = 0
        private set

    /** 이번 캡처에서 큐에서 꺼낸 프레임 수(너무 이른/오래된 프레임 포함). */
    var framesSeen: Long = 0L
        private set

    /** 강제 리프레시를 요청한 횟수. */
    var refreshes: Int = 0
        private set

    /** 연속으로 실패한 acquire 횟수(성공하면 0으로 돌아갑니다). */
    var acquireFailures: Int = 0
        private set

    val attemptCount: Int get() = attempts

    /** 가린 뒤(SETTLE 대기 후)에는 큐를 비우지 않습니다 — v1.25 의 핵심 수정. */
    fun drainsAfterSettle(): Boolean = false

    /** 첫 대기인지(프레임이 하나도 안 왔을 때의 안내·로그 구분용). */
    val isFirstWait: Boolean get() = waits <= 1

    /**
     * 다음 대기의 제한 시간.
     *
     * 방금 만든 ImageReader(VirtualDisplay)는 첫 프레임까지 시간이 걸려
     * [freshReaderTimeoutMs] 를 씁니다.
     */
    fun timeoutMs(freshReader: Boolean): Long = when {
        waits <= 1 && freshReader -> freshReaderTimeoutMs
        waits <= 1 -> firstTimeoutMs
        else -> retryTimeoutMs
    }

    /** 새 대기를 시작할 때 서비스가 부릅니다. */
    fun onWaitStarted() {
        waits++
        // acquire 실패 횟수는 대기마다 새로 셉니다(앞 대기의 실패가 다음 대기를 바로 끝내지 않게).
        acquireFailures = 0
    }

    /**
     * 프레임을 하나 꺼냈을 때의 판단.
     *
     * [hiddenAtNanos] 는 우리 크롬을 가린 시각(`System.nanoTime()`)입니다.
     * 그보다 이전에 만들어진 프레임은 우리 오버레이가 찍혀 있으므로 OCR 에 쓰면 안 됩니다.
     * 다만 기기·서피스에 따라 타임스탬프 기준이 달라(0 이거나 몇 초씩 어긋남)
     * [trustWindowMs] 를 벗어나면 판단하지 않고 그대로 씁니다.
     */
    fun onFrame(timestampNanos: Long, hiddenAtNanos: Long): Action {
        framesSeen++
        if (!isStaleFrame(timestampNanos, hiddenAtNanos, staleToleranceMs, trustWindowMs)) {
            return Action.USE_FRAME
        }
        return advanceOrGiveUp()
    }

    /** 대기 시간이 다 지났을 때의 판단(프레임이 없거나 쓸 수 있는 프레임이 없음). */
    fun onTimeout(): Action = advanceOrGiveUp()

    /** `acquireLatestImage()` 가 예외로 실패했을 때의 판단. */
    fun onAcquireError(): Action {
        acquireFailures++
        if (acquireFailures <= maxAcquireRetries) return Action.RETRY_LATER
        return advanceOrGiveUp()
    }

    /** 프레임을 정상적으로 꺼냈을 때(연속 실패 횟수 초기화). */
    fun onAcquireSuccess() {
        acquireFailures = 0
    }

    /** 같은 대기를 다시 시작할 때의 지연(짧은 backoff). */
    fun acquireRetryDelayMs(): Long = acquireRetryDelayMs

    /**
     * v1.35: 강제 리프레시(1×1 창)를 바로 붙이지 않고 이만큼 기다렸다가 붙입니다.
     * 0이면 바로 붙입니다(수동 캡처 기본 — v1.32와 같음).
     * 동영상 모드는 재생 중이면 다음 프레임이 16~33ms 안에 오므로 기다렸다가,
     * 정말 프레임이 안 올 때만 리프레시 창을 붙여 main 스레드 일을 줄입니다.
     */
    fun refreshDelayMs(): Long = refreshDelayMs

    /** 남은 대기 횟수. */
    fun attemptsLeft(): Int = (attempts - waits).coerceAtLeast(0)

    private fun advanceOrGiveUp(): Action {
        if (waits >= attempts) return Action.GIVE_UP
        refreshes++
        return Action.REFRESH_AND_RETRY
    }

    companion object {
        /**
         * 오버레이를 가린 뒤 새 프레임이 합성될 때까지의 대기(ms).
         *
         * v1.32: 80ms 는 `removeView()` 로 떼는 창이 아직 화면에 남아 있는 동안 다음 프레임이
         * 합성될 수 있어 150ms 로 늘렸습니다(창은 `removeViewImmediate` 로 즉시 뗍니다).
         */
        const val DEFAULT_SETTLE_MS = 150L

        /**
         * v1.32: 캡처한 화면의 지문이 이전 화면과 "같다"고 나왔을 때 이전 번역 캐시를 써도 되는지.
         *
         * 사용자가 직접 번역을 요청한 [force] 요청은 지문이 같아도 절대 캐시를 쓰지 않습니다.
         * dHash(9×8, 63비트)는 흰 배경 채팅 화면처럼 레이아웃이 비슷한 다른 화면도 몇 비트 안에서
         * 같다고 볼 수 있어, 수동 요청에서 이전 화면 번역이 그대로 다시 뜨는 원인이 되었습니다.
         */
        fun canReuseCachedResult(
            force: Boolean,
            hasFingerprint: Boolean,
            sameBlockMode: Boolean,
            sameRegion: Boolean,
            sameScreen: Boolean
        ): Boolean = !force && hasFingerprint && sameBlockMode && sameRegion && sameScreen

        /** 한 번의 캡처에서 프레임을 기다리는 최대 횟수(첫 대기 + 강제 리프레시 재시도). */
        const val DEFAULT_ATTEMPTS = 3

        /** 첫 대기 제한(ms). */
        const val DEFAULT_FIRST_TIMEOUT_MS = 900L

        /** 방금 만든 ImageReader 의 첫 프레임을 기다리는 제한(ms). */
        const val DEFAULT_FRESH_READER_TIMEOUT_MS = 1_500L

        /** 재시도 대기 제한(ms). */
        const val DEFAULT_RETRY_TIMEOUT_MS = 500L

        /** acquire 예외 시 최대 재시도 횟수. */
        const val DEFAULT_MAX_ACQUIRE_RETRIES = 2

        /** acquire 예외 후 다시 잡기까지의 지연(ms). */
        const val DEFAULT_ACQUIRE_RETRY_DELAY_MS = 20L

        /** v1.35: 강제 리프레시 지연 기본값(0 = 즉시, 수동 캡처는 기존과 같음). */
        const val DEFAULT_REFRESH_DELAY_MS = 0L

        /** 숨긴 시각과 같은 순간에 만들어진 프레임은 허용합니다(ms). */
        const val DEFAULT_STALE_TOLERANCE_MS = 0L

        /**
         * 타임스탬프를 믿을 수 있는 범위(ms).
         * 이보다 크게 어긋나면(0·다른 시계 기준) 오래된 프레임인지 판단하지 않습니다.
         */
        const val DEFAULT_TRUST_WINDOW_MS = 2_000L

        /**
         * [hiddenAtNanos] 보다 먼저 만들어진 프레임인지.
         *
         * - 타임스탬프가 0 이거나 숨긴 시각을 모르면 판단하지 않습니다(false).
         * - [trustWindowMs] 보다 더 과거면 시계 기준이 다른 것으로 보고 판단하지 않습니다(false).
         */
        fun isStaleFrame(
            timestampNanos: Long,
            hiddenAtNanos: Long,
            toleranceMs: Long = DEFAULT_STALE_TOLERANCE_MS,
            trustWindowMs: Long = DEFAULT_TRUST_WINDOW_MS
        ): Boolean {
            if (timestampNanos <= 0L || hiddenAtNanos <= 0L) return false
            val deltaMs = (hiddenAtNanos - timestampNanos) / 1_000_000L
            if (deltaMs <= toleranceMs) return false          // 숨긴 뒤(또는 같은 순간)에 만들어진 프레임
            if (deltaMs > trustWindowMs) return false         // 시계 기준을 믿을 수 없음
            return true
        }
    }
}
