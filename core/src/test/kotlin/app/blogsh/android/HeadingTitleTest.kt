package app.blogsh.android

import app.blogsh.android.model.SharedInbox
import app.blogsh.android.model.TextFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A text that opens with a heading is named by it, as in the iOS app. */
class HeadingTitleTest {
    @Test
    fun aFirstLevelHeadingOpeningTheTextIsTheTitle() {
        val read = TextFile.read("\n\n# Sobota v lese\n\nŠli jsme ráno.\n\n## Odpoledne\n\nSlunce.\n")
        assertEquals("Sobota v lese", read.title)
        assertTrue(read.fromHeading)
        assertEquals("Šli jsme ráno.\n\n## Odpoledne\n\nSlunce.", read.body)
        assertEquals("Sobota", TextFile.read("# Sobota #\ntext").title)
        assertEquals("", TextFile.read("# Jen nadpis").body)
        // A file of a heading alone is not an empty one.
        assertEquals("Jen nadpis", TextFile.read("# Jen nadpis".toByteArray()).title)
    }

    @Test
    fun aHashThatEndsAWordIsTheWords() {
        assertEquals("Úvod do C#", TextFile.read("# Úvod do C#\ntext").title)
        assertEquals("F# a C#", TextFile.read("# F# a C# ##\ntext").title)
    }

    @Test
    fun otherLinesAreNoTitle() {
        for (text in listOf("## Podnadpis\ntext", "#hashtag a text\ntext", "Úvod\n\n# Později\ntext", "#\ntext", "# #\ntext")) {
            val read = TextFile.read(text)
            assertNull(text, read.title)
            assertEquals(text, text.trim(), read.body)
        }
    }

    @Test
    fun aHeaderTitleOutranksAHeading() {
        val read = TextFile.read("---\ntitle: Z hlavičky\n---\n\n# Nadpis\n\ntext")
        assertEquals("Z hlavičky", read.title)
        assertEquals("# Nadpis\n\ntext", read.body)
        val bare = TextFile.read("---\ntags: [les]\n---\n# Nadpis\ntext")
        assertEquals("Nadpis", bare.title)
        assertEquals("les", bare.tags)
        assertEquals("text", bare.body)
    }

    @Test
    fun aHeadingWithNoTitleToGoToStaysInTheText() {
        val read = TextFile.read("# Nadpis\ntext")
        assertEquals("text", read.textFor(""))
        assertEquals("# Nadpis\n\ntext", read.textFor("Můj titulek"))
        assertEquals("# Nadpis", TextFile.read("# Nadpis").textFor("Můj"))
        assertEquals("text", TextFile.read("---\ntitle: H\n---\ntext").textFor("Můj"))
    }

    @Test
    fun onlyAPastedTextThatNamesItselfArrives() {
        assertEquals("Sobota", TextFile.arrival("", "# Sobota\n\nRáno.")?.title)
        assertEquals("T", TextFile.arrival(" \n", "---\ntitle: T\n---\ntext")?.title)
        assertNull(TextFile.arrival("", "#"))
        assertNull(TextFile.arrival("Začátek", "Začátek\n# Nadpis\ntext"))
        assertNull(TextFile.arrival("", "Jen věta.\n\nDruhá."))
        assertNull(TextFile.arrival("", "## Podnadpis\ntext"))
    }

    @Test
    fun sharesAreTakenInTheOrderTheyCame() {
        val folder = kotlin.io.path.createTempDirectory("inbox").toFile()
        try {
            SharedInbox.keep("druhý".toByteArray(), at = 2000, folder = folder)
            SharedInbox.keep("první".toByteArray(), at = 1000, folder = folder)
            val first = SharedInbox.next(folder)!!
            assertEquals("první", first.readText())
            assertEquals(first, SharedInbox.next(folder))
            first.delete()
            assertEquals("druhý", SharedInbox.next(folder)!!.readText())
        } finally {
            folder.deleteRecursively()
        }
    }
}
