package sh.portus.app

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.fragment.app.FragmentActivity
import org.koin.android.ext.android.inject
import sh.portus.domain.port.inbound.ServeDocumentsUseCase
import sh.portus.ui.compose.common.AuthResult

/**
 * The app lock over the system's file picker: it only asks who is there and goes away. With a good
 * answer the picker looks at the servers again.
 */
class UnlockDocumentsActivity : FragmentActivity() {

    private val documents: ServeDocumentsUseCase by inject()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val authenticator = BiometricDeviceAuthenticator(this)
        // A phone with no screen lock left has nothing to ask: Portus drops its own lock too.
        if (!authenticator.isAvailable()) return leave(unlocked = true)
        authenticator.authenticate("Desbloquear Portus", "Confirma que eres tú") { leave(unlocked = it == AuthResult.Success) }
    }

    private fun leave(unlocked: Boolean) {
        if (unlocked) documents.unlock()
        setResult(if (unlocked) RESULT_OK else RESULT_CANCELED)
        finish()
    }

    companion object {
        fun intent(context: Context): PendingIntent =
            PendingIntent.getActivity(context, 3, Intent(context, UnlockDocumentsActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
    }
}
