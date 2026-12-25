package com.dsa.test02

/**
 * v1.43: OCR 문자 흔들림까지 감안한 "방금 받아 둔 번역" 메모.
 *
 * v1.42의 [SubtitleMatchPolicy]는 동영상 자막 추적기에서 같은 자막의 재번역·재렌더링을
 * 막았지만, 그 밖의 경로(원문 위치 번역·부분 번역·전체 화면 번역)는 [TranslationClient]의
 * **문자 그대로 같은 키**의 LRU 캐시만 봤습니다. 화면을 다시 캡처했을 때 같은 줄이
 * 문장부호·공백·전각/반각·1~2글자 오인식으로 살짝 다르게 읽히면 캐시가 빗나가
 * 네트워크 번역을 다시 요청하고 번역문이 조금씩 달라졌습니다.
 *
 * 이 메모는 최근 성공한 번역(원문 → 번역문)을 목적지 언어·엔진 묶음([scope])별로 들고 있다가,
 * 새 원문이 [SubtitleMatchPolicy.isSameSubtitle] 로 사실상 같은 줄이면 그 번역문을 돌려줍니다.
 * - 같은 [scope] 안에서만 찾습니다(목적지 언어·엔진이 다르면 절대 섞이지 않음).
 * - [maxAgeMs] 가 지난 항목은 쓰지 않습니다.
 * - 아주 짧은 줄(정규화 5글자 미만)은 정확히 같은 글자열일 때만 같은 줄로 봅니다
 *   ([SubtitleMatchPolicy] 규칙 그대로).
 *
 * Android 클래스에 기대지 않는 순수 코틀린이라 JVM 단위 테스트([V143LogicTest])로 검증합니다.
 */
class FuzzyTranslationMemo(
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    private val maxAgeMs: Long = DEFAULT_MAX_AGE_MS
) {
    data class Entry(
        val scope: String,
        val original: String,
        val translated: String,
        val atMs: Long
    )

    private val entries = ArrayList<Entry>()

    /** 성공한 번역 한 건을 기억합니다(같은 scope·원문은 맨 뒤로 갱신). */
    @Synchronized
    fun record(scope: String, original: String, translated: String, nowMs: Long) {
        val text = original.trim()
        val out = translated.trim()
        if (scope.isEmpty() || text.isEmpty() || out.isEmpty()) return
        entries.removeAll { it.scope == scope && it.original == text }
        entries.add(Entry(scope, text, translated, nowMs))
        val limit = maxEntries.coerceAtLeast(1)
        while (entries.size > limit) entries.removeAt(0)
    }

    /** [scope] 안에서 [text] 와 사실상 같은 줄의 번역문을 찾습니다. 가장 비슷한 것 하나. */
    @Synchronized
    fun find(scope: String, text: String, nowMs: Long): String? {
        val target = text.trim()
        if (scope.isEmpty() || target.isEmpty()) return null
        var best: Entry? = null
        var bestScore = -1.0
        for (index in entries.indices.reversed()) {
            val entry = entries[index]
            if (entry.scope != scope) continue
            if (nowMs - entry.atMs > maxAgeMs) continue
            if (!SubtitleMatchPolicy.isSameSubtitle(entry.original, target)) continue
            val score = SubtitleMatchPolicy.similarity(
                VideoAutoPolicy.normalizeText(entry.original),
                VideoAutoPolicy.normalizeText(target)
            )
            if (score > bestScore) {
                bestScore = score
                best = entry
            }
        }
        return best?.translated
    }

    @Synchronized
    fun size(): Int = entries.size

    @Synchronized
    fun clear() {
        entries.clear()
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES = 64
        const val DEFAULT_MAX_AGE_MS = 120_000L
    }
}
