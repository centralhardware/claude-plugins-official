package sessions

import kotlinx.coroutines.*
import kotlin.system.exitProcess

/** Claude Code cuts server instructions off at about 2,000 characters. */
val INSTRUCTIONS = listOf(
    "Side sessions: separate Claude sessions, each in its own tmux and its own Telegram forum topic. The telegram plugin delivers the user's messages; these tools start, connect and close the sessions.",
    "",
    "To write to another session, use Claude's own SendMessage (load it with ToolSearch \"select:SendMessage\" if it isn't listed): a side session's name is its address. Main has no fixed name: it is the ListAgents row with tmux \"${Sessions.mainTmux}\". The user doesn't see these messages.",
    "",
    "Some <channel> turns come from here rather than from the user. event=\"task\": you are a worker and this is your brief, from the session in from_session. event=\"worker_done\": the final report of a worker you started. event=\"close_requested\": the user asked to close this session, so call request_close with now=true. event=\"close_declined\": the user chose to keep this session open. moved_from=\"Main\": the user's own message, moved here from the Main topic.",
).joinToString("\n")

fun main() {
    if (Config.token.isNullOrBlank()) log("no TELEGRAM_BOT_TOKEN — serving no tools")
    val handler = CoroutineExceptionHandler { _, e -> log("uncaught: $e") }
    Thread.setDefaultUncaughtExceptionHandler { _, e -> log("uncaught exception: $e") }
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + handler)

    val tools = Tools(scope)
    val mcp = McpServer("sessions", "1.0.0", INSTRUCTIONS, tools::list, tools::call)

    // Orphan watchdog: stdin EOF doesn't always fire when the parent chain dies.
    val bootParent = ProcessHandle.current().parent().map { it.pid() }.orElse(-1)
    scope.launch {
        while (isActive) {
            delay(5000)
            if (ProcessHandle.current().parent().map { it.pid() }.orElse(-1) != bootParent || mcp.closed) exitProcess(0)
        }
    }

    if (!Sessions.isChild && !Config.token.isNullOrBlank()) scope.launch { Control.serve(scope) }

    runBlocking { mcp.run(scope) }
    exitProcess(0)
}
