package et.alpha.mezgeb

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dagger.hilt.android.AndroidEntryPoint
import et.alpha.mezgeb.data.demo.DemoModeStore
import et.alpha.mezgeb.data.local.vault.LedgerVault
import et.alpha.mezgeb.data.settings.LanguagePreference
import et.alpha.mezgeb.designsystem.MezgebTheme
import et.alpha.mezgeb.designsystem.component.LocalDemoMode
import et.alpha.mezgeb.domain.lock.AppLockState
import et.alpha.mezgeb.navigation.LaunchRequest
import et.alpha.mezgeb.navigation.MezgebDestination
import et.alpha.mezgeb.navigation.MezgebNavHost
import et.alpha.mezgeb.ui.common.UnreadableLedgerDialog
import et.alpha.mezgeb.ui.lock.LockGate
import et.alpha.mezgeb.ui.lock.LockRoute
import javax.inject.Inject

/**
 * The app's only Activity. Everything else is a Compose destination inside
 * [MezgebNavHost].
 *
 * A [FragmentActivity] rather than a bare `ComponentActivity`, because
 * `BiometricPrompt` hosts itself in a fragment and will not attach to anything else.
 * The single-activity design is otherwise untouched.
 */
@AndroidEntryPoint
class MainActivity : FragmentActivity() {

    private val viewModel: MainViewModel by viewModels()

    @Inject lateinit var lockState: AppLockState

    @Inject lateinit var demoMode: DemoModeStore

    @Inject lateinit var vault: LedgerVault

    /**
     * A screen asked for by the launching intent (the reconcile reminder), waiting to
     * be opened. It waits through the lock screen and is cleared once handled.
     */
    private var launchRequest by mutableStateOf<MezgebDestination?>(null)

    /**
     * Applies the language override before any resource is resolved.
     *
     * [LanguagePreference] is constructed here rather than injected because this runs
     * before `super.onCreate`, which is where Hilt performs field injection. It holds a
     * Context and a SharedPreferences file and nothing else, so a second instance is
     * not a second source of truth.
     */
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LanguagePreference(newBase).wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // After a rotation or a process restore the activity still holds the old intent.
        // It has been acted on already, unless it was still waiting behind the lock.
        if (savedInstanceState?.getBoolean(STATE_LAUNCH_PENDING) != false) {
            launchRequest = LaunchRequest.destinationFor(intent)
        }

        // FLAG_SECURE for the whole window rather than per screen.
        //
        // 03-ARCHITECTURE.md section 8 asks for it on every screen showing amounts,
        // which in a single-activity app where every screen shows amounts is the same
        // set. Setting it once cannot be defeated by a navigation race, and there is no
        // moment during a transition where a screenshot would succeed. It also blocks
        // the recents-screen thumbnail, which is where a ledger is most likely to be
        // read over someone's shoulder.
        window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE,
        )

        enableEdgeToEdge()
        setContent {
            MezgebTheme {
                val state by viewModel.state.collectAsStateWithLifecycle()
                val isLocked by lockState.isLocked.collectAsStateWithLifecycle()
                val ledgerUnreadable by vault.unreadable.collectAsStateWithLifecycle()

                // Read once, here. The flag cannot change while the process lives —
                // switching demo mode restarts the app precisely because the database
                // singleton is chosen from it at startup.
                CompositionLocalProvider(LocalDemoMode provides demoMode.isEnabled()) {
                    LockGate(isLocked = isLocked, lock = { LockRoute() }) {
                        // Nothing is drawn until the start destination is known — one
                        // DataStore read. Showing Today first and swapping it for
                        // onboarding would be a visible flicker on exactly the launch
                        // that matters most.
                        if (state.isResolved) {
                            MezgebNavHost(
                                startDestination = state.startDestination,
                                launchRequest = launchRequest,
                                onLaunchRequestHandled = { launchRequest = null },
                            )
                            if (ledgerUnreadable) {
                                UnreadableLedgerDialog(onDismiss = vault::acknowledgeUnreadable)
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_LAUNCH_PENDING, launchRequest != null)
    }

    /** The app was already running when the reminder was tapped. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        LaunchRequest.destinationFor(intent)?.let { launchRequest = it }
    }

    /**
     * The timeout is measured from here, not from a Compose lifecycle observer: the
     * question is whether the *app* left the foreground, and a composable that has been
     * disposed cannot answer it. A stop caused by rotation or a language change is not
     * the app leaving the foreground, so it is passed on as such.
     */
    override fun onStop() {
        super.onStop()
        lockState.onBackgrounded(changingConfigurations = isChangingConfigurations)
    }

    override fun onStart() {
        super.onStart()
        lockState.onForegrounded()
    }

    private companion object {
        const val STATE_LAUNCH_PENDING = "launch_request_pending"
    }
}
