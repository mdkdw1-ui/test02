package com.dsa.test02

import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.UnknownHostException
import kotlin.math.min

/**
 * v1.43: 무료 번역 엔진(Edge)의 장애 복구·배터리 절약 규칙(순수 Kotlin).
 *
 * ### 왜 필요했나
 * - Edge 무료 번역은 요청 하나가 실패하면 3번까지 다시 보내고(0.2초 + 0.4초 대기) 배치를
 *   반으로 쪼개 다시 보냅니다. 서버가 잠시 429/503 이거나 기기가 오프라인일 때 화면마다
 *   이 재시도를 반복하면 첫 번역문이 늦게 뜨고 무선·CPU 를 그만큼 더 씁니다.
 * - 비행기 모드·와이파이 끊김(`UnknownHostException`)처럼 다음 시도도 분명히 실패할 때는
 *   같은 요청을 다시 보낼 이유가 없습니다.
 *
 * ### 규칙
 * - [EngineCircuitBreaker]: 연속 실패가 [failureThreshold]번 쌓이면 [baseCooldownMs] 동안
 *   엔진을 건너뛰고 다음 무료 엔진(Google → MyMemory)으로 바로 넘어가게 합니다.
 *   쿨다운이 지나면 한 번만 시험 호출(HALF_OPEN)을 허용하고, 성공하면 닫고(CLOSED),
 *   또 실패하면 쿨다운을 2배(최대 [maxCooldownMs])로 늘립니다.
 * - [NetworkFailurePolicy.isImmediateFailure]: 이름 풀이 실패·연결 거부·경로 없음은
 *   재시도 없이 한 번에 실패로 처리합니다(시간 초과·5xx 는 기존처럼 재시도).
 *
 * Android 클래스에 기대지 않아 JVM 단위 테스트([V143LogicTest])로 검증합니다.
 */
enum class CircuitState {
    /** 정상 — 요청을 그대로 보냅니다. */
    CLOSED,

    /** 열림(쿨다운) — 요청을 건너뛰고 다음 엔진으로 넘어갑니다. */
    OPEN,

    /** 쿨다운이 끝나 시험 호출 한 번을 허용합니다. */
    HALF_OPEN
}

/**
 * v1.43: 연속 실패 시 잠시 쉬는 회로 차단기(서킷 브레이커).
 *
 * 시각은 호출 쪽이 [nowMs] 로 넘겨 JVM 테스트에서 시간을 자유롭게 흐르게 할 수 있습니다.
 */
class EngineCircuitBreaker(
    private val failureThreshold: Int = DEFAULT_FAILURE_THRESHOLD,
    private val baseCooldownMs: Long = DEFAULT_BASE_COOLDOWN_MS,
    private val maxCooldownMs: Long = DEFAULT_MAX_COOLDOWN_MS
) {
    private var consecutiveFailures = 0
    private var openedAtMs = 0L
    private var cooldownMs = baseCooldownMs

    /** 지금 시각 기준 회로 상태. */
    @Synchronized
    fun state(nowMs: Long): CircuitState {
        if (consecutiveFailures < failureThreshold.coerceAtLeast(1)) return CircuitState.CLOSED
        return if (nowMs - openedAtMs < cooldownMs) CircuitState.OPEN else CircuitState.HALF_OPEN
    }

    /** 지금 요청을 보내면 안 되는지(쿨다운 중인지). */
    @Synchronized
    fun isBlocked(nowMs: Long): Boolean = state(nowMs) == CircuitState.OPEN

    /** 쿨다운이 끝날 때까지 남은 시간(ms). 열려 있지 않으면 0. */
    @Synchronized
    fun remainingMs(nowMs: Long): Long {
        if (state(nowMs) != CircuitState.OPEN) return 0L
        return (openedAtMs + cooldownMs - nowMs).coerceAtLeast(0L)
    }

    @Synchronized
    fun consecutiveFailures(): Int = consecutiveFailures

    @Synchronized
    fun cooldownMs(): Long = cooldownMs

    /** 성공 — 실패 횟수와 쿨다운을 처음 값으로 되돌립니다. */
    @Synchronized
    fun onSuccess() {
        consecutiveFailures = 0
        openedAtMs = 0L
        cooldownMs = baseCooldownMs
    }

    /**
     * 실패 기록. 실패 뒤의 상태를 돌려줍니다.
     * - CLOSED 였고 실패가 문턱에 닿으면 OPEN(기본 쿨다운).
     * - 이미 OPEN 이면(동시 요청의 늦은 실패) 쿨다운을 늘리지 않고 그대로 둡니다.
     * - HALF_OPEN 시험 호출이 실패하면 다시 OPEN 하며 쿨다운을 2배(최대 [maxCooldownMs]).
     */
    @Synchronized
    fun onFailure(nowMs: Long): CircuitState {
        when (state(nowMs)) {
            CircuitState.OPEN -> return CircuitState.OPEN
            CircuitState.HALF_OPEN -> {
                cooldownMs = min(cooldownMs * 2, maxCooldownMs)
                openedAtMs = nowMs
            }
            CircuitState.CLOSED -> {
                consecutiveFailures++
                if (consecutiveFailures >= failureThreshold.coerceAtLeast(1)) {
                    openedAtMs = nowMs
                    cooldownMs = baseCooldownMs
                }
            }
        }
        return state(nowMs)
    }

    @Synchronized
    fun reset() {
        consecutiveFailures = 0
        openedAtMs = 0L
        cooldownMs = baseCooldownMs
    }

    companion object {
        /** 연속 실패 이 횟수에 닿으면 쿨다운에 들어갑니다. */
        const val DEFAULT_FAILURE_THRESHOLD = 2

        /** 첫 쿨다운(20초). */
        const val DEFAULT_BASE_COOLDOWN_MS = 20_000L

        /** 쿨다운 상한(60초). */
        const val DEFAULT_MAX_COOLDOWN_MS = 60_000L
    }
}

/** v1.43: 네트워크 실패를 "바로 실패"와 "재시도할 만함"으로 가르는 규칙. */
object NetworkFailurePolicy {
    /** 재시도할 때 쉬는 기본 간격(ms). 기존 Edge 재시도(200, 400ms)와 같습니다. */
    const val DEFAULT_BASE_DELAY_MS = 200L

    /** 재시도 대기 상한(ms). */
    const val MAX_DELAY_MS = 1_500L

    /**
     * 다시 보내도 곧바로 같을 실패인지.
     * - 이름 풀이 실패(오프라인·비행기 모드), 연결 거부(서버 꺼짐), 경로 없음.
     * - 시간 초과([java.net.SocketTimeoutException])와 HTTP 5xx 는 여기 해당하지 않아 재시도합니다.
     */
    fun isImmediateFailure(error: Throwable?): Boolean {
        var cause: Throwable? = error
        var depth = 0
        while (cause != null && depth < 4) {
            when (cause) {
                is UnknownHostException -> return true
                is NoRouteToHostException -> return true
                is ConnectException -> return true
            }
            cause = cause.cause
            depth++
        }
        return false
    }

    /** [attempt] 번째(1부터) 재시도 전에 쉴 시간(ms). 0 이하면 쉬지 않습니다. */
    fun retryDelayMs(attempt: Int, baseMs: Long = DEFAULT_BASE_DELAY_MS): Long {
        if (attempt <= 0) return 0L
        return (baseMs.coerceAtLeast(0L) * attempt).coerceAtMost(MAX_DELAY_MS)
    }
}

/**
 * v1.43: Edge 무료 번역의 지금 상태를 한 곳에서 관리합니다(차단기 + 시각).
 * 테스트에서는 [clock] 을 바꿔 시간을 흐르게 한 뒤 [reset] 으로 되돌립니다.
 */
object EdgeHealth {
    private val breaker = EngineCircuitBreaker()

    /** 현재 시각(ms). 테스트에서 바꿔 끼울 수 있습니다. */
    @Volatile
    var clock: () -> Long = { System.currentTimeMillis() }

    /** 지금 Edge 요청을 보내도 되는지. */
    fun allowAttempt(nowMs: Long = clock()): Boolean = !breaker.isBlocked(nowMs)

    /** Edge 요청이 성공했을 때. */
    fun onSuccess() = breaker.onSuccess()

    /** Edge 요청이(재시도까지 포함해) 끝내 실패했을 때. */
    fun onTransportFailure(nowMs: Long = clock()) {
        breaker.onFailure(nowMs)
    }

    fun isOpen(nowMs: Long = clock()): Boolean = breaker.isBlocked(nowMs)

    fun state(nowMs: Long = clock()): CircuitState = breaker.state(nowMs)

    fun remainingMs(nowMs: Long = clock()): Long = breaker.remainingMs(nowMs)

    /**
     * 메뉴 머리글에 띄울 짧은 안내. 쿨다운 중이 아니면 null.
     * 예: `Edge 무료 잠시 쉬는 중 · 14초 뒤 자동 재시도`
     */
    fun cooldownLabel(nowMs: Long = clock()): String? {
        if (!breaker.isBlocked(nowMs)) return null
        val seconds = ((breaker.remainingMs(nowMs) + 999L) / 1000L).coerceAtLeast(1L)
        return "Edge 무료 잠시 쉬는 중 · ${seconds}초 뒤 자동 재시도"
    }

    /** 테스트·설정 변경용 초기화. */
    fun reset() = breaker.reset()
}
