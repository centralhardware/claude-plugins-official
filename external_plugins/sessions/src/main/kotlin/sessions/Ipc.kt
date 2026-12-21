package sessions

import kotlinx.coroutines.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.Channels
import java.nio.channels.ClosedByInterruptException
import java.nio.channels.SelectionKey
import java.nio.channels.Selector
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel

/**
 * One exchange per connection over a Unix socket: a line of JSON, answered with a
 * line. The same file is in the telegram and the sessions plugin (a plugin can't
 * share sources with another), so change both.
 */
object Ipc {
    /** The answer to a message that was only queued. */
    const val TAKEN = "ok"

    /** True when a listener took [message]; false when nobody is there, and the caller keeps it. */
    fun send(socket: File, message: String): Boolean = try { call(socket, message, 3_000) == TAKEN } catch (_: Exception) { false }

    /** The listener's answer. Throws when nobody listens (a dead server's socket file refuses the connection) or the answer takes too long. */
    fun call(socket: File, message: String, timeoutMs: Long): String =
        SocketChannel.open(UnixDomainSocketAddress.of(socket.path)).use { ch ->
            val out = ByteBuffer.wrap((message + "\n").toByteArray())
            while (out.hasRemaining()) ch.write(out)
            ch.configureBlocking(false)
            val answer = ByteArrayOutputStream()
            val buffer = ByteBuffer.allocate(8192)
            val deadline = System.currentTimeMillis() + timeoutMs
            Selector.open().use { sel ->
                ch.register(sel, SelectionKey.OP_READ)
                while (true) {
                    val left = deadline - System.currentTimeMillis()
                    if (left <= 0 || sel.select(left) == 0) throw IOException("no answer within ${timeoutMs / 1000} s")
                    sel.selectedKeys().clear()
                    if (ch.read(buffer.clear()) < 0) throw IOException("connection closed without an answer")
                    answer.write(buffer.array(), 0, buffer.position())
                    val text = answer.toByteArray()
                    if (text.isNotEmpty() && text.last() == '\n'.code.toByte()) return@use String(text, Charsets.UTF_8).trimEnd('\n')
                }
                @Suppress("UNREACHABLE_CODE") ""
            }
        }

    /** Listens until cancelled. [answer] runs once per message, several at a time, while the sender waits. */
    suspend fun listen(socket: File, answer: suspend (String) -> String) = withContext(Dispatchers.IO) {
        socket.parentFile.mkdirs()
        socket.delete() // left over from the previous server
        ServerSocketChannel.open(StandardProtocolFamily.UNIX).use { server ->
            server.bind(UnixDomainSocketAddress.of(socket.path))
            supervisorScope {
                while (isActive) {
                    val ch = try { runInterruptible { server.accept() } }
                        // Cancelling interrupts accept(), which NIO reports in its own way.
                        catch (e: ClosedByInterruptException) { throw CancellationException("listener stopped", e) }
                    launch {
                        try {
                            ch.use {
                                val line = runInterruptible { readLine(it) } ?: return@launch
                                val out = ByteBuffer.wrap((answer(line) + "\n").toByteArray())
                                while (out.hasRemaining()) it.write(out)
                            }
                        } catch (e: CancellationException) { throw e } catch (e: Exception) { log("socket ${socket.name}: ${e.message}") }
                    }
                }
            }
        }
    }

    /** Null when the sender hung up before finishing the line. */
    private fun readLine(ch: SocketChannel): String? {
        val input = Channels.newInputStream(ch).buffered()
        val line = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b < 0) return null
            if (b == '\n'.code) return line.toString(Charsets.UTF_8)
            line.write(b)
        }
    }
}
