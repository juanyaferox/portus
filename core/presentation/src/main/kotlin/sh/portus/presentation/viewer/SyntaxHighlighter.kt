package sh.portus.presentation.viewer

/** Language families understood by the lightweight highlighter (mirrors the domain classification). */
enum class SyntaxLanguage {
    PLAIN,
    SHELL,
    YAML,
    JSON,
    INI,
    XML,
    C_LIKE,
    RUST,
    PYTHON,
    SQL,
    MARKDOWN,
    DOCKERFILE,
    NGINX,
    LOG,
}

enum class TokenKind {
    COMMENT,
    STRING,
    NUMBER,
    KEY,
    KEYWORD,
    LITERAL,
    VARIABLE,
    SECTION,
    TIMESTAMP,
    LOG_ERROR,
    LOG_WARN,
    LOG_INFO,
    LOG_DEBUG,
}

/** Half-open character span `[start, end)` of one line. */
data class TokenSpan(val start: Int, val end: Int, val kind: TokenKind)

/**
 * Single-line, allocation-light highlighter for configs, scripts, code and logs.
 * Deliberately simple (no multi-line state): it only has to make a server file easier to scan
 * on a phone, and it must stay fast on 20k-line logs. Pure Kotlin, so it is unit-tested headless.
 */
object SyntaxHighlighter {

    private val literals = setOf("true", "false", "null", "none", "nil", "yes", "no", "on", "off", "undefined")

    private val cLikeKeywords = setOf(
        "fun", "val", "var", "class", "object", "interface", "enum", "data", "sealed", "when", "if", "else",
        "for", "while", "do", "return", "import", "package", "private", "public", "protected", "internal",
        "override", "suspend", "const", "let", "function", "async", "await", "new", "this", "static", "void",
        "int", "long", "float", "double", "boolean", "char", "struct", "typedef", "include", "define", "fn",
        "pub", "impl", "use", "mod", "match", "func", "go", "defer", "type", "switch", "case", "break",
        "continue", "try", "catch", "finally", "throw", "throws", "extends", "implements", "export", "from",
        "default", "resource", "variable", "provider", "module", "output", "locals", "data",
    )

    private val keywords: Map<SyntaxLanguage, Set<String>> = mapOf(
        SyntaxLanguage.SHELL to setOf(
            "if", "then", "else", "elif", "fi", "for", "while", "until", "do", "done", "case", "esac", "in",
            "function", "return", "export", "local", "readonly", "source", "set", "unset", "exit", "shift", "trap",
        ),
        SyntaxLanguage.C_LIKE to cLikeKeywords,
        SyntaxLanguage.RUST to cLikeKeywords,
        SyntaxLanguage.PYTHON to setOf(
            "def", "class", "import", "from", "as", "return", "if", "elif", "else", "for", "while", "try", "except",
            "finally", "with", "lambda", "yield", "pass", "break", "continue", "raise", "in", "is", "not", "and",
            "or", "async", "await", "global", "nonlocal", "self", "end", "do", "then", "require", "module",
        ),
        SyntaxLanguage.SQL to setOf(
            "select", "from", "where", "insert", "into", "values", "update", "set", "delete", "create", "table",
            "drop", "alter", "index", "join", "left", "right", "inner", "outer", "on", "group", "by", "order",
            "limit", "and", "or", "not", "as", "primary", "key", "foreign", "references", "default", "grant",
        ),
        SyntaxLanguage.DOCKERFILE to setOf(
            "FROM", "RUN", "CMD", "LABEL", "EXPOSE", "ENV", "ADD", "COPY", "ENTRYPOINT", "VOLUME", "USER",
            "WORKDIR", "ARG", "ONBUILD", "STOPSIGNAL", "HEALTHCHECK", "SHELL", "AS",
        ),
    )

    private val isoTimestamp = Regex("""^\[?\d{4}-\d{2}-\d{2}[T ]\d{2}:\d{2}:\d{2}(?:[.,]\d+)?(?:Z|[+-]\d{2}:?\d{2})?\]?""")
    private val syslogTimestamp = Regex("""^[A-Z][a-z]{2} {1,2}\d{1,2} \d{2}:\d{2}:\d{2}""")
    private val logLevel = Regex("""\b(EMERG|ALERT|CRIT(?:ICAL)?|FATAL|PANIC|ERROR|ERR|SEVERE|WARN(?:ING)?|NOTICE|INFO|DEBUG|TRACE|VERBOSE)\b""", RegexOption.IGNORE_CASE)
    private val yamlKey = Regex("""^(\s*(?:-\s+)?)([^\s#:"'][^:#]*?|"[^"]*"|'[^']*')(\s*):(?=\s|$)""")
    private val iniSection = Regex("""^\s*\[[^\]]+\]\s*$""")
    private val iniKey = Regex("""^(\s*(?:export\s+)?)([A-Za-z0-9_.\-]+(?:\s+[A-Za-z0-9_.\-]+)*)(\s*)[=:]""")
    private val jsonKey = Regex(""""(?:[^"\\]|\\.)*"(?=\s*:)""")
    private val nginxDirective = Regex("""^\s*([a-z_][a-z0-9_]*)""")
    // Android compiles regexes with ICU, which (unlike the desktop JVM) rejects unescaped literal
    // braces: every `{` / `}` that is not a quantifier must be escaped, also inside character classes.
    private val shellVariable = Regex("""\$(?:\{[^\}]*\}|[A-Za-z_][A-Za-z0-9_]*|[0-9#?@*$!\-])""")
    private val markdownHeading = Regex("""^\s{0,3}#{1,6}\s.*$""")
    private val markdownCode = Regex("""`[^`]+`""")
    private val xmlTag = Regex("""</?[A-Za-z_][\w:.\-]*|/?>""")
    private val xmlAttribute = Regex("""\s([A-Za-z_][\w:.\-]*)(?==)""")

    /** Every pattern above, for the Android-ICU compatibility test. */
    internal val allPatterns: List<Regex>
        get() = listOf(
            isoTimestamp, syslogTimestamp, logLevel, yamlKey, iniSection, iniKey, jsonKey, nginxDirective,
            shellVariable, markdownHeading, markdownCode, xmlTag, xmlAttribute,
        )

    fun highlight(line: String, language: SyntaxLanguage): List<TokenSpan> {
        if (line.isEmpty() || language == SyntaxLanguage.PLAIN) return emptyList()
        val kinds = arrayOfNulls<TokenKind>(line.length)
        val commentStart = commentStartOf(line, language)
        val codeEnd = commentStart ?: line.length

        if (language == SyntaxLanguage.LOG) {
            highlightLog(line, kinds)
        } else {
            highlightCode(line, codeEnd, language, kinds)
        }
        if (commentStart != null) fill(kinds, commentStart, line.length, TokenKind.COMMENT)
        return compress(kinds)
    }

    private fun highlightLog(line: String, kinds: Array<TokenKind?>) {
        (isoTimestamp.find(line) ?: syslogTimestamp.find(line))?.let { fill(kinds, it.range.first, it.range.last + 1, TokenKind.TIMESTAMP) }
        scanStringsAndNumbers(line, line.length, kinds, SyntaxLanguage.LOG)
        for (match in logLevel.findAll(line)) {
            val kind = when (match.value.uppercase()) {
                "EMERG", "ALERT", "CRIT", "CRITICAL", "FATAL", "PANIC", "ERROR", "ERR", "SEVERE" -> TokenKind.LOG_ERROR
                "WARN", "WARNING" -> TokenKind.LOG_WARN
                "NOTICE", "INFO" -> TokenKind.LOG_INFO
                else -> TokenKind.LOG_DEBUG
            }
            fill(kinds, match.range.first, match.range.last + 1, kind)
        }
    }

    private fun highlightCode(line: String, end: Int, language: SyntaxLanguage, kinds: Array<TokenKind?>) {
        val code = line.substring(0, end)
        when (language) {
            SyntaxLanguage.MARKDOWN -> {
                if (markdownHeading.matches(code)) {
                    fill(kinds, 0, end, TokenKind.SECTION)
                    return
                }
                markdownCode.findAll(code).forEach { fill(kinds, it.range.first, it.range.last + 1, TokenKind.STRING) }
                return
            }
            SyntaxLanguage.XML -> {
                scanStringsAndNumbers(line, end, kinds, language)
                xmlTag.findAll(code).forEach { fill(kinds, it.range.first, it.range.last + 1, TokenKind.KEYWORD) }
                xmlAttribute.findAll(code).forEach { m ->
                    val g = m.groups[1] ?: return@forEach
                    fill(kinds, g.range.first, g.range.last + 1, TokenKind.KEY)
                }
                return
            }
            else -> Unit
        }

        scanWords(line, end, language, kinds)
        scanStringsAndNumbers(line, end, kinds, language)

        when (language) {
            SyntaxLanguage.YAML -> yamlKey.find(code)?.groups?.get(2)?.let { fill(kinds, it.range.first, it.range.last + 1, TokenKind.KEY) }
            SyntaxLanguage.INI -> {
                if (iniSection.matches(code)) {
                    fill(kinds, 0, end, TokenKind.SECTION)
                } else {
                    iniKey.find(code)?.groups?.get(2)?.let { fill(kinds, it.range.first, it.range.last + 1, TokenKind.KEY) }
                }
            }
            SyntaxLanguage.JSON -> jsonKey.findAll(code).forEach { fill(kinds, it.range.first, it.range.last + 1, TokenKind.KEY) }
            SyntaxLanguage.NGINX -> {
                nginxDirective.find(code)?.groups?.get(1)?.let { fill(kinds, it.range.first, it.range.last + 1, TokenKind.KEYWORD) }
                shellVariable.findAll(code).forEach { fill(kinds, it.range.first, it.range.last + 1, TokenKind.VARIABLE) }
            }
            SyntaxLanguage.SHELL, SyntaxLanguage.DOCKERFILE -> {
                shellVariable.findAll(code).forEach { fill(kinds, it.range.first, it.range.last + 1, TokenKind.VARIABLE) }
                if (language == SyntaxLanguage.SHELL) {
                    iniKey.find(code)?.groups?.get(2)?.let { g ->
                        // `NAME=value` assignments (env files, scripts)
                        if (code.getOrNull(g.range.last + 1) == '=') fill(kinds, g.range.first, g.range.last + 1, TokenKind.KEY)
                    }
                }
            }
            else -> Unit
        }
    }

    /** Identifiers: keywords and literals. */
    private fun scanWords(line: String, end: Int, language: SyntaxLanguage, kinds: Array<TokenKind?>) {
        val keywordSet = keywords[language] ?: emptySet()
        val caseSensitive = language == SyntaxLanguage.DOCKERFILE
        var i = 0
        while (i < end) {
            val c = line[i]
            if (c.isLetter() || c == '_') {
                val start = i
                while (i < end && (line[i].isLetterOrDigit() || line[i] == '_')) i++
                val word = line.substring(start, i)
                val lookup = if (caseSensitive) word else word.lowercase()
                when {
                    lookup in keywordSet -> fill(kinds, start, i, TokenKind.KEYWORD)
                    word.lowercase() in literals -> fill(kinds, start, i, TokenKind.LITERAL)
                }
            } else {
                i++
            }
        }
    }

    private fun scanStringsAndNumbers(line: String, end: Int, kinds: Array<TokenKind?>, language: SyntaxLanguage) {
        var i = 0
        while (i < end) {
            val c = line[i]
            when {
                c == '"' || (c == '\'' && language != SyntaxLanguage.LOG && !isApostrophe(line, i) && !isLifetime(line, i, language)) || (c == '`' && language == SyntaxLanguage.C_LIKE) -> {
                    val close = closingQuote(line, i, end)
                    fill(kinds, i, close, TokenKind.STRING)
                    i = close
                }
                c.isDigit() && (i == 0 || !(line[i - 1].isLetterOrDigit() || line[i - 1] == '_' || line[i - 1] == '.')) -> {
                    val start = i
                    while (i < end && (line[i].isLetterOrDigit() || line[i] == '.' || line[i] == '_' || line[i] == ':')) i++
                    if (kinds[start] == null) fill(kinds, start, i, TokenKind.NUMBER)
                }
                else -> i++
            }
        }
    }

    /** `don't`, `it's`: an apostrophe between letters does not open a string. */
    private fun isApostrophe(line: String, i: Int): Boolean =
        i > 0 && line[i - 1].isLetter() && i + 1 < line.length && line[i + 1].isLetter()

    /** Rust's `<'a>`: there, only a quote closed after one character (`'a'`, `'\n'`) opens a literal. */
    private fun isLifetime(line: String, i: Int, language: SyntaxLanguage): Boolean =
        language == SyntaxLanguage.RUST && line.getOrNull(i + 1) != '\\' && line.getOrNull(i + 2) != '\''

    private fun closingQuote(line: String, start: Int, end: Int): Int {
        val quote = line[start]
        var i = start + 1
        while (i < end) {
            val c = line[i]
            if (c == '\\' && quote != '\'') {
                i += 2
                continue
            }
            if (c == quote) return i + 1
            i++
        }
        return end
    }

    /** Index where a line comment starts (outside quotes), or null. */
    internal fun commentStartOf(line: String, language: SyntaxLanguage): Int? {
        val hashComment = language in setOf(
            SyntaxLanguage.SHELL, SyntaxLanguage.YAML, SyntaxLanguage.INI, SyntaxLanguage.PYTHON,
            SyntaxLanguage.DOCKERFILE, SyntaxLanguage.NGINX,
        )
        if (language == SyntaxLanguage.XML) {
            val idx = line.indexOf("<!--")
            return if (idx >= 0) idx else null
        }
        if (language == SyntaxLanguage.INI) {
            val firstNonBlank = line.indexOfFirst { !it.isWhitespace() }
            if (firstNonBlank >= 0 && line[firstNonBlank] == ';') return firstNonBlank
        }
        val slashComment = language == SyntaxLanguage.C_LIKE || language == SyntaxLanguage.RUST
        var quote: Char? = null
        var i = 0
        while (i < line.length) {
            val c = line[i]
            if (quote != null) {
                if (c == '\\' && quote != '\'') {
                    i += 2
                    continue
                }
                if (c == quote) quote = null
                i++
                continue
            }
            when {
                (c == '"' || c == '\'') && !isApostrophe(line, i) && !isLifetime(line, i, language) -> quote = c
                c == '`' && language == SyntaxLanguage.C_LIKE -> quote = c // template literals hold URLs
                hashComment && c == '#' && (i == 0 || line[i - 1].isWhitespace()) -> return i
                slashComment && c == '/' && i + 1 < line.length && (line[i + 1] == '/' || line[i + 1] == '*') -> return i
                slashComment && c == '#' && line.substring(0, i).isBlank() -> return null // preprocessor
                language == SyntaxLanguage.SQL && c == '-' && i + 1 < line.length && line[i + 1] == '-' -> return i
            }
            i++
        }
        return null
    }

    private fun fill(kinds: Array<TokenKind?>, start: Int, end: Int, kind: TokenKind) {
        val from = start.coerceIn(0, kinds.size)
        val to = end.coerceIn(from, kinds.size)
        for (i in from until to) kinds[i] = kind
    }

    private fun compress(kinds: Array<TokenKind?>): List<TokenSpan> {
        val spans = ArrayList<TokenSpan>()
        var i = 0
        while (i < kinds.size) {
            val kind = kinds[i]
            if (kind == null) {
                i++
                continue
            }
            val start = i
            while (i < kinds.size && kinds[i] == kind) i++
            spans += TokenSpan(start, i, kind)
        }
        return spans
    }
}
