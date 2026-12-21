# centralhardware-plugins

Personal fork of [`anthropics/claude-plugins-official`](https://github.com/anthropics/claude-plugins-official),
pruned to the one plugin this marketplace actually serves: the **telegram**
channel plugin in `external_plugins/telegram`, rewritten in Kotlin — see
[`external_plugins/telegram/SERVER.md`](external_plugins/telegram/SERVER.md).

`.claude-plugin/marketplace.json` lists telegram and **sessions**, which manages
side sessions on top of it.

## Installation

```sh
claude plugin marketplace add centralhardware/claude-plugins-official
claude plugin install telegram@centralhardware-plugins
claude plugin install sessions@centralhardware-plugins   # optional: side sessions, see external_plugins/sessions/SERVER.md
```

## Updating

```sh
claude plugin marketplace update centralhardware-plugins
claude plugin update telegram@centralhardware-plugins
claude plugin update sessions@centralhardware-plugins
```

## License

See [`LICENSE`](LICENSE) and the plugin's own `external_plugins/telegram/LICENSE`.
