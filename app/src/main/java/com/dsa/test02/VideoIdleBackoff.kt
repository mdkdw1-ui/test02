package com.dsa.test02

/**
 * v1.43: 동영상 자동 번역이 오랫동안 바뀌지 않을 때 확인 주기를 늦춰 배터리를 아끼는 규칙.
 *
 * 동영상 자동 번역은 캡처 제외 모드에서 0.3초마다 프레임을 확인합니다. 자막이 바뀌지 않는
 * 정지 화면·일시정지·로딩·광고 시간에는 이 확인만 계속 도는데, 몇십 초가 지나도 같은
 * 화면이라면 0.3초마다 깨울 이유가 없습니다.
 *
 * - 처음 [IDLE_START_ROUNDS]회(약 9초)는 기존 주기 그대로(빠른 자막 반응 유지).
 * - 그 뒤 [DEEP_START_ROUNDS] 전까지는 1.5배, 그 뒤로는 2배(상한 [MAX_DELAY_MS])까지 늦춥니다.
 * - 자막이 사라진 것을 확인 중이거나([pendingEmptyCheck]), 화면이 바뀌어 OCR을 돌리면
 *   호출 쪽이 유휴 횟수를 0으로 되돌려 즉시 원래 주기로 돌아옵니다.
 *
 * Android 클래스에 기대지 않아 JVM 단위 테스트([V143LogicTest])로 검증합니다.
 */
object VideoIdleBackoffPolicy {
    /** 이 횟수까지는 기존 주기를 그대로 씁니다(300ms 기준 약 9초). */
    const val IDLE_START_ROUNDS = 30

    /** 이 횟수부터 2배 주기로 늦춥니다(300ms 기준 약 27초). */
    const val DEEP_START_ROUNDS = 90

    /** 중간 단계 배율. */
    const val MILD_FACTOR = 1.5f

    /** 오래 정지했을 때 배율. */
    const val DEEP_FACTOR = 2.0f

    /** 아무리 오래 정지해도 이 간격을 넘기지 않습니다. */
    const val MAX_DELAY_MS = 1_200L

    /**
     * 다음 동영상 주기까지의 지연(ms).
     * [pendingEmptyCheck] 가 true 면(자막이 사라졌는지 빠르게 확인해야 함) 기본 주기를 그대로 씁니다.
     */
    fun delayFor(
        baseDelayMs: Long,
        idleRounds: Int,
        pendingEmptyCheck: Boolean = false
    ): Long {
        val base = baseDelayMs.coerceAtLeast(0L)
        if (base <= 0L) return 0L
        if (pendingEmptyCheck) return base
        val rounds = idleRounds.coerceAtLeast(0)
        val factor = when {
            rounds < IDLE_START_ROUNDS -> 1f
            rounds < DEEP_START_ROUNDS -> MILD_FACTOR
            else -> DEEP_FACTOR
        }
        if (factor <= 1f) return base
        return (base * factor).toLong().coerceAtMost(MAX_DELAY_MS).coerceAtLeast(base)
    }

    /** 지금 유휴 단계의 이름(진단·테스트용). */
    fun stageName(idleRounds: Int): String = when {
        idleRounds.coerceAtLeast(0) < IDLE_START_ROUNDS -> "정상"
        idleRounds < DEEP_START_ROUNDS -> "절전1"
        else -> "절전2"
    }
}
