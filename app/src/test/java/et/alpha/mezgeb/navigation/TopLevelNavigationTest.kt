package et.alpha.mezgeb.navigation

import android.app.Application
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.ComposeNavigator
import androidx.navigation.compose.composable
import androidx.navigation.createGraph
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The bottom bar: every tab leads where it says, and back from any of them to Today. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class TopLevelNavigationTest {

    @Test
    fun `Today shows today after reconcile led to another tab`() {
        val nav = controller(start = MezgebDestination.Today)
        nav.navigate(MezgebDestination.Reconcile)
        nav.navigateToTopLevel(TopLevelDestination.LEDGER)
        assertTrue(nav.shows<MezgebDestination.Ledger>())

        nav.navigateToTopLevel(TopLevelDestination.TODAY)
        assertTrue(nav.shows<MezgebDestination.Today>())
    }

    @Test
    fun `back leads from any tab to Today, and from there out of the app`() {
        val nav = controller(start = MezgebDestination.Today)
        switchAround(nav)

        nav.popBackStack()
        assertTrue(nav.shows<MezgebDestination.Today>())
        assertFalse(nav.popBackStack())
    }

    /** The first launch starts at the explanation, which is gone once it is finished. */
    @Test
    fun `tabs do not pile up after onboarding`() {
        val nav = controller(start = MezgebDestination.Onboarding)
        nav.navigate(MezgebDestination.Today) {
            popUpTo(MezgebDestination.Onboarding) { inclusive = true }
        }
        switchAround(nav)

        nav.popBackStack()
        assertTrue(nav.shows<MezgebDestination.Today>())
        assertFalse(nav.popBackStack())
    }

    private fun switchAround(nav: NavHostController) {
        nav.navigateToTopLevel(TopLevelDestination.LEDGER)
        nav.navigateToTopLevel(TopLevelDestination.CUSTOMERS)
        nav.navigateToTopLevel(TopLevelDestination.TODAY)
        nav.navigateToTopLevel(TopLevelDestination.REPORTS)
        nav.navigateToTopLevel(TopLevelDestination.LEDGER)
        assertTrue(nav.shows<MezgebDestination.Ledger>())
    }

    private inline fun <reified T : Any> NavHostController.shows(): Boolean =
        currentDestination?.hasRoute<T>() == true

    private fun controller(start: MezgebDestination) =
        NavHostController(RuntimeEnvironment.getApplication()).apply {
            navigatorProvider.addNavigator(ComposeNavigator())
            graph = createGraph(startDestination = start) {
                composable<MezgebDestination.Onboarding> {}
                composable<MezgebDestination.Today> {}
                composable<MezgebDestination.Ledger> {}
                composable<MezgebDestination.Customers> {}
                composable<MezgebDestination.Reports> {}
                composable<MezgebDestination.Reconcile> {}
            }
        }
}
