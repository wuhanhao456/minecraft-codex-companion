# 远程模式：游戏在 Windows，控制程序和 AI 在另一台机器

适用场景：游戏在自己的 Windows 电脑上玩，控制程序、MCP、Dashboard 和 AI（Codex、Hermes、DSH）放在同一局域网里的一台 Ubuntu 机器上。这里的“服务器”指跑 agent 的机器，不是 Minecraft 游戏服务器；单机存档和多人服务器都可以这样用。

只讨论 NeoForge 1.21.1 主线。

## 它是怎么连的

```
Windows 游戏电脑                          Ubuntu（局域网，例如 192.168.1.20）
┌──────────────────────────┐            ┌─────────────────────────────────────────┐
│ Minecraft + 本模组        │  ws 主动连  │ 控制程序                                 │
│ 客户端桥接 ───────────────┼──────────▶ │  :8766 远程端口（局域网，需要令牌）        │
│                          │            │  :8765 本机端口（只给本机的 AI 用）        │
│ 浏览器 → Dashboard ───────┼──────────▶ │ Codex / Hermes / DSH → 127.0.0.1:8765/mcp │
└──────────────────────────┘            └─────────────────────────────────────────┘
```

- 游戏客户端里的桥接**主动连出去**，所以 Windows 这边不用开端口，只有 Ubuntu 需要放行 8766。
- 原来的 `127.0.0.1:8765` 不变、仍然不要令牌，同一台 Ubuntu 上的 Codex、Hermes、DSH 照旧用它，不用改任何配置。
- 远程端口 8766 上的一切请求都要令牌，见下文“安全边界”。

## 1. Ubuntu：启动控制程序并打开远程端口

先按 [LINUX.zh-CN.md](LINUX.zh-CN.md) 的第 1、2 步装好 Node.js 24 并构建。然后多设一个环境变量启动：

```bash
MC_REMOTE_LISTEN=on npm run start -w @mc/control-plane
```

`MC_REMOTE_LISTEN=on` 表示在所有网卡的 8766 端口监听。也可以写成 `8770`（换端口）或 `192.168.1.20:8766`（只监听某个网卡）。

用 systemd 常驻时，在 LINUX 文档那个 service 文件的 `[Service]` 里加一行：

```ini
Environment=MC_REMOTE_LISTEN=on
```

防火墙只对局域网放行（按你的网段改）：

```bash
sudo ufw allow from 192.168.0.0/16 to any port 8766 proto tcp
```

## 2. Ubuntu：取得连接信息

```bash
npm run remote:info
```

它会打印三样东西：游戏客户端要填的两行配置、带令牌的 Dashboard 链接、MCP 地址和请求头。示例：

```
服务器地址：192.168.1.20（端口 8766）

1. 游戏电脑：把下面两行填进游戏实例的 config/wayfellow.json，保存后游戏会自动重连：
   "serverUrl": "ws://192.168.1.20:8766/bridge",
   "token": "（桥接令牌）",

2. 在游戏电脑的浏览器打开 Dashboard（链接里带令牌，打开一次后会记住 30 天）：
   http://192.168.1.20:8766/?access_token=（远程令牌）

3. 游戏电脑上的 MCP 客户端（可选）：
   地址 http://192.168.1.20:8766/mcp
   请求头 Authorization: Bearer （远程令牌）
```

要用和控制程序相同的用户运行它；如果 systemd 里改了 `MC_COMPANION_STATE_DIR` 或设置了 `MC_REMOTE_TOKEN`，运行前也要带上同样的环境变量。

## 3. Windows：让游戏连过去

1. 找到游戏实例的 `config/wayfellow.json`（HMCL 开了版本隔离时在 `.minecraft/versions/<实例名>/config/` 下）。没有这个文件就先进一次游戏再退出。
2. 把 `serverUrl` 和 `token` 两行换成 `remote:info` 打印的内容，保存。游戏开着也可以改，桥接会自动重连。
3. 进游戏。Dashboard 显示桥接已连接，按 T 说话就会走 Ubuntu 上的 AI。

Windows 上不需要再运行控制程序。建议直接用 HMCL 启动游戏。如果仍用便携启动器，它会保留你填的远程 `serverUrl` 和 `token`，不再改回本机地址，但它仍会在本机启动一个用不到的控制程序。

## 4. Dashboard 和 MCP

- **Dashboard**：在 Windows 浏览器打开 `remote:info` 给的链接。令牌换成一个仅限该站点的 Cookie（HttpOnly、SameSite=Strict，30 天），地址栏里的令牌会被去掉。直接打开 `http://192.168.1.20:8766/` 会看到一个输入令牌的页面。
- **AI 放在 Ubuntu 上**：Codex（`npx codex login --device-auth`）、Hermes、DSH 都按 LINUX 文档配置，它们连本机的 `127.0.0.1:8765/mcp`，不需要令牌。8765 被别的程序占用时（例如 Hermes 的 Web Dashboard），用 `PORT=8775` 等空闲端口启动控制程序，AI 的 MCP 地址同步改端口；远程端口 8766 不受影响。Hermes 的完整步骤见 [HERMES-AGENT.zh-CN.md](HERMES-AGENT.zh-CN.md) 的“Hermes 在另一台机器上”。
- **从 Windows 上的 MCP 客户端连过去**（可选）。Codex 的 `~/.codex/config.toml`：

  ```toml
  [mcp_servers.minecraft]
  url = "http://192.168.1.20:8766/mcp"
  http_headers = { Authorization = "Bearer 远程令牌" }
  ```

  Claude Code：

  ```bash
  claude mcp add --transport http minecraft http://192.168.1.20:8766/mcp --header "Authorization: Bearer 远程令牌"
  ```

  只支持 stdio 的客户端可以用本仓库的 stdio MCP 转接：`MC_COMPANION_URL=http://192.168.1.20:8766`、`MC_MCP_ALLOW_HOSTS=192.168.1.20`、`MC_COMPANION_TOKEN=远程令牌`，再运行 `node apps/control-plane/dist/mcp-stdio.js`。

## 安全边界

| 入口 | 谁能访问 | 怎么验证 |
| --- | --- | --- |
| `127.0.0.1:8765`（全部接口） | 只有 Ubuntu 本机 | 不验证，和以前一样 |
| `:8766/bridge`（游戏桥接） | 局域网 | 桥接令牌 `bridge-token.txt`，在 hello 消息里校验 |
| `:8766` 其他一切：Dashboard、`/api/*`、`/api/events`、`/mcp` | 局域网 | 远程令牌 `remote-token.txt`：`Authorization: Bearer`、`X-MC-Token` 请求头或登录后的 Cookie |

- 两个令牌都是首次启动时随机生成的 64 位十六进制串，保存在状态目录（默认 `~/.local/share/WusWayfellow`），权限 600。也可以用 `MC_BRIDGE_TOKEN`、`MC_REMOTE_TOKEN` 指定（远程令牌至少 24 个字符）。
- 桥接令牌只能冒充游戏客户端，不能调用控制接口；远程令牌等于完整控制权（下任务、改 AI 设置），只给自己用。
- 换令牌：停掉控制程序，删掉对应的 `.txt`，再启动并重新运行 `remote:info`。
- 远程连接上控制程序每 30 秒发一次心跳，网线拔掉或路由器断开后，双方会在 1 到 1.5 分钟内发现，游戏端随后自动重连。

### 局域网用明文，公网必须加密

局域网里默认是明文 `ws://` 和 `http://`，令牌在同一网络里可以被抓包看到。在自己家里或可信的网络这样用即可。

**不要把 8766 直接端口转发到公网。** 需要跨网络时任选一种：

- 用 Tailscale、ZeroTier 等组网工具，把它们分配的地址当成“局域网 IP”用，其余步骤不变。
- 给控制程序配证书：设置 `MC_REMOTE_TLS_CERT=/path/fullchain.pem` 和 `MC_REMOTE_TLS_KEY=/path/privkey.pem`，8766 就变成 HTTPS，客户端改用 `wss://域名:8766/bridge`。证书必须是 Java 默认信任的（例如 Let's Encrypt），自签证书客户端会拒绝。
- 用 Caddy、nginx 等反向代理做 HTTPS：控制程序设 `MC_REMOTE_LISTEN=127.0.0.1:8766`，代理转发到 `127.0.0.1:8766`（一定是 8766 而不是 8765，否则会绕过令牌）。客户端用 `wss://域名/bridge`。

## 尚未支持

- 按一位玩家对一个控制程序设计和测试。多位玩家共用一个控制程序还没验证（至少需要各自不同的 `companionId`）；需要时先每人各跑一个控制程序（不同端口和状态目录）。
- 没有局域网自动发现，需要手动填一次服务器 IP 和令牌。
- 反重力（Antigravity）接入依赖 Windows 本机，远程模式下不可用。
- Windows 便携启动器还没有“使用远程控制程序”的选项，只是不会覆盖手动填的远程地址。
- 已在云端容器里验证：远程端口的令牌校验、Dashboard 登录跳转、远程 MCP、stdio 转接带令牌、心跳断线检测，以及模组桥接连接非本机地址并应答心跳（单元测试）。还没有在真实的 Windows 游戏电脑 + Ubuntu 机器上实机验证，`wss://` 也只在代码层面实现、没有实测。
