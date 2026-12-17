package com.dsa.test02

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.25: 캡처 프레임 대기·재시도 규칙([FrameCapturePolicy]) 테스트.
 *
 * 실제 기기에서 간헐적으로 뜨던 "캡처에 실패했습니다." 의 원인(숨긴 뒤 큐 비우기 →
 * 정지 화면의 단 한 장 손실)을 순수 로직으로 고정합니다.
 */
class FrameCapturePolicyTest {

    private val hiddenAt = 10_000_000_000L // System.nanoTime() 기준 10초 지점

    // ------------------------------------------------------- 가린 뒤 큐 비우기

    @Test
    fun neverDrainsAfterChromeIsHidden() {
        val policy = FrameCapturePolicy()
        assertFalse(
            "가린 뒤 큐를 비우면 정지 화면의 유일한 새 프레임을 잃습니다",
            policy.drainsAfterSettle()
        )
    }

    // ------------------------------------------------------------ 제한 시간

    @Test
    fun firstWaitUsesShortTimeout() {
        val policy = FrameCapturePolicy()
        assertEquals(FrameCapturePolicy.DEFAULT_FIRST_TIMEOUT_MS, policy.timeoutMs(freshReader = false))
        policy.onWaitStarted()
        assertEquals(FrameCapturePolicy.DEFAULT_FIRST_TIMEOUT_MS, policy.timeoutMs(freshReader = false))
    }

    @Test
    fun freshReaderGetsLongerFirstTimeout() {
        val policy = FrameCapturePolicy()
        assertEquals(FrameCapturePolicy.DEFAULT_FRESH_READER_TIMEOUT_MS, policy.timeoutMs(freshReader = true))
        policy.onWaitStarted()
        assertEquals(FrameCapturePolicy.DEFAULT_FRESH_READER_TIMEOUT_MS, policy.timeoutMs(freshReader = true))
    }

    @Test
    fun retriesUseRetryTimeout() {
        val policy = FrameCapturePolicy()
        policy.onWaitStarted()
        policy.onWaitStarted()
        assertEquals(FrameCapturePolicy.DEFAULT_RETRY_TIMEOUT_MS, policy.timeoutMs(freshReader = true))
        assertEquals(FrameCapturePolicy.DEFAULT_RETRY_TIMEOUT_MS, policy.timeoutMs(freshReader = false))
    }

    // ------------------------------------------------- 정지 화면(프레임 없음)

    @Test
    fun frozenScreenRetriesWithRefreshBeforeGivingUp() {
        val policy = FrameCapturePolicy()
        var waits = 0
        var refreshes = 0
        var action: FrameCapturePolicy.Action

        // 첫 대기 → 프레임 없음
        policy.onWaitStarted(); waits++
        action = policy.onTimeout()
        assertEquals(FrameCapturePolicy.Action.REFRESH_AND_RETRY, action)

        // 강제 리프레시 후 두 번째 대기
        policy.onWaitStarted(); waits++
        assertEquals(
            "두 번째 대기부터는 짧은 재시도 제한 시간을 씁니다",
            FrameCapturePolicy.DEFAULT_RETRY_TIMEOUT_MS,
            policy.timeoutMs(freshReader = false)
        )
        action = policy.onTimeout()
        assertEquals(FrameCapturePolicy.Action.REFRESH_AND_RETRY, action)

        // 세 번째 대기까지 가고 나면 포기
        policy.onWaitStarted(); waits++
        action = policy.onTimeout()
        assertEquals(FrameCapturePolicy.Action.GIVE_UP, action)

        // 첫 대기 + 재시도 2회 = 3번, 강제 리프레시는 2회
        assertEquals(3, waits)
        assertEquals(FrameCapturePolicy.DEFAULT_ATTEMPTS, waits)
        refreshes = policy.refreshes
        assertEquals(2, refreshes)
        assertEquals(0, policy.attemptsLeft())
    }

    @Test
    fun doesNotGiveUpOnFirstEmptyQueue() {
        val policy = FrameCapturePolicy()
        policy.onWaitStarted()
        assertTrue(
            "프레임이 한 장도 없다고 첫 대기에서 바로 실패하면 안 됩니다",
            policy.onTimeout() != FrameCapturePolicy.Action.GIVE_UP
        )
    }

    @Test
    fun attemptsLeftDecreases() {
        val policy = FrameCapturePolicy(attempts = 3)
        assertEquals(3, policy.attemptsLeft())
        policy.onWaitStarted()
        assertEquals(2, policy.attemptsLeft())
        policy.onWaitStarted()
        assertEquals(1, policy.attemptsLeft())
        policy.onWaitStarted()
        assertEquals(0, policy.attemptsLeft())
    }

    // ------------------------------------------------------- 프레임이 온 경우

    @Test
    fun frameAfterHideIsUsedImmediately() {
        val policy = FrameCapturePolicy()
        policy.onWaitStarted()
        val action = policy.onFrame(hiddenAt + 3_000_000L, hiddenAt) // 가린 뒤 3ms
        assertEquals(FrameCapturePolicy.Action.USE_FRAME, action)
        assertEquals(1L, policy.framesSeen)
        assertEquals(0, policy.refreshes)
    }

    @Test
    fun frameComposedBeforeHideIsRejected() {
        val policy = FrameCapturePolicy()
        policy.onWaitStarted()
        val action = policy.onFrame(hiddenAt - 25_000_000L, hiddenAt) // 가린 25ms 전(오버레이가 찍힘)
        assertEquals(FrameCapturePolicy.Action.REFRESH_AND_RETRY, action)
        assertEquals(1, policy.refreshes)
        assertEquals(1L, policy.framesSeen)
    }

    @Test
    fun staleFramesCannotLoopForever() {
        val policy = FrameCapturePolicy(attempts = 3)
        var actions = 0
        var last: FrameCapturePolicy.Action = FrameCapturePolicy.Action.REFRESH_AND_RETRY
        while (last != FrameCapturePolicy.Action.GIVE_UP && actions < 20) {
            policy.onWaitStarted()
            last = policy.onFrame(hiddenAt - 40_000_000L, hiddenAt)
            actions++
        }
        assertEquals(FrameCapturePolicy.Action.GIVE_UP, last)
        assertEquals(3, actions)
    }

    @Test
    fun missingTimestampIsTrusted() {
        assertFalse(FrameCapturePolicy.isStaleFrame(0L, hiddenAt))
        val policy = FrameCapturePolicy()
        policy.onWaitStarted()
        assertEquals(FrameCapturePolicy.Action.USE_FRAME, policy.onFrame(0L, hiddenAt))
    }

    @Test
    fun unknownHideTimeTrustsFrame() {
        val policy = FrameCapturePolicy()
        policy.onWaitStarted()
        assertEquals(FrameCapturePolicy.Action.USE_FRAME, policy.onFrame(hiddenAt, 0L))
    }

    @Test
    fun differentClockBaseInsideTrustWindowIsAccepted() {
        // 타임스탬프 기준이 몇 초 어긋난 기기에서는 오래된 프레임인지 판단하지 않습니다.
        assertFalse(FrameCapturePolicy.isStaleFrame(hiddenAt - 30_000_000_000L, hiddenAt))
        assertTrue(FrameCapturePolicy.isStaleFrame(hiddenAt - 1_000_000_000L, hiddenAt)) // 1초 전
    }

    @Test
    fun toleranceAcceptsFrameFromSameMoment() {
        // 0ms 허용: 같은 순간(델타 0)은 사용
        assertFalse(FrameCapturePolicy.isStaleFrame(hiddenAt, hiddenAt))
        // 30ms 허용이면 20ms 전 프레임도 사용
        assertFalse(FrameCapturePolicy.isStaleFrame(hiddenAt - 20_000_000L, hiddenAt, toleranceMs = 30L))
        assertTrue(FrameCapturePolicy.isStaleFrame(hiddenAt - 40_000_000L, hiddenAt, toleranceMs = 30L))
    }

    // ------------------------------------------------------- acquire 예외

    @Test
    fun acquireErrorsRetryThenFallBackToRefresh() {
        val policy = FrameCapturePolicy(maxAcquireRetries = 2)
        policy.onWaitStarted()
        assertEquals(FrameCapturePolicy.Action.RETRY_LATER, policy.onAcquireError())
        assertEquals(FrameCapturePolicy.Action.RETRY_LATER, policy.onAcquireError())
        assertEquals(FrameCapturePolicy.Action.REFRESH_AND_RETRY, policy.onAcquireError())
        assertEquals(
            FrameCapturePolicy.DEFAULT_ACQUIRE_RETRY_DELAY_MS,
            policy.acquireRetryDelayMs()
        )
    }

    @Test
    fun acquireSuccessResetsFailureCount() {
        val policy = FrameCapturePolicy(maxAcquireRetries = 1)
        policy.onWaitStarted()
        assertEquals(FrameCapturePolicy.Action.RETRY_LATER, policy.onAcquireError())
        policy.onAcquireSuccess()
        assertEquals(
            "한 번 성공했으면 실패 횟수는 처음부터 다시 셉니다",
            FrameCapturePolicy.Action.RETRY_LATER,
            policy.onAcquireError()
        )
    }

    @Test
    fun acquireErrorsStopAfterAllAttempts() {
        val policy = FrameCapturePolicy(attempts = 2, maxAcquireRetries = 1)
        policy.onWaitStarted()
        assertEquals(FrameCapturePolicy.Action.RETRY_LATER, policy.onAcquireError())
        assertEquals(FrameCapturePolicy.Action.REFRESH_AND_RETRY, policy.onAcquireError())
        policy.onWaitStarted()
        assertEquals(FrameCapturePolicy.Action.RETRY_LATER, policy.onAcquireError())
        assertEquals(FrameCapturePolicy.Action.GIVE_UP, policy.onAcquireError())
    }

    @Test
    fun waitCounterStartsAtZeroAndCountsSettles() {
        val policy = FrameCapturePolicy()
        assertEquals(0, policy.waits)
        assertTrue(policy.isFirstWait)
        policy.onWaitStarted()
        assertTrue(policy.isFirstWait)
        policy.onWaitStarted()
        assertFalse(policy.isFirstWait)
    }
}
