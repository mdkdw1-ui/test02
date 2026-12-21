package com.dsa.test02

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * v1.40: 동영상 자동 번역의 남은 깜박임을 없애기 위한 "캡처 제외" 파이프라인의 순수 규칙.
 *
 * ### 왜 필요했나
 * v1.34~v1.39는 클린 프레임(우리 번역 상자가 그려지지 않은 화면)을 얻으려고 매 주기마다
 * 번역 상자·버블을 `INVISIBLE` 로 숨겼다가 프레임을 얻은 뒤 되돌렸습니다.
 * 그래서 자막이 바뀌지 않아도 [VideoAutoPolicy.SHOWN_INTERVAL_MS] 마다 상자가
 * [VideoAutoPolicy.HIDE_SETTLE_MS] + 프레임 대기 시간(≈60~100ms) 동안 사라졌다 나타나는
 * **주기적 깜박임**이 남았습니다.
 *
 * v1.40은 오버레이 창의 SurfaceControl 에 캡처 제외 플래그(`SKIP_SCREENSHOT`)를 걸어
 * **상자를 한 번도 숨기지 않고** 원본 동영상 프레임을 캡처합니다([CaptureExclusion]).
 * 이 파일은 그 판단에 필요한 순수 계산(탐침 픽셀 판정·주기 선택·프레임 획득 동작·
 * 블록 창 재사용 계획)만 담고, Android 클래스에 기대지 않아 JVM 단위 테스트([V140LogicTest])로
 * 검증합니다.
 */
object CaptureExclusionPolicy {
    /** 탐침 창 왼쪽 절반(자홍) RGB. */
    const val PROBE_COLOR_A = 0xFF00FE

    /** 탐침 창 오른쪽 절반(청록) RGB. */
    const val PROBE_COLOR_B = 0x00FEFF

    /** 탐침 색 판정 허용 오차(채널당). 가상 디스플레이 복사에서 색이 ±1 정도 흔들릴 수 있습니다. */
    const val PROBE_COLOR_TOLERANCE = 16

    /** 탐침 창 한쪽(절반)에서 읽는 표본 개수. */
    const val PROBE_SAMPLES_PER_HALF = 3

    /** 실제 캡처 제외가 동작하는지 확인한 탐침 결과. */
    enum class ProbeVerdict {
        /** 두 탐침 색 모두 프레임에서 사라짐 → 우리 창이 캡처에서 빠진다. */
        EXCLUDED,

        /** 두 탐침 색이 프레임에 그대로 찍힘 → 캡처 제외가 동작하지 않는다. */
        VISIBLE,

        /** 판정 불가(프레임 없음·색이 섞임 등) → 안전하게 숨김 방식으로 폴백한다. */
        UNKNOWN
    }

    /** 캡처 제외 모드에서 최신 프레임을 한 장 꺼냈을 때의 동작. */
    enum class GrabAction {
        /** 프레임을 바로 처리한다. */
        USE,

        /** 크기가 다른 옛 프레임(회전 직후) → 버리고 잠깐 뒤 다시 꺼낸다. */
        RETRY_LATER,

        /** 새 프레임이 없음(정지 화면) → 이번 주기는 건너뛴다. */
        SKIP
    }

    /** 탐침 창에서 읽을 표본점. [colorA] 가 true 면 왼쪽 절반(자홍), false 면 오른쪽 절반(청록). */
    data class ProbeSample(val x: Int, val y: Int, val colorA: Boolean)

    /**
     * [r],[g],[b] 가 [targetRgb] (0xRRGGBB) 와 허용 오차 [tolerance] 안인지.
     */
    fun isNearColor(
        r: Int,
        g: Int,
        b: Int,
        targetRgb: Int,
        tolerance: Int = PROBE_COLOR_TOLERANCE
    ): Boolean {
        val tr = (targetRgb shr 16) and 0xFF
        val tg = (targetRgb shr 8) and 0xFF
        val tb = targetRgb and 0xFF
        return abs(r - tr) <= tolerance && abs(g - tg) <= tolerance && abs(b - tb) <= tolerance
    }

    /**
     * 탐침 픽셀 판정.
     *
     * - 두 색 모두 과반이 찍혔으면 [ProbeVerdict.VISIBLE] (우리 창이 그대로 캡처됨 = 제외 실패).
     * - 두 색 모두 하나도 안 찍혔으면 [ProbeVerdict.EXCLUDED] (우리 창이 캡처에서 빠짐).
     * - 그 밖(한쪽만 찍힘·색이 다름·표본 없음)은 [ProbeVerdict.UNKNOWN] 으로 안전하게 폴백합니다.
     *
     * @param hitsA 왼쪽 절반(자홍)에서 일치한 표본 수
     * @param hitsB 오른쪽 절반(청록)에서 일치한 표본 수
     * @param samplesEach 절반마다 읽은 표본 수(양쪽 중 작은 값)
     */
    fun probeVerdict(hitsA: Int, hitsB: Int, samplesEach: Int): ProbeVerdict {
        if (samplesEach <= 0) return ProbeVerdict.UNKNOWN
        val a = hitsA.coerceIn(0, samplesEach)
        val b = hitsB.coerceIn(0, samplesEach)
        val need = max(2, (samplesEach + 1) / 2).coerceAtMost(samplesEach)
        return when {
            a >= need && b >= need -> ProbeVerdict.VISIBLE
            a == 0 && b == 0 -> ProbeVerdict.EXCLUDED
            else -> ProbeVerdict.UNKNOWN
        }
    }

    /**
     * 탐침 창([left],[top] 에서 가로 [halfWidth]×2, 세로 [height]) 안의 표본점들.
     * 각 절반의 안쪽에 가로 3점(1/6·3/6·5/6 위치), 세로는 가운데 한 줄을 읽습니다.
     */
    fun probeSamples(
        left: Int,
        top: Int,
        halfWidth: Int,
        height: Int,
        perHalf: Int = PROBE_SAMPLES_PER_HALF
    ): List<ProbeSample> {
        if (halfWidth <= 0 || height <= 0 || perHalf <= 0) return emptyList()
        val out = ArrayList<ProbeSample>(perHalf * 2)
        val y = top + (height / 2).coerceIn(0, height - 1)
        for (i in 0 until perHalf) {
            val offset = (((2 * i + 1) * halfWidth) / (perHalf * 2)).coerceIn(0, halfWidth - 1)
            out.add(ProbeSample(left + offset, y, colorA = true))
            out.add(ProbeSample(left + halfWidth + offset, y, colorA = false))
        }
        return out
    }

    /**
     * 다음 동영상 주기까지의 지연(ms).
     *
     * - 캡처 제외가 동작하는 모드([excludedMode] = true)에서는 상자를 숨기지 않으므로
     *   짧은 주기([VideoAutoPolicy.EXCLUDE_INTERVAL_MS])로 자막 반응만 빠르게 챕니다.
     * - 폴백(숨김) 모드에서는 v1.39의 완화된 주기(상자가 떠 있으면 [VideoAutoPolicy.SHOWN_INTERVAL_MS],
     *   아니면 [VideoAutoPolicy.INTERVAL_MS])를 그대로 씁니다.
     */
    fun tickDelayMs(excludedMode: Boolean, blocksVisible: Boolean, pendingEmptyCheck: Boolean): Long {
        if (excludedMode) return VideoAutoPolicy.EXCLUDE_INTERVAL_MS
        return if (blocksVisible && !pendingEmptyCheck) {
            VideoAutoPolicy.SHOWN_INTERVAL_MS
        } else {
            VideoAutoPolicy.INTERVAL_MS
        }
    }

    /**
     * 캡처 제외 모드에서 프레임을 한 장 꺼낸 뒤의 동작.
     *
     * - 프레임이 없으면 [GrabAction.SKIP] (화면이 그대로 = 일시정지·정지 화면).
     * - 프레임이 있는데 화면 크기와 다르고(회전 직후 옛 버퍼) 재시도가 남았으면 [GrabAction.RETRY_LATER].
     * - 그 밖에는 [GrabAction.USE].
     */
    fun grabAction(hasImage: Boolean, sizeMismatch: Boolean, retriesLeft: Int): GrabAction = when {
        !hasImage -> GrabAction.SKIP
        sizeMismatch && retriesLeft > 0 -> GrabAction.RETRY_LATER
        else -> GrabAction.USE
    }

    /** 블록 창 재사용 계획. 인덱스 0..[updateCount]-1 은 제자리 갱신, 그 뒤 [addCount] 개는 새로 만들고, 끝의 [removeCount] 개는 뗍니다. */
    data class WindowReusePlan(val updateCount: Int, val addCount: Int, val removeCount: Int)

    /**
     * v1.40: 번역 블록 개수가 바뀌어도 기존 창을 전부 지웠다가 다시 만들지 않도록
     * 앞쪽 창들은 제자리에서 갱신하고, 모자란 만큼만 새로 만들고, 남는 것만 뗍니다.
     * (전부 지우고 다시 붙이면 서브타이틀 교체 순간 1프레임 빈틈이 생깁니다.)
     */
    fun planWindowReuse(existingCount: Int, newCount: Int): WindowReusePlan {
        val e = existingCount.coerceAtLeast(0)
        val n = newCount.coerceAtLeast(0)
        return WindowReusePlan(
            updateCount = min(e, n),
            addCount = max(0, n - e),
            removeCount = max(0, e - n)
        )
    }
}
