package sh.portus.adapter.database.room

import android.content.Context
import androidx.room.Room
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import sh.portus.domain.model.AuthMethod
import sh.portus.domain.model.Bookmark
import sh.portus.domain.model.HostAddress
import sh.portus.domain.model.HostId
import sh.portus.domain.model.HostKeyFingerprint
import sh.portus.domain.model.HostProfile
import sh.portus.domain.model.HostWithBookmarks
import sh.portus.domain.model.KnownHost
import sh.portus.domain.model.RemotePath
import sh.portus.domain.port.outbound.BookmarkRepository
import sh.portus.domain.port.outbound.HostRepository
import sh.portus.domain.port.outbound.KnownHostRepository

object PortusDatabaseFactory {
    fun create(context: Context, name: String = "portus.db"): PortusDatabase =
        Room.databaseBuilder(context.applicationContext, PortusDatabase::class.java, name)
            .addMigrations(*PortusDatabase.MIGRATIONS)
            .fallbackToDestructiveMigration(dropAllTables = false)
            .build()
}

/**
 * Encapsulated adapter facade exposing only :core:domain ports so :app
 * does not even need Room types on its compile classpath.
 */
class RoomStorageAdapter(context: Context) {
    private val database: PortusDatabase = PortusDatabaseFactory.create(context)

    val hostRepository: HostRepository = RoomHostRepository(database.hostDao())
    val bookmarkRepository: BookmarkRepository = RoomBookmarkRepository(database.bookmarkDao())
    val knownHostRepository: KnownHostRepository = RoomKnownHostRepository(database.knownHostDao())
}

private const val AUTH_PASSWORD = "PASSWORD"
private const val AUTH_SSH_KEY = "SSH_KEY"
private const val AUTH_NONE = "NONE"

private fun HostEntity.toDomain(): HostProfile = HostProfile(
    id = HostId(id),
    name = name,
    address = HostAddress(host, port),
    username = username,
    authMethod = when (authType) {
        AUTH_SSH_KEY -> AuthMethod.SshKey(primarySecretId, secondarySecretId)
        AUTH_NONE -> AuthMethod.None
        else -> AuthMethod.Password(primarySecretId)
    },
    initialPath = initialPath?.let { RemotePath.of(it) },
    accentColorKey = accentColorKey,
    lastConnectedAtEpochMillis = lastConnectedAtEpochMillis,
    copyOnServer = copyOnServer,
)

private fun HostProfile.toEntity(): HostEntity {
    val (type, primary, secondary) = when (val auth = authMethod) {
        is AuthMethod.Password -> Triple(AUTH_PASSWORD, auth.secretId, null)
        is AuthMethod.SshKey -> Triple(AUTH_SSH_KEY, auth.privateKeySecretId, auth.passphraseSecretId)
        // It points to no secret, and the column takes no null.
        AuthMethod.None -> Triple(AUTH_NONE, "", null)
    }
    return HostEntity(
        id = id.value,
        name = name,
        host = address.normalizedHost,
        port = address.port,
        username = username,
        authType = type,
        primarySecretId = primary,
        secondarySecretId = secondary,
        initialPath = initialPath?.value,
        accentColorKey = accentColorKey,
        lastConnectedAtEpochMillis = lastConnectedAtEpochMillis,
        copyOnServer = copyOnServer,
    )
}

private fun BookmarkEntity.toDomain(): Bookmark = Bookmark(
    id = id,
    hostId = HostId(hostId),
    label = label,
    path = RemotePath.of(path),
)

private fun Bookmark.toEntity(): BookmarkEntity = BookmarkEntity(
    id = id,
    hostId = hostId.value,
    label = label,
    path = path.value,
)

private fun KnownHostEntity.toDomain(): KnownHost = KnownHost(
    host = host,
    port = port,
    fingerprint = HostKeyFingerprint(algorithm, sha256),
    trustedAtEpochMillis = trustedAtEpochMillis,
)

private fun KnownHost.toEntity(): KnownHostEntity = KnownHostEntity(
    host = host,
    port = port,
    algorithm = fingerprint.algorithm,
    sha256 = fingerprint.sha256,
    trustedAtEpochMillis = trustedAtEpochMillis,
)

class RoomHostRepository(
    private val hostDao: HostDao,
) : HostRepository {
    override fun observeHostsWithBookmarks(): Flow<List<HostWithBookmarks>> =
        hostDao.observeHostsWithBookmarks().map { relations ->
            relations.map { rel ->
                HostWithBookmarks(
                    profile = rel.host.toDomain(),
                    bookmarks = rel.bookmarks.map { it.toDomain() },
                )
            }
        }

    override suspend fun getById(id: HostId): HostProfile? =
        hostDao.getById(id.value)?.toDomain()

    override suspend fun upsert(profile: HostProfile) {
        hostDao.upsert(profile.toEntity())
    }

    override suspend fun updateLastConnected(id: HostId, epochMillis: Long) {
        hostDao.updateLastConnected(id.value, epochMillis)
    }

    override suspend fun delete(id: HostId) {
        hostDao.deleteById(id.value)
    }
}

class RoomBookmarkRepository(
    private val bookmarkDao: BookmarkDao,
) : BookmarkRepository {
    override fun observeForHost(hostId: HostId): Flow<List<Bookmark>> =
        bookmarkDao.observeForHost(hostId.value).map { list -> list.map { it.toDomain() } }

    override suspend fun upsert(bookmark: Bookmark) {
        bookmarkDao.upsert(bookmark.toEntity())
    }

    override suspend fun delete(bookmarkId: String) {
        bookmarkDao.deleteById(bookmarkId)
    }
}

class RoomKnownHostRepository(
    private val knownHostDao: KnownHostDao,
) : KnownHostRepository {
    override fun observeAll(): Flow<List<KnownHost>> =
        knownHostDao.observeAll().map { list -> list.map { it.toDomain() } }

    override suspend fun find(host: String, port: Int): KnownHost? =
        knownHostDao.find(host, port)?.toDomain()

    override suspend fun trust(knownHost: KnownHost) {
        knownHostDao.upsert(knownHost.toEntity())
    }

    override suspend fun revoke(host: String, port: Int) {
        knownHostDao.delete(host, port)
    }
}
