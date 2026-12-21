# centralhardware-plugins

A Claude Code plugin marketplace with two plugins, both written in Kotlin:

- **telegram**: a Telegram bot channel for Claude Code
- **sessions** (optional, needs telegram): side sessions, each in its own tmux
  session and Telegram forum topic, that can split work and message each other

With **telegram** you can message a Claude Code session from Telegram. It provides:

- replies, reactions, message edits, polls, attachments and scheduled messages
- access control: pairing, allowlists and group policy
- forum topics and permission prompts in the chat
- a watch-only Mini App view of the session

## Installation

Requires JDK 21+; each server is built on first launch.

```sh
claude plugin marketplace add centralhardware/claude-plugins-official
claude plugin install telegram@centralhardware-plugins
claude plugin install sessions@centralhardware-plugins   # optional
```

Then set up the bot as described in the
[plugin README](external_plugins/telegram/README.md).

## Updating

```sh
claude plugin marketplace update centralhardware-plugins
claude plugin update telegram@centralhardware-plugins
claude plugin update sessions@centralhardware-plugins
```

## Documentation

- [Setup and tools](external_plugins/telegram/README.md)
- [Access control](external_plugins/telegram/ACCESS.md)
- [Telegram server internals](external_plugins/telegram/SERVER.md)
- [Sessions plugin](external_plugins/sessions/SERVER.md)

## Origin and license

This repository started as a copy of `claude-plugins-official`, which explains
its name. It has since been cut down to these plugins, rewritten in Kotlin.
Licensed under Apache 2.0: see [`LICENSE`](LICENSE),
[`external_plugins/telegram/LICENSE`](external_plugins/telegram/LICENSE) and
[`external_plugins/sessions/LICENSE`](external_plugins/sessions/LICENSE).
