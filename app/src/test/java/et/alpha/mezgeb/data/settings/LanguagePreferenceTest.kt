package et.alpha.mezgeb.data.settings

import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.util.Locale

/**
 * Android 8 to 12, where the app applies the language itself. The test runtime is API 34,
 * so the older version is simulated by setting SDK_INT.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LanguagePreferenceTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val languages = LanguagePreference(context)
    private val realSdk = Build.VERSION.SDK_INT
    private val phoneLocale = Locale.getDefault()

    @Before
    fun olderAndroid() {
        ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", Build.VERSION_CODES.S_V2)
    }

    @After
    fun restore() {
        ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", realSdk)
        Locale.setDefault(phoneLocale)
    }

    @Test
    fun `a chosen language applies to words and to dates`() {
        languages.set(AppLanguage.AMHARIC)

        val wrapped = context.inAppLanguage()

        assertEquals("am", wrapped.resources.configuration.locales[0].language)
        assertEquals("am", Locale.getDefault().language)
    }

    @Test
    fun `going back to the phone's language takes the dates back too`() {
        languages.set(AppLanguage.AMHARIC)
        languages.wrap(context)

        languages.set(AppLanguage.SYSTEM)
        val wrapped = languages.wrap(context)

        assertEquals(phoneLocale.language, wrapped.resources.configuration.locales[0].language)
        assertEquals(phoneLocale.language, Locale.getDefault().language)
    }
}
