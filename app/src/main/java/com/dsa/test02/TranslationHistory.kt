package com.dsa.test02

/**
 * v1.26: 최근 번역 기록.
 *
 * v1.25까지는 '방금 번역 다시 보기'로 **마지막 한 건**만 되살릴 수 있었습니다. v1.26은
 * 최근 [DEFAULT_CAPACITY]건을 남겨 두고, 플로팅 메뉴의 '최근 번역 기록'에서 골라
 * 다시 보거나 클립보드로 복사할 수 있게 합니다.
 *
 * - 블록 번역은 줄 단위로 기억해 두었다가, 다시 볼 때는 블록 목록으로, 복사할 때는
 *   줄바꿈으로 이은 문자열로 돌려줍니다.
 * - 같은 내용을 연달아 번역하면(같은 화면 재번역) 중복으로 쌓지 않고 맨 위로 올립니다.
 * - 용량은 [capacity]로 제한해 메모리가 무한정 늘지 않습니다.
 *
 * Android 클래스에 기대지 않는 순수 코틀린이라 JVM 단위 테스트로 검증합니다.
 */
class TranslationHistory(private val capacity: Int = DEFAULT_CAPACITY) {
    enum class Kind { BLOCKS, TEXT }

    class Entry(
        val kind: Kind,
        /** 복사용 번역문(블록이면 줄바꿈으로 이은 문자열). */
        val translated: String,
        /** 복사용 원문(블록이면 줄바꿈으로 이은 문자열). 없으면 빈 문자열. */
        val original: String,
        val lineCount: Int,
        val atMs: Long,
        /** 블록 번역일 때 원래 블록 목록(다시 그릴 때 씁니다). */
        val payload: Any?
    ) {
        val isBlocks: Boolean get() = kind == Kind.BLOCKS

        /** 목록에 보여 줄 한 줄 미리보기(길면 말줄임). */
        fun preview(maxChars: Int = PREVIEW_CHARS): String {
            val flat = translated.replace('\n', ' ').trim()
            if (flat.length <= maxChars) return flat
            return flat.substring(0, maxChars).trimEnd() + "…"
        }

        companion object {
            const val PREVIEW_CHARS = 42
        }
    }

    private val items = ArrayList<Entry>(capacity)

    val size: Int get() = items.size

    val isEmpty: Boolean get() = items.isEmpty()

    fun clear() {
        items.clear()
    }

    /** 최신이 앞에 오는 목록 사본. */
    fun entries(): List<Entry> = ArrayList(items)

    /**
     * v1.33: 기록 패널의 필터 칩(전체 / 원문 위치 / 전체 화면).
     * 창이 포커스를 받지 않는 오버레이라 키보드 검색 대신 종류별 필터로 빠르게 좁혀 봅니다.
     */
    enum class Filter(val label: String) {
        ALL("전체"),
        BLOCKS("원문 위치"),
        TEXT("전체 화면")
    }

    /** [filter] 종류에 맞는 기록만 최신순으로 돌려줍니다. */
    fun entries(filter: Filter): List<Entry> = when (filter) {
        Filter.ALL -> ArrayList(items)
        Filter.BLOCKS -> items.filter { it.kind == Kind.BLOCKS }
        Filter.TEXT -> items.filter { it.kind == Kind.TEXT }
    }

    /**
     * v1.36: 최근 기록 검색 — 원문·번역문에서 대소문자 무시 부분 일치.
     * 빈 검색어면 [filter] 결과 전체를 돌려줍니다.
     */
    fun search(query: String, filter: Filter = Filter.ALL): List<Entry> {
        val q = query.trim().lowercase()
        val base = entries(filter)
        if (q.isEmpty()) return base
        return base.filter { entry ->
            entry.translated.lowercase().contains(q) || entry.original.lowercase().contains(q)
        }
    }

    /** v1.36: 필터+검색어를 함께 적용한 목록. */
    fun entries(filter: Filter, query: String): List<Entry> = search(query, filter)

    /** v1.33: 패널의 '전체 복사' — 보이는 기록의 번역문을 빈 줄로 이어 돌려줍니다. */
    fun allTranslatedText(filter: Filter = Filter.ALL, separator: String = "\n\n"): String =
        entries(filter).joinToString(separator) { it.translated }.trim()

    /** v1.36: 검색어까지 적용한 '전체 복사' 본문. */
    fun searchTranslatedText(query: String, filter: Filter = Filter.ALL, separator: String = "\n\n"): String =
        search(query, filter).joinToString(separator) { it.translated }.trim()

    fun newest(): Entry? = items.firstOrNull()

    /** 블록 번역을 기억합니다. 빈 결과는 무시합니다. */
    fun addBlocks(blocks: List<TranslatedBlock>, atMs: Long): Entry? {
        if (blocks.isEmpty()) return null
        val translated = blocks.joinToString("\n") { it.translated }
        val original = blocks.joinToString("\n") { it.original }
        if (translated.isBlank()) return null
        return push(
            Entry(
                kind = Kind.BLOCKS,
                translated = translated,
                original = original,
                lineCount = blocks.size,
                atMs = atMs,
                payload = blocks
            )
        )
    }

    /** 전체 번역(문자열)을 기억합니다. 빈 결과는 무시합니다. */
    fun addText(translated: String, original: String, atMs: Long): Entry? {
        if (translated.isBlank()) return null
        return push(
            Entry(
                kind = Kind.TEXT,
                translated = translated,
                original = original,
                lineCount = 1,
                atMs = atMs,
                payload = translated
            )
        )
    }

    private fun push(entry: Entry): Entry {
        // 같은 번역문이 이미 있으면 지우고 맨 위로 올립니다(재번역 시 중복 방지).
        val existing = items.indexOfFirst { it.translated == entry.translated }
        if (existing >= 0) items.removeAt(existing)
        items.add(0, entry)
        while (items.size > capacity) items.removeAt(items.size - 1)
        return entry
    }

    companion object {
        const val DEFAULT_CAPACITY = 20

        /** "방금", "12초 전", "3분 전", "2시간 전", "1일 전". */
        fun timeAgo(nowMs: Long, atMs: Long): String {
            val delta = (nowMs - atMs).coerceAtLeast(0L)
            return when {
                delta < 5_000L -> "방금"
                delta < 60_000L -> "${delta / 1_000L}초 전"
                delta < 3_600_000L -> "${delta / 60_000L}분 전"
                delta < 86_400_000L -> "${delta / 3_600_000L}시간 전"
                else -> "${delta / 86_400_000L}일 전"
            }
        }

        /** 목록 한 줄의 제목: "3분 전 · 5줄". */
        fun rowLabel(entry: Entry, nowMs: Long): String {
            val head = timeAgo(nowMs, entry.atMs)
            return if (entry.isBlocks) "$head · ${entry.lineCount}줄" else head
        }
    }
}
