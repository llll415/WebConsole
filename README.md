# WebConsole

**简体中文** | [English](README_EN.md)

一个面向 **Minecraft 1.21.1** 的服务端 Fabric 模组，把专用服务器控制台变成一个全页面的浏览器终端。定位是局域网自用：放进 `mods/` 启动服务器，打开浏览器就能看日志、敲命令，不需要额外的面板或客户端。

页面就是一个 xterm.js 终端：没有仪表盘、没有单独的输入框，也没有按钮。日志流铺满整个页面，输入提示符停在最后一行，所有操作都通过键盘完成。

作者：[@llll415](https://github.com/llll415)

> [!NOTE]
> **关于 Vibe Coding**：这是一个借助 AI 编程助手开发的个人自用项目，作者负责提出需求、审阅与实测。功能已在本地服务器上跑通，代码量不大，欢迎自行阅读、使用或改进。

## 特性

**使用体验**

- 全页面 xterm.js 终端，打开即见最近的服务器日志（日志捕获从 Fabric 的 `preLaunch` 阶段开始，启动日志也不会漏）。
- 命令在服务器主线程上以原生控制台身份执行（名称 `Server`，权限等级 4），输出与原版控制台一致。
- 上/下方向键调用命令历史，同时持久化到浏览器 `localStorage`。
- Tab 补全由 Brigadier 计算，支持命令名、参数和在线玩家名。
- 粘贴内容会插入当前行并合并换行，不会被误当成多条命令执行。

**快捷键**

- 上/下：历史命令
- Tab：补全
- Ctrl+C：清空当前输入行；Ctrl+D：忽略。两者都不会作为系统信号转发（这里没有 PTY）
- 其他 readline 风格按键：左/右、Home/End、Delete、Ctrl+A/E、Ctrl+U/K/W、Ctrl+L、PageUp/PageDown

**轻量与自包含**

- 内嵌 Netty HTTP + WebSocket 服务，默认监听 `0.0.0.0:8150`。
- 前端依赖全部打包进本地 `app.js` / `app.css`，不使用任何 CDN。

## 环境要求

- Minecraft **1.21.1** 专用服务器
- Fabric Loader **0.16+**（实测 0.16.2）
- Java **21**
- 不需要 Fabric API

## 构建

```bash
./gradlew build
```

Windows 下：

```powershell
.\gradlew.bat build
```

模组 jar 输出到 `build/libs/webconsole-1.0.0.jar`。

jar 内嵌了 `netty-codec-http`：Minecraft 自带了 Netty 的其他模块，但没有 HTTP 编解码器。内嵌版本与 Minecraft 1.21.1 使用的 Netty 4.1.97 保持一致。

`src/main/resources/web/` 里的前端资源已预先构建好并提交到仓库，所以 Gradle 构建不需要 Node.js。需要改前端时再从 `web/` 重新构建：

```bash
cd web
npm install
npm run build
```

## 安装与运行

1. 把 `webconsole-1.0.0.jar` 放进服务器的 `mods/` 目录。
2. 启动服务器。
3. 在局域网内的浏览器中打开 `http://<服务器IP>:8150/`。

服务器启动时会打印监听地址：

```
[WebConsole] Web console listening on http://0.0.0.0:8150/
```

## 配置

模组首次启动时会生成 `config/webconsole.json`：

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

| 键 | 含义 |
| --- | --- |
| `bind` | 绑定地址。`0.0.0.0` 表示对局域网开放；改为 `127.0.0.1` 则仅限本机访问。 |
| `port` | HTTP/WebSocket 端口。 |
| `maxLogLines` | 为新连接客户端保留的最近日志行数。 |
| `maxLineLength` | 每行日志渲染的最大字符数。 |
| `maxCommandLength` | 允许接受的最大命令长度。 |
| `enabled` | 设为 `false` 时仍然捕获日志，但不开放端口。 |

## 网络与访问

本模组面向可信局域网开箱即用，因此没有内置登录认证、密码、白名单或 Origin 校验。默认监听 `0.0.0.0:8150`，局域网内能访问到该端口的设备都可以连接并获得控制台权限，请只在自己信任的网络中使用。

如果运行环境不完全可信（比如公共网络、校园/宿舍大内网，或带公网 IP 的机器），建议加上一层限制，任选其一即可：

- 把 `config/webconsole.json` 中的 `bind` 改为 `127.0.0.1`，仅允许本机访问，再通过 SSH 隧道或带鉴权的反向代理转发；
- 用防火墙限制 8150 端口，只放行可信设备；
- 通过 VPN 接入后再访问。

## 工作原理

- `WebConsoleMod`：Fabric `preLaunch` 入口，在 Minecraft 主类启动前加载配置、初始化日志环形缓冲、挂载 Log4j appender 并启动内嵌 Netty 服务器。
- `MinecraftServerMixin`：捕获 `MinecraftServer` 实例，并在日志配置变化后重新挂载 appender。
- `CommandBridge`：通过 `MinecraftServer.execute(...)` 把命令调度到服务器线程，再经 `CommandManager.executeWithPrefix(server.getCommandSource(), command)` 分发。
- Tab 补全：在服务器线程上调用 Brigadier 的 `CommandDispatcher.parse(...)` 与 `getCompletionSuggestions(...)`。
- `WebConsoleServer`：从 jar 内提供 `index.html`、`app.js`、`app.css`、`favicon.svg`，并处理 `/ws` WebSocket 连接。
- 前端：用 xterm.js 渲染日志流，实现末行编辑器、历史记录、补全列表与断线重连逻辑。

## 许可协议

[MIT](LICENSE) © 2026 llll415
