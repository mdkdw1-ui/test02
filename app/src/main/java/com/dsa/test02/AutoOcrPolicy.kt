package com.dsa.test02

import kotlin.math.max
import kotlin.math.min

/**
 * v1.34: 원문 언어가 '자동'일 때 영·중·일이 섞인 화면(동영상 자막 등)을 제대로 읽기 위한 병합 규칙.
 *
 * v1.33까지 `auto` 는 중국어 → 일본어 → 한국어 → 라틴 인식기를 **하나씩 차례로** 돌려
 * 처음 비어 있지 않은 결과 하나만 썼습니다. 그래서
 * - 영어 자막이 중국어 인식기에 엉뚱한 라틴 글자로 읽히면 거기서 멈춰 영어를 놓쳤고,
 * - 한 화면에 중국어 줄과 영어 줄이 함께 있으면 한쪽만 읽었습니다.
 *
 * v1.34는 `auto` 일 때 네 인식기를 **모두** 돌려 후보 줄을 모은 뒤, 이 규칙으로 고릅니다.
 * 1. 인식기 종류에 맞는 글자가 얼마나 있는지로 점수를 매깁니다([score]).
 *    중국어 인식기의 라틴 글자, 라틴 인식기의 한자처럼 "그 인식기가 잘 못 읽는 글자"는 점수가 낮습니다.
 * 2. 자리(상자)가 겹치는 후보는 점수가 높은 하나만 남깁니다([overlaps], 좁은 상자 면적의 40% 이상 겹침).
 *    일본어 가나가 있는 줄은 일본어 인식기 후보가 중국어 후보보다 높은 점수를 받습니다.
 * 3. 글자가 2개 미만이거나 기호가 글자보다 많은 아이콘·장식·숫자만 있는 줄은 버립니다([isMeaningful]).
 * 4. 타겟 언어(예: 한국어)로 판별된 줄은 이미 원하는 언어이므로 번역에서 뺍니다.
 *    (파싱 실패로 우리 오버레이의 번역문이 다시 잡혀도 여기서 걸러집니다.)
 *
 * ### v1.38 라틴 OCR 노이즈 필터
 * LATIN 인식기가 일본어·중국어 자막 경계나 배경을 `o EM|CH,`, `TIN2-OE-OE5` 처럼 깨진 글자로
 * 오인식한 줄이 번역 상자로 덮여 원문 자막을 가리던 문제를 막습니다.
 * - [isBrokenToken]: 글자 사이에 `|`, `¦`, `\`, `~`, `^`, `_` 같은 깨진 기호가 붙은 토큰
 * - [isSerialToken]: 영문↔숫자가 3번 이상 불규칙하게 교차하는 시리얼 같은 토큰
 * - [isLikelyOcrNoise]: 위 파편뿐이거나, 12자 이하의 짧은 라틴/기호 줄에 단어다운 토큰이 없는 줄
 * - CJK·한글·키릴 등 라틴 밖 글자가 있는 줄과 정상 영어 문장·약어·날짜·모델명은 건드리지 않습니다.
 * - [selectDetailed]: CJK 인식기가 유효한 자막을 잡았고 LATIN 인식기가 그 옆/위에 1~2토큰 파편을
 *   뱉으면(Latin fragment) 그 파편을 우선 배제합니다.
 *
 * Android 클래스에 기대지 않는 순수 코틀린이라 JVM 단위 테스트([V134LogicTest], [V138LogicTest])로 검증합니다.
 */
object AutoOcrPolicy {
    /** 번역에 넣을 최소 글자 수(자모·한자·가나·라틴). 아이콘 하나(文 등)는 버립니다. */
    const val MIN_LETTERS = 2

    /** 두 후보 상자가 같은 줄로 봐야 할 겹침 비율(좁은 상자 면적 대비). */
    const val MIN_OVERLAP_RATIO = 0.40

    data class Candidate(
        val id: Int,
        val text: String,
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int,
        val kind: LanguageCatalog.OcrKind
    ) {
        val width: Int get() = right - left
        val height: Int get() = bottom - top
        val area: Long get() = width.coerceAtLeast(0).toLong() * height.coerceAtLeast(0).toLong()
    }

    /** 글자 종류별 개수. */
    data class Counts(val hangul: Int, val kana: Int, val han: Int, val latin: Int, val digits: Int, val symbols: Int) {
        val letters: Int get() = hangul + kana + han + latin
        val alnum: Int get() = letters + digits
    }

    fun count(text: String): Counts {
        var hangul = 0
        var kana = 0
        var han = 0
        var latin = 0
        var digits = 0
        var symbols = 0
        for (ch in text) {
            when {
                ch in '\uAC00'..'\uD7AF' || ch in '\u1100'..'\u11FF' || ch in '\u3130'..'\u318F' -> hangul++
                ch in '\u3040'..'\u30FF' || ch in '\u31F0'..'\u31FF' || ch in '\uFF65'..'\uFF9F' -> kana++
                ch in '\u3400'..'\u4DBF' || ch in '\u4E00'..'\u9FFF' || ch in '\uF900'..'\uFAFF' -> han++
                ch in 'A'..'Z' || ch in 'a'..'z' || ch in '\uFF21'..'\uFF3A' || ch in '\uFF41'..'\uFF5A' -> latin++
                ch in '0'..'9' || ch in '\uFF10'..'\uFF19' -> digits++
                ch.isWhitespace() -> {}
                // 라틴·키릴·그리스 등 그 밖의 알파벳도 글자로 셉니다(기호·아이콘과 구분).
                ch.isLetter() -> latin++
                else -> symbols++
            }
        }
        return Counts(hangul, kana, han, latin, digits, symbols)
    }

    /**
     * [kind] 인식기가 읽은 글자 [text]의 그럴듯함 점수. 0 이하면 버립니다.
     *
     * - 중국어 인식기: 한자가 있어야 점수가 있고, 가나·한글이 섞이면 크게 깎습니다(일본어 인식기 양보).
     * - 일본어 인식기: 가나에 큰 가중치, 한자에도 점수. 가나 없는 순수 한자는 중국어보다 낮게 둡니다.
     * - 한국어 인식기: 한글 위주.
     * - 라틴 인식기: 라틴 글자 위주. 한자·가나·한글이 있으면 크게 깎습니다.
     */
    fun score(text: String, kind: LanguageCatalog.OcrKind): Double {
        val c = count(text)
        if (c.letters == 0) return 0.0
        return when (kind) {
            LanguageCatalog.OcrKind.CHINESE -> {
                if (c.han == 0) 0.0
                else c.han * 2.0 + c.latin * 0.2 + c.digits * 0.05 -
                    c.kana * 2.5 - c.hangul * 2.0
            }
            LanguageCatalog.OcrKind.JAPANESE -> {
                if (c.kana == 0 && c.han == 0) 0.0
                else c.kana * 2.2 + c.han * 1.4 + c.latin * 0.1 + c.digits * 0.05 -
                    c.hangul * 2.0
            }
            LanguageCatalog.OcrKind.KOREAN -> {
                if (c.hangul == 0) 0.0
                else c.hangul * 2.5 + c.han * 0.2 - c.kana * 1.0 - c.latin * 0.2
            }
            LanguageCatalog.OcrKind.LATIN -> {
                if (c.latin == 0) 0.0
                else c.latin * 1.5 + c.digits * 0.2 -
                    (c.han + c.kana + c.hangul) * 3.0
            }
            LanguageCatalog.OcrKind.AUTO -> c.letters.toDouble()
        }.coerceAtLeast(0.0)
    }

    /** 점수가 같을 때 더 믿을 인식기 순서(순수 한자는 중국어를 우선). */
    fun priority(kind: LanguageCatalog.OcrKind): Int = when (kind) {
        LanguageCatalog.OcrKind.CHINESE -> 3
        LanguageCatalog.OcrKind.JAPANESE -> 2
        LanguageCatalog.OcrKind.KOREAN -> 1
        LanguageCatalog.OcrKind.LATIN -> 0
        else -> 0
    }

    /** 번역할 가치가 있는 글자인지: 글자가 2개 이상이고 기호가 글자보다 많지 않으며 OCR 깨짐 노이즈가 아니어야 합니다. */
    fun isMeaningful(text: String): Boolean {
        val c = count(text)
        if (c.letters < MIN_LETTERS) return false
        if (c.symbols > c.letters) return false
        if (isLikelyOcrNoise(text)) return false
        return true
    }

    // ---------------------------------------------------- v1.38 라틴 OCR 노이즈 필터

    /** v1.38: 토큰 안에서 글자에 붙어 있으면 OCR이 잘못 읽은 흔적(예: `o EM|CH,`의 `|`). 밑줄은 따로 처리합니다. */
    private const val BROKEN_INLINE_SYMBOLS = "|¦\\~^¬±¤§¨°"

    /** v1.38: 짧은 순수 라틴/기호 줄 기준. 이 글자 수 이하이고 단어다운 토큰이 없으면 노이즈. */
    const val LATIN_NOISE_MAX_CHARS = 12

    /** v1.38: 영문↔숫자 전환이 이만큼 이상이면 시리얼·깨진 토큰으로 봅니다(예: `TIN2-OE-OE5`). */
    const val SERIAL_MIN_TRANSITIONS = 3

    /** v1.38: CJK 자막 옆에 붙은 라틴 파편으로 볼 최대 토큰 수. */
    const val LATIN_FRAGMENT_MAX_TOKENS = 2

    /** v1.38: CJK 자막과 라틴 파편의 인접 허용 간격(두 상자 중 큰 줄 높이 배수). */
    const val ADJACENT_GAP_RATIO = 1.0

    /** 실제 영어 단어로 봐도 되는 대문자 약어(모음이 없어도 통과). */
    private val COMMON_ABBREVIATIONS: Set<String> = setOf(
        "TV", "PC", "GPS", "PDF", "HTML", "HTTP", "HTTPS", "CSS", "SQL", "PHP",
        "SSD", "HDD", "FPS", "RPG", "NPC", "PVP", "MMO", "DLC", "OST", "MV", "BGM",
        "DJ", "MC", "BJ", "CM", "CF", "VS", "MR", "MRS", "MS", "DR", "JR", "SR", "ST",
        "OK", "Q&A", "RTX", "GTX", "RX", "MX", "SE", "XR", "BMW", "KFC", "NBA", "IBM", "AMD",
        "LG", "SK", "KT", "CJ", "SBS", "MBC", "KBS", "JTBC", "BTS", "NCT",
        "MP3", "MP4", "AVI", "MKV", "MOV", "PNG", "ZIP", "RAR", "EXE", "APK", "URL",
        "HD", "FHD", "UHD", "QHD", "SD", "DVD", "CD", "VR", "AR", "IT", "SNS", "SMS",
        "MMS", "LCD", "NFC", "KTV", "BBQ"
    )

    private val WHITESPACE = Regex("\\s+")
    private const val EDGE_PUNCTUATION = ".,!?;:\"'()[]{}<>…“”‘’"

    private fun trimToken(raw: String): String = raw.trim { it in EDGE_PUNCTUATION }

    private fun isLatinLetter(ch: Char): Boolean =
        ch in 'A'..'Z' || ch in 'a'..'z' || ch in '\uFF21'..'\uFF3A' || ch in '\uFF41'..'\uFF5A'

    private fun isVowel(ch: Char): Boolean = ch in "aeiouAEIOU"

    /** 라틴 문자가 아닌 알파벳(키릴·그리스·아랍·태국 등)이 있는지. 그런 글자는 라틴 노이즈 규칙에서 뺍니다. */
    private fun hasNonLatinLetters(text: String): Boolean =
        text.any { it.isLetter() && !isLatinLetter(it) }

    /**
     * v1.38: 토큰이 글자에 붙은 깨진 기호(`|`, `¦`, `\`, `~`, `^`)를 품고 있는지.
     * 밑줄 `_` 은 글자 사이에 있을 때만 보고, `john_doe` 처럼 단어다운 조각이 있으면 허용합니다.
     */
    fun isBrokenToken(rawToken: String): Boolean {
        val t = trimToken(rawToken)
        if (t.length < 2) return false
        if (t.none { it.isLetter() }) return false
        if (t.contains('_')) {
            val parts = t.split('_').filter { it.isNotEmpty() }
            val wordPart = parts.any { isWordSegment(it) }
            val otherBroken = t.any { it in BROKEN_INLINE_SYMBOLS && it != '_' }
            if (!wordPart && !otherBroken && parts.size >= 2) return true
        }
        for (i in t.indices) {
            val ch = t[i]
            if (ch in BROKEN_INLINE_SYMBOLS) {
                val before = i > 0 && t[i - 1].isLetterOrDigit()
                val after = i < t.length - 1 && t[i + 1].isLetterOrDigit()
                if (before || after) return true
            }
        }
        return false
    }

    /** v1.38: 영문↔숫자 글자 종류가 바뀌는 횟수(하이픈·기호는 건너뜀). */
    fun classTransitions(rawToken: String): Int {
        val t = trimToken(rawToken)
        var transitions = 0
        var last = 0
        for (ch in t) {
            val cur = when {
                ch.isLetter() -> 1
                ch.isDigit() -> 2
                else -> 0
            }
            if (cur == 0) continue
            if (last != 0 && cur != last) transitions++
            last = cur
        }
        return transitions
    }

    /** v1.38: `TIN2-OE-OE5` 처럼 영문·숫자가 불규칙하게 3번 이상 교차하는 시리얼·깨진 토큰인지. */
    fun isSerialToken(rawToken: String): Boolean {
        val t = trimToken(rawToken)
        if (t.length < 4) return false
        var letters = 0
        var digits = 0
        for (ch in t) {
            if (ch.isLetter()) letters++ else if (ch.isDigit()) digits++
        }
        if (letters == 0 || digits == 0) return false
        return classTransitions(t) >= SERIAL_MIN_TRANSITIONS
    }

    /** 하이픈 등으로 나눈 조각 하나가 실제 단어처럼 읽히는지(2자 이상 + 모음, 2자 대문자 파편은 약어만). */
    private fun isWordSegment(raw: String): Boolean {
        val seg = raw.trim { it in EDGE_PUNCTUATION || it == '’' }
        if (seg.length < 2) return false
        var letters = 0
        var lower = 0
        var vowel = false
        for (ch in seg) {
            when {
                ch.isLetter() -> {
                    letters++
                    if (!isLatinLetter(ch)) {
                        // 라틴 밖 문자(키릴 등)는 단어처럼 취급합니다.
                        vowel = true
                    } else {
                        if (ch in 'a'..'z') lower++
                        if (isVowel(ch)) vowel = true
                    }
                }
                ch == '\'' || ch == '’' || ch == '-' -> {}
                // 숫자·기호가 섞인 조각은 단어가 아닙니다(예: OE5, TIN2).
                else -> return false
            }
        }
        if (letters < 2 || !vowel) return false
        // 전부 대문자인 2글자 파편(EM, CH, OE 등)은 흔한 약어일 때만 단어로 인정합니다.
        if (lower == 0 && letters < 3 && seg.uppercase() !in COMMON_ABBREVIATIONS) return false
        return true
    }

    /** v1.38: 토큰 하나가 실제 영어 단어·약어다운지(깨진 기호·시리얼 토큰은 제외). */
    fun isWordLikeToken(rawToken: String): Boolean {
        val t = trimToken(rawToken)
        if (t.isEmpty()) return false
        if (isBrokenToken(t) || isSerialToken(t)) return false
        val bare = t.trim { it in EDGE_PUNCTUATION || it == '’' || it == '-' }
        if (bare.isEmpty()) return false
        if (bare.length == 1) return bare == "I" || bare == "a" || bare == "A"
        if (bare.uppercase() in COMMON_ABBREVIATIONS) return true
        // 하이픈·슬래시로 이어진 조각 중 하나라도 단어 같으면 통과: Wi-Fi, USB-C, COVID-19
        val segments = bare.split('-', '–', '—', '/').filter { it.isNotEmpty() }
        return segments.any { isWordSegment(it) }
    }

    /** `SM-G991N` 처럼 대문자·숫자·하이픈이 짧게 이어진 모델명 코드인지(짧은 줄 노이즈 규칙에서 제외). */
    private fun isModelCodeToken(rawToken: String): Boolean {
        val t = trimToken(rawToken)
        if (t.length < 4 || !t.contains('-')) return false
        if (isBrokenToken(t) || isSerialToken(t)) return false
        var letters = 0
        var digits = 0
        for (ch in t) {
            if (ch.isLetter()) letters++ else if (ch.isDigit()) digits++
        }
        return letters >= 2 && digits >= 1 && classTransitions(t) < SERIAL_MIN_TRANSITIONS
    }

    /** `B2B`, `H2O` 처럼 글자 사이에 숫자 하나가 끼어 있는 짧은 약어인지(짧은 줄 노이즈 규칙에서 제외). */
    private fun isInlineDigitCodeToken(rawToken: String): Boolean {
        val t = trimToken(rawToken)
        if (t.length !in 3..6) return false
        if (isBrokenToken(t) || isSerialToken(t)) return false
        var digits = 0
        for (i in t.indices) {
            val ch = t[i]
            when {
                ch.isDigit() -> {
                    digits++
                    val beforeLetter = i > 0 && t[i - 1].isLetter()
                    val afterLetter = i < t.length - 1 && t[i + 1].isLetter()
                    if (!beforeLetter || !afterLetter) return false
                }
                ch.isLetter() -> {}
                else -> return false
            }
        }
        return digits == 1
    }

    /**
     * v1.38: 라틴 OCR 인식기가 자막 경계·배경 노이즈를 잘못 읽어 만든 깨진 문자열인지.
     *
     * - CJK·한글·키릴 등 라틴 밖 글자가 섞인 줄은 절대 노이즈로 보지 않습니다.
     * - 깨진 기호 토큰만 있고 단어다운 토큰이 없으면 노이즈(예: `o EM|CH,`).
     * - 시리얼 같은 영숫자 교차 토큰만 있고 단어다운 토큰이 없으면 노이즈(예: `TIN2-OE-OE5`).
     * - 12자 이하의 짧은 순수 라틴/기호 줄에 단어다운 토큰이 없으면 노이즈.
     */
    fun isLikelyOcrNoise(text: String): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return false
        val c = count(trimmed)
        if (c.kana > 0 || c.han > 0 || c.hangul > 0) return false
        if (hasNonLatinLetters(trimmed)) return false
        // 숫자·기호만 있는 줄은 글자 수 검사(isMeaningful)가 따로 걸러 냅니다.
        if (c.latin == 0) return false
        val tokens = trimmed.split(WHITESPACE).filter { it.isNotEmpty() }
        var broken = 0
        var serial = 0
        var wordLike = 0
        for (token in tokens) {
            when {
                isBrokenToken(token) -> broken++
                isSerialToken(token) -> serial++
                isWordLikeToken(token) -> wordLike++
            }
        }
        if (broken > 0 && wordLike == 0) return true
        if (serial > 0 && wordLike == 0) return true
        val visible = trimmed.count { !it.isWhitespace() }
        if (visible <= LATIN_NOISE_MAX_CHARS && wordLike == 0 &&
            tokens.none { isModelCodeToken(it) || isInlineDigitCodeToken(it) }
        ) return true
        return false
    }

    /** v1.38: 정상 영어 문장이 아닌 1~2토큰 파편인지(단어다운 토큰이 하나도 없음). */
    fun isLatinFragment(text: String): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return false
        val c = count(trimmed)
        if (c.kana > 0 || c.han > 0 || c.hangul > 0) return false
        if (hasNonLatinLetters(trimmed)) return false
        val tokens = trimmed.split(WHITESPACE).filter { it.isNotEmpty() }
        if (tokens.isEmpty() || tokens.size > LATIN_FRAGMENT_MAX_TOKENS) return false
        return tokens.none { isWordLikeToken(it) }
    }

    /**
     * v1.38: 두 상자가 겹치거나, 같은 줄 옆 / 바로 위아래로 붙어 있는지.
     * 간격이 두 상자 중 큰 줄 높이 × [ADJACENT_GAP_RATIO] 이내이고 다른 축 범위가 조금이라도 겹치면 인접으로 봅니다.
     */
    fun adjacent(a: Candidate, b: Candidate, gapRatio: Double = ADJACENT_GAP_RATIO): Boolean {
        val iw = min(a.right, b.right) - max(a.left, b.left)
        val ih = min(a.bottom, b.bottom) - max(a.top, b.top)
        if (iw > 0 && ih > 0) return true
        val lineHeight = max(a.height, b.height).coerceAtLeast(1) * gapRatio
        val gapX = max(0, max(a.left, b.left) - min(a.right, b.right))
        val gapY = max(0, max(a.top, b.top) - min(a.bottom, b.bottom))
        // 가로로 나란히: 세로 범위가 겹칠 때 가로 간격이 줄 높이 이내
        if (ih > 0 && gapX <= lineHeight) return true
        // 위아래로 붙음: 가로 범위가 겹칠 때 세로 간격이 줄 높이 이내
        if (iw > 0 && gapY <= lineHeight) return true
        return false
    }

    private fun isCjkKind(kind: LanguageCatalog.OcrKind): Boolean =
        kind == LanguageCatalog.OcrKind.CHINESE || kind == LanguageCatalog.OcrKind.JAPANESE

    /** 두 후보 상자가 같은 줄을 가리키는지(겹침이 좁은 상자 면적의 [MIN_OVERLAP_RATIO] 이상). */
    fun overlaps(a: Candidate, b: Candidate): Boolean {
        val iw = min(a.right, b.right) - max(a.left, b.left)
        val ih = min(a.bottom, b.bottom) - max(a.top, b.top)
        if (iw <= 0 || ih <= 0) return false
        val intersection = iw.toLong() * ih.toLong()
        val narrower = min(a.area, b.area).coerceAtLeast(1L)
        return intersection.toDouble() / narrower.toDouble() >= MIN_OVERLAP_RATIO
    }

    /**
     * v1.35: 선택 결과에 점수 1위 후보의 인식기([winnerKind])와 후보가 남은 인식기 종류([kindsPresent])를
     * 함께 보탭니다. 동영상 Sticky OCR이 다음 회차에 어떤 인식기를 먼저 돌릴지 정하는 데 씁니다.
     */
    data class Selection(
        val lines: List<Candidate>,
        val winnerKind: LanguageCatalog.OcrKind?,
        val kindsPresent: Set<LanguageCatalog.OcrKind>
    )

    /**
     * 여러 인식기의 후보를 골라 번역할 줄 목록(위→아래, 왼→오른쪽)을 돌려줍니다.
     *
     * 겹치는 후보는 점수가 가장 높은 하나만 남기고, 그 뒤 타겟 언어 줄을 뺍니다.
     * (타겟 언어 줄을 먼저 빼면 그 줄에 겹쳐 있던 다른 인식기의 엉뚱한 후보가 살아남습니다.)
     */
    fun select(
        candidates: List<Candidate>,
        targetLang: String = LanguageCatalog.KO
    ): List<Candidate> = selectDetailed(candidates, targetLang).lines

    fun selectDetailed(
        candidates: List<Candidate>,
        targetLang: String = LanguageCatalog.KO
    ): Selection {
        val target = LanguageCatalog.normalizeTarget(targetLang)
        // v1.38: 중국어·일본어 인식기가 잡은 유효한 자막 줄(이중 자막에서 라틴 파편을 배제하는 기준).
        val validCjk = candidates.filter { c ->
            c.width > 0 && c.height > 0 && isCjkKind(c.kind) &&
                isMeaningful(c.text) && score(c.text, c.kind) > 0.0
        }
        val scored = ArrayList<Pair<Candidate, Double>>()
        for (c in candidates) {
            if (c.width <= 0 || c.height <= 0) continue
            if (!isMeaningful(c.text)) continue
            val s = score(c.text, c.kind)
            if (s <= 0.0) continue
            // v1.38: 이중 자막 방어 — CJK 자막 옆/위에 LATIN 인식기가 뱉은 1~2토큰 파편은 우선 배제합니다.
            // 정상 영어 문장·약어(Hello world, OK 등)는 isLatinFragment가 false라 그대로 남습니다.
            if (c.kind == LanguageCatalog.OcrKind.LATIN && isLatinFragment(c.text) &&
                validCjk.any { adjacent(it, c) }
            ) continue
            scored.add(c to s)
        }
        scored.sortWith(
            compareByDescending<Pair<Candidate, Double>> { it.second }
                .thenByDescending { priority(it.first.kind) }
                .thenByDescending { it.first.area }
                .thenBy { it.first.top }
                .thenBy { it.first.left }
        )
        val kept = ArrayList<Candidate>()
        for ((candidate, _) in scored) {
            if (kept.any { overlaps(it, candidate) }) continue
            kept.add(candidate)
        }
        val translated = kept.filter { candidate ->
            // 한 관리자 인식기 결과가 통째로 한 언어로 판별되면 그 언어로 번역합니다.
            LanguageCatalog.detectLanguage(candidate.text) != target
        }
        return Selection(
            lines = translated.sortedWith(compareBy({ it.top }, { it.left }, { it.right }, { it.bottom })),
            winnerKind = kept.firstOrNull()?.kind,
            kindsPresent = kept.map { it.kind }.toSet()
        )
    }
}
