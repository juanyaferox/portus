package sh.portus.domain.model

import java.nio.charset.Charset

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
    RUST,
    PYTHON,
    SQL,
    MARKDOWN,
    DOCKERFILE,
    NGINX,
    LOG,
}

/** The encodings a text file is read and saved in; [mark] is what a file may start with to tell it. */
enum class TextCharset(val displayName: String, val charset: Charset, internal val mark: ByteArray) {
    UTF_8("UTF-8", Charsets.UTF_8, byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())),
    UTF_16_LE("UTF-16", Charsets.UTF_16LE, byteArrayOf(0xFF.toByte(), 0xFE.toByte())),
    UTF_16_BE("UTF-16", Charsets.UTF_16BE, byteArrayOf(0xFE.toByte(), 0xFF.toByte())),
    WINDOWS_1252("windows-1252", Charset.forName("windows-1252"), byteArrayOf()),
}

enum class LineEnding(val characters: String) {
    LF("\n"),
    CRLF("\r\n"),
    CR("\r"),
}

/** How a file writes its text down: what it must keep when the text is edited. */
data class TextFileFormat(
    val charset: TextCharset,
    val hasMark: Boolean,
    val lineEnding: LineEnding,
)

/** The size and date of a file on the server: with either changed, someone wrote to it. */
data class RemoteFileVersion(
    val sizeBytes: Long,
    val modifiedAtEpochMillis: Long,
)

/** What saving an edited text file needs to know about it as it was read. */
data class EditableText(
    val format: TextFileFormat,
    val version: RemoteFileVersion,
)

sealed interface SaveTextResult {
    data object Saved : SaveTextResult

    /** Someone else changed the file since it was read, and it stays as they left it. */
    data class Conflict(val current: RemoteFileVersion) : SaveTextResult
}

/** The largest file to edit in the app: beyond it, each key typed is too slow on a phone. */
const val MAX_EDITABLE_TEXT_BYTES: Long = 256L * 1024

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
    /** Null when the file cannot be edited here: too big, or its text does not give its very bytes back. */
    val editable: EditableText? = null,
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
        "socket", "timer", "mount", "target", "path", "slice", "swap", "network", "netdev", "inc", "nginx", "env",
        "cnf", "rc", "config", "rules", "list", "repo", "tf", "hcl",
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

    private val logExt = setOf("log", "out", "err", "journal")

    /** Logs of `/var/log` that carry no extension. */
    private val logNames = setOf("syslog", "messages", "secure", "maillog", "dmesg", "cron", "debug")

    /** Extension-less files of `/etc` and `~/.ssh` with `#` comments. */
    private val hashCommentedNames = setOf(
        "crontab", "hosts", "fstab", "authorized_keys", "known_hosts", "sudoers", "environment", "sshd_config", "ssh_config",
    )

    /** What backups, templates and log rotations append: `nginx.conf.bak`, `syslog.2`, `messages-20261220`. */
    private val copySuffix = Regex("""(\.(bak|old|save|orig|dist|example|sample|dpkg-[a-z]+|rpmnew|rpmsave|\d+)|-\d{8}|~)$""")

    /** The lower-case name without its copy suffixes. `.gz` and the like stay: such a copy is not text. */
    private fun originalNameOf(name: String): String {
        var original = name.lowercase()
        while (true) {
            val shorter = original.replace(copySuffix, "")
            if (shorter == original || shorter.isEmpty()) return original
            original = shorter
        }
    }

    private fun isLog(originalName: String): Boolean =
        originalName in logNames || FileKindClassifier.extensionOf(originalName) in logExt

    /**
     * A name without extension opens in the viewer whatever its size: on a Linux box it is usually text
     * (`.bashrc`, `sshd_config`, `VERSION`), only the first bytes are read and they tell a binary.
     */
    fun previewKindOf(node: RemoteNode): PreviewKind {
        if (node.isNavigableDirectory) return PreviewKind.EXTERNAL
        val ext = FileKindClassifier.extensionOf(node.name)
        if (ext in inAppImageExt) return PreviewKind.IMAGE
        if (ext == "pdf") return PreviewKind.PDF
        val originalExt = FileKindClassifier.extensionOf(originalNameOf(node.name))
        return if (originalExt.isEmpty() || originalExt in textExt) PreviewKind.TEXT else PreviewKind.EXTERNAL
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

    fun defaultWindowFor(name: String): PreviewWindow =
        if (isLog(originalNameOf(name))) PreviewWindow.TAIL else PreviewWindow.HEAD

    fun languageOf(name: String): TextLanguage {
        val lower = originalNameOf(name)
        if (isLog(lower)) return TextLanguage.LOG
        if (lower == "dockerfile" || lower == "containerfile" || lower.endsWith(".dockerfile")) return TextLanguage.DOCKERFILE
        if (lower == "caddyfile") return TextLanguage.NGINX
        if (lower == "jenkinsfile") return TextLanguage.C_LIKE
        if (lower in setOf("gemfile", "rakefile", "vagrantfile", "brewfile")) return TextLanguage.PYTHON
        if (lower == "makefile" || lower == "justfile") return TextLanguage.SHELL
        if (lower in hashCommentedNames) return TextLanguage.SHELL
        if (lower.startsWith(".") && (lower.endsWith("rc") || lower.endsWith("profile"))) return TextLanguage.SHELL
        if (lower == ".env" || lower.startsWith(".env.")) return TextLanguage.INI
        return when (FileKindClassifier.extensionOf(lower)) {
            "sh", "bash", "zsh", "fish", "ps1", "bat" -> TextLanguage.SHELL
            "yml", "yaml" -> TextLanguage.YAML
            "json" -> TextLanguage.JSON
            "ini", "cfg", "toml", "properties", "service", "socket", "timer", "mount", "target", "path",
            "slice", "swap", "network", "netdev", "env", "cnf",
            "editorconfig", "gitconfig", "repo", "conf" -> if (lower.contains("nginx")) TextLanguage.NGINX else TextLanguage.INI
            "nginx" -> TextLanguage.NGINX
            "xml", "html", "htm", "svg", "vue" -> TextLanguage.XML
            "rs" -> TextLanguage.RUST
            "kt", "kts", "java", "go", "js", "mjs", "cjs", "ts", "tsx", "jsx", "c", "h", "cpp", "hpp",
            "cc", "cs", "php", "swift", "css", "scss", "dart", "gradle", "tf", "hcl" -> TextLanguage.C_LIKE
            "py", "rb", "pl", "r" -> TextLanguage.PYTHON
            "sql" -> TextLanguage.SQL
            "md", "markdown", "rst", "adoc" -> TextLanguage.MARKDOWN
            else -> TextLanguage.PLAIN
        }
    }
}
