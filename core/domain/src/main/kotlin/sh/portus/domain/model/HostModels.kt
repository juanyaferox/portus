package sh.portus.domain.model

@JvmInline
value class HostId(val value: String) {
    init {
        require(value.isNotBlank()) { "HostId must not be blank" }
    }
}

data class HostAddress(
    val host: String,
    val port: Int = DEFAULT_SSH_PORT,
) {
    init {
        require(host.isNotBlank()) { "Host must not be blank" }
        require(port in 1..65535) { "Port must be in 1..65535, was $port" }
    }

    val normalizedHost: String get() = host.trim()

    fun display(): String = "$normalizedHost:$port"

    companion object {
        const val DEFAULT_SSH_PORT: Int = 22
    }
}

sealed interface AuthMethod {
    data class Password(val secretId: String) : AuthMethod

    data class SshKey(
        val privateKeySecretId: String,
        val passphraseSecretId: String? = null,
    ) : AuthMethod

    /** The network already tells the server who the user is (Tailscale SSH): SSH's «none» method. */
    data object None : AuthMethod
}

sealed interface ResolvedCredentials {
    data class Password(val password: String) : ResolvedCredentials

    data class SshKey(
        val privateKeyPem: String,
        val passphrase: String? = null,
    ) : ResolvedCredentials

    data object None : ResolvedCredentials
}

data class HostKeyFingerprint(
    val algorithm: String,
    val sha256: String,
) {
    init {
        require(algorithm.isNotBlank()) { "Algorithm must not be blank" }
        require(sha256.isNotBlank()) { "SHA-256 fingerprint must not be blank" }
    }
}

data class KnownHost(
    val host: String,
    val port: Int,
    val fingerprint: HostKeyFingerprint,
    val trustedAtEpochMillis: Long,
)

data class Bookmark(
    val id: String,
    val hostId: HostId,
    val label: String,
    val path: RemotePath,
)

data class HostProfile(
    val id: HostId,
    val name: String,
    val address: HostAddress,
    val username: String,
    val authMethod: AuthMethod,
    val initialPath: RemotePath? = null,
    val accentColorKey: String = "emerald",
    val lastConnectedAtEpochMillis: Long? = null,
    /**
     * Copies within this server are made by the server itself (`cp` over SSH) instead of passing
     * through the phone. Off by default; only turned on once the server has shown it allows `cp`.
     */
    val copyOnServer: Boolean = false,
) {
    init {
        require(name.isNotBlank()) { "Host name must not be blank" }
        require(username.isNotBlank()) { "Username must not be blank" }
    }

    /** Whether connecting with [other] reaches the same machine as the same user, with the same secrets. */
    fun logsInLike(other: HostProfile): Boolean =
        address == other.address && username == other.username && authMethod == other.authMethod
}

data class HostWithBookmarks(
    val profile: HostProfile,
    val bookmarks: List<Bookmark>,
)

data class ConnectionTarget(
    val hostId: HostId,
    val address: HostAddress,
    val username: String,
    val connectTimeoutMillis: Long = 12_000L,
    val keepAliveIntervalSeconds: Int = 30,
)

sealed interface SessionStatus {
    data object Connecting : SessionStatus
    data object Connected : SessionStatus

    /** The session was open (or was being picked up at launch) and could not be reconnected. */
    data class Lost(val error: SftpError) : SessionStatus

    /** A connect that never got through (wrong password, unknown host key...). */
    data class Failed(val error: SftpError) : SessionStatus
}

data class ActiveSessionInfo(
    val hostId: HostId,
    val hostName: String,
    val address: HostAddress,
    val username: String,
    val status: SessionStatus,
    val currentPath: RemotePath,
    val defaultPath: RemotePath = currentPath,
    val connectedAtEpochMillis: Long? = null,
)

data class LocalFileRef(
    val absolutePath: String,
    val fileName: String,
    val mimeType: String,
    val sizeBytes: Long,
)

data class DownloadSummary(
    val fileCount: Int,
    val destinationLabel: String,
)
