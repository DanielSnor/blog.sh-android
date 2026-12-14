package app.blogsh.android

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import app.blogsh.android.model.Arrival
import app.blogsh.android.model.Blog
import app.blogsh.android.model.BlogShelf
import app.blogsh.android.model.Blogs
import app.blogsh.android.model.BuildStamp
import app.blogsh.android.model.Colouring
import app.blogsh.android.model.DayNight
import app.blogsh.android.model.Desk
import app.blogsh.android.model.Engine
import app.blogsh.android.model.EngineError
import app.blogsh.android.model.Herald
import app.blogsh.android.model.KeyStore
import app.blogsh.android.model.Now
import app.blogsh.android.model.Reach
import app.blogsh.android.model.Reading
import app.blogsh.android.model.Shot
import app.blogsh.android.model.TextSize
import app.blogsh.android.model.Unsaved
import app.blogsh.android.model.Unsent
import app.blogsh.android.model.UnsentShots
import app.blogsh.android.model.Waiting
import app.blogsh.android.model.WaitingRoom
import app.blogsh.android.ui.BlogshTheme
import app.blogsh.android.ui.HomeScreen
import app.blogsh.android.ui.HomeState
import app.blogsh.android.ui.LocalNav
import app.blogsh.android.ui.MenuEntry
import app.blogsh.android.ui.Nav
import app.blogsh.android.ui.NavHost
import app.blogsh.android.ui.screens.AddBlogSheet
import app.blogsh.android.ui.screens.ArchiveScreen
import app.blogsh.android.ui.screens.BlogSettingsSheet
import app.blogsh.android.ui.screens.BlogsSheet
import app.blogsh.android.ui.screens.DevicesSheet
import app.blogsh.android.ui.screens.ComposeScreen
import app.blogsh.android.ui.screens.Diagnosis
import app.blogsh.android.ui.screens.DiagnosisScreen
import app.blogsh.android.ui.screens.PostPickerScreen
import app.blogsh.android.ui.screens.PracticeBlogSheet
import app.blogsh.android.ui.screens.PropsScreen
import app.blogsh.android.ui.screens.QueueScreen
import app.blogsh.android.ui.screens.SettingsSheet
import app.blogsh.android.ui.screens.SiteScreen
import app.blogsh.android.ui.screens.TextEditScreen
import app.blogsh.android.ui.screens.TranslateScreen
import app.blogsh.android.ui.screens.TrashScreen
import app.blogsh.android.ui.screens.WaitingSheet
import app.blogsh.android.ui.worn
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureScreenRoboImage
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Duration
import java.time.Instant
import java.util.Locale
import java.util.TimeZone

/**
 * One way the app can look on a device: how large the display is and how
 * it is held, by day or by night, in which language, and how large the
 * type. The screens are drawn in each (see `ShotsTest`).
 */
class Look(val name: String, private val display: String, val lang: String, val night: Boolean = false, val type: TextSize = TextSize.System) {
    /** As Robolectric is told of a device. */
    val qualifiers: String get() = "$lang-$display-${if (night) "night" else "notnight"}-${if (display.startsWith("w360")) "xhdpi" else "mdpi"}"

    override fun toString(): String = name

    companion object {
        private const val PHONE = "w360dp-h800dp-port"
        private const val TABLET_ON_ITS_SIDE = "w1280dp-h800dp-land"
        private const val TABLET_UPRIGHT = "w800dp-h1280dp-port"

        /**
         * Not every combination -- the pictures are kept in the repository
         * -- but each thing a screen has to stand once: every language,
         * the night, the largest type, the two ways a tablet is held.
         */
        val all = listOf(
            Look("phone-cs", PHONE, "cs"),
            Look("phone-cs-night", PHONE, "cs", night = true),
            Look("phone-en", PHONE, "en"),
            Look("phone-de-largest", PHONE, "de", type = TextSize.Four),
            Look("tablet-cs", TABLET_ON_ITS_SIDE, "cs"),
            Look("tablet-en-night", TABLET_ON_ITS_SIDE, "en", night = true),
            Look("tablet-upright-cs", TABLET_UPRIGHT, "cs"),
        )
    }
}

/**
 * The screens, drawn on the desk and compared with how they were last
 * looked at. A mistake here is one nobody typed: a row that no longer
 * fits in German, a card unreadable by night, a sheet that covers a
 * tablet from edge to edge. What the engine would answer comes from
 * `fixtures/shots/` -- a test blog's own answers, taken as the app asks
 * for them -- and the clock stands still, so a picture changes only when
 * a screen does.
 *
 *     tools/gw :app:testDebugUnitTest                  compares
 *     tools/gw :app:testDebugUnitTest -Pshots=record   takes the pictures anew
 *
 * The pictures are in `app/src/test/shots/<look>/<screen>.png`; a screen
 * that has changed is drawn beside its picture in the build's
 * `shots-changed/<look>/`.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36])
class ShotsTest(private val look: Look) {
    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun looks(): List<Look> = Look.all

        /** Thursday 8 October 2026, noon in Prague. */
        private val noon: Instant = Instant.parse("2026-10-08T10:00:00Z")
        private const val BLOG = "shots"
        private val SERVER = Reach.server("blog.invalid", 2222)
    }

    @get:Rule
    val compose = createEmptyComposeRule()

    private val zone = TimeZone.getDefault()
    private val locale = Locale.getDefault()

    /** What the engine would answer: a command's words in, the answer the test blog gave out. */
    private fun answer(args: List<String>): ByteArray {
        val name = when {
            args == listOf("list", "--drafts") -> "list-drafts"
            args.firstOrNull() == "empty" -> "empty-" + args.getOrElse(1) { "" }
            else -> args.firstOrNull() ?: ""
        }
        return checkNotNull(javaClass.classLoader?.getResourceAsStream("fixtures/shots/$name.json")) { "no answer kept for $args" }.use { it.readBytes() }
    }

    @Before
    fun dress() {
        RuntimeEnvironment.setQualifiers(look.qualifiers)
        Locale.setDefault(Locale.forLanguageTag(look.lang))
        TimeZone.setDefault(TimeZone.getTimeZone("Europe/Prague"))
        Now.clock = { noon }
        BuildStamp.own = BuildStamp("9e1de85", Instant.parse("2026-10-08T13:31:11Z").toEpochMilli(), "0.7.4", 18)
        Engine.stand = ::answer
        // One blog, the same for every picture, with nothing kept for it.
        for (blog in Blogs.all) Blogs.remove(blog.id)
        Blogs.adopt(Blog(id = BLOG, host = "blog.invalid", port = 2222, user = "me", name = "blog.sh"))
        Unsent.forget(BLOG, BlogShelf.notes)
        Unsaved.forgetAll(BLOG, BlogShelf.notes)
        WaitingRoom.removeAll(BLOG)
        UnsentShots.forgetAll(BLOG)
        Reach.shared.heard(SERVER)
        Reading.shared.wear(Colouring.Blog)
        Reading.shared.choose(null)
        Reading.shared.hold(DayNight.System)
        Reading.shared.set(look.type)
    }

    @After
    fun undress() {
        WaitingRoom.removeAll(BLOG)
        UnsentShots.forgetAll(BLOG)
        Reach.shared.heard(SERVER)
        Engine.stand = null
        KeyStore.stand = null
        Now.clock = { Instant.now() }
        TimeZone.setDefault(zone)
        Locale.setDefault(locale)
    }

    /**
     * Draws the app with `screen` open -- over the menu on a phone, beside
     * it on a tablet -- and `over` laid on top (a sheet), and compares
     * the whole display with its picture.
     */
    @OptIn(ExperimentalRoborazziApi::class)
    private fun shot(
        name: String,
        tag: MenuEntry? = null,
        over: (@Composable () -> Unit)? = null,
        then: ((Nav) -> Unit)? = null,
        screen: (@Composable () -> Unit)? = null,
    ) {
        var shown: Nav? = null
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    BlogshTheme {
                        val nav = remember { Nav().also { shown = it } }
                        val home = remember { HomeState() }
                        CompositionLocalProvider(LocalNav provides nav) {
                            NavHost(nav) { HomeScreen(home) }
                            if (screen != null) LaunchedEffect(Unit) { nav.open(tag, screen) }
                            over?.invoke()
                        }
                    }
                }
            }
            settle()
            then?.let { act ->
                act(checkNotNull(shown))
                settle()
            }
            captureScreenRoboImage(
                File(System.getProperty("blogsh.shots"), "${look.name}/$name.png").path,
                // A screen that has changed is drawn beside its picture, each look in a folder of its own.
                RoborazziOptions(compareOptions = RoborazziOptions.CompareOptions(outputDirectoryPath = File(System.getProperty("blogsh.shots.changed"), look.name).path)),
            )
        }
    }

    /** Until what was asked for has answered and been drawn: the answers come at once, the drawing a frame or two later. */
    private fun settle() {
        repeat(6) {
            compose.waitForIdle()
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(40)
        }
        compose.waitForIdle()
    }

    private fun begin() {
        Unsent("Pes v trávě", "pes, zahrada", "Plazí se.\n\n![Pes](photo-1.jpg)\n", noon.minusSeconds(3 * 3600).toEpochMilli()).keep(BLOG, BlogShelf.notes)
        Unsaved("Deset kilometrů kolem rybníka. A jedenáctý navíc.", "abc", noon.minusSeconds(1800).toEpochMilli(), "Doběhnuto")
            .keep(BLOG, "dobehnuto", Unsaved.What.Text, BlogShelf.notes)
    }

    /** The server is silent, and two posts were finished meanwhile: one with a picture, one the blog turned away. */
    private fun silence() {
        Reach.shared.nothing(SERVER)
        Engine.stand = { throw EngineError.Unreachable("blog.invalid", "") }
        WaitingRoom.put(
            Waiting(id = "one", title = "Ráno u rybníka", text = "Mlha.\n\n![Hladina](photo-1.jpg)\n", at = noon.minusSeconds(2 * 3600).toEpochMilli(), receipt = "0123456789abcdef"),
            listOf(Shot("photo-1.jpg", ByteArray(3), 4, 3)), BLOG,
        )
        WaitingRoom.put(Waiting(id = "two", text = "Jen pár slov bez titulku.", at = noon.minusSeconds(600).toEpochMilli(), receipt = "fedcba9876543210"), emptyList(), BLOG)
        WaitingRoom.note("The delivery is larger than this blog takes: 31 MB, at most 24 MB.", "two", BLOG)
    }

    @Test
    fun home() = shot("home")

    @Test
    fun homeWithASilentServer() {
        begin()
        silence()
        shot("home-offline")
    }

    /** Two posts went to the blog by themselves and nobody has looked since: said on the first screen, under the drafts. */
    @Test
    fun homeWithPostsThatWentByThemselves() {
        WaitingRoom.noteArrived(Arrival(title = "Ráno u rybníka", slug = "rano-u-rybnika", at = noon.minusSeconds(120).toEpochMilli()), BLOG)
        WaitingRoom.noteArrived(Arrival(title = "Jen pár slov bez titulku.", slug = "jen-par-slov", at = noon.minusSeconds(60).toEpochMilli()), BLOG)
        shot("home-arrived")
    }

    /** A code read from the list of blogs for a blog the app already has: let in again first, added as another one tap away. */
    @Test
    fun addBlogWithACodeForABlogItHas() = shot(
        "add-blog-known",
        over = {
            AddBlogSheet(
                initialCode = "blogsh://pair?v=1&h=blog.invalid&p=2222&u=me&k=AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8&n=blog.sh",
                onBack = {}, onDone = {},
            )
        },
    )

    @Test
    fun whatWaitsToBeSent() {
        silence()
        shot("waiting", over = { WaitingSheet(onDismiss = {}, write = {}) })
    }

    @Test
    fun newPostWithASilentServer() {
        silence()
        shot("new-post-offline", MenuEntry.Add) { ComposeScreen() }
    }

    /**
     * A post kept on the device for a silent server: nothing is left to do
     * in the emptied form, so the first screen is shown, the post waiting
     * among the others, and what was done is said under it.
     */
    @Test
    fun aPostKeptOnTheDeviceGoesBackToTheFirstScreen() {
        silence()
        Unsent("Večer u rybníka", "", "Klid.\n", noon.minusSeconds(60).toEpochMilli()).keep(BLOG, BlogShelf.notes)
        val app = RuntimeEnvironment.getApplication()
        var nav: Nav? = null
        shot("new-post-kept", MenuEntry.Add, then = {
            nav = it
            // The key is written as the terminal writes it, in its own case.
        compose.onNodeWithText(app.getString(R.string.keep_on_the_device), ignoreCase = true).performScrollTo().performClick()
        }) { ComposeScreen() }
        assertEquals(0, checkNotNull(nav).depth)
        assertEquals(3, WaitingRoom.all(BLOG).size)
        assertEquals(app.getString(R.string.kept_on_the_device_it_goes_to), Herald.shared.note)
        // What was said goes by itself, and is not left under the next picture.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(7))
        assertEquals(null, Herald.shared.note)
    }

    /**
     * A post that waited, taken back into the form: the form has its
     * picture, the post is held with its files -- not listed, not gone --
     * and the writing remembers where it came from.
     */
    @Test
    fun newPostTakenBackFromThoseThatWait() {
        silence()
        Desk.hand(WaitingRoom.all(BLOG).first { it.id == "one" })
        shot("new-post-taken-back", MenuEntry.Add) { ComposeScreen() }
        assertEquals(true, WaitingRoom.one("one", BLOG)?.held)
        assertEquals(listOf("two"), WaitingRoom.all(BLOG).map { it.id })
        assertEquals("one", Unsent.kept(BLOG, BlogShelf.notes)?.from)
        assertEquals("0123456789abcdef", Unsent.kept(BLOG, BlogShelf.notes)?.receipt)
        // ...and its pictures are the form's own keeping from then on,
        // written beside the form's work and not in its way.
        var kept = emptyList<String>()
        for (attempt in 1..40) {
            kept = UnsentShots.shots(BLOG).map { it.name }
            if (kept.isNotEmpty()) break
            Thread.sleep(50)
        }
        assertEquals(listOf("photo-1.jpg"), kept)
    }

    /**
     * A new post left with a picture chosen for it and not yet put into
     * the text: the form is back with its words and the picture on its
     * card, described as it was, and nothing is said to be missing.
     */
    @Test
    fun newPostBroughtBackWithThePicturesItKept() {
        UnsentShots.keep(listOf(Shot("hladina.jpg", ByteArray(3), 4, 3, "Hladina po ránu")), BLOG)
        Unsent("Ráno u rybníka", "", "Mlha nad vodou.\n", noon.minusSeconds(3600).toEpochMilli()).keep(BLOG, BlogShelf.notes)
        shot("new-post-pictures-kept", MenuEntry.Add) { ComposeScreen() }
        assertEquals(listOf("hladina.jpg" to "Hladina po ránu"), UnsentShots.shots(BLOG).map { it.name to it.alt })
    }

    /**
     * The same form opened again after the app was stopped: the picture
     * is back from the post's files, and nothing is said to be missing.
     */
    @Test
    fun newPostBroughtBackWithItsPictures() {
        silence()
        WaitingRoom.hold("one", BLOG)
        Unsent("Ráno u rybníka", "", "Mlha.\n\n![Hladina](photo-1.jpg)\n", noon.minusSeconds(3600).toEpochMilli(), "0123456789abcdef", from = "one")
            .keep(BLOG, BlogShelf.notes)
        shot("new-post-back-with-pictures", MenuEntry.Add) { ComposeScreen() }
        assertEquals(true, WaitingRoom.one("one", BLOG)?.held)
        assertEquals("one", Unsent.kept(BLOG, BlogShelf.notes)?.from)
    }

    /**
     * A server that falls silent says nothing new of the blog: asked
     * again -- and it is asked again and again while it is silent -- the
     * first screen keeps what it knew, and only says why it has no more.
     */
    @Test
    fun aSilentServerDoesNotTakeTheFirstScreenApart() {
        val home = HomeState()
        kotlinx.coroutines.runBlocking { home.load() }
        val known = checkNotNull(home.identity)
        val cards = checkNotNull(home.glance)
        Engine.stand = { throw EngineError.Unreachable("blog.invalid", "") }
        kotlinx.coroutines.runBlocking { home.load() }
        assertEquals(known, home.identity)
        assertEquals(cards, home.glance)
        assertEquals(true, home.problem?.contains("blog.invalid"))
        // Any other no is an answer about the blog, and is shown as one.
        Engine.stand = { throw EngineError.KeyNotKnown() }
        kotlinx.coroutines.runBlocking { home.load() }
        assertEquals(null, home.identity)
        assertEquals(null, home.glance)
    }

    /** A held post no writing holds any more waits again once the first screen is asked for. */
    @Test
    fun aHeldPostNobodyHoldsIsBackOnTheFirstScreen() {
        silence()
        WaitingRoom.hold("one", BLOG)
        assertEquals(listOf("two"), WaitingRoom.all(BLOG).map { it.id })
        kotlinx.coroutines.runBlocking { HomeState().load() }
        assertEquals(listOf("one", "two"), WaitingRoom.all(BLOG).map { it.id })
    }

    @Test
    fun homeWithWritingBegun() {
        begin()
        shot("home-begun")
    }

    @Test
    fun archive() = shot("archive", MenuEntry.Browse) { ArchiveScreen() }

    @Test
    fun queue() = shot("queue", MenuEntry.Queue) { QueueScreen() }

    @Test
    fun posts() = shot("posts", MenuEntry.Post) { PostPickerScreen() }

    @Test
    fun properties() = shot("properties", MenuEntry.Post) { PropsScreen("dobehnuto") }

    @Test
    fun text() = shot("text", MenuEntry.Post) { TextEditScreen("dobehnuto") }

    @Test
    fun newPost() = shot("new-post", MenuEntry.Add) { ComposeScreen() }

    @Test
    fun newPostBroughtBack() {
        begin()
        shot("new-post-back", MenuEntry.Add) { ComposeScreen() }
    }

    @Test
    fun site() = shot("site", MenuEntry.Rebuild) { SiteScreen() }

    @Test
    fun installationCheck() = shot("doctor", MenuEntry.Rebuild) { DiagnosisScreen(Diagnosis.Installation) }

    @Test
    fun trash() = shot("trash", MenuEntry.Restore) { TrashScreen() }

    @Test
    fun settings() = shot("settings", over = { SettingsSheet(onDismiss = {}) })

    /**
     * Held the other way from the system's: the sheet and the screen
     * under it wear the hour that was chosen, not the device's.
     */
    @Test
    fun settingsHeldAgainstTheSystem() {
        Reading.shared.hold(if (look.night) DayNight.Day else DayNight.Night)
        shot("settings-held", over = { SettingsSheet(onDismiss = {}) })
    }

    @Test
    fun settingsWithColoursOfOnesOwn() {
        Reading.shared.wearChosen(Reading.shared.worn)
        shot("settings-colours", over = { SettingsSheet(onDismiss = {}) })
    }

    @Test
    fun blogs() = shot("blogs", over = { BlogsSheet(onDismiss = {}) })

    /** The open blog, as one a code let in: where it is, how it was let in, and nothing of a line to compose. */
    private fun paired() {
        Blogs.update { it.copy(pairedAs = "motorola edge 70 fusion") }
        // The key it was let in with: its fingerprint is what the settings show.
        KeyStore.stand = { ByteArray(32) { it.toByte() } }
    }

    @Test
    fun settingsOfABlogACodeLetIn() {
        paired()
        shot("blog-settings-paired", over = { BlogSettingsSheet(onBack = {}, onDone = {}) })
    }

    /**
     * A blog nothing sends the queue out on: the card that says when the
     * next post goes out says under the time that here it will not.
     */
    @Test
    fun homeOfABlogWhoseQueueNothingSendsOut() {
        Engine.stand = { args ->
            if (args == listOf("queue")) String(answer(args)).replaceFirst("{", "{\"scheduler\":{\"last_run\":null},").toByteArray() else answer(args)
        }
        shot("home-unattended")
    }

    /**
     * The queue of such a blog, with a post whose time has come: the
     * row that waits for a hand has its key in sight.
     */
    @Test
    fun queueOfABlogWhoseQueueNothingSendsOut() {
        Engine.stand = { args ->
            if (args == listOf("queue")) {
                String(answer(args)).replaceFirst("{", "{\"scheduler\":{\"last_run\":null},")
                    .replaceFirst("\"overdue\": false", "\"overdue\": true").toByteArray()
            } else {
                answer(args)
            }
        }
        shot("queue-unattended", MenuEntry.Queue) { QueueScreen() }
    }

    /** A post reached from a finding of the check: its properties, with the way to its text. */
    @Test
    fun propertiesWithTheWayToTheText() = shot("properties-with-text", MenuEntry.Rebuild) { PropsScreen("dobehnuto", withText = true) }

    /**
     * The trash with something in it: a row says by its mark that a tap
     * restores its post, a sentence under the rows says it in words, and
     * a row of media alone has no mark -- those are the terminal's.
     */
    @Test
    fun trashWithPostsInIt() {
        val held = """{"ok":true,"trash":[""" +
            """{"slug":"stary-zapisek","year":"2026","date":"2026-10-03T09:00:00+02:00","title":"Starý zápisek","type":"text","tags":["les"],"state":"published","media_only":false},""" +
            """{"slug":"jen-fotky","year":"2025","date":"2025-08-14T18:30:00+02:00","tags":[],"media_only":true}]}"""
        Engine.stand = { args -> if (args == listOf("restore")) held.toByteArray() else answer(args) }
        shot("trash-rows", MenuEntry.Restore) { TrashScreen() }
    }

    /**
     * A translation the text cannot say whole: it is read, the editor
     * stands locked under a sentence that says why, and nothing offers
     * to save it.
     */
    @Test
    fun aTranslationThatCannotBeEditedHere() {
        val held = """{"ok":true,"post":{"slug":"dobehnuto","lang":"en","title":"Finished","written":true,""" +
            """"text":"---\ntitle: Finished\n---\n\nTen kilometres in the rain.","original":"---\ntitle: Doběhnuto\n---\n\nDeset kilometrů v dešti.",""" +
            """"media":[],"preview":"/draft/5dddc3f0aa0a4195/dobehnuto/","base":"abc","editable":false,"problem":"a second link card"}}"""
        Engine.stand = { args -> if (args.firstOrNull() == "translate") held.toByteArray() else answer(args) }
        shot("translate-not-editable", MenuEntry.Post) { TranslateScreen("dobehnuto", "en") }
    }

    /**
     * A long original beside its translation, a tablet held across: the
     * editor is as tall as the original's box, bottoms level.
     */
    @Test
    fun aTranslationOfALongOriginal() {
        val original = (1..24).joinToString("\\n\\n") { "Kilometr $it kolem rybníka, mlha nad vodou." }
        val long = """{"ok":true,"post":{"slug":"dobehnuto","lang":"en","title":"Finished","written":false,""" +
            """"text":"---\ntitle:\n---\n\n","original":"---\ntitle: Doběhnuto\n---\n\n$original",""" +
            """"media":[],"preview":"/draft/5dddc3f0aa0a4195/dobehnuto/","base":"abc","editable":true}}"""
        Engine.stand = { args -> if (args.firstOrNull() == "translate") long.toByteArray() else answer(args) }
        // Down to where the two boxes end.
        shot("translate-long-original", MenuEntry.Post, then = {
            val app = RuntimeEnvironment.getApplication()
            compose.onNodeWithText(app.getString(R.string.preview), ignoreCase = true).performScrollTo()
        }) { TranslateScreen("dobehnuto", "en") }
    }

    /** The practice blog, open: it answers for itself, with no server asked. */
    private fun practice() {
        for (blog in Blogs.all) Blogs.remove(blog.id)
        Engine.stand = null
        Blogs.openPractice("Practice blog")
    }

    /** The first screen of the practice blog: its drafts, its tiles, what it counts. */
    @Test
    fun homeOfThePracticeBlog() {
        practice()
        shot("practice-home")
    }

    /** Its archive: the seven posts a real engine once listed. */
    @Test
    fun archiveOfThePracticeBlog() {
        practice()
        shot("practice-archive", MenuEntry.Browse) { ArchiveScreen() }
    }

    /** What stands where another blog has its settings: what it is, and the way out of the app for it. */
    @Test
    fun whatIsSaidOfThePracticeBlog() {
        practice()
        shot("practice-blog", over = { PracticeBlogSheet(onBack = {}, onDone = {}) })
    }

    /** The app with no blog yet: the way to a first one, and everything that needs a blog out of reach. */
    @Test
    fun homeWithNoBlog() {
        for (blog in Blogs.all) Blogs.remove(blog.id)
        Engine.stand = { throw EngineError.NotConfigured }
        shot("home-no-blog")
    }

    /** What the blog says of the devices a code let in; the first is the one `paired()` gave a key. */
    private fun devices(knowsWhoAsks: Boolean) {
        paired()
        val own = KeyStore.fingerprint(Blogs.current!!.keyAccount)
        val list = """{"ok":true,"devices":[{"name":"motorola edge 70 fusion","fingerprint":"$own","self":$knowsWhoAsks},""" +
            """{"name":"Tablet v kuchyni","fingerprint":"SHA256:ysUXkFzgUqoqTPIe2meJVL9qcNx4GcU/usa/kLQPlPY","self":false}],"self":${if (knowsWhoAsks) "\"$own\"" else "null"}}"""
        Engine.stand = { args -> if (args.firstOrNull() == "pair") list.toByteArray() else answer(args) }
    }

    /** The devices a code let in: this one marked, and the way out for it. */
    @Test
    fun theDevicesACodeLetIn() {
        devices(knowsWhoAsks = true)
        shot("devices", over = { DevicesSheet(onBack = {}) })
    }

    /** An older pairing: the blog cannot tell who asks, the app knows itself by its key, and nothing is offered. */
    @Test
    fun theDevicesOfAnOlderPairing() {
        devices(knowsWhoAsks = false)
        shot("devices-older", over = { DevicesSheet(onBack = {}) })
    }

    @Test
    fun aBlogLetInAgain() {
        paired()
        shot("pair-again", over = { AddBlogSheet(into = Blogs.current, onBack = {}, onDone = {}) })
    }

    @Test
    fun addBlogWithACode() = shot(
        "add-blog",
        over = {
            AddBlogSheet(
                initialCode = "blogsh://pair?v=1&h=192.168.1.20&p=2222&u=me&k=AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8&n=M%C5%AFj+blog",
                onBack = {}, onDone = {},
            )
        },
    )
}
