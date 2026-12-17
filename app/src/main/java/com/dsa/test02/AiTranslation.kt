package com.dsa.test02

import java.net.HttpURLConnection
import java.net.URL

/**
 * 무료 AI 번역(선택).
 *
 * 사용자가 무료 티어 키만 넣으면 바로 쓸 수 있게 두 가지 형식을 지원합니다.
 * - `openai`: OpenAI 호환이면 무엇이든(Groq, DeepSeek, OpenRouter, 로컬 서버) —
 *   `POST {주소}/chat/completions`, `Authorization: Bearer {키}`
 * - `gemini`: Google Gemini — `POST {주소}/models/{모델}:generateContent`, `x-goog-api-key`
 *
 * 키가 비어 있으면 호출하지 않고 null을 돌려주므로, 엔진 사슬이 자동으로
 * 무료·노키 엔진(Edge)으로 넘어갑니다. 요청·응답 형식은 순수 코틀린
 * ([AiTranslation])에 있어 단위 테스트로 검증합니다.
 */
object AiTranslation {
    const val PROVIDER_OPENAI = "openai"
    const val PROVIDER_GEMINI = "gemini"

    const val DEFAULT_OPENAI_ENDPOINT = "https://api.openai.com/v1/chat/completions"
    const val DEFAULT_OPENAI_MODEL = "gpt-4o-mini"
    const val DEFAULT_GEMINI_ENDPOINT = "https://generativelanguage.googleapis.com/v1beta"
    const val DEFAULT_GEMINI_MODEL = "gemini-2.0-flash"

    fun normalizeProvider(value: String?): String =
        if (value?.trim()?.lowercase() == PROVIDER_GEMINI) PROVIDER_GEMINI else PROVIDER_OPENAI

    fun displayName(provider: String): String = when (normalizeProvider(provider)) {
        PROVIDER_GEMINI -> "Google Gemini (무료 티어)"
        else -> "OpenAI 호환 (Groq·DeepSeek 등)"
    }

    fun isConfigured(key: String): Boolean = key.trim().isNotEmpty()

    fun languageName(code: String): String = when (LanguageCatalog.normalizeSource(code)) {
        LanguageCatalog.KO -> "Korean"
        LanguageCatalog.ZH -> "Simplified Chinese"
        LanguageCatalog.JA -> "Japanese"
        LanguageCatalog.EN -> "English"
        else -> "Korean"
    }

    /** 모델에게 주는 지시문. 화면 자막이라 번역문만 돌려받도록 합니다. */
    fun instruction(source: String, target: String): String {
        val targetName = languageName(target)
        val sourceName = LanguageCatalog.normalizeSource(source)
        val head = if (sourceName == LanguageCatalog.AUTO) {
            "Detect the language of the text and translate it into $targetName."
        } else {
            "Translate the text from ${languageName(source)} into $targetName."
        }
        return head + " This is on-screen UI text: keep it short and natural, keep numbers," +
            " names and punctuation as they are, and reply with the translation only." +
            " Do not add quotes, notes or explanations."
    }

    fun modelName(provider: String, model: String): String {
        val chosen = model.trim()
        if (chosen.isNotEmpty()) return chosen
        return if (normalizeProvider(provider) == PROVIDER_GEMINI) {
            DEFAULT_GEMINI_MODEL
        } else {
            DEFAULT_OPENAI_MODEL
        }
    }

    fun requestUrl(provider: String, endpoint: String, model: String): String {
        val base = endpoint.trim()
        return if (normalizeProvider(provider) == PROVIDER_GEMINI) {
            val api = base.ifBlank { DEFAULT_GEMINI_ENDPOINT }.trimEnd('/')
            "$api/models/${modelName(provider, model)}:generateContent"
        } else {
            base.ifBlank { DEFAULT_OPENAI_ENDPOINT }
        }
    }

    fun buildBody(provider: String, model: String, source: String, target: String, text: String): String {
        val prompt = instruction(source, target)
        return if (normalizeProvider(provider) == PROVIDER_GEMINI) {
            "{\"contents\":[{\"role\":\"user\",\"parts\":[{\"text\":" +
                MiniJson.quote(prompt + "\n\n" + text) +
                "}]}],\"generationConfig\":{\"temperature\":0}}"
        } else {
            "{\"model\":" + MiniJson.quote(modelName(provider, model)) +
                ",\"messages\":[{\"role\":\"system\",\"content\":" + MiniJson.quote(prompt) + "}," +
                "{\"role\":\"user\",\"content\":" + MiniJson.quote(text) + "}]," +
                "\"temperature\":0}"
        }
    }

    /** 응답에서 번역문만 꺼냅니다. 형식이 다르거나 비어 있으면 null. */
    fun parseResponse(provider: String, body: String?): String? {
        val root = MiniJson.parse(body) ?: return null
        val text = if (normalizeProvider(provider) == PROVIDER_GEMINI) {
            root.arrayAt("candidates")?.items?.firstOrNull()?.objectAt("content")
                ?.arrayAt("parts")?.items?.firstOrNull()?.stringAt("text")
        } else {
            root.arrayAt("choices")?.items?.firstOrNull()?.objectAt("message")?.stringAt("content")
        }
        return text?.trim()?.takeIf { it.isNotEmpty() }
    }
}

/** 설정 화면에 올리는 AI 제공자 목록. */
object AiProviders {
    val all: List<String> = listOf(AiTranslation.PROVIDER_OPENAI, AiTranslation.PROVIDER_GEMINI)
}

/** [AiTranslation]의 형식으로 실제 요청을 보냅니다. 키가 없으면 null. */
object AiTranslator {
    private const val CONNECT_TIMEOUT_MS = 8_000
    private const val READ_TIMEOUT_MS = 25_000

    fun translate(text: String, source: String, target: String, config: TranslationConfig): String? {
        val key = config.aiKey.trim()
        if (key.isEmpty()) return null
        if (source == target) return text
        val provider = AiTranslation.normalizeProvider(config.aiProvider)
        val url = AiTranslation.requestUrl(provider, config.aiEndpoint, config.aiModel)
        val body = AiTranslation.buildBody(provider, config.aiModel, source, target, text)
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                requestMethod = "POST"
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("Accept", "application/json")
                if (provider == AiTranslation.PROVIDER_GEMINI) {
                    setRequestProperty("x-goog-api-key", key)
                } else {
                    setRequestProperty("Authorization", "Bearer $key")
                }
            }
            connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            if (connection.responseCode !in 200..299) return null
            AiTranslation.parseResponse(
                provider,
                connection.inputStream.bufferedReader().readText()
            )
        } catch (e: Exception) {
            null
        } finally {
            runCatching { connection?.disconnect() }
        }
    }
}
