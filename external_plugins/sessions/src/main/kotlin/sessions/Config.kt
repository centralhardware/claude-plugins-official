package sessions

import java.io.File

/**
 * Same state dir and environment as the telegram plugin: sessions.json and the
 * sockets live there. telegram-topics.json is only read here.
 */
object Config {
    private val home = System.getProperty("user.home")
    val stateDir = File(System.getenv("TELEGRAM_STATE_DIR") ?: "$home/.claude/channels/telegram")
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

    /** True when the telegram server that polls the bot was started by the same Claude as this server, i.e. this is Main. */
    fun besidePoller(): Boolean = try {
        val poller = ProcessHandle.of(pidFile.readText().trim().toLong()).orElse(null)
        val parent = ProcessHandle.current().parent().orElse(null)
        poller != null && parent != null && poller.parent().orElse(null)?.pid() == parent.pid()
    } catch (_: Exception) { false }
}

fun log(msg: String) = System.err.println("sessions: $msg")
