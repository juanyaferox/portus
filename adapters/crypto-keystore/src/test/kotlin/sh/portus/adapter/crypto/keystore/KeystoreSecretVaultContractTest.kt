package sh.portus.adapter.crypto.keystore

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertNotEquals
import org.junit.Test
import sh.portus.domain.contract.SecretVaultContractSuite
import javax.crypto.KeyGenerator

class KeystoreSecretVaultContractTest {

    @Test
    fun keystoreSecretVaultSatisfiesContractSuiteAndEncryptsAtRest() = runTest {
        val keyGen = KeyGenerator.getInstance("AES").apply { init(256) }
        val key = keyGen.generateKey()

        val rawStorage = mutableMapOf<String, String>()
        val blobStore = object : SecretBlobStore {
            override fun put(key: String, encodedValue: String) {
                rawStorage[key] = encodedValue
            }

            override fun get(key: String): String? = rawStorage[key]

            override fun remove(key: String) {
                rawStorage.remove(key)
            }
        }

        val vault = KeystoreSecretVault(blobStore, AesGcmCipher({ key }, { error("a working key is never replaced") }))
        SecretVaultContractSuite.verifyAll(vault)

        // Verify stored blob is actually encrypted and not plaintext
        vault.store("check", "my-super-secret-linux-password")
        assertNotEquals("my-super-secret-linux-password", rawStorage["check"])
    }
}
