package com.dsa.test02

/**
 * v1.24: 마지막으로 성공한 번역을 기억해 두었다가, OCR·번역 API를 다시 부르지 않고
 * 그대로 다시 보여 주는 캐시("방금 번역 다시 보기").
 *
 * - 블록 번역(원문 위치 표시)과 전체 번역(결과 창)을 모두 기억합니다.
 * - 빈 결과(글자를 못 찾음·번역 실패)는 기존 기억을 덮어쓰지 않습니다. 한 번 성공한
 *   번역은 다음 시도가 실패해도 그대로 남아 있어 다시 볼 수 있습니다.
 * - 화면 지문 기반 캐시(`cachedBlocks`)와 달리 화면이 바뀌어도 지워지지 않습니다.
 *
 * Android 클래스에 기대지 않는 순수 코틀린이라 JVM 단위 테스트로 검증합니다.
 */
class TranslationRecall {
    enum class Kind { NONE, BLOCKS, TEXT }

    class Entry(
        val kind: Kind,
        val lineCount: Int,
        val recordedAtMs: Long,
        /** 서비스가 실제 번역 블록 목록이나 번역 문자열을 담아 둡니다. */
        val payload: Any?
    ) {
        val isBlocks: Boolean get() = kind == Kind.BLOCKS
        val isText: Boolean get() = kind == Kind.TEXT
    }

    private var last: Entry? = null

    val isAvailable: Boolean get() = last != null

    val kind: Kind get() = last?.kind ?: Kind.NONE

    fun peek(): Entry? = last

    /** 원문 위치 번역 블록을 기억합니다. 빈 목록이면 기존 기억을 유지합니다. */
    fun recordBlocks(payload: Any?, lineCount: Int, atMs: Long): Entry? {
        if (lineCount <= 0) return last
        val entry = Entry(Kind.BLOCKS, lineCount, atMs, payload)
        last = entry
        return entry
    }

    /** 전체 번역 결과 문자열을 기억합니다. 빈 문자열이면 기존 기억을 유지합니다. */
    fun recordText(payload: Any?, atMs: Long): Entry? {
        if (payload is String && payload.isBlank()) return last
        val entry = Entry(Kind.TEXT, 1, atMs, payload)
        last = entry
        return entry
    }

    /** 메뉴에 붙일 짧은 설명. */
    fun label(): String {
        val entry = last ?: return BASE_LABEL
        return when (entry.kind) {
            Kind.BLOCKS -> "$BASE_LABEL · ${entry.lineCount}줄"
            else -> BASE_LABEL
        }
    }

    fun clear() {
        last = null
    }

    companion object {
        const val BASE_LABEL = "방금 번역 다시 보기"
    }
}
