package app.blogsh.android.model

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import net.schmizz.sshj.DefaultConfig
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.common.Buffer
import net.schmizz.sshj.common.Ed25519KeyFactory
import net.schmizz.sshj.common.KeyType
import net.schmizz.sshj.transport.TransportException
import net.schmizz.sshj.transport.verification.HostKeyVerifier
import net.schmizz.sshj.userauth.UserAuthException
import net.schmizz.sshj.userauth.keyprovider.KeyProvider
import org.bouncycastle.jce.provider.BouncyCastleProvider
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.Security
import java.util.Base64
import java.util.concurrent.TimeUnit

/** What the engine said no to, or what went wrong on the way to it. */
sealed class EngineError : Exception() {
    object NotConfigured : EngineError()
    object NoKey : EngineError()

    /**
     * The server let the connection in and turned the key away: its
     * account has no line for it.
     */
    class KeyNotKnown(
        /**
         * The blog was let in by a code: it has no line to put on the
         * server by hand, and the way back in is to be paired again.
         */
        val paired: Boolean = false,
    ) : EngineError()
    class HostKeyChanged(val fingerprint: String) : EngineError()
    class Refused(val refusal: Refusal) : EngineError()
    class Unreadable(val text: String) : EngineError()

    /**
     * Nobody answered at the server's address. What the network said of
     * it is kept for whoever reads a log, not shown: it is the library's
     * own English.
     */
    class Unreachable(val server: String, val detail: String) : EngineError()

    /**
     * The server answered, and it and the app have no cipher, key
     * exchange, checksum or kind of server key in common.
     */
    class NoCommonCipher(val server: String) : EngineError()

    /** Where on the way to the engine it broke, for the message that says so. */
    class Stage(val stage: String, val error: Throwable) : EngineError()

    override val message: String
        get() {
            return when (this) {
                NotConfigured -> Spoken.say(Word.the_server_is_not_set_up_yet)
                NoKey -> Spoken.say(Word.the_app_has_no_key_yet)
                // Said with what there is to do about it: a line to put on the server, or a new code.
                is KeyNotKnown -> Spoken.say(if (paired) Word.the_server_does_not_know_this_blog_2 else Word.the_server_does_not_know_this_blog)
                is HostKeyChanged -> Spoken.say(Word.the_server_s_key_changed_if_the, fingerprint)
                // The engine’s own sentence here speaks of --yes and of a screen the
                // terminal has; on a phone neither is anything one can do.
                is Refused -> if (refusal.error == "ambiguous_slug") Spoken.say(Word.two_posts_in_different_years_share_this) else refusal.words
                is Unreadable -> Spoken.say(Word.the_engine_did_not_answer_as_data, text)
                is Unreachable -> Spoken.say(Word.the_server_did_not_answer_is_this, server)
                is NoCommonCipher -> Spoken.say(Word.android_no_common_cipher, server)
                is Stage -> "$stage: ${error.message ?: error.javaClass.simpleName}"
            }
        }

    companion object {
        /**
         * What the SSH library throws where one side offers nothing the
         * other knows. It gives that no reason code of its own, so it is
         * told by its words.
         */
        fun isDisagreement(error: Throwable): Boolean = generateSequence(error) { it.cause }.take(8).any {
            it is TransportException && it.message?.startsWith("Unable to reach a settlement") == true
        }
    }
}

/** One file of a delivery: a bare name and its bytes. */
class DeliveryFile(val name: String, val data: ByteArray)

/**
 * The server's key is remembered the first time it is seen and has to be
 * the same every time after -- what ssh itself does with known_hosts.
 */
class TrustOnFirstUse(private val host: String, private val port: Int, private val notes: Notes = BlogShelf.notes) : HostKeyVerifier {
    var changed: String? = null
        private set

    override fun verify(hostname: String, port: Int, key: PublicKey): Boolean {
        val blob = Buffer.PlainBuffer().putPublicKey(key).compactData
        val digest = MessageDigest.getInstance("SHA-256").digest(blob)
        val fingerprint = "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(digest)
        val name = notesKey(host, this.port)
        val known = notes.read(name)
        if (known == null) {
            notes.write(name, fingerprint)
            return true
        }
        if (known == fingerprint) return true
        changed = fingerprint
        return false
    }

    override fun findExistingAlgorithms(hostname: String, port: Int): List<String> = emptyList()

    companion object {
        fun notesKey(host: String, port: Int) = "hostkey.$host:$port"
        fun forget(host: String, port: Int, notes: Notes = BlogShelf.notes) = notes.write(notesKey(host, port), null)
        fun known(host: String, port: Int, notes: Notes = BlogShelf.notes): String? = notes.read(notesKey(host, port))
    }
}

/**
 * One engine command, run on the server through the app's key and the
 * forced command there (scripts/remote.sh, `run`): the argv goes over as
 * one line of JSON, the answer comes back as one object. Nothing here is
 * a shell; the server checks every word before the engine sees it.
 *
 * Every command is a channel of its own on one connection, which is kept
 * between them (`Line`) rather than opened for each.
 */
object Engine {
    /**
     * Android carries a cut-down BouncyCastle under the name "BC"; the SSH
     * library asks for "BC" by name and needs the whole one (Ed25519,
     * X25519). The provider the app brings takes the name over, once.
     */
    fun installCrypto() {
        if (Security.getProvider("BC")?.javaClass == BouncyCastleProvider::class.java) return
        Security.removeProvider("BC")
        Security.addProvider(BouncyCastleProvider())
    }

    /**
     * Runs `./blog.sh <args>` and decodes its answer, or throws the
     * refusal the engine gave -- which is an answer too, just a no.
     */
    suspend inline fun <reified T> call(args: List<String>): T = patiently(waitsItsTurn(args)) { decode(run(args)) }

    /**
     * `of`: a blog other than the open one, asked of its own server --
     * its settings are looked at without it being opened.
     */
    suspend inline fun <reified T> call(args: List<String>, of: String?): T = patiently(waitsItsTurn(args)) { decode(batch(listOf(args), of)[0]) }

    suspend inline fun <reified T> call(vararg args: String): T = call(args.toList())

    /** One answer of a batch, read as `call` reads its own. */
    inline fun <reified T> decode(data: ByteArray): T {
        val element = element(data)
        return try {
            EngineJson.decodeFromJsonElement(kotlinx.serialization.serializer<T>(), element)
        } catch (e: Exception) {
            throw EngineError.Unreadable(String(data, Charsets.UTF_8).take(300).ifEmpty { e.toString() })
        }
    }

    /** The answer as an object, or the refusal it is. */
    fun element(data: ByteArray): JsonElement {
        if (data.isEmpty()) {
            throw EngineError.Unreadable(Spoken.say(Word.the_server_closed_the_connection_without_an))
        }
        val text = String(data, Charsets.UTF_8)
        val element = try {
            EngineJson.parseToJsonElement(text)
        } catch (e: Exception) {
            throw EngineError.Unreadable(text.take(300).ifEmpty { e.toString() })
        }
        if (element is JsonObject && (element["ok"] as? JsonPrimitive)?.content == "false") {
            runCatching { EngineJson.decodeFromJsonElement(Refusal.serializer(), element) }.getOrNull()?.let {
                throw EngineError.Refused(it)
            }
        }
        return element
    }

    suspend fun run(args: List<String>): ByteArray = batch(listOf(args))[0]

    /**
     * Several commands over ONE connection, one after another, an answer
     * for each. A screen that needs three things asks for them here: a
     * connection is the expensive part -- a handshake each -- and a
     * server that counts connections (a firewall's rate limit does) turns
     * the fourth one away. A command that fails ends the batch; what was
     * answered before it is lost with it.
     */
    /**
     * In a test, what stands in for the server: a command's words in, the
     * engine's answer out. Nothing sets it in the app.
     */
    @Volatile
    var stand: ((List<String>) -> ByteArray)? = null

    suspend fun batch(commands: List<List<String>>, of: String? = null): List<ByteArray> {
        // The practice blog answers for itself: it has no server -- the
        // named one, where a blog is named, or else the open one.
        val answers = stand?.let { answer -> commands.map(answer) }
            ?: if ((Blogs.blog(of) ?: Blogs.current)?.isPractice == true) commands.map { Practice.answer(it) } else asked(commands, of)
        // The first screen reads its cards again where a command changed the blog.
        if (commands.any { changesTheBlog(it) }) Desk.wrote()
        return answers
    }

    private suspend fun asked(commands: List<List<String>>, of: String? = null): List<ByteArray> = onTheLine(of = of) { ssh, wary ->
        val answers = mutableListOf<ByteArray>()
        for (args in commands) {
            // Only the first can find the connection dead without having
            // said anything; after it, the connection has just been heard from.
            answers.add(exec(args, ssh, wary = wary && answers.isEmpty(), said = answers.isNotEmpty()))
        }
        answers
    }

    /**
     * A delivery: the files, pictures first and the markdown last, in the
     * receiver's frame (a name, its base64, a line with a dot), ended by a
     * line saying `end` -- scripts/remote.sh's `deliver`. One answer per
     * file comes back; the last is the engine's own for the markdown.
     *
     * `to`: whose delivery it is, where it was not written just now on
     * the open blog's own form. With another blog open by the time it
     * goes, it does not go.
     */
    suspend fun deliver(files: List<DeliveryFile>, to: String? = null): List<ByteArray> {
        val open = Blogs.current
        if (open != null && open.isPractice) {
            // Another blog's delivery does not go to this one either.
            if (to != null && to != open.id) throw CancellationException()
            return Practice.delivered
        }
        val answers = onTheLine(only = to) { ssh, wary -> send(files, ssh, wary) }
        Desk.wrote()
        return answers
    }

    /**
     * A delivery's answers, read: the engine's own for the markdown, which
     * is the last -- or the first no among them, thrown. A picture the
     * receiver would not take ends the delivery.
     */
    fun made(answers: List<ByteArray>): ActionAnswer {
        for (answer in answers) {
            try {
                element(answer)
            } catch (e: EngineError.Unreadable) {
                // Not an object, so not a refusal either.
            }
        }
        val last = answers.lastOrNull() ?: throw EngineError.Unreadable("")
        return decode<ActionAnswer>(last)
    }

    /**
     * A delivery made and read: the files sent, the engine's answer for
     * the markdown. A blog held by another run is waited for, as with
     * every command that writes.
     */
    suspend fun delivered(files: List<DeliveryFile>, to: String? = null): ActionAnswer = patiently(true) { made(deliver(files, to)) }

    /**
     * How long a command that writes waits before asking again of a blog
     * that another run holds: four more askings, a quarter of a minute
     * in all. A build of a large site takes longer than that; by then it
     * is the person's to try again, and the sentence says so.
     */
    val turns = listOf(1_000L, 2_000L, 4_000L, 8_000L)

    /**
     * The command writes a post, so the blog can answer `busy` to it --
     * nothing was written, ask again -- and asking again is safe. The
     * build is not among them: whoever owes it asks again on its own, at
     * its own, longer pace.
     */
    fun waitsItsTurn(args: List<String>): Boolean = when (args.firstOrNull() ?: "") {
        "rebuild" -> false
        "toot", "bluesky" -> true
        // The file of keys has a lock of its own, and says `busy` the same way.
        "pair" -> "--revoke" in args
        else -> changesTheBlog(args)
    }

    /**
     * `work`, asked again while the blog answers that another run holds
     * it -- where the command is one that waits its turn. Any other
     * answer, and a `busy` that outlasts the waiting, is the caller's.
     */
    suspend fun <T> patiently(waits: Boolean, pause: suspend (Long) -> Unit = { delay(it) }, work: suspend () -> T): T {
        var turn = 0
        while (true) {
            try {
                return work()
            } catch (e: EngineError.Refused) {
                if (!waits || e.refusal.error != "busy" || turn >= turns.size) throw e
                pause(turns[turn])
                turn += 1
            }
        }
    }

    /**
     * The request as the forced command reads it: the argv, and -- for
     * the commands that answer in sentences, `check`, `doctor` and what
     * `pair` says no with -- the language the app speaks. An engine that has it says its
     * findings in it; one that has not, or an older one, which reads the
     * argv and nothing else, says them in the blog's own.
     */
    fun request(args: List<String>, lang: String? = Device.language().language): JsonObject = buildJsonObject {
        put("args", JsonArray(args.map { JsonPrimitive(it) }))
        if (args.firstOrNull() in listOf("check", "doctor", "pair") && lang != null && Regex("^[a-z]{2,3}$").matches(lang)) put("lang", JsonPrimitive(lang))
    }

    /**
     * The command changes what the first screen says of the blog: its
     * drafts, its queue, what the trash and the versions hold.
     */
    fun changesTheBlog(args: List<String>): Boolean = when (args.firstOrNull() ?: "") {
        "publish", "unpublish", "delete", "restore", "schedule" -> true
        "queue" -> args.size > 1
        "props" -> args.any { it in listOf("--set", "--rename", "--drop-address", "--restore-version") }
        "empty" -> "--yes" in args
        else -> false
    }

    // ---- The connection

    private val wires = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * Kept for five minutes after its last call: somebody reading through
     * the app asks the server every few seconds, and a server that counts
     * connections stops answering the tenth. See `Line`.
     */
    val line = Line<SSHClient>(
        keep = 300_000, scope = wires,
        open = { door -> connect(door) },
        close = { ssh -> runCatching { ssh.disconnect() } },
    )

    /**
     * Lets go of the kept connection: the app left the screen, or what a
     * connection is opened with was changed.
     */
    fun hangUp() {
        wires.launch { line.drop() }
    }

    /**
     * The connection failed before the call had said anything on it, so
     * nothing was done on the server and the call can be made again.
     */
    private class NothingSaid(val reason: Throwable) : Exception()

    /**
     * Runs `work` on the kept connection, opening one where none is kept.
     * A kept connection can be dead without anybody knowing -- the network
     * changed under it, a router forgot it: if it fails before the call
     * said anything, the call is made once more on a new one. A call that
     * had begun to speak is never repeated; whether a publish arrived is
     * not something to guess at.
     */
    /**
     * `of`: a named blog, open or not, reached where it is -- which a
     * look at its settings asks for. `only` is the other way round: the
     * open blog, and nothing at all where another has been opened since.
     */
    private suspend fun <T> onTheLine(only: String? = null, of: String? = null, work: (SSHClient, Boolean) -> T): T =
        withContext(Dispatchers.IO) { ride(only, of, work) }

    private suspend fun <T> ride(only: String?, of: String?, work: (SSHClient, Boolean) -> T): T {
        // What was written for one blog is never sent to the next: a call
        // meant for a blog that is not the open one any more is called off.
        val found = if (of != null) ServerSettings.of(of) else ServerSettings.load(only = only)
        val settings = found ?: throw if (only != null) CancellationException() else EngineError.NotConfigured
        val door = Door(settings.host, settings.port, settings.user, settings.keyAccount)
        // What became of the call is said to whoever shows the blog as
        // within reach or not: a server nobody answered at is silent
        // until a call gets through to it again.
        val server = Reach.server(door.host, door.port)
        var again = true
        while (true) {
            val hold = try {
                line.take(door)
            } catch (e: Throwable) {
                if (e is EngineError.Unreachable) Reach.shared.nothing(server)
                // It answered, whatever came of it: not out of reach.
                if (e is EngineError.NoCommonCipher) Reach.shared.heard(server)
                // Whose key it was is known here, not where the connection is opened.
                if (e is EngineError.KeyNotKnown && settings.paired) throw EngineError.KeyNotKnown(paired = true)
                throw e
            }
            try {
                val result = work(hold.wire, hold.rested)
                line.give(hold)
                Reach.shared.heard(server)
                return result
            } catch (nothing: NothingSaid) {
                line.give(hold, broken = true)
                if (!again) throw EngineError.Stage("exec (0 bytes so far)", nothing.reason)
                again = false
            } catch (e: Throwable) {
                // Whatever broke, this is not a connection to hand on --
                // except where the engine itself answered and the close
                // after it complained, which never comes here.
                line.give(hold, broken = true)
                throw e
            }
        }
    }

    private fun connect(door: Door): SSHClient {
        val seed = try {
            KeyStore.seed(door.keyAccount)
        } catch (e: Exception) {
            throw EngineError.NoKey
        }
        val trust = TrustOnFirstUse(door.host, door.port)
        val ssh = SSHClient(DefaultConfig())
        // An address nobody answers on is given up after ten seconds:
        // somebody is waiting for the screen.
        ssh.connectTimeout = 10_000
        ssh.timeout = 0
        ssh.addHostKeyVerifier(trust)
        try {
            ssh.connect(door.host, door.port)
            ssh.authPublickey(door.user, provider(seed))
        } catch (e: Exception) {
            runCatching { ssh.disconnect() }
            if (e is UserAuthException) throw EngineError.KeyNotKnown()
            if (e is CancellationException) throw e
            trust.changed?.let { throw EngineError.HostKeyChanged(it) }
            if (EngineError.isDisagreement(e)) throw EngineError.NoCommonCipher(door.host)
            throw EngineError.Unreachable(door.host, e.toString())
        }
        return ssh
    }

    /**
     * Watches a call's first step on a connection that has lain unused:
     * one that has not let the call in after ten seconds is closed, which
     * ends the wait -- and the call is made again on a new one.
     */
    private class Watch(ssh: SSHClient, wary: Boolean, scope: CoroutineScope) {
        @Volatile
        private var done = false
        private val waiting: Job? = if (!wary) null else scope.launch {
            delay(10_000)
            if (!done) runCatching { ssh.disconnect() }
        }

        /** The call was let in: the connection lives. */
        fun letIn() {
            done = true
            waiting?.cancel()
        }
    }

    /**
     * `said`: an earlier command of the same batch has already run on
     * this connection, so a failure here is not one to start over from.
     */
    private fun exec(args: List<String>, ssh: SSHClient, wary: Boolean, said: Boolean): ByteArray {
        val request = request(args).toString() + "\n"
        var answer = ByteArray(0)
        var stage = "exec"
        val watch = Watch(ssh, wary, wires)
        try {
            ssh.startSession().use { session ->
                val command = session.exec("run")
                watch.letIn()
                stage = "write"
                command.outputStream.write(request.toByteArray(Charsets.UTF_8))
                command.outputStream.flush()
                stage = "read"
                answer = command.inputStream.readBytes()
                stage = "close"
                command.join(30, TimeUnit.SECONDS)
            }
        } catch (e: Exception) {
            watch.letIn()
            // The answer may be whole even when the close after it complains.
            if (stage == "close" && answer.isNotEmpty()) return answer
            if (stage == "exec" && !said) throw NothingSaid(e)
            throw EngineError.Stage("$stage (${answer.size} bytes so far)", e)
        }
        return answer
    }

    private fun send(files: List<DeliveryFile>, ssh: SSHClient, wary: Boolean): List<ByteArray> {
        var output = ByteArray(0)
        var stage = "exec"
        val watch = Watch(ssh, wary, wires)
        try {
            ssh.startSession().use { session ->
                val command = session.exec("deliver")
                watch.letIn()
                stage = "write"
                val out = command.outputStream
                // 76 columns and a newline, the way base64 is written on
                // a wire; the receiver strips the breaks before decoding.
                val encoder = Base64.getMimeEncoder(76, "\n".toByteArray())
                for (file in files) {
                    out.write((file.name + "\n").toByteArray(Charsets.UTF_8))
                    out.write(encoder.encode(file.data))
                    out.write("\n.\n".toByteArray())
                }
                out.write("end\n".toByteArray())
                out.flush()
                stage = "read"
                output = command.inputStream.readBytes()
                stage = "close"
                command.join(30, TimeUnit.SECONDS)
            }
        } catch (e: Exception) {
            watch.letIn()
            if (stage == "close" && output.isNotEmpty()) return objects(output)
            if (stage == "exec") throw NothingSaid(e)
            throw EngineError.Stage("$stage (${output.size} bytes so far)", e)
        }
        return objects(output)
    }

    /**
     * The answers as they came: one-line receipts for the pictures, the
     * engine's pretty-printed object for the markdown. Split where a line
     * opens a new object, each piece checked to be one.
     */
    fun objects(output: ByteArray): List<ByteArray> {
        fun whole(text: String): Boolean = runCatching { EngineJson.parseToJsonElement(text) is JsonObject }.getOrDefault(false)
        val found = mutableListOf<ByteArray>()
        val current = StringBuilder()
        for (line in String(output, Charsets.UTF_8).split("\n")) {
            if (line.startsWith("{") && current.isNotEmpty() && whole(current.toString())) {
                found.add(current.toString().toByteArray(Charsets.UTF_8))
                current.clear()
            }
            current.append(line).append("\n")
        }
        if (whole(current.toString())) found.add(current.toString().toByteArray(Charsets.UTF_8))
        return found
    }

    private fun provider(seed: ByteArray): KeyProvider = keyProvider(seed)

    /** An ed25519 key as the SSH library asks for one, from the 32 bytes it is made of. */
    internal fun keyProvider(seed: ByteArray): KeyProvider = object : KeyProvider {
        override fun getPrivate(): PrivateKey = Ed25519KeyFactory.getPrivateKey(seed)
        override fun getPublic(): PublicKey = Ed25519KeyFactory.getPublicKey(KeyStore.publicBytes(seed))
        override fun getType(): KeyType = KeyType.ED25519
    }
}

/**
 * A call the screen itself called off -- it went away, or asked again.
 * Nobody is left to tell, so a screen keeps what it was saying.
 */
val Throwable.isCalledOff: Boolean get() = this is CancellationException

/** The engine's code for the no it gave, where the failure is one. */
val Throwable.refusedAs: String? get() = (this as? EngineError.Refused)?.refusal?.error

/** What to tell a person about a failure. */
val Throwable.said: String get() = message ?: javaClass.simpleName
