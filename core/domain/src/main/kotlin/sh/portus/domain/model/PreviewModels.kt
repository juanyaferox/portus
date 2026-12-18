package sh.portus.domain.model

/** Which slice of a (possibly huge) remote text file is loaded into the viewer. */
enum class PreviewWindow {
    /** First bytes of the file (configs, code, docs). */
    HEAD,

    /** Last bytes of the file (logs grow at the end). */
    TAIL,
}

/** How a remote file is opened when the user taps it. */
enum class PreviewKind {
    /** Integrated monospace viewer with search; streamed by byte ranges (no full download). */
    TEXT,

    /** Integrated zoomable image viewer (file cached through the transfer queue). */
    IMAGE,

    /** Integrated PDF viewer: pages rendered on the device once the file is in the preview cache. */
    PDF,

    /** Delegated to another Android app (video, audio, archives, office files, binaries...). */
    EXTERNAL,
}

/** Source format handed to the thumbnail renderer so it picks image vs PDF decoding directly. */
enum class ThumbnailKind {
    IMAGE,
    PDF,
}

/** Syntax family used by the lightweight highlighter of the text viewer. */
enum class TextLanguage {
    PLAIN,
    SHELL,
    YAML,
    JSON,
    INI,
    XML,
    C_LIKE,
    PYTHON,
    SQL,
    MARKDOWN,
    DOCKERFILE,
    NGINX,
    LOG,
}

data class TextPreview(
    val path: RemotePath,
    val text: String,
    val totalBytes: Long,
    /** Offset of the first byte represented in [text]. */
    val windowStart: Long,
    /** Number of raw bytes that were read for [text]. */
    val windowBytes: Long,
    val window: PreviewWindow,
    val language: TextLanguage,
    val charsetName: String,
    val isBinary: Boolean,
) {
    /** True when the viewer shows only a slice of the file. */
    val isTruncated: Boolean get() = windowBytes < totalBytes
}

object PreviewClassifier {
    /** Images every supported Android version can decode with the platform codecs. */
    private val inAppImageExt = setOf("png", "jpg", "jpeg", "webp", "gif", "bmp", "heic", "heif", "avif")

    private val textExt = setOf(
        // code
        "kt", "kts", "java", "rs", "go", "py", "js", "mjs", "cjs", "ts", "tsx", "jsx", "c", "h", "cpp", "hpp",
        "cc", "cs", "rb", "php", "swift", "sql", "html", "htm", "css", "scss", "lua", "pl", "r", "dart", "vue",
        // config
        "yml", "yaml", "json", "toml", "conf", "cfg", "ini", "xml", "properties", "gradle", "service",
        "socket", "timer", "mount", "inc", "nginx", "env", "cnf", "rules", "list", "repo", "tf", "hcl",
        "editorconfig", "gitignore", "gitattributes", "dockerignore", "lock",
        // scripts
        "sh", "bash", "zsh", "fish", "ps1", "bat",
        // docs & data
        "md", "markdown", "txt", "csv", "tsv", "rst", "adoc", "tex", "srt", "vtt",
        // logs
        "log", "out", "err", "journal",
        // keys & certs (PEM text)
        "pem", "pub", "crt", "cer", "csr", "key",
        // misc text
        "diff", "patch", "sum", "sha256", "md5", "asc", "sig",
    )

    /** Extension-less files that are text in practice on Linux servers. */
    private val knownTextNames = setOf(
        "dockerfile", "containerfile", "makefile", "jenkinsfile", "vagrantfile", "procfile", "gemfile",
        "rakefile", "license", "licence", "readme", "changelog", "authors", "notice", "copying", "todo",
        "hosts", "hostname", "fstab", "passwd", "group", "shadow", "crontab", "sudoers", "resolv.conf",
        "authorized_keys", "known_hosts", "config", "environment", "profile", "motd", "issue",
        "id_rsa", "id_ed25519", "id_ecdsa", "id_dsa", "caddyfile", "brewfile", "justfile", "pipfile",
    )

    fun previewKindOf(node: RemoteNode, maxTextBytes: Long = Long.MAX_VALUE): PreviewKind {
        if (node.isNavigableDirectory) return PreviewKind.EXTERNAL
        val name = node.name
        val ext = FileKindClassifier.extensionOf(name)
        if (ext in inAppImageExt) return PreviewKind.IMAGE
        if (ext == "pdf") return PreviewKind.PDF
        if (isTextName(name)) return PreviewKind.TEXT
        // Unknown extension-less small files are usually text on a Linux box (`.bashrc`, `version`, ...).
        val lower = name.lowercase()
        val hasNoExtension = ext.isEmpty() || (lower.startsWith(".") && lower.indexOf('.', 1) < 0)
        if (hasNoExtension && node.sizeBytes in 0..maxTextBytes.coerceAtMost(SMALL_UNKNOWN_TEXT_BYTES)) {
            return PreviewKind.TEXT
        }
        return PreviewKind.EXTERNAL
    }

    fun isTextName(name: String): Boolean {
        val lower = name.lowercase()
        if (lower in knownTextNames) return true
        if (lower.startsWith(".") && lower.removePrefix(".") in knownTextNames) return true
        // Dotfiles such as .bashrc / .zshrc / .gitconfig / .env.local
        if (lower.startsWith(".") && (lower.endsWith("rc") || lower.endsWith("config") || lower.startsWith(".env"))) {
            return true
        }
        if (lower.endsWith(".log.1") || Regex("""\.log\.\d+$""").containsMatchIn(lower)) return true
        val ext = FileKindClassifier.extensionOf(name)
        return ext in textExt
    }

    /** Above this, a file is not downloaded for its thumbnail. */
    const val MAX_THUMBNAIL_SOURCE_BYTES: Long = 24L * 1024 * 1024

    fun thumbnailKindOf(node: RemoteNode, maxSourceBytes: Long = MAX_THUMBNAIL_SOURCE_BYTES): ThumbnailKind? {
        if (node.isNavigableDirectory) return null
        if (node.sizeBytes <= 0L || node.sizeBytes > maxSourceBytes) return null
        val ext = FileKindClassifier.extensionOf(node.name)
        return when {
            ext in inAppImageExt -> ThumbnailKind.IMAGE
            ext == "pdf" -> ThumbnailKind.PDF
            else -> null
        }
    }

    fun isThumbnailCandidate(node: RemoteNode, maxSourceBytes: Long): Boolean =
        thumbnailKindOf(node, maxSourceBytes) != null

    fun defaultWindowFor(name: String): PreviewWindow {
        val lower = name.lowercase()
        val ext = FileKindClassifier.extensionOf(name)
        val isLog = ext in setOf("log", "out", "err", "journal") || Regex("""\.log\.\d+$""").containsMatchIn(lower)
        return if (isLog) PreviewWindow.TAIL else PreviewWindow.HEAD
    }

    fun languageOf(name: String): TextLanguage {
        val lower = name.lowercase()
        if (lower == "dockerfile" || lower == "containerfile" || lower.endsWith(".dockerfile")) return TextLanguage.DOCKERFILE
        if (lower == "makefile" || lower == "justfile") return TextLanguage.SHELL
        if (lower in setOf("crontab", "hosts", "fstab", "authorized_keys", "known_hosts", "sudoers", "environment")) {
            return TextLanguage.SHELL
        }
        if (lower.startsWith(".") && (lower.endsWith("rc") || lower.endsWith("profile"))) return TextLanguage.SHELL
        if (lower == ".env" || lower.startsWith(".env.")) return TextLanguage.INI
        if (Regex("""\.log\.\d+$""").containsMatchIn(lower)) return TextLanguage.LOG
        return when (FileKindClassifier.extensionOf(name)) {
            "sh", "bash", "zsh", "fish", "ps1", "bat" -> TextLanguage.SHELL
            "yml", "yaml" -> TextLanguage.YAML
            "json" -> TextLanguage.JSON
            "ini", "cfg", "toml", "properties", "service", "socket", "timer", "mount", "env", "cnf",
            "editorconfig", "gitconfig", "repo", "conf" -> if (lower.contains("nginx")) TextLanguage.NGINX else TextLanguage.INI
            "nginx" -> TextLanguage.NGINX
            "xml", "html", "htm", "svg", "vue" -> TextLanguage.XML
            "kt", "kts", "java", "rs", "go", "js", "mjs", "cjs", "ts", "tsx", "jsx", "c", "h", "cpp", "hpp",
            "cc", "cs", "php", "swift", "css", "scss", "dart", "gradle", "tf", "hcl" -> TextLanguage.C_LIKE
            "py", "rb", "pl", "r" -> TextLanguage.PYTHON
            "sql" -> TextLanguage.SQL
            "md", "markdown", "rst", "adoc" -> TextLanguage.MARKDOWN
            "log", "out", "err", "journal" -> TextLanguage.LOG
            else -> TextLanguage.PLAIN
        }
    }

    private const val SMALL_UNKNOWN_TEXT_BYTES = 2L * 1024 * 1024
}
