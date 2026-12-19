package com.dsa.test02

/**
 * v1.36: 번역 단어장·메모 저장소(순수 코틀린).
 *
 * 번역 결과 창·최근 기록·카드에서 마음에 드는 원문/번역을 저장해 두고,
 * 나중에 메모 패널에서 다시 보기·복사·읽어주기·삭제·검색합니다.
 *
 * - 같은 원문+번역은 중복으로 쌓지 않고 맨 위로 올립니다.
 * - [capacity] 로 개수를 제한해 메모리가 무한정 늘지 않습니다.
 * - [encode]/[decode] 로 SharedPreferences 에 JSON 문자열로 남깁니다.
 *   파싱 실패는 빈 단어장으로 안전하게 돌려줍니다.
 *
 * Android 클래스에 기대지 않아 JVM 단위 테스트([V136LogicTest])로 검증합니다.
 */
data class MemoEntry(
    val original: String,
    val translated: String,
    val note: String = "",
    /** 어디서 저장했는지: `원문 위치` / `전체 화면` / `기록` 등. */
    val source: String = "",
    val savedAtMs: Long = 0L
) {
    /** 목록에 보여 줄 한 줄 미리보기(길면 말줄임). */
    fun preview(maxChars: Int = PREVIEW_CHARS): String {
        val flat = translated.replace('\n', ' ').trim().ifEmpty { original.replace('\n', ' ').trim() }
        if (flat.length <= maxChars) return flat
        return flat.substring(0, maxChars).trimEnd() + "…"
    }

    /** 복사용 원문+번역 한 덩어리. */
    fun combined(): String = when {
        original.isBlank() -> translated
        translated.isBlank() -> original
        else -> "$original\n$translated"
    }.let { body -> if (note.isBlank()) body else "$body\n메모: $note" }

    companion object {
        const val PREVIEW_CHARS = 40
    }
}

class MemoBook(private val capacity: Int = DEFAULT_CAPACITY) {
    private val items = ArrayList<MemoEntry>(capacity)

    val size: Int get() = items.size

    val isEmpty: Boolean get() = items.isEmpty()

    /** 최신이 앞에 오는 목록 사본. */
    fun entries(): List<MemoEntry> = ArrayList(items)

    /**
     * 원문/번역/메모를 저장합니다. 둘 다 비어 있으면 아무것도 하지 않고 null.
     * 같은 원문+번역이 이미 있으면 지우고 맨 위로 올립니다.
     */
    fun add(
        original: String,
        translated: String,
        note: String = "",
        source: String = "",
        atMs: Long = 0L
    ): MemoEntry? {
        val o = original.trim()
        val t = translated.trim()
        if (o.isEmpty() && t.isEmpty()) return null
        val existing = items.indexOfFirst { it.original == o && it.translated == t }
        if (existing >= 0) items.removeAt(existing)
        val entry = MemoEntry(o, t, note.trim(), source.trim(), atMs)
        items.add(0, entry)
        while (items.size > capacity) items.removeAt(items.size - 1)
        return entry
    }

    /** 인덱스(최신=0) 항목을 지웁니다. 범위 밖이면 false. */
    fun removeAt(index: Int): Boolean {
        if (index !in items.indices) return false
        items.removeAt(index)
        return true
    }

    fun clear() {
        items.clear()
    }

    /** 원문·번역·메모에서 대소문자 무시 부분 일치 검색. 빈 검색어면 전체. */
    fun search(query: String): List<MemoEntry> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return entries()
        return items.filter { entry ->
            entry.original.lowercase().contains(q) ||
                entry.translated.lowercase().contains(q) ||
                entry.note.lowercase().contains(q)
        }
    }

    /** 보이는 단어장 전체를 복사용 문자열로(빈 줄로 구분). */
    fun allText(query: String = "", separator: String = "\n\n"): String =
        search(query).joinToString(separator) { it.combined() }.trim()

    /** JSON 문자열로 직렬화합니다. */
    fun encode(): String {
        val out = StringBuilder()
        out.append('[')
        items.forEachIndexed { index, entry ->
            if (index > 0) out.append(',')
            out.append('{')
            out.append("\"o\":").append(MiniJson.quote(entry.original)).append(',')
            out.append("\"t\":").append(MiniJson.quote(entry.translated)).append(',')
            out.append("\"n\":").append(MiniJson.quote(entry.note)).append(',')
            out.append("\"s\":").append(MiniJson.quote(entry.source)).append(',')
            out.append("\"at\":").append(entry.savedAtMs)
            out.append('}')
        }
        out.append(']')
        return out.toString()
    }

    companion object {
        const val DEFAULT_CAPACITY = 100

        /** [json] 에서 단어장을 복원합니다. 형식이 깨졌으면 빈 단어장. */
        fun decode(json: String?, capacity: Int = DEFAULT_CAPACITY): MemoBook {
            val book = MemoBook(capacity)
            val root = MiniJson.parse(json) as? Json.Arr ?: return book
            for (item in root.items) {
                val obj = item as? Json.Obj ?: continue
                val original = obj.stringAt("o").orEmpty()
                val translated = obj.stringAt("t").orEmpty()
                if (original.isBlank() && translated.isBlank()) continue
                val note = obj.stringAt("n").orEmpty()
                val source = obj.stringAt("s").orEmpty()
                val at = (obj.child("at") as? Json.Num)?.value?.toLong() ?: 0L
                // decode 는 저장된 순서(최신이 앞)를 그대로 유지합니다.
                if (book.items.size < capacity) {
                    book.items.add(MemoEntry(original, translated, note, source, at))
                }
            }
            return book
        }
    }
}
