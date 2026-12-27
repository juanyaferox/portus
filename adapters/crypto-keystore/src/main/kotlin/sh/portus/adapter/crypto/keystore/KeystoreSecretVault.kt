package sh.portus.adapter.crypto.keystore

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.FailureReason
import sh.portus.domain.model.SftpError
import sh.portus.domain.port.outbound.SecretVault
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.InvalidKeyException
import java.security.KeyStore
import java.security.UnrecoverableKeyException
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

interface SecretCipher {
    fun encrypt(plainText: ByteArray): ByteArray
    fun decrypt(cipherBlob: ByteArray): ByteArray
}

interface SecretBlobStore {
    fun put(key: String, encodedValue: String)
    fun get(key: String): String?
    fun remove(key: String)
}

/**
 * AES-GCM with the key of [keyProvider]. A key the Keystore holds but can no longer use (after an OS
 * update or a restore) is swapped for a new one with [replaceKey], so secrets can be saved again.
 * Any other failure leaves the key alone: it may pass, and that key still reads what is saved.
 */
class AesGcmCipher(
    private val keyProvider: () -> SecretKey,
    private val replaceKey: () -> SecretKey,
) : SecretCipher {
    override fun encrypt(plainText: ByteArray): ByteArray =
        try {
            encrypt(plainText, keyProvider())
        } catch (_: UnrecoverableKeyException) {
            encrypt(plainText, replaceKey())
        } catch (_: InvalidKeyException) {
            encrypt(plainText, replaceKey())
        }

    private fun encrypt(plainText: ByteArray, key: SecretKey): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val iv = cipher.iv
        val encrypted = cipher.doFinal(plainText)
        return ByteBuffer.allocate(4 + iv.size + encrypted.size)
            .putInt(iv.size)
            .put(iv)
            .put(encrypted)
            .array()
    }

    override fun decrypt(cipherBlob: ByteArray): ByteArray {
        val buffer = ByteBuffer.wrap(cipherBlob)
        val ivSize = buffer.int
        require(ivSize in 12..16) { "Invalid GCM IV length: $ivSize" }
        val iv = ByteArray(ivSize)
        buffer.get(iv)
        val cipherText = ByteArray(buffer.remaining())
        buffer.get(cipherText)

        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, keyProvider(), GCMParameterSpec(GCM_TAG_BITS, iv))
        return cipher.doFinal(cipherText)
    }

    companion object {
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_BITS = 128
    }
}

class AndroidKeystoreKeyProvider(
    private val keyAlias: String = "sh.portus.secret_vault.aes256",
) {
    fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(keyAlias, null) as? SecretKey
        return existing ?: createKey()
    }

    /** Takes the place of the current key, if there is one: what that one encrypted reads as missing. */
    fun createKey(): SecretKey {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            keyAlias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    }
}

class SharedPrefsSecretBlobStore(context: Context) : SecretBlobStore {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** On disk before it returns: the server that points to this secret is saved right after. */
    override fun put(key: String, encodedValue: String) {
        if (!prefs.edit().putString(key, encodedValue).commit()) throw IOException("Secret not written")
    }

    override fun get(key: String): String? = prefs.getString(key, null)

    override fun remove(key: String) {
        prefs.edit().remove(key).apply()
    }

    companion object {
        private const val PREFS_NAME = "portus_encrypted_vault"
    }
}

class KeystoreSecretVault(
    private val blobStore: SecretBlobStore,
    private val cipher: SecretCipher,
) : SecretVault {

    constructor(context: Context) : this(
        blobStore = SharedPrefsSecretBlobStore(context),
        cipher = AndroidKeystoreKeyProvider().let { AesGcmCipher(it::getOrCreateKey, it::createKey) },
    )

    override suspend fun store(secretId: String, secretValue: String) = withContext(Dispatchers.IO) {
        runCatching {
            val encrypted = cipher.encrypt(secretValue.toByteArray(StandardCharsets.UTF_8))
            val encoded = Base64.getEncoder().encodeToString(encrypted)
            blobStore.put(secretId, encoded)
        }.fold(
            onSuccess = { DomainResult.ok(Unit) },
            onFailure = { DomainResult.err(SftpError.Failed(FailureReason.SECRET_NOT_STORED)) },
        )
    }

    override suspend fun retrieve(secretId: String): String? = withContext(Dispatchers.IO) {
        val encoded = blobStore.get(secretId) ?: return@withContext null
        runCatching {
            val raw = Base64.getDecoder().decode(encoded)
            String(cipher.decrypt(raw), StandardCharsets.UTF_8)
        }.getOrNull()
    }

    override suspend fun delete(secretId: String) = withContext(Dispatchers.IO) {
        blobStore.remove(secretId)
    }
}
