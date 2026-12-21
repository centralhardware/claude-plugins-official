package sessions

import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Requests for the main session's server, as files in sessions/.control/:
 * {"data": "nsclose:drop:<name>" | "nsclose:keep:<name>", "user"?, "user_id"?}.
 * The telegram plugin writes one per tap on a close prompt (after checking who tapped),
 * a session's own server writes one to close itself.
 *
 * Main closes sessions because a session can't finish the job from inside the
 * tmux it is killing. Deleting the file claims the request, so when nobody has
 * taken it after [CLAIM_MS] the writer deletes it and does the work itself.
 */
object Control {
    const val CLAIM_MS = 10_000L
    private val dir get() = File(Config.stateDir, "sessions/.control")
    private val DATA_RE = Regex("""^${CLOSE_PREFIX}(drop|keep):([a-z0-9][a-z0-9_-]{0,31})$""")

    internal fun parse(data: String): Pair<String, String>? = DATA_RE.matchEntire(data)?.destructured?.let { (action, name) -> action to name }

    /** Session side: ask Main to close [s]; do it here if Main isn't there. */
    suspend fun requestDrop(s: NamedSession) {
        dir.mkdirs()
        val base = "%020d-%d".format(System.nanoTime(), ProcessHandle.current().pid())
        val file = File(dir, "$base.json")
        val tmp = File(dir, "$base.tmp")
        tmp.writeText(json("data" to "${CLOSE_PREFIX}drop:${s.name}").toString())
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE)
        val deadline = System.currentTimeMillis() + CLAIM_MS
        while (System.currentTimeMillis() < deadline) {
            if (!file.exists()) return
            delay(300)
        }
        if (Files.deleteIfExists(file.toPath())) {
            log("Main didn't take the close request — closing \"${s.name}\" from inside")
            Sessions.drop(s)
        }
    }

    /** Main side: take requests forever. A server of a session or of a second, non-polling Claude leaves them alone. */
    suspend fun serve(scope: CoroutineScope) {
        while (currentCoroutineContext().isActive) {
            val files = dir.listFiles { f -> f.name.endsWith(".json") }?.sortedBy { it.name }.orEmpty()
            if (files.isNotEmpty() && Config.besidePoller()) for (f in files) try {
                val request = f.readText()
                if (Files.deleteIfExists(f.toPath())) handle(scope, Json.parseToJsonElement(request).jsonObject)
            } catch (e: Exception) { log("control request ${f.name} failed: ${e.describe()}") }
            delay(300)
        }
    }

    private fun handle(scope: CoroutineScope, request: JsonObject) {
        val (action, name) = parse(request.str("data") ?: "") ?: return log("unknown control request")
        val s = Sessions.byName(name) ?: return log("close request for \"$name\", which is already gone")
        if (action == "drop") { scope.launch { Sessions.drop(s) }; return }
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
