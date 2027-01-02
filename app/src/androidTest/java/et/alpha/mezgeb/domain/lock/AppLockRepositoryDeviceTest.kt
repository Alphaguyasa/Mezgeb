package et.alpha.mezgeb.domain.lock

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.security.KeyStore
import java.time.Clock

/** The PIN with the real Android Keystore, which no test off the device has. */
@RunWith(AndroidJUnit4::class)
class AppLockRepositoryDeviceTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() = clean()

    @After
    fun tearDown() = clean()

    @Test
    fun aPinSurvivesARestart() = runBlocking {
        assertTrue(repository().setPin("4821"))

        val restarted = repository()
        assertTrue(restarted.isLockEnabled())
        assertEquals(UnlockResult.Unlocked, restarted.verify("4821"))
    }

    @Test
    fun aPhoneThatLostItsKeysStillOpensTheApp() = runBlocking {
        assertTrue(repository().setPin("4821"))
        // What some phones do when the screen lock is removed or the system updated.
        deleteMasterKey()

        val restarted = repository()
        assertFalse("a PIN nobody can check would lock the shop out", restarted.isLockEnabled())
        assertTrue(restarted.setPin("1379"))
        assertEquals(UnlockResult.Unlocked, repository().verify("1379"))
    }

    private fun repository() = AppLockRepository(
        context = context,
        clock = Clock.systemUTC(),
        uptime = object : DeviceUptime {
            override fun elapsedMillis() = 1_000L
            override fun bootCount() = 1
        },
        io = Dispatchers.IO,
    )

    private fun clean() {
        context.deleteSharedPreferences("mezgeb_lock")
        deleteMasterKey()
    }

    private fun deleteMasterKey() {
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            .deleteEntry("_androidx_security_master_key_")
    }
}
