package app.blogsh.android.model

import java.io.File
import java.util.UUID

/**
 * What another app shares into this one, kept in the app's own files
 * until the New post form has taken it: a share may come while no blog
 * is open, or to an app the system stops on the way to the form.
 *
 * A share is kept as it came, byte for byte: a text may be UTF-16 or a
 * code page, and it is read as a file from the picker is (`TextFile`).
 */
object SharedInbox {
    val home: File get() = File(Device.files, "shared")

    fun keep(data: ByteArray, at: Long = Now.instant().toEpochMilli(), folder: File = home) {
        folder.mkdirs()
        val name = "%015d-%s".format(at, UUID.randomUUID())
        // Written whole or not at all: what is listed is never a half of a file.
        val part = File(folder, "$name.part")
        part.writeBytes(data)
        part.renameTo(File(folder, "$name.shared"))
    }

    /** The oldest share waiting. It stays until it is finished. */
    fun next(folder: File = home): File? = folder.listFiles { file -> file.name.endsWith(".shared") }?.minByOrNull { it.name }

    /**
     * The oldest share, read and handed to the desk. What cannot be read
     * as the text of a post is said so, and let go of. False where there
     * is nothing to hand on, or one is waiting for the form already.
     */
    fun handOn(folder: File = home): Boolean {
        if (Desk.shared != null) return false
        while (true) {
            val file = next(folder) ?: return false
            try {
                Desk.receive(SharedText(file, TextFile.read(file.inputStream().use(TextFile::bytes))))
                return true
            } catch (e: Exception) {
                file.delete()
                Herald.shared.say((e as? TextFile.NotTaken)?.why?.words ?: TextFile.Failure.Unreadable.words)
            }
        }
    }
}

/** A shared text on its way to the form: read, its file still kept. */
data class SharedText(val file: File, val read: TextFile.Read)
