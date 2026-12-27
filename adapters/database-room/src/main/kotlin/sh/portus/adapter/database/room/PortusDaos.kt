package sh.portus.adapter.database.room

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Relation
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

data class HostWithBookmarksRelation(
    @Embedded val host: HostEntity,
    @Relation(parentColumn = "id", entityColumn = "host_id")
    val bookmarks: List<BookmarkEntity>,
)

@Dao
interface HostDao {
    @Transaction
    @Query("SELECT * FROM hosts ORDER BY COALESCE(last_connected_at, 0) DESC, name COLLATE NOCASE ASC")
    fun observeHostsWithBookmarks(): Flow<List<HostWithBookmarksRelation>>

    @Query("SELECT * FROM hosts WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): HostEntity?

    /** Not an insert with REPLACE: that deletes the old row first, and its bookmarks go with it. */
    @Upsert
    suspend fun upsert(entity: HostEntity)

    @Query("UPDATE hosts SET last_connected_at = :epochMillis WHERE id = :id")
    suspend fun updateLastConnected(id: String, epochMillis: Long)

    @Query("DELETE FROM hosts WHERE id = :id")
    suspend fun deleteById(id: String)
}

@Dao
interface BookmarkDao {
    @Query("SELECT * FROM bookmarks WHERE host_id = :hostId ORDER BY label COLLATE NOCASE ASC")
    fun observeForHost(hostId: String): Flow<List<BookmarkEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: BookmarkEntity)

    @Query("DELETE FROM bookmarks WHERE id = :id")
    suspend fun deleteById(id: String)
}

@Dao
interface KnownHostDao {
    @Query("SELECT * FROM known_hosts ORDER BY trusted_at DESC")
    fun observeAll(): Flow<List<KnownHostEntity>>

    @Query("SELECT * FROM known_hosts WHERE host = :host AND port = :port LIMIT 1")
    suspend fun find(host: String, port: Int): KnownHostEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: KnownHostEntity)

    @Query("DELETE FROM known_hosts WHERE host = :host AND port = :port")
    suspend fun delete(host: String, port: Int)
}
