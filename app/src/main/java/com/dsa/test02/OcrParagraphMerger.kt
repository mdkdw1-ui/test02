package com.dsa.test02

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * v1.29 → v1.37: ML Kit OCR이 `Line` 단위로 쪼개 돌려준 글자를 문단/문장 단위로 다시 묶습니다.
 *
 * v1.28까지는 줄마다 따로 번역해서, 말풍선 안에서 자연스럽게 이어지는 두 줄이
 * `"배송 문제가 있을"` / `"먼저 라이더에게 연락하실 수"` 처럼 문장이 중간에 끊긴 채
 * 번역되었습니다. 여기서는
 *
 * 1. 같은 `TextBlock` 안의 줄들: 세로 간격이 줄 높이 × [SAME_BLOCK_MAX_GAP_RATIO] 이하이고,
 *    글자 높이 비율이 [MAX_HEIGHT_RATIO] 이하이며, 가로 위치가 정렬되어 있으면 한 문단으로 묶고,
 * 2. 다른 `TextBlock` 으로 잡혔더라도: 바로 위/아래로 붙어 있고(간격 ≤ 줄 높이 ×
 *    [CROSS_BLOCK_MAX_GAP_RATIO]) 글자 크기가 비슷하며, 앞줄이 문장 종결 부호로 끝나지
 *    않았으면(쉼표나 이어지는 어절) 하나의 문단으로 묶습니다.
 *
 * ### v1.37 일본어 후처리 (참고: ciddwd/overlay-translator)
 * - **후리가나(작은 주음) 필터**([filterFurigana]): 전체 본문 줄 높이의 중앙값보다 현저히 작고
 *   ([FURIGANA_MAX_HEIGHT_RATIO]), 가나만으로 이루어졌으며([isKanaOnly]), 인접한 큰 한자 줄의
 *   바로 위/아래(가로쓰기) 또는 오른쪽/왼쪽(세로쓰기)에 붙어 있는 작은 블록은 후리가나로 보고
 *   걸러 번역 중복을 줄입니다. 크기가 본문과 비슷한 가나 문장이나 한국어·영어·중국어 문장은
 *   건드리지 않습니다.
 * - **세로쓰기 문단 병합**([mergeVerticalColumns]): 높이가 너비보다 큰 CJK 세로 열들이
 *   나란히(세로 범위가 겹치고 가로로는 겹치지 않게) 놓여 있으면 **오른쪽→왼쪽** 열 순서,
 *   한 열 안에서는 위→아래 순서로 읽어 하나의 문단으로 병합합니다. 같은 열의 위·아래 조각도
 *   가로로 겹치면 한 열로 묶습니다.
 * 두 동작은 [Options] 로 각각 끌 수 있으며 기본값은 켬입니다(오탐 없이 안전한 경계 조건을
 * 단위 테스트 [V129LogicTest], [V137LogicTest] 로 검증).
 *
 * Android 클래스에 기대지 않는 순수 코틀린이라 JVM 단위 테스트로 검증합니다.
 */
object OcrParagraphMerger {

    /** OCR이 읽은 한 줄(픽셀 좌표). [blockIndex] 는 ML Kit TextBlock 순번입니다. */
    data class Line(
        val text: String,
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int,
        val blockIndex: Int = 0
    ) {
        val width: Int get() = right - left
        val height: Int get() = bottom - top
    }

    /** 줄들을 병합한 문단 하나. 좌표는 포함된 줄들의 합집합(union)입니다. */
    data class Paragraph(
        val text: String,
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int,
        val parts: List<Line>
    ) {
        val width: Int get() = right - left
        val height: Int get() = bottom - top
    }

    /** v1.37: 후처리 동작 선택(기본 모두 켬). */
    data class Options(
        val filterFurigana: Boolean = true,
        val mergeVertical: Boolean = true
    )

    /** 같은 TextBlock 안 줄 간격 상한: 줄 높이 × 1.15. */
    const val SAME_BLOCK_MAX_GAP_RATIO = 1.15f

    /** 다른 TextBlock 사이 줄 간격 상한: 줄 높이 × 0.8. */
    const val CROSS_BLOCK_MAX_GAP_RATIO = 0.8f

    /** 줄 높이(글자 크기) 차이 상한: 큰 쪽 / 작은 쪽 ≤ 1.35. */
    const val MAX_HEIGHT_RATIO = 1.35f

    /** 왼쪽 시작점이 이만큼(줄 높이 배수) 안에서 어긋나면 같은 열로 봅니다. */
    const val MAX_LEFT_SHIFT_RATIO = 1.5f

    /** 가로 범위가 겹치는 비율(좁은 쪽 대비)이 이 이상이면 같은 열/말풍선으로 봅니다. */
    const val MIN_HORIZONTAL_OVERLAP = 0.5f

    /** 문장이 끝났다고 보는 종결 부호. 이 부호로 끝나는 줄 뒤로는 다른 블록을 잇지 않습니다. */
    private const val SENTENCE_ENDINGS = "。．.!?！？…"

    // ---------------------------------------------------------- v1.37 후리가나 필터
    /** 후리가나 후보의 줄 높이 상한: 본문 중앙 높이 × 0.65 미만이면 "현저히 작다". */
    const val FURIGANA_MAX_HEIGHT_RATIO = 0.65f

    /** 후리가나 후보가 붙어 있는 한자 줄 높이의 0.72 이하여야 합니다. */
    const val FURIGANA_HOST_HEIGHT_RATIO = 0.72f

    /** 후리가나·한자 줄이 겹쳐야 하는 최소 비율(후보 너비/높이 대비). */
    const val FURIGANA_MIN_OVERLAP = 0.35f

    /** 가로쓰기 후리가나와 한자 줄 사이 허용 간격(한자 줄 높이 배수). */
    const val FURIGANA_MAX_GAP_RATIO = 0.8f

    /** 세로쓰기 후리가나와 한자 열 사이 허용 가로 간격(열 너비 배수). */
    const val FURIGANA_VERTICAL_MAX_GAP_WIDTHS = 1.5f

    /** 후리가나는 짧습니다. 이보다 긴 가나 줄은 문장으로 보고 거르지 않습니다. */
    const val FURIGANA_MAX_CHARS = 16

    // ---------------------------------------------------------- v1.37 세로쓰기 병합
    /** 세로 열로 볼 최소 세로/가로 비(높이 ≥ 너비 × 1.5). */
    const val VERTICAL_MIN_ASPECT = 1.5f

    /** 나란한 두 열이 같은 세로 문단으로 묶일 최소 세로 겹침 비율. */
    const val VERTICAL_OVERLAP_RATIO = 0.3f

    /** 가로로 이 비율 이상 겹치면 다른 열이 아니라 같은 열의 위·아래 조각으로 봅니다. */
    const val VERTICAL_SAME_COLUMN_OVERLAP = 0.5f

    /** 나란한 열 사이 허용 최대 가로 간격(열 너비 배수). */
    const val VERTICAL_MAX_GAP_WIDTHS = 3.0f

    /** 입력 줄들을 문단으로 병합합니다. 결과는 위→아래, 왼쪽→오른쪽 순으로 정렬합니다. */
    fun merge(lines: List<Line>, options: Options = Options()): List<Paragraph> {
        if (lines.isEmpty()) return emptyList()
        val cleaned = lines.filter { it.text.isNotBlank() && it.width > 0 && it.height > 0 }
        if (cleaned.isEmpty()) return emptyList()

        // 0단계(v1.37): 일본어 후리가나 블록을 걸러 냅니다.
        val afterFurigana = if (options.filterFurigana) filterFurigana(cleaned).kept else cleaned

        // 0.5단계(v1.37): 세로쓰기 열들을 읽는 순서(오른쪽→왼쪽)로 병합합니다.
        val verticalParagraphs: List<Paragraph>
        val horizontalInput: List<Line>
        if (options.mergeVertical) {
            val vertical = mergeVerticalColumns(afterFurigana)
            verticalParagraphs = vertical.first
            horizontalInput = vertical.second
        } else {
            verticalParagraphs = emptyList()
            horizontalInput = afterFurigana
        }

        val horizontal = mergeHorizontal(horizontalInput)
        return (verticalParagraphs + horizontal).sortedWith(compareBy({ it.top }, { it.left }))
    }

    /** 기존(가로쓰기) 문단 병합: 같은 블록 줄 잇기 → 다른 블록 이어 붙이기. */
    private fun mergeHorizontal(cleaned: List<Line>): List<Paragraph> {
        if (cleaned.isEmpty()) return emptyList()
        // 1단계: 같은 TextBlock 안의 줄들을 위→아래 순으로 이어 붙입니다.
        val paragraphs = ArrayList<Paragraph>()
        val byBlock = cleaned.groupBy { it.blockIndex }
            .toSortedMap()
        for (blockLines in byBlock.values) {
            val sorted = blockLines.sortedWith(compareBy({ it.top }, { it.left }))
            var current: Paragraph? = null
            for (line in sorted) {
                val prev = current
                if (prev != null && canMergeSameBlock(prev.parts.last(), line)) {
                    current = append(prev, line)
                } else {
                    prev?.let { paragraphs.add(it) }
                    current = single(line)
                }
            }
            current?.let { paragraphs.add(it) }
        }

        // 2단계: 다른 TextBlock 으로 잡힌 이어지는 줄(앞줄이 종결 부호 없이 끝남)을 잇습니다.
        val ordered = paragraphs.sortedWith(compareBy({ it.top }, { it.left })).toMutableList()
        val merged = ArrayList<Paragraph>()
        for (paragraph in ordered) {
            var targetIndex = -1
            var bestGap = Int.MAX_VALUE
            for (i in merged.indices) {
                val candidate = merged[i]
                val gap = paragraph.top - candidate.bottom
                if (gap > bestGap) continue
                if (canMergeAcrossBlocks(candidate, paragraph)) {
                    targetIndex = i
                    bestGap = gap
                }
            }
            if (targetIndex >= 0) {
                merged[targetIndex] = appendParagraph(merged[targetIndex], paragraph)
            } else {
                merged.add(paragraph)
            }
        }
        return merged.sortedWith(compareBy({ it.top }, { it.left }))
    }

    // ------------------------------------------------------------ v1.37: 후리가나 필터

    data class FuriganaFilterResult(val kept: List<Line>, val filtered: List<Line>)

    /**
     * 일본어 후리가나(작은 주음)로 보이는 가나 전용 블록을 걸러 냅니다.
     * 입력 순서를 유지한 [FuriganaFilterResult.kept] 와 걸러낸 [FuriganaFilterResult.filtered] 를 돌려줍니다.
     */
    fun filterFurigana(lines: List<Line>): FuriganaFilterResult {
        if (lines.size < 2) return FuriganaFilterResult(lines, emptyList())
        val heights = lines
            .filter { line -> line.text.any { it.isLetter() } }
            .map { it.height }
            .sorted()
        if (heights.isEmpty()) return FuriganaFilterResult(lines, emptyList())
        // "전체 본문 블록 중앙 높이" — 줄 높이 중앙값을 기준으로 씁니다.
        val median = heights[heights.size / 2].toFloat()
        val kept = ArrayList<Line>(lines.size)
        val filtered = ArrayList<Line>()
        for (line in lines) {
            if (isFurigana(line, lines, median)) filtered.add(line) else kept.add(line)
        }
        return FuriganaFilterResult(kept, filtered)
    }

    /**
     * [candidate] 가 후리가나로 보이는지 판단합니다.
     *
     * 조건(모두 만족):
     * 1. 가나만으로 이루어진 짧은 글자([isKanaOnly], [FURIGANA_MAX_CHARS] 이하)
     * 2. 본문 줄 높이 중앙값([medianHeight])의 [FURIGANA_MAX_HEIGHT_RATIO] 이하로 현저히 작음
     * 3. 인접한 큰 한자 줄([hasKanji])의 [FURIGANA_HOST_HEIGHT_RATIO] 이하 크기이고
     *    그 줄의 바로 위/아래(가로쓰기) 또는 오른쪽/왼쪽(세로쓰기)에 붙어 있음
     */
    fun isFurigana(candidate: Line, all: List<Line>, medianHeight: Float): Boolean {
        if (!isKanaOnly(candidate.text)) return false
        if (candidate.text.trim().length > FURIGANA_MAX_CHARS) return false
        if (medianHeight <= 0f) return false
        if (candidate.height > medianHeight * FURIGANA_MAX_HEIGHT_RATIO) return false
        return all.any { host ->
            host !== candidate &&
                hasKanji(host.text) &&
                host.height >= candidate.height / FURIGANA_HOST_HEIGHT_RATIO &&
                isAdjacentToKanjiHost(candidate, host)
        }
    }

    private fun isAdjacentToKanjiHost(candidate: Line, host: Line): Boolean {
        val hostIsVertical = isVerticalColumnLine(host)
        // 가로쓰기 루비: 세로 열이 아닌 한자 줄 바로 '위'에 작게 얹히고 가로로 겹칩니다.
        // (아래쪽은 검사하지 않습니다 — 세로쓰기의 위·아래 열 조각이나 작은 안내문을
        //  후리가나로 잘못 거르지 않기 위해서입니다.)
        if (!hostIsVertical) {
            val overlapX = min(candidate.right, host.right) - max(candidate.left, host.left)
            if (overlapX > 0) {
                val ratio = overlapX.toFloat() / candidate.width.coerceAtLeast(1).toFloat()
                if (ratio >= FURIGANA_MIN_OVERLAP && candidate.top < host.top) {
                    val maxGap = host.height * FURIGANA_MAX_GAP_RATIO
                    val aboveGap = host.top - candidate.bottom
                    if (aboveGap >= -host.height * 0.25f && aboveGap <= maxGap) return true
                }
            }
        }
        // 세로쓰기 루비: 한자 열보다 글자 폭(열 너비)이 현저히 좁은 가나 열이
        // 바로 오른쪽/왼쪽에 바싹 붙고 세로로 겹칩니다. 폭이 비슷한 옆 열은 후리가나가
        // 아니라 본문 열(예: 짧은 마지막 열 "です")이므로 거르지 않습니다.
        val candidateIsVertical = isVerticalColumnLine(candidate)
        if (hostIsVertical || candidateIsVertical) {
            val overlapY = min(candidate.bottom, host.bottom) - max(candidate.top, host.top)
            if (overlapY > 0) {
                val ratio = overlapY.toFloat() /
                    min(candidate.height, host.height).coerceAtLeast(1).toFloat()
                if (ratio >= FURIGANA_MIN_OVERLAP &&
                    candidate.width <= host.width * FURIGANA_HOST_HEIGHT_RATIO
                ) {
                    val maxGap = host.width * FURIGANA_VERTICAL_MAX_GAP_WIDTHS
                    val minWidth = min(candidate.width, host.width).coerceAtLeast(1)
                    val gapRight = candidate.left - host.right
                    if (gapRight >= -minWidth * 0.5f && gapRight <= maxGap) return true
                    val gapLeft = host.left - candidate.right
                    if (gapLeft >= -minWidth * 0.5f && gapLeft <= maxGap) return true
                }
            }
        }
        return false
    }

    /** 가나(히라가나·가타카나·반각 가타카나·장음 부호) 문자인지. */
    fun isKanaChar(ch: Char): Boolean {
        val code = ch.code
        return code in 0x3040..0x309F ||     // 히라가나
            code in 0x30A0..0x30FF ||        // 가타카나(ー·・ 포함)
            code in 0x31F0..0x31FF ||        // 가타카나 확장
            code in 0xFF65..0xFF9F           // 반각 가타카나
    }

    /** 한자 문자인지. */
    fun isKanjiChar(ch: Char): Boolean {
        val code = ch.code
        return code in 0x3400..0x4DBF ||     // 한자 확장 A
            code in 0x4E00..0x9FFF ||        // 한자
            code in 0xF900..0xFAFF           // 호환 한자
    }

    /** [text] 가 한자를 하나라도 포함하는지. */
    fun hasKanji(text: String): Boolean = text.any { isKanjiChar(it) }

    /** [text] 가 가나(+CJK 문장부호·공백)만으로 이루어졌고 가나가 하나 이상인지. */
    fun isKanaOnly(text: String): Boolean {
        var kana = 0
        for (ch in text) {
            when {
                isKanaChar(ch) -> kana++
                ch.isWhitespace() -> {}
                isCjkPunctuation(ch) -> {}
                else -> return false
            }
        }
        return kana > 0
    }

    // ------------------------------------------------------------ v1.37: 세로쓰기 병합

    /**
     * 세로쓰기(높이 > 너비) CJK 열들을 오른쪽→왼쪽 읽기 순서로 병합합니다.
     * 반환: (병합한 세로 문단들, 나머지 가로쓰기 줄들).
     */
    fun mergeVerticalColumns(lines: List<Line>): Pair<List<Paragraph>, List<Line>> {
        if (lines.size < 2) return Pair(emptyList(), lines)
        val verticalIndices = lines.indices.filter { isVerticalColumnLine(lines[it]) }
        if (verticalIndices.size < 2) return Pair(emptyList(), lines)

        // 1) 가로로 50% 이상 겹치는 조각(같은 열의 위·아래 조각)을 한 열로 묶습니다.
        val count = verticalIndices.size
        val parent = IntArray(count) { it }
        fun find(x: Int): Int {
            var root = x
            while (parent[root] != root) root = parent[root]
            var cursor = x
            while (parent[cursor] != cursor) {
                val next = parent[cursor]
                parent[cursor] = root
                cursor = next
            }
            return root
        }
        fun union(a: Int, b: Int) {
            val ra = find(a)
            val rb = find(b)
            if (ra != rb) parent[rb] = ra
        }
        for (i in 0 until count) {
            for (j in i + 1 until count) {
                val a = lines[verticalIndices[i]]
                val b = lines[verticalIndices[j]]
                if (horizontalOverlapRatio(a, b) >= VERTICAL_SAME_COLUMN_OVERLAP) union(i, j)
            }
        }
        val columnMap = LinkedHashMap<Int, MutableList<Int>>()
        for (i in 0 until count) {
            columnMap.getOrPut(find(i)) { ArrayList() }.add(verticalIndices[i])
        }
        val columns = columnMap.values.map { indexes ->
            indexes.sortedWith(compareBy({ lines[it].top }, { lines[it].left }))
        }
        if (columns.size < 2) return Pair(emptyList(), lines)

        // 2) 나란히 붙은 열들을 같은 세로 문단 그룹으로 묶습니다.
        val colParent = IntArray(columns.size) { it }
        fun findCol(x: Int): Int {
            var root = x
            while (colParent[root] != root) root = colParent[root]
            var cursor = x
            while (colParent[cursor] != cursor) {
                val next = colParent[cursor]
                colParent[cursor] = root
                cursor = next
            }
            return root
        }
        fun unionCol(a: Int, b: Int) {
            val ra = findCol(a)
            val rb = findCol(b)
            if (ra != rb) colParent[rb] = ra
        }
        for (i in columns.indices) {
            for (j in i + 1 until columns.size) {
                if (sideBySideColumn(columns[i], columns[j], lines)) unionCol(i, j)
            }
        }
        val groupMap = LinkedHashMap<Int, MutableList<Int>>()
        for (i in columns.indices) groupMap.getOrPut(findCol(i)) { ArrayList() }.add(i)

        val paragraphs = ArrayList<Paragraph>()
        val used = HashSet<Int>()
        for (columnIndexes in groupMap.values) {
            if (columnIndexes.size < 2) continue
            // 오른쪽 → 왼쪽 열 순서 (오른쪽 열을 먼저 읽습니다).
            val orderedColumns = columnIndexes.sortedWith(
                compareByDescending<Int> { colRight(columns[it], lines) }
                    .thenByDescending { colLeft(columns[it], lines) }
                    .thenBy { colTop(columns[it], lines) }
            )
            val parts = ArrayList<Line>()
            var text = ""
            for (column in orderedColumns) {
                for (index in columns[column]) {
                    val line = lines[index]
                    text = if (text.isEmpty()) line.text.trim()
                    else joinText(text, line.text)
                    parts.add(line)
                    used.add(index)
                }
            }
            if (parts.isEmpty()) continue
            paragraphs.add(
                Paragraph(
                    text = text,
                    left = parts.minOf { it.left },
                    top = parts.minOf { it.top },
                    right = parts.maxOf { it.right },
                    bottom = parts.maxOf { it.bottom },
                    parts = parts
                )
            )
        }
        if (paragraphs.isEmpty()) return Pair(emptyList(), lines)
        val rest = lines.filterIndexed { index, _ -> index !in used }
        return Pair(paragraphs, rest)
    }

    /** 세로 열 후보인지: 높이 ≥ 너비 × [VERTICAL_MIN_ASPECT] 이고 CJK(가나·한자) 위주. */
    fun isVerticalColumnLine(line: Line): Boolean {
        if (line.height < line.width * VERTICAL_MIN_ASPECT) return false
        var cjk = 0
        var otherLetters = 0
        for (ch in line.text) {
            when {
                isKanaChar(ch) || isKanjiChar(ch) -> cjk++
                ch.isLetter() -> otherLetters++
            }
        }
        return cjk > 0 && cjk >= otherLetters
    }

    private fun horizontalOverlapRatio(a: Line, b: Line): Float {
        val overlap = min(a.right, b.right) - max(a.left, b.left)
        if (overlap <= 0) return 0f
        return overlap.toFloat() / min(a.width, b.width).coerceAtLeast(1).toFloat()
    }

    private fun colLeft(column: List<Int>, lines: List<Line>): Int =
        column.minOf { lines[it].left }

    private fun colRight(column: List<Int>, lines: List<Line>): Int =
        column.maxOf { lines[it].right }

    private fun colTop(column: List<Int>, lines: List<Line>): Int =
        column.minOf { lines[it].top }

    private fun colBottom(column: List<Int>, lines: List<Line>): Int =
        column.maxOf { lines[it].bottom }

    private fun sideBySideColumn(a: List<Int>, b: List<Int>, lines: List<Line>): Boolean {
        val aLeft = colLeft(a, lines)
        val aRight = colRight(a, lines)
        val bLeft = colLeft(b, lines)
        val bRight = colRight(b, lines)
        val aTop = colTop(a, lines)
        val aBottom = colBottom(a, lines)
        val bTop = colTop(b, lines)
        val bBottom = colBottom(b, lines)
        val minWidth = min(aRight - aLeft, bRight - bLeft).coerceAtLeast(1)
        val maxWidth = max(aRight - aLeft, bRight - bLeft)
        // 가로로 거의 겹치면 다른 열이 아니라 같은 열(이미 1단계에서 묶임)입니다.
        val overlapX = min(aRight, bRight) - max(aLeft, bLeft)
        if (overlapX.toFloat() / minWidth.toFloat() >= VERTICAL_SAME_COLUMN_OVERLAP) return false
        // 세로 범위가 충분히 겹쳐야 나란한 열입니다.
        val overlapY = min(aBottom, bBottom) - max(aTop, bTop)
        if (overlapY <= 0) return false
        val minHeight = min(aBottom - aTop, bBottom - bTop).coerceAtLeast(1)
        if (overlapY.toFloat() / minHeight.toFloat() < VERTICAL_OVERLAP_RATIO) return false
        val gap = max(aLeft, bLeft) - min(aRight, bRight)
        return gap <= maxWidth * VERTICAL_MAX_GAP_WIDTHS && gap >= -minWidth * 0.3f
    }

    // ------------------------------------------------------------ 기존 병합 규칙

    /** 같은 TextBlock 안의 바로 윗줄 [a] 와 아랫줄 [b] 를 한 문단으로 붙일지 판단합니다. */
    fun canMergeSameBlock(a: Line, b: Line): Boolean {
        if (b.top < a.top) return false
        val maxHeight = max(a.height, b.height).coerceAtLeast(1)
        val minHeight = min(a.height, b.height).coerceAtLeast(1)
        val gap = b.top - a.bottom
        if (gap > maxHeight * SAME_BLOCK_MAX_GAP_RATIO) return false
        if (gap < -minHeight) return false
        if (maxHeight.toFloat() / minHeight.toFloat() > MAX_HEIGHT_RATIO) return false
        return horizontallyAligned(a, b)
    }

    /** 서로 다른 TextBlock 사이, 바로 위 문단 [upper] 와 아래 문단 [lower] 를 잇는 규칙. */
    fun canMergeAcrossBlocks(upper: Paragraph, lower: Paragraph): Boolean {
        val a = upper.parts.lastOrNull() ?: return false
        val b = lower.parts.firstOrNull() ?: return false
        if (b.top < a.top) return false
        val maxHeight = max(a.height, b.height).coerceAtLeast(1)
        val minHeight = min(a.height, b.height).coerceAtLeast(1)
        val gap = b.top - a.bottom
        if (gap > maxHeight * CROSS_BLOCK_MAX_GAP_RATIO) return false
        if (gap < -minHeight) return false
        if (maxHeight.toFloat() / minHeight.toFloat() > MAX_HEIGHT_RATIO) return false
        if (!horizontallyAligned(a, b)) return false
        // 앞 내용이 문장 종결 부호로 끝났으면 새 문단으로 둡니다(쉼표·이어지는 어절만 잇습니다).
        return !endsWithSentenceEnding(upper.text)
    }

    /** [text] 가 문장 종결 부호(。.!?！？…)로 끝나는지. */
    fun endsWithSentenceEnding(text: String): Boolean {
        val trimmed = text.trimEnd()
        if (trimmed.isEmpty()) return false
        return SENTENCE_ENDINGS.indexOf(trimmed.last()) >= 0
    }

    /**
     * 두 줄을 한 문단으로 이어 붙인 결과 문단을 만듭니다.
     * 텍스트는 [joinText], 좌표는 두 줄(및 [prev] 가 품고 있던 줄들)의 합집합입니다.
     */
    fun append(prev: Paragraph, next: Line): Paragraph = Paragraph(
        text = joinText(prev.text, next.text),
        left = min(prev.left, next.left),
        top = min(prev.top, next.top),
        right = max(prev.right, next.right),
        bottom = max(prev.bottom, next.bottom),
        parts = prev.parts + next
    )

    private fun appendParagraph(upper: Paragraph, lower: Paragraph): Paragraph = Paragraph(
        text = joinText(upper.text, lower.text),
        left = min(upper.left, lower.left),
        top = min(upper.top, lower.top),
        right = max(upper.right, lower.right),
        bottom = max(upper.bottom, lower.bottom),
        parts = upper.parts + lower.parts
    )

    private fun single(line: Line): Paragraph = Paragraph(
        text = line.text.trim(),
        left = line.left,
        top = line.top,
        right = line.right,
        bottom = line.bottom,
        parts = listOf(line)
    )

    /** 같은 열/말풍선 안인지: 가로 범위가 충분히 겹치거나 왼쪽 시작점이 거의 같습니다. */
    fun horizontallyAligned(a: Line, b: Line): Boolean {
        val narrower = min(a.width, b.width).coerceAtLeast(1)
        val overlap = min(a.right, b.right) - max(a.left, b.left)
        if (overlap.toFloat() / narrower.toFloat() >= MIN_HORIZONTAL_OVERLAP) return true
        val maxHeight = max(a.height, b.height).coerceAtLeast(1)
        return abs(a.left - b.left) <= maxHeight * MAX_LEFT_SHIFT_RATIO
    }

    /**
     * 줄 끝과 다음 줄 시작을 잇습니다. 둘 다 CJK(한자·가나·한글) 또는 CJK 문장부호면
     * 공백 없이, 그 밖(라틴/숫자 단어 사이 등)이면 공백 하나를 끼웁니다.
     */
    fun joinText(first: String, second: String): String {
        val left = first.trimEnd()
        val right = second.trimStart()
        if (left.isEmpty()) return right
        if (right.isEmpty()) return left
        val last = left.last()
        val head = right.first()
        return when {
            isCjk(last) && isCjk(head) -> left + right
            isCjkPunctuation(last) || isCjkPunctuation(head) -> left + right
            else -> "$left $right"
        }
    }

    /** 한자·가나·한글(공백 없이 이어 써도 되는 문자)인지. */
    fun isCjk(ch: Char): Boolean {
        val code = ch.code
        return code in 0x3040..0x30FF ||   // 가나
            code in 0x3400..0x4DBF ||      // 한자 확장 A
            code in 0x4E00..0x9FFF ||      // 한자
            code in 0xAC00..0xD7AF ||      // 한글 음절
            code in 0x1100..0x11FF ||      // 한글 자모
            code in 0x3130..0x318F ||      // 한글 호환 자모
            code in 0xF900..0xFAFF         // 호환 한자
    }

    /** CJK 문장부호(、。，！？「」《》… 등). 앞뒤에 공백을 넣지 않습니다. */
    fun isCjkPunctuation(ch: Char): Boolean {
        val code = ch.code
        if (code in 0x3000..0x303F) return true
        if (code in 0xFF00..0xFF65) return true
        return ch == '…' || ch == '—' || ch == '·' || ch == '“' || ch == '”' || ch == '‘' || ch == '’'
    }
}
