package com.dsa.test02

/**
 * 화면 원문·번역 대상 언어 목록과 엔진별 언어 코드 변환.
 *
 * Android 클래스에 기대지 않는 순수 코틀린이라 JVM 단위 테스트로 검증합니다.
 */
object LanguageCatalog {
    const val AUTO = "auto"
    const val ZH = "zh"
    const val EN = "en"
    const val JA = "ja"
    const val KO = "ko"

    val sourceCodes: List<String> = listOf(AUTO, ZH, EN, JA, KO)
    val targetCodes: List<String> = listOf(KO, EN, ZH, JA)

    fun displayName(code: String): String = when (normalizeSource(code)) {
        AUTO -> "자동 감지"
        ZH -> "중국어"
        EN -> "영어"
        JA -> "일본어"
        KO -> "한국어"
        else -> code
    }

    fun normalizeSource(code: String?): String {
        val value = code?.trim()?.lowercase() ?: return AUTO
        return when (value) {
            "", "auto" -> AUTO
            "zh", "zh-cn", "zh-tw", "zh-hans", "zh-hant", "cn", "chinese" -> ZH
            "en", "eng", "english" -> EN
            "ja", "jp", "jpn", "japanese" -> JA
            "ko", "kor", "korean" -> KO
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
        else -> OcrKind.AUTO
    }

    /**
     * 원문 언어가 '자동'일 때 글자 종류로 언어를 추정합니다.
     * 한글이 있으면 한국어, 가나가 있으면 일본어, 한자만 있으면 중국어, 라틴 문자면 영어.
     */
    fun detectLanguage(text: String): String {
        var hangul = 0
        var kana = 0
        var han = 0
        var latin = 0
        for (ch in text) {
            when {
                ch in '\uAC00'..'\uD7AF' || ch in '\u1100'..'\u11FF' || ch in '\u3130'..'\u318F' -> hangul++
                ch in '\u3040'..'\u30FF' || ch in '\uFF65'..'\uFF9F' -> kana++
                ch in '\u3400'..'\u9FFF' -> han++
                ch in 'A'..'Z' || ch in 'a'..'z' -> latin++
            }
        }
        if (hangul > 0 && hangul >= kana) return KO
        if (kana > 0) return JA
        if (han > 0) return ZH
        if (latin > 0) return EN
        return EN
    }

    /** 명시된 원문 언어가 있으면 그대로, 자동이면 글자로 추정한 언어를 돌려줍니다. */
    fun resolveSource(configuredSource: String, text: String): String {
        val normalized = normalizeSource(configuredSource)
        return if (normalized == AUTO) detectLanguage(text) else normalized
    }

    fun myMemoryCode(code: String): String = when (normalizeSource(code)) {
        ZH -> "zh"
        EN -> "en"
        JA -> "ja"
        KO -> "ko"
        else -> "auto"
    }

    fun myMemoryPair(source: String, target: String): String =
        myMemoryCode(source) + "|" + myMemoryCode(target)

    fun googleCode(code: String): String = when (normalizeSource(code)) {
        ZH -> "zh-CN"
        EN -> "en"
        JA -> "ja"
        KO -> "ko"
        else -> "auto"
    }

    /** 바이두 번역 API 언어 코드(일본어 jp, 한국어 kor). */
    fun baiduCode(code: String): String = when (normalizeSource(code)) {
        ZH -> "zh"
        EN -> "en"
        JA -> "jp"
        KO -> "kor"
        else -> "auto"
    }

    /** ML Kit Translate 언어 태그. 자동은 지원하지 않아 빈 문자열을 돌려줍니다. */
    fun mlKitTag(code: String): String = when (normalizeSource(code)) {
        ZH -> "zh"
        EN -> "en"
        JA -> "ja"
        KO -> "ko"
        else -> ""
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
        else -> "你好"
    }
}
