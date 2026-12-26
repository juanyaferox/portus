package sh.portus.adapter.sftp.jsch

import com.jcraft.jsch.JSch
import com.jcraft.jsch.KeyPair
import java.io.ByteArrayOutputStream
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import sh.portus.domain.model.OfferedKey

/** The marks the form goes by are the ones of the keys the SSH library writes and reads. */
class OfferedKeyTest {

    private fun written(write: (ByteArrayOutputStream) -> Unit): String = ByteArrayOutputStream().also(write).toString("UTF-8")

    @Test
    fun `Every key the engine can read is taken as private, and its public half as public`() {
        for ((type, size) in listOf(KeyPair.RSA to 2048, KeyPair.ECDSA to 256)) {
            val pair = KeyPair.genKeyPair(JSch(), type, size)
            val privates = listOf(
                written { pair.writePrivateKey(it) },
                written { pair.writePrivateKey(it, "phrase".toByteArray()) },
                written { pair.writeOpenSSHv1PrivateKey(it, null) },
            )
            privates.forEach { assertEquals(OfferedKey.Private(it), OfferedKey.of(it)) }
            assertEquals(OfferedKey.Public, OfferedKey.of(written { pair.writePublicKey(it, "ana@nas") }))
            assertEquals(OfferedKey.Public, OfferedKey.of(written { pair.writeSECSHPublicKey(it, "ana@nas") }))
        }
    }
}
