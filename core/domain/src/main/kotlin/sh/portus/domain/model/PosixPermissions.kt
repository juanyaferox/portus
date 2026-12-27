package sh.portus.domain.model

enum class PermissionScope(val shift: Int) {
    OWNER(6),
    GROUP(3),
    OTHERS(0),
}

enum class PermissionBit(val mask: Int, val symbol: Char) {
    READ(4, 'r'),
    WRITE(2, 'w'),
    EXECUTE(1, 'x'),
}

@JvmInline
value class PosixPermissions(val mode: Int) {
    init {
        require(mode in 0..0x1FF) { "POSIX mode must be within 0..0777, was $mode" }
    }

    fun has(scope: PermissionScope, bit: PermissionBit): Boolean {
        val bitMask = bit.mask shl scope.shift
        return (mode and bitMask) != 0
    }

    fun withBit(scope: PermissionScope, bit: PermissionBit, enabled: Boolean): PosixPermissions {
        val bitMask = bit.mask shl scope.shift
        val updated = if (enabled) mode or bitMask else mode and bitMask.inv()
        return PosixPermissions(updated)
    }

    fun toggle(scope: PermissionScope, bit: PermissionBit): PosixPermissions {
        val bitMask = bit.mask shl scope.shift
        return PosixPermissions(mode xor bitMask)
    }

    /** Adds execute where read is set: keeps folders enterable when one mode is applied to files and folders. */
    fun withExecuteWhereRead(): PosixPermissions {
        var updated = this
        for (scope in PermissionScope.entries) {
            if (updated.has(scope, PermissionBit.READ)) {
                updated = updated.withBit(scope, PermissionBit.EXECUTE, true)
            }
        }
        return updated
    }

    fun toCompactOctal(): String = mode.toString(8).padStart(3, '0')

    fun toOctalString(): String = "0${toCompactOctal()}"

    fun toRwxString(): String = buildString(9) {
        for (scope in PermissionScope.entries) {
            for (bit in PermissionBit.entries) {
                append(if (has(scope, bit)) bit.symbol else '-')
            }
        }
    }

    companion object {
        val DEFAULT_FILE: PosixPermissions = PosixPermissions(0x1A4) // 0644
        val DEFAULT_DIRECTORY: PosixPermissions = PosixPermissions(0x1ED) // 0755

        fun fromRawMode(rawMode: Int): PosixPermissions = PosixPermissions(rawMode and 0x1FF)

        fun fromOctal(octal: String): PosixPermissions? {
            val cleaned = octal.trim().removePrefix("0").ifEmpty { "0" }
            if (cleaned.length > 3 || cleaned.any { it !in '0'..'7' }) return null
            val parsed = cleaned.toIntOrNull(8) ?: return null
            return if (parsed in 0..0x1FF) PosixPermissions(parsed) else null
        }
    }
}
