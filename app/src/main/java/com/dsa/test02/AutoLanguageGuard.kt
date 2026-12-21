package com.dsa.test02

import java.util.Locale

/**
 * v1.41: 자동 원문 언어('자동 감지')일 때 짧은 라틴 UI 라벨을 엉뚱한 언어로 오판하지 않게 막는
 * 순수 Kotlin 가드.
 *
 * 배경(회귀 사례):
 * - 화면에 `OK`, `Save`, `Menu`, `Cancel` 처럼 1~2단어짜리 짧은 라틴 UI 라벨이 있으면
 *   언어 감지기가 근거가 부족한데도 희귀 언어(에스페란토·루마니아어 등)로 단정해
 *   번역문이 엉뚱하게 나오는 일이 있었습니다.
 * - 한 블록만 따로 감지하면 같은 화면 안의 짧은 라벨과 긴 문장이 서로 다른 언어로 판정되어
 *   라벨만 딴 언어로 번역되는 불일치도 생깁니다.
 *
 * 그래픽 규칙:
 * 1. **짧은 라틴 라벨 가드**([isShortLatin]): 라틴 문자만 있고 단어 2개 이하·글자 12개 이하인 줄은
 *    근거가 부족하므로, 센스 있는 추측을 하지 않고 기본 `EN`으로 둡니다(또는 [dominantLatinLanguage]의
 *    화면 지배 언어). `OK`, `Save`, `Menu`, `Cancel`은 절대 희귀 언어가 되지 않습니다.
 * 2. **신뢰도·단어 수 가드**([detect], [sanitizeExternal]): 글자 수·단어 수·신뢰도가 기준에 못 미치면
 *    개별 추정을 그대로 쓰지 않습니다. 외부 언어 감지 결과(ML Kit Language-ID 등)가 희귀 언어나
 *    낮은 신뢰도로 오면 [sanitizeExternal]이 EN 또는 화면 지배 언어로 되돌립니다.
 * 3. **배치 지배 언어 스무딩**([dominantLatinLanguage], [resolve]): 같은 요청 묶음/화면에서 근거가
 *    충분한 라틴 줄들(단어 2개 이상 또는 글자 8개 이상)의 언어를 글자 수 가중 투표로 모아
 *    그 화면의 대표 언어를 정하고, 짧은 라틴 라벨은 그 대표 언어를 따릅니다. 근거가 없으면 EN입니다.
 * 4. **명시 원문 언어 존중**: [resolve]에서 설정이 `auto`가 아니면(사용자가 스페인어·프랑스어 등을
 *    직접 선택) 어떤 가드도 적용하지 않고 선택한 언어를 그대로 돌려줍니다.
 * 5. 정상적인 긴 영문 문장은 영문 불용어/라틴 휴리스틱에서 EN으로 남아 영향이 없습니다.
 *
 * Android 클래스에 기대지 않아 JVM 단위 테스트([V141LogicTest])로 검증합니다.
 */
object AutoLanguageGuard {
    /** 이 단어 수 이하이면서 라틴만 있는 줄을 "짧은 라틴 라벨"로 봅니다. */
    const val SHORT_LATIN_MAX_WORDS = 2

    /** 이 글자 수 이하이면서 라틴만 있는 줄을 "짧은 라틴 라벨"로 봅니다. */
    const val SHORT_LATIN_MAX_LETTERS = 12

    /** 지배 언어 투표에 참여할 라틴 줄의 최소 단어 수(또는 최소 글자 수). */
    const val CONFIDENT_LATIN_MIN_WORDS = 2
    const val CONFIDENT_LATIN_MIN_LETTERS = 8

    /** 외부 감지 결과를 그대로 믿기 위한 최소 신뢰도. */
    const val EXTERNAL_MIN_CONFIDENCE = 0.65f

    /** 짧은 라틴 라벨에서 비영어 감지 결과를 받아들이는 아주 높은 신뢰도 기준. */
    const val SHORT_LATIN_STRONG_CONFIDENCE = 0.85f

    /** 비영어 라틴 언어로 판정하려면 필요한 최소 불용어·문자 근거 점수. */
    const val LATIN_LANGUAGE_MIN_SCORE = 2

    /** [Detection.reason] 값(테스트·로그용). */
    const val REASON_NO_LETTERS = "no_letters"
    const val REASON_SHORT_LATIN = "short_latin_default_en"
    const val REASON_LATIN_HEURISTIC = "latin_heuristic"
    const val REASON_SCRIPT = "script"
    const val REASON_EXTERNAL_GUARD = "external_guard"
    const val REASON_EXTERNAL_TRUST = "external_trust"

    /** 라틴 문자를 쓰는 카탈로그 언어들. 이 밖의 희귀 언어(에스페란토·루마니아어 등)는 자동 감지에서 쓰지 않습니다. */
    val latinLanguages: Set<String> = setOf(
        LanguageCatalog.EN, LanguageCatalog.ES, LanguageCatalog.FR, LanguageCatalog.DE,
        LanguageCatalog.IT, LanguageCatalog.PT, LanguageCatalog.NL, LanguageCatalog.TR,
        LanguageCatalog.ID, LanguageCatalog.VI, LanguageCatalog.PL
    )

    data class Detection(
        val language: String,
        val confidence: Float,
        /** 가드가 개별 추정을 덮어써 기본값(EN/지배 언어)으로 되돌렸는지. */
        val guarded: Boolean,
        val latinOnly: Boolean,
        val reason: String
    )

    private val WORD_RE = Regex("[\\p{L}]+")

    // ------------------------------------------------------------ 문자 종류 세기

    private data class Scripts(
        val hangul: Int,
        val kana: Int,
        val han: Int,
        val latin: Int,
        val otherLetters: Int
    ) {
        val letters: Int get() = hangul + kana + han + latin + otherLetters
    }

    private fun scripts(text: String): Scripts {
        var hangul = 0
        var kana = 0
        var han = 0
        var latin = 0
        var other = 0
        for (ch in text) {
            when {
                ch in '\uAC00'..'\uD7AF' || ch in '\u1100'..'\u11FF' || ch in '\u3130'..'\u318F' -> hangul++
                ch in '\u3040'..'\u30FF' || ch in '\u31F0'..'\u31FF' || ch in '\uFF65'..'\uFF9F' -> kana++
                ch in '\u3400'..'\u4DBF' || ch in '\u4E00'..'\u9FFF' || ch in '\uF900'..'\uFAFF' -> han++
                ch in 'A'..'Z' || ch in 'a'..'z' || ch in '\uFF21'..'\uFF3A' || ch in '\uFF41'..'\uFF5A' -> latin++
                // é·ü·ñ·ğ·ą·ư 등 라틴 확장 문자(Latin-1 Supplement, Latin Extended-A/B, Vietnamese)도 라틴으로 셉니다.
                ch.isLetter() && (ch.code in 0x00C0..0x024F || ch.code in 0x1E00..0x1EFF) -> latin++
                ch.isLetter() -> other++
            }
        }
        return Scripts(hangul, kana, han, latin, other)
    }

    /** 라틴 문자만 있는 줄인지(한글·가나·한자·키릴·태국·아랍·데바나가리 없음). */
    fun isLatinOnly(text: String): Boolean {
        val s = scripts(text)
        return s.latin > 0 && s.hangul == 0 && s.kana == 0 && s.han == 0 && s.otherLetters == 0
    }

    /** 단어(글자 묶음) 목록. */
    fun words(text: String): List<String> = WORD_RE.findAll(text).map { it.value }.toList()

    /**
     * 짧은 라틴 UI 라벨·짧은 라틴 블록인지: 라틴만 있고 단어 2개 이하·글자 12개 이하.
     * 예: `OK`, `Save`, `Menu`, `Cancel`, `Sign in`, `Hello world`.
     */
    fun isShortLatin(text: String): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return false
        val s = scripts(trimmed)
        if (!isLatinOnly(trimmed)) return false
        val wordCount = words(trimmed).size
        return s.latin <= SHORT_LATIN_MAX_LETTERS && wordCount <= SHORT_LATIN_MAX_WORDS
    }

    // ------------------------------------------------------------ 라틴 언어 휴리스틱

    private val STOPWORDS: Map<String, Set<String>> = mapOf(
        LanguageCatalog.EN to setOf(
            "the", "and", "is", "are", "you", "for", "with", "that", "this", "not", "of",
            "to", "in", "on", "it", "be", "as", "at", "by", "or", "from", "have", "has",
            "was", "were", "will", "can", "all", "we", "they", "my", "your", "our"
        ),
        LanguageCatalog.DE to setOf(
            "der", "die", "das", "und", "ist", "nicht", "mit", "kein", "keine", "auch",
            "den", "dem", "des", "ein", "eine", "einen", "einem", "einer", "zu", "auf",
            "für", "sie", "wir", "ich", "du", "sind", "wird", "werden", "wie", "aber",
            "oder", "bei", "nach"
        ),
        LanguageCatalog.FR to setOf(
            "le", "la", "les", "des", "une", "et", "est", "pour", "avec", "dans", "que",
            "qui", "ne", "pas", "sur", "vous", "nous", "je", "ce", "cette", "ces", "aux",
            "du", "au", "un", "sont", "mais", "plus", "comme"
        ),
        LanguageCatalog.ES to setOf(
            "el", "los", "las", "una", "por", "para", "con", "que", "no", "del", "se", "su",
            "sus", "es", "son", "como", "pero", "más", "esta", "este", "está", "están", "en",
            "lo", "le", "ya", "sin"
        ),
        LanguageCatalog.IT to setOf(
            "il", "lo", "gli", "della", "delle", "dello", "che", "non", "per", "con", "una",
            "sono", "come", "anche", "questo", "questa", "del", "è", "di", "da", "nel",
            "nella", "più"
        ),
        LanguageCatalog.PT to setOf(
            "não", "uma", "para", "com", "que", "dos", "das", "por", "mais", "como",
            "você", "está", "são", "um", "em", "no", "na", "os", "as", "do", "da", "é",
            "seu", "sua"
        ),
        LanguageCatalog.NL to setOf(
            "het", "een", "van", "niet", "met", "voor", "zijn", "dat", "dit", "op", "aan",
            "er", "ook", "maar", "de", "en", "te", "worden", "kan"
        ),
        LanguageCatalog.TR to setOf(
            "ve", "bir", "bu", "için", "ile", "değil", "var", "yok", "çok", "ama", "daha",
            "sonra", "gibi", "olan", "olduğu"
        ),
        LanguageCatalog.PL to setOf(
            "nie", "się", "jest", "że", "czy", "jak", "dla", "przez", "jego", "tego",
            "oraz", "ale", "tak", "który", "która", "które", "można"
        ),
        LanguageCatalog.ID to setOf(
            "yang", "dan", "di", "ini", "itu", "untuk", "dengan", "tidak", "dari", "dalam",
            "akan", "pada", "ke", "adalah", "bisa"
        ),
        LanguageCatalog.VI to setOf(
            "và", "của", "không", "có", "được", "người", "này", "cho", "một", "là",
            "trong", "để", "với", "những", "các", "đã"
        )
    )

    /** 각 언어의 강한 문자 표식(드문 분음부호). 이 글자가 있으면 불용어 점수에 보너스를 줍니다. */
    private val STRONG_MARKERS: Map<String, String> = mapOf(
        LanguageCatalog.DE to "äöüß",
        LanguageCatalog.ES to "ñ¿¡",
        LanguageCatalog.PT to "ãõ",
        LanguageCatalog.PL to "ąćęłńśźż",
        LanguageCatalog.TR to "ğış",
        LanguageCatalog.VI to "ơưạảấầẩẫậắằẳẵặếềểễệốồổỗộớờởỡợứừửữựđ",
        LanguageCatalog.FR to "œéèêëàâçîïôûù"
    )

    private fun markerBonus(text: String, language: String): Int {
        val markers = STRONG_MARKERS[language] ?: return 0
        val lower = text.lowercase(Locale.ROOT)
        var hits = 0
        for (ch in markers) {
            if (lower.indexOf(ch) >= 0) hits++
        }
        if (hits == 0) return 0
        return if (language == LanguageCatalog.FR) 1 else 2
    }

    private fun stopwordHits(tokens: List<String>, language: String): Int {
        val set = STOPWORDS[language] ?: return 0
        var hits = 0
        for (token in tokens) if (token in set) hits++
        return hits
    }

    /** 점수: 불용어 히트 수 + 강한 문자 표식 보너스. */
    fun latinLanguageScore(text: String, language: String): Int =
        stopwordHits(words(text.lowercase(Locale.ROOT)), language) + markerBonus(text, language)

    /**
     * 라틴 문자만 있는 긴 줄의 언어를 보수적으로 추정합니다.
     * 비영어 후보는 근거 점수 [LATIN_LANGUAGE_MIN_SCORE] 이상이면서 영문 점수보다 높을 때만 고릅니다.
     * 기본값은 항상 EN입니다.
     */
    fun detectLatinLanguage(text: String): Detection {
        val tokens = words(text.lowercase(Locale.ROOT))
        val letters = scripts(text).latin
        if (letters == 0) {
            return Detection(LanguageCatalog.EN, 0f, guarded = true, latinOnly = false, reason = REASON_NO_LETTERS)
        }
        val enScore = stopwordHits(tokens, LanguageCatalog.EN)
        var bestLanguage = LanguageCatalog.EN
        var bestScore = enScore
        for (language in latinLanguages) {
            if (language == LanguageCatalog.EN) continue
            val score = stopwordHits(tokens, language) + markerBonus(text, language)
            if (score > bestScore) {
                bestScore = score
                bestLanguage = language
            }
        }
        val nonEnglish = bestLanguage != LanguageCatalog.EN &&
            bestScore >= LATIN_LANGUAGE_MIN_SCORE && bestScore > enScore
        val language = if (nonEnglish) bestLanguage else LanguageCatalog.EN
        val confidence = when {
            nonEnglish -> (0.55f + 0.08f * bestScore).coerceAtMost(0.95f)
            enScore >= 1 -> 0.85f
            else -> 0.60f
        }
        return Detection(
            language = language,
            confidence = confidence,
            guarded = confidence < EXTERNAL_MIN_CONFIDENCE,
            latinOnly = true,
            reason = REASON_LATIN_HEURISTIC
        )
    }

    // ------------------------------------------------------------ 자동 감지

    /**
     * 자동 감지 개별 추정. 라틴 줄은 짧으면 무조건 EN 가드, 길면 보수적 라틴 휴리스틱을 씁니다.
     * 한글·가나·한자·키릴 등 비라틴 문자는 기존 [LanguageCatalog.detectLanguage] 규칙을 따릅니다.
     * 라틴 문자가 짧은 혼합 줄에서 절대 다수이면(OCR 잡음 한 글자 섞임 등) 라틴 라벨로 보고 EN으로 가둡니다.
     */
    fun detect(text: String): Detection {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) {
            return Detection(LanguageCatalog.EN, 0f, guarded = true, latinOnly = false, reason = REASON_NO_LETTERS)
        }
        val s = scripts(trimmed)
        if (s.letters == 0) {
            return Detection(LanguageCatalog.EN, 0f, guarded = true, latinOnly = false, reason = REASON_NO_LETTERS)
        }
        if (s.latin > 0 && s.hangul == 0 && s.kana == 0 && s.han == 0 && s.otherLetters == 0) {
            if (isShortLatin(trimmed)) {
                return Detection(
                    LanguageCatalog.EN, 0.50f, guarded = true, latinOnly = true, reason = REASON_SHORT_LATIN
                )
            }
            return detectLatinLanguage(trimmed).copy(reason = REASON_LATIN_HEURISTIC)
        }
        // 짧은 혼합 줄에서 라틴 글자가 비라틴 글자보다 많으면 OCR 잡음이 섞인 라틴 라벨로 보고 EN 가드.
        if (s.latin >= 2 && s.latin > (s.hangul + s.kana + s.han + s.otherLetters) && s.letters <= SHORT_LATIN_MAX_LETTERS) {
            return Detection(
                LanguageCatalog.EN, 0.45f, guarded = true, latinOnly = false, reason = REASON_SHORT_LATIN
            )
        }
        val detected = LanguageCatalog.detectLanguage(trimmed)
        return Detection(
            language = detected,
            confidence = 0.90f,
            guarded = false,
            latinOnly = false,
            reason = REASON_SCRIPT
        )
    }

    // ------------------------------------------------------------ 외부 언어 감지 가드

    /**
     * 외부 언어 감지기(ML Kit Language-ID 등)가 돌려준 결과를 가드합니다.
     *
     * - 짧은 라틴 라벨이 희귀 언어(카탈로그 밖)나 낮은 신뢰도로 오면 EN(또는 [dominantLatin])으로 되돌립니다.
     * - 짧은 라틴 라벨에 신뢰도가 아주 높지 않은 비영어 언어가 오면 역시 되돌립니다.
     * - 충분히 긴 라틴 줄에 높은 신뢰도로 온 카탈로그 라틴 언어는 그대로 받아들입니다.
     */
    fun sanitizeExternal(
        text: String,
        rawLanguage: String,
        rawConfidence: Float,
        dominantLatin: String? = null
    ): Detection {
        val trimmed = text.trim()
        val normalizedRaw = LanguageCatalog.normalizeSource(rawLanguage)
        val fallback = dominantLatin?.takeIf { it in latinLanguages } ?: LanguageCatalog.EN
        if (trimmed.isEmpty()) {
            return Detection(LanguageCatalog.EN, 0f, guarded = true, latinOnly = false, reason = REASON_NO_LETTERS)
        }
        val latinOnly = isLatinOnly(trimmed)
        if (latinOnly && isShortLatin(trimmed)) {
            val trustNonEnglish = normalizedRaw in latinLanguages &&
                normalizedRaw != LanguageCatalog.EN &&
                rawConfidence >= SHORT_LATIN_STRONG_CONFIDENCE &&
                (dominantLatin == null || dominantLatin == normalizedRaw)
            if (normalizedRaw == LanguageCatalog.EN) {
                return Detection(LanguageCatalog.EN, 0.70f, guarded = false, latinOnly = true, reason = REASON_EXTERNAL_TRUST)
            }
            if (trustNonEnglish) {
                return Detection(normalizedRaw, rawConfidence, guarded = false, latinOnly = true, reason = REASON_EXTERNAL_TRUST)
            }
            return Detection(fallback, 0.50f, guarded = true, latinOnly = true, reason = REASON_EXTERNAL_GUARD)
        }
        if (latinOnly) {
            if (normalizedRaw in latinLanguages && rawConfidence >= EXTERNAL_MIN_CONFIDENCE) {
                return Detection(normalizedRaw, rawConfidence, guarded = false, latinOnly = true, reason = REASON_EXTERNAL_TRUST)
            }
            return Detection(fallback, 0.50f, guarded = true, latinOnly = true, reason = REASON_EXTERNAL_GUARD)
        }
        // 비라틴 문자는 스크립트 규칙으로 확정할 수 있습니다.
        val scripted = LanguageCatalog.detectLanguage(trimmed)
        return Detection(scripted, 0.90f, guarded = false, latinOnly = false, reason = REASON_SCRIPT)
    }

    // ------------------------------------------------------------ 배치 지배 언어 스무딩

    /**
     * 같은 화면/요청 묶음의 라틴 줄들 중 근거가 충분한 줄(단어 2개 이상 또는 글자 8개 이상)만 모아
     * 글자 수 가중 투표로 대표 라틴 언어를 고릅니다. 근거가 없으면 null.
     */
    fun dominantLatinLanguage(texts: List<String>): String? {
        val weights = HashMap<String, Int>()
        for (raw in texts) {
            val text = raw.trim()
            if (text.isEmpty() || !isLatinOnly(text)) continue
            val letters = scripts(text).latin
            val wordCount = words(text).size
            val enough = wordCount >= CONFIDENT_LATIN_MIN_WORDS || letters >= CONFIDENT_LATIN_MIN_LETTERS
            if (!enough) continue
            val detected = detectLatinLanguage(text)
            if (detected.language !in latinLanguages) continue
            // 근거가 약한(불용어·문자 표식이 전혀 없는) EN 줄도 EN 표로는 반영하되 가중치를 낮게 둡니다.
            val evidence = if (detected.confidence >= EXTERNAL_MIN_CONFIDENCE) letters else letters / 2
            if (evidence <= 0) continue
            weights[detected.language] = (weights[detected.language] ?: 0) + evidence
        }
        if (weights.isEmpty()) return null
        var best: String? = null
        var bestWeight = 0
        for (language in latinLanguages) {
            val weight = weights[language] ?: continue
            if (weight > bestWeight) {
                bestWeight = weight
                best = language
            }
        }
        return best
    }

    // ------------------------------------------------------------ 최종 원문 언어 해석

    /**
     * 원문 언어 설정([configuredSource])과 글자 [text]로 실제 번역에 넘길 원문 언어를 정합니다.
     *
     * - 사용자가 원문 언어를 직접 골랐으면(≠ `auto`) 그대로 돌려줍니다. 선택 언어 번역에는 영향이 없습니다.
     * - `auto`이면 [detect] 결과가 짧은 라틴 라벨·낮은 신뢰도이면 [dominantLatin] 또는 EN으로 가둡니다.
     * - 그 밖에는 감지한 언어를 돌려줍니다(희귀 언어는 절대 나오지 않음).
     */
    fun resolve(configuredSource: String, text: String, dominantLatin: String? = null): String {
        val configured = LanguageCatalog.normalizeSource(configuredSource)
        if (configured != LanguageCatalog.AUTO) return configured
        val detected = detect(text)
        val dominant = dominantLatin?.takeIf { it in latinLanguages } ?: LanguageCatalog.EN
        if (detected.latinOnly || detected.guarded) {
            if (detected.guarded || detected.confidence < EXTERNAL_MIN_CONFIDENCE) {
                return dominant
            }
        }
        val language = detected.language
        // 카탈로그 밖/희귀 언어가 나오면 절대 그대로 넘기지 않습니다.
        if (language != LanguageCatalog.AUTO && LanguageCatalog.normalizeSource(language) == LanguageCatalog.AUTO) {
            return dominant
        }
        return language
    }

    /** 묶음 전체를 한 번에 해석합니다([dominantLatinLanguage]를 한 번만 계산). */
    fun resolveBatch(configuredSource: String, texts: List<String>): List<String> {
        val configured = LanguageCatalog.normalizeSource(configuredSource)
        if (configured != LanguageCatalog.AUTO) return texts.map { configured }
        val dominant = dominantLatinLanguage(texts)
        return texts.map { resolve(configuredSource, it, dominant) }
    }
}
