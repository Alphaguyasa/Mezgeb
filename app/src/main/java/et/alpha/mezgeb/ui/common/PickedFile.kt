package et.alpha.mezgeb.ui.common

import android.content.ActivityNotFoundException
import android.content.ContentResolver
import android.net.Uri
import androidx.activity.result.ActivityResultLauncher
import java.io.FileNotFoundException
import java.io.OutputStream

/**
 * Opens the system picker, or returns false when the phone has none. Some are sold with
 * it taken out, and there "Save a backup" closed the app.
 */
internal fun <I> ActivityResultLauncher<I>.launchIfPossible(input: I): Boolean = try {
    launch(input)
    true
} catch (ignored: ActivityNotFoundException) {
    false
}

/**
 * Opens a file the system picker returned so that what is written is all it holds.
 *
 * Some pickers let the user choose an existing file to replace, and since Android 10 the
 * plain mode "w" does not cut that file off first. A shorter backup written over a longer
 * one kept the old tail and could not be restored; a shorter CSV ended with rows of the
 * old one. "wt" truncates. A provider that does not know "wt" gets the plain mode, which
 * is right for the usual case, a file that has just been created.
 */
internal fun ContentResolver.openToReplace(uri: Uri): OutputStream? = try {
    openOutputStream(uri, "wt")
} catch (ignored: IllegalArgumentException) {
    openOutputStream(uri, "w")
} catch (ignored: UnsupportedOperationException) {
    openOutputStream(uri, "w")
} catch (ignored: FileNotFoundException) {
    openOutputStream(uri, "w")
}

/**
 * Whether the file is certainly empty, as one the picker has just created is. False when
 * the size cannot be told: the caller deletes on true.
 */
internal fun ContentResolver.isCertainlyEmpty(uri: Uri): Boolean = runCatching {
    openFileDescriptor(uri, "r")?.use { it.statSize == 0L }
}.getOrNull() == true
