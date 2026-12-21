# Sessions server

Kotlin/JVM MCP server (`src/main/kotlin/sessions/`) that starts, connects and
closes side sessions: separate `claude` processes, each in its own tmux session
and Telegram forum topic. `.mcp.json` runs `start.sh`, which builds
`build/sessions.jar` when it is missing or older than the sources.

It needs the telegram plugin, which receives everything from Telegram and
delivers it. This one has no channel of its own, so it needs no launch flag.

| File | Role |
| --- | --- |
| `Main.kt` | entry point, model instructions, orphan watchdog |
| `Tools.kt` | the tools |
| `Sessions.kt` | registry, session network, launch and startup dialogs, check-in, closing |
| `Control.kt` | close requests handed to the main session's server |
| `Bot.kt` | the five Bot API calls it makes (send-only, never `getUpdates`) |
| `Config.kt`, `Json.kt`, `Mcp.kt` | environment and paths, JSON helpers, MCP over stdio |

Tools in the main session: `spawn_session`, `list_sessions`, `forward_to_session`,
`restart_session`, `end_session`, `spawn_worker`, `send_to_session`. In a side
session: `request_close`, `list_sessions`, `send_to_session`, and `spawn_worker`
unless it is a worker itself. Without `TELEGRAM_BOT_TOKEN` (a headless run) it
offers no tools instead of failing.

## Shared files

In the telegram plugin's state dir (`TELEGRAM_STATE_DIR`, default
`~/.claude/channels/telegram`):

| Path | Written by | Read by |
| --- | --- | --- |
| `sessions.json` | sessions, under `sessions.lock` | telegram, to route topics |
| `sessions/<name>/*.json` | both: `{method, params}`, one MCP notification each | telegram inside that session (`main` for Main) |
| `sessions/<name>.alive` | telegram, at the first delivered message | sessions: no check-in in 3 min means one restart, then a warning in Main |
| `sessions/<name>.summary` | sessions, in `request_close` | sessions, when closing |
| `sessions/.control/*.json` | telegram (close-prompt taps), sessions (a session closing itself) | sessions in Main |

Main's server does the closing, because a session can't finish the job from
inside the tmux it is killing. Deleting a `.control` file claims it. If nobody
has within 10 s, the writer deletes it and does the work itself.
