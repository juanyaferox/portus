package sh.portus.adapter.prefs.datastore

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import sh.portus.domain.model.HostId
import sh.portus.domain.model.LastSession
import sh.portus.domain.model.LastSessionState
import sh.portus.domain.model.RemotePath
import sh.portus.domain.port.outbound.LastSessionStore

/**
 * DataStore-backed [LastSessionStore], in a file of its own. What is read is parsed here once: a
 * record missing a part, or with a state this version does not know, is no last session.
 */
class DataStoreLastSessionStore(
    private val dataStore: DataStore<Preferences>,
) : LastSessionStore {

    override fun observe(): Flow<LastSession?> =
        dataStore.readOrEmpty().map { it.toLastSession() }.distinctUntilChanged()

    override suspend fun update(transform: (LastSession?) -> LastSession?) {
        dataStore.editIfWritable { mutable -> mutable.write(transform(mutable.toLastSession())) }
    }

    override suspend fun lastPathOf(hostId: HostId): RemotePath? {
        return dataStore.readOrEmpty().first()[pathKey(hostId)]?.let(RemotePath::of)
    }

    override suspend fun recordPath(hostId: HostId, path: RemotePath) {
        dataStore.editIfWritable { mutable -> mutable[pathKey(hostId)] = path.value }
    }

    override suspend fun keepPathsOf(saved: Set<HostId>) {
        val keep = saved.map(::pathKey).toSet()
        dataStore.editIfWritable { mutable ->
            mutable.asMap().keys.filter { it.name.startsWith(PATH_PREFIX) && it !in keep }.forEach { mutable.remove(it) }
        }
    }

    private fun Preferences.toLastSession(): LastSession? {
        val hostId = this[KEY_HOST_ID] ?: return null
        val state = LastSessionState.entries.firstOrNull { it.name == this[KEY_STATE] } ?: return null
        return LastSession(HostId(hostId), state)
    }

    private fun MutablePreferences.write(session: LastSession?) {
        if (session == null) {
            remove(KEY_HOST_ID)
            remove(KEY_STATE)
        } else {
            this[KEY_HOST_ID] = session.hostId.value
            this[KEY_STATE] = session.state.name
        }
    }

    private companion object {
        val KEY_HOST_ID = stringPreferencesKey("host_id")
        val KEY_STATE = stringPreferencesKey("state")
        const val PATH_PREFIX = "last_path_"
        fun pathKey(hostId: HostId) = stringPreferencesKey(PATH_PREFIX + hostId.value)
    }
}
