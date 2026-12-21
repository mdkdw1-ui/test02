package com.dsa.test02

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.21: 무료·노키 Microsoft Edge 번역(배치) + 무료 AI 번역 옵션의 순수 로직 검증.
 * 실제 네트워크는 타지 않고, 요청 형식·응답 해석·묶음 나누기·폴백 순서만 봅니다.
 */
class EdgeTranslationTest {

    // ------------------------------------------------------------ MiniJson

    @Test
    fun miniJsonParsesObjectsArraysAndEscapes() {
        val root = MiniJson.parse(
            "{\"a\":[1,2.5,true,false,null],\"b\":{\"c\":\"d\"},\"s\":\"x\\\"y\\nz\"}"
        )
        assertTrue(root is Json.Obj)
        val array = root!!.arrayAt("a")
        assertEquals(5, array?.items?.size)
        assertEquals(1.0, (array!!.items[0] as Json.Num).value, 0.0001)
        assertEquals(2.5, (array.items[1] as Json.Num).value, 0.0001)
        assertEquals(Json.Bool(true), array.items[2])
        assertEquals(Json.Null, array.items[4])
        assertEquals("d", root.objectAt("b")?.stringAt("c"))
        assertEquals("x\"y\nz", root.stringAt("s"))
    }

    @Test
    fun miniJsonParsesUnicodeEscapes() {
        val root = MiniJson.parse("[\"\\uc548\\ub155\"]")
        assertEquals("안녕", (root as Json.Arr).items.first().let { (it as Json.Str).value })
    }

    @Test
    fun miniJsonReturnsNullForBrokenInput() {
        assertNull(MiniJson.parse(""))
        assertNull(MiniJson.parse("{"))
        assertNull(MiniJson.parse("[1,2"))
        assertNull(MiniJson.parse("not json"))
    }

    @Test
    fun miniJsonQuoteRoundTrips() {
        val value = "따옴표 \" 와 역슬래시 \\ 와 줄바꿈\n끝"
        val quoted = MiniJson.quote(value)
        assertEquals(value, (MiniJson.parse(quoted) as Json.Str).value)
        assertTrue(quoted.startsWith("\"") && quoted.endsWith("\""))
        // 제어문자는 \uXXXX 로 나가야 JSON이 깨지지 않습니다.
        assertTrue(MiniJson.quote("a\u0001b").contains("\\u0001"))
    }

    // ------------------------------------------------------------ Edge 언어 코드·URL

    @Test
    fun mapsLanguagesToEdgeCodes() {
        assertEquals("zh-Hans", EdgeTranslation.code("zh"))
        assertEquals("en", EdgeTranslation.code("en"))
        assertEquals("ja", EdgeTranslation.code("ja"))
        assertEquals("ko", EdgeTranslation.code("ko"))
        assertEquals("", EdgeTranslation.code("auto"))
    }

    @Test
    fun omitsFromParameterForAutoDetect() {
        val url = EdgeTranslation.buildUrl("", LanguageCatalog.AUTO, LanguageCatalog.KO)
        assertEquals(EdgeTranslation.DEFAULT_ENDPOINT + "?to=ko", url)
    }

    @Test
    fun buildsUrlWithLanguagePairAndKeepsExistingQuery() {
        assertEquals(
            EdgeTranslation.DEFAULT_ENDPOINT + "?from=zh-Hans&to=ko",
            EdgeTranslation.buildUrl("", LanguageCatalog.ZH, LanguageCatalog.KO)
        )
        assertEquals(
            "https://example.com/translate?x=1&from=en&to=ja",
            EdgeTranslation.buildUrl("https://example.com/translate?x=1", LanguageCatalog.EN, LanguageCatalog.JA)
        )
        // 스킴이 빠진 주소도 받아 줍니다.
        assertTrue(
            EdgeTranslation.buildUrl("example.com/t", "zh", "ko").startsWith("https://example.com/t?")
        )
    }

    @Test
    fun buildsJsonArrayBody() {
        assertEquals("[]", EdgeTranslation.buildBody(emptyList()))
        assertEquals("[\"a\",\"b\"]", EdgeTranslation.buildBody(listOf("a", "b")))
        assertEquals(
            "[\"그는 \\\"안녕\\\"이라고 했다\"]",
            EdgeTranslation.buildBody(listOf("그는 \"안녕\"이라고 했다"))
        )
        // 만든 본문은 그대로 다시 읽혀야 합니다(서버가 받는 형식).
        val original = listOf("메뉴\n어디", "탭 \"설정\"")
        val parsed = (MiniJson.parse(EdgeTranslation.buildBody(original)) as Json.Arr).items
        assertEquals(original, parsed.map { (it as Json.Str).value })
    }

    // ------------------------------------------------------------ 배치 나누기

    @Test
    fun planBatchesReturnsNothingForEmptyInput() {
        assertTrue(EdgeTranslation.planBatches(emptyList()).isEmpty())
    }

    @Test
    fun planBatchesKeepsSmallScreensInOneRequest() {
        val batches = EdgeTranslation.planBatches(listOf("a", "b", "c"))
        assertEquals(1, batches.size)
        assertEquals(listOf(0, 1, 2), batches[0])
    }

    @Test
    fun planBatchesSplitsByItemCount() {
        val batches = EdgeTranslation.planBatches(listOf("a", "b", "c", "d", "e"), maxItems = 2, maxChars = 10_000)
        assertEquals(3, batches.size)
        assertEquals(listOf(0, 1), batches[0])
        assertEquals(listOf(2, 3), batches[1])
        assertEquals(listOf(4), batches[2])
    }

    @Test
    fun planBatchesSplitsByCharacterBudget() {
        val batches = EdgeTranslation.planBatches(
            listOf("aaa", "bbb", "ccc"),
            maxItems = 10,
            maxChars = 6
        )
        assertEquals(2, batches.size)
        assertEquals(listOf(0, 1), batches[0])
        assertEquals(listOf(2), batches[1])
    }

    @Test
    fun planBatchesKeepsOversizedLineAlone() {
        val batches = EdgeTranslation.planBatches(listOf("x".repeat(50)), maxItems = 10, maxChars = 10)
        assertEquals(1, batches.size)
        assertEquals(listOf(0), batches[0])
    }

    @Test
    fun splitInHalfFeedsTheRetryPath() {
        assertEquals(
            listOf(listOf("a", "b"), listOf("c", "d")),
            EdgeTranslation.splitInHalf(listOf("a", "b", "c", "d"))
        )
        assertEquals(listOf(listOf("a"), listOf("b", "c")), EdgeTranslation.splitInHalf(listOf("a", "b", "c")))
        assertEquals(listOf(listOf("a")), EdgeTranslation.splitInHalf(listOf("a")))
        assertTrue(EdgeTranslation.splitInHalf(emptyList<String>()).first().isEmpty())
    }

    @Test
    fun defaultBatchLimitsKeepScreensToAFewRequests() {
        assertTrue(EdgeTranslation.MAX_ITEMS_PER_REQUEST <= 40)
        assertTrue(EdgeTranslation.MAX_CHARS_PER_REQUEST <= 4_000)
        // 흔한 40줄 화면은 요청 두 번 이내로 끝납니다.
        val lines = (1..40).map { "줄$it" }
        assertTrue(EdgeTranslation.planBatches(lines).size in 2..3)
        // 아주 긴 한 줄도 혼자 한 요청으로는 나가야 합니다.
        val long = listOf("가".repeat(EdgeTranslation.MAX_CHARS_PER_REQUEST * 2))
        assertEquals(listOf(listOf(0)), EdgeTranslation.planBatches(long))
    }

    // ------------------------------------------------------------ 응답 해석

    private val edgeSample = "[" +
        "{\"translations\":[{\"text\":\"안녕하세요, 월드, 오늘 날씨가 정말 좋아요.\",\"to\":\"ko\"," +
        "\"sentLen\":{\"srcSentLen\":[12],\"transSentLen\":[25]}}]}," +
        "{\"translations\":[{\"text\":\"메뉴는 어디 있어?\",\"to\":\"ko\"}]}," +
        "{\"translations\":[{\"text\":\"화장실\",\"to\":\"ko\"}]}" +
        "]"

    @Test
    fun parsesEdgeResponseInInputOrder() {
        val parsed = EdgeTranslation.parseResponse(edgeSample, 3)
        assertEquals(3, parsed.size)
        assertEquals("안녕하세요, 월드, 오늘 날씨가 정말 좋아요.", parsed[0])
        assertEquals("메뉴는 어디 있어?", parsed[1])
        assertEquals("화장실", parsed[2])
    }

    @Test
    fun parseKeepsMissingSlotsAsNull() {
        val parsed = EdgeTranslation.parseResponse(edgeSample, 5)
        assertEquals(5, parsed.size)
        assertEquals("화장실", parsed[2])
        assertNull(parsed[3])
        assertNull(parsed[4])
        // 기대 개수가 더 적으면 넘치는 응답은 버립니다.
        assertEquals(2, EdgeTranslation.parseResponse(edgeSample, 2).size)
    }

    @Test
    fun parseReturnsNullsForErrorOrEmptyBody() {
        val error = EdgeTranslation.parseResponse(
            "{\"error\":{\"code\":400,\"message\":\"bad\"}}", 2
        )
        assertEquals(listOf<String?>(null, null), error)
        assertEquals(listOf<String?>(null, null), EdgeTranslation.parseResponse("", 2))
        assertEquals(listOf<String?>(null), EdgeTranslation.parseResponse("[]", 1))
        // 번역문이 비어 있는 자리는 다음 엔진으로 넘깁니다.
        assertEquals(
            listOf<String?>(null),
            EdgeTranslation.parseResponse("[{\"translations\":[{\"text\":\"   \"}]}]", 1)
        )
    }

    @Test
    fun retriesOnlyOnTransientStatuses() {
        assertTrue(EdgeTranslation.shouldRetry(429))
        assertTrue(EdgeTranslation.shouldRetry(500))
        assertTrue(EdgeTranslation.shouldRetry(503))
        assertFalse(EdgeTranslation.shouldRetry(400))
        assertFalse(EdgeTranslation.shouldRetry(403))
        assertFalse(EdgeTranslation.shouldRetry(200))
    }

    // ------------------------------------------------------------ 엔진 사슬

    @Test
    fun autoFallsBackFromEdgeToMyMemory() {
        assertEquals(listOf(TranslationEngines.EDGE, TranslationEngines.GOOGLE, TranslationEngines.MYMEMORY), TranslationEngines.onlineChain(TranslationEngines.AUTO))
        assertEquals(listOf(TranslationEngines.EDGE, TranslationEngines.GOOGLE, TranslationEngines.MYMEMORY), TranslationEngines.onlineChain(TranslationEngines.EDGE))
        assertEquals(
            listOf(TranslationEngines.AI, TranslationEngines.EDGE, TranslationEngines.MYMEMORY),
            TranslationEngines.onlineChain(TranslationEngines.AI)
        )
        assertTrue(TranslationEngines.onlineChain(TranslationEngines.LOCAL).isEmpty())
        assertEquals(listOf(TranslationEngines.MYMEMORY), TranslationEngines.onlineChain(TranslationEngines.MYMEMORY))
    }

    @Test
    fun engineListExposesFreeEngines() {
        assertTrue(TranslationEngines.all.contains(TranslationEngines.EDGE))
        assertTrue(TranslationEngines.all.contains(TranslationEngines.AI))
        assertEquals(TranslationEngines.AUTO, TranslationEngines.all.first())
        assertTrue(TranslationEngines.displayName(TranslationEngines.EDGE).contains("Edge"))
        assertTrue(TranslationEngines.displayName(TranslationEngines.EDGE).contains("무료"))
        assertEquals(TranslationEngines.AUTO, TranslationEngines.normalize("edge?"))
        assertEquals(TranslationEngines.EDGE, TranslationEngines.normalize(" EDGE "))
        assertFalse(TranslationEngines.usesLocalFirst(TranslationEngines.AUTO))
        assertFalse(TranslationEngines.usesLocalFirst(TranslationEngines.EDGE))
    }

    @Test
    fun configCacheKeySeparatesEnginesAndAiSettings() {
        val base = TranslationConfig(engine = TranslationEngines.EDGE)
        val auto = TranslationConfig(engine = TranslationEngines.AUTO)
        assertTrue(base.cacheKey() != auto.cacheKey())
        assertTrue(base.cacheKey() != base.copy(aiModel = "gemini-2.0-flash").cacheKey())
        assertTrue(base.cacheKey() != base.copy(aiProvider = AiTranslation.PROVIDER_GEMINI).cacheKey())
        // 기본값은 자동 엔진 + 빈 키 → 별도 설정 없이 무료 엔진이 동작합니다.
        assertEquals(TranslationEngines.AUTO, TranslationConfig().engine)
        assertFalse(AiTranslation.isConfigured(TranslationConfig().aiKey))
    }

    // ------------------------------------------------------------ AI 번역(선택)

    @Test
    fun aiDefaultsFollowProvider() {
        assertEquals(AiTranslation.PROVIDER_OPENAI, AiTranslation.normalizeProvider(""))
        assertEquals(AiTranslation.PROVIDER_OPENAI, AiTranslation.normalizeProvider("bogus"))
        assertEquals(AiTranslation.PROVIDER_GEMINI, AiTranslation.normalizeProvider(" Gemini "))
        assertEquals(
            AiTranslation.DEFAULT_OPENAI_ENDPOINT,
            AiTranslation.requestUrl(AiTranslation.PROVIDER_OPENAI, "", "")
        )
        assertEquals(
            "https://api.groq.com/openai/v1/chat/completions",
            AiTranslation.requestUrl(AiTranslation.PROVIDER_OPENAI, "https://api.groq.com/openai/v1/chat/completions", "llama-3.1-8b-instant")
        )
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.0-flash:generateContent",
            AiTranslation.requestUrl(AiTranslation.PROVIDER_GEMINI, "", "")
        )
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-1.5-flash:generateContent",
            AiTranslation.requestUrl(AiTranslation.PROVIDER_GEMINI, "", "gemini-1.5-flash")
        )
    }

    @Test
    fun aiRequestBodyCarriesModelPromptAndText() {
        val body = AiTranslation.buildBody(
            AiTranslation.PROVIDER_OPENAI, "", LanguageCatalog.ZH, LanguageCatalog.KO, "你好"
        )
        assertTrue(body.contains("\"model\":\"gpt-4o-mini\""))
        assertTrue(body.contains("\"role\":\"system\""))
        assertTrue(body.contains("\"role\":\"user\""))
        assertTrue(body.contains("Korean"))
        assertTrue(body.contains("\"content\":\"你好\""))

        val gemini = AiTranslation.buildBody(
            AiTranslation.PROVIDER_GEMINI, "gemini-2.0-flash", LanguageCatalog.EN, LanguageCatalog.JA, "hello"
        )
        assertTrue(gemini.contains("\"contents\""))
        assertTrue(gemini.contains("\"generationConfig\":{\"temperature\":0}"))
        assertTrue(gemini.contains("hello"))
    }

    @Test
    fun aiPromptMentionsTargetLanguageAndAutoDetection() {
        val auto = AiTranslation.instruction(LanguageCatalog.AUTO, LanguageCatalog.KO)
        assertTrue(auto.contains("Detect the language"))
        assertTrue(auto.contains("Korean"))
        val fixed = AiTranslation.instruction(LanguageCatalog.ZH, LanguageCatalog.EN)
        assertTrue(fixed.contains("Simplified Chinese"))
        assertTrue(fixed.contains("English"))
    }

    @Test
    fun parsesAiResponses() {
        val openAi = "{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":\" 안녕하세요 \"}}]}"
        assertEquals("안녕하세요", AiTranslation.parseResponse(AiTranslation.PROVIDER_OPENAI, openAi))

        val gemini = "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"안녕하세요\"}]}}]}"
        assertEquals("안녕하세요", AiTranslation.parseResponse(AiTranslation.PROVIDER_GEMINI, gemini))

        assertNull(AiTranslation.parseResponse(AiTranslation.PROVIDER_OPENAI, "{\"error\":{\"message\":\"no key\"}}"))
        assertNull(AiTranslation.parseResponse(AiTranslation.PROVIDER_GEMINI, ""))
        assertNull(AiTranslation.parseResponse(AiTranslation.PROVIDER_OPENAI, "{\"choices\":[]}"))
    }
}
