package sh.portus.app

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.content.IntentCompat
import androidx.core.net.toUri
import androidx.fragment.app.FragmentActivity
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import sh.portus.domain.model.HostId
import sh.portus.ui.compose.PortusAppRoot
import sh.portus.ui.compose.common.PlatformActions
import java.io.File

/**
 * Single Activity host. Besides the Compose root it:
 * - receives files from other apps' share sheet (ACTION_SEND / ACTION_SEND_MULTIPLE),
 * - provides the biometric authenticator for the optional app lock,
 * - opens / shares local files with other apps through FileProvider or MediaStore URIs.
 */
class MainActivity : FragmentActivity(), PlatformActions {

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { _ -> }

    /** Each share is delivered exactly once to the UI (no replay after recomposition). */
    private val incomingShares = Channel<List<String>>(Channel.BUFFERED)
    private val incomingSharesFlow = incomingShares.receiveAsFlow()

    /** Dynamic/pinned launcher shortcut selections delivered after launch (onNewIntent). */
    private val incomingHostShortcuts = Channel<String>(Channel.BUFFERED)
    private val incomingHostShortcutsFlow = incomingHostShortcuts.receiveAsFlow()

    private lateinit var authenticator: BiometricDeviceAuthenticator

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        authenticator = BiometricDeviceAuthenticator(this)
        requestNotificationPermissionIfNeeded()
        val initialShortcutHostId = if (savedInstanceState == null) {
            handleShareIntent(intent)
            extractShortcutHostId(intent)
        } else {
            null
        }

        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        val version = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: ""
        setContent {
            PortusAppRoot(
                platform = this,
                deviceAuthenticator = authenticator,
                incomingShares = incomingSharesFlow,
                initialShortcutHostId = initialShortcutHostId,
                incomingHostShortcuts = incomingHostShortcutsFlow,
                appVersion = version,
                onDarkThemeChanged = { isDark ->
                    val style = if (isDark) {
                        SystemBarStyle.dark(Color.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                    }
                    enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
                },
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShareIntent(intent)
        extractShortcutHostId(intent)?.let { incomingHostShortcuts.trySend(it) }
    }

    private fun extractShortcutHostId(intent: Intent?): String? {
        if (intent?.action != ACTION_OPEN_HOST) return null
        return intent.getStringExtra(EXTRA_HOST_ID)?.takeIf { it.isNotBlank() }
    }

    private fun handleShareIntent(intent: Intent?) {
        val refs = extractSharedUris(intent ?: return)
        if (refs.isNotEmpty()) incomingShares.trySend(refs)
    }

    private fun extractSharedUris(intent: Intent): List<String> {
        val fromExtras = when (intent.action) {
            Intent.ACTION_SEND -> listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
            Intent.ACTION_SEND_MULTIPLE ->
                IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
            else -> return emptyList()
        }
        val uris = fromExtras.ifEmpty {
            val clip = intent.clipData ?: return emptyList()
            (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri }
        }
        return uris.map { it.toString() }.distinct()
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val granted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    // ---------------------------------------------------------------------------- PlatformActions

    private fun uriFor(absolutePath: String): Uri? =
        if (absolutePath.startsWith("content://")) {
            absolutePath.toUri()
        } else {
            val file = File(absolutePath)
            if (!file.exists()) {
                null
            } else {
                runCatching { FileProvider.getUriForFile(this, "$packageName.fileprovider", file) }.getOrNull()
            }
        }

    override fun openLocalFile(absolutePath: String, fileName: String, mimeType: String): Boolean {
        val uri = uriFor(absolutePath) ?: return false
        val view = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mimeType)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return try {
            startActivity(view)
            true
        } catch (_: ActivityNotFoundException) {
            val anyApp = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "*/*")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            runCatching { startActivity(Intent.createChooser(anyApp, "Abrir $fileName")) }.isSuccess
        } catch (_: RuntimeException) {
            false
        }
    }

    override fun shareLocalFile(absolutePath: String, fileName: String, mimeType: String): Boolean {
        val uri = uriFor(absolutePath) ?: return false
        val send = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri(fileName, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return runCatching { startActivity(Intent.createChooser(send, "Compartir $fileName")) }.isSuccess
    }

    override fun copyToClipboard(label: String, text: String) {
        val clipboard = getSystemService(ClipboardManager::class.java) ?: return
        clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
    }

    override fun setSecureRecents(enabled: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            setRecentsScreenshotEnabled(!enabled)
        }
    }

    override fun exitApp() {
        finish()
    }

    companion object {
        const val ACTION_OPEN_HOST: String = "sh.portus.action.OPEN_HOST"
        const val EXTRA_HOST_ID: String = "sh.portus.extra.HOST_ID"

        fun openHostIntent(context: android.content.Context, hostId: HostId): Intent =
            Intent(context, MainActivity::class.java).apply {
                action = ACTION_OPEN_HOST
                putExtra(EXTRA_HOST_ID, hostId.value)
                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
    }
}
