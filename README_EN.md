# WebConsole

[简体中文](README.md) | **English**

A server-side Fabric mod for **Minecraft 1.21.1** that turns the dedicated server console into a full-page browser terminal. It is built for personal LAN use: drop it into `mods/`, start the server, and open the page in a browser to read logs and run commands — no extra panel or client needed.

The page is just an xterm.js terminal: no dashboard, no separate input box, no buttons. The log stream fills the page, the prompt sits on the last line, and everything is driven from the keyboard.

Author: [@llll415](https://github.com/llll415)

> [!NOTE]
> **About vibe coding**: This is a personal project built with the help of AI coding assistants, with the author directing the requirements, reviewing the code and testing it on a real server. It works in local testing, and the codebase is small — feel free to read, use or improve it.

## Features

**Experience**

- Full-page xterm.js terminal that opens straight onto the recent server log (capture starts at Fabric's `preLaunch` phase, so boot logs are included).
- Commands run on the Minecraft server thread as the native console source (name `Server`, permission level 4), so output matches the vanilla console.
- Up/Down command history, persisted in browser `localStorage`.
- Tab completion computed by Brigadier, covering command names, arguments and online player names.
- Paste is inserted into the current line with newlines flattened, instead of being treated as multiple commands.

**Keys**

- Up/Down: command history
- Tab: completion
- Ctrl+C clears the current input line; Ctrl+D is ignored. Neither is forwarded as an OS signal (there is no PTY here)
- Other readline-style keys: Left/Right, Home/End, Delete, Ctrl+A/E, Ctrl+U/K/W, Ctrl+L, PageUp/PageDown

**Lightweight and self-contained**

- Embedded Netty HTTP + WebSocket server, listening on `0.0.0.0:8150` by default.
- All frontend dependencies are bundled locally into `app.js` / `app.css`; no CDN is used.

## Requirements

- Minecraft **1.21.1** dedicated server
- Fabric Loader **0.16+** (tested with 0.16.2)
- Java **21**
- No Fabric API dependency

## Build

```bash
./gradlew build
```

On Windows:

```powershell
.\gradlew.bat build
```

The mod jar is written to `build/libs/webconsole-1.0.0.jar`.

The jar embeds `netty-codec-http` because Minecraft ships the rest of Netty but not the HTTP codec. The embedded version matches Minecraft 1.21.1's Netty 4.1.97.

The frontend assets in `src/main/resources/web/` are pre-built and committed, so the Gradle build does not require Node.js. To rebuild them after changing the frontend:

```bash
cd web
npm install
npm run build
```

## Install and run

1. Put `webconsole-1.0.0.jar` into the server's `mods/` directory.
2. Start the server.
3. Open `http://<server-ip>:8150/` in a browser on the LAN.

The server prints the listening address during startup:

```
[WebConsole] Web console listening on http://0.0.0.0:8150/
```

## Configuration

The mod writes `config/webconsole.json` on first start:

```json
{
  "bind": "0.0.0.0",
  "port": 8150,
  "maxLogLines": 5000,
  "maxLineLength": 8192,
  "maxCommandLength": 4096,
  "enabled": true
}
```

| Key | Meaning |
| --- | --- |
| `bind` | Address to bind. `0.0.0.0` exposes it to the LAN; set it to `127.0.0.1` to allow local access only. |
| `port` | HTTP/WebSocket port. |
| `maxLogLines` | Number of recent log lines kept for new clients. |
| `maxLineLength` | Maximum characters rendered per log line. |
| `maxCommandLength` | Maximum accepted command length. |
| `enabled` | Set to `false` to keep capturing logs without opening the socket. |

## Network and access

The mod is designed to work out of the box on a trusted LAN, so it has no built-in login, password, whitelist or Origin check. It listens on `0.0.0.0:8150` by default, and any device on the LAN that can reach the port can connect with console permissions — so use it only on networks you trust.

If the machine is not fully trusted (public networks, large shared campus/dorm networks, or a machine with a public IP), add one layer of restriction — any of these will do:

- Set `bind` in `config/webconsole.json` to `127.0.0.1` for local-only access, then reach it through an SSH tunnel or an authenticated reverse proxy;
- Firewall port 8150 so only trusted devices can reach it;
- Put it behind a VPN.

## How it works

- `WebConsoleMod`: Fabric `preLaunch` entrypoint. Before Minecraft's main class runs, it loads the config, initializes the log ring buffer, attaches a Log4j appender and starts the embedded Netty server.
- `MinecraftServerMixin`: captures the `MinecraftServer` instance and re-attaches the appender after logging config changes.
- `CommandBridge`: schedules commands on the server thread with `MinecraftServer.execute(...)` and dispatches them via `CommandManager.executeWithPrefix(server.getCommandSource(), command)`.
- Tab completion: calls Brigadier's `CommandDispatcher.parse(...)` and `getCompletionSuggestions(...)` on the server thread.
- `WebConsoleServer`: serves `index.html`, `app.js`, `app.css` and `favicon.svg` from the mod jar and handles the `/ws` WebSocket endpoint.
- Frontend: renders the log stream with xterm.js and implements the bottom-line editor, history, completion list and reconnect logic.

## License

[MIT](LICENSE) © 2026 llll415
