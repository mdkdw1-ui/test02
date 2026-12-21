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
 * ### v1.39 CJK 배경 오인식·워터마크 필터
 * 중국어/일본어 인식기가 자막 없는 야외 배경(담장·아스팔트·나뭇잎)을
 * `128 初期の場合。小西ペアタイプ 0}` 처럼 기형 기호와 숫자가 섞인 한자·가나 줄로 오인식해
 * 번역 상자(`128 초창기의 경우. 샤오 시 페어 타입 0}`)가 뜨던 문제를 막습니다.
 * - [isLikelyCjkNoise]: CJK/한글 줄의 기형 코드 기호(`{`, `}`, `|`, `\`, `^`), 짝 안 맞는
 *   ASCII 괄호(`()[]`), 숫자·라틴과 섞인 짝 안 맞는 CJK 괄호/따옴표, 숫자+고립 CJK 파편([isIsolatedCjkFragment])
 * - [isVideoWatermark]: 동영상 모드에서 화면 모서리의 아주 작은 글자(예: `Jable.tv`, `IPPA 010054`)를
 *   후보에서 제외합니다. `selectDetailed(..., frameWidth, frameHeight)` 로 프레임 크기를 넘길 때만 적용합니다.
 * - 정상 일본어·중국어·한국어 자막(1~2줄, 이중 자막, 숫자가 든 날짜·단위·따옴표 포함)은 그대로 통과합니다.
 *
 * ### v1.42 말줄임/소리표만 남은 껍데기 줄 차단
 * OCR이 자막의 말줄임(`…`, `......`)을 `ーーー` 나 `・・・` 처럼 소리표·가운데점만으로 읽은 줄이
 * `kana`(\u3040~\u30FF)로 세어져 번역 대상이 되고, 진짜 자막과 번갈아 잡히며 재번역·깜박임을 만들었습니다.
 * [isPauseOnlyLine] 으로 실제 글자 없이 소리표·가운데점만 있는 줄을 노이즈로 버립니다([isLikelyOcrNoise]).
 * `コーヒー` 처럼 소리표가 글자 사이에 든 정상 문장은 그대로 둡니다.
 *
 * Android 클래스에 기대지 않는 순수 코틀린이라 JVM 단위 테스트([V134LogicTest], [V138LogicTest], [V139LogicTest])로 검증합니다.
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
    private const val BROKEN_INLINE_SYMBOLS = "|¦\\~^¬±¤§¨"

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
        "MMS", "LCD", "NFC", "KTV", "BBQ",
        "NO", "GO", "HI", "ON", "UP", "IN", "AT", "TO", "OF", "IS", "IT", "BE",
        "DO", "ME", "MY", "HE", "WE", "US", "SO", "OR", "BY", "IF", "AN", "AS",
        "AM", "PM", "AI", "UI", "UX", "ID", "IP"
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
        // v1.42: 말줄임을 소리표·가운데점만으로 읽은 껍데기 줄(`ーーー`, `・・・`, `……`).
        if (isPauseOnlyLine(trimmed)) return true
        val c = count(trimmed)
        // v1.39: CJK·한글 줄도 기형 기호·짝 안 맞는 괄호·숫자+고립 CJK 파편이면 노이즈로 봅니다.
        if (c.kana > 0 || c.han > 0 || c.hangul > 0) return isLikelyCjkNoise(trimmed)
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

    // ---------------------------------------------------- v1.39 CJK 배경 오인식·워터마크 필터

    /** v1.39: CJK/한글 자막에 섞이면 기형인 코드성 기호(중괄호·파이프·역슬래시·캐럿). */
    private const val BROKEN_CJK_SYMBOLS = "{}|\\^"

    /** v1.39: 숫자+고립 CJK 파편 줄로 볼 최대 CJK 글자 수. */
    const val ISOLATED_CJK_MAX_LETTERS = 3

    /** v1.39: 고립 CJK 파편 줄로 볼 최소 숫자 토큰 수(예: `128 初期 0`). */
    const val ISOLATED_CJK_MIN_DIGIT_TOKENS = 2

    /** 날짜·개수 단위로 쓰여 고립 파편으로 오인하면 안 되는 한자·가나. */
    private const val DATE_COUNTER_CHARS = "年月日時分秒号號回番第話话個个枚人本円元点階歳才週間"

    /** ASCII 괄호 짝. 짝이 안 맞으면 CJK 줄에서도 기형으로 봅니다. */
    private val ASCII_BRACKET_PAIRS: List<Pair<Char, Char>> = listOf(
        '(' to ')', '[' to ']', '{' to '}'
    )

    /**
     * v1.39: 전각 괄호·따옴표 짝. 일본어 자막은 두 줄에 걸쳐 `「` … `」` 를 나눠 쓰기도 하므로
     * 짝이 안 맞아도 숫자·라틴이 섞였을 때만 노이즈로 봅니다.
     */
    private val CJK_BRACKET_PAIRS: List<Pair<Char, Char>> = listOf(
        '（' to '）', '［' to '］', '｛' to '｝',
        '「' to '」', '『' to '』', '【' to '】', '《' to '》', '〈' to '〉', '〔' to '〕'
    )

    /** v1.39: 동영상 화면 모서리 워터마크로 볼 최대 줄 높이 비율(프레임 높이 대비). */
    const val WATERMARK_MAX_HEIGHT_RATIO = 0.06f

    /** v1.39: 워터마크 가장자리 가로 구역 비율(왼쪽·오른쪽 각각). */
    const val WATERMARK_EDGE_X_RATIO = 0.22f

    /** v1.39: 워터마크 가장자리 세로 구역 비율(위쪽·아래쪽 각각). */
    const val WATERMARK_EDGE_Y_RATIO = 0.15f

    /** v1.39: 워터마크 후보의 최대 가로 폭 비율(좌우 워터마크가 합쳐진 큰 상자 방지). */
    const val WATERMARK_MAX_WIDTH_RATIO = 0.35f

    private fun isCjkWordChar(ch: Char): Boolean =
        ch in '\uAC00'..'\uD7AF' || ch in '\u1100'..'\u11FF' || ch in '\u3130'..'\u318F' ||
            ch in '\u3040'..'\u30FF' || ch in '\u31F0'..'\u31FF' || ch in '\uFF65'..'\uFF9F' ||
            ch in '\u3400'..'\u4DBF' || ch in '\u4E00'..'\u9FFF' || ch in '\uF900'..'\uFAFF'

    private fun isDigitChar(ch: Char): Boolean =
        ch in '0'..'9' || ch in '\uFF10'..'\uFF19'

    private fun bracketsMatched(text: String, pairs: List<Pair<Char, Char>>): Boolean {
        if (pairs.isEmpty()) return true
        val openToClose = HashMap<Char, Char>(pairs.size)
        val closeToOpen = HashMap<Char, Char>(pairs.size)
        for ((open, close) in pairs) {
            openToClose[open] = close
            closeToOpen[close] = open
        }
        val expected = ArrayList<Char>()
        for (ch in text) {
            val close = openToClose[ch]
            if (close != null) {
                expected.add(close)
                continue
            }
            if (ch in closeToOpen) {
                if (expected.isEmpty()) return false
                if (expected.removeAt(expected.size - 1) != ch) return false
            }
        }
        return expected.isEmpty()
    }

    /** v1.39: ASCII 괄호 `()[]{}` 짝이 안 맞는지(전각/반각 혼용 괄호는 통일해 비교). */
    fun hasUnbalancedAsciiBrackets(text: String): Boolean {
        val normalized = text.map {
            when (it) {
                '（' -> '('; '）' -> ')'
                '［' -> '['; '］' -> ']'
                '｛' -> '{'; '｝' -> '}'
                else -> it
            }
        }.joinToString("")
        return !bracketsMatched(normalized, ASCII_BRACKET_PAIRS)
    }

    /** v1.39: 전각 괄호·일본어 따옴표 짝이 안 맞는지. */
    fun hasUnbalancedCjkBrackets(text: String): Boolean = !bracketsMatched(text, CJK_BRACKET_PAIRS)

    /** v1.39: 숫자와 고립된 짧은 CJK 조각이 섞인 배경 오인식인지(예: `128 初期 0`, `12 ああ 34`, `128初期0`). */
    fun isIsolatedCjkFragment(text: String): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return false
        val c = count(trimmed)
        val cjk = c.han + c.kana
        if (cjk !in 1..ISOLATED_CJK_MAX_LETTERS) return false
        if (c.digits == 0) return false
        val cjkChars = trimmed.filter { isCjkWordChar(it) }
        // 날짜·개수 단위(12月20日, 第12話, 2026年 …)는 자연스러운 짧은 줄이므로 건드리지 않습니다.
        if (cjkChars.isNotEmpty() && cjkChars.all { it in DATE_COUNTER_CHARS }) return false
        val tokens = trimmed.split(WHITESPACE).filter { it.isNotEmpty() }
        val digitTokens = tokens.count { token ->
            token.any { isDigitChar(it) } && token.none { it.isLetter() }
        }
        if (digitTokens >= ISOLATED_CJK_MIN_DIGIT_TOKENS) return true
        // 공백 없이 숫자-한자/가나-숫자가 한 덩어리로 붙은 경우(예: 128初期0)
        val start = trimmed.indexOfFirst { !isDigitChar(it) && !it.isWhitespace() }
        if (start > 0) {
            val end = trimmed.indexOfLast { !isDigitChar(it) && !it.isWhitespace() }
            if (end >= start && end < trimmed.length - 1) {
                val hasPrefixDigits = trimmed.substring(0, start).any { isDigitChar(it) }
                val hasSuffixDigits = trimmed.substring(end + 1).any { isDigitChar(it) }
                if (hasPrefixDigits && hasSuffixDigits) return true
            }
        }
        return false
    }

    /** v1.42: 소리표·가운데점·말줄임만으로 된 "껍데기" 줄로 볼 수 있는 문자들. */
    private const val PAUSE_ONLY_CHARS = "ーｰ〜～・･•…‥"

    /**
     * v1.42: 글자 없이 소리표(`ーーー`)·가운데점(`・・・`)·말줄임(`……`)만 있는 줄인지.
     * OCR이 말줄임을 `ーーー` 로 읽으면 `kana` 로 세어져 번역 대상이 되고 진짜 자막과 번갈아 잡히며
     * 재번역·깜박임을 만듭니다. 이런 껍데기 줄은 노이즈로 봅니다.
     */
    fun isPauseOnlyLine(text: String): Boolean {
        var sawPause = false
        for (ch in text) {
            if (ch.isWhitespace()) continue
            if (ch in PAUSE_ONLY_CHARS) {
                sawPause = true
                continue
            }
            return false
        }
        return sawPause
    }

    /**
     * v1.39: CJK(한자·가나)·한글 줄이 배경/워터마크 오인식인지.
     *
     * - `{`, `}`, `|`, `\`, `^` 같은 코드성 기호가 섞이면 노이즈(예: `128 … 0}`).
     * - ASCII 괄호 `()[]{}` 짝이 안 맞으면 노이즈.
     * - 전각 괄호·따옴표 짝이 안 맞더라도 숫자·라틴이 섞였을 때만 노이즈(두 줄로 나뉜 `「` … `」` 보호).
     * - 숫자 토큰·숫자 테두리 사이에 낀 1~3글자 CJK 조각은 노이즈([isIsolatedCjkFragment]).
     * - v1.42: 글자 없이 소리표·가운데점·말줄임만 있는 껍데기 줄은 노이즈([isPauseOnlyLine]).
     * - 자연스러운 일본어·중국어·한국어 문장과 숫자가 든 날짜·단위·% 표기는 그대로 둡니다.
     */
    fun isLikelyCjkNoise(text: String): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return false
        if (isPauseOnlyLine(trimmed)) return true
        val c = count(trimmed)
        if (c.han == 0 && c.kana == 0 && c.hangul == 0) return false
        if (trimmed.any { it in BROKEN_CJK_SYMBOLS }) return true
        if (hasUnbalancedAsciiBrackets(trimmed)) return true
        // 한글 줄은 기형 기호·ASCII 괄호 검사까지만 합니다(자연스러운 한글 문장 보호).
        if (c.han == 0 && c.kana == 0) return false
        if (hasUnbalancedCjkBrackets(trimmed) && (c.digits > 0 || c.latin > 0)) return true
        if (isIsolatedCjkFragment(trimmed)) return true
        return false
    }

    /**
     * v1.39: 동영상 모드에서 화면 모서리의 아주 작은 글자(워터마크)인지.
     *
     * 줄 높이가 프레임 높이의 [WATERMARK_MAX_HEIGHT_RATIO](6%) 이하이고, 가로 폭이
     * [WATERMARK_MAX_WIDTH_RATIO](35%) 이하이며, 상자의 중심이 좌우 끝 [WATERMARK_EDGE_X_RATIO](22%)·
     * 상하 끝 [WATERMARK_EDGE_Y_RATIO](15%) 구역 안(모서리)일 때만 워터마크로 봅니다.
     * 화면 가운데의 자막(작은 글씨 포함)과 큰 로고는 걸리지 않습니다.
     */
    fun isVideoWatermark(candidate: Candidate, frameWidth: Int, frameHeight: Int): Boolean {
        if (frameWidth <= 0 || frameHeight <= 0) return false
        if (candidate.width <= 0 || candidate.height <= 0) return false
        if (candidate.height > frameHeight * WATERMARK_MAX_HEIGHT_RATIO) return false
        if (candidate.width > frameWidth * WATERMARK_MAX_WIDTH_RATIO) return false
        val cx = (candidate.left + candidate.right) / 2f
        val cy = (candidate.top + candidate.bottom) / 2f
        val edgeX = cx < frameWidth * WATERMARK_EDGE_X_RATIO ||
            cx > frameWidth * (1f - WATERMARK_EDGE_X_RATIO)
        val edgeY = cy < frameHeight * WATERMARK_EDGE_Y_RATIO ||
            cy > frameHeight * (1f - WATERMARK_EDGE_Y_RATIO)
        return edgeX && edgeY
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
        targetLang: String = LanguageCatalog.KO,
        frameWidth: Int = 0,
        frameHeight: Int = 0
    ): List<Candidate> = selectDetailed(candidates, targetLang, frameWidth, frameHeight).lines

    fun selectDetailed(
        candidates: List<Candidate>,
        targetLang: String = LanguageCatalog.KO,
        frameWidth: Int = 0,
        frameHeight: Int = 0
    ): Selection {
        val target = LanguageCatalog.normalizeTarget(targetLang)
        // v1.39: 동영상 모드에서 프레임 크기를 넘기면 모서리의 작은 워터마크 후보를 먼저 배제합니다.
        val videoFrame = frameWidth > 0 && frameHeight > 0
        fun isWatermark(c: Candidate): Boolean =
            videoFrame && isVideoWatermark(c, frameWidth, frameHeight)
        // v1.38: 중국어·일본어 인식기가 잡은 유효한 자막 줄(이중 자막에서 라틴 파편을 배제하는 기준).
        val validCjk = candidates.filter { c ->
            c.width > 0 && c.height > 0 && isCjkKind(c.kind) && !isWatermark(c) &&
                isMeaningful(c.text) && score(c.text, c.kind) > 0.0
        }
        val scored = ArrayList<Pair<Candidate, Double>>()
        for (c in candidates) {
            if (c.width <= 0 || c.height <= 0) continue
            if (isWatermark(c)) continue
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
        // v1.41: 같은 프레임의 라틴 줄들로 지배 언어를 먼저 구해, 짧은 라틴 UI 라벨이
        // 엉뚱한 언어로 판정되거나 타겟 언어로 오인돼 빠지지 않게 합니다.
        val dominantLatin = AutoLanguageGuard.dominantLatinLanguage(kept.map { it.text })
        val translated = kept.filter { candidate ->
            // 한 관리자 인식기 결과가 통째로 한 언어로 판별되면 그 언어로 번역합니다.
            AutoLanguageGuard.resolve(LanguageCatalog.AUTO, candidate.text, dominantLatin) != target
        }
        return Selection(
            lines = translated.sortedWith(compareBy({ it.top }, { it.left }, { it.right }, { it.bottom })),
            winnerKind = kept.firstOrNull()?.kind,
            kindsPresent = kept.map { it.kind }.toSet()
        )
    }
}
