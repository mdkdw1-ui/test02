package com.dsa.test02

import org.json.JSONObject
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.zip.GZIPInputStream

/**
 * 번역 HTTP 클라이언트.
 *
 * - 요청마다 스레드를 새로 만들지 않고 고정 크기 풀(4개)을 재사용합니다.
 * - 연결을 매번 새로 열던 것을 없애고 gzip 응답을 받아 전송량을 줄입니다.
 * - 같은 문자열은 캐시에서 바로 돌려주고, 한 번에 여러 블록을 병렬로 번역합니다.
 * - 결과가 들어오는 대로 콜백해 첫 번역문이 빨리 화면에 뜨게 합니다.
 */
object TranslationClient {
    private const val MAX_PARALLEL = 4
    private const val CONNECT_TIMEOUT_MS = 6_000
    private const val READ_TIMEOUT_MS = 10_000

    private val cache = TranslateCache(256)
    private val pool = Executors.newFixedThreadPool(MAX_PARALLEL) { runnable ->
        Thread(runnable, "translation-worker").apply { isDaemon = true }
    }

    fun cached(text: String, endpoint: String): String? = cache.get(key(text, endpoint))

    /** 캐시에 있으면 바로, 없으면 동기로 한 건 번역합니다. 실패하면 null. */
    fun translate(text: String, endpoint: String): String? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null
        cached(trimmed, endpoint)?.let { return it }
        val translated = request(trimmed, endpoint) ?: return null
        cache.put(key(trimmed, endpoint), translated)
        return translated
    }

    /**
     * 여러 문자열을 병렬로 번역합니다. 콜백의 인덱스는 [texts]의 위치이고,
     * 같은 문자열은 한 번만 요청해 결과를 공유합니다. 콜백은 작업 스레드에서
     * 호출되므로 화면 갱신은 호출한 쪽에서 메인 스레드로 넘겨야 합니다.
     */
    fun dispatch(
        texts: List<String>,
        endpoint: String,
        onResult: (index: Int, translated: String?) -> Unit
    ) {
        val groups = LinkedHashMap<String, MutableList<Int>>()
        texts.forEachIndexed { index, text ->
            val key = text.trim()
            if (key.isNotEmpty()) groups.getOrPut(key) { ArrayList() }.add(index)
        }
        for ((text, indexes) in groups) {
            pool.execute {
                val translated = translate(text, endpoint)
                for (index in indexes) onResult(index, translated)
            }
        }
    }

    private fun key(text: String, endpoint: String): String {
        val server = if (endpoint.isBlank()) "default" else endpoint.trim()
        return server + "\u0000" + EndpointPolicy.DEFAULT_PAIR + "\u0000" + text.trim()
    }

    private fun request(text: String, endpoint: String): String? {
        var connection: HttpURLConnection? = null
        return try {
            connection = URL(EndpointPolicy.buildUrl(endpoint, text)).openConnection() as HttpURLConnection
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = READ_TIMEOUT_MS
            connection.requestMethod = "GET"
            connection.setRequestProperty("Accept-Encoding", "gzip")
            connection.setRequestProperty("User-Agent", "test02-screen-translator")
            if (connection.responseCode !in 200..299) return null
            val stream: InputStream = connection.inputStream
            val body = if (connection.contentEncoding?.contains("gzip", ignoreCase = true) == true) {
                GZIPInputStream(stream).bufferedReader().readText()
            } else {
                stream.bufferedReader().readText()
            }
            parse(body)
        } catch (e: Exception) {
            null
        } finally {
            runCatching { connection?.disconnect() }
        }
    }

    private fun parse(body: String): String? {
        val trimmed = body.trim()
        if (trimmed.isEmpty()) return null
        if (!trimmed.startsWith("{")) return trimmed
        val json = runCatching { JSONObject(trimmed) }.getOrNull() ?: return null
        val text = json.optJSONObject("responseData")?.optString("translatedText").orEmpty()
        if (text.isBlank()) return null
        if (text.contains("MYMEMORY WARNING", ignoreCase = true) ||
            text.contains("QUERY LENGTH LIMIT", ignoreCase = true) ||
            text.contains("INVALID LANGUAGE PAIR", ignoreCase = true)
        ) {
            return null
        }
        return text
    }
}
