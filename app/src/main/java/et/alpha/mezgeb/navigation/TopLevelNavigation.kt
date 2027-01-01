package et.alpha.mezgeb.navigation

import androidx.navigation.NavHostController

/**
 * Single-instance tab switching: pop back to Today, keep each tab's own state, and never
 * stack duplicate copies of a tab.
 *
 * To Today itself and not to the graph's start: on the first launch that is Onboarding,
 * which is gone by the time there are tabs, and popping to a screen that is not there pops
 * nothing.
 *
 * Today is never closed, so its own tab only goes back down to it. `navigate` with
 * `restoreState` would bring back what had been opened over it, such as Reconcile.
 */
internal fun NavHostController.navigateToTopLevel(destination: TopLevelDestination) {
    if (destination == TopLevelDestination.TODAY) {
        popBackStack<MezgebDestination.Today>(inclusive = false, saveState = true)
        return
    }
    navigate(destination.route) {
        popUpTo<MezgebDestination.Today> { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}
