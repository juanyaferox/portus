package sh.portus.adapter.prefs.datastore

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import sh.portus.domain.model.AccentColor
import sh.portus.domain.model.CellDensity
import sh.portus.domain.model.ConcurrentTransfers
import sh.portus.domain.model.GridColumns
import sh.portus.domain.model.LockGracePeriod
import sh.portus.domain.model.SortDirection
import sh.portus.domain.model.SortField
import sh.portus.domain.model.ThemeMode
import sh.portus.domain.model.ThumbnailKind
import sh.portus.domain.model.ThumbnailMode
import sh.portus.domain.model.UserPreferences
import sh.portus.domain.port.outbound.LastSessionStore
import sh.portus.domain.port.outbound.PreferencesRepository
import java.io.File
import java.io.IOException

object PortusDataStoreFactory {
    fun create(context: Context): DataStore<Preferences> =
        createStore { context.applicationContext.preferencesDataStoreFile("portus_grid_prefs") }

    fun createRepository(context: Context): PreferencesRepository =
        DataStorePreferencesRepository(create(context))

    /** Its own file: one DataStore per file, and the last session is no preference. */
    fun createLastSessionStore(context: Context): LastSessionStore =
        DataStoreLastSessionStore(
            createStore { context.applicationContext.preferencesDataStoreFile("portus_last_session") },
        )

    /** A damaged file is replaced by an empty one, so every setting starts over from its default. */
    internal fun createStore(produceFile: () -> File): DataStore<Preferences> =
        PreferenceDataStoreFactory.create(
            corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
            produceFile = produceFile,
        )
}

/** What is stored; a file that can not be read counts as empty, never as a crash. */
internal fun DataStore<Preferences>.readOrEmpty(): Flow<Preferences> =
    data.catch { if (it is IOException) emit(emptyPreferences()) else throw it }

/** Edits what is stored; when the file can not be written (no space left...) nothing changes. */
internal suspend fun DataStore<Preferences>.editIfWritable(transform: (MutablePreferences) -> Unit) {
    try {
        edit(transform)
    } catch (_: IOException) {
        // The settings on screen come from the file, so they keep showing what is really stored.
    }
}

/**
 * DataStore-backed [PreferencesRepository]. Unknown/legacy values fall back to defaults, so adding
 * new settings never breaks an existing install (keys are only ever added, never repurposed).
 */
class DataStorePreferencesRepository(
    private val dataStore: DataStore<Preferences>,
) : PreferencesRepository {

    override fun observePreferences(): Flow<UserPreferences> =
        dataStore.readOrEmpty().map { prefs -> prefs.toDomain() }.distinctUntilChanged()

    override suspend fun update(transform: (UserPreferences) -> UserPreferences) {
        dataStore.editIfWritable { mutable ->
            val next = transform(mutable.toDomain())
            mutable.write(next)
        }
    }

    private fun MutablePreferences.write(next: UserPreferences) {
        this[KEY_COLUMNS] = next.columns.value
        this[KEY_DOTFILES] = next.showDotfiles
        this[KEY_FOLDERS_FIRST] = next.foldersFirst
        this[KEY_SORT_FIELD] = next.sortField.name
        this[KEY_SORT_DIR] = next.sortDirection.name
        this[KEY_SHOW_SIZE] = next.showSize
        this[KEY_SHOW_PERMISSIONS] = next.showPermissions
        this[KEY_SHOW_BADGE] = next.showExtensionBadge
        this[KEY_SHOW_ITEM_INDEX] = next.showItemIndex
        this[KEY_CELL_DENSITY] = next.cellDensity.name
        this[KEY_THUMBNAILS] = next.thumbnailMode.name
        this[KEY_THUMBNAIL_KINDS] = next.thumbnailKinds.map { it.name }.toSet()
        this[KEY_HIDDEN_THUMBNAILS] = next.hiddenThumbnails
        this[KEY_THEME] = next.themeMode.name
        this[KEY_ACCENT] = next.accentColor.name
        this[KEY_IN_APP_PREVIEW] = next.inAppPreview
        this[KEY_MAX_CONCURRENT] = next.maxConcurrentTransfers.value
        this[KEY_AUTO_RETRY] = next.autoRetryTransfers
        this[KEY_APP_LOCK] = next.appLockEnabled
        this[KEY_APP_LOCK_GRACE] = next.appLockGrace.seconds
    }

    private fun Preferences.toDomain(): UserPreferences {
        val defaults = UserPreferences()
        return UserPreferences(
            columns = GridColumns.of(this[KEY_COLUMNS] ?: defaults.columns.value),
            showDotfiles = this[KEY_DOTFILES] ?: defaults.showDotfiles,
            foldersFirst = this[KEY_FOLDERS_FIRST] ?: defaults.foldersFirst,
            sortField = enumOrDefault(this[KEY_SORT_FIELD], defaults.sortField),
            sortDirection = enumOrDefault(this[KEY_SORT_DIR], defaults.sortDirection),
            showSize = this[KEY_SHOW_SIZE] ?: defaults.showSize,
            showPermissions = this[KEY_SHOW_PERMISSIONS] ?: defaults.showPermissions,
            showExtensionBadge = this[KEY_SHOW_BADGE] ?: defaults.showExtensionBadge,
            showItemIndex = this[KEY_SHOW_ITEM_INDEX] ?: defaults.showItemIndex,
            cellDensity = enumOrDefault(this[KEY_CELL_DENSITY], defaults.cellDensity),
            thumbnailMode = enumOrDefault(this[KEY_THUMBNAILS], defaults.thumbnailMode),
            // Absent means never chosen (every kind); an empty set means every kind turned off.
            thumbnailKinds = this[KEY_THUMBNAIL_KINDS]
                ?.mapNotNull { name -> ThumbnailKind.entries.firstOrNull { it.name == name } }?.toSet()
                ?: defaults.thumbnailKinds,
            hiddenThumbnails = this[KEY_HIDDEN_THUMBNAILS] ?: defaults.hiddenThumbnails,
            themeMode = enumOrDefault(this[KEY_THEME], defaults.themeMode),
            accentColor = enumOrDefault(this[KEY_ACCENT], defaults.accentColor),
            inAppPreview = this[KEY_IN_APP_PREVIEW] ?: defaults.inAppPreview,
            maxConcurrentTransfers = ConcurrentTransfers.of(this[KEY_MAX_CONCURRENT] ?: defaults.maxConcurrentTransfers.value),
            autoRetryTransfers = this[KEY_AUTO_RETRY] ?: defaults.autoRetryTransfers,
            appLockEnabled = this[KEY_APP_LOCK] ?: defaults.appLockEnabled,
            appLockGrace = LockGracePeriod.of(this[KEY_APP_LOCK_GRACE] ?: defaults.appLockGrace.seconds),
        )
    }

    private inline fun <reified E : Enum<E>> enumOrDefault(raw: String?, default: E): E =
        raw?.let { name -> enumValues<E>().firstOrNull { it.name == name } } ?: default

    companion object {
        private val KEY_COLUMNS = intPreferencesKey("grid_columns")
        private val KEY_DOTFILES = booleanPreferencesKey("show_dotfiles")
        private val KEY_FOLDERS_FIRST = booleanPreferencesKey("folders_first")
        private val KEY_SORT_FIELD = stringPreferencesKey("sort_field")
        private val KEY_SORT_DIR = stringPreferencesKey("sort_direction")
        private val KEY_SHOW_SIZE = booleanPreferencesKey("show_size")
        private val KEY_SHOW_PERMISSIONS = booleanPreferencesKey("show_permissions")
        private val KEY_SHOW_BADGE = booleanPreferencesKey("show_extension_badge")
        private val KEY_SHOW_ITEM_INDEX = booleanPreferencesKey("show_item_index")
        private val KEY_CELL_DENSITY = stringPreferencesKey("cell_density")
        private val KEY_THUMBNAILS = stringPreferencesKey("thumbnail_mode")
        private val KEY_THUMBNAIL_KINDS = stringSetPreferencesKey("thumbnail_kinds")
        private val KEY_HIDDEN_THUMBNAILS = stringSetPreferencesKey("hidden_thumbnails")
        private val KEY_THEME = stringPreferencesKey("theme_mode")
        private val KEY_ACCENT = stringPreferencesKey("accent_color")
        private val KEY_IN_APP_PREVIEW = booleanPreferencesKey("in_app_preview")
        private val KEY_MAX_CONCURRENT = intPreferencesKey("max_concurrent_transfers")
        private val KEY_AUTO_RETRY = booleanPreferencesKey("auto_retry_transfers")
        private val KEY_APP_LOCK = booleanPreferencesKey("app_lock_enabled")
        private val KEY_APP_LOCK_GRACE = intPreferencesKey("app_lock_grace_seconds")
    }
}
