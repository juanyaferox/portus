package sh.portus.domain.model

data class PathSegment(
    val label: String,
    val fullPath: RemotePath,
)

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
        val cleaned = child.trim()
        if (cleaned.isEmpty() || cleaned == ".") return this
        if (cleaned.startsWith("/")) return of(cleaned)
        val combined = if (isRoot) "/$cleaned" else "$value/$cleaned"
        return of(combined)
    }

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
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || trimmed == "/") return ROOT
            val stack = ArrayDeque<String>()
            for (part in trimmed.split('/')) {
                when (part) {
                    "", "." -> Unit
                    ".." -> if (stack.isNotEmpty()) stack.removeLast()
                    else -> stack.addLast(part)
                }
            }
            if (stack.isEmpty()) return ROOT
            return RemotePath("/" + stack.joinToString("/"))
        }

        fun parseOrError(raw: String): DomainResult<RemotePath, SftpError> {
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || trimmed.contains('\u0000')) {
                return DomainResult.err(SftpError.InvalidPath(raw))
            }
            return DomainResult.ok(of(trimmed))
        }
    }
}
