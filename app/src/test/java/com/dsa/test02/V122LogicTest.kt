package com.dsa.test02

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.22: AI 제공자 프리셋(Groq 자동 채움)·추론 태그 정리·화면 공유 세션 유지 규칙 테스트.
 */
class V122LogicTest {

    private val openTag = "<" + "think>"
    private val closeTag = "<" + "/think>"

    // ------------------------------------------------------------ AI 제공자 프리셋

    @Test
    fun groqPresetUsesVerifiedEndpointAndModel() {
        assertEquals(AiTranslation.PROVIDER_GROQ, AiTranslation.normalizeProvider(" Groq "))
        assertEquals(
            "https://api.groq.com/openai/v1/chat/completions",
            AiTranslation.DEFAULT_GROQ_ENDPOINT
        )
        assertEquals(
            AiTranslation.DEFAULT_GROQ_ENDPOINT,
            AiTranslation.defaultEndpoint(AiTranslation.PROVIDER_GROQ)
        )
        assertEquals("openai/gpt-oss-20b", AiTranslation.DEFAULT_GROQ_MODEL)
        assertEquals(
            AiTranslation.DEFAULT_GROQ_MODEL,
            AiTranslation.defaultModel(AiTranslation.PROVIDER_GROQ)
        )
        // llama-3.1-8b-instant 는 사용자 계정에 없어 404가 났으므로 절대 기본값이 아닙니다.
        assertNotEquals("llama-3.1-8b-instant", AiTranslation.defaultModel(AiTranslation.PROVIDER_GROQ))
        assertFalse(AiTranslation.defaultModel(AiTranslation.PROVIDER_GROQ).contains("llama"))
        // 활성 대안 모델은 직접 지정하면 그대로 씁니다.
        assertEquals("qwen/qwen3.8-27b", AiTranslation.modelName(AiTranslation.PROVIDER_GROQ, "qwen/qwen3.8-27b"))
        assertEquals("openai/gpt-oss-120b", AiTranslation.modelName(AiTranslation.PROVIDER_GROQ, "openai/gpt-oss-120b"))
    }

    @Test
    fun providerNamesAndListExposePresets() {
        assertTrue(AiTranslation.displayName(AiTranslation.PROVIDER_GROQ).contains("Groq"))
        assertTrue(AiTranslation.displayName(AiTranslation.PROVIDER_GEMINI).contains("Gemini"))
        assertTrue(AiTranslation.displayName(AiTranslation.PROVIDER_OPENAI).contains("직접"))
        assertEquals(
            listOf(
                AiTranslation.PROVIDER_GROQ,
                AiTranslation.PROVIDER_GEMINI,
                AiTranslation.PROVIDER_OPENAI
            ),
            AiProviders.all
        )
        assertEquals(AiTranslation.PROVIDER_GROQ, AiProviders.all.first())
        // 기존에 저장된 값·알 수 없는 값은 그대로 OpenAI 호환으로 읽습니다.
        assertEquals(AiTranslation.PROVIDER_OPENAI, AiTranslation.normalizeProvider("openai"))
        assertEquals(AiTranslation.PROVIDER_OPENAI, AiTranslation.normalizeProvider("unknown"))
        assertEquals(AiTranslation.PROVIDER_OPENAI, AiTranslation.normalizeProvider(null))
    }

    @Test
    fun groqUrlAndBodyFallBackToPresetDefaults() {
        assertEquals(
            AiTranslation.DEFAULT_GROQ_ENDPOINT,
            AiTranslation.requestUrl(AiTranslation.PROVIDER_GROQ, "", "")
        )
        assertEquals("openai/gpt-oss-20b", AiTranslation.modelName(AiTranslation.PROVIDER_GROQ, "  "))
        val body = AiTranslation.buildBody(
            AiTranslation.PROVIDER_GROQ, "", LanguageCatalog.EN, LanguageCatalog.KO, "Hello"
        )
        assertTrue(body.contains("\"model\":\"openai/gpt-oss-20b\""))
        assertTrue(body.contains("\"role\":\"system\""))
        assertTrue(body.contains("\"content\":\"Hello\""))
        assertFalse(body.contains("llama"))
        // 주소·모델을 직접 넣으면 그 값을 그대로 씁니다.
        assertEquals(
            "https://api.groq.com/openai/v1/chat/completions",
            AiTranslation.requestUrl(
                AiTranslation.PROVIDER_GROQ,
                " https://api.groq.com/openai/v1/chat/completions ",
                "qwen/qwen3.8-27b"
            )
        )
        // Gemini 기본값은 그대로 유지됩니다.
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.0-flash:generateContent",
            AiTranslation.requestUrl(AiTranslation.PROVIDER_GEMINI, "", "")
        )
    }

    @Test
    fun switchingProviderFillsBlankOrPresetDefaultsOnly() {
        val groq = AiTranslation.PROVIDER_GROQ
        val gemini = AiTranslation.PROVIDER_GEMINI
        val openai = AiTranslation.PROVIDER_OPENAI

        // 빈 값이면 새 프리셋 기본값 자동 채움
        assertEquals(AiTranslation.DEFAULT_GROQ_ENDPOINT, AiProviders.endpointForSwitch(groq, ""))
        assertEquals(AiTranslation.DEFAULT_GROQ_MODEL, AiProviders.modelForSwitch(groq, "   "))
        // 기존 프리셋 기본값이면 새 프리셋 기본값으로 갱신
        assertEquals(
            AiTranslation.DEFAULT_GEMINI_ENDPOINT,
            AiProviders.endpointForSwitch(gemini, AiTranslation.DEFAULT_GROQ_ENDPOINT)
        )
        assertEquals(
            AiTranslation.DEFAULT_GEMINI_MODEL,
            AiProviders.modelForSwitch(gemini, AiTranslation.DEFAULT_GROQ_MODEL)
        )
        assertEquals(
            AiTranslation.DEFAULT_OPENAI_ENDPOINT,
            AiProviders.endpointForSwitch(openai, AiTranslation.DEFAULT_GEMINI_ENDPOINT)
        )
        assertEquals(
            AiTranslation.DEFAULT_OPENAI_MODEL,
            AiProviders.modelForSwitch(openai, AiTranslation.DEFAULT_GEMINI_MODEL)
        )
        assertTrue(AiProviders.isPresetDefaultEndpoint(AiTranslation.DEFAULT_GROQ_ENDPOINT))
        assertTrue(AiProviders.isPresetDefaultModel(AiTranslation.DEFAULT_GROQ_MODEL))
        assertFalse(AiProviders.isPresetDefaultEndpoint(""))
        assertFalse(AiProviders.isPresetDefaultModel(""))
        assertFalse(AiProviders.isPresetDefaultEndpoint("https://my-proxy.example/v1/chat/completions"))
        assertFalse(AiProviders.isPresetDefaultModel("deepseek-chat"))

        // 사용자가 직접 입력한 주소·모델은 덮어쓰지 않음
        val customEndpoint = "https://my-proxy.example/v1/chat/completions"
        val customModel = "deepseek-chat"
        assertEquals(customEndpoint, AiProviders.endpointForSwitch(groq, customEndpoint))
        assertEquals(customModel, AiProviders.modelForSwitch(groq, customModel))
        // 한쪽만 직접 입력이면 그 칸만 유지하고 다른 칸은 새 기본값으로
        assertEquals(customEndpoint, AiProviders.endpointForSwitch(groq, customEndpoint))
        assertEquals(
            AiTranslation.DEFAULT_GROQ_MODEL,
            AiProviders.modelForSwitch(groq, AiTranslation.DEFAULT_GEMINI_MODEL)
        )
    }

    @Test
    fun cacheKeyDistinguishesGroqProvider() {
        val openai = TranslationConfig(aiProvider = AiTranslation.PROVIDER_OPENAI)
        val groq = TranslationConfig(aiProvider = AiTranslation.PROVIDER_GROQ)
        val gemini = TranslationConfig(aiProvider = AiTranslation.PROVIDER_GEMINI)
        assertTrue(openai.cacheKey() != groq.cacheKey())
        assertTrue(groq.cacheKey() != gemini.cacheKey())
    }

    // ------------------------------------------------------------ 추론 태그 정리

    @Test
    fun stripsThinkBlockFromAiTranslation() {
        assertEquals("국제선 출발", AiTranslation.stripThinking("국제선 출발"))
        assertEquals(
            "국제선 출발",
            AiTranslation.stripThinking("${openTag}추론 과정${closeTag}국제선 출발")
        )
        assertEquals(
            "국제선 출발",
            AiTranslation.stripThinking("${openTag}첫 추론${closeTag} ${openTag}둘째 추론${closeTag}국제선 출발")
        )
        assertEquals(
            "국제선 출발",
            AiTranslation.stripThinking("  ${openTag}추론${closeTag}  국제선 출발  ${openTag}덧붙임${closeTag} ")
        )
        // 여는 태그가 없고 닫는 태그만 있으면 앞쪽 추론을 버리고 뒤만 남깁니다.
        assertEquals("국제선 출발", AiTranslation.stripThinking("추론 과정${closeTag}국제선 출발"))
        // 닫히지 않은 여는 태그 뒤는 모두 추론이므로 버립니다.
        assertEquals("국제선 출발", AiTranslation.stripThinking("국제선 출발${openTag}끝나지 않은 추론"))
        assertEquals("", AiTranslation.stripThinking("${openTag}번역 없이 추론만"))
        // 대소문자 변형도 처리
        assertEquals("번역", AiTranslation.stripThinking("<THINK>추론</THINK>번역"))
    }

    @Test
    fun parseResponseCleansThinkTagsForGroqAndGemini() {
        val groq = "{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":\"" +
            "${openTag}The user wants Korean.${closeTag}국제선 출발\"}}]}"
        assertEquals("국제선 출발", AiTranslation.parseResponse(AiTranslation.PROVIDER_GROQ, groq))

        val onlyThinking = "{\"choices\":[{\"message\":{\"content\":\"${openTag}추론만 있다\"}}]}"
        assertNull(AiTranslation.parseResponse(AiTranslation.PROVIDER_GROQ, onlyThinking))

        val gemini = "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"" +
            "${openTag}reasoning${closeTag}안녕하세요\"}]}}]}"
        assertEquals("안녕하세요", AiTranslation.parseResponse(AiTranslation.PROVIDER_GEMINI, gemini))

        val plain = "{\"choices\":[{\"message\":{\"content\":\" 안녕하세요 \"}}]}"
        assertEquals("안녕하세요", AiTranslation.parseResponse(AiTranslation.PROVIDER_GROQ, plain))
    }

    // ------------------------------------------------------------ 화면 공유 세션 유지

    @Test
    fun activeSessionDoesNotAskPermissionAgain() {
        // 살아 있는 세션(projection 있음 + 서비스 실행 중)이면 다시 묻지 않습니다.
        assertFalse(CaptureSessionPolicy.needsPermission(projectionActive = true, serviceRunning = true))
        // 세션이 없거나 서비스/프로젝션이 끊겼으면 새 토큰이 필요합니다.
        assertTrue(CaptureSessionPolicy.needsPermission(projectionActive = false, serviceRunning = false))
        assertTrue(CaptureSessionPolicy.needsPermission(projectionActive = true, serviceRunning = false))
        assertTrue(CaptureSessionPolicy.needsPermission(projectionActive = false, serviceRunning = true))
    }

    @Test
    fun serviceWithoutTokenOrSessionCannotStayAlive() {
        assertFalse(CaptureSessionPolicy.canKeepService(projectionActive = false, hasNewToken = false))
        assertTrue(CaptureSessionPolicy.canKeepService(projectionActive = true, hasNewToken = false))
        assertTrue(CaptureSessionPolicy.canKeepService(projectionActive = false, hasNewToken = true))
        assertTrue(CaptureSessionPolicy.canKeepService(projectionActive = true, hasNewToken = true))
    }

    @Test
    fun virtualDisplayResizesOnlyWhenSizeOrDensityChanges() {
        assertFalse(CaptureSessionPolicy.needsResize(1080, 2400, 420, 1080, 2400, 420))
        assertTrue(CaptureSessionPolicy.needsResize(1080, 2400, 420, 2400, 1080, 420))
        assertTrue(CaptureSessionPolicy.needsResize(1080, 2400, 420, 1080, 2400, 440))
        assertTrue(CaptureSessionPolicy.needsResize(0, 0, 0, 1080, 2400, 420))
    }

    @Test
    fun staleProjectionCallbackCannotClearNewSession() {
        val oldProjection = Any()
        val newProjection = Any()
        // 현재 세션과 같은 콜백만 처리합니다.
        assertFalse(CaptureSessionPolicy.isStaleCallback(newProjection, newProjection))
        // 이전 세션의 늦은 콜백이나 이미 비워진 세션은 무시합니다.
        assertTrue(CaptureSessionPolicy.isStaleCallback(newProjection, oldProjection))
        assertTrue(CaptureSessionPolicy.isStaleCallback(null, newProjection))
    }
}
