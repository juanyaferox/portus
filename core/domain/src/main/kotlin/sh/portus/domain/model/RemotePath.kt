package sh.portus.domain.model

data class PathSegment(
    val label: String,
    val fullPath: RemotePath,
)

/**
 * An absolute path on the server, normalized («//», «.», «..») but with every name kept as the server
 * has it: `notas.txt ` and `notas.txt` are two files. What the user types is trimmed where it comes in
 * ([parseOrError] for a whole path).
 */
@JvmInline
value class RemotePath private constructor(val value: String) {
    val isRoot: Boolean get() = value == "/"

    val name: String
        get() = if (isRoot) "/" else value.substringAfterLast('/')

    fun parent(): RemotePath {
        if (isRoot) return ROOT
        val idx = value.lastIndexOf('/')
        return if (idx <= 0) ROOT else RemotePath(value.substring(0, idx))
    }

    fun resolve(child: String): RemotePath {
        if (child.isEmpty() || child == ".") return this
        if (child.startsWith("/")) return of(child)
        val combined = if (isRoot) "/$child" else "$value/$child"
        return of(combined)
    }

    /**
     * The entry the server lists as [name] in this folder; null when that is not the name of one entry
     * (empty, «.», «..», or holding a «/» or NUL), so a listing can never lead out of the folder.
     */
    fun entry(name: String): RemotePath? =
        if (name.isEmpty() || name == "." || name == ".." || '/' in name || '\u0000' in name) null else resolve(name)

    /** Whether [other] is this path or lies inside it, by whole names: «/srv/a» does not hold «/srv/ab». */
    operator fun contains(other: RemotePath): Boolean =
        isRoot || other == this || other.value.startsWith("$value/")

    fun segments(): List<PathSegment> {
        val result = mutableListOf(PathSegment("/", ROOT))
        if (isRoot) return result
        val parts = value.split('/').filter { it.isNotEmpty() }
        val builder = StringBuilder()
        for (part in parts) {
            builder.append('/').append(part)
            result += PathSegment(part, RemotePath(builder.toString()))
        }
        return result
    }

    override fun toString(): String = value

    companion object {
        val ROOT: RemotePath = RemotePath("/")

        fun of(raw: String): RemotePath {
            val stack = ArrayDeque<String>()
            for (part in raw.split('/')) {
                when (part) {
                    "", "." -> Unit
                    ".." -> if (stack.isNotEmpty()) stack.removeLast()
                    else -> stack.addLast(part)
                }
            }
            if (stack.isEmpty()) return ROOT
            return RemotePath("/" + stack.joinToString("/"))
        }

        /** A path typed by the user: the spaces around it are not part of it. */
        fun parseOrError(raw: String): DomainResult<RemotePath, SftpError> {
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || trimmed.contains('\u0000')) {
                return DomainResult.err(SftpError.InvalidPath(raw))
            }
            return DomainResult.ok(of(trimmed))
        }
    }
}
