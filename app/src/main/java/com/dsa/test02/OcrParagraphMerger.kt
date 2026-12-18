package com.dsa.test02

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * v1.29: ML Kit OCR이 `Line` 단위로 쪼개 돌려준 글자를 문단/문장 단위로 다시 묶습니다.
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
 * 이어 붙이는 규칙([joinText]): 앞줄 끝과 뒷줄 시작이 모두 CJK(중국어·일본어·한국어) 또는
 * CJK 문장부호면 공백 없이 바로 잇고, 라틴/숫자/영문 단어 사이면 공백(` `) 하나를 끼웁니다.
 * (제목 `"温馨提示"` 와 본문 `"您已成功下单..."` 은 간격·크기 조건에서 갈라져 따로 남습니다.)
 *
 * Android 클래스에 기대지 않는 순수 코틀린이라 JVM 단위 테스트([V129LogicTest])로 검증합니다.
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

    /** 입력 줄들을 문단으로 병합합니다. 결과는 위→아래, 왼쪽→오른쪽 순으로 정렬합니다. */
    fun merge(lines: List<Line>): List<Paragraph> {
        if (lines.isEmpty()) return emptyList()
        val cleaned = lines.filter { it.text.isNotBlank() && it.width > 0 && it.height > 0 }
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
