package sh.portus.adapter.crypto.keystore

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.FailureReason
import sh.portus.domain.model.SftpError
import java.security.InvalidKeyException
import java.security.KeyStoreException
import java.security.ProviderException
import java.security.UnrecoverableKeyException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/** What the phone's Keystore does after an OS update or a restore: fail, or come back without its key. */
class KeystoreFailureTest {

    private class MemoryBlobStore : SecretBlobStore {
        val blobs = mutableMapOf<String, String>()
        override fun put(key: String, encodedValue: String) {
            blobs[key] = encodedValue
        }

        override fun get(key: String): String? = blobs[key]
        override fun remove(key: String) {
            blobs.remove(key)
        }
    }

    private fun newKey(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    private val blobs = MemoryBlobStore()

    @Test
    fun aFailingKeystoreIsAnErrorAndLosesNothingSaved() = runTest {
        val key = newKey()
        var failure: Exception? = null
        val vault = KeystoreSecretVault(blobs, AesGcmCipher({ failure?.let { throw it } ?: key }, ::newKey))
        vault.store("saved", "before")

        listOf(KeyStoreException("busy"), ProviderException("daemon gone")).forEach {
            failure = it
            assertEquals(
                DomainResult.err(SftpError.Failed(FailureReason.SECRET_NOT_STORED)),
                vault.store("saved", "after"),
            )
        }

        failure = null
        assertEquals("before", vault.retrieve("saved"))
    }

    @Test
    fun anUnusableKeyIsReplacedSoNewSecretsAreSavedAndOldOnesReadAsMissing() = runTest {
        listOf(UnrecoverableKeyException("invalidated"), InvalidKeyException("blob rejected")).forEach { failure ->
            var key: SecretKey? = newKey()
            val vault = KeystoreSecretVault(
                blobs,
                AesGcmCipher({ key ?: throw failure }, { newKey().also { key = it } }),
            )
            vault.store("old", "lost with its key")

            key = null
            assertEquals(DomainResult.ok(Unit), vault.store("new", "typed again"))

            assertEquals("typed again", vault.retrieve("new"))
            assertNull(vault.retrieve("old"))
        }
    }

    @Test
    fun aKeyThatCanNotBeReplacedEitherIsAnError() = runTest {
        val vault = KeystoreSecretVault(
            blobs,
            AesGcmCipher({ throw UnrecoverableKeyException("gone") }, { throw ProviderException("no new key") }),
        )
        assertEquals(DomainResult.err(SftpError.Failed(FailureReason.SECRET_NOT_STORED)), vault.store("a", "b"))
    }
}
