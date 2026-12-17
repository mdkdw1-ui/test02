package com.dsa.test02

/**
 * 아주 작은 JSON 파서·직렬화 도우미.
 *
 * 번역 응답(마이크로소프트 Edge `[{"translations":[{"text":"..."}]}]`, OpenAI·Gemini 응답)을
 * `org.json` 없이 읽어야 해서 직접 두었습니다. 안드로이드 클래스에 기대지 않는 순수
 * 코틀린이라 JVM 단위 테스트에서 그대로 검증합니다.
 */
sealed class Json {
    data class Obj(val entries: Map<String, Json>) : Json()
    data class Arr(val items: List<Json>) : Json()
    data class Str(val value: String) : Json()
    data class Num(val value: Double) : Json()
    data class Bool(val value: Boolean) : Json()
    object Null : Json()

    fun child(key: String): Json? = (this as? Obj)?.entries?.get(key)
    fun objectAt(key: String): Obj? = child(key) as? Obj
    fun arrayAt(key: String): Arr? = child(key) as? Arr
    fun stringAt(key: String): String? = (child(key) as? Str)?.value
}

object MiniJson {
    /** 파싱에 실패하면 null. 번역 응답 처리에서는 실패를 정상 흐름으로 씁니다. */
    fun parse(text: String?): Json? {
        val body = text?.trim().orEmpty()
        if (body.isEmpty()) return null
        return runCatching { Parser(body).parseDocument() }.getOrNull()
    }

    /** JSON 문자열 하나를 따옴표까지 붙여 돌려줍니다. */
    fun quote(value: String): String {
        val out = StringBuilder(value.length + 2)
        out.append('"')
        for (ch in value) {
            when (ch) {
                '"' -> out.append("\\\"")
                '\\' -> out.append("\\\\")
                '\n' -> out.append("\\n")
                '\r' -> out.append("\\r")
                '\t' -> out.append("\\t")
                '\b' -> out.append("\\b")
                '\u000C' -> out.append("\\f")
                else -> if (ch.code < 0x20) {
                    out.append("\\u").append(hex4(ch))
                } else {
                    out.append(ch)
                }
            }
        }
        out.append('"')
        return out.toString()
    }

    private fun hex4(ch: Char): String {
        val hex = Integer.toHexString(ch.code)
        return "0".repeat(4 - hex.length) + hex
    }

    private class Parser(private val src: String) {
        private var pos = 0

        fun parseDocument(): Json {
            val value = parseValue()
            skipSpace()
            return value
        }

        private fun parseValue(): Json {
            skipSpace()
            if (pos >= src.length) fail("unexpected end")
            return when (val ch = src[pos]) {
                '{' -> parseObject()
                '[' -> parseArray()
                '"' -> Json.Str(parseString())
                't' -> {
                    expect("true")
                    Json.Bool(true)
                }

                'f' -> {
                    expect("false")
                    Json.Bool(false)
                }

                'n' -> {
                    expect("null")
                    Json.Null
                }

                else -> if (ch == '-' || ch in '0'..'9') parseNumber() else fail("unexpected '$ch'")
            }
        }

        private fun parseObject(): Json {
            pos++ // '{'
            val entries = LinkedHashMap<String, Json>()
            skipSpace()
            if (pos < src.length && src[pos] == '}') {
                pos++
                return Json.Obj(entries)
            }
            while (true) {
                skipSpace()
                val key = parseString()
                skipSpace()
                expect(":")
                entries[key] = parseValue()
                skipSpace()
                if (pos >= src.length) fail("unterminated object")
                when (src[pos]) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        return Json.Obj(entries)
                    }

                    else -> fail("unexpected '${src[pos]}'")
                }
            }
        }

        private fun parseArray(): Json {
            pos++ // '['
            val items = ArrayList<Json>()
            skipSpace()
            if (pos < src.length && src[pos] == ']') {
                pos++
                return Json.Arr(items)
            }
            while (true) {
                items.add(parseValue())
                skipSpace()
                if (pos >= src.length) fail("unterminated array")
                when (src[pos]) {
                    ',' -> pos++
                    ']' -> {
                        pos++
                        return Json.Arr(items)
                    }

                    else -> fail("unexpected '${src[pos]}'")
                }
            }
        }

        private fun parseNumber(): Json {
            val start = pos
            if (pos < src.length && src[pos] == '-') pos++
            while (pos < src.length && (src[pos].isDigit() || src[pos] == '.' ||
                    src[pos] == 'e' || src[pos] == 'E' || src[pos] == '+' || src[pos] == '-')
            ) {
                pos++
            }
            val raw = src.substring(start, pos)
            val value = raw.toDoubleOrNull() ?: fail("bad number '$raw'")
            return Json.Num(value)
        }

        private fun parseString(): String {
            if (pos >= src.length || src[pos] != '"') fail("expected string")
            pos++
            val out = StringBuilder()
            while (pos < src.length) {
                val ch = src[pos++]
                when {
                    ch == '"' -> return out.toString()
                    ch == '\\' -> {
                        if (pos >= src.length) fail("bad escape")
                        when (val esc = src[pos++]) {
                            '"' -> out.append('"')
                            '\\' -> out.append('\\')
                            '/' -> out.append('/')
                            'b' -> out.append('\b')
                            'f' -> out.append('\u000C')
                            'n' -> out.append('\n')
                            'r' -> out.append('\r')
                            't' -> out.append('\t')
                            'u' -> {
                                if (pos + 4 > src.length) fail("bad unicode escape")
                                val hex = src.substring(pos, pos + 4)
                                pos += 4
                                val code = hex.toIntOrNull(16) ?: fail("bad unicode escape")
                                out.append(code.toChar())
                            }

                            else -> fail("bad escape '$esc'")
                        }
                    }

                    else -> out.append(ch)
                }
            }
            fail("unterminated string")
        }

        private fun expect(literal: String) {
            if (!src.startsWith(literal, pos)) fail("expected '$literal'")
            pos += literal.length
        }

        private fun skipSpace() {
            while (pos < src.length && src[pos].isWhitespace()) pos++
        }

        private fun fail(message: String): Nothing =
            throw IllegalArgumentException("MiniJson: $message at $pos")
    }
}
