package app.blogsh.android

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import app.blogsh.android.model.Herald
import app.blogsh.android.model.SharedInbox
import app.blogsh.android.model.TextFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The share sheet's way into the app: a text, or a file of text or
 * Markdown, from any app. It keeps what came and brings the app to the
 * front, which puts it into the New post form. A door of its own: the
 * system hands an activity its intent again when it starts it anew, and
 * a text shared once is not to come twice.
 */
class ShareActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val shared = intent
        val again = savedInstanceState != null || shared.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
        lifecycleScope.launch {
            if (!again && shared.action == Intent.ACTION_SEND) {
                try {
                    val data = withContext(Dispatchers.IO) { bytes(shared) }
                    if (data == null) Herald.shared.say(TextFile.Failure.Empty.words) else SharedInbox.keep(data)
                } catch (e: Exception) {
                    Herald.shared.say(TextFile.Failure.Unreadable.words)
                }
            }
            packageManager.getLaunchIntentForPackage(packageName)?.let { startActivity(it) }
            finish()
        }
    }

    /** The file that was shared, or the text; null where there is neither. */
    private fun bytes(shared: Intent): ByteArray? {
        @Suppress("DEPRECATION")
        val file = shared.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
        // Only what another app lends: a path would reach into this one's own files.
        if (file != null) {
            require(file.scheme == ContentResolver.SCHEME_CONTENT)
            return checkNotNull(contentResolver.openInputStream(file)).use(TextFile::bytes)
        }
        return shared.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.takeIf { it.isNotBlank() }?.toByteArray()
    }
}
