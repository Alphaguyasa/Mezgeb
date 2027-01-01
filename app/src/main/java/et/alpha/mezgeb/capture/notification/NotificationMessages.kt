package et.alpha.mezgeb.capture.notification

import android.app.Notification
import androidx.core.app.NotificationCompat
import et.alpha.mezgeb.capture.CapturedMessage
import et.alpha.mezgeb.domain.model.CaptureSource

/**
 * The messages one notification carries, oldest first.
 *
 * A messaging app keeps one notification per sender and adds to it. Only its newest
 * message is in the plain text, so when two payments from one bank arrive before the
 * listener is told about the first, or while it is not running at all, the earlier one
 * is only in the list behind it. That list is read too. Messages seen before are in it
 * as well, and the funnel's content hash refuses those.
 */
internal object NotificationMessages {

    fun of(notification: Notification, postedAt: Long): List<CapturedMessage> {
        // "3 new messages" summaries carry no body worth parsing, and the individual
        // notifications they group are posted separately anyway.
        if (notification.flags and Notification.FLAG_GROUP_SUMMARY != 0) return emptyList()

        val extras = notification.extras ?: return emptyList()
        val sender = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim()
        if (sender.isNullOrEmpty()) return emptyList()

        // BigTextStyle is the common case for anything longer than a line, and a bank
        // message always is. EXTRA_TEXT holds the collapsed, ellipsised version — using
        // it would silently truncate the fields at the end of the message, which for
        // CBE is the balance and the transaction reference.
        val newest = (
            extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
                ?: extras.getCharSequence(Notification.EXTRA_TEXT)
            )?.toString()?.trim()

        return (earlierMessages(notification, postedAt) + (newest.orEmpty() to postedAt))
            .filter { (body, _) -> body.isNotEmpty() }
            .distinctBy { (body, _) -> body }
            .map { (body, receivedAt) ->
                CapturedMessage(
                    sender = sender,
                    body = body,
                    receivedAt = receivedAt,
                    source = CaptureSource.NOTIFICATION,
                )
            }
    }

    /** Everything in the conversation but its last message, which is the plain text. */
    private fun earlierMessages(notification: Notification, postedAt: Long): List<Pair<String, Long>> {
        // Written by another app, so a malformed one must cost its history, not the payment.
        val style = runCatching {
            NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notification)
        }.getOrNull() ?: return emptyList()

        return style.messages
            .dropLast(1)
            // No person means the phone's owner wrote it, in a reply from the shade.
            .filter { it.person != null }
            .map { message ->
                // The time is the other app's claim. One that is missing, or later than
                // the notification itself, is replaced by what this phone knows.
                val at = message.timestamp.takeIf { it in 1..postedAt } ?: postedAt
                message.text?.toString()?.trim().orEmpty() to at
            }
    }
}
