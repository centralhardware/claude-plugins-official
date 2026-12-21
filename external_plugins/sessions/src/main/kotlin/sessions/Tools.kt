package sessions

import dev.inmo.tgbotapi.types.buttons.InlineKeyboardButtons.CallbackDataInlineKeyboardButton
import dev.inmo.tgbotapi.types.buttons.InlineKeyboardMarkup
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.*

/** Callback data of the close prompt's buttons. The telegram plugin receives the taps and passes them to [Control]. */
const val CLOSE_PREFIX = "nsclose:"

class Tools(private val scope: CoroutineScope) {
    fun list(): JsonArray = buildJsonArray {
        // No token (a headless run): offer nothing rather than fail, since Claude Code caches an MCP failure for every session.
        if (Config.token.isNullOrBlank()) return@buildJsonArray
        // The side session's own exit: it proposes and the user confirms with a button, unless the user already asked to close.
        if (Sessions.isChild) add(json(
            "name" to "request_close",
            "description" to "Close this side session once its subject is resolved or completed, or when an event=\"close_requested\" message asks you to. " +
                "You write the session summary yourself; it is posted in Main when the session closes. Normally posts a short line in this topic with two buttons: " +
                "close or keep working — nothing closes without the user's tap, and if they keep it open you get an event=\"close_declined\" message. " +
                "With now=true the session closes right away, no buttons: use it when the user explicitly told you to close/end/finish this session " +
                "(\"close it\", \"end the session\", \"we're done, close\"), or for an event=\"close_requested\" message. Never ask the user to confirm an explicit close. " +
                "Without such a request (you just think the subject is done) leave now unset. Don't start new work after calling it.",
            "inputSchema" to json(
                "type" to "object",
                "properties" to json(
                    "summary" to json("type" to "string", "description" to Sessions.SUMMARY_SPEC),
                    "short" to json("type" to "string", "description" to "One sentence for the close prompt in this topic: what was resolved. Plain text. Not needed with now=true."),
                    "now" to json("type" to "boolean", "description" to "Close without asking: the user explicitly asked to close this session, or answering event=\"close_requested\"."),
                ),
                "required" to listOf("summary"),
            ),
        ))
        // Session network: a coordinator (Main or a topic session, never a worker) splits a task across workers.
        if (Sessions.self()?.parent == null) add(json(
            "name" to "spawn_worker",
            "description" to "Session network: start a worker — a separate Claude session in its own topic (🕸 name ← you) — and hand it one part of a " +
                "complicated task. Decide on your own when it pays off — don't ask the user. Split when the task has parts that can progress independently and in " +
                "parallel and each is big (separate repos or services, independent research questions, build-vs-review, several alternatives to compare). " +
                "Don't split small or strictly sequential tasks, a single-file change, or anything you'd finish in a few turns — workers cost a full session each " +
                "and coordination overhead. Use 2–4 workers typically; tell the user in one line that you split and how. You coordinate: split the task, give each worker a self-contained brief (goal, inputs, constraints, what to report back, " +
                "which peers it may need), then wait. Workers message you and each other with send_to_session; each one's final report arrives as an " +
                "event=\"worker_done\" turn when it closes. Up to ${Sessions.MAX_WORKERS} workers; workers can't spawn workers. Closing you closes them.",
            "inputSchema" to json(
                "type" to "object",
                "properties" to json(
                    "name" to json("type" to "string", "description" to "Worker name: 1–32 chars, a-z 0-9 - _ (e.g. research-api)."),
                    "task" to json("type" to "string", "description" to "The worker's full brief; it knows nothing else."),
                    "model" to json("type" to "string", "description" to "Optional model for the new claude: an alias (opus, sonnet, haiku, fable) or a full model id. Omit for the default. Pick a lighter one for simple work, a stronger one for hard work."),
                    "effort" to json("type" to "string", "enum" to Sessions.EFFORTS, "description" to "Optional reasoning effort (claude --effort). Omit for the default."),
                ),
                "required" to listOf("name", "task"),
            ),
        ))
        add(json(
            "name" to "send_to_session",
            "description" to "Session network: send a message to another member of your network — your coordinator, your workers, or sibling workers " +
                "(\"${Sessions.MAIN}\" is the main session; Main and every session can always message each other). It arrives there as a turn with from_session set; a copy is shown in its topic. " +
                "Reply to an inbound from_session message with this tool, not with reply. Keep messages self-contained.",
            "inputSchema" to json(
                "type" to "object",
                "properties" to json(
                    "to" to json("type" to "string", "description" to "Recipient session name (see list_sessions)."),
                    "message" to json("type" to "string"),
                ),
                "required" to listOf("to", "message"),
            ),
        ))
        if (Sessions.isChild) add(json(
            "name" to "list_sessions",
            "description" to "List your session network: coordinator, workers, siblings, and whether each is alive.",
            "inputSchema" to json("type" to "object", "properties" to json()),
        ))
        // Side sessions are spawned by the main session only; a child can't nest them.
        if (!Sessions.isChild) add(json(
            "name" to "spawn_session",
            "description" to "Start a separate Claude session in a new forum topic " +
                "and hand it the message that started the subject. Use when a message in Main opens a new subject that will need a continuous " +
                "back-and-forth: from then on every message in that topic goes to the new session, never to this one.",
            "inputSchema" to json(
                "type" to "object",
                "properties" to json(
                    "chat_id" to json("type" to "string"),
                    "name" to json("type" to "string", "description" to "Session/topic name: 1–32 chars, a-z 0-9 - _ (e.g. visa-run)."),
                    "message" to json("type" to "string", "description" to "The user's opening message, verbatim, delivered to the new session as its first turn."),
                    "message_id" to json("type" to "string", "description" to "message_id of the inbound Main message. Pass it: the original is forwarded natively into the topic instead of being re-posted as text."),
                    "image_path" to json("type" to "string", "description" to "Optional: image_path from the inbound message, passed through."),
                    "attachment_file_id" to json("type" to "string", "description" to "Optional: attachment_file_id from the inbound message, passed through."),
                    "model" to json("type" to "string", "description" to "Optional model for the new claude: an alias (opus, sonnet, haiku, fable) or a full model id. Omit for the default. Pick a lighter one for simple work, a stronger one for hard work."),
                    "effort" to json("type" to "string", "enum" to Sessions.EFFORTS, "description" to "Optional reasoning effort (claude --effort). Omit for the default."),
                ),
                "required" to listOf("chat_id", "name", "message"),
            ),
        ))
        if (!Sessions.isChild) add(json(
            "name" to "restart_session",
            "description" to "Relaunch a side session in its existing topic that is stuck. The server already restarts a session once by itself when it doesn't check in within 3 minutes. " +
                "Kills its tmux, starts a fresh claude there, keeps the topic and any undelivered messages.",
            "inputSchema" to json(
                "type" to "object",
                "properties" to json("name" to json("type" to "string", "description" to "Side session name.")),
                "required" to listOf("name"),
            ),
        ))
        if (!Sessions.isChild) add(json(
            "name" to "end_session",
            "description" to "Close a side session: it writes its own summary (posted in Main), then it is stopped and its topic deleted. Only when the user asks " +
                "for it in Main, or a side session relays that the user explicitly asked it to close — act on that at once, no confirmation. " +
                "A session that merely finished its subject asks the user itself (request_close).",
            "inputSchema" to json(
                "type" to "object",
                "properties" to json("name" to json("type" to "string", "description" to "Side session name.")),
                "required" to listOf("name"),
            ),
        ))
        if (!Sessions.isChild) add(json(
            "name" to "list_sessions",
            "description" to "List the running side sessions (name, topic thread, alive). Check it before spawn_session: a Main message that belongs to one of them should go there with forward_to_session, not start a new one.",
            "inputSchema" to json("type" to "object", "properties" to json()),
        ))
        if (!Sessions.isChild) add(json(
            "name" to "forward_to_session",
            "description" to "Move a message the user posted in Main by mistake into an existing side session: it is delivered there as a normal turn, and a copy is posted in that topic so the user sees where it went.",
            "inputSchema" to json(
                "type" to "object",
                "properties" to json(
                    "chat_id" to json("type" to "string"),
                    "name" to json("type" to "string", "description" to "Side session name (from list_sessions)."),
                    "message" to json("type" to "string", "description" to "The user's message, verbatim."),
                    "message_id" to json("type" to "string", "description" to "message_id of the inbound Main message. Pass it: the original is forwarded natively into the topic instead of being re-posted as text."),
                    "image_path" to json("type" to "string"),
                    "attachment_file_id" to json("type" to "string"),
                ),
                "required" to listOf("chat_id", "name", "message"),
            ),
        ))
    }

    private fun listSessions(): JsonObject {
        val all = if (Sessions.isChild) Sessions.peersOf(Sessions.selfId).mapNotNull { Sessions.byName(it) } else Sessions.load()
        val rows = all.joinToString("\n") {
            "${it.name} thread=${it.threadId} ${if (Sessions.alive(it)) "alive" else "dead"}${it.parent?.let { p -> " worker-of=$p" } ?: ""}"
        }
        val mainRow = if (Sessions.isChild) "${Sessions.MAIN} (main session)\n" else ""
        return text((mainRow + rows).ifBlank { "no side sessions" })
    }

    private suspend fun spawnWorker(args: JsonObject): JsonObject {
        val me = Sessions.selfId
        val self = Sessions.self()
        if (self?.parent != null) return text("workers can't spawn workers; ask your coordinator (${self.parent}) instead", error = true)
        val name = (args.anyStr("name") ?: throw IllegalArgumentException("name required")).lowercase()
        val task = args.anyStr("task")?.takeIf { it.isNotBlank() } ?: throw IllegalArgumentException("task required")
        if (Sessions.workersOf(me).size >= Sessions.MAX_WORKERS) return text("already ${Sessions.MAX_WORKERS} workers; wait for one to finish", error = true)
        val chatId = self?.chatId ?: Config.allowedDms().firstOrNull()
            ?: return text("no chat to open the worker's topic in", error = true)
        val s = Sessions.spawn(scope, name, chatId, parent = me, model = args.anyStr("model")?.ifBlank { null }, effort = args.anyStr("effort")?.ifBlank { null }?.lowercase()).getOrElse { return text("spawn_worker failed: ${it.message}", error = true) }
        val peers = Sessions.peersOf(name).joinToString()
        try {
            Bot.send(chatId, "🕸 Worker \"${s.name}\" of \"$me\". Brief:\n\n$task", s.threadId)
        } catch (e: Exception) { log("worker brief post failed: ${e.describe()}") }
        Sessions.deliverPeer(s.name, me, "You are worker \"${s.name}\" in a session network coordinated by \"$me\". Peers you can message with " +
            "send_to_session: $peers. Work on the brief below; ask the coordinator or peers when blocked. When your part is done, call request_close " +
            "with your final report as the summary — it goes to \"$me\", not to the user.\n\nBrief:\n$task", "task")
        Sessions.watchCheckIn(scope, s)
        return text("worker ${s.name} started (topic thread ${s.threadId}); its brief is queued. Its report arrives as event=\"worker_done\".")
    }

    private suspend fun sendToSession(args: JsonObject): JsonObject {
        val me = Sessions.selfId
        val to = (args.anyStr("to") ?: throw IllegalArgumentException("to required")).lowercase()
        val message = args.anyStr("message")?.takeIf { it.isNotBlank() } ?: throw IllegalArgumentException("message required")
        val peers = Sessions.peersOf(me)
        if (to !in peers) return text("\"$to\" isn't in your network; peers: ${peers.joinToString().ifEmpty { "none" }}", error = true)
        val target = Sessions.byName(to)
        if (target != null && !Sessions.alive(target)) return text("\"$to\" isn't running", error = true)
        Sessions.deliverPeer(to, me, message, "peer_message")
        val chatId = target?.chatId ?: Sessions.byName(me)?.chatId
        if (chatId != null) try {
            Bot.send(chatId, "📨 $me → $to:\n${message.take(1500)}${if (message.length > 1500) "…" else ""}",
                target?.threadId ?: Sessions.mainThread(chatId))
        } catch (e: Exception) { log("peer message mirror failed: ${e.describe()}") }
        return text("delivered to $to")
    }

    private fun handOff(s: NamedSession, chatId: String, message: String, args: JsonObject) {
        val meta = buildJsonObject {
            put("chat_id", chatId); put("thread_id", s.threadId.toString()); put("topic", "🤖 ${s.name}")
            put("ts", java.time.Instant.now().toString()); put("moved_from", "Main")
            args.anyStr("image_path")?.let { put("image_path", it) }
            args.anyStr("attachment_file_id")?.let { put("attachment_file_id", it) }
        }
        Sessions.enqueue(s, "notifications/claude/channel", buildJsonObject { put("content", message); put("meta", meta) })
    }

    /** Native Telegram forward of the Main message into the session's topic; false if no message_id or it failed. */
    private suspend fun forwardOriginal(chatId: String, s: NamedSession, args: JsonObject): Boolean {
        val id = args.anyStr("message_id")?.toLongOrNull() ?: return false
        return runCatching {
            Bot.forward(chatId, id, s.threadId)
        }.isSuccess
    }

    private suspend fun forwardToSession(args: JsonObject): JsonObject {
        val chatId = chatOf(args)
        val name = (args.anyStr("name") ?: throw IllegalArgumentException("name required")).lowercase()
        val message = args.anyStr("message") ?: throw IllegalArgumentException("message required")
        val s = Sessions.byName(name)?.takeIf { Sessions.alive(it) }
            ?: return text("no live side session \"$name\"; running: ${Sessions.load().filter { Sessions.alive(it) }.joinToString { it.name }.ifEmpty { "none" }}", error = true)
        if (!forwardOriginal(chatId, s, args))
            Bot.send(chatId, "↪️ Moved from Main:\n$message", s.threadId)
        handOff(s, chatId, message, args)
        return text("forwarded to session ${s.name}")
    }

    private suspend fun endSession(args: JsonObject): JsonObject {
        val name = args.anyStr("name")?.lowercase() ?: throw IllegalArgumentException("name required")
        val s = Sessions.byName(name) ?: return text("no side session \"$name\"", error = true)
        if (!Sessions.alive(s)) {
            val deleted = Sessions.drop(s)
            return text(if (deleted) "${s.name} wasn't running; closed without a summary" else "${s.name} wasn't running; its topic couldn't be deleted")
        }
        // The session writes its own summary and closes itself (request_close now=true); drop it here only if it hasn't within 3 min.
        Sessions.enqueue(s, "notifications/claude/channel", buildJsonObject {
            put("content", "The user asked in Main to close this session. Call request_close with now=true and your summary.")
            put("meta", buildJsonObject {
                put("chat_id", s.chatId); put("thread_id", s.threadId.toString()); put("event", "close_requested")
                put("ts", java.time.Instant.now().toString())
            })
        })
        scope.launch {
            val deadline = System.currentTimeMillis() + 180_000
            while (System.currentTimeMillis() < deadline && Sessions.alive(s)) delay(1000)
            Sessions.byName(s.name)?.takeIf { Sessions.alive(it) }?.let { Sessions.drop(it) }
        }
        return text("asked ${s.name} to write its summary; it closes when that's done (at most 3 min). Nothing else to do.")
    }

    private suspend fun restartSession(args: JsonObject): JsonObject {
        val name = args.anyStr("name")?.lowercase() ?: throw IllegalArgumentException("name required")
        val s = Sessions.byName(name) ?: return text("no side session \"$name\"", error = true)
        val fresh = Sessions.restart(scope, s).getOrElse { return text("restart_session failed: ${it.message}", error = true) }
        try { Bot.send(s.chatId, "🔄 Session \"${s.name}\" restarted.", s.threadId) } catch (_: Exception) {}
        Sessions.watchCheckIn(scope, fresh, retry = false)
        return text("restarted ${fresh.name}; the server watches its check-in and reports in Main only if it fails.")
    }

    private suspend fun requestClose(args: JsonObject): JsonObject {
        val s = Sessions.self() ?: return text("request_close works only in a side session", error = true)
        val summary = args.anyStr("summary")?.trim()?.ifEmpty { null } ?: throw IllegalArgumentException("summary required")
        Sessions.saveSummary(s.name, summary)
        // Explicit close: no buttons. Main's server does it, after a beat so this result reaches the model first.
        if (args["now"]?.jsonPrimitive?.booleanOrNull == true || s.parent != null) {
            scope.launch { delay(1500); Control.requestDrop(s) }
            return text("summary saved; this session is closing now")
        }
        val short = args.anyStr("short")?.trim()?.ifEmpty { null } ?: "this subject is done."
        val markup = InlineKeyboardMarkup(listOf(listOf(
            CallbackDataInlineKeyboardButton("🗑 Close", "${CLOSE_PREFIX}drop:${s.name}"),
            CallbackDataInlineKeyboardButton("↩️ Keep working", "${CLOSE_PREFIX}keep:${s.name}"),
        )))
        Bot.send(s.chatId, "✅ Looks done: ${short.take(3500)}\n\nClose session \"${s.name}\"?", s.threadId, markup = markup)
        return text("asked the user to confirm closing; wait for their choice")
    }

    private suspend fun spawnSession(args: JsonObject): JsonObject {
        val chatId = chatOf(args)
        val name = (args.anyStr("name") ?: throw IllegalArgumentException("name required")).lowercase()
        val message = args.anyStr("message") ?: throw IllegalArgumentException("message required")
        val s = Sessions.spawn(scope, name, chatId, model = args.anyStr("model")?.ifBlank { null }, effort = args.anyStr("effort")?.ifBlank { null }?.lowercase()).getOrElse { return text("spawn_session failed: ${it.message}", error = true) }
        Bot.send(chatId, "🤖 Session \"${s.name}\" started for this subject. Messages in this topic go to it.", s.threadId)
        forwardOriginal(chatId, s, args)
        // Spooled now; the child drains it once its own server is up (startup grace covers the prompts).
        handOff(s, chatId, message, args)
        Sessions.watchCheckIn(scope, s)
        return text("started session ${s.name} in topic thread ${s.threadId}; the opening message is queued for it. " +
            "The server checks that it comes up (and restarts it once if not); nothing to schedule or wait for.")
    }

    /** Only chats the telegram plugin accepts messages from. */
    private fun chatOf(args: JsonObject): String {
        val chatId = args.anyStr("chat_id") ?: throw IllegalArgumentException("chat_id required")
        if (!Config.isAllowedChat(chatId)) throw IllegalStateException("chat $chatId is not allowlisted — add via /telegram:access")
        return chatId
    }

    private fun text(s: String, error: Boolean = false) =
        json("content" to listOf(json("type" to "text", "text" to s)), "isError" to if (error) true else null)

    suspend fun call(name: String, args: JsonObject): JsonObject = try {
        when (name) {
            "spawn_session" -> spawnSession(args)
            "list_sessions" -> listSessions()
            "spawn_worker" -> spawnWorker(args)
            "send_to_session" -> sendToSession(args)
            "forward_to_session" -> forwardToSession(args)
            "request_close" -> requestClose(args)
            "restart_session" -> restartSession(args)
            "end_session" -> endSession(args)
            else -> text("unknown tool: $name", error = true)
        }
    } catch (e: Exception) {
        text("$name failed: ${e.describe()}", error = true)
    }
}
