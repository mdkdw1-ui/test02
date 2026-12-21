package com.dsa.test02

/**
 * v1.37: 번역 전 보호 전처리 + 원복(결정론적 순수 로직).
 *
 * 번역 엔진은 URL·이메일·날짜·금액·소수·버전 번호를 제멋대로 바꾸거나(예: `v1.37.0` →
 * `v1.37.0입니다`, 한자·전각 숫자로 변형) 아예 빠뜨리기도 합니다. 그래서 번역 전에
 * 아래 구조를 플레이스홀더(`[[#1]]`, `[[#2]]` …)로 바꿔 두고, 번역이 끝나면 원래
 * 문자열로 되돌립니다. 같은 전처리로 로컬 [Glossary] 용어도 플레이스홀더로 보호해
 * 사용자가 정한 고정 번역어로 일관되게 원복합니다.
 *
 * ### 보호 대상과 우선순위
 * 1. URL (`https://…`, `www.…`) — 끝의 문장부호·짝 없는 괄호는 제외
 * 2. 이메일
 * 3. 날짜 (`2026-12-20`, `2026/12/20`, `2026.12.20`, `2026년 12월 20일`, `12월 20일`, `2026年12月20日`, `12月20日`, `12/20/2026`)
 * 4. 버전 번호 (`v1.37`, `1.37.0`, `2.0.1-beta`)
 * 5. 금액 (`₩1,000`, `$9.99`, `1,234원`, `2만원`, `100元`, `500円`, `10 USD`)
 * 6. 소수 (`3.14`, `1,234.56`)
 * 7. 시각 (`12:30`, `09:05:12`)
 * 8. 일반 숫자 (`3`, `1,234`, `100%`) — 단 영숫자 단어 안(`5G`)과 자리표시자 모양(`[[#1]]`)·인용 표기(`[1]`) 안의 숫자는 제외
 * 우선순위가 높은 규칙이 앞자리에서 먼저 잡고, 이미 잡은 범위와 겹치는 후보는 버립니다.
 * 용어집은 보호 구간과 겹치지 않는 곳에서만(긴 원문 우선) 플레이스홀더로 바꿉니다.
 *
 * ### 원복 안전 폴백
 * 번역기가 플레이스홀더를 그대로 두면 바로 원복합니다. 흔한 변형도 받아 줍니다:
 * 전각 숫자·괄호(`［［＃１］］`), 안쪽 공백(`[[ # 1 ]]`), 괄호 하나 빠짐(`[#1]`),
 * 마커 빠짐(`[[1]]`). 그래도 플레이스홀더가 사라졌다면 정보를 잃지 않도록:
 * - 보호 토큰: 번역문에 원래 값이 이미 있으면 인정, 없으면 번역문 끝에 원래 값을 덧붙임
 * - 용어집 토큰: 번역문에 고정 번역어가 있으면 인정, 원문이 남아 있으면 고정 번역어로 치환,
 *   둘 다 없으면 끝에 고정 번역어를 덧붙임
 * 이때 [RestoreResult.restoredAll]이 `false`가 되어 호출 쪽이 상태를 알 수 있습니다.
 *
 * Android 클래스에 기대지 않는 순수 코틀린이라 JVM 단위 테스트([V137LogicTest])로 검증합니다.
 */
object TextProtectionPolicy {
    enum class TokenKind { PROTECTED, GLOSSARY }

    /** 플레이스홀더 하나. [replacement]는 원복 때 넣을 문자열(보호=원문, 용어집=고정 번역어). */
    data class Token(
        val placeholder: String,
        val original: String,
        val replacement: String,
        val kind: TokenKind
    )

    /** 전처리 결과. [masked]를 번역기에 보내고, 번역 결과를 [restore]로 원복합니다. */
    data class Prepared(
        val masked: String,
        val tokens: List<Token>,
        val marker: String = "#"
    ) {
        val hasTokens: Boolean get() = tokens.isNotEmpty()
    }

    data class RestoreResult(
        val text: String,
        val restoredAll: Boolean,
        val missing: List<Token>
    )

    private data class MatchCandidate(
        val start: Int,
        val end: Int,
        val priority: Int,
        val value: String,
        val kind: TokenKind,
        val replacement: String
    )

    private class Rule(val priority: Int, val regex: Regex)

    private const val SAFE_GLOSSARY_BASE_PRIORITY = 100

    /** 일반 숫자 규칙의 우선순위(항상 마지막 단계 — 용어집·다른 보호보다 뒤). */
    private const val NUMBER_RULE_PRIORITY = 7

    /** 보호 규칙(우선순위 = 목록 순서). */
    private val PROTECT_RULES: List<Rule> = listOf(
        // 1) URL
        Rule(0, Regex("(?i)(?:https?://|www\\.)[A-Za-z0-9\\-._~:/?#\\[\\]@!\\x24&'()*+,;=%]+")),
        // 2) 이메일
        Rule(1, Regex("[A-Za-z0-9._%+\\-]+@[A-Za-z0-9\\-]+(?:\\.[A-Za-z0-9\\-]+)+")),
        // 3) 날짜
        Rule(2, Regex(
            "(?<![A-Za-z0-9])(?:[0-9]{4}[-/.][0-9]{1,2}[-/.][0-9]{1,2}" +
                "|[0-9]{1,2}[-/][0-9]{1,2}[-/][0-9]{4}" +
                "|[0-9]{4}년\\s*[0-9]{1,2}월\\s*[0-9]{1,2}일" +
                "|[0-9]{1,2}월\\s*[0-9]{1,2}일" +
                "|[0-9]{4}年\\s*[0-9]{1,2}月\\s*[0-9]{1,2}日" +
                "|[0-9]{1,2}月\\s*[0-9]{1,2}日)(?![A-Za-z0-9])"
        )),
        // 4) 버전 번호 (1.37.0, v1.37, 2.0.1-beta)
        Rule(3, Regex(
            "(?i)(?:(?<![A-Za-z0-9])v?[0-9]+(?:\\.[0-9]+){2,4}(?:[-+][A-Za-z0-9.]+)?" +
                "|(?<![A-Za-z0-9])v[0-9]+(?:\\.[0-9]+){1,4})(?![A-Za-z0-9])"
        )),
        // 5) 금액 (통화 기호·한국어/일본어/중국어 단위·ISO 코드)
        Rule(4, Regex(
            "(?:(?:₩|\\x24|€|£|¥|￥)\\s?[0-9][0-9,]*(?:\\.[0-9]+)?" +
                "|[0-9][0-9,]*(?:\\.[0-9]+)?\\s?(?:만|억|천|万|億)?\\s?(?:원|달러|엔|엔화|위안|위안화|유로|元|円)" +
                "|[0-9][0-9,]*(?:\\.[0-9]+)?\\s?(?:USD|KRW|JPY|CNY|EUR|RMB))(?![A-Za-z0-9])"
        )),
        // 6) 소수 (자릿수 쉼표 표기 포함: 3.14, 1,234.56)
        Rule(5, Regex("(?<![A-Za-z0-9.])(?:[0-9]{1,3}(?:,[0-9]{3})+|[0-9]+)\\.[0-9]+(?![0-9])")),
        // 7) 시각
        Rule(6, Regex("(?<![0-9])(?:[01]?[0-9]|2[0-3]):[0-5][0-9](?::[0-5][0-9])?(?![0-9])")),
        // 8) 일반 숫자 (5G 같은 영숫자 단어·[[#1]] 자리표시자·[1] 인용 안의 숫자는 제외)
        Rule(NUMBER_RULE_PRIORITY, Regex("(?<![A-Za-z0-9#\\[])(?:[0-9]{1,3}(?:,[0-9]{3})+|[0-9]+)(?![A-Za-z0-9\\]])"))
    )

    /**
     * [text] 를 번역 전처리합니다. [glossary] 가 있으면 해당 용어도 플레이스홀더로 보호합니다.
     * 플레이스홀더가 없으면 [Prepared.masked] == [text] 그대로입니다.
     */
    fun prepare(text: String, glossary: Glossary? = null, protectBareNumbers: Boolean = true): Prepared {
        if (text.isEmpty()) return Prepared(text, emptyList())
        // 원문에 우연히 `[[#1]]` 같은 문자열이 있으면 마커를 늘려 충돌을 피합니다.
        var marker = "#"
        while (text.contains("[[$marker")) marker += "#"

        // 1단계: 강한 보호(URL·이메일·날짜·버전·금액·소수·시각). 일반 숫자는 따로 모읍니다.
        val strongCandidates = ArrayList<MatchCandidate>()
        val numberCandidates = ArrayList<MatchCandidate>()
        for (rule in PROTECT_RULES) {
            for (match in rule.regex.findAll(text)) {
                var value = match.value
                if (rule.priority == 0) value = trimUrlPunctuation(value)
                if (value.isEmpty()) continue
                val start = match.range.first
                val end = start + value.length
                val candidate = MatchCandidate(
                    start, end, rule.priority, value, TokenKind.PROTECTED, value
                )
                if (rule.priority == NUMBER_RULE_PRIORITY) numberCandidates.add(candidate)
                else strongCandidates.add(candidate)
            }
        }
        val strongSelected = selectNonOverlapping(strongCandidates, emptyList())

        // 2단계: 용어집(강한 보호와 겹치지 않는 곳, 긴 용어 우선). 일반 숫자보다 먼저 고릅니다
        //         (예: "제2의나라" 처럼 숫자가 든 고유명사도 온전히 용어집으로 잡히게).
        val chosen = ArrayList<MatchCandidate>(strongSelected)
        if (glossary != null && !glossary.isEmpty) {
            val glossaryCandidates = ArrayList<MatchCandidate>()
            val entries = glossary.entries().sortedByDescending { it.source.length }
            for (entry in entries) {
                val source = entry.source
                if (source.isEmpty()) continue
                var from = 0
                while (from <= text.length - source.length) {
                    val at = text.indexOf(source, from, ignoreCase = true)
                    if (at < 0) break
                    val end = at + source.length
                    if (hasGlossaryBoundary(text, at, end, source)) {
                        val priority = SAFE_GLOSSARY_BASE_PRIORITY -
                            source.length.coerceAtMost(SAFE_GLOSSARY_BASE_PRIORITY - 1)
                        glossaryCandidates.add(
                            MatchCandidate(
                                at, end, priority, text.substring(at, end),
                                TokenKind.GLOSSARY, entry.target
                            )
                        )
                    }
                    from = at + 1
                }
            }
            chosen.addAll(selectNonOverlapping(glossaryCandidates, chosen))
        }

        // 3단계: 남은 일반 숫자(강한 보호·용어집과 겹치지 않는 곳만).
        if (protectBareNumbers) chosen.addAll(selectNonOverlapping(numberCandidates, chosen))
        if (chosen.isEmpty()) return Prepared(text, emptyList(), marker)
        chosen.sortBy { it.start }

        val tokens = ArrayList<Token>(chosen.size)
        val masked = StringBuilder(text.length + chosen.size * 8)
        var last = 0
        chosen.forEachIndexed { index, candidate ->
            masked.append(text, last, candidate.start)
            val placeholder = "[[$marker${index + 1}]]"
            masked.append(placeholder)
            tokens.add(
                Token(
                    placeholder = placeholder,
                    original = text.substring(candidate.start, candidate.end),
                    replacement = candidate.replacement,
                    kind = candidate.kind
                )
            )
            last = candidate.end
        }
        masked.append(text, last, text.length)
        return Prepared(masked.toString(), tokens, marker)
    }

    /**
     * 번역 결과 [translated] 에서 플레이스홀더를 원래 값(보호=원문, 용어집=고정 번역어)으로
     * 되돌립니다. 플레이스홀더가 변형·소실되면 안전한 폴백을 거칩니다.
     */
    fun restore(translated: String, prepared: Prepared): RestoreResult {
        if (prepared.tokens.isEmpty()) return RestoreResult(translated, true, emptyList())
        if (translated.isEmpty()) {
            return RestoreResult(translated, false, prepared.tokens)
        }
        val tokens = prepared.tokens
        val found = BooleanArray(tokens.size)
        val marker = prepared.marker
        val primary = Regex("\\[\\s*\\[\\s*" + Regex.escape(marker) + "\\s*([0-9]+)\\s*\\]\\s*\\]")
        val normalized = normalizeWidth(translated)
        val builder = StringBuilder(translated.length + 16)
        var last = 0
        for (match in primary.findAll(normalized)) {
            builder.append(translated, last, match.range.first)
            val number = match.groupValues[1].toIntOrNull()
            if (number != null && number in 1..tokens.size) {
                builder.append(tokens[number - 1].replacement)
                found[number - 1] = true
            } else {
                builder.append(translated, match.range.first, match.range.last + 1)
            }
            last = match.range.last + 1
        }
        builder.append(translated, last, translated.length)
        var text = builder.toString()

        // 흔한 변형: 괄호 하나([#1]), 마커 빠짐([[1]]), 둘 다 빠짐([1]).
        val escapedMarker = Regex.escape(marker)
        for (index in tokens.indices) {
            if (found[index]) continue
            val number = index + 1
            val variants = listOf(
                Regex("\\[\\s*" + escapedMarker + "\\s*" + number + "\\s*\\]"),
                Regex("\\[\\s*\\[\\s*" + number + "\\s*\\]\\s*\\]")
            )
            for (variant in variants) {
                val match = variant.find(normalizeWidth(text))
                if (match != null) {
                    text = text.substring(0, match.range.first) + tokens[index].replacement +
                        text.substring(match.range.last + 1)
                    found[index] = true
                    break
                }
            }
        }

        val missing = ArrayList<Token>()
        val suffix = ArrayList<String>()
        for (index in tokens.indices) {
            if (found[index]) continue
            val token = tokens[index]
            when (token.kind) {
                TokenKind.PROTECTED -> {
                    if (text.contains(token.replacement)) {
                        found[index] = true
                    } else {
                        missing.add(token)
                        suffix.add(token.replacement)
                    }
                }

                TokenKind.GLOSSARY -> {
                    if (containsIgnoreCase(text, token.replacement)) {
                        found[index] = true
                    } else if (containsIgnoreCase(text, token.original)) {
                        // 번역기가 원문 고유명사를 그대로 남겼으면 고정 번역어로 바꿔 줍니다.
                        text = replaceIgnoreCase(text, token.original, token.replacement)
                        found[index] = true
                    } else {
                        missing.add(token)
                        suffix.add(token.replacement)
                    }
                }
            }
        }
        if (suffix.isNotEmpty()) {
            val base = text.trimEnd()
            text = if (base.isEmpty()) suffix.joinToString(" ")
            else "$base ${suffix.joinToString(" ")}"
        }
        return RestoreResult(text, missing.isEmpty(), missing)
    }

    /** [restore] 후 문자열만 필요할 때. */
    fun restoreText(translated: String, prepared: Prepared): String = restore(translated, prepared).text

    /**
     * 플레이스홀더를 걷어낸 뒤 번역할 글자가 남아 있는지.
     * URL 하나뿐인 블록처럼 전부 보호된 경우엔 번역 요청을 보내지 않고 바로 원복합니다.
     */
    fun hasTranslatableContent(prepared: Prepared): Boolean {
        if (!prepared.hasTokens) return prepared.masked.any { it.isLetter() }
        var stripped = prepared.masked
        for (token in prepared.tokens) stripped = stripped.replace(token.placeholder, " ")
        return stripped.any { it.isLetter() }
    }

    /**
     * [masked] 에서 플레이스홀더를 걷어낸 뒤 번역할 글자가 남아 있는지.
     * [Translator.translateText] 가 조각별로 번역 요청을 보낼지 정할 때 씁니다.
     */
    fun containsTranslatableLetters(masked: String, marker: String = "#"): Boolean {
        val stripped = Regex(
            "\\[\\s*\\[\\s*" + Regex.escape(marker) + "\\s*[0-9]+\\s*\\]\\s*\\]"
        ).replace(masked, " ")
        return stripped.any { it.isLetter() }
    }

    /** [already] 와 겹치지 않는 후보만 시작 위치·우선순위·긴 것 순으로 고릅니다. */
    private fun selectNonOverlapping(
        candidates: List<MatchCandidate>,
        already: List<MatchCandidate>
    ): List<MatchCandidate> {
        val sorted = candidates.sortedWith(
            compareBy<MatchCandidate> { it.start }
                .thenBy { it.priority }
                .thenByDescending { it.end - it.start }
        )
        val out = ArrayList<MatchCandidate>()
        for (candidate in sorted) {
            if (overlapsProtected(already, candidate.start, candidate.end)) continue
            if (overlapsProtected(out, candidate.start, candidate.end)) continue
            out.add(candidate)
        }
        return out
    }

    private fun overlapsProtected(
        protected: List<MatchCandidate>,
        start: Int,
        end: Int
    ): Boolean = protected.any { start < it.end && it.start < end }

    private fun hasGlossaryBoundary(text: String, start: Int, end: Int, source: String): Boolean {
        val first = source.first()
        val lastCh = source.last()
        if (isAsciiWordChar(first) && start > 0 && isAsciiWordChar(text[start - 1])) return false
        if (isAsciiWordChar(lastCh) && end < text.length && isAsciiWordChar(text[end])) return false
        return true
    }

    private fun isAsciiWordChar(ch: Char): Boolean =
        ch.code < 128 && ch.isLetterOrDigit()

    private fun trimUrlPunctuation(value: String): String {
        var end = value.length
        while (end > 0) {
            val ch = value[end - 1]
            if (ch in ".,;:!?") {
                end--
                continue
            }
            if (ch == ')') {
                val head = value.substring(0, end)
                if (head.count { it == '(' } < head.count { it == ')' }) {
                    end--
                    continue
                }
            }
            break
        }
        return value.substring(0, end)
    }

    /** 전각 숫자·괄호를 반각으로 바꿉니다(길이는 그대로라 인덱스가 어긋나지 않습니다). */
    private fun normalizeWidth(text: String): String {
        var changed = false
        val out = StringBuilder(text.length)
        for (ch in text) {
            val mapped = when {
                ch in '０'..'９' -> '0' + (ch - '０')
                ch == '［' -> '['
                ch == '］' -> ']'
                ch == '＃' -> '#'
                ch == '【' -> '['
                ch == '】' -> ']'
                else -> ch
            }
            if (mapped != ch) changed = true
            out.append(mapped)
        }
        return if (changed) out.toString() else text
    }

    private fun containsIgnoreCase(text: String, part: String): Boolean =
        part.isNotEmpty() && text.indexOf(part, ignoreCase = true) >= 0

    private fun replaceIgnoreCase(text: String, old: String, new: String): String {
        if (old.isEmpty()) return text
        val out = StringBuilder(text.length)
        var from = 0
        while (true) {
            val at = text.indexOf(old, from, ignoreCase = true)
            if (at < 0) {
                out.append(text, from, text.length)
                break
            }
            out.append(text, from, at).append(new)
            from = at + old.length
        }
        return out.toString()
    }
}
