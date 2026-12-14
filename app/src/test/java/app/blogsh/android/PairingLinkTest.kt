package app.blogsh.android

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import app.blogsh.android.model.PairingCode
import app.blogsh.android.model.SpentCodes
import app.blogsh.android.ui.Incoming
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A pairing link the app was opened with stays the system's intent for
 * it, and comes in again when the app is started anew: it is offered once.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PairingLinkTest {
    private val link = "blogsh://pair?v=1&h=example.com&p=22&u=blog&k=" + "A".repeat(43)

    @After
    fun forget() {
        Incoming.code = null
    }

    private fun openedWith(link: String, saved: Bundle? = null, flags: Int = 0): String? {
        Incoming.code = null
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(link)).addFlags(flags)
        Robolectric.buildActivity(MainActivity::class.java, intent).create(saved)
        return Incoming.code
    }

    @Test
    fun aLinkJustOpenedIsOffered() {
        assertEquals(link, openedWith(link))
    }

    @Test
    fun anActivityBroughtBackDoesNotOfferItsLinkAgain() {
        assertNull(openedWith(link, saved = Bundle()))
        assertNull(openedWith(link, flags = Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY))
    }

    @Test
    fun aCodeThatHasLetTheDeviceInIsNotOfferedAgain() {
        SpentCodes.spend(PairingCode(link))
        assertNull(openedWith(link))
        val another = link.dropLast(43) + "B".repeat(42) + "A"
        assertEquals(another, openedWith(another))
    }
}
