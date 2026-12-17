package com.dsa.test02

/**
 * 번역 결과 캐시(LRU).
 *
 * 같은 화면을 다시 번역하거나 같은 문장이 여러 블록에 들어 있을 때 네트워크를
 * 다시 타지 않게 합니다. 항목 수를 제한해 메모리가 무한정 늘지 않습니다.
 */
class TranslateCache(private val maxEntries: Int = 256) {
    private val entries = object : LinkedHashMap<String, String>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean =
            size > maxEntries
    }

    @Synchronized
    fun get(key: String): String? = entries[key]

    @Synchronized
    fun put(key: String, value: String) {
        entries[key] = value
    }

    @Synchronized
    fun clear() {
        entries.clear()
    }

    @Synchronized
    fun size(): Int = entries.size
}
