package com.dsa.test02

import kotlin.math.max
import kotlin.math.min

/**
 * v1.42: "같은 자막"을 OCR 문자 흔들림까지 감안해 판정하는 순수 규칙.
 *
 * ### 왜 필요했나
 * 동영상 자동 번역은 OCR 결과를 정규화한 지문([VideoAutoPolicy.signature])이 직전에 번역한 자막과
 * **문자 하나까지 똑같아야** 같은 자막으로 봤습니다. 그런데 배경이 움직이는 영상에서는 같은 자막도
 * 프레임마다 OCR이
 * - 공백·문장부호(`.` `,` `。` `、`)·깨진 말줄임(`…`→`ーーー`)을 다르게 읽고,
 * - 한자/가나 1~2글자를 비슷한 글자로 오인식하고(`世界`→`世昇`), 두 줄을 한 줄로 합치거나 나누고,
 * - 전각/반각(호환 문자)을 바꿔 읽습니다.
 * 그때마다 지문이 달라져 새 자막으로 판정 → 네트워크 번역을 다시 돌리고 오버레이를 갈아끼워
 * "같은 자막을 여러 번 바꿔서 번역하는 느낌"과 깜박임이 났습니다.
 *
 * ### 규칙
 * 지문을 글자·숫자만 남기고([VideoAutoPolicy.normalizeText], NFKC·소문자·`ー` 연속 제거) 비교합니다.
 * - 줄 구분자(`|`)는 사라지므로 한 줄/두 줄 분할이 달라도 같은 글자열이면 같은 자막입니다.
 * - 줄 순서만 뒤바뀐 경우([compactSortedLines])도 같은 자막으로 봅니다.
 * - 길이 조건: 짧은 쪽/긴 쪽 글자 수 비율이 [MIN_LENGTH_RATIO] 이상이어야 합니다.
 *   (`ありがとう` → `ありがとうございます` 처럼 실제로 이어지는 대사는 다른 자막)
 * - 글자 유사도: 편집 거리(치환·삽입·삭제)가 긴 쪽 글자 수의 [MAX_EDIT_RATIO] 이하이고
 *   유사도(1 - 편집거리/긴 길이)가 [MIN_SIMILARITY] 이상이면 같은 자막입니다.
 * - 아주 짧은 자막([MIN_FUZZY_LENGTH] 미만, 예: `はい`, `응?`)은 한 글자 차이도 의미가 크므로
 *   정확히 같을 때만 같은 자막으로 봅니다.
 * - 다음 대사로 실제 바뀐 경우(글자·길이 차이가 큼)는 즉시 다른 자막으로 판정합니다.
 *
 * Android 클래스에 기대지 않는 순수 코틀린이라 JVM 단위 테스트([V142LogicTest])로 검증합니다.
 */
object SubtitleMatchPolicy {
    /** 이 글자 수(정규화 후) 미만의 짧은 자막은 한 글자만 달라도 다른 대사로 봅니다(정확 비교만). */
    const val MIN_FUZZY_LENGTH = 5

    /** 짧은 쪽/긴 쪽 글자 수 비율 하한. 이보다 길이 차이가 크면 다른 자막입니다. */
    const val MIN_LENGTH_RATIO = 0.72

    /** 허용 편집 거리 상한 비율(긴 쪽 글자 수 기준, 18%). 5~11글자 1개, 12~16글자 2개, 17~22글자 3개. */
    const val MAX_EDIT_RATIO = 0.18

    /** 허용 최소 문자 유사도(1 - 편집거리/긴 길이). */
    const val MIN_SIMILARITY = 0.82

    /** [VideoAutoPolicy.signature]가 줄을 합칠 때 쓰는 구분자. */
    const val LINE_SEPARATOR = '|'

    /** 긴 쪽 글자 수([longLength])에서 허용하는 최대 편집 거리. */
    fun maxEditDistance(longLength: Int): Int {
        if (longLength < MIN_FUZZY_LENGTH) return 0
        return max(1, (longLength * MAX_EDIT_RATIO).toInt())
    }

    /**
     * 두 문자열의 편집 거리(Levenshtein). [limit] 을 주면 거리가 그보다 커지는 순간
     * [limit] + 1 을 돌려주고 빠져나옵니다(300ms 주기에서도 부담 없게).
     */
    fun editDistance(a: String, b: String, limit: Int = Int.MAX_VALUE): Int {
        if (a == b) return 0
        if (a.isEmpty()) return capped(b.length, limit)
        if (b.isEmpty()) return capped(a.length, limit)
        val short = if (a.length <= b.length) a else b
        val long = if (a.length <= b.length) b else a
        var previous = IntArray(short.length + 1) { it }
        var current = IntArray(short.length + 1)
        for (i in 1..long.length) {
            current[0] = i
            var rowMin = current[0]
            val longChar = long[i - 1]
            for (j in 1..short.length) {
                val cost = if (longChar == short[j - 1]) 0 else 1
                val value = min(
                    min(previous[j] + 1, current[j - 1] + 1),
                    previous[j - 1] + cost
                )
                current[j] = value
                if (value < rowMin) rowMin = value
            }
            // 편집 경로는 모든 행을 지나므로, 이 행의 최솟값이 한도를 넘으면 최종 거리도 한도를 넘습니다.
            if (rowMin > limit) return capped(rowMin, limit)
            val swap = previous
            previous = current
            current = swap
        }
        return previous[short.length]
    }

    /** 한도([limit])를 넘으면 한도 + 1 로 잘라 돌려줍니다(Int.MAX_VALUE 한도에서 넘침 방지). */
    private fun capped(value: Int, limit: Int): Int {
        if (limit >= Int.MAX_VALUE - 1) return value
        return if (value > limit) limit + 1 else value
    }

    /** 두 문자열의 유사도(0~1): 1 - 편집거리 / 긴 길이. */
    fun similarity(a: String, b: String): Double {
        val longest = max(a.length, b.length)
        if (longest == 0) return 1.0
        return 1.0 - editDistance(a, b).toDouble() / longest.toDouble()
    }

    /** 비교용 압축: NFKC·소문자·글자/숫자만 남김(줄 구분자·문장부호·공백·연속 `ー` 제거). */
    fun compact(signature: String): String = VideoAutoPolicy.normalizeText(signature)

    /** 줄 단위로 정규화해 사전순으로 이어 붙인 문자열(줄 순서가 바뀐 흔들림용). */
    fun compactSortedLines(signature: String): String =
        signature.split(LINE_SEPARATOR)
            .map { VideoAutoPolicy.normalizeText(it) }
            .filter { it.isNotEmpty() }
            .sorted()
            .joinToString("")

    /**
     * [previous] 와 [current] 가 본질적으로 같은 자막인지.
     * 둘 중 하나가 비어 있으면 같은 자막이 아닙니다(빈 자막은 서비스가 따로 처리).
     */
    fun isSameSubtitle(previous: String, current: String): Boolean {
        val a = compact(previous)
        val b = compact(current)
        if (a.isEmpty() || b.isEmpty()) return false
        if (a == b) return true
        if (withinEditBudget(a, b)) return true
        val sortedA = compactSortedLines(previous)
        val sortedB = compactSortedLines(current)
        if (sortedA != a || sortedB != b) return withinEditBudget(sortedA, sortedB)
        return false
    }

    /** 길이 조건 + 편집 거리/유사도 조건을 모두 만족하면 같은 자막. */
    private fun withinEditBudget(a: String, b: String): Boolean {
        if (a == b) return a.isNotEmpty()
        if (a.isEmpty() || b.isEmpty()) return false
        val shortLength = min(a.length, b.length)
        val longLength = max(a.length, b.length)
        if (shortLength < MIN_FUZZY_LENGTH) return false
        if (shortLength.toDouble() / longLength.toDouble() < MIN_LENGTH_RATIO) return false
        val allowed = maxEditDistance(longLength)
        val distance = editDistance(a, b, allowed)
        if (distance > allowed) return false
        return 1.0 - distance.toDouble() / longLength.toDouble() >= MIN_SIMILARITY - 1e-9
    }
}
