package sh.portus.adapter.crypto.keystore

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import sh.portus.domain.port.outbound.SecretVault
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.KeyStore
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

class AesGcmCipher(
    private val keyProvider: () -> SecretKey,
) : SecretCipher {
    override fun encrypt(plainText: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, keyProvider())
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
        if (existing != null) return existing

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

    override fun put(key: String, encodedValue: String) {
        prefs.edit().putString(key, encodedValue).apply()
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
        cipher = AesGcmCipher(AndroidKeystoreKeyProvider()::getOrCreateKey),
    )

    override suspend fun store(secretId: String, secretValue: String) = withContext(Dispatchers.IO) {
        val encrypted = cipher.encrypt(secretValue.toByteArray(StandardCharsets.UTF_8))
        val encoded = Base64.getEncoder().encodeToString(encrypted)
        blobStore.put(secretId, encoded)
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
