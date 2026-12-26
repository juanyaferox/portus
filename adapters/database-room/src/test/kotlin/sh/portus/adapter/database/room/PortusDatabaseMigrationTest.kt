package sh.portus.adapter.database.room

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import sh.portus.domain.model.HostId

/** An update must never cost the servers already saved: the database is opened the way the app opens it. */
@RunWith(RobolectricTestRunner::class)
class PortusDatabaseMigrationTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    /** Version 1 exactly as Room created it (from the generated PortusDatabase_Impl), with one server saved. */
    private fun writeVersionOne(name: String) {
        context.deleteDatabase(name)
        val file = context.getDatabasePath(name).apply { parentFile?.mkdirs() }
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL("CREATE TABLE IF NOT EXISTS `hosts` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `host` TEXT NOT NULL, `port` INTEGER NOT NULL, `username` TEXT NOT NULL, `auth_type` TEXT NOT NULL, `primary_secret_id` TEXT NOT NULL, `secondary_secret_id` TEXT, `initial_path` TEXT, `accent_color_key` TEXT NOT NULL, `last_connected_at` INTEGER, PRIMARY KEY(`id`))")
            db.execSQL("CREATE TABLE IF NOT EXISTS `bookmarks` (`id` TEXT NOT NULL, `host_id` TEXT NOT NULL, `label` TEXT NOT NULL, `path` TEXT NOT NULL, PRIMARY KEY(`id`), FOREIGN KEY(`host_id`) REFERENCES `hosts`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_bookmarks_host_id` ON `bookmarks` (`host_id`)")
            db.execSQL("CREATE TABLE IF NOT EXISTS `known_hosts` (`host` TEXT NOT NULL, `port` INTEGER NOT NULL, `algorithm` TEXT NOT NULL, `sha256` TEXT NOT NULL, `trusted_at` INTEGER NOT NULL, PRIMARY KEY(`host`, `port`))")
            db.execSQL("CREATE TABLE IF NOT EXISTS room_master_table (id INTEGER PRIMARY KEY,identity_hash TEXT)")
            db.execSQL("INSERT OR REPLACE INTO room_master_table (id,identity_hash) VALUES(42, '9bf5a6e98b1a69ab27fe8f2350298d16')")
            db.execSQL("INSERT INTO hosts VALUES ('h1', 'nas', '10.8.0.5', 22, 'ferox', 'PASSWORD', 'host:h1:password', NULL, '/srv', 'emerald', 1700000000000)")
            db.execSQL("INSERT INTO bookmarks VALUES ('b1', 'h1', 'fotos', '/srv/fotos')")
            db.version = 1
        }
    }

    @Test
    fun aServerSavedBeforeCopyOnServerSurvivesTheUpdateWithItOff() = runTest {
        val name = "migration-test.db"
        writeVersionOne(name)

        val database = PortusDatabaseFactory.create(context, name)
        try {
            val repository = RoomHostRepository(database.hostDao())
            val host = repository.getById(HostId("h1"))
            assertNotNull("the server is still there", host)
            assertEquals("nas", host!!.name)
            assertEquals(1_700_000_000_000L, host.lastConnectedAtEpochMillis)
            assertFalse("copies keep going through the phone", host.copyOnServer)
            assertEquals(1, RoomBookmarkRepository(database.bookmarkDao()).observeForHost(HostId("h1")).first().size)
        } finally {
            database.close()
            context.deleteDatabase(name)
        }
    }

    /** What goes back to an older version of the app finds: it can not read them, but they are still there for the newer one. */
    @Test
    fun goingBackToAnOlderAppDoesNotDeleteTheServers() {
        val name = "newer-test.db"
        writeVersionOne(name)
        val file = context.getDatabasePath(name)
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use { it.version = 99 }

        val database = PortusDatabaseFactory.create(context, name)
        assertThrows(IllegalStateException::class.java) { database.openHelper.writableDatabase }
        database.close()

        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("SELECT COUNT(*) FROM hosts", null).use { count ->
                count.moveToFirst()
                assertEquals(1, count.getInt(0))
            }
        }
        context.deleteDatabase(name)
    }
}
