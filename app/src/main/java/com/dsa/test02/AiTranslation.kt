package com.dsa.test02

import java.net.HttpURLConnection
import java.net.URL

/**
 * 무료 AI 번역(선택).
 *
 * 사용자가 무료 티어 키만 넣으면 바로 쓸 수 있게 제공자 프리셋을 둡니다.
 * - `groq`: Groq 무료 티어 — OpenAI 호환 형식, 기본 모델 `openai/gpt-oss-20b`
 * - `gemini`: Google Gemini — `POST {주소}/models/{모델}:generateContent`, `x-goog-api-key`
 * - `openai`: OpenAI 호환(직접 입력) — Groq·DeepSeek·OpenRouter·로컬 서버 등
 *   `POST {주소}/chat/completions`, `Authorization: Bearer {키}`
 *
 * 제공자를 고르면 [AiProviders]가 주소·모델 기본값을 채워 줍니다.
 * Groq의 `llama-3.1-8b-instant`는 사용자 계정에 없어(404) 기본값으로 쓰지 않습니다.
 *
 * 키가 비어 있으면 호출하지 않고 null을 돌려주므로, 엔진 사슬이 자동으로
 * 무료·노키 엔진(Edge)으로 넘어갑니다. 요청·응답 형식은 순수 코틀린
 * ([AiTranslation])에 있어 단위 테스트로 검증합니다.
 */
object AiTranslation {
    const val PROVIDER_OPENAI = "openai"
    const val PROVIDER_GEMINI = "gemini"
    const val PROVIDER_GROQ = "groq"

    const val DEFAULT_OPENAI_ENDPOINT = "https://api.openai.com/v1/chat/completions"
    const val DEFAULT_OPENAI_MODEL = "gpt-4o-mini"
    const val DEFAULT_GEMINI_ENDPOINT = "https://generativelanguage.googleapis.com/v1beta"
    const val DEFAULT_GEMINI_MODEL = "gemini-2.0-flash"

    /** 사용자 Groq 계정에서 실제 호출(HTTP 200)로 검증한 값. */
    const val DEFAULT_GROQ_ENDPOINT = "https://api.groq.com/openai/v1/chat/completions"
    const val DEFAULT_GROQ_MODEL = "openai/gpt-oss-20b"

    fun normalizeProvider(value: String?): String = when (value?.trim()?.lowercase()) {
        PROVIDER_GEMINI -> PROVIDER_GEMINI
        PROVIDER_GROQ -> PROVIDER_GROQ
        else -> PROVIDER_OPENAI
    }

    fun displayName(provider: String): String = when (normalizeProvider(provider)) {
        PROVIDER_GROQ -> "Groq (무료·초고속)"
        PROVIDER_GEMINI -> "Google Gemini (무료 티어)"
        else -> "OpenAI 호환 (직접 입력)"
    }

    /** 제공자 프리셋의 기본 주소. */
    fun defaultEndpoint(provider: String): String = when (normalizeProvider(provider)) {
        PROVIDER_GROQ -> DEFAULT_GROQ_ENDPOINT
        PROVIDER_GEMINI -> DEFAULT_GEMINI_ENDPOINT
        else -> DEFAULT_OPENAI_ENDPOINT
    }

    /** 제공자 프리셋의 기본 모델. */
    fun defaultModel(provider: String): String = when (normalizeProvider(provider)) {
        PROVIDER_GROQ -> DEFAULT_GROQ_MODEL
        PROVIDER_GEMINI -> DEFAULT_GEMINI_MODEL
        else -> DEFAULT_OPENAI_MODEL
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
        return defaultModel(provider)
    }

    fun requestUrl(provider: String, endpoint: String, model: String): String {
        val normalized = normalizeProvider(provider)
        val base = endpoint.trim()
        return if (normalized == PROVIDER_GEMINI) {
            val api = base.ifBlank { DEFAULT_GEMINI_ENDPOINT }.trimEnd('/')
            "$api/models/${modelName(provider, model)}:generateContent"
        } else {
            base.ifBlank { defaultEndpoint(normalized) }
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

    /**
     * 추론 모델(Qwen·gpt-oss 등)이 번역문 앞뒤에 섞어 보내는 `<think>...</think>` 블록을 걷어 냅니다.
     * - 완성된 `<think>...</think>` 블록은 통째로 버립니다.
     * - 여는 태그 없이 닫는 태그만 있으면 그 앞은 추론이므로 닫는 태그 뒤만 남깁니다.
     * - 닫히지 않은 `<think>`는 그 뒤가 모두 추론이므로 앞까지만 남깁니다.
     */
    fun stripThinking(raw: String): String {
        var text = THINK_BLOCK.replace(raw, " ")
        val closing = text.lastIndexOf("</think>", ignoreCase = true)
        if (closing >= 0) text = text.substring(closing + "</think>".length)
        val opening = text.indexOf("<think>", ignoreCase = true)
        if (opening >= 0) text = text.substring(0, opening)
        return text.trim()
    }

    private val THINK_BLOCK = Regex("(?is)<think>.*?</think>")

    /** 응답에서 번역문만 꺼냅니다. 형식이 다르거나 비어 있으면 null. */
    fun parseResponse(provider: String, body: String?): String? {
        val root = MiniJson.parse(body) ?: return null
        val text = if (normalizeProvider(provider) == PROVIDER_GEMINI) {
            root.arrayAt("candidates")?.items?.firstOrNull()?.objectAt("content")
                ?.arrayAt("parts")?.items?.firstOrNull()?.stringAt("text")
        } else {
            root.arrayAt("choices")?.items?.firstOrNull()?.objectAt("message")?.stringAt("content")
        }
        return text?.let { stripThinking(it) }?.takeIf { it.isNotEmpty() }
    }
}

/** 설정 화면에 올리는 AI 제공자 목록과 프리셋 자동 채움 규칙. */
object AiProviders {
    /** 설정 화면 순서: 자주 쓰는 무료 프리셋을 먼저 둡니다. */
    val all: List<String> = listOf(
        AiTranslation.PROVIDER_GROQ,
        AiTranslation.PROVIDER_GEMINI,
        AiTranslation.PROVIDER_OPENAI
    )

    /** 현재 주소가 어느 제공자 프리셋의 기본값과 같은지. */
    fun isPresetDefaultEndpoint(value: String): Boolean {
        val current = value.trim().trimEnd('/')
        if (current.isEmpty()) return false
        return all.any {
            AiTranslation.defaultEndpoint(it).trimEnd('/').equals(current, ignoreCase = true)
        }
    }

    /** 현재 모델이 어느 제공자 프리셋의 기본값과 같은지. */
    fun isPresetDefaultModel(value: String): Boolean {
        val current = value.trim()
        if (current.isEmpty()) return false
        return all.any { AiTranslation.defaultModel(it).equals(current, ignoreCase = true) }
    }

    /**
     * 제공자를 바꿨을 때 주소 칸에 넣을 값.
     * 비어 있었거나 기존 프리셋 기본값이면 새 프리셋 기본값으로 바꾸고,
     * 사용자가 직접 입력한 주소는 그대로 둡니다.
     */
    fun endpointForSwitch(newProvider: String, currentEndpoint: String): String =
        if (currentEndpoint.isBlank() || isPresetDefaultEndpoint(currentEndpoint)) {
            AiTranslation.defaultEndpoint(newProvider)
        } else {
            currentEndpoint
        }

    /**
     * 제공자를 바꿨을 때 모델 칸에 넣을 값.
     * 비어 있었거나 기존 프리셋 기본값이면 새 프리셋 기본값으로 바꾸고,
     * 사용자가 직접 입력한 모델은 그대로 둡니다.
     */
    fun modelForSwitch(newProvider: String, currentModel: String): String =
        if (currentModel.isBlank() || isPresetDefaultModel(currentModel)) {
            AiTranslation.defaultModel(newProvider)
        } else {
            currentModel
        }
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
            val body = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            AiTranslation.parseResponse(provider, body)
        } catch (e: Exception) {
            null
        } finally {
            runCatching { connection?.disconnect() }
        }
    }
}
