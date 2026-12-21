package sessions

import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import java.io.File

/**
 * Requests to the main session's server, over sessions/.control.sock:
 * {"data": "nsclose:drop:<name>" | "nsclose:keep:<name>", "user"?, "user_id"?}.
 * The telegram plugin sends one per tap on a close prompt (after checking who tapped),
 * a session's own server sends one to close itself.
 *
 * Main closes sessions because a session can't finish the job from inside the tmux
 * it is killing. When Main isn't listening, the sender does the work itself.
 */
object Control {
    private val socket get() = File(Config.stateDir, "sessions/.control.sock")
    private val DATA_RE = Regex("""^${CLOSE_PREFIX}(drop|keep):([a-z0-9][a-z0-9_-]{0,31})$""")

    internal fun parse(data: String): Pair<String, String>? = DATA_RE.matchEntire(data)?.destructured?.let { (action, name) -> action to name }

    /** Session side: ask Main to close [s]; do it here if Main isn't there. */
    suspend fun requestDrop(s: NamedSession) {
        if (Ipc.send(socket, json("data" to "${CLOSE_PREFIX}drop:${s.name}").toString())) return
        log("Main isn't listening — closing \"${s.name}\" from inside")
        Sessions.drop(s)
    }

    /** Main side: take requests forever. A second Claude that doesn't poll the bot never opens the socket. */
    suspend fun serve(scope: CoroutineScope) {
        while (!Config.besidePoller()) delay(1000)
        Ipc.listen(socket) { request ->
            // Answered at once: a close takes several Telegram calls, and a session closing itself is gone by the end of it.
            scope.launch {
                try { handle(Json.parseToJsonElement(request).jsonObject) }
                catch (e: Exception) { log("control request failed: ${e.describe()}") }
            }
            Ipc.TAKEN
        }
    }

    private suspend fun handle(request: JsonObject) {
        val (action, name) = parse(request.str("data") ?: "") ?: return log("unknown control request")
        val s = Sessions.byName(name) ?: return log("close request for \"$name\", which is already gone")
        if (action == "drop") { Sessions.drop(s); return }
        Sessions.enqueue(s, "notifications/claude/channel", json(
            "content" to "Keep open",
            "meta" to json(
                "chat_id" to s.chatId, "thread_id" to s.threadId.toString(),
                "user" to request.str("user"), "user_id" to request.str("user_id"),
                "ts" to java.time.Instant.now().toString(), "event" to "close_declined",
            ),
        ))
    }
}
