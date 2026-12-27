package sh.portus.domain.service

import java.net.URI

/** Long enough for a title; short enough for the 255 bytes a server allows, whatever the alphabet. */
private const val MAX_NAME_CHARS = 60

private const val FALLBACK_NAME = "texto"

/** The file a shared text becomes: named by its [subject] or, without one, by its first words (a link, by its site). */
internal fun sharedTextFileName(subject: String?, text: String): String {
    val title = subject?.takeIf { it.isNotBlank() } ?: text
    val line = title.trim().lineSequence().first()
    val site = runCatching { URI(line.substringBefore(' ')).host }.getOrNull()?.removePrefix("www.")
    val words = (site ?: line.removeSuffix(".txt"))
        .map { if (it.isISOControl() || it in "/\\:*?\"<>|") ' ' else it }.joinToString("")
        .split(' ').filter { it.isNotEmpty() }.joinToString(" ")
        // Neither hidden on the server nor taken for an option there.
        .trimStart('.', '-', ' ')
    val short = if (words.length <= MAX_NAME_CHARS) {
        words
    } else {
        // Between words if there are any, and never through the middle of an emoji.
        words.take(MAX_NAME_CHARS + 1).substringBeforeLast(' ').take(MAX_NAME_CHARS).dropLastWhile { it.isHighSurrogate() }
    }
    return short.trimEnd('.', ' ').ifEmpty { FALLBACK_NAME } + ".txt"
}
