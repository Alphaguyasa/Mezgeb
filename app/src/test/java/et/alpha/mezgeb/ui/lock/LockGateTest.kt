package et.alpha.mezgeb.ui.lock

import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The lock comes down while the system's file picker is open. The screen that asked for
 * the file, and the dialog it then shows, have to be there after the PIN.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LockGateTest {

    @get:Rule
    val compose = createComposeRule()

    private var isLocked by mutableStateOf(false)

    class SettingsLike : ViewModel() {
        var chosenFile by mutableStateOf<String?>(null)
    }

    @Before
    fun openTheApp() {
        compose.setContent {
            LockGate(isLocked = isLocked, lock = { Text("Enter your PIN") }) {
                val navController = rememberNavController()
                NavHost(navController, startDestination = "today") {
                    composable("today") {
                        Button(onClick = { navController.navigate("settings") }) { Text("Settings") }
                    }
                    composable("settings") {
                        val model = viewModel { SettingsLike() }
                        Button(onClick = { model.chosenFile = "shop.mzgb" }) { Text("Restore") }
                        model.chosenFile?.let { Text("Passphrase for $it") }
                    }
                }
            }
        }
    }

    @Test
    fun `after the PIN the app is where it was, with the dialog it had`() {
        compose.onNodeWithText("Settings").performClick()
        compose.onNodeWithText("Restore").performClick()
        compose.onNodeWithText("Passphrase for shop.mzgb").assertIsDisplayed()

        isLocked = true
        compose.onNodeWithText("Enter your PIN").assertIsDisplayed()

        isLocked = false
        compose.onNodeWithText("Passphrase for shop.mzgb").assertIsDisplayed()
    }

    @Test
    fun `nothing of the app is composed while it is locked`() {
        compose.onNodeWithText("Settings").performClick()
        compose.onNodeWithText("Restore").performClick()

        isLocked = true
        compose.onNodeWithText("Restore").assertDoesNotExist()
        compose.onNodeWithText("Passphrase for shop.mzgb").assertDoesNotExist()
    }
}
