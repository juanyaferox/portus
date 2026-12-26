package sh.portus.domain.model

/** What the user gives as their SSH private key, pasted or in a file, told by the marks every key carries. */
sealed interface OfferedKey {
    data class Private(val text: String) : OfferedKey

    /** The half that goes on the server: the `.pub` file, or a line of `authorized_keys`. */
    data object Public : OfferedKey

    data object NotAKey : OfferedKey

    /** The file could not be read on the phone. */
    data object Unreadable : OfferedKey

    companion object {
        private val PEM_PRIVATE = Regex("BEGIN [A-Z0-9 ]*PRIVATE KEY")
        private val PEM_PUBLIC = Regex("BEGIN [A-Z0-9 ]*PUBLIC KEY")
        private const val PUTTY_PRIVATE = "PuTTY-User-Key-File-"
        private val PUBLIC_LINE_STARTS = listOf("ssh-", "ecdsa-sha2-", "sk-ssh-", "sk-ecdsa-")

        fun of(text: String): OfferedKey {
            val start = text.trimStart()
            return when {
                PEM_PRIVATE in text || start.startsWith(PUTTY_PRIVATE) -> Private(text)
                PEM_PUBLIC in text || PUBLIC_LINE_STARTS.any { start.startsWith(it) } -> Public
                else -> NotAKey
            }
        }
    }
}
