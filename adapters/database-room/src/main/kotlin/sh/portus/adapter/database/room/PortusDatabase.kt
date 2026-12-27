package sh.portus.adapter.database.room

import androidx.room.ColumnInfo
import androidx.room.Database
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Entity(tableName = "hosts")
data class HostEntity(
    @PrimaryKey val id: String,
    val name: String,
    val host: String,
    val port: Int,
    val username: String,
    @ColumnInfo(name = "auth_type") val authType: String,
    @ColumnInfo(name = "primary_secret_id") val primarySecretId: String,
    @ColumnInfo(name = "secondary_secret_id") val secondarySecretId: String?,
    @ColumnInfo(name = "initial_path") val initialPath: String?,
    @ColumnInfo(name = "accent_color_key") val accentColorKey: String,
    @ColumnInfo(name = "last_connected_at") val lastConnectedAtEpochMillis: Long?,
    @ColumnInfo(name = "copy_on_server", defaultValue = "0") val copyOnServer: Boolean = false,
)

@Entity(
    tableName = "bookmarks",
    foreignKeys = [
        ForeignKey(
            entity = HostEntity::class,
            parentColumns = ["id"],
            childColumns = ["host_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("host_id")],
)
data class BookmarkEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "host_id") val hostId: String,
    val label: String,
    val path: String,
)

@Entity(
    tableName = "known_hosts",
    primaryKeys = ["host", "port"],
)
data class KnownHostEntity(
    val host: String,
    val port: Int,
    val algorithm: String,
    val sha256: String,
    @ColumnInfo(name = "trusted_at") val trustedAtEpochMillis: Long,
)

@Database(
    entities = [HostEntity::class, BookmarkEntity::class, KnownHostEntity::class],
    version = 2,
    exportSchema = false,
)
abstract class PortusDatabase : RoomDatabase() {
    companion object {
        /**
         * Every schema change needs its migration here: the builder falls back to a destructive
         * one, which would wipe the saved servers.
         */
        val MIGRATIONS: Array<Migration> = arrayOf(
            // 2: «copiar en el servidor», off for every server saved before.
            object : Migration(1, 2) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    db.execSQL("ALTER TABLE `hosts` ADD COLUMN `copy_on_server` INTEGER NOT NULL DEFAULT 0")
                }
            },
        )
    }

    abstract fun hostDao(): HostDao
    abstract fun bookmarkDao(): BookmarkDao
    abstract fun knownHostDao(): KnownHostDao
}
