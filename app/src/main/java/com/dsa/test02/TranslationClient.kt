package com.dsa.test02

import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Executors
import java.util.zip.GZIPInputStream

/**
 * 번역 클라이언트.
 *
 * - 요청마다 스레드를 새로 만들지 않고 고정 크기 풀(4개)을 재사용합니다.
 * - 연결을 매번 새로 열던 것을 없애고 gzip 응답을 받아 전송량을 줄입니다.
 * - 같은 문자열은 캐시에서 바로 돌려주고, 한 번에 여러 블록을 병렬로 번역합니다.
 * - 결과가 들어오는 대로 콜백해 첫 번역문이 빨리 화면에 뜨게 합니다.
 *
 * 번역 엔진([TranslationConfig.engine]):
 * - `auto`: ML Kit 로컬 번역 우선. 모델이 없으면 온라인(사용자 서버 또는 MyMemory)으로
 *   폴백하고, 백그라운드에서 로컬 모델 다운로드를 한 번 시도합니다.
 * - `local`: ML Kit 온디바이스 번역(첫 사용 시 모델 다운로드, 이후 오프라인 가능).
 * - `mymemory`: MyMemory 무료 API.
 * - `baidu`: 바이두 번역 오픈플랫폼(APPID/키, 중국 망 접속 가능).
 * - `google`: Google 비공식 엔드포인트(overlay-translator의 GoogleTranslator 참고).
 * - `custom`: 사용자 서버(MyMemory 형식 `?q=..&langpair=..|..`).
 */
object TranslationClient {
    private const val MAX_PARALLEL = 4
    private const val CONNECT_TIMEOUT_MS = 6_000
    private const val READ_TIMEOUT_MS = 10_000
    private const val BAIDU_ENDPOINT = "https://fanyi-api.baidu.com/api/trans/vip/translate"
    private const val GOOGLE_ENDPOINT = "https://translate.googleapis.com/translate_a/single"

    private val cache = TranslateCache(256)
    private val pool = Executors.newFixedThreadPool(MAX_PARALLEL) { runnable ->
        Thread(runnable, "translation-worker").apply { isDaemon = true }
    }

    fun cached(text: String, config: TranslationConfig): String? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null
        val source = LanguageCatalog.resolveSource(config.sourceLang, trimmed)
        if (source == config.targetLang) return trimmed
        return cache.get(key(trimmed, config, source))
    }

    /** 캐시에 있으면 바로, 없으면 동기로 한 건 번역합니다. 실패하면 null. */
    fun translate(text: String, config: TranslationConfig): String? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null
        val source = LanguageCatalog.resolveSource(config.sourceLang, trimmed)
        if (source == config.targetLang) return trimmed
        cached(trimmed, config)?.let { return it }
        val translated = request(trimmed, config, source)?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        cache.put(key(trimmed, config, source), translated)
        return translated
    }

    /**
     * 여러 문자열을 병렬로 번역합니다. 콜백의 인덱스는 [texts]의 위치이고,
     * 같은 문자열은 한 번만 요청해 결과를 공유합니다. 콜백은 작업 스레드에서
     * 호출되므로 화면 갱신은 호출한 쪽에서 메인 스레드로 넘겨야 합니다.
     */
    fun dispatch(
        texts: List<String>,
        config: TranslationConfig,
        onResult: (index: Int, translated: String?) -> Unit
    ) {
        val groups = LinkedHashMap<String, MutableList<Int>>()
        texts.forEachIndexed { index, text ->
            val key = text.trim()
            if (key.isNotEmpty()) groups.getOrPut(key) { ArrayList() }.add(index)
        }
        for ((text, indexes) in groups) {
            pool.execute {
                val translated = translate(text, config)
                for (index in indexes) onResult(index, translated)
            }
        }
    }

    fun clearCache() {
        cache.clear()
    }

    private fun key(text: String, config: TranslationConfig, source: String): String =
        config.cacheKey() + "\u0000" + source + "\u0000" + text.trim()

    private fun request(text: String, config: TranslationConfig, source: String): String? {
        return when (TranslationEngines.normalize(config.engine)) {
            TranslationEngines.LOCAL ->
                MlKitLocalTranslator.translate(text, source, config.targetLang, allowDownload = true)

            TranslationEngines.AUTO -> {
                val local = MlKitLocalTranslator.translate(
                    text, source, config.targetLang, allowDownload = false
                )
                if (local != null) {
                    local
                } else {
                    MlKitLocalTranslator.requestBackgroundDownload(source, config.targetLang)
                    httpRequest(text, config, source, config.endpoint.trim())
                }
            }

            TranslationEngines.MYMEMORY -> httpRequest(text, config, source, "")
            TranslationEngines.CUSTOM -> httpRequest(text, config, source, config.endpoint.trim())
            TranslationEngines.GOOGLE -> googleRequest(text, source, config.targetLang)
            TranslationEngines.BAIDU -> baiduRequest(
                text, source, config.targetLang, config.baiduAppId.trim(), config.baiduKey.trim()
            )
            else -> httpRequest(text, config, source, config.endpoint.trim())
        }
    }

    // ------------------------------------------------------------ MyMemory / 사용자 서버

    private fun httpRequest(
        text: String,
        config: TranslationConfig,
        source: String,
        endpoint: String
    ): String? {
        var connection: HttpURLConnection? = null
        return try {
            val pair = LanguageCatalog.myMemoryPair(source, config.targetLang)
            connection = URL(EndpointPolicy.buildUrl(endpoint, text, pair))
                .openConnection() as HttpURLConnection
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = READ_TIMEOUT_MS
            connection.requestMethod = "GET"
            connection.setRequestProperty("Accept-Encoding", "gzip")
            connection.setRequestProperty("User-Agent", "test02-screen-translator")
            if (connection.responseCode !in 200..299) return null
            parseMyMemory(readBody(connection))
        } catch (e: Exception) {
            null
        } finally {
            runCatching { connection?.disconnect() }
        }
    }

    private fun parseMyMemory(body: String): String? {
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

    // ------------------------------------------------------------ Google (비공식)

    private fun googleRequest(text: String, source: String, target: String): String? {
        var connection: HttpURLConnection? = null
        return try {
            val url = GOOGLE_ENDPOINT + "?client=gtx" +
                "&sl=" + URLEncoder.encode(LanguageCatalog.googleCode(source), "UTF-8") +
                "&tl=" + URLEncoder.encode(LanguageCatalog.googleCode(target), "UTF-8") +
                "&dt=t&q=" + URLEncoder.encode(text, "UTF-8")
            connection = URL(url).openConnection() as HttpURLConnection
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = READ_TIMEOUT_MS
            connection.requestMethod = "GET"
            connection.setRequestProperty("Accept-Encoding", "gzip")
            connection.setRequestProperty("User-Agent", "Mozilla/5.0 (Android) test02-screen-translator")
            if (connection.responseCode !in 200..299) return null
            val root = JSONArray(readBody(connection))
            val segments = root.optJSONArray(0) ?: return null
            val builder = StringBuilder()
            for (i in 0 until segments.length()) {
                val segment = segments.optJSONArray(i) ?: continue
                val piece = segment.optString(0, "")
                if (piece.isNotEmpty()) builder.append(piece)
            }
            builder.toString().takeIf { it.isNotBlank() }
        } catch (e: Exception) {
            null
        } finally {
            runCatching { connection?.disconnect() }
        }
    }

    // ------------------------------------------------------------ 바이두 번역 오픈플랫폼

    private fun baiduRequest(
        text: String,
        source: String,
        target: String,
        appId: String,
        secretKey: String
    ): String? {
        if (appId.isBlank() || secretKey.isBlank()) return null
        var connection: HttpURLConnection? = null
        return try {
            val salt = System.currentTimeMillis().toString()
            val sign = TranslationSignatures.baiduSign(appId, text, salt, secretKey)
            val form = "q=" + URLEncoder.encode(text, "UTF-8") +
                "&from=" + LanguageCatalog.baiduCode(source) +
                "&to=" + LanguageCatalog.baiduCode(target) +
                "&appid=" + URLEncoder.encode(appId, "UTF-8") +
                "&salt=" + salt +
                "&sign=" + sign
            connection = (URL(BAIDU_ENDPOINT).openConnection() as HttpURLConnection).apply {
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                requestMethod = "POST"
                doOutput = true
                setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                setRequestProperty("Accept-Encoding", "gzip")
                setRequestProperty("User-Agent", "test02-screen-translator")
            }
            connection.outputStream.use { it.write(form.toByteArray(Charsets.UTF_8)) }
            if (connection.responseCode !in 200..299) return null
            val json = JSONObject(readBody(connection))
            if (json.has("error_code") && !json.isNull("error_code")) return null
            val results = json.optJSONArray("trans_result") ?: return null
            val builder = StringBuilder()
            for (i in 0 until results.length()) {
                val item = results.optJSONObject(i) ?: continue
                val dst = item.optString("dst", "")
                if (builder.isNotEmpty()) builder.append('\n')
                builder.append(dst)
            }
            builder.toString().takeIf { it.isNotBlank() }
        } catch (e: Exception) {
            null
        } finally {
            runCatching { connection?.disconnect() }
        }
    }

    private fun readBody(connection: HttpURLConnection): String {
        val stream: InputStream = connection.inputStream
        return if (connection.contentEncoding?.contains("gzip", ignoreCase = true) == true) {
            GZIPInputStream(stream).bufferedReader().readText()
        } else {
            stream.bufferedReader().readText()
        }
    }
}
