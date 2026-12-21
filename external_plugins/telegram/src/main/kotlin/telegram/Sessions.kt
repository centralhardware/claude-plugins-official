package telegram

import dev.inmo.tgbotapi.extensions.api.chat.forum.createForumTopic
import dev.inmo.tgbotapi.extensions.api.chat.forum.deleteForumTopic
import dev.inmo.tgbotapi.types.MessageThreadId
import dev.inmo.tgbotapi.types.message.HTMLParseMode
import dev.inmo.tgbotapi.extensions.api.send.sendMessage
import dev.inmo.tgbotapi.extensions.api.send.setMessageReaction
import dev.inmo.tgbotapi.types.reactions.Reaction
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.*
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

/**
 * Named side sessions, started by the main session (spawn_session): a separate `claude` in its own tmux session,
 * bound to one forum topic of the DM.
 *
 * Telegram allows one getUpdates consumer per token, so the main server keeps
 * polling for everyone. Inbound for a bound topic is not sent to the main
 * session but handed as {method, params} to the side session's own server, over
 * its socket sessions/<name>.sock or, while it isn't up, as files in
 * sessions/<name>/. That server runs in child mode (TELEGRAM_SESSION_NAME set):
 * it never polls, passes those messages into its MCP connection, and sends
 * replies straight to Telegram, defaulting to its topic.
 */
@Serializable
data class NamedSession(
    val name: String, val chatId: String, val threadId: Long, val tmux: String, val createdAt: Long,
    /** Session network: the coordinator that spawned this worker ("main" for Main), null for an ordinary topic session. */
    val parent: String? = null,
    /** Launch options picked at spawn time (claude --model / --effort); null = the CLI default. Kept across restarts. */
    val model: String? = null,
    val effort: String? = null,
    /** Claude Code session ids, one per launch: their transcripts say what the session really ran on. */
    val sessionIds: List<String> = emptyList(),
)

object Sessions {
    private val file get() = File(Config.stateDir, "sessions.json")
    private val spoolRoot get() = File(Config.stateDir, "sessions")
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }
    private val lock = Any()

    val NAME_RE = Regex("""^[a-z0-9][a-z0-9_-]{0,31}$""")
    /** An alias (opus, sonnet, haiku, fable) or a full model id, optionally with a [1m] suffix. */
    val MODEL_RE = Regex("""^[A-Za-z0-9][A-Za-z0-9._:/-]{0,79}(\[[a-z0-9]+])?$""")
    val EFFORTS = listOf("low", "medium", "high", "xhigh", "max")

    /** Set in a side session's server: the name it serves. */
    val selfName: String? = System.getenv("TELEGRAM_SESSION_NAME")?.trim()?.ifBlank { null }
    val isChild get() = selfName != null

    /** Side session: the tmux session Main runs in, to find it among the ListAgents peers. */
    val mainTmux: String get() = System.getenv("TELEGRAM_MAIN_TMUX")?.ifBlank { null } ?: "claude"

    fun load(): List<NamedSession> = synchronized(lock) {
        try { json.decodeFromString(ListSerializer(NamedSession.serializer()), file.readText()) } catch (_: Exception) { emptyList() }
    }

    private fun save(list: List<NamedSession>) = synchronized(lock) {
        val tmp = File(file.parentFile, "sessions.json.tmp")
        tmp.writeText(json.encodeToString(ListSerializer(NamedSession.serializer()), list))
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    fun byThread(chatId: String, threadId: Long?): NamedSession? =
        threadId?.let { t -> load().firstOrNull { it.chatId == chatId && it.threadId == t } }

    fun byName(name: String): NamedSession? = load().firstOrNull { it.name == name }

    fun self(): NamedSession? = selfName?.let { byName(it) }

    // ── Network ──────────────────────────────────────────────────────────────

    /** Name the main session goes by inside a network; its spool is sessions/main/. */
    const val MAIN = "main"
    const val MAX_WORKERS = 8

    /** This server's identity in a network. */
    val selfId: String get() = selfName ?: MAIN

    fun workersOf(coordinator: String) = load().filter { it.parent == coordinator }

    /** The coordinator a session's network hangs off: its parent if it's a worker, else itself. */
    fun rootOf(id: String): String = byName(id)?.parent ?: id

    /** Everyone [id] may message: its coordinator, its workers and its sibling workers. */
    fun peersOf(id: String): List<String> {
        // Main reaches every session and every session reaches Main; otherwise messages stay inside one network.
        if (id == MAIN) return load().map { it.name }
        val root = rootOf(id)
        return (listOf(MAIN, root) + workersOf(root).map { it.name }).distinct().filter { it != id }
    }

    /** The socket a session's telegram server listens on. */
    fun socketOf(id: String) = File(spoolRoot, "$id.sock")

    /**
     * Hands a notification to any network member, Main included: over its socket, or as a
     * file in its spool when it isn't listening (still starting, restarting, or on an older version).
     */
    fun enqueueTo(id: String, method: String, params: JsonObject) {
        val message = buildJsonObject { put("method", method); put("params", params) }.toString()
        if (Ipc.send(socketOf(id), message)) return
        val dir = File(spoolRoot, id).apply { mkdirs() }
        val base = "%020d-%d".format(System.nanoTime(), ProcessHandle.current().pid())
        val tmp = File(dir, "$base.tmp")
        tmp.writeText(message)
        Files.move(tmp.toPath(), File(dir, "$base.json").toPath(), StandardCopyOption.ATOMIC_MOVE)
    }

    /** Peer message as a channel turn: meta.from_session names the sender, event says what kind. */
    fun deliverPeer(to: String, from: String, text: String, event: String) {
        val target = byName(to)
        val chatId = target?.chatId ?: byName(from)?.chatId ?: return
        enqueueTo(to, "notifications/claude/channel", buildJsonObject {
            put("content", text)
            put("meta", buildJsonObject {
                put("chat_id", chatId)
                (target?.threadId ?: mainThread(chatId))?.let { put("thread_id", it.toString()) }
                put("from_session", from); put("event", event)
                put("ts", java.time.Instant.now().toString())
            })
        })
    }

    // ── Spool ────────────────────────────────────────────────────────────────

    /** Parent side: queue one MCP notification for the side session. */
    fun enqueue(s: NamedSession, method: String, params: JsonObject) = enqueueTo(s.name, method, params)

    /**
     * Hands every notification for [name] to [handle], forever: what arrives on its socket (which also
     * takes the sessions plugin's requests, see [Api]), and the files left in its spool. Files go first, since they were written before a message sent just now.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    suspend fun receive(name: String, handle: suspend (String, JsonObject) -> Unit): Unit = coroutineScope {
        val inbox = Channel<String>(Channel.UNLIMITED)
        suspend fun deliver(message: String) = try {
            val o = Json.parseToJsonElement(message).jsonObject
            handle(o["method"]!!.jsonPrimitive.content, o["params"]!!.jsonObject)
        } catch (e: CancellationException) { throw e } catch (e: Exception) { log("message for \"$name\" not delivered: ${e.describe()}") }
        suspend fun deliverFiles() {
            for (f in File(spoolRoot, name).listFiles { f -> f.name.endsWith(".json") }?.sortedBy { it.name }.orEmpty()) {
                deliver(f.readText())
                f.delete()
            }
        }
        deliverFiles()
        // Without a socket every sender falls back to files, so a failure here only costs speed.
        launch {
            try { Ipc.listen(socketOf(name)) { message ->
                val request = try { Json.parseToJsonElement(message).jsonObject } catch (_: Exception) { null }
                if (request?.containsKey("api") == true) Api.handle(request).toString()
                else { inbox.trySend(message); Ipc.TAKEN }
            } }
            catch (e: CancellationException) { throw e } catch (e: Exception) { log("no socket for \"$name\", using files: ${e.describe()}") }
        }
        while (isActive) {
            // select, not withTimeout: a timeout can't lose a message that was just received.
            val message = select<String?> { inbox.onReceive { it }; onTimeout(1000) { null } }
            deliverFiles()
            message?.let { deliver(it) }
        }
    }

    // ── Lifecycle ────────────────────────────────────────────────────────────

    private fun tmux(vararg args: String): Boolean = try {
        val p = ProcessBuilder("tmux", *args).redirectErrorStream(true)
            .redirectInput(ProcessBuilder.Redirect.from(File("/dev/null"))).start()
        val out = p.inputStream.bufferedReader().readText().trim()
        (p.waitFor() == 0).also { ok ->
            // has-session failing is the normal "not alive" answer, not an error.
            if (!ok && args.firstOrNull() != "has-session") log("tmux ${args.firstOrNull()} exited ${p.exitValue()}: $out")
        }
    } catch (e: Exception) {
        log("tmux ${args.firstOrNull()} failed: $e"); false
    }

    fun alive(s: NamedSession) = tmux("has-session", "-t", "=${s.tmux}")

    private fun sh(s: String) = "'" + s.replace("'", "'\\''") + "'"

    /** Same command the watchdog launches the main session with. */
    private val launchCmd get() = Config.env("TELEGRAM_SESSION_LAUNCH_CMD")
        ?: "claude --dangerously-load-development-channels plugin:telegram@centralhardware-plugins"

    /** How long startup may take: the prompts are answered, and a side session's server holds its spool, at most this long. */
    const val startupGraceMs = 24_000L

    /** Creates the topic, registers it, starts claude. Returns the session or an error text. */
    suspend fun spawn(
        scope: CoroutineScope, name: String, chatId: String, parent: String? = null,
        model: String? = null, effort: String? = null,
    ): Result<NamedSession> = runCatching {
        require(NAME_RE.matches(name)) { "Name must be 1–32 chars: a-z, 0-9, - or _." }
        require(model == null || MODEL_RE.matches(model)) { "Bad model \"$model\": use an alias (opus, sonnet, haiku, fable) or a full model id." }
        require(effort == null || effort in EFFORTS) { "Bad effort \"$effort\": one of ${EFFORTS.joinToString()}." }
        require(name != MAIN) { "\"$MAIN\" is reserved." }
        byName(name)?.let { if (alive(it)) error("Session \"$name\" already exists.") else remove(name) }
        val title = if (parent != null) "🕸 $name ← $parent" else "🤖 $name"
        val topic = Tg.bot.createForumTopic(chatIdOf(chatId), title.take(128), dev.inmo.tgbotapi.types.ForumTopic.CYAN)
        val s = NamedSession(name, chatId, topic.messageThreadId.long, "tg-$name", System.currentTimeMillis(), parent, model, effort)
        launch(scope, s)
    }

    /**
     * Relaunches claude for an existing binding in the same topic — for a session
     * whose Telegram server never came up. Undelivered spooled messages are kept.
     */
    fun restart(scope: CoroutineScope, s: NamedSession): Result<NamedSession> = runCatching {
        tmux("kill-session", "-t", "=${s.tmux}")
        launch(scope, s.copy(createdAt = System.currentTimeMillis()), clearSpool = false)
    }

    /** Registers [session] under a new Claude Code session id and starts it. */
    private fun launch(scope: CoroutineScope, session: NamedSession, clearSpool: Boolean = true): NamedSession {
        val sessionId = UUID.randomUUID().toString()
        val s = session.copy(sessionIds = session.sessionIds + sessionId)
        val name = s.name
        save(load().filter { it.name != name } + s)
        if (clearSpool) File(spoolRoot, name).deleteRecursively()

        // tmux's -e isn't in every version; pass the env through the shell instead.
        val env = buildList {
            add("TELEGRAM_SESSION_NAME=$name")
            add("CLAUDE_TMUX_SESSION=${s.tmux}")
            add("TELEGRAM_MAIN_TMUX=${Config.tmuxSession}")
            Config.token?.let { add("TELEGRAM_BOT_TOKEN=$it") }
            System.getenv("CLAUDE_CONFIG_DIR")?.let { add("CLAUDE_CONFIG_DIR=$it") }
            System.getenv("PATH")?.let { add("PATH=$it") }
        }.joinToString(" ") { sh(it) }
        val home = System.getProperty("user.home")
        // The shell outlives claude, so a crash leaves the pane readable instead of vanishing.
        val opts = buildList {
            add("--session-id"); add(sessionId)
            s.model?.let { add("--model"); add(sh(it)) }
            s.effort?.let { add("--effort"); add(sh(it)) }
        }.joinToString(" ")
        val cmd = "env $env $launchCmd $opts; exec \$SHELL"
        check(tmux("new-session", "-d", "-s", s.tmux, "-c", home, cmd)) { "tmux new-session failed." }
        scope.launch { answerPrompts(s.tmux) }
        return s
    }

    // ── Liveness ─────────────────────────────────────────────────────────────

    /** Written by the child's server when it hands over its first message; the parent's watcher waits for it. */
    private fun aliveFile(name: String) = File(spoolRoot, "$name.alive")

    fun markAlive(name: String) { spoolRoot.mkdirs(); aliveFile(name).writeText(System.currentTimeMillis().toString()) }

    fun checkedIn(s: NamedSession) = aliveFile(s.name).let { it.isFile && (it.readText().trim().toLongOrNull() ?: 0) >= s.createdAt }

    /**
     * Parent side: no check-in within [timeoutMs] → restart once, then tell Main only if it still fails.
     * Runs in the server, so the Main model neither waits nor schedules anything.
     */
    fun watchCheckIn(scope: CoroutineScope, s: NamedSession, timeoutMs: Long = 180_000, retry: Boolean = true) {
        scope.launch {
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline) {
                val cur = byName(s.name) ?: return@launch
                if (cur.createdAt != s.createdAt) return@launch  // restarted meanwhile: that launch has its own watcher
                if (checkedIn(cur)) { log("side session \"${s.name}\" checked in"); return@launch }
                delay(1000)
            }
            val cur = byName(s.name)?.takeIf { it.createdAt == s.createdAt } ?: return@launch
            val pane = paneText(cur.tmux)?.lines()?.filter { it.isNotBlank() }?.takeLast(8)?.joinToString("\n").orEmpty()
            log("side session \"${s.name}\" didn't check in; pane:\n$pane")
            if (retry) {
                restart(scope, cur).onSuccess { fresh ->
                    try { Tg.bot.sendMessage(chatIdOf(s.chatId), "🔄 No sign of life after 3 min — restarted.", threadId = threadOf(s.threadId)) } catch (_: Exception) {}
                    watchCheckIn(scope, fresh, timeoutMs, retry = false)
                }
            } else {
                val esc = pane.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                try {
                    Tg.bot.sendMessage(chatIdOf(s.chatId), "⚠️ Session \"${s.name}\" didn't start even after a restart. Last screen:\n<pre>$esc</pre>".take(4096),
                        parseMode = HTMLParseMode, threadId = threadOf(mainThread(s.chatId)))
                } catch (e: Exception) { log("check-in failure post failed: ${e.describe()}") }
            }
        }
    }

    /** Child side: 👀 on the first delivered message, or a short line when there is none to react to. */
    suspend fun signalAlive(chatId: String, threadId: Long?, messageId: Long?) {
        try {
            if (messageId != null) Tg.bot.setMessageReaction(chatIdOf(chatId), msgIdOf(messageId), Reaction.Emoji("👀"))
            else Tg.bot.sendMessage(chatIdOf(chatId), "👀 Got it.", threadId = threadOf(threadId))
        } catch (e: Exception) {
            log("sign of life failed: ${e.describe()}")
            try { Tg.bot.sendMessage(chatIdOf(chatId), "👀 Got it.", threadId = threadOf(threadId)) } catch (_: Exception) {}
        }
    }

    // ── Startup screen ───────────────────────────────────────────────────────

    /** The visible pane text, or null when tmux can't be read. */
    fun paneText(target: String): String? = try {
        val p = ProcessBuilder("tmux", "capture-pane", "-p", "-t", target).redirectErrorStream(true)
            .redirectInput(ProcessBuilder.Redirect.from(File("/dev/null"))).start()
        val out = p.inputStream.bufferedReader().readText()
        if (p.waitFor() == 0) out else null
    } catch (e: Exception) { null }

    /** Compared ignoring case: Claude Code 2.1.341 went from "Enter to confirm" to "enter to confirm". */
    private fun isFooter(line: String) = line.contains("enter to confirm", ignoreCase = true)

    private val acceptOptions = listOf("I am using this for local development", "Yes, I trust")

    private fun paneLines(pane: String) = pane.lines().map { it.trim() }.filter { it.isNotEmpty() }

    /**
     * Keys that accept the startup dialog on screen, or null when none is waiting.
     * Same rules as the watchdog's dialog_keys: the footer must be the last line (a
     * dismissed dialog stays above the shell prompt), the cursor is moved from where
     * it is to the accepting option, and an unknown dialog gets its default.
     */
    internal fun dialogKeys(pane: String): List<String>? {
        val lines = paneLines(pane)
        if (lines.isEmpty() || !isFooter(lines.last())) return null
        // Only the last dialog counts; one above it is already answered.
        val dialog = lines.dropLast(1).takeLastWhile { !isFooter(it) }
        val cursor = dialog.indexOfLast { it.startsWith("❯") }
        val accept = dialog.indexOfLast { l -> acceptOptions.any { l.contains(it, ignoreCase = true) } }
        if (cursor < 0 || accept < 0) return listOf("Enter")
        return List(kotlin.math.abs(accept - cursor)) { if (accept > cursor) "Down" else "Up" } + "Enter"
    }

    /** The input box is up and no dialog covers it: Claude Code can take a message. */
    fun isReady(pane: String): Boolean {
        if (dialogKeys(pane) != null) return false
        // The prompt line sits between two full-width rules; a dialog's "❯ 1. Yes" cursor doesn't.
        val l = pane.lines().map { it.trimStart() }
        return l.indices.any { i ->
            l[i].startsWith("❯") && l.getOrNull(i - 1)?.startsWith("───") == true && l.getOrNull(i + 1)?.startsWith("───") == true
        }
    }

    /**
     * Answers each startup dialog once, when it is on screen. Never types at a screen it
     * doesn't recognise: a blind "Down Enter" picks "Exit". A launch that gets stuck is
     * left to [watchCheckIn], which restarts it and then reports the screen.
     */
    private suspend fun answerPrompts(target: String) {
        val deadline = System.currentTimeMillis() + startupGraceMs
        var lastAnswered: String? = null
        while (System.currentTimeMillis() < deadline) {
            val pane = paneText(target)
            if (pane != null) {
                if (isReady(pane)) return
                val keys = dialogKeys(pane)
                if (keys == null) lastAnswered = null
                else if (pane != lastAnswered) {
                    log("startup dialog in $target: sending ${keys.joinToString(" ")}")
                    tmux("send-keys", "-t", target, *keys.toTypedArray())
                    lastAnswered = pane
                }
            }
            delay(300)
        }
    }

    fun remove(name: String) {
        save(load().filter { it.name != name })
        File(spoolRoot, name).deleteRecursively()
        aliveFile(name).delete()
        socketOf(name).delete()
        summaryFile(name).delete()
    }

    /** Forgets the binding, then kills the tmux session: a session closing itself runs inside it, so nothing after the kill would happen. */
    fun end(s: NamedSession) {
        remove(s.name)
        tmux("kill-session", "-t", "=${s.tmux}")
    }

    // ── Sessions plugin ──────────────────────────────────────────────────────

    /** Hands a tap on a close prompt to the sessions plugin's server in Main. False means it isn't there, and the tap is ours. */
    fun passToPlugin(request: JsonObject): Boolean = Ipc.send(File(spoolRoot, ".control.sock"), request.toString())

    // ── What it ran on ───────────────────────────────────────────────────────

    /**
     * "model · effort" for every distinct pair in a transcript's lines, in order of first use. These are what
     * the API calls really used, so defaults and mid-session /model or /effort switches show up too.
     */
    internal fun modelsUsed(lines: Sequence<String>): List<String> = lines.mapNotNull { line ->
        val o = try { Json.parseToJsonElement(line) as? JsonObject } catch (_: Exception) { null } ?: return@mapNotNull null
        fun JsonObject.str(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull
        if (o.str("type") != "assistant" || o.str("isSidechain") == "true") return@mapNotNull null
        // "<synthetic>" marks messages Claude Code made up itself (API errors and the like).
        val model = (o["message"] as? JsonObject)?.str("model")?.takeUnless { it.startsWith("<") } ?: return@mapNotNull null
        model + (o.str("effort")?.let { " · $it effort" } ?: "")
    }.distinct().toList()

    private fun ranOn(s: NamedSession): String? = try {
        val config = System.getenv("CLAUDE_CONFIG_DIR") ?: "${System.getProperty("user.home")}/.claude"
        val projects = File(config, "projects").listFiles().orEmpty()
        val transcripts = s.sessionIds.mapNotNull { id -> projects.map { File(it, "$id.jsonl") }.firstOrNull { it.isFile } }
        transcripts.flatMap { f -> f.useLines { modelsUsed(it) } }.distinct().joinToString(" → ").ifEmpty { null }
    } catch (e: Exception) {
        log("transcript of \"${s.name}\" unreadable: ${e.describe()}"); null
    }

    // ── Close: summary in Main, topic deleted ────────────────────────────────

    /** The summary the session wrote itself (request_close), kept until it is posted at close. */
    private fun summaryFile(name: String) = File(spoolRoot, "$name.summary")

    /** Child side: store this session's own closing summary (Telegram HTML). */
    fun saveSummary(name: String, html: String) {
        spoolRoot.mkdirs()
        val tmp = File(spoolRoot, "$name.summary.tmp")
        tmp.writeText(html)
        Files.move(tmp.toPath(), summaryFile(name).toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    fun hasSummary(name: String) = summaryFile(name).isFile

    /**
     * Stops [s], posts the summary it wrote itself in Main and deletes its topic.
     * No transcript re-read or headless run: the session is the only context that spends tokens on it.
     * True if the topic was deleted.
     */
    suspend fun drop(scope: CoroutineScope, s: NamedSession): Boolean {
        val summary = try { summaryFile(s.name).readText().trim().ifEmpty { null } } catch (_: Exception) { null }
            ?: "⚠️ no summary: the session closed without writing one"
        val body = "🧠 ${ranOn(s) ?: "model and effort unknown"}\n\n$summary"
        // A coordinator takes its workers down with it (they're no use without it).
        for (w in workersOf(s.name)) { summaryFile(w.name).delete(); drop(scope, w) }
        // A worker reports to its coordinator, as a turn there and in its topic — not in Main.
        val parent = s.parent
        if (parent != null) deliverPeer(parent, s.name, "Worker \"${s.name}\" finished and closed. Its report:\n\n$body", "worker_done")
        // Sequential, tmux killed last: a child closing itself runs inside that tmux.
        val thread = threadOf(parent?.let { byName(it)?.threadId } ?: mainThread(s.chatId))
        val esc = { t: String -> t.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;") }
        try {
            Tg.bot.sendMessage(chatIdOf(s.chatId), "📝 <b>Session \"${esc(s.name)}\"</b> (closed)\n$body".take(4096),
                parseMode = HTMLParseMode, threadId = thread)
        } catch (e: Exception) {
            // Model-written HTML can be malformed: fall back to the raw text.
            log("summary HTML rejected, sending plain: ${e.describe()}")
            try { Tg.bot.sendMessage(chatIdOf(s.chatId), "📝 Session \"${s.name}\" (closed)\n$body".take(4096), threadId = thread) }
            catch (e2: Exception) { log("summary post failed: ${e2.describe()}") }
        }
        val deleted = try { Tg.bot.deleteForumTopic(chatIdOf(s.chatId), MessageThreadId(s.threadId)); true }
            catch (e: Exception) { log("deleteForumTopic failed: ${e.describe()}"); false }
        summaryFile(s.name).delete()
        end(s)
        return deleted
    }

    /** What a summary must look like — shown to the session in request_close's schema. */
    const val SUMMARY_SPEC = "Telegram HTML summary of this whole session for its owner, in English, addressed as \"you\" " +
        "(only <b>, <i>, <code>, <a href>, <blockquote expandable>; • for bullets; escape & < > in plain text; no markdown). Order: " +
        "1) <b>Why</b>: what started the session, one or two sentences; 2) <b>Outcome</b>: what it led to, one or two sentences; " +
        "3) <b>Done</b>: at most 5 one-line bullets, every PR, release or commit as an <a href> link; " +
        "4) other details in ONE <blockquote expandable>; 5) <b>Needs you</b>: only real blockers, at most 3 lines, omitted if none. " +
        "No secret values, no heading, no English-correction footer."

    /** Thread of the topic named "Main" in telegram-topics.json, if any. */
    fun mainThread(chatId: String): Long? = try {
        Json.parseToJsonElement(Config.topicsFile.readText()).jsonObject.entries.firstOrNull { (k, v) ->
            k.startsWith("$chatId:") && (v as? JsonObject)?.get("name")?.jsonPrimitive?.contentOrNull == "Main"
        }?.key?.substringAfter(':')?.toLongOrNull()
    } catch (_: Exception) { null }
}
