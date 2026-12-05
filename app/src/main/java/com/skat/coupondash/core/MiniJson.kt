package com.skat.coupondash.core

/**
 * Minimal, dependency-free JSON reader.
 *
 * The core layer must run on a plain JVM (unit tests, no android.jar), so
 * `org.json` is deliberately not used here. Only the subset needed by strategy
 * files is supported: object / array / string / number / bool / null.
 */
sealed class Json {
    data class Obj(val fields: Map<String, Json>) : Json()
    data class Arr(val items: List<Json>) : Json()
    data class Str(val value: String) : Json()
    data class Num(val value: Double) : Json()
    data class Bool(val value: Boolean) : Json()
    data object Null : Json()

    fun field(key: String): Json? = (this as? Obj)?.fields?.get(key)

    fun str(key: String): String? = (field(key) as? Str)?.value
    fun bool(key: String): Boolean? = (field(key) as? Bool)?.value
    fun num(key: String): Double? = (field(key) as? Num)?.value
    fun int(key: String): Int? = num(key)?.let { if (it % 1.0 == 0.0) it.toInt() else null }
    fun long(key: String): Long? = num(key)?.let { if (it % 1.0 == 0.0) it.toLong() else null }
    fun obj(key: String): Json? = field(key)?.takeIf { it is Obj }
    fun arr(key: String): List<Json> = (field(key) as? Arr)?.items ?: emptyList()
    fun strList(key: String): List<String> = arr(key).mapNotNull { (it as? Str)?.value }
}

class JsonParseException(message: String, val position: Int) : Exception("$message (at $position)")

object MiniJson {
    fun parse(text: String): Json {
        val p = Parser(text)
        val value = p.value()
        p.skipWs()
        if (!p.eof()) throw JsonParseException("trailing content", p.pos)
        return value
    }

    private class Parser(val s: String) {
        var pos = 0

        fun eof() = pos >= s.length

        fun skipWs() {
            while (!eof() && s[pos].isWhitespace()) pos++
        }

        fun value(): Json {
            skipWs()
            if (eof()) throw JsonParseException("unexpected end of input", pos)
            return when (val c = s[pos]) {
                '{' -> obj()
                '[' -> arr()
                '"' -> Json.Str(string())
                't' -> literal("true", Json.Bool(true))
                'f' -> literal("false", Json.Bool(false))
                'n' -> literal("null", Json.Null)
                else -> if (c == '-' || c.isDigit()) number() else {
                    throw JsonParseException("unexpected character '$c'", pos)
                }
            }
        }

        fun obj(): Json {
            expect('{')
            val fields = LinkedHashMap<String, Json>()
            skipWs()
            if (peek() == '}') { pos++; return Json.Obj(fields) }
            while (true) {
                skipWs()
                val key = string()
                skipWs()
                expect(':')
                fields[key] = value()
                skipWs()
                when (peek()) {
                    ',' -> { pos++ }
                    '}' -> { pos++; return Json.Obj(fields) }
                    else -> throw JsonParseException("expected ',' or '}'", pos)
                }
            }
        }

        fun arr(): Json {
            expect('[')
            val items = ArrayList<Json>()
            skipWs()
            if (peek() == ']') { pos++; return Json.Arr(items) }
            while (true) {
                items.add(value())
                skipWs()
                when (peek()) {
                    ',' -> { pos++ }
                    ']' -> { pos++; return Json.Arr(items) }
                    else -> throw JsonParseException("expected ',' or ']'", pos)
                }
            }
        }

        fun string(): String {
            expect('"')
            val sb = StringBuilder()
            while (true) {
                if (eof()) throw JsonParseException("unterminated string", pos)
                val c = s[pos++]
                when {
                    c == '"' -> return sb.toString()
                    c == '\\' -> {
                        if (eof()) throw JsonParseException("unterminated escape", pos)
                        when (val e = s[pos++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 > s.length) throw JsonParseException("bad \\u escape", pos)
                                val hex = s.substring(pos, pos + 4)
                                val code = hex.toIntOrNull(16)
                                    ?: throw JsonParseException("bad \\u escape '$hex'", pos)
                                sb.append(code.toChar())
                                pos += 4
                            }
                            else -> throw JsonParseException("bad escape '\\$e'", pos)
                        }
                    }
                    c < ' ' -> throw JsonParseException("control character in string", pos - 1)
                    else -> sb.append(c)
                }
            }
        }

        fun number(): Json {
            val start = pos
            if (!eof() && s[pos] == '-') pos++
            while (!eof() && s[pos].isDigit()) pos++
            if (!eof() && s[pos] == '.') {
                pos++
                while (!eof() && s[pos].isDigit()) pos++
            }
            if (!eof() && (s[pos] == 'e' || s[pos] == 'E')) {
                pos++
                if (!eof() && (s[pos] == '+' || s[pos] == '-')) pos++
                while (!eof() && s[pos].isDigit()) pos++
            }
            val raw = s.substring(start, pos)
            val d = raw.toDoubleOrNull() ?: throw JsonParseException("bad number '$raw'", start)
            return Json.Num(d)
        }

        fun literal(word: String, value: Json): Json {
            if (pos + word.length > s.length || s.substring(pos, pos + word.length) != word) {
                throw JsonParseException("expected '$word'", pos)
            }
            pos += word.length
            return value
        }

        fun expect(c: Char) {
            if (eof() || s[pos] != c) throw JsonParseException("expected '$c'", pos)
            pos++
        }

        fun peek(): Char {
            if (eof()) throw JsonParseException("unexpected end of input", pos)
            return s[pos]
        }
    }
}
