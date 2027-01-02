package et.alpha.mezgeb.data.local.vault

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import java.io.File
import java.io.FileOutputStream
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The key is gone for good, as opposed to out of reach for a moment.
 *
 * The difference decides what happens to a shop's ledger. A Keystore that is busy just
 * after a restart will answer later, and the right response is to fail and try again.
 * Only this exception says that waiting will not help.
 */
class KeyLostException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** The 256-bit key the ledger file is encrypted with. */
class LedgerSecret(private val bytes: ByteArray) {

    init {
        require(bytes.size == SIZE) { "a ledger key is $SIZE bytes, was ${bytes.size}" }
    }

    /**
     * The form SQLCipher reads as a raw key rather than as a passphrase.
     *
     * A passphrase is stretched with 256,000 rounds of hashing on every connection,
     * which is what a password needs and a random key does not. On a cheap phone it
     * would add most of a second to each one Room opens.
     */
    fun asPassword(): String = "x'" + bytes.joinToString("") { "%02x".format(it) } + "'"

    fun toByteArray(): ByteArray = bytes.copyOf()

    override fun equals(other: Any?): Boolean =
        other is LedgerSecret && bytes.contentEquals(other.bytes)

    override fun hashCode(): Int = bytes.contentHashCode()

    /** Never the key, wherever this ends up printed. */
    override fun toString(): String = "LedgerSecret"

    companion object {
        const val SIZE = 32

        fun random(): LedgerSecret = LedgerSecret(ByteArray(SIZE).also(SecureRandom()::nextBytes))
    }
}

/** Seals the ledger's key with one that cannot leave the phone. */
interface KeyWrapper {
    fun wrap(plain: ByteArray): ByteArray

    /** @throws KeyLostException when no later attempt can succeed either. */
    fun unwrap(wrapped: ByteArray): ByteArray
}

/**
 * [KeyWrapper] on the Android Keystore: AES-256-GCM, generated in the Keystore and never
 * readable by the app.
 *
 * Not tied to the screen lock or to a fingerprint. Payments are captured while the
 * phone is in a pocket, so the ledger has to open without anyone there, and a key tied
 * to the lock is destroyed when the owner changes it.
 */
class KeystoreKeyWrapper internal constructor(
    private val alias: String,
    private val keystore: KeystoreAccess,
) : KeyWrapper {

    constructor(alias: String) : this(alias, KeystoreAccess())

    override fun wrap(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        // Only ever for a new secret, so a key that cannot be read has nothing left to
        // open, and making a new one in its place loses nothing.
        val key = runCatching { existingKey() }.getOrNull() ?: generateKey()
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val iv = cipher.iv
        return byteArrayOf(iv.size.toByte()) + iv + cipher.doFinal(plain)
    }

    override fun unwrap(wrapped: ByteArray): ByteArray = keystore.open { unwrapOnce(wrapped) }

    private fun unwrapOnce(wrapped: ByteArray): ByteArray {
        val key = existingKey() ?: throw KeyLostException("no key in the Keystore")
        val ivSize = wrapped.firstOrNull()?.toInt() ?: 0
        if (ivSize !in IV_SIZES || wrapped.size <= 1 + ivSize) {
            throw KeyLostException("the wrapped key is damaged")
        }
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, wrapped, 1, ivSize))
            cipher.doFinal(wrapped, 1 + ivSize, wrapped.size - 1 - ivSize)
        } catch (e: KeyPermanentlyInvalidatedException) {
            throw KeyLostException("the Keystore dropped the key", e)
        } catch (e: AEADBadTagException) {
            throw KeyLostException("the wrapped key belongs to another Keystore key", e)
        }
    }

    private fun existingKey(): SecretKey? {
        val store = KeyStore.getInstance(PROVIDER).apply { load(null) }
        return store.getKey(alias, null) as? SecretKey
    }

    private fun generateKey(): SecretKey {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
        generator.init(
            KeyGenParameterSpec.Builder(
                alias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setKeySize(256)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build(),
        )
        return generator.generateKey()
    }

    private companion object {
        const val PROVIDER = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val TAG_BITS = 128
        val IV_SIZES = 12..16
    }
}

/**
 * The ledger's key on disk, wrapped.
 *
 * A file of its own rather than a preference: preferences are written behind the
 * caller's back, and a ledger encrypted with a key that never reached the disk is a
 * ledger nobody can open again.
 */
class LedgerKey(private val file: File, private val wrapper: KeyWrapper) {

    /**
     * The stored key, or null when none was ever stored.
     *
     * @throws KeyLostException when there is one and it can never be read again.
     */
    fun read(): LedgerSecret? {
        if (!file.isFile) return null
        val plain = wrapper.unwrap(file.readBytes())
        if (plain.size != LedgerSecret.SIZE) throw KeyLostException("the key has the wrong length")
        return LedgerSecret(plain)
    }

    /**
     * Makes a new key, stores it, and returns it as **read back from the disk**, so
     * that nothing is ever encrypted with a key that could not be read again.
     *
     * A key file already there is one that could not be read. It is moved aside, like
     * the ledger it belonged to.
     */
    fun create(): LedgerSecret {
        val secret = LedgerSecret.random()
        file.parentFile?.mkdirs()
        val temp = File(file.path + ".tmp")
        FileOutputStream(temp).use { out ->
            out.write(wrapper.wrap(secret.toByteArray()))
            out.fd.sync()
        }
        if (file.exists()) file.renameTo(File(file.path + ".unreadable"))
        check(temp.renameTo(file)) { "the ledger key could not be stored" }
        syncDirectory(file.parentFile)

        val stored = read()
        check(stored == secret) { "the stored ledger key does not read back" }
        return secret
    }
}
