package com.dsa.test02

import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.zip.GZIPInputStream

/**
 * 번역 클라이언트.
 *
 * - 요청마다 스레드를 새로 만들지 않고 고정 크기 풀(4개)을 재사용합니다.
 * - 연결을 매번 새로 열던 것을 없애고 gzip 응답을 받아 전송량을 줄입니다.
 * - 같은 문자열은 캐시에서 바로 돌려주고, 한 번에 여러 블록을 번역합니다.
 * - 결과가 들어오는 대로 콜백해 첫 번역문이 빨리 화면에 뜨게 합니다.
 *
 * 번역 엔진([TranslationConfig.engine]):
 * - `auto`(기본): ML Kit 로컬 번역 우선. 모델이 없으면 **Microsoft Edge 무료 번역**
 *   (키 불필요, 중국 망에서도 동작)으로, 그것도 실패하면 MyMemory로 폴백합니다.
 *   백그라운드에서는 다음 번을 위해 로컬 모델 다운로드를 한 번 시도합니다.
 * - `edge`: Microsoft Edge 무료 번역만(여러 블록을 한 요청에 묶음).
 * - `local`: ML Kit 온디바이스 번역(첫 사용 시 모델 다운로드, 이후 오프라인 가능).
 * - `ai`: 무료 키로 쓰는 AI 번역(OpenAI 호환/Gemini). 키가 비면 자동으로 Edge로 넘어갑니다.
 * - `mymemory` / `baidu` / `google` / `custom`: 해당 엔진 하나만 사용합니다.
 *
 * 여러 블록을 한 번에 넘길 때 [dispatch]는 배치를 지원하는 엔진(`auto`/`edge`/`ai`)에서
 * 블록들을 **요청 한 번(JSON 배열)** 으로 묶어 보냅니다.
 */
object TranslationClient {
    private const val MAX_PARALLEL = 4
    private const val CONNECT_TIMEOUT_MS = 6_000
    private const val READ_TIMEOUT_MS = 10_000
    private const val BAIDU_ENDPOINT = "https://fanyi-api.baidu.com/api/trans/vip/translate"
    private const val GOOGLE_ENDPOINT = "https://translate.googleapis.com/translate_a/single"

    private val cache = TranslateCache(256)
    /** v1.43: OCR 흔들림(1~2글자·문장부호 차이)으로 살짝 달라진 같은 줄의 번역을 재사용하는 메모. */
    private val memo = FuzzyTranslationMemo()
    private val pool = Executors.newFixedThreadPool(MAX_PARALLEL) { runnable ->
        Thread(runnable, "translation-worker").apply { isDaemon = true }
    }

    /**
     * 배치 묶음 안에서 줄을 나눠 보낼 때 쓰는 별도 풀.
     * [pool] 스레드가 자기 풀의 작업을 기다리면(교착) 번역이 멈추므로 분리했습니다.
     */
    private val fanout = Executors.newFixedThreadPool(MAX_PARALLEL) { runnable ->
        Thread(runnable, "translation-fanout").apply { isDaemon = true }
    }

    fun cached(text: String, config: TranslationConfig): String? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null
        // v1.41: 'auto'는 짧은 라틴 라벨 오판 방지 가드를 거쳐 원문 언어를 정합니다.
        val source = AutoLanguageGuard.resolve(config.sourceLang, trimmed)
        if (source == config.targetLang) return trimmed
        val cacheKey = key(trimmed, config, source)
        cache.get(cacheKey)?.let { return it }
        // v1.43: 같은 줄이 OCR 흔들림으로 1~2글자 다르게 읽혔으면 최근 번역을 재사용합니다.
        // 네트워크를 다시 타지 않아 번역문이 흔들리지 않고 속도·배터리도 아낍니다.
        val reused = memo.find(memoScope(config, source), trimmed, System.currentTimeMillis())
        if (reused != null) {
            cache.put(cacheKey, reused)
            return reused
        }
        return null
    }

    /** v1.43: 퍼지 메모의 범위 — 목적지 언어·엔진 묶음이 다르면 절대 섞이지 않게 합니다. */
    private fun memoScope(config: TranslationConfig, source: String): String =
        config.cacheKey() + "|" + source

    /** 캐시에 있으면 바로, 없으면 동기로 한 건 번역합니다. 실패하면 null. */
    fun translate(text: String, config: TranslationConfig): String? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null
        val source = AutoLanguageGuard.resolve(config.sourceLang, trimmed)
        if (source == config.targetLang) return trimmed
        cached(trimmed, config)?.let { return it }
        // v1.37: URL·이메일·날짜·금액·소수·버전 번호와 용어집 용어를 플레이스홀더로 보호해 번역합니다.
        val prepared = prepareForTranslation(trimmed)
        val translated = if (!TextProtectionPolicy.hasTranslatableContent(prepared)) {
            // 전부 보호 토큰뿐이면 번역 요청 없이 바로 원복합니다(용어집은 적용됨).
            restoreForTranslation(prepared.masked, prepared).trim().takeIf { it.isNotEmpty() }
        } else {
            val raw = request(prepared.masked, config, source) ?: return null
            restoreForTranslation(raw, prepared).trim().takeIf { it.isNotEmpty() }
        } ?: return null
        cache.put(key(trimmed, config, source), translated)
        memo.record(memoScope(config, source), trimmed, translated, System.currentTimeMillis())
        return translated
    }

    /**
     * v1.37: [Translator.translateText] 처럼 이미 [TextProtectionPolicy] 로 마스킹된 조각을
     * 추가 마스킹·원복 없이 그대로 번역합니다(원복은 호출 쪽이 전체 토큰 표로 한 번에 합니다).
     * 캐시는 마스킹 문자열 기준이라 서로 다른 원문의 같은 마스킹 조각이 요청을 공유할 수 있고,
     * 플레이스홀더가 남아 있으므로 원문별 원복은 호출 쪽에서 정확히 이루어집니다.
     */
    fun requestMasked(masked: String, config: TranslationConfig, source: String): String? {
        val trimmed = masked.trim()
        if (trimmed.isEmpty()) return null
        if (source == config.targetLang) return trimmed
        val maskedKey = config.cacheKey() + "\u0000" + source + "\u0000" +
            GlossaryHolder.signature() + "\u0000m\u0000" + trimmed
        cache.get(maskedKey)?.let { return it }
        val raw = request(trimmed, config, source)?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        cache.put(maskedKey, raw)
        return raw
    }

    /** v1.37: 원문을 용어집·보호 정책으로 마스킹합니다. */
    private fun prepareForTranslation(
        text: String,
        protectBareNumbers: Boolean = false
    ): TextProtectionPolicy.Prepared {
        val glossary = if (GlossaryHolder.enabled) GlossaryHolder.glossary else null
        return TextProtectionPolicy.prepare(text, glossary, protectBareNumbers)
    }

    /** v1.37: 번역 결과의 플레이스홀더를 원래 값(또는 고정 용어집 번역어)으로 되돌립니다. */
    private fun restoreForTranslation(
        translated: String,
        prepared: TextProtectionPolicy.Prepared
    ): String = TextProtectionPolicy.restore(translated, prepared).text

    /**
     * 여러 문자열을 번역합니다. 콜백의 인덱스는 [texts]의 위치이고,
     * 같은 문자열은 한 번만 요청해 결과를 공유합니다. 콜백은 작업 스레드에서
     * 호출되므로 화면 갱신은 호출한 쪽에서 메인 스레드로 넘겨야 합니다.
     * 모든 인덱스에 대해 정확히 한 번씩 콜백합니다(실패는 null).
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
        if (groups.isEmpty()) return
        if (supportsBatchDispatch(config.engine)) {
            dispatchBatched(groups, config, onResult)
            return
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
        memo.clear()
    }

    /** v1.43: 퍼지 재사용 메모에 있는 항목 수(진단·테스트용). */
    fun memoSize(): Int = memo.size()

    // ------------------------------------------------------------ 캐시 저장/복원 (v1.26)

    /** 앱을 껐다 켜도 재사용할 수 있게 캐시를 문자열로 내보냅니다. */
    fun cacheSnapshot(): String = CacheSnapshot.encode(cache.snapshot())

    /** 저장해 둔 캐시를 채웁니다(한 번만). */
    fun restoreCache(raw: String?) {
        if (restored) return
        restored = true
        val entries = CacheSnapshot.decode(raw)
        if (entries.isNotEmpty()) cache.restore(entries)
    }

    /** 지금 캐시에 있는 문장 수. */
    fun cacheSize(): Int = cache.size()

    /** 캐시 적중률(0~1) — 설정 화면 표시용. */
    fun cacheHitRate(): Float = cache.hitRate()

    private var restored = false

    private fun supportsBatchDispatch(engine: String): Boolean =
        when (TranslationEngines.normalize(engine)) {
            TranslationEngines.AUTO, TranslationEngines.EDGE, TranslationEngines.AI -> true
            else -> false
        }

    // ------------------------------------------------------------ 배치 번역

    /** v1.37: 마스킹된 요청 하나와 그 원문 정보. */
    private data class PendingOriginal(
        val original: String,
        val prepared: TextProtectionPolicy.Prepared,
        val source: String
    )

    /**
     * 블록 여러 개를 한 요청으로 묶어 번역합니다.
     * 캐시 → (자동일 때) 로컬 → 온라인 사슬(Edge 배치 → MyMemory 개별) 순서로
     * 결과가 생기는 대로 콜백합니다.
     *
     * v1.37: 각 원문은 번역 전에 [TextProtectionPolicy] 로 URL·숫자·날짜·용어집을
     * 플레이스홀더로 마스킹합니다. 마스킹 결과가 같은 원문들은 요청 한 번을 공유하고,
     * 원복과 캐시 저장은 원문별로 따로 합니다.
     */
    private fun dispatchBatched(
        groups: Map<String, List<Int>>,
        config: TranslationConfig,
        onResult: (index: Int, translated: String?) -> Unit
    ) {
        val unique = groups.keys.toList()
        val deliver: (String, String?) -> Unit = { text, translated ->
            val indexes = groups[text]
            if (indexes != null) {
                for (index in indexes) onResult(index, translated)
            }
        }
        pool.execute {
            val pending = ArrayList<String>()
            for (text in unique) {
                val hit = cached(text, config)
                if (hit != null) deliver(text, hit) else pending.add(text)
            }
            if (pending.isEmpty()) return@execute

            val byMasked = LinkedHashMap<String, MutableList<PendingOriginal>>()
            val sourceByMasked = HashMap<String, String>()
            // v1.41: 같은 화면 묶음의 긴 라틴 줄들로 화면 지배 언어를 먼저 구해,
            // 짧은 라틴 UI 라벨(OK·Save·Menu·Cancel 등)이 희귀 언어로 오판되지 않게 합니다.
            val dominantLatin = if (
                LanguageCatalog.normalizeSource(config.sourceLang) == LanguageCatalog.AUTO
            ) AutoLanguageGuard.dominantLatinLanguage(pending) else null
            for (text in pending) {
                val protectNums = TranslationEngines.normalize(config.engine) == TranslationEngines.AI
                val prepared = prepareForTranslation(text, protectBareNumbers = protectNums)
                val source = AutoLanguageGuard.resolve(config.sourceLang, text, dominantLatin)
                if (!TextProtectionPolicy.hasTranslatableContent(prepared)) {
                    // 보호 토큰뿐이면 번역 요청 없이 바로 원복합니다(용어집은 적용됨).
                    val final = restoreForTranslation(prepared.masked, prepared)
                        .trim().takeIf { it.isNotEmpty() }
                    if (final != null) {
                        cache.put(key(text, config, source), final)
                        memo.record(memoScope(config, source), text, final, System.currentTimeMillis())
                    }
                    deliver(text, final)
                    continue
                }
                val maskedKey = prepared.masked.trim()
                if (maskedKey.isEmpty()) {
                    deliver(text, null)
                    continue
                }
                byMasked.getOrPut(maskedKey) { ArrayList() }
                    .add(PendingOriginal(text, prepared, source))
                sourceByMasked.putIfAbsent(maskedKey, source)
            }
            if (byMasked.isEmpty()) return@execute

            val maskedDeliver: (String, String?) -> Unit = { masked, raw ->
                val list = byMasked[masked]
                if (list != null) {
                    for (item in list) {
                        val final = if (raw == null) null
                        else restoreForTranslation(raw, item.prepared)
                            .trim().takeIf { it.isNotEmpty() }
                        if (final != null) {
                            cache.put(key(item.original, config, item.source), final)
                            memo.record(
                                memoScope(config, item.source), item.original, final,
                                System.currentTimeMillis()
                            )
                        }
                        deliver(item.original, final)
                    }
                }
            }
            val sourceResolver: (String) -> String = { masked ->
                sourceByMasked[masked] ?: AutoLanguageGuard.resolve(config.sourceLang, masked)
            }
            var remaining: List<String> = byMasked.keys.toList()
            if (TranslationEngines.usesLocalFirst(config.engine)) {
                remaining = localBatch(remaining, config, maskedDeliver, sourceResolver)
            }
            for (engine in TranslationEngines.onlineChain(config.engine)) {
                if (remaining.isEmpty()) break
                remaining = when (engine) {
                    TranslationEngines.EDGE ->
                        edgeBatch(remaining, config, maskedDeliver, sourceResolver)

                    TranslationEngines.AI -> perTextBatch(remaining, config, maskedDeliver, sourceResolver) { text, source ->
                        AiTranslator.translate(text, source, config.targetLang, config)
                    }

                    TranslationEngines.MYMEMORY -> perTextBatch(remaining, config, maskedDeliver, sourceResolver) { text, source ->
                        httpRequest(text, config, source, config.endpoint.trim())
                    }

                    TranslationEngines.GOOGLE -> perTextBatch(remaining, config, maskedDeliver, sourceResolver) { text, source ->
                        googleRequest(text, source, config.targetLang)
                    }

                    TranslationEngines.BAIDU -> perTextBatch(remaining, config, maskedDeliver, sourceResolver) { text, source ->
                        baiduRequest(
                            text, source, config.targetLang,
                            config.baiduAppId.trim(), config.baiduKey.trim()
                        )
                    }

                    TranslationEngines.CUSTOM -> perTextBatch(remaining, config, maskedDeliver, sourceResolver) { text, source ->
                        httpRequest(text, config, source, config.endpoint.trim())
                    }

                    else -> remaining
                }
            }
            // 무료 온라인 엔진이 모두 실패하면(오프라인 등) 이미 받아 둔 로컬 ML Kit 모델로 폴백합니다.
            if (remaining.isNotEmpty() && TranslationEngines.normalize(config.engine) == TranslationEngines.AUTO) {
                remaining = localBatch(remaining, config, maskedDeliver, sourceResolver)
            }
            for (masked in remaining) maskedDeliver(masked, null)
        }
    }

    /** 로컬(ML Kit) 모델이 있는 줄만 번역하고, 나머지는 다음 단계로 넘깁니다. */
    private fun localBatch(
        texts: List<String>,
        config: TranslationConfig,
        deliver: (String, String?) -> Unit,
        resolveSource: (String) -> String
    ): List<String> {
        val translations = poolMap(texts) { text ->
            val source = resolveSource(text)
            MlKitLocalTranslator.translate(
                text, source, config.targetLang, allowDownload = false
            )
        }
        val leftovers = ArrayList<String>()
        texts.forEachIndexed { index, text ->
            val translated = translations.getOrNull(index)?.trim()?.takeIf { it.isNotEmpty() }
            if (translated == null) {
                leftovers.add(text)
            } else {
                deliver(text, translated)
            }
        }
        if (leftovers.isNotEmpty()) {
            val sample = leftovers.first()
            MlKitLocalTranslator.requestBackgroundDownload(
                resolveSource(sample),
                config.targetLang
            )
        }
        return leftovers
    }

    /** Edge에 블록 묶음을 한 요청으로 보냅니다. 실패한 줄만 돌려줍니다. */
    private fun edgeBatch(
        texts: List<String>,
        config: TranslationConfig,
        deliver: (String, String?) -> Unit,
        resolveSource: (String) -> String
    ): List<String> {
        val bySource = LinkedHashMap<String, MutableList<String>>()
        val leftovers = ArrayList<String>()
        for (text in texts) {
            val source = resolveSource(text)
            if (source == config.targetLang) {
                deliver(text, text)
            } else {
                bySource.getOrPut(source) { ArrayList() }.add(text)
            }
        }
        // 원문 언어가 AUTO이고 한자만 있는 줄은 중·일 혼동을 막기 위해 Edge 서버 자동 감지에 맡깁니다.
        val edgeGroups = LinkedHashMap<String, MutableList<String>>()
        for ((source, group) in bySource) {
            if (LanguageCatalog.normalizeSource(config.sourceLang) == LanguageCatalog.AUTO && source == LanguageCatalog.ZH) {
                for (item in group) {
                    val hasOnlyHanCjk = item.any { it in '\u3400'..'\u9FFF' } &&
                        item.none { it in '\u3040'..'\u30FF' || it in '\uAC00'..'\uD7AF' }
                    val edgeSource = if (hasOnlyHanCjk) LanguageCatalog.AUTO else source
                    edgeGroups.getOrPut(edgeSource) { ArrayList() }.add(item)
                }
            } else {
                edgeGroups.getOrPut(source) { ArrayList() }.addAll(group)
            }
        }
        for ((source, group) in edgeGroups) {
            val translations = MicrosoftEdgeTranslator.translateBatch(group, source, config.targetLang)
            group.forEachIndexed { index, text ->
                val translated = translations.getOrNull(index)?.trim()?.takeIf { it.isNotEmpty() }
                if (translated == null) {
                    leftovers.add(text)
                } else {
                    deliver(text, translated)
                }
            }
        }
        return leftovers
    }

    /** 배치가 없는 엔진을 여러 줄에 병렬로 적용합니다. 실패한 줄만 돌려줍니다. */
    private fun perTextBatch(
        texts: List<String>,
        config: TranslationConfig,
        deliver: (String, String?) -> Unit,
        resolveSource: (String) -> String,
        fetcher: (String, String) -> String?
    ): List<String> {
        val jobs = ArrayList<Pair<String, String>>()
        val leftovers = ArrayList<String>()
        for (text in texts) {
            val source = resolveSource(text)
            if (source == config.targetLang) {
                deliver(text, text)
            } else {
                jobs.add(text to source)
            }
        }
        if (jobs.isEmpty()) return leftovers
        val futures = jobs.map { (text, source) -> fanout.submit(Callable { fetcher(text, source) }) }
        jobs.forEachIndexed { index, job ->
            val translated = runCatching { futures[index].get() }.getOrNull()
                ?.trim()?.takeIf { it.isNotEmpty() }
            if (translated == null) {
                leftovers.add(job.first)
            } else {
                deliver(job.first, translated)
            }
        }
        return leftovers
    }

    private fun poolMap(texts: List<String>, mapper: (String) -> String?): List<String?> {
        if (texts.isEmpty()) return emptyList()
        val futures = texts.map { text -> fanout.submit(Callable { mapper(text) }) }
        return futures.map { future -> runCatching { future.get() }.getOrNull() }
    }

    private fun key(text: String, config: TranslationConfig, source: String): String =
        config.cacheKey() + "\u0000" + source + "\u0000" + GlossaryHolder.signature() + "\u0000" + text.trim()

    // ------------------------------------------------------------ 단건 번역

    private fun request(text: String, config: TranslationConfig, source: String): String? {
        return when (TranslationEngines.normalize(config.engine)) {
            TranslationEngines.LOCAL ->
                MlKitLocalTranslator.translate(text, source, config.targetLang, allowDownload = true)

            TranslationEngines.AUTO -> {
                onlineRequest(text, config, source)
                    ?: MlKitLocalTranslator.translate(text, source, config.targetLang, allowDownload = false)
            }

            else -> onlineRequest(text, config, source)
        }
    }

    /** 온라인 사슬([TranslationEngines.onlineChain])을 순서대로 시도합니다. */
    private fun onlineRequest(text: String, config: TranslationConfig, source: String): String? {
        for (engine in TranslationEngines.onlineChain(config.engine)) {
            val translated = when (engine) {
                TranslationEngines.EDGE -> {
                    val edgeSource = if (
                        LanguageCatalog.normalizeSource(config.sourceLang) == LanguageCatalog.AUTO &&
                        source == LanguageCatalog.ZH &&
                        text.any { it in '\u3400'..'\u9FFF' } &&
                        text.none { it in '\u3040'..'\u30FF' || it in '\uAC00'..'\uD7AF' }
                    ) LanguageCatalog.AUTO else source
                    MicrosoftEdgeTranslator.translate(text, edgeSource, config.targetLang)
                }

                TranslationEngines.AI ->
                    AiTranslator.translate(text, source, config.targetLang, config)

                TranslationEngines.MYMEMORY ->
                    httpRequest(text, config, source, config.endpoint.trim())

                TranslationEngines.CUSTOM ->
                    httpRequest(text, config, source, config.endpoint.trim())

                TranslationEngines.GOOGLE -> {
                    val googleSource = if (
                        LanguageCatalog.normalizeSource(config.sourceLang) == LanguageCatalog.AUTO &&
                        source == LanguageCatalog.ZH &&
                        text.any { it in '\u3400'..'\u9FFF' } &&
                        text.none { it in '\u3040'..'\u30FF' || it in '\uAC00'..'\uD7AF' }
                    ) LanguageCatalog.AUTO else source
                    googleRequest(text, googleSource, config.targetLang)
                }

                TranslationEngines.BAIDU ->
                    baiduRequest(
                        text, source, config.targetLang,
                        config.baiduAppId.trim(), config.baiduKey.trim()
                    )

                else -> null
            }
            if (!translated.isNullOrBlank()) return translated
        }
        return null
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
        val json = runCatching { org.json.JSONObject(trimmed) }.getOrNull() ?: return null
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
            val root = org.json.JSONArray(readBody(connection))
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
            val json = org.json.JSONObject(readBody(connection))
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
        // v1.33: 스트림을 닫아(gzip 디코더 포함) 연결 해제 뒤 버퍼가 남지 않게 합니다.
        return if (connection.contentEncoding?.contains("gzip", ignoreCase = true) == true) {
            GZIPInputStream(stream).bufferedReader(Charsets.UTF_8).use { it.readText() }
        } else {
            stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        }
    }
}
