package com.dsa.test02

/**
 * 화면 원문·번역 대상 언어 목록과 엔진별 언어 코드 변환.
 *
 * v1.36: 한/영/중/일 외 주요 언어(스페인어·프랑스어·독일어·이탈리아어·포르투갈어·베트남어·
 * 인도네시아어·튀르키예어·네덜란드어·폴란드어·러시아어·태국어·아랍어·힌디어)를 더했습니다.
 * - 원문 OCR은 ML Kit에 들어 있는 인식기(중국어·일본어·한국어·라틴)로 읽습니다.
 *   라틴 문자를 쓰는 언어(스페인어~폴란드어)는 라틴 인식기 하나로 읽습니다.
 * - 번역 대상은 Edge·Google·ML Kit가 받는 주요 언어를 모두 고를 수 있습니다.
 *
 * Android 클래스에 기대지 않는 순수 코틀린이라 JVM 단위 테스트로 검증합니다.
 */
object LanguageCatalog {
    const val AUTO = "auto"
    const val ZH = "zh"
    const val EN = "en"
    const val JA = "ja"
    const val KO = "ko"

    // v1.36 다국어 확장
    const val ES = "es"
    const val FR = "fr"
    const val DE = "de"
    const val IT = "it"
    const val PT = "pt"
    const val RU = "ru"
    const val VI = "vi"
    const val TH = "th"
    const val ID = "id"
    const val AR = "ar"
    const val HI = "hi"
    const val TR = "tr"
    const val NL = "nl"
    const val PL = "pl"

    /** 원문 언어(OCR 인식기가 있는 언어 + 자동). 라틴 인식기로 읽는 언어들을 포함합니다. */
    val sourceCodes: List<String> = listOf(
        AUTO, ZH, EN, JA, KO, ES, FR, DE, IT, PT, VI, ID, TR, NL, PL
    )

    /** 번역 대상 언어. 한국어를 첫 번째 기본값으로 두고 주요 언어를 모두 제공합니다. */
    val targetCodes: List<String> = listOf(
        KO, EN, JA, ZH, ES, FR, DE, IT, PT, RU, VI, TH, ID, AR, HI, TR, NL, PL
    )

    /** v1.36: 원문/대상 어느 쪽으로든 고를 수 있는 전체 코드 목록(중복 제거). */
    val allCodes: List<String> = LinkedHashSet(sourceCodes + targetCodes).toList()

    fun displayName(code: String): String = when (normalizeSource(code)) {
        AUTO -> "자동 감지"
        ZH -> "중국어"
        EN -> "영어"
        JA -> "일본어"
        KO -> "한국어"
        ES -> "스페인어"
        FR -> "프랑스어"
        DE -> "독일어"
        IT -> "이탈리아어"
        PT -> "포르투갈어"
        RU -> "러시아어"
        VI -> "베트남어"
        TH -> "태국어"
        ID -> "인도네시아어"
        AR -> "아랍어"
        HI -> "힌디어"
        TR -> "튀르키예어"
        NL -> "네덜란드어"
        PL -> "폴란드어"
        else -> code
    }

    /** v1.36: AI 번역 지시문에 넣을 영어 언어 이름. */
    fun englishName(code: String): String = when (normalizeSource(code)) {
        AUTO -> "auto-detected language"
        ZH -> "Simplified Chinese"
        EN -> "English"
        JA -> "Japanese"
        KO -> "Korean"
        ES -> "Spanish"
        FR -> "French"
        DE -> "German"
        IT -> "Italian"
        PT -> "Portuguese"
        RU -> "Russian"
        VI -> "Vietnamese"
        TH -> "Thai"
        ID -> "Indonesian"
        AR -> "Arabic"
        HI -> "Hindi"
        TR -> "Turkish"
        NL -> "Dutch"
        PL -> "Polish"
        else -> code
    }

    fun normalizeSource(code: String?): String {
        val value = code?.trim()?.lowercase() ?: return AUTO
        return when (value) {
            "", "auto" -> AUTO
            "zh", "zh-cn", "zh-tw", "zh-hans", "zh-hant", "cn", "chinese" -> ZH
            "en", "eng", "english", "en-us", "en-gb" -> EN
            "ja", "jp", "jpn", "japanese" -> JA
            "ko", "kor", "korean" -> KO
            "es", "spa", "spanish", "es-es", "es-mx" -> ES
            "fr", "fra", "fre", "french", "fr-fr" -> FR
            "de", "deu", "ger", "german", "de-de" -> DE
            "it", "ita", "italian" -> IT
            "pt", "por", "portuguese", "pt-br", "pt-pt" -> PT
            "ru", "rus", "russian" -> RU
            "vi", "vie", "vietnamese" -> VI
            "th", "tha", "thai" -> TH
            "id", "ind", "indonesian", "in" -> ID
            "ar", "ara", "arabic" -> AR
            "hi", "hin", "hindi" -> HI
            "tr", "tur", "turkish" -> TR
            "nl", "nld", "dut", "dutch" -> NL
            "pl", "pol", "polish" -> PL
            else -> AUTO
        }
    }

    fun normalizeTarget(code: String?): String {
        val normalized = normalizeSource(code)
        return if (normalized in targetCodes) normalized else KO
    }

    /** 원문 언어 설정에 따라 사용할 OCR 인식기 종류. */
    enum class OcrKind { AUTO, CHINESE, JAPANESE, KOREAN, LATIN }

    fun ocrKind(sourceCode: String): OcrKind = when (normalizeSource(sourceCode)) {
        ZH -> OcrKind.CHINESE
        JA -> OcrKind.JAPANESE
        KO -> OcrKind.KOREAN
        EN -> OcrKind.LATIN
        AUTO -> OcrKind.AUTO
        // v1.36: 라틴 문자를 쓰는 다른 언어(스페인어·프랑스어 등)는 라틴 인식기로 읽습니다.
        ES, FR, DE, IT, PT, VI, ID, TR, NL, PL -> OcrKind.LATIN
        // OCR 인식기가 없는 문자권 언어도 원문으로 명시되면 라틴 인식기로 시도합니다.
        else -> OcrKind.LATIN
    }

    /**
     * 원문 언어가 '자동'일 때 글자 종류로 언어를 추정합니다.
     * 한글이 있으면 한국어, 가나가 있으면 일본어, 한자만 있으면 중국어, 라틴 문자면 영어.
     * v1.36: 키릴·태국·아랍·데바나가리 문자도 구분합니다.
     */
    fun detectLanguage(text: String): String {
        var hangul = 0
        var kana = 0
        var han = 0
        var latin = 0
        var cyrillic = 0
        var thai = 0
        var arabic = 0
        var devanagari = 0
        for (ch in text) {
            when {
                ch in '\uAC00'..'\uD7AF' || ch in '\u1100'..'\u11FF' || ch in '\u3130'..'\u318F' -> hangul++
                ch in '\u3040'..'\u30FF' || ch in '\uFF65'..'\uFF9F' -> kana++
                ch in '\u3400'..'\u9FFF' -> han++
                ch in 'A'..'Z' || ch in 'a'..'z' -> latin++
                ch in '\u0400'..'\u04FF' -> cyrillic++
                ch in '\u0E00'..'\u0E7F' -> thai++
                ch in '\u0600'..'\u06FF' -> arabic++
                ch in '\u0900'..'\u097F' -> devanagari++
            }
        }
        if (hangul > 0 && hangul >= kana) return KO
        if (kana > 0) return JA
        if (han > 0) return ZH
        if (cyrillic > 0) return RU
        if (thai > 0) return TH
        if (arabic > 0) return AR
        if (devanagari > 0) return HI
        if (latin > 0) return EN
        return EN
    }

    /** 명시된 원문 언어가 있으면 그대로, 자동이면 글자로 추정한 언어를 돌려줍니다. */
    fun resolveSource(configuredSource: String, text: String): String {
        val normalized = normalizeSource(configuredSource)
        return if (normalized == AUTO) detectLanguage(text) else normalized
    }

    fun myMemoryCode(code: String): String = when (val normalized = normalizeSource(code)) {
        AUTO -> "auto"
        ZH -> "zh-CN"
        else -> normalized
    }

    fun myMemoryPair(source: String, target: String): String =
        myMemoryCode(source) + "|" + myMemoryCode(target)

    fun googleCode(code: String): String = when (val normalized = normalizeSource(code)) {
        AUTO -> "auto"
        ZH -> "zh-CN"
        else -> normalized
    }

    /** 바이두 번역 API 언어 코드(일본어 jp, 한국어 kor, 그 밖의 주요 언어 약어). */
    fun baiduCode(code: String): String = when (normalizeSource(code)) {
        AUTO -> "auto"
        ZH -> "zh"
        EN -> "en"
        JA -> "jp"
        KO -> "kor"
        ES -> "spa"
        FR -> "fra"
        DE -> "de"
        IT -> "it"
        PT -> "pt"
        RU -> "ru"
        VI -> "vie"
        TH -> "th"
        ID -> "id"
        AR -> "ara"
        HI -> "hi"
        TR -> "tur"
        NL -> "nl"
        PL -> "pl"
        else -> "auto"
    }

    /** ML Kit Translate 언어 태그. 자동은 지원하지 않아 빈 문자열을 돌려줍니다. */
    fun mlKitTag(code: String): String = when (val normalized = normalizeSource(code)) {
        AUTO -> ""
        // ML Kit 온디바이스 번역은 BCP-47 축약형 태그를 그대로 받습니다.
        else -> normalized
    }

    /**
     * 로컬(ML Kit) 번역 모델을 미리 받아 둘 언어 태그 목록.
     * 영어는 SDK에 포함되어 있어 받을 필요가 없습니다.
     */
    fun requiredDownloadLanguages(sourceCode: String, targetCode: String): List<String> {
        val target = normalizeTarget(targetCode)
        val source = normalizeSource(sourceCode)
        val sources = if (source == AUTO) listOf(ZH, KO, JA) else listOf(source)
        val tags = LinkedHashSet<String>()
        for (code in sources + target) {
            val tag = mlKitTag(code)
            if (tag.isNotEmpty() && tag != EN) tags.add(tag)
        }
        return tags.toList()
    }

    /** 엔진 확인용 샘플 문장. */
    fun sampleText(sourceCode: String): String = when (normalizeSource(sourceCode)) {
        ZH -> "你好"
        JA -> "こんにちは"
        KO -> "안녕하세요"
        EN -> "hello"
        ES -> "Hola"
        FR -> "Bonjour"
        DE -> "Hallo"
        IT -> "Ciao"
        PT -> "Olá"
        RU -> "Привет"
        VI -> "Xin chào"
        TH -> "สวัสดี"
        ID -> "Halo"
        AR -> "مرحبا"
        HI -> "नमस्ते"
        TR -> "Merhaba"
        NL -> "Hallo"
        PL -> "Cześć"
        else -> "你好"
    }
}
