package sessions

import kotlinx.coroutines.*
import java.io.ByteArrayOutputStream
import java.io.File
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
 * One message per connection over a Unix socket: a line of JSON, answered with one
 * byte once the listener has it. The same file is in the telegram and the sessions
 * plugin (a plugin can't share sources with another), so change both.
 */
object Ipc {
    private const val ACK_TIMEOUT_MS = 3_000L

    /** True when a listener took [message]; false when nobody is there, and the caller keeps it. */
    fun send(socket: File, message: String): Boolean {
        if (!socket.exists()) return false
        return try {
            SocketChannel.open(UnixDomainSocketAddress.of(socket.path)).use { ch ->
                val out = ByteBuffer.wrap((message + "\n").toByteArray())
                while (out.hasRemaining()) ch.write(out)
                ch.configureBlocking(false)
                Selector.open().use { sel ->
                    ch.register(sel, SelectionKey.OP_READ)
                    sel.select(ACK_TIMEOUT_MS) > 0 && ch.read(ByteBuffer.allocate(1)) == 1
                }
            }
        } catch (_: Exception) { false } // a socket file left by a dead server refuses the connection
    }

    /** Listens until cancelled. [take] must only queue the message: the sender waits for it. */
    suspend fun listen(socket: File, take: (String) -> Unit) = withContext(Dispatchers.IO) {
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
                                take(line)
                                it.write(ByteBuffer.wrap(byteArrayOf(1)))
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
