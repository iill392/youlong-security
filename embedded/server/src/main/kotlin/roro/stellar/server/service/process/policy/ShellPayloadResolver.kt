package roro.stellar.server.service.process.policy

/**
 * 不执行 shell 的静态载荷还原（2026-12-02）。
 *
 * 只支持完全由字面量构成的 printf/echo 生产者。变量、命令替换、进程替换、
 * 输入重定向以及任意其它命令产生的数据一律视为动态内容，绝不执行后再分析。
 */
object ShellPayloadResolver {

    data class Result(
        val original: String,
        val resolvedText: String,
        val dynamic: Boolean,
        val reason: String = ""
    )

    private val shellPipeline = Regex(
        """(?is)(?:^|[;|&]\s*)(?:sh\s+-[a-z]*c\s+)?([^|]+?)\|\s*((?:/system/bin/|/bin/)?(?:sh|bash|ash|dash|mksh))\b"""
    )
    private val assignment = Regex("^([A-Za-z_][A-Za-z0-9_]*)=(.*)$", RegexOption.DOT_MATCHES_ALL)

    fun resolve(command: String): Result {
        val text = command ?: ""
        val matches = shellPipeline.findAll(text).toList()
        if (matches.isEmpty()) return Result(text, text, false)
        val out = StringBuilder()
        var last = 0
        var dynamic = false
        var reason = ""
        for (m in matches) {
            out.append(text, last, m.range.first)
            val producer = m.groupValues[1].trim()
            val decoded = decodeProducer(producer)
            if (decoded == null) {
                dynamic = true
                reason = "shell 管道载荷无法静态还原：$producer"
                out.append(producer)
            } else {
                out.append(decoded)
            }
            last = m.range.last + 1
        }
        out.append(text.substring(last.coerceAtMost(text.length)))
        return Result(text, out.toString(), dynamic, reason)
    }

    /** 仅接受 printf 格式串/参数或 echo 的纯字面量；不支持变量展开和命令替换。 */
    private fun decodeProducer(producer: String): String? {
        if (producer.contains('$') || producer.contains('`')) return null
        val vars = HashMap<String, String>()
        var rest = producer.trim()
        // 支持 A='x'; printf '%b' "$A" 这类纯赋值前缀。
        while (true) {
            val semi = topLevelSemicolon(rest) ?: break
            val head = rest.substring(0, semi).trim()
            val a = assignment.matchEntire(head) ?: break
            val value = unquote(a.groupValues[2]) ?: return null
            vars[a.groupValues[1]] = value
            rest = rest.substring(semi + 1).trim()
        }
        val tokens = tokenize(rest) ?: return null
        if (tokens.isEmpty()) return null
        val cmd = tokens[0]
        return when {
            cmd == "printf" -> decodePrintf(tokens.drop(1), vars)
            cmd == "echo" -> decodeEcho(tokens.drop(1), vars)
            else -> null
        }
    }

    private fun decodePrintf(args: List<String>, vars: Map<String, String>): String? {
        if (args.isEmpty()) return null
        val format = expandLiteral(args[0], vars) ?: return null
        val values = args.drop(1).map { expandLiteral(it, vars) ?: return null }
        val out = StringBuilder()
        var ai = 0
        var i = 0
        while (i < format.length) {
            val c = format[i]
            if (c != '%') { out.append(c); i++; continue }
            if (++i >= format.length) return null
            if (format[i] == '%') { out.append('%'); i++; continue }
            val start = i
            while (i < format.length && "\\-+ #0'.123456789".contains(format[i])) i++
            if (i >= format.length) return null
            val conversion = format[i++]
            if (conversion !in "bsc") return null
            val value = values.getOrNull(ai++) ?: ""
            if (conversion == 'b') {
                val decoded = decodeEscapes(value, true) ?: return null
                out.append(decoded)
            } else {
                out.append(value)
            }
            // 宽度/精度仅影响显示，不改变被 shell 执行的命令语义。
            if (start == i) return null
        }
        return out.toString()
    }

    private fun decodeEcho(args: List<String>, vars: Map<String, String>): String? {
        var escapes = false
        var idx = 0
        if (args.firstOrNull() == "-n") { idx++; }
        if (args.getOrNull(idx) == "-e") { escapes = true; idx++; }
        val parts = args.drop(idx).map { expandLiteral(it, vars) ?: return null }
        val s = parts.joinToString(" ")
        return if (escapes) decodeEscapes(s, true) else s + "\n"
    }

    private fun expandLiteral(s: String, vars: Map<String, String>): String? {
        val u = unquote(s) ?: return null
        val v = vars[u]
        return v ?: u.removePrefix("$")
    }

    private fun decodeEscapes(s: String, octal: Boolean): String? {
        val out = StringBuilder()
        var i = 0
        while (i < s.length) {
            if (s[i] != '\\') { out.append(s[i++]); continue }
            if (++i >= s.length) return null
            when (val c = s[i++]) {
                'n' -> out.append('\n')
                'r' -> out.append('\r')
                't' -> out.append('\t')
                'b' -> out.append('\b')
                'f' -> out.append('\u000c')
                'v' -> out.append('\u000b')
                '\\' -> out.append('\\')
                '\'' -> out.append('\'')
                '"' -> out.append('"')
                'x' -> {
                    val hex = s.substring(i, (i + 2).coerceAtMost(s.length))
                    if (hex.length != 2 || !hex.all { it.digitToIntOrNull(16) != null }) return null
                    out.append(hex.toInt(16).toChar()); i += 2
                }
                in '0'..'7' -> {
                    if (!octal) { out.append('\\').append(c); continue }
                    var oct = c.toString()
                    while (oct.length < 3 && i < s.length && s[i] in '0'..'7') oct += s[i++]
                    out.append(oct.toInt(8).toChar())
                }
                else -> { out.append('\\').append(c) }
            }
        }
        return out.toString()
    }

    private fun unquote(s: String): String? {
        val t = s.trim()
        if (t.length < 2) return t
        return when {
            t.startsWith("'") && t.endsWith("'") && !t.substring(1, t.length - 1).contains("'") ->
                t.substring(1, t.length - 1)
            t.startsWith("\"") && t.endsWith("\"") && !t.substring(1, t.length - 1).contains('"') ->
                t.substring(1, t.length - 1)
            t.startsWith("$'") && t.endsWith("'") -> decodeEscapes(t.substring(2, t.length - 1), true)
            else -> t
        }
    }

    private fun topLevelSemicolon(s: String): Int? {
        var quote = ' '
        var escape = false
        for (i in s.indices) {
            val c = s[i]
            if (escape) { escape = false; continue }
            if (c == '\\' && quote != '\'') { escape = true; continue }
            if (quote != ' ') { if (c == quote) quote = ' '; continue }
            if (c == '\'' || c == '"') { quote = c; continue }
            if (c == ';') return i
        }
        return null
    }

    private fun tokenize(s: String): List<String>? {
        val out = ArrayList<String>()
        val cur = StringBuilder()
        var quote = ' '
        var escape = false
        var started = false
        for (c in s) {
            if (escape) { cur.append(c); escape = false; started = true; continue }
            if (c == '\\' && quote != '\'') { escape = true; started = true; continue }
            if (quote != ' ') { if (c == quote) quote = ' '; else cur.append(c); started = true; continue }
            if (c == '\'' || c == '"') { quote = c; started = true; continue }
            if (c.isWhitespace()) { if (started) { out.add(cur.toString()); cur.setLength(0); started = false }; continue }
            cur.append(c); started = true
        }
        if (quote != ' ' || escape) return null
        if (started) out.add(cur.toString())
        return out
    }
}
