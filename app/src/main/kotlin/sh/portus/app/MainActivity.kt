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
import android.view.View
import android.view.ViewTreeObserver
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StyleRes
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.content.IntentCompat
import androidx.core.net.toUri
import androidx.fragment.app.FragmentActivity
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import sh.portus.presentation.common.ThemeVariant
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

    private lateinit var authenticator: BiometricDeviceAuthenticator

    private var themeKnown = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        authenticator = BiometricDeviceAuthenticator(this)
        requestNotificationPermissionIfNeeded()
        if (savedInstanceState == null) handleShareIntent(intent)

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
                appVersion = version,
                onThemeChanged = { theme, isDark ->
                    val style = if (isDark) {
                        SystemBarStyle.dark(Color.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                    }
                    enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) splashScreen.setSplashScreenTheme(launchTheme(theme))
                    themeKnown = true
                },
            )
        }
        holdFirstFrameUntilThemeIsKnown()
    }

    /** The launch screen stays until the saved theme is read, so the wrong palette is never drawn first. */
    private fun holdFirstFrameUntilThemeIsKnown() {
        val content = findViewById<View>(android.R.id.content)
        content.viewTreeObserver.addOnPreDrawListener(
            object : ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    if (themeKnown) content.viewTreeObserver.removeOnPreDrawListener(this)
                    return themeKnown
                }
            },
        )
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShareIntent(intent)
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
}

/** What Android shows while the app starts the next time; it remembers it (from Android 12). */
@StyleRes
internal fun launchTheme(theme: ThemeVariant): Int = when (theme) {
    ThemeVariant.LIGHT -> R.style.Theme_Portus_Light
    ThemeVariant.SYSTEM -> R.style.Theme_Portus_Auto
    ThemeVariant.CARBON, ThemeVariant.SLATE, ThemeVariant.OLED -> R.style.Theme_Portus
}
