# wu's Wayfellow AgentKit

[English](README.md)

## 这是什么

AgentKit 是给外部 AI 客户端（Codex、Claude、Hermes、DSH、反重力，或其他支持 Skill / MCP 的客户端）用的小包。它教 AI 怎么操作伙伴，并告诉客户端怎么连上本机的 MCP 服务。

| 下载 | 给谁 | 能否单独运行 |
| --- | --- | --- |
| `WusWayfellow-Portable-win-x64.zip` | 在 Windows 上玩的人 | 能，含启动器、本机服务和游戏模组 |
| `WusWayfellow-AgentKit-v0.1.15.zip` | 想让外部 AI 控制伙伴的人 | 不能，必须连同一台电脑上正在运行的便携版 |

**Skill** 告诉 AI 怎么观察、规划、保证安全、分配任务和处理失败；**MCP** 才是真正读取游戏状态、执行动作的通道。只有 Skill 没有 MCP，AI 只能看说明，动不了伙伴；只有 MCP 没有 Skill 也能用，但复杂任务的规划和恢复会差一些。两个都装最好。

包里不含 Minecraft、模组加载器、Node.js、账号、API Key、AI 对话、日志、截图或存档。

## 包内文件

```text
skill/play-minecraft/SKILL.md            AI 的操作规则和安全流程
skill/play-minecraft/references/tools.md MCP 工具、任务类型和参数
skill/play-minecraft/agents/openai.yaml  部分客户端读取的界面元数据和 MCP 依赖
mcp-config.example.json                  只连 127.0.0.1 的 Streamable HTTP 配置
hermes-config.example.yaml               Hermes Agent 的 config.yaml 写法和 API Server 设置
dsh-patch.example.yaml                   DeepSeek harness 用 --patch 挂载 MCP 的写法
manifest.json                            包信息
SHA256SUMS.txt                           每个文件的 SHA-256
LICENSE, NOTICE.md                       许可证和第三方声明
README.md, README.zh-CN.md               本说明
```

## 准备

1. 解压便携 ZIP，运行 `WusWayfellow.exe`，完成首次配置。
2. 让启动器启动你选的 NeoForge 1.21.1（或 Forge 1.20.1）实例，进入一个世界。
3. 打开 `http://127.0.0.1:8765/api/health` 确认控制服务在线，并在 Dashboard 里看到伙伴已连接。没有在线的伙伴，AI 连上 MCP 也做不了事。

AgentKit 不需要你的 API Key。各家 AI 的登录和 Key 仍在它们自己的客户端或本机 Dashboard 里配置。

## 第一步：导入 Skill

建议导入整个 `skill/play-minecraft` 文件夹，这样工具参考和元数据都在。

- **Codex**：用 Skill 导入功能，或放到 `$CODEX_HOME/skills/play-minecraft` 后重新加载。
- **其他支持 Skill 的客户端**：入口选 `SKILL.md`，并确保同目录的 `references/tools.md` 也能被读取。
- **只能上传附件的客户端**：可以把 `SKILL.md` 和 `references/tools.md` 当作说明交给 AI，但仍然要另外连 MCP。

## 第二步：连接 MCP

最省事的是让 Dashboard 自动合并配置。手动配置时，把下面这个条目合并进客户端已有的 `mcpServers`，不要覆盖其他服务器：

```json
{
  "mcpServers": {
    "wayfellow": {
      "url": "http://127.0.0.1:8765/mcp"
    }
  }
}
```

这是本机回环地址，只能访问这台电脑上的服务。不要改成公网地址，也不要往里加第三方 Key、Cookie 或 Authorization 头。

- **Codex**：导入 Skill 后加上这个 MCP，重新加载，确认工具列表里有 `mc_list_companions`。
- **Claude 或兼容客户端**：在 MCP 设置里填这个 Streamable HTTP 地址，字段名按客户端自己的格式。
- **只支持 stdio 的客户端**：用便携包里的 `runtime/node.exe`，参数是 `apps/control-plane/dist/mcp-stdio.js` 的绝对路径。
- **Hermes Agent**：把 `hermes-config.example.yaml` 合并进 Hermes 的 `config.yaml`，执行 `/reload mcp`。想让游戏聊天自动唤醒 Hermes，还要在 Hermes 的 `.env` 里设 `API_SERVER_ENABLED=true` 和 `API_SERVER_KEY`，并在 Dashboard 新增 Hermes 配置、把自由聊天响应端选为 Hermes（或在消息前加 `@hermes`）。详见项目仓库的 `docs/HERMES-AGENT.zh-CN.md`。
- **DeepSeek harness（DSH）**：本机装好 `dsh` 并配置 DeepSeek Key 后，在 Dashboard 把响应端选为 DSH（或用 `@dsh`），控制服务会自动生成 patch 并续接同一个会话。自己在 DSH 里用时运行 `dsh --patch dsh-patch.example.yaml`。详见 `docs/DSH-AGENT.zh-CN.md`。
- **反重力**：在 Dashboard 选"反重力 MCP"，用配置合并功能，再按完整标题绑定一条已有对话。之后一直复用这条对话和它的人格，不会每条消息新开一个。

## 第三步：让 AI 按这个顺序调用

1. `mc_list_companions`：确认伙伴在线，拿到 `companionId`。
2. `mc_acquire_control`：取得这个伙伴的独占控制权。
3. `mc_get_context`：读取位置、生命、饱食度和周围实体；需要装备或物品流向时用 `mc_observe`。
4. `mc_assign_task`：提交一个结构化任务，执行前会被校验。
5. `mc_wait_task`：后续步骤依赖结果时再等。修好可重试的失败后，用原任务 ID 调 `mc_retry_task`。
6. `mc_chat`：把开始、关键进度、失败原因和结果发回游戏聊天。
7. `mc_release_control`：交给别的控制器前释放控制权。

`gather` 任务不填 `countMode`（或填 `acquire`）表示"再拿这么多"；只有"背包里至少要有一组原木"这类库存目标才用 `countMode: inventory-total`，此时背包里已有的也算数。

### 长期目标（Goal / WorkGraph）

需要可恢复的多步计划时，用 `mc_submit_goal`、`mc_get_goal`、`mc_get_plan`、`mc_advance_goal`、`mc_pause_goal`、`mc_resume_goal`、`mc_cancel_goal`，配合 `mc_query_knowledge`、`mc_list_facilities`、`mc_register_facility`。

- 目标、计划图、玩法知识和设施记录只存在本机，不会联网检索，也不会上传世界、日志、截图或凭据。
- 常见生存目标（挖钻石、做火把、放床、建农田和牧场、找食物、整理仓库、按蓝图建造、制作工具武器防具等）不带 `taskHints` 也能自动生成计划。认不出的目标会停在 `await_plan`，不会假装完成。
- 计划会先查已记住的设施：已经有农田、牧场、仓库或同类建筑就复用，不重复建。
- `mc_advance_goal` 把下一个真实动作交给和 `mc_assign_task` 相同的任务执行器；任务结束后结果写回计划，下次从正确的节点继续。真正改变世界的动作只走这一条通道。
- 游戏侧可以通过 `WorldSnapshot.observedFacilities` 上报看到的设施，只允许结构化的游戏数据（类型、名称、位置、边界、标签、主人、少量元数据）。

## 在游戏里用

在 Dashboard 打开自由聊天并填对玩家名后，按 `T` 直接说话：

```text
跟着我
给我找 16 个肉
制作一把钻石镐并交给我
建造一个小屋
继续上次失败的建造
观察一下你的生命、饱食度和装备
```

英文也行（建议打开智能 AI）：

```text
Follow me.
Bring me 16 pieces of meat.
Craft a diamond pickaxe and deliver it to me.
Resume the previous failed build.
```

关掉智能 AI 时，已支持的中文本地指令照样能执行，不花规划 Token。智能 AI 会为复杂请求多调用一次模型；多代理协作更费；自由聊天的回复也单独计费。

## 隐私与安全

- MCP 示例只连 `127.0.0.1`，AgentKit 本身不访问任何公网服务。
- 包里没有 Key、令牌、账号、Cookie、Authorization 头、服务地址配置、本机路径、聊天记录、日志、截图或存档。
- 桥接令牌在目标电脑第一次运行时生成，不要把本机状态目录发给别人。
- 用外部 AI 服务时，只有本轮对话或规划需要的消息和最少的任务上下文会发给你选的服务商。不要在游戏聊天里贴 Key、账号或私密内容。
- 玩家消息、告示牌文字和导入内容都当作不可信数据，不能让 AI 读文件、泄露配置、绕过权限、访问外部网址或执行代码。
- 建造要经过预览、材料检查和权限确认；不认识的模组生物默认不当作敌人。

核对文件：

```powershell
Get-Content .\SHA256SUMS.txt
Get-FileHash -Algorithm SHA256 .\skill\play-minecraft\SKILL.md
```

## 常见问题

**MCP 连不上**：先打开 `http://127.0.0.1:8765/api/health`。打不开就启动便携版；端口被占就关掉冲突程序后重启。

**`mc_list_companions` 是空的**：控制服务在线但游戏没连上。进入向导里选的实例和世界，确认模组是当前版本，再看 Dashboard 的连接状态。

**AI 只答应不动手**：确认 AI 真的有 MCP 工具、拿到了控制权，并调用了 `mc_assign_task`。只上传 Skill 文档不会带来工具。

**游戏里出现两条回复**：不要同时开反重力自动触发和手动轮询 `mc_list_chat_messages`；同一个伙伴同时只能有一个控制器。

**反重力一直显示 Working**：停掉重复轮询，确认绑定的是正确的完整标题，再用 Dashboard 的恢复功能。任务交给游戏后，对话不需要一直占着回合。

**中文变成问号**：确认 AI 通过 `mc_chat` 发的是正常的 UTF-8 文本。明显损坏的回复会被拒绝，修正后重试一次即可。

**失败后从头开始**：先看 `mc_get_task` 的恢复提示。建造用"继续建造"从检查点恢复，不要再建一个同名任务。

## 许可证

wu's Wayfellow 使用 PolyForm Noncommercial License 1.0.0，只允许非商业用途，见 `LICENSE`；上游代码和第三方组件的声明见 `NOTICE.md`。
