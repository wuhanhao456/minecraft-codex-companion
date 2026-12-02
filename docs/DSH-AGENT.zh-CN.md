# 接入 DeepSeek harness（DSH）

本项目支持把 DeepSeek 的 [DeepSeek harness](https://github.com/deepseek-ai/deepseek-harness)（命令 `dsh`）作为 Minecraft 同伴的“大脑”。DSH 通过本项目的 MCP 工具观察世界、聊天和下任务，模组侧不需要任何改动。

和 Hermes 一样有两种用法：

| 方式 | DSH 什么时候行动 | 需要的配置 |
| --- | --- | --- |
| A. 你自己用 DSH 控制同伴 | 你在 DSH 的 Web UI、CLI 里和它对话时 | 在 DSH 里加入 Minecraft MCP |
| B. 游戏聊天自动触发 | 玩家在 Minecraft 按 `T` 说话、任务失败或同伴空闲（自主模式）时 | 本机装好 `dsh` + Dashboard 把响应端选为 DSH |

## 前置条件

- DSH 与 Minecraft Codex Companion 运行在**同一台电脑**。安装 Node.js 后用 `npm install -g @deepseek-ai/dsh` 安装，或按 DSH 仓库说明从源码构建。
- 在 DSH 中配置好 DeepSeek Key：可以在 DSH Web UI 的设置里保存，或在环境变量 / `~/.dsh/.env` 中设置 `DEEPSEEK_API_KEY`。Companion 不保存也不转发这个 Key。
- Companion 控制服务已启动（`http://127.0.0.1:8765/api/health` 能打开），游戏内同伴在线。

## 方式 B：让游戏聊天自动唤醒 DSH

1. 确认在终端里运行 `dsh --profile headless "你好"` 能得到回答。`dsh` 不在 PATH 里时，设置环境变量 `MC_DSH_COMMAND` 为它的完整路径（Windows 上通常是 `...\npm\dsh.cmd`）。
2. 在 Dashboard 的“自由聊天”中把**响应端**选为 **DeepSeek harness (DSH)** 并保存。

之后在游戏里按 `T` 直接说话即可。也可以用 `@dsh` 前缀把单条消息定向给 DSH。

### 工作方式

- 每条消息运行一次 `dsh --profile headless --json --approval-policy never`，提示词从标准输入传入。控制服务会自动生成一个 `--patch` 文件，把本机 MCP（`http://127.0.0.1:8765/mcp`）挂进 DSH，所以不需要手动改 DSH 配置。DSH 看到的工具名是 `mcp__minecraft_codex_companion__mc_*`，提示词里已经说明了这个前缀。
- 第一轮会新建一个 DSH 会话，会话 ID 保存在本机状态目录的 `dsh/dsh-session.json`；之后每轮用 `--session-id` 续接同一个会话，DSH 会记得之前聊过什么。
- DSH 在状态目录下的独立工作区 `dsh/workspace` 中运行，不会碰到你的其他文件。如果能找到本项目的 `play-minecraft` Skill，控制服务会把它复制到工作区的 `.agents/skills/`，DSH 会把它当作项目 Skill 加载。
- DSH 必须通过 MCP 回复和行动：闲聊调用 `mc_chat`；启用“智能 AI”时只调用一次 `mc_submit_ai_decision`，由本地校验后再执行。控制租约的 owner 固定为 `dsh-autoplay`。DSH 在终端输出的文字不会显示到游戏里。
- `--approval-policy never` 表示需要人工批准的操作会被直接拒绝，不会卡住等待。调用 Minecraft MCP 工具不需要批准。
- 同一时间只运行一个 DSH 回合，后续消息排队。长任务分配后 DSH 立即结束本回合，任务在游戏侧继续运行，结果由控制服务发回游戏。
- 自主模式（任务失败后唤醒、空闲时按长期目标自己玩）和游戏事件回应对 DSH 同样生效，见 [AUTONOMY.zh-CN.md](AUTONOMY.zh-CN.md)。
- 智能决策回合里，DSH 可以先用它的 `subagent` 工具并行查配方、物品来源等只读信息，再提交唯一一次决策；整轮需在 2 分钟内完成。

### 会话与恢复

- 保存的会话无法续接时（例如被删除），控制服务会自动新建会话，只重试一次。
- 在游戏里输入 `重置 DSH`、`重置 DSH 会话` 或 `reset dsh`，会清掉保存的会话并丢弃排队中的消息。也可以调用本机接口 `POST http://127.0.0.1:8765/api/dsh/reset-session`；`GET /api/dsh/status` 返回命令、会话 ID、回合数和排队数。

## 方式 A：在 DSH 里手动加入 Minecraft MCP

在 Dashboard 选中 DSH 响应端后点击“复制 DSH 补丁”，或使用 AgentKit 中的 `dsh-patch.example.yaml`：

```yaml
- insert:
    - id: mcp-minecraft-codex-companion
      name: '@deepseek-ai/dsh-mcp-client'
      config:
        serverName: minecraft_codex_companion
        transport: streamable-http
        url: "http://127.0.0.1:8765/mcp"
        toolCallTimeoutMs: 120000
```

启动时用 `--patch` 加载：`dsh --profile headless --patch dsh-patch.example.yaml "看看 Minecraft 里的同伴在干嘛"`。Web UI 也可以在“设置 → MCP”里添加同一个 Streamable HTTP 地址。把本仓库的 `.agents/skills/play-minecraft` 放进工作目录的 `.agents/skills/` 或 `~/.dsh/skills/`，DSH 就会加载这个 Skill。

## 可选环境变量

| 变量 | 作用 |
| --- | --- |
| `MC_DSH_COMMAND` | `dsh` 可执行文件路径，默认 `dsh` |
| `MC_DSH_PROFILE` | DSH profile，默认 `headless` |
| `MC_DSH_PATCH` | 使用你自己的 patch 文件，代替自动生成的那份（需要自己挂上 Minecraft MCP） |
| `MC_DSH_TURN_TIMEOUT_MS` | 单回合超时，默认 180000（3 分钟） |

## 尚未验证

DSH 的接入已用假 `dsh` 程序走真实 MCP 做了端到端测试（`npm run smoke:dsh`），但还没有和真实 DSH、真实 DeepSeek 模型在游戏里联调过。如果真实 DSH 的输出格式或参数和文档不一致，会表现为游戏里提示“DSH 本轮没有完成”，请把提示内容反馈给我们。
