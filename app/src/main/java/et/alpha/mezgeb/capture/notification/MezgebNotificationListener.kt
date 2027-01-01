package et.alpha.mezgeb.capture.notification

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import dagger.hilt.android.AndroidEntryPoint
import et.alpha.mezgeb.capture.MessageSink
import et.alpha.mezgeb.data.settings.SettingsRepository
import et.alpha.mezgeb.di.ApplicationScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Reads payment notifications. The one capture path that both flavors share.
 *
 * Why a notification listener and not an SMS receiver: Google Play treats SMS read
 * permissions as restricted, and finance tracking is not an approved exception, so
 * an app that declares them is removed. The notification carries the same text, the
 * access is explicit and revocable, and it is not a Play-restricted permission. See
 * 03-ARCHITECTURE.md section 1.
 *
 * The callback contract is the important part of this class. `onNotificationPosted`
 * runs on the main thread of a system-bound service: it decides cheaply whether the
 * notification is interesting, copies the strings it needs out of the extras,
 * and hands off. Nothing is parsed and no database is touched before it returns.
 */
@AndroidEntryPoint
class MezgebNotificationListener : NotificationListenerService() {

    /** The real ledger, also while the demo is shown; see `LiveCapture`. */
    @Inject lateinit var ledger: MessageSink

    @Inject lateinit var filters: NotificationSourceFilterProvider

    @Inject lateinit var settings: SettingsRepository

    @Inject lateinit var access: CaptureAccess

    /**
     * Application-scoped rather than service-scoped on purpose. The system unbinds
     * this service aggressively; work already handed off must finish and write its
     * row rather than be cancelled halfway through inserting a payment.
     */
    @Inject @ApplicationScope lateinit var scope: CoroutineScope

    override fun onListenerConnected() {
        super.onListenerConnected()
        filters.refresh()
        scope.launch { settings.recordAccessLost(null) }
        // Payments that arrived while nothing was listening (the phone was restarting,
        // or its battery manager had stopped this service) are not posted again, but
        // their notifications are usually still there. Those already recorded are
        // refused by the funnel, so reading all of them again is safe. The system can
        // take the connection back at any moment, and then there is nothing to read.
        runCatching { activeNotifications }.getOrNull()?.forEach(::onNotificationPosted)
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        // Either access was revoked or the system killed the binding. Asking to be
        // rebound is what makes the second case recoverable without a reboot; if it
        // was the first case the request is refused, which is correct.
        access.requestRebind()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val notification = sbn?.notification ?: return
        if (!filters.current().allows(sbn.packageName)) return

        // Each on its own, so one that cannot be stored does not hold back the others.
        NotificationMessages.of(notification, sbn.postTime).forEach { message ->
            scope.launch { ledger.capture(message) }
        }
    }
}
