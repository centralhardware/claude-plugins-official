package sessions

import kotlinx.serialization.json.*
import java.io.File

/**
 * Same state dir and environment as the telegram plugin: sessions.json and the
 * spools live there, and access.json / telegram-topics.json are only read here.
 */
object Config {
    private val home = System.getProperty("user.home")
    val stateDir = File(System.getenv("TELEGRAM_STATE_DIR") ?: "$home/.claude/channels/telegram")
    private val accessFile = File(stateDir, "access.json")
    private val pidFile = File(stateDir, "bot.pid")
    val topicsFile = File(File(System.getenv("CLAUDE_CONFIG_DIR") ?: "$home/.claude"), "telegram-topics.json")
    val tmuxSession = System.getenv("CLAUDE_TMUX_SESSION") ?: "claude"

    private val dotenv: Map<String, String> by lazy {
        try {
            File(stateDir, ".env").readLines()
                .mapNotNull { Regex("""^(\w+)=(.*)$""").find(it)?.destructured?.let { (k, v) -> k to v } }.toMap()
        } catch (_: Exception) { emptyMap() }
    }

    /** The real environment wins over .env. */
    fun env(key: String): String? = System.getenv(key) ?: dotenv[key]

    val token: String? get() = env("TELEGRAM_BOT_TOKEN")

    private fun access(): JsonObject? = try { Json.parseToJsonElement(accessFile.readText()).jsonObject } catch (_: Exception) { null }

    fun allowedDms(): List<String> = (access()?.get("allowFrom") as? JsonArray)?.map { it.jsonPrimitive.content }.orEmpty()

    fun isAllowedChat(chatId: String) = chatId in allowedDms() || (access()?.o("groups")?.containsKey(chatId) == true)

    /** True when the telegram server that polls the bot was started by the same Claude as this server, i.e. this is Main. */
    fun besidePoller(): Boolean = try {
        val poller = ProcessHandle.of(pidFile.readText().trim().toLong()).orElse(null)
        val parent = ProcessHandle.current().parent().orElse(null)
        poller != null && parent != null && poller.parent().orElse(null)?.pid() == parent.pid()
    } catch (_: Exception) { false }
}

private val TOKEN_RE = Regex("""bot\d+:[A-Za-z0-9_-]+""")

/** Error messages can carry request URLs — never let the token reach a log. */
fun log(msg: String) {
    System.err.println("sessions: ${msg.replace(TOKEN_RE, "bot<token>")}")
}
