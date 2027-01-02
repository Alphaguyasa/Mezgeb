package et.alpha.mezgeb.data.local.vault

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator

/**
 * Opens what the Android Keystore sealed, and tells a busy Keystore from a lost key.
 *
 * The Keystore rarely says which of the two it is. It is a service of its own that fails
 * now and then while busy, mostly just after a restart; and some phones drop an app's
 * keys, or can no longer read them, after the screen lock was removed or the system was
 * updated. Both arrive as the same few exceptions. Taken for busy, a lost key closes the
 * app at every start, for good; taken for lost, a busy one costs the shop its ledger.
 *
 * So: ask a few times, then ask the Keystore to make and use a new key. If it cannot do
 * that either, nothing is known and the failure is passed on. If it can, one last try
 * (it may have recovered only just now), and then the key is gone.
 */
internal class KeystoreAccess(
    private val keystoreWorks: () -> Boolean = ::canMakeAndUseAKey,
    private val pause: (Long) -> Unit = Thread::sleep,
) {

    /** @throws KeyLostException when no later attempt can succeed either. */
    fun <T> open(attempt: () -> T): T {
        for (millis in PAUSES_MILLIS) {
            try {
                return attempt()
            } catch (e: KeyLostException) {
                throw e
            } catch (_: Exception) {
                pause(millis)
            }
        }
        return try {
            attempt()
        } catch (e: KeyLostException) {
            throw e
        } catch (e: Exception) {
            if (!keystoreWorks()) throw e
            lastTry(attempt)
        }
    }

    private fun <T> lastTry(attempt: () -> T): T = try {
        attempt()
    } catch (e: KeyLostException) {
        throw e
    } catch (e: Exception) {
        throw KeyLostException("the Keystore works, but not with this key", e)
    }

    private companion object {
        /** Under a second in all: the first screen may be waiting for this. */
        val PAUSES_MILLIS = longArrayOf(100, 300, 500)
    }
}

private const val PROVIDER = "AndroidKeyStore"
private const val PROBE_ALIAS = "mezgeb_probe"

private fun canMakeAndUseAKey(): Boolean = runCatching {
    val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
    generator.init(
        KeyGenParameterSpec.Builder(PROBE_ALIAS, KeyProperties.PURPOSE_ENCRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .build(),
    )
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.ENCRYPT_MODE, generator.generateKey())
    cipher.doFinal(ByteArray(1))
    deleteKeystoreKey(PROBE_ALIAS)
}.isSuccess

internal fun deleteKeystoreKey(alias: String) =
    KeyStore.getInstance(PROVIDER).apply { load(null) }.deleteEntry(alias)
