# Sessions server

Kotlin/JVM MCP server (`src/main/kotlin/sessions/`) that starts, connects and
closes side sessions: separate `claude` processes, each in its own tmux session
and Telegram forum topic. `.mcp.json` runs `start.sh`, which builds
`build/sessions.jar` when it is missing or older than the sources.

It needs the telegram plugin, the only one that talks to Telegram: this one asks
the telegram server in the same Claude to create, post in and delete topics, and
uses the bot token only to pass it on to the sessions it starts. It has no channel
of its own, so it needs no launch flag.

Sessions write to each other with Claude Code's own `SendMessage`; each is started
with `--name`, so its session name is its address. Main is found in `ListAgents` by
its tmux session.

| File | Role |
| --- | --- |
| `Main.kt` | entry point, model instructions, orphan watchdog |
| `Tools.kt` | the tools |
| `Sessions.kt` | registry, session network, launch and startup dialogs, check-in, closing |
| `Control.kt` | close requests handed to the main session's server |
| `Ipc.kt` | messages over Unix sockets; the same file is in the telegram plugin |
| `Telegram.kt` | the few things it asks the telegram plugin to do |
| `Config.kt`, `Json.kt`, `Mcp.kt` | environment and paths, JSON helpers, MCP over stdio |

Tools in the main session: `spawn_session`, `list_sessions`, `forward_to_session`,
`restart_session`, `end_session`, `spawn_worker`. In a side session:
`request_close`, `list_sessions`, and `spawn_worker` unless it is a worker itself. Without `TELEGRAM_BOT_TOKEN` (a headless run) it
offers no tools instead of failing.

## Sockets and files

The two plugins talk over Unix sockets, one JSON line per connection, answered
with one line. When nobody is listening, a message for a session is left as a file
and read when its server comes up, so a start or restart loses nothing. All in the telegram plugin's state dir (`TELEGRAM_STATE_DIR`, default
`~/.claude/channels/telegram`):

| Path | Written by | Read by |
| --- | --- | --- |
| `sessions.json` | sessions, under `sessions.lock` | telegram, to route topics |
| `sessions/<name>.sock` | both: `{method, params}`, one MCP notification each; sessions: `{api, ...}`, a request to Telegram (`Api.kt` there) | telegram inside that session (`main` for Main) |
| `sessions/<name>/*.json` | both: a notification, when the socket has no listener | telegram inside that session |
| `sessions/<name>.alive` | telegram, at the first delivered message | sessions: no check-in in 3 min means one restart, then a warning in Main |
| `sessions/<name>.summary` | sessions, in `request_close` | sessions, when closing |
| `sessions/.control.sock` | telegram (close-prompt taps), sessions (a session closing itself) | sessions in Main |

Main's server does the closing, because a session can't finish the job from
inside the tmux it is killing. If Main isn't listening on `.control.sock`, the
sender does the work itself.

## Report hook

If `<config>/scripts/session-report` is executable, it is started (under `setsid`, not awaited) right after a closing
session's report is posted, with the session's transcript paths as arguments.
