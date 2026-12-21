package com.dsa.test02

import android.content.SharedPreferences

/**
 * 화면 원문 언어·번역 대상 언어·번역 엔진 설정.
 *
 * 언어 코드는 BCP-47 축약형(`auto`/`zh`/`en`/`ja`/`ko`)을 씁니다.
 * 엔진마다 요구하는 코드가 달라서([LanguageCatalog]) 여기서는 하나의 표준 코드만
 * 들고 있다가 요청 직전에 변환합니다.
 *
 * AI 번역은 선택입니다. [aiKey]가 비어 있으면 호출하지 않고 무료 엔진으로 넘어갑니다.
 */
data class TranslationConfig(
    val sourceLang: String = LanguageCatalog.AUTO,
    val targetLang: String = LanguageCatalog.KO,
    val engine: String = TranslationEngines.AUTO,
    val endpoint: String = "",
    val baiduAppId: String = "",
    val baiduKey: String = "",
    val aiProvider: String = AiTranslation.PROVIDER_OPENAI,
    val aiEndpoint: String = "",
    val aiModel: String = "",
    val aiKey: String = "",
    /** v1.27: 원문 위치 번역 상자 모양(OverlayStyleModes.ADAPTIVE 기본 / DARK_CARD 기존). */
    val overlayStyle: String = OverlayStyleModes.ADAPTIVE
) {
    /** 캐시 키에 포함할 설정 지문. 언어·엔진·서버가 바뀌면 이전 캐시를 재사용하지 않습니다. */
    fun cacheKey(): String = listOf(
        TranslationEngines.normalize(engine),
        LanguageCatalog.normalizeSource(sourceLang),
        LanguageCatalog.normalizeTarget(targetLang),
        endpoint.trim(),
        baiduAppId.trim(),
        AiTranslation.normalizeProvider(aiProvider),
        aiEndpoint.trim(),
        aiModel.trim()
    ).joinToString("|")

    /** 자동/로컬 폴백에서 쓸 온라인 서버. 비어 있으면 기본 MyMemory 서버. */
    fun onlineFallbackEndpoint(): String = endpoint.trim().ifBlank { EndpointPolicy.DEFAULT_ENDPOINT }
}

/** 선택할 수 있는 번역 엔진. */
object TranslationEngines {
    /** 로컬(ML Kit) 우선, 모델이 없으면 무료 온라인(Edge → MyMemory). */
    const val AUTO = "auto"
    /** ML Kit 온디바이스 번역만 사용합니다(첫 사용 시 모델 다운로드). */
    const val LOCAL = "local"
    /** 마이크로소프트 Edge 무료 번역(키 없음, 중국에서도 동작, 여러 블록 배치). */
    const val EDGE = "edge"
    /** MyMemory 무료 번역 서버. */
    const val MYMEMORY = "mymemory"
    /** Google 번역 비공식 무료 엔드포인트(중국 본토에서는 차단될 수 있음). */
    const val GOOGLE = "google"
    /** 바이두 번역 오픈플랫폼(APPID/키 필요, 중국 망에서 접속 가능). */
    const val BAIDU = "baidu"
    /** 무료 키로 쓰는 AI 번역(OpenAI 호환 / Gemini). 키가 없으면 무료 엔진으로 폴백. */
    const val AI = "ai"
    /** 사용자가 입력한 번역 서버(MyMemory 형식 `?q=...&langpair=..|..`). */
    const val CUSTOM = "custom"

    val all: List<String> = listOf(AUTO, EDGE, LOCAL, AI, MYMEMORY, BAIDU, GOOGLE, CUSTOM)

    fun normalize(engine: String?): String {
        val value = engine?.trim()?.lowercase() ?: return AUTO
        return if (value in all) value else AUTO
    }

    fun displayName(engine: String): String = when (normalize(engine)) {
        AUTO -> "자동 (Edge 무료 → Google 무료 → MyMemory → 로컬)"
        EDGE -> "Microsoft Edge (무료·키 없음·중국 호환)"
        LOCAL -> "로컬 ML Kit (오프라인)"
        AI -> "AI 번역 (무료 키·OpenAI/Gemini)"
        MYMEMORY -> "MyMemory (온라인 무료)"
        BAIDU -> "바이두 번역 (APPID/키)"
        GOOGLE -> "Google 번역 (비공식)"
        CUSTOM -> "사용자 서버"
        else -> "자동 (Edge 무료 → Google 무료 → MyMemory → 로컬)"
    }

    /** 로컬 번역 모델을 먼저 시도하는 엔진인지. */
    fun usesLocalFirst(engine: String): Boolean = false

    /**
     * 온라인 요청 순서. 앞 엔진이 실패하면 다음 엔진으로 넘어갑니다.
     * 빈 목록이면 온라인 요청을 하지 않습니다(로컬 전용).
     */
    fun onlineChain(engine: String): List<String> = when (normalize(engine)) {
        AUTO -> listOf(EDGE, GOOGLE, MYMEMORY)
        EDGE -> listOf(EDGE, GOOGLE, MYMEMORY)
        AI -> listOf(AI, EDGE, MYMEMORY)
        LOCAL -> emptyList()
        MYMEMORY -> listOf(MYMEMORY)
        GOOGLE -> listOf(GOOGLE)
        BAIDU -> listOf(BAIDU)
        CUSTOM -> listOf(CUSTOM)
        else -> listOf(EDGE, GOOGLE, MYMEMORY)
    }
}

object TranslationConfigStore {
    const val PREFS = "tr_prefs"
    private const val KEY_SOURCE = "source_lang"
    private const val KEY_TARGET = "target_lang"
    private const val KEY_ENGINE = "translation_engine"
    private const val KEY_ENDPOINT = "endpoint"
    private const val KEY_BAIDU_APPID = "baidu_appid"
    private const val KEY_BAIDU_KEY = "baidu_key"
    private const val KEY_AI_PROVIDER = "ai_provider"
    private const val KEY_AI_ENDPOINT = "ai_endpoint"
    private const val KEY_AI_MODEL = "ai_model"
    private const val KEY_AI_KEY = "ai_key"
    private const val KEY_OVERLAY_STYLE = "overlay_style"

    fun load(prefs: SharedPreferences): TranslationConfig = TranslationConfig(
        sourceLang = LanguageCatalog.normalizeSource(prefs.getString(KEY_SOURCE, LanguageCatalog.AUTO)),
        targetLang = LanguageCatalog.normalizeTarget(prefs.getString(KEY_TARGET, LanguageCatalog.KO)),
        engine = TranslationEngines.normalize(prefs.getString(KEY_ENGINE, TranslationEngines.AUTO)),
        endpoint = prefs.getString(KEY_ENDPOINT, "").orEmpty(),
        baiduAppId = prefs.getString(KEY_BAIDU_APPID, "").orEmpty(),
        baiduKey = prefs.getString(KEY_BAIDU_KEY, "").orEmpty(),
        aiProvider = AiTranslation.normalizeProvider(prefs.getString(KEY_AI_PROVIDER, AiTranslation.PROVIDER_OPENAI)),
        aiEndpoint = prefs.getString(KEY_AI_ENDPOINT, "").orEmpty(),
        aiModel = prefs.getString(KEY_AI_MODEL, "").orEmpty(),
        aiKey = prefs.getString(KEY_AI_KEY, "").orEmpty(),
        overlayStyle = OverlayStyleModes.normalize(
            prefs.getString(KEY_OVERLAY_STYLE, OverlayStyleModes.ADAPTIVE)
        )
    )

    fun save(prefs: SharedPreferences, config: TranslationConfig) {
        prefs.edit()
            .putString(KEY_SOURCE, LanguageCatalog.normalizeSource(config.sourceLang))
            .putString(KEY_TARGET, LanguageCatalog.normalizeTarget(config.targetLang))
            .putString(KEY_ENGINE, TranslationEngines.normalize(config.engine))
            .putString(KEY_ENDPOINT, config.endpoint.trim())
            .putString(KEY_BAIDU_APPID, config.baiduAppId.trim())
            .putString(KEY_BAIDU_KEY, config.baiduKey.trim())
            .putString(KEY_AI_PROVIDER, AiTranslation.normalizeProvider(config.aiProvider))
            .putString(KEY_AI_ENDPOINT, config.aiEndpoint.trim())
            .putString(KEY_AI_MODEL, config.aiModel.trim())
            .putString(KEY_AI_KEY, config.aiKey.trim())
            .putString(KEY_OVERLAY_STYLE, OverlayStyleModes.normalize(config.overlayStyle))
            .apply()
    }
}

/** 바이두 번역 오픈플랫폼 서명(md5(appid + q + salt + secretKey)). */
object TranslationSignatures {
    fun md5Hex(input: String): String {
        val digest = java.security.MessageDigest.getInstance("MD5")
            .digest(input.toByteArray(Charsets.UTF_8))
        val out = StringBuilder(digest.size * 2)
        for (byte in digest) {
            out.append("%02x".format(byte.toInt() and 0xFF))
        }
        return out.toString()
    }

    fun baiduSign(appId: String, text: String, salt: String, secretKey: String): String =
        md5Hex(appId + text + salt + secretKey)
}
