package app.blogsh.android

import app.blogsh.android.model.EngineJson
import app.blogsh.android.model.Markdown
import app.blogsh.android.model.PostRow
import app.blogsh.android.model.PostState
import app.blogsh.android.model.TagStore
import app.blogsh.android.model.TextFile
import app.blogsh.android.model.Unsent
import app.blogsh.android.model.Waiting
import app.blogsh.android.model.WaitingRoom
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.file.Files

/**
 * The series of a new post: written into the header, kept with what is
 * being written, offered under its field.
 */
class SeriesTest {
    private fun row(slug: String, series: String?, date: String?, state: PostState = PostState.Published) =
        PostRow(slug = slug, year = "2026", date = date, title = slug, type = "text", tags = emptyList(), state = state, scheduled = false, series = series, pinned = false)

    @Test
    fun theHeaderCarriesTheSeries() {
        assertEquals("---\ntitle: T\ntags: a\nseries: Walks: by the river\n---\n\n", Markdown.frontMatter("T", "a", series = " Walks: by the river "))
        assertEquals("---\ntitle: T\n---\n\n", Markdown.frontMatter("T", "", series = "  "))
        assertEquals("---\nseries: Walks\n---\n\ntext\n", Markdown.file("", "", "text", series = "Walks"))
    }

    @Test
    fun aSeriesAloneIsSomethingToKeepAndGoesWithThePost() {
        val notes = MemoryNotes()
        Unsent(series = "Walks").keep("b", notes)
        assertEquals("Walks", Unsent.kept("b", notes)?.series)
        // Another series is other writing: what was sent does not forget it.
        Unsent.forget("b", Unsent(series = "Old"), notes)
        assertEquals("Walks", Unsent.kept("b", notes)?.series)

        val home = Files.createTempDirectory("series").toFile()
        try {
            WaitingRoom.put(Waiting(id = "one", text = "Words.", series = "Walks"), emptyList(), "b", home)
            val markdown = WaitingRoom.delivery(WaitingRoom.all("b", home)[0], "b", home).last().data.toString(Charsets.UTF_8)
            assertEquals(true, "\nseries: Walks\n" in markdown)
        } finally {
            home.deleteRecursively()
        }
    }

    @Test
    fun aPostKeptBeforeThereWasASeriesIsStillRead() {
        assertNull(EngineJson.decodeFromString(Unsent.serializer(), """{"title":"T","tags":"","text":"x","at":0}""").series)
        assertNull(EngineJson.decodeFromString(Waiting.serializer(), """{"id":"one","title":"T","text":"x"}""").series)
    }

    @Test
    fun aFileGivesItsSeries() {
        val read = TextFile.read("---\nseries: \"Walks\"\nseries_part: 3\n---\n\nText.")
        assertEquals("Walks", read.series)
        assertEquals("Text.", read.body)
    }

    @Test
    fun theSeriesWrittenIntoLastComeFirst() {
        val all = TagStore.countedSeries(
            listOf(
                row("a", "Old", "2020-01-01T10:00:00+01:00"),
                row("b", "Old", "2020-02-01T10:00:00+01:00"),
                row("c", "Queued", "2027-01-01T10:00:00+01:00", PostState.Draft),
                row("d", "Walks", "2026-01-01T10:00:00+01:00"),
                row("e", null, "2026-02-01T10:00:00+01:00"),
            ),
        )
        assertEquals(listOf("Queued", "Walks", "Old"), TagStore.suggestSeries("", from = all).map { it.name })
        assertEquals(2, all.last().count)
        assertEquals(listOf("Walks"), TagStore.suggestSeries("wa", from = all).map { it.name })
        assertFalse(TagStore.suggestSeries("walks", from = all).isNotEmpty())
    }
}
