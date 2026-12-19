package com.dsa.test02

/**
 * v1.36: 번역문 읽어주기(TTS) 규칙(순수 코틀린).
 *
 * 참고 오픈소스: `ciddwd/overlay-translator` 의 화면 번역문 TTS 읽기.
 * 긴 화면 번역문을 그대로 넣으면 Android TTS 글자 제한(약 4,000자)을 넘거나
 * 한 번에 너무 길게 읽습니다. 앞부분 [MAX_SPEECH_CHARS] 자만 자연스러운 경계에서
 * 잘라 읽고, 대상 언어를 기기의 로케일 태그로 바꿉니다.
 *
 * Android 클래스에 기대지 않아 JVM 단위 테스트([V136LogicTest])로 검증합니다.
 */
object SpeechTextPolicy {
    /** 한 번에 읽을 최대 글자 수(Android TTS 입력 한도보다 여유 있게). */
    const val MAX_SPEECH_CHARS = 3500

    const val EMPTY_MESSAGE = "읽어줄 번역이 없습니다"
    const val UNAVAILABLE_MESSAGE = "이 기기의 읽어주기(TTS) 엔진을 사용할 수 없습니다"
    const val READ_MESSAGE = "번역을 읽어줍니다"

    /**
     * 읽을 문자열을 정리합니다. 공백을 한 칸으로 접고, 너무 길면 [MAX_SPEECH_CHARS] 안에서
     * 마지막 문장부호·공백 경계를 찾아 자릅니다(경계가 없으면 정확히 잘라냅니다).
     */
    fun prepare(text: String): String {
        val cleaned = text.replace(Regex("\\s+"), " ").trim()
        if (cleaned.isEmpty()) return ""
        if (cleaned.length <= MAX_SPEECH_CHARS) return cleaned
        val head = cleaned.substring(0, MAX_SPEECH_CHARS)
        val boundary = head.indexOfLast { it == '.' || it == '!' || it == '?' || it == '。' || it == '！' || it == '？' || it == '\n' }
        val cut = if (boundary >= MAX_SPEECH_CHARS / 2) boundary + 1 else head.lastIndexOf(' ').let {
            if (it >= MAX_SPEECH_CHARS / 2) it else MAX_SPEECH_CHARS
        }
        return head.substring(0, cut.coerceIn(1, head.length)).trim()
    }

    /** 앱 언어 코드 → Android TTS 로케일 태그. 모르면 한국어. */
    fun localeTag(langCode: String): String = when (LanguageCatalog.normalizeSource(langCode)) {
        LanguageCatalog.ZH -> "zh-CN"
        LanguageCatalog.EN -> "en-US"
        LanguageCatalog.JA -> "ja-JP"
        LanguageCatalog.KO -> "ko-KR"
        LanguageCatalog.ES -> "es-ES"
        LanguageCatalog.FR -> "fr-FR"
        LanguageCatalog.DE -> "de-DE"
        LanguageCatalog.IT -> "it-IT"
        LanguageCatalog.PT -> "pt-PT"
        LanguageCatalog.RU -> "ru-RU"
        LanguageCatalog.VI -> "vi-VN"
        LanguageCatalog.TH -> "th-TH"
        LanguageCatalog.ID -> "id-ID"
        LanguageCatalog.AR -> "ar-SA"
        LanguageCatalog.HI -> "hi-IN"
        LanguageCatalog.TR -> "tr-TR"
        LanguageCatalog.NL -> "nl-NL"
        LanguageCatalog.PL -> "pl-PL"
        else -> "ko-KR"
    }

    /** 화면 표시용: `한국어로 읽기`. */
    fun label(langCode: String): String = "${LanguageCatalog.displayName(LanguageCatalog.normalizeTarget(langCode))}로 읽기"

    /** 읽을 글자가 있는지. */
    fun canSpeak(text: String?): Boolean = !text.isNullOrBlank()
}
