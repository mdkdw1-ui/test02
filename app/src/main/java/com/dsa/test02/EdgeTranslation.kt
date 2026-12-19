package com.dsa.test02

/**
 * 마이크로소프트 Edge 무료 번역(키 없음) 요청·응답 규칙.
 *
 * 마이크로소프트는 2026-08경 예전 무료 토큰 발급(`GET https://edge.microsoft.com/translate/auth`,
 * 지금은 404)을 내렸고, 대신 같은 서버의 **무토큰** `POST /translate/translatetext`를 씁니다.
 * 여기서 쓰는 형식(2026-12 직접 호출로 확인):
 *
 * - 요청: `POST https://edge.microsoft.com/translate/translatetext?from=zh-Hans&to=ko`
 *   본문은 **번역할 문자열의 JSON 배열** — `["첫 줄","둘째 줄"]` → 여러 블록을 한 번에 보냅니다.
 *   `from`을 생략하면 자동 감지, `from=auto`는 400이라 반드시 생략합니다.
 * - 응답: 입력과 같은 순서의 배열 — `[{"translations":[{"text":"..."}]}]`
 * - 브라우저 User-Agent가 없으면 400 `Client Browser Version not supported`.
 * - 한 요청의 원문 합계가 약 5만 자를 넘으면 400이므로 [MAX_CHARS_PER_REQUEST]로 나눕니다.
 *
 * 안드로이드 클래스에 기대지 않는 순수 코틀린이라 JVM 단위 테스트로 검증합니다.
 */
object EdgeTranslation {
    const val DEFAULT_ENDPOINT = "https://edge.microsoft.com/translate/translatetext"

    /** 이 헤더가 없으면 400. curl/node 기본 UA도 통과하지만 앱에서는 직접 넣습니다. */
    const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/141.0.0.0 Safari/537.36 Edg/141.0.0.0"

    /** 한 번에 묶는 최대 블록 수(너무 크면 첫 결과가 늦게 뜨고 서버 500이 늘어 30개로 제한). */
    const val MAX_ITEMS_PER_REQUEST = 30

    /** 한 번에 묶는 최대 원문 글자 수(서버 한도 약 5만 자보다 훨씬 보수적으로). */
    const val MAX_CHARS_PER_REQUEST = 2_000

    /**
     * 앱 언어 코드 → Edge 언어 코드. 자동이면 빈 문자열(요청에서 `from` 생략).
     * v1.36: 스페인어·프랑스어 등 확장 언어는 BCP-47 축약형 코드를 그대로 보냅니다.
     */
    fun code(lang: String): String = when (val normalized = LanguageCatalog.normalizeSource(lang)) {
        LanguageCatalog.AUTO -> ""
        LanguageCatalog.ZH -> "zh-Hans"
        else -> normalized
    }

    fun buildUrl(endpoint: String, source: String, target: String): String {
        val raw = endpoint.trim().ifBlank { DEFAULT_ENDPOINT }
        val base = if (raw.startsWith("http://") || raw.startsWith("https://")) raw else "https://$raw"
        val params = ArrayList<String>(2)
        val from = code(source)
        // from=auto는 400이므로 '자동'은 파라미터를 빼서 서버가 감지하게 합니다.
        if (from.isNotEmpty()) params.add("from=$from")
        val to = code(target).ifBlank { "ko" }
        params.add("to=$to")
        val separator = if (base.contains('?')) '&' else '?'
        return base + separator + params.joinToString("&")
    }

    /** 번역할 문자열 배열을 JSON 본문으로 만듭니다(여러 블록을 한 요청에). */
    fun buildBody(texts: List<String>): String {
        val out = StringBuilder()
        out.append('[')
        texts.forEachIndexed { index, text ->
            if (index > 0) out.append(',')
            out.append(MiniJson.quote(text))
        }
        out.append(']')
        return out.toString()
    }

    /**
     * 글자 수·블록 수 한도로 요청 묶음을 나눕니다. 돌려주는 값은 [texts]의 인덱스 목록이라
     * 응답을 원래 순서로 되돌리기 쉽습니다. 한도보다 긴 문자열은 혼자 한 묶음이 됩니다.
     */
    fun planBatches(
        texts: List<String>,
        maxItems: Int = MAX_ITEMS_PER_REQUEST,
        maxChars: Int = MAX_CHARS_PER_REQUEST
    ): List<List<Int>> {
        val batches = ArrayList<List<Int>>()
        var current = ArrayList<Int>()
        var chars = 0
        for (index in texts.indices) {
            val length = texts[index].length
            val full = current.isNotEmpty() && (current.size >= maxItems || chars + length > maxChars)
            if (full) {
                batches.add(current)
                current = ArrayList()
                chars = 0
            }
            current.add(index)
            chars += length
        }
        if (current.isNotEmpty()) batches.add(current)
        return batches
    }

    /**
     * 응답 본문을 입력 개수에 맞춰 펼칩니다. 순서는 입력과 같고, 비었거나 해석할 수 없는
     * 자리는 null로 남겨 호출 쪽이 다음 엔진으로 넘어가게 합니다.
     */
    fun parseResponse(body: String?, expected: Int): List<String?> {
        val out = ArrayList<String?>(expected)
        for (index in 0 until expected) out.add(null)
        if (expected <= 0) return out
        val root = MiniJson.parse(body) as? Json.Arr ?: return out
        val limit = minOf(expected, root.items.size)
        for (index in 0 until limit) {
            val item = root.items[index] as? Json.Obj ?: continue
            val first = item.arrayAt("translations")?.items?.firstOrNull() as? Json.Obj ?: continue
            val text = first.stringAt("text")?.trim()
            if (!text.isNullOrEmpty()) out[index] = text
        }
        return out
    }

    /** 잠깐 기다렸다 다시 보낼 만한 응답인지(과다 요청·서버 오류). */
    fun shouldRetry(status: Int): Boolean = status == 408 || status == 429 || status >= 500

    /**
     * 한 묶음이 통째로 실패했을 때 반으로 쪼개 다시 보내기 위한 분할.
     * 화면 한 줄(긴 문장)이 서버 오류를 부르는 경우에도 나머지 줄은 살립니다.
     */
    fun <T> splitInHalf(items: List<T>): List<List<T>> {
        if (items.size <= 1) return listOf(items)
        val mid = items.size / 2
        return listOf(items.subList(0, mid), items.subList(mid, items.size))
    }
}
