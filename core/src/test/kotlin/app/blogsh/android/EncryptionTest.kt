package app.blogsh.android

import app.blogsh.android.model.Device
import app.blogsh.android.model.Door
import app.blogsh.android.model.Engine
import app.blogsh.android.model.EngineError
import app.blogsh.android.model.KeyStore
import app.blogsh.android.model.Outbox
import app.blogsh.android.model.Pairing
import app.blogsh.android.model.PairingCode
import app.blogsh.android.model.PairingError
import app.blogsh.android.model.Waiting
import app.blogsh.android.model.WaitingRoom
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/**
 * A server that answers and has nothing in common with the app is said
 * to have done that, and not to have stayed silent.
 */
class EncryptionTest {
    /**
     * It says who it is, lists what it offers and waits -- as far as sshd
     * gets before it gives the connection up. Written by hand: it can
     * offer what no library would.
     */
    private class Stranger(
        exchange: String = "curve25519-sha256",
        hostKey: String = "ssh-ed25519",
        cipher: String = "aes256-gcm@openssh.com",
        checksum: String = "hmac-sha2-256",
    ) : AutoCloseable {
        private val listener = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        private val open = CopyOnWriteArrayList<java.net.Socket>()
        val port: Int get() = listener.localPort

        /** The banner and the list (SSH_MSG_KEXINIT) as they go over the wire. */
        private val greeting: ByteArray = run {
            val payload = ByteArrayOutputStream()
            DataOutputStream(payload).apply {
                writeByte(20)
                write(ByteArray(16))
                for (list in listOf(exchange, hostKey, cipher, cipher, checksum, checksum, "none", "none", "", "")) {
                    writeInt(list.length)
                    writeBytes(list)
                }
                write(ByteArray(5))
            }
            var padding = 8 - (payload.size() + 5) % 8
            if (padding < 4) padding += 8
            val out = ByteArrayOutputStream()
            DataOutputStream(out).apply {
                writeBytes("SSH-2.0-stranger\r\n")
                writeInt(payload.size() + padding + 1)
                writeByte(padding)
                write(payload.toByteArray())
                write(ByteArray(padding))
            }
            out.toByteArray()
        }

        init {
            thread(isDaemon = true) {
                runCatching {
                    while (true) {
                        val socket = listener.accept()
                        open.add(socket)
                        socket.getOutputStream().apply { write(greeting); flush() }
                    }
                }
            }
        }

        override fun close() {
            listener.close()
            open.forEach { it.close() }
        }
    }

    private val nothingInCommon = listOf(
        { Stranger(cipher = "rijndael-cbc@lysator.liu.se") },
        { Stranger(exchange = "mlkem768x25519-sha256,sntrup761x25519-sha512@openssh.com") },
        { Stranger(hostKey = "ssh-xmss@openssh.com") },
        { Stranger(cipher = "aes128-ctr", checksum = "umac-128@openssh.com") },
    )

    @Before
    fun speak() {
        Engine.installCrypto()
        English.speak()
        Device.notes = MemoryNotes()
        KeyStore.stand = { ByteArray(32) { 7 } }
    }

    @After
    fun quiet() {
        KeyStore.stand = null
    }

    @Test
    fun aCallSaysTheServerAnsweredAndCouldNotAgree() = runBlocking {
        for (start in nothingInCommon) {
            start().use { stranger ->
                try {
                    val hold = Engine.line.take(Door("127.0.0.1", stranger.port, "nobody", "a"))
                    Engine.line.give(hold, broken = true)
                    fail("the stranger was agreed with")
                } catch (e: EngineError.NoCommonCipher) {
                    assertEquals("127.0.0.1", e.server)
                    assertEquals(true, e.message.startsWith("The server 127.0.0.1 answered, but it and the app could not agree"))
                }
            }
        }
    }

    @Test
    fun pairingSaysItToo() {
        Stranger(cipher = "rijndael-cbc@lysator.liu.se").use { stranger ->
            val seed = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32) { 7 })
            val code = PairingCode("blogsh://pair?v=1&h=127.0.0.1&p=${stranger.port}&u=nobody&k=$seed")
            try {
                Pairing.handIn("ssh-ed25519 AAAA", "x", code)
                fail("the stranger was agreed with")
            } catch (e: PairingError) {
                assertEquals(PairingError.NoCommonCipher, e)
            }
        }
    }

    @Test
    fun aWaitingPostKeepsWaitingAndSaysWhy() = runBlocking {
        val home = Files.createTempDirectory("held").toFile()
        try {
            WaitingRoom.put(Waiting(id = "one", title = "one", text = "Words."), emptyList(), "b", home)
            val error = EngineError.NoCommonCipher("one.example")
            val outbox = Outbox({ home }, { "b" }) { _, _ -> throw error }
            assertEquals(Outbox.Outcome.Held(error.message), outbox.send(WaitingRoom.all("b", home)[0], "b"))
            assertNull(WaitingRoom.all("b", home)[0].problem)
        } finally {
            home.deleteRecursively()
        }
    }
}
