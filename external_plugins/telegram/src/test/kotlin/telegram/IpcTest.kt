package telegram

import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class IpcTest {
    @Test fun deliversOnlyWhileSomeoneListens() = runBlocking {
        val dir = Files.createTempDirectory("ipc").toFile()
        try {
            val socket = dir.resolve("a.sock")
            assertFalse(Ipc.send(socket, "nobody"))
            repeat(2) { round -> // the second listener takes over the socket file the first one left
                val got = Channel<String>(Channel.UNLIMITED)
                val listener = launch { Ipc.listen(socket) { if (it.startsWith("echo")) it else { got.trySend(it); Ipc.TAKEN } } }
                withTimeout(5_000) { while (!withContext(Dispatchers.IO) { Ipc.send(socket, "ping") }) delay(20) }
                assertEquals("ping", got.receive())
                val big = "ж\\n".repeat(200_000) + round
                assertTrue(withContext(Dispatchers.IO) { Ipc.send(socket, big) })
                assertEquals(big, got.receive())
                val echo = "echo" + big
                assertEquals(echo, withContext(Dispatchers.IO) { Ipc.call(socket, echo, 5_000) })
                listener.cancelAndJoin()
                assertFalse(Ipc.send(socket, "gone"))
            }
        } finally { dir.deleteRecursively() }
        Unit
    }
}
