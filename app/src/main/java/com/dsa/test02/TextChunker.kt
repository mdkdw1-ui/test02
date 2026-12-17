package com.dsa.test02

/**
 * 번역 요청 한 번에 담을 수 있는 길이로 글을 나눕니다.
 *
 * MyMemory 무료 API는 q 하나가 500바이트를 넘으면 잘라 버립니다. 예전 코드는
 * `source.take(450)`으로 뒤쪽 문장을 그냥 버려서, 긴 화면은 뒷부분이 번역되지
 * 않았습니다. 여기서는 문장부호·줄바꿈 뒤에서 최대 [MAX_CHARS]씩 나누고,
 * 나눈 조각을 다시 이어 붙이면 원문이 그대로 복원되게 합니다.
 *
 * 순수 코틀린이라 JVM 단위 테스트로 검증합니다.
 */
object TextChunker {
    const val MAX_CHARS = 450

    fun chunk(text: String, maxChars: Int = MAX_CHARS): List<String> {
        require(maxChars >= 1) { "maxChars must be positive" }
        if (text.isEmpty()) return emptyList()
        if (text.length <= maxChars) return listOf(text)

        val out = ArrayList<String>()
        var cursor = 0
        while (cursor < text.length) {
            val limit = minOf(cursor + maxChars, text.length)
            var cut = limit
            if (limit < text.length) {
                var probe = limit
                while (probe > cursor + 1 && !isBreak(text[probe - 1])) probe--
                if (probe > cursor + 1) cut = probe
            }
            out.add(text.substring(cursor, cut))
            cursor = cut
        }
        return out
    }

    private fun isBreak(c: Char): Boolean = when (c) {
        '。', '，', '！', '？', '；', '：', '\n',
        '.', ',', '!', '?', ';', ':', ' ', '\t' -> true
        else -> false
    }
}
