package com.styx.app.core

/**
 * Minimal JSON writer/parser. Avoids org.json so config generation and
 * persistence are unit-testable on a plain JVM.
 */
sealed interface JVal
data class JObj(val map: LinkedHashMap<String, JVal> = linkedMapOf()) : JVal {
    operator fun set(k: String, v: JVal) { map[k] = v }
    operator fun get(k: String): JVal? = map[k]
    fun str(k: String, def: String = ""): String = (map[k] as? JStr)?.v ?: def
    fun num(k: String, def: Long = 0): Long = (map[k] as? JNum)?.v?.toLong() ?: def
    fun bool(k: String, def: Boolean = false): Boolean = (map[k] as? JBool)?.v ?: def
    fun obj(k: String): JObj? = map[k] as? JObj
    fun arr(k: String): List<JVal> = (map[k] as? JArr)?.items ?: emptyList()
}
data class JArr(val items: MutableList<JVal> = mutableListOf()) : JVal {
    fun add(v: JVal) { items.add(v) }
}
data class JStr(val v: String) : JVal
data class JNum(val v: Double) : JVal
data class JBool(val v: Boolean) : JVal
object JNull : JVal

fun jobj(vararg pairs: Pair<String, Any?>): JObj {
    val o = JObj()
    for ((k, v) in pairs) o[k] = jval(v)
    return o
}

fun jarr(vararg items: Any?): JArr {
    val a = JArr()
    for (i in items) a.add(jval(i))
    return a
}

fun jval(v: Any?): JVal = when (v) {
    null -> JNull
    is JVal -> v
    is String -> JStr(v)
    is Boolean -> JBool(v)
    is Int -> JNum(v.toDouble())
    is Long -> JNum(v.toDouble())
    is Double -> JNum(v)
    is List<*> -> JArr(v.map { jval(it) }.toMutableList())
    is Map<*, *> -> JObj(LinkedHashMap(v.entries.associate { it.key.toString() to jval(it.value) }))
    else -> JStr(v.toString())
}

fun JVal.render(indent: Int = -1): String {
    val sb = StringBuilder()
    writeTo(sb, indent, 0)
    return sb.toString()
}

private fun JVal.writeTo(sb: StringBuilder, indent: Int, depth: Int) {
    fun nl(d: Int) {
        if (indent >= 0) {
            sb.append('\n')
            repeat(d * indent) { sb.append(' ') }
        }
    }
    when (this) {
        is JNull -> sb.append("null")
        is JBool -> sb.append(v)
        is JNum -> sb.append(if (v == v.toLong().toDouble() && v.isFinite()) v.toLong().toString() else v.toString())
        is JStr -> sb.append('"').append(escapeJson(v)).append('"')
        is JArr -> {
            if (items.isEmpty()) { sb.append("[]"); return }
            sb.append('[')
            items.forEachIndexed { i, item ->
                if (i > 0) sb.append(',')
                nl(depth + 1)
                item.writeTo(sb, indent, depth + 1)
            }
            nl(depth)
            sb.append(']')
        }
        is JObj -> {
            if (map.isEmpty()) { sb.append("{}"); return }
            sb.append('{')
            var i = 0
            for ((k, v) in map) {
                if (i++ > 0) sb.append(',')
                nl(depth + 1)
                sb.append('"').append(escapeJson(k)).append("\":")
                if (indent >= 0) sb.append(' ')
                v.writeTo(sb, indent, depth + 1)
            }
            nl(depth)
            sb.append('}')
        }
    }
}

fun escapeJson(s: String): String {
    val sb = StringBuilder(s.length + 8)
    for (c in s) {
        when (c) {
            '"' -> sb.append("\\\"")
            '\\' -> sb.append("\\\\")
            '\n' -> sb.append("\\n")
            '\r' -> sb.append("\\r")
            '\t' -> sb.append("\\t")
            '\b' -> sb.append("\\b")
            '' -> sb.append("\\f")
            else -> if (c < ' ') sb.append("\\u%04x".format(c.code)) else sb.append(c)
        }
    }
    return sb.toString()
}

class JsonParseException(msg: String) : Exception(msg)

fun parseJson(text: String): JVal {
    val p = Parser(text)
    p.ws()
    val v = p.value()
    p.ws()
    if (!p.end()) throw JsonParseException("trailing data at ${p.pos}")
    return v
}

fun parseJsonObj(text: String): JObj =
    parseJson(text) as? JObj ?: throw JsonParseException("not an object")

private class Parser(val s: String) {
    var pos = 0
    fun end() = pos >= s.length
    fun ws() { while (pos < s.length && s[pos] in " \t\n\r") pos++ }
    private fun peek(): Char = if (pos < s.length) s[pos] else throw JsonParseException("unexpected end")
    private fun expect(c: Char) {
        if (peek() != c) throw JsonParseException("expected $c at $pos")
        pos++
    }
    fun value(): JVal = when (peek()) {
        '{' -> obj()
        '[' -> arr()
        '"' -> JStr(str())
        't' -> { lit("true"); JBool(true) }
        'f' -> { lit("false"); JBool(false) }
        'n' -> { lit("null"); JNull }
        else -> num()
    }
    private fun lit(word: String) {
        if (!s.startsWith(word, pos)) throw JsonParseException("bad literal at $pos")
        pos += word.length
    }
    private fun obj(): JObj {
        expect('{'); ws()
        val o = JObj()
        if (peek() == '}') { pos++; return o }
        while (true) {
            ws()
            val k = str()
            ws(); expect(':'); ws()
            o[k] = value()
            ws()
            when (peek()) {
                ',' -> pos++
                '}' -> { pos++; return o }
                else -> throw JsonParseException("expected , or } at $pos")
            }
        }
    }
    private fun arr(): JArr {
        expect('['); ws()
        val a = JArr()
        if (peek() == ']') { pos++; return a }
        while (true) {
            ws()
            a.add(value())
            ws()
            when (peek()) {
                ',' -> pos++
                ']' -> { pos++; return a }
                else -> throw JsonParseException("expected , or ] at $pos")
            }
        }
    }
    private fun str(): String {
        expect('"')
        val sb = StringBuilder()
        while (true) {
            if (pos >= s.length) throw JsonParseException("unterminated string")
            val c = s[pos++]
            when (c) {
                '"' -> return sb.toString()
                '\\' -> {
                    if (pos >= s.length) throw JsonParseException("bad escape")
                    when (val e = s[pos++]) {
                        '"' -> sb.append('"')
                        '\\' -> sb.append('\\')
                        '/' -> sb.append('/')
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'b' -> sb.append('\b')
                        'f' -> sb.append('')
                        'u' -> {
                            if (pos + 4 > s.length) throw JsonParseException("bad \\u")
                            sb.append(s.substring(pos, pos + 4).toInt(16).toChar())
                            pos += 4
                        }
                        else -> throw JsonParseException("bad escape \\$e")
                    }
                }
                else -> sb.append(c)
            }
        }
    }
    private fun num(): JNum {
        val start = pos
        if (pos < s.length && s[pos] == '-') pos++
        while (pos < s.length && s[pos] in "0123456789.eE+-") pos++
        if (start == pos) throw JsonParseException("bad value at $pos")
        return JNum(s.substring(start, pos).toDoubleOrNull()
            ?: throw JsonParseException("bad number at $start"))
    }
}
