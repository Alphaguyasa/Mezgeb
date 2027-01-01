package et.alpha.mezgeb.capture.notification

import android.app.Notification
import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import androidx.test.core.app.ApplicationProvider
import et.alpha.mezgeb.domain.model.CaptureSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Which messages a notification holds, in the shapes messaging apps post them in. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NotificationMessagesTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val bank = Person.Builder().setName("CBE").build()
    private val owner = Person.Builder().setName("Me").build()

    private fun builder() = NotificationCompat.Builder(context, "messages")
        .setSmallIcon(android.R.drawable.stat_notify_chat)
        .setContentTitle("CBE")

    private fun conversation(vararg messages: NotificationCompat.MessagingStyle.Message): Notification {
        val style = NotificationCompat.MessagingStyle(owner)
        messages.forEach(style::addMessage)
        return builder().setStyle(style).build()
    }

    private fun fromBank(text: String, at: Long) = NotificationCompat.MessagingStyle.Message(text, at, bank)

    private fun bodiesAndTimes(notification: Notification) =
        NotificationMessages.of(notification, POSTED_AT).map { it.body to it.receivedAt }

    @Test
    fun `a plain notification is one message, read in full`() {
        val notification = builder()
            .setContentText("credited with ETB 450.00 …")
            .setStyle(NotificationCompat.BigTextStyle().bigText("credited with ETB 450.00. Balance 900.00"))
            .build()

        val message = NotificationMessages.of(notification, POSTED_AT).single()
        assertEquals("CBE", message.sender)
        assertEquals("credited with ETB 450.00. Balance 900.00", message.body)
        assertEquals(POSTED_AT, message.receivedAt)
        assertEquals(CaptureSource.NOTIFICATION, message.source)
    }

    // The bug: two payments in one notification, and only the second was recorded.
    @Test
    fun `every message of a conversation is read, oldest first`() {
        val notification = conversation(
            fromBank("credited with ETB 100.00", POSTED_AT - 5_000),
            fromBank("credited with ETB 200.00", POSTED_AT - 1_000),
        )

        assertEquals(
            listOf(
                "credited with ETB 100.00" to POSTED_AT - 5_000,
                "credited with ETB 200.00" to POSTED_AT,
            ),
            bodiesAndTimes(notification),
        )
    }

    @Test
    fun `what the owner answered is not a message from the bank`() {
        val notification = conversation(
            NotificationCompat.MessagingStyle.Message("is 450 right?", POSTED_AT - 5_000, null as Person?),
            fromBank("credited with ETB 200.00", POSTED_AT),
        )

        assertEquals(listOf("credited with ETB 200.00" to POSTED_AT), bodiesAndTimes(notification))
    }

    @Test
    fun `a time that is missing or in the future is not believed`() {
        val notification = conversation(
            fromBank("credited with ETB 100.00", 0),
            fromBank("credited with ETB 150.00", POSTED_AT + 86_400_000),
            fromBank("credited with ETB 200.00", POSTED_AT),
        )

        assertTrue(bodiesAndTimes(notification).all { (_, at) -> at == POSTED_AT })
    }

    @Test
    fun `a group summary and an empty notification hold nothing`() {
        val summary = builder().setContentText("3 new messages").setGroup("sms").setGroupSummary(true).build()

        assertTrue(bodiesAndTimes(summary).isEmpty())
        assertTrue(bodiesAndTimes(builder().build()).isEmpty())
    }

    private companion object {
        const val POSTED_AT = 1_767_250_000_000L
    }
}
