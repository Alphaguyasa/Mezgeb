package et.alpha.mezgeb.ui.common

import android.content.ContentResolver
import android.net.Uri
import android.os.ParcelFileDescriptor
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.FileNotFoundException

class PickedFileTest {

    private val uri = mockk<Uri>()
    private val resolver = mockk<ContentResolver>()
    private val stream = ByteArrayOutputStream()

    @Test
    fun `a file is cut off before it is written`() {
        every { resolver.openOutputStream(uri, "wt") } returns stream

        assertSame(stream, resolver.openToReplace(uri))
        verify(exactly = 0) { resolver.openOutputStream(uri, "w") }
    }

    @Test
    fun `a provider that does not know the truncating mode gets the plain one`() {
        every { resolver.openOutputStream(uri, "w") } returns stream

        for (refusal in listOf(IllegalArgumentException("wt"), FileNotFoundException("wt"))) {
            every { resolver.openOutputStream(uri, "wt") } throws refusal
            assertSame(stream, resolver.openToReplace(uri))
        }
    }

    @Test
    fun `only a file known to hold nothing is empty`() {
        val descriptor = mockk<ParcelFileDescriptor>(relaxed = true)
        every { resolver.openFileDescriptor(uri, "r") } returns descriptor

        every { descriptor.statSize } returns 0L
        assertTrue(resolver.isCertainlyEmpty(uri))
        every { descriptor.statSize } returns 42L
        assertFalse(resolver.isCertainlyEmpty(uri))
        every { descriptor.statSize } returns -1L // unknown
        assertFalse(resolver.isCertainlyEmpty(uri))

        every { resolver.openFileDescriptor(uri, "r") } throws SecurityException("no")
        assertFalse(resolver.isCertainlyEmpty(uri))
    }
}
