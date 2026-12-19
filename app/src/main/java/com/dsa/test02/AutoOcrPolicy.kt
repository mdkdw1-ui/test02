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
 * Android 클래스에 기대지 않는 순수 코틀린이라 JVM 단위 테스트([V134LogicTest])로 검증합니다.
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

    /** 번역할 가치가 있는 글자인지: 글자가 2개 이상이고 기호가 글자보다 많지 않아야 합니다. */
    fun isMeaningful(text: String): Boolean {
        val c = count(text)
        if (c.letters < MIN_LETTERS) return false
        if (c.symbols > c.letters) return false
        return true
    }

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
        val scored = ArrayList<Pair<Candidate, Double>>()
        for (c in candidates) {
            if (c.width <= 0 || c.height <= 0) continue
            if (!isMeaningful(c.text)) continue
            val s = score(c.text, c.kind)
            if (s <= 0.0) continue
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
