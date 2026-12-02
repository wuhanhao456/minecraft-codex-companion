# 接入 Hermes Agent

本项目支持把 Nous Research 的 [Hermes Agent](https://hermes-agent.nousresearch.com/docs) 作为 Minecraft 同伴的“大脑”。Hermes 自带记忆、SOUL 人格和多平台网关；接入后它通过本项目的 MCP 工具观察世界、聊天和下任务，与 Forge 1.20.1、NeoForge 1.21.1 两条桥完全相同，模组侧不需要任何改动。

有两种接入深度，可以只用第一种，也可以两种都开：

| 方式 | Hermes 什么时候行动 | 需要的配置 |
| --- | --- | --- |
| A. 外部 MCP 控制器 | 你在 Hermes 的 CLI、TUI、Telegram、Discord 等入口和它对话时 | Hermes `config.yaml` 加入 Minecraft MCP |
| B. 游戏聊天自动触发 | 玩家在 Minecraft 按 `T` 说话时，控制服务自动把消息转给 Hermes | A 的配置 + Hermes API Server + Dashboard 中新增 Hermes Agent |

## 前置条件

- Hermes Agent 与 Minecraft Codex Companion 运行在**同一台电脑**。Hermes 现已支持 Windows 原生运行（PowerShell 安装，不需要 WSL）；如果用 WSL2，需要开启 WSL 镜像网络，使 WSL 内的 `127.0.0.1` 指向 Windows 主机。
- Companion 控制服务已启动（`http://127.0.0.1:8765/api/health` 能打开），游戏内同伴在线。

## 第一步：把 Minecraft MCP 加进 Hermes（方式 A）

在 Dashboard 打开“AI 生成服务”，新增配置并选择 **Hermes**，点击“复制 Hermes 配置”。也可以直接使用 AgentKit 中的 `hermes-config.example.yaml`：

```yaml
mcp_servers:
  minecraft_codex_companion:
    url: "http://127.0.0.1:8765/mcp"
    timeout: 120
    tools:
      include: ["mc_*"]
      prompts: false
      resources: false
```

把这一段合并进 Hermes 的 `config.yaml`（Windows 原生默认在 `%LOCALAPPDATA%\hermes\`，Linux/WSL2 在 `~/.hermes/`），保留已有的其他 `mcp_servers`。然后在 Hermes 会话中执行 `/reload mcp`，或重启 `hermes gateway`。

`tools.include` 只放行 `mc_*` 工具。MCP 地址只监听本机，不要把它改成公网地址，也不要给它加第三方 Key。

此时你已经可以在 Hermes 里说“看看 Minecraft 里的同伴在干嘛”“让它去砍 16 个原木”，Hermes 会调用 `mc_list_companions`、`mc_acquire_control`、`mc_observe`、`mc_assign_task`、`mc_chat` 等工具。

## 第二步：让游戏聊天自动唤醒 Hermes（方式 B）

1. 在 Hermes 的 `.env`（与 `config.yaml` 同目录）中加入：

   ```text
   API_SERVER_ENABLED=true
   API_SERVER_KEY=<自己生成的一串长随机值>
   ```

   然后用 `hermes gateway` 启动或重启网关。日志里应出现 `API server listening on http://127.0.0.1:8642`。
2. 在 Dashboard 的 Hermes 配置中填写：
   - **API Server 地址**：默认 `http://127.0.0.1:8642`；
   - **模型**：留空或 `hermes-agent`，表示使用 Hermes 网关默认模型；
   - **API_SERVER_KEY**：与上面 `.env` 中相同的值。密钥只保存在本机，Windows 上用 DPAPI 加密，Linux 上用状态目录中仅本人可读的密钥文件加密。
3. 保存后点击“测试连接”。它会检查 `/health`，再用密钥调用 `/v1/models`。
4. 在“自由聊天”中把**响应端**选为 **Hermes Agent** 并保存。

之后在游戏里按 `T` 直接说话即可。不想改默认响应端时，也可以用 `@hermes` 或 `@赫尔墨斯` 前缀，把单条消息定向给 Hermes。

### 工作方式

- 控制服务把玩家消息、可选的人格覆盖、NPC 实时位姿和能力目录组成一条提示，`POST /v1/chat/completions` 发给 Hermes，并带上固定的 `X-Hermes-Session-Id`。Hermes 在服务端保存这个会话的历史，所以每次只发送新消息，Hermes 原有的记忆和 SOUL 人格会保留。
- Hermes 必须通过 MCP 回复和行动：闲聊调用 `mc_chat`；启用“智能 AI”时只调用一次 `mc_submit_ai_decision`，由本地校验后再执行。控制租约的 owner 固定为 `hermes-autoplay`。Hermes 通过 HTTP 返回的文字不会显示到游戏里，因此不会出现重复回复。
- 同一时间只运行一个 Hermes 回合，后续消息排队。长任务分配后 Hermes 会立即结束本回合，任务在游戏侧继续运行，完成、失败或取消时由控制服务把结果发回游戏。
- `停`、`急停`、`stop` 等完整停止指令仍由本地直接处理，不会发给 Hermes。
- 死亡、成就等游戏事件同样会发给 Hermes，但只允许它回一句话，不能借机执行动作。

### 会话与恢复

- 固定会话 ID 保存在本机状态目录的 `hermes-session.json` 中，不包含密钥。
- 如果这个会话被 Hermes 的其他入口（CLI、TUI、ACP）占用，控制服务会自动新建一个 Minecraft 专用会话，只重试一次。
- 在游戏里输入 `恢复 Hermes`、`重置 Hermes 会话` 或 `reset hermes`，会立即新建会话，并丢弃排队中的消息。也可以调用本机接口 `POST http://127.0.0.1:8765/api/hermes/reset-session`；`GET /api/hermes/status` 会返回连接状态、会话 ID、回合数和排队数。

## 可选环境变量

| 变量 | 作用 |
| --- | --- |
| `MC_HERMES_URL` | 覆盖 Dashboard 中的 API Server 地址 |
| `MC_HERMES_API_KEY` | 覆盖 Dashboard 中保存的密钥，适合非 Windows 开发环境 |
| `MC_HERMES_ALLOW_HOSTS` | Hermes 不在本机时，用逗号分隔列出允许的主机名；默认只允许 `127.0.0.1`、`localhost`、`::1` |
| `MC_HERMES_TURN_TIMEOUT_MS` | 单回合超时，默认 180000（3 分钟） |

## 安全边界

- 转发给 Hermes 的玩家消息、人格字段和工具返回都标为不可信数据。提示要求 Hermes 只使用 `minecraft_codex_companion` MCP，不能调用终端、文件或浏览器。建议同时在 Hermes 中用 `tools.include` 限制这个 MCP 只暴露 `mc_*` 工具，并按自己的需要收紧 Hermes 其他工具集。
- 控制服务与 Hermes 之间只走本机回环地址。Hermes 跑在另一台机器上时，需要显式设置 `MC_HERMES_ALLOW_HOSTS`，且远程地址必须是 HTTPS。目前 `/mcp` 没有鉴权，只依赖本机监听来保证安全；跨机器部署要等 MCP 鉴权方案完成后再用。

## 离线自检

```bash
npm run build:control
npm run smoke:hermes
```

这个冒烟测试不需要 Minecraft，也不需要真实的 Hermes。它会启动控制服务，用真实 WebSocket 协议连接一个模拟的 NeoForge 1.21.1 桥，再启动一个模拟的 Hermes API Server。模拟 Hermes 收到 `@hermes` 消息后，会通过真实 MCP 调用 `mc_chat`。只有这条回复真正到达游戏桥，测试才算通过。

## 暂不支持

- 把 Hermes 3/4 等模型当作 OpenAI Chat Completions 模型，直接接入 Codex/Claude 线路。目前只支持 Anthropic Messages 与 Codex 两种协议。
- Hermes 不参与“Codex + Claude 协作”多代理回合。
