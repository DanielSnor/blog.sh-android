package app.blogsh.android.model

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/**
 * A finished text taken into the New post form from a file: one written
 * elsewhere -- dictated, kept in a cloud folder, come back to more than
 * once -- which was carried over through the clipboard until now. The
 * file is read and left as it is; nothing goes back into it.
 *
 * Where the file opens with a header between two `---`, its `title`,
 * `tags` and `series` are read out, for the form's own fields, and the
 * rest of the header is left behind -- the form writes the header the
 * blog gets, and the blog reads one. Where there is no title there, a
 * heading of the first level that opens the text is the title. Anything
 * else is the post's text: a title is not guessed from a line that is
 * not a heading.
 */
object TextFile {
    /** What was read: the text, and what a header said of it. */
    data class Read(
        val title: String? = null, val tags: String? = null, val body: String, val series: String? = null,
        /**
         * The title was a heading of the text, taken out of it, and not a
         * line of a header: where it cannot go to a title that is written
         * already, it goes back where it stood.
         */
        val fromHeading: Boolean = false,
    ) {
        /**
         * What a field of the form holds once the file was taken: a
         * field written in is left as it is, an empty one takes what
         * the header said.
         */
        fun filling(field: String, said: String?): String = if (field.isBlank() && said != null) said else field

        /** What goes into the text of a form whose title field holds this. */
        fun textFor(written: String): String = when {
            !fromHeading || title == null || written.isBlank() -> body
            body.isEmpty() -> "# $title"
            else -> "# $title\n\n$body"
        }
    }

    enum class Failure(private val sentence: Word) {
        Unreadable(Word.the_file_could_not_be_read),

        /** Not plain text: a document of a word processor, or anything else. */
        NotText(Word.this_file_is_not_plain_text_a),
        Empty(Word.there_is_no_text_in_the_file),
        TooLarge(Word.the_file_is_too_large_to_be);

        /** The sentence for it, in the reader's language. */
        val words: String get() = Spoken.say(sentence)
    }

    /** The file was not taken, and why. */
    class NotTaken(val why: Failure) : Exception(why.name)

    /**
     * What the picker is asked for: plain text and Markdown -- and a
     * file its keeper calls nothing in particular, which is what a
     * Markdown file is to many of them. A word processor's document has
     * a kind of its own, and stays grey there; whether a file of no
     * kind is text is seen once it is read.
     */
    val KINDS = arrayOf("text/plain", "text/markdown", "text/x-markdown", "application/octet-stream")

    /** More than this is no post's text; a file that large was picked by mistake. */
    const val CEILING = 1_000_000

    /**
     * The file the picker lent, read whole -- and no further than a text
     * can be long. Each app opens the file its own way; a file that
     * would not open is `Failure.Unreadable`.
     */
    fun bytes(stream: InputStream): ByteArray {
        val held = ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        while (held.size() <= CEILING) {
            val count = stream.read(buffer)
            if (count < 0) break
            held.write(buffer, 0, count)
        }
        return held.toByteArray()
    }

    fun read(data: ByteArray): Read {
        if (data.size > CEILING) throw NotTaken(Failure.TooLarge)
        val text = text(data) ?: throw NotTaken(Failure.NotText)
        val read = read(text)
        if (read.body.isEmpty() && read.title == null && read.tags == null && read.series == null) throw NotTaken(Failure.Empty)
        return read
    }

    /**
     * The bytes as text, whatever wrote them: UTF-8 with its mark or
     * without, UTF-16 with its mark or without, and -- for a file from
     * an older Windows -- the code pages Central and Western Europe
     * wrote in. Null for what is not text at all.
     */
    fun text(data: ByteArray): String? {
        fun starts(vararg bytes: Int) = data.size >= bytes.size && bytes.indices.all { data[it] == bytes[it].toByte() }
        var text = when {
            starts(0xEF, 0xBB, 0xBF) -> decoded(data, Charsets.UTF_8, from = 3)
            starts(0xFF, 0xFE) || starts(0xFE, 0xFF) -> decoded(data, Charsets.UTF_16)
            else -> unmarkedUtf16(data) ?: decoded(data, Charsets.UTF_8)
                // Not UTF-8: a code page. Central Europe's first -- it is what this
                // app's blogs are written in -- and each only where every byte is a letter of it.
                ?: listOf("windows-1250", "windows-1252", "ISO-8859-2").firstNotNullOfOrNull { name ->
                    runCatching { Charset.forName(name) }.getOrNull()?.let { decoded(data, it) }
                }
        } ?: return null
        if (text.startsWith("﻿")) text = text.drop(1)
        // What a word processor saves under a text file's name, and
        // anything with a byte no text has.
        if (text.startsWith("{\\rtf") || text.contains('\u0000')) return null
        return text.replace("\r\n", "\n").replace("\r", "\n")
    }

    /** The bytes in this encoding, or null where a byte among them is none of its letters. */
    private fun decoded(data: ByteArray, charset: Charset, from: Int = 0): String? = runCatching {
        charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(data, from, data.size - from)).toString()
    }.getOrNull()

    /**
     * UTF-16 written without its mark: every other byte of a text in
     * Latin letters is a zero there, and which half says which end comes
     * first. Read as UTF-8, such a file would pass for text full of
     * bytes no text has.
     */
    private fun unmarkedUtf16(data: ByteArray): String? {
        if (data.size < 4 || data.size % 2 != 0) return null
        var even = 0
        var odd = 0
        val looked = minOf(data.size, 4096)
        for (at in 0 until looked) {
            if (data[at] != 0.toByte()) continue
            if (at % 2 == 0) even += 1 else odd += 1
        }
        val half = looked / 2
        if (odd * 10 > half * 3 && even * 10 < half) return decoded(data, Charsets.UTF_16LE)
        if (even * 10 > half * 3 && odd * 10 < half) return decoded(data, Charsets.UTF_16BE)
        return null
    }

    /**
     * The text taken apart: a header, where the text opens with one and
     * closes it, gives its title, its tags and its series and is gone from the text.
     * A `---` that nothing closes is a line of the text.
     */
    fun read(text: String): Read {
        val lines = text.split("\n")
        fun isFence(line: String) = line.trim(' ', '\t') == "---"
        val end = if (isFence(lines.first())) lines.drop(1).indexOfFirst(::isFence) + 1 else 0
        if (end <= 0) return headed(Read(body = text.trim()))
        val header = lines.subList(1, end)
        return headed(Read(title(header), tags(header), lines.drop(end + 1).joinToString("\n").trim(), series(header)))
    }

    /**
     * A text that opens with a heading of the first level -- `# Title`,
     * nothing before it but blank lines -- names itself: the heading is
     * the title and is gone from the text, so that it is not printed twice
     * once the blog sets the title above it. A title the header gave
     * stands; the heading is then part of the text. A heading of a lower
     * level, and a `#` that no space follows (a hashtag), are not titles.
     */
    private fun headed(read: Read): Read {
        if (read.title != null) return read
        val lines = read.body.split("\n")
        val first = lines.first()
        if (!first.startsWith("# ")) return read
        // The closing marks of the heading's other spelling, `# Title #`, are
        // marks only with a space before them: `C#` is a word.
        val title = first.drop(2).trim().replace(Regex("(^|[ \t]+)#+$"), "")
        if (title.isEmpty()) return read
        return read.copy(title = title, body = lines.drop(1).joinToString("\n").trim(), fromHeading = true)
    }

    /**
     * What a text that came whole into an empty form holds, where it is
     * Markdown that names itself: pasted, it fills the form's fields as a
     * file does. Null for a text that came letter by letter (a single
     * character), into a form that had words in it, or that names nothing.
     */
    fun arrival(before: String, now: String): Read? {
        if (before.isNotBlank() || now.length <= 1) return null
        val read = read(now)
        return read.takeIf { it.title != null || it.tags != null || it.series != null }
    }

    /** What stands after `key:` on its own line of the header, and where. */
    private fun value(key: String, header: List<String>): Pair<Int, String>? {
        val at = header.indexOfFirst { it.startsWith("$key:") }
        return if (at < 0) null else at to header[at].drop(key.length + 1).trim(' ', '\t')
    }

    private fun unquoted(value: String): String {
        if (value.length < 2 || value.first() != value.last() || value.first() !in "\"'") return value
        return value.substring(1, value.length - 1).trim(' ', '\t')
    }

    private fun title(header: List<String>): String? = value("title", header)?.let { unquoted(it.second) }?.ifEmpty { null }

    private fun series(header: List<String>): String? = value("series", header)?.let { unquoted(it.second) }?.ifEmpty { null }

    /**
     * The tags as the form's field holds them, comma separated --
     * whether the header lists them on the line, in brackets, or one to
     * a line under it.
     */
    private fun tags(header: List<String>): String? {
        val (at, said) = value("tags", header) ?: return null
        val raw = if (said.isEmpty()) {
            header.drop(at + 1).takeWhile { it.trim(' ', '\t').startsWith("-") }.map { it.trim(' ', '\t').drop(1) }
        } else {
            (if (said.startsWith("[") && said.endsWith("]")) said.substring(1, said.length - 1) else said).split(",")
        }
        val tags = raw.map { unquoted(it.trim(' ', '\t')) }.map { it.removePrefix("#") }.filter { it.isNotEmpty() }
        return if (tags.isEmpty()) null else tags.joinToString(", ")
    }
}
