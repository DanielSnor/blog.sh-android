package app.blogsh.android

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import app.blogsh.android.model.Desk
import app.blogsh.android.model.SharedInbox
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** What another app shares comes in once, as a text or as a file it lends. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SharedTextTest {
    @Before
    @After
    fun empty() {
        SharedInbox.home.deleteRecursively()
        Desk.settleShared()
    }

    private fun share(intent: Intent, saved: Bundle? = null): String? {
        Robolectric.buildActivity(ShareActivity::class.java, intent).create(saved)
        // The reading is done off the main thread: waited for, not guessed.
        repeat(100) {
            shadowOf(android.os.Looper.getMainLooper()).idle()
            if (SharedInbox.next() != null) return SharedInbox.next()!!.readText()
            Thread.sleep(10)
        }
        return null
    }

    private fun send() = Intent(Intent.ACTION_SEND).setType("text/plain")

    @Test
    fun aSharedTextIsKeptForTheForm() {
        assertEquals("# Nadpis\ntext", share(send().putExtra(Intent.EXTRA_TEXT, "# Nadpis\ntext")))
        assertEquals(true, SharedInbox.handOn())
        assertEquals("Nadpis", Desk.shared?.read?.title)
        Desk.settleShared()
        assertNull(SharedInbox.next())
    }

    @Test
    fun aSharedFileIsReadFromTheAppThatLendsIt() {
        val uri = Uri.parse("content://notes/post.md")
        shadowOf(RuntimeEnvironment.getApplication().contentResolver).registerInputStream(uri, "ze souboru".byteInputStream())
        assertEquals("ze souboru", share(send().putExtra(Intent.EXTRA_STREAM, uri)))
    }

    @Test
    fun aPathIsNotFollowedIntoTheAppsOwnFiles() {
        val own = File(RuntimeEnvironment.getApplication().filesDir, "own").apply { writeText("secret") }
        assertNull(share(send().putExtra(Intent.EXTRA_STREAM, Uri.fromFile(own))))
    }

    @Test
    fun anActivityBroughtBackDoesNotTakeItsTextAgain() {
        assertNull(share(send().putExtra(Intent.EXTRA_TEXT, "text"), saved = Bundle()))
    }
}
