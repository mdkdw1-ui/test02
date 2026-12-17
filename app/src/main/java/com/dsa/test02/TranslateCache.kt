package com.dsa.test02

import java.util.Base64

/**
 * 번역 결과 캐시(LRU).
 *
 * 같은 화면을 다시 번역하거나 같은 문장이 여러 블록에 들어 있을 때 네트워크를
 * 다시 타지 않게 합니다. 항목 수를 제한해 메모리가 무한정 늘지 않습니다.
 *
 * v1.26: 앱을 껐다 켜도 자주 쓰는 문장이 남도록 [snapshot]/[restore]로 저장·복원하고
 * ([CacheSnapshot]), 적중/빗나간 횟수를 세어 설정 화면에 보여 줍니다.
 */
class TranslateCache(private val maxEntries: Int = 256) {
    private val entries = object : LinkedHashMap<String, String>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean =
            size > maxEntries
    }

    private var hits = 0
    private var misses = 0

    @Synchronized
    fun get(key: String): String? {
        val value = entries[key]
        if (value == null) misses++ else hits++
        return value
    }

    @Synchronized
    fun put(key: String, value: String) {
        entries[key] = value
    }

    @Synchronized
    fun clear() {
        entries.clear()
        hits = 0
        misses = 0
    }

    @Synchronized
    fun size(): Int = entries.size

    @Synchronized
    fun hitCount(): Int = hits

    @Synchronized
    fun missCount(): Int = misses

    /** 적중률(0~1). 조회가 없으면 0. */
    @Synchronized
    fun hitRate(): Float {
        val total = hits + misses
        return if (total <= 0) 0f else hits.toFloat() / total
    }

    /** 저장용 사본(LRU 순서: 오래된 것 → 최신). */
    @Synchronized
    fun snapshot(): List<Pair<String, String>> = entries.entries.map { it.key to it.value }

    /** 저장해 둔 사본을 채웁니다(이미 있는 항목은 최신으로 올립니다). */
    @Synchronized
    fun restore(entriesFromDisk: List<Pair<String, String>>) {
        for ((key, value) in entriesFromDisk) {
            if (key.isEmpty() || value.isEmpty()) continue
            entries[key] = value
        }
    }
}

/**
 * v1.26: 번역 캐시를 앱 재시작 뒤에도 쓰도록 문자열로 저장/복원합니다.
 *
 * 형식은 한 줄에 하나씩 `base64(key)\tbase64(value)` 입니다. 키에는 `\u0000`·`|` 같은
 * 구분자가 들어가므로 base64로 감쌉니다(줄바꿈·탭 충돌 없음). 깨진 줄은 조용히 건너뜁니다.
 *
 * Android 클래스에 기대지 않는 순수 코틀린이라 JVM 단위 테스트로 검증합니다.
 */
object CacheSnapshot {
    const val HEADER = "v1.26-cache"
    const val MAX_ENTRIES = 200
    /** 저장 문자열 상한(문자). 넘으면 오래된 항목부터 버립니다. */
    const val MAX_CHARS = 180_000

    fun encode(entries: List<Pair<String, String>>, maxEntries: Int = MAX_ENTRIES): String {
        if (entries.isEmpty()) return ""
        val tail = entries.takeLast(maxEntries)
        val builder = StringBuilder(HEADER).append('\n')
        for ((key, value) in tail) {
            val line = encodeField(key) + "\t" + encodeField(value)
            if (builder.length + line.length + 1 > MAX_CHARS) break
            builder.append(line).append('\n')
        }
        return builder.toString()
    }

    fun decode(raw: String?): List<Pair<String, String>> {
        if (raw.isNullOrBlank()) return emptyList()
        val lines = raw.split('\n')
        if (lines.isEmpty() || lines[0] != HEADER) return emptyList()
        val out = ArrayList<Pair<String, String>>()
        for (index in 1 until lines.size) {
            val line = lines[index]
            if (line.isEmpty()) continue
            val tab = line.indexOf('\t')
            if (tab <= 0 || tab >= line.length - 1) continue
            val key = decodeField(line.substring(0, tab)) ?: continue
            val value = decodeField(line.substring(tab + 1)) ?: continue
            if (key.isEmpty() || value.isEmpty()) continue
            out.add(key to value)
        }
        return out
    }

    private fun encodeField(value: String): String =
        Base64.getEncoder().encodeToString(value.toByteArray(Charsets.UTF_8))

    private fun decodeField(value: String): String? = runCatching {
        String(Base64.getDecoder().decode(value), Charsets.UTF_8)
    }.getOrNull()
}
