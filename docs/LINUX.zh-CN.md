# 在 Ubuntu / Linux 上运行

控制程序、MCP 服务、Dashboard，以及 Codex、Hermes、DSH 三条 AI 接入都能在 Linux 上运行；CI 的 `Node on Ubuntu` 任务在 `ubuntu-latest` 上构建并测试它们。Windows 便携启动器（`MinecraftCodexCompanion.exe`、HMCL 一键安装、单文件 EXE）和 `scripts/*.ps1` 只支持 Windows，Linux 上需要按下面的步骤手动完成同样的事。

只讨论 NeoForge 1.21.1 主线。

## 先弄清楚：桥接在游戏客户端里

NeoForge 模组分两半：NPC 和任务引擎跑在**服务端**（单机时就是内置服务器），而连接控制程序的桥接跑在**玩家的游戏客户端**里，它按客户端 `config/minecraft-codex-companion.json` 里的 `serverUrl` 去连 `ws://127.0.0.1:8765/bridge`。

所以常见的两种 Ubuntu 用法：

| 场景 | 能不能用 | 说明 |
| --- | --- | --- |
| Ubuntu 桌面当玩家电脑（客户端 + 控制程序 + AI 在同一台） | 可以 | 按本文手动安装，代替 Windows 便携启动器。 |
| 无桌面的 Ubuntu 专用服务器 | 模组可以装 | 服务端装同一个模组（方案 A）。控制程序和 AI 仍跑在每个玩家自己的电脑上，因为桥接在客户端。 |
| 游戏在 Windows，控制程序和 AI 放在局域网里的 Ubuntu 上 | 可以 | 远程模式：`MC_REMOTE_LISTEN=on` 打开带令牌的远程端口，见 [REMOTE.zh-CN.md](REMOTE.zh-CN.md)。 |
| 专用服务器上集中跑一个控制程序给所有玩家用 | 未验证 | 远程模式按一位玩家一个控制程序设计，多人共用还没验证。 |

Hermes 或 DSH 本身可以放在 Linux 服务器上，由玩家电脑上的控制程序远程调用，见下文。

## 1. 安装依赖

需要 Node.js 24 或更高版本。Ubuntu 软件源里的 `nodejs` 版本太旧，请用 NodeSource 或 nvm：

```bash
curl -fsSL https://deb.nodesource.com/setup_24.x | sudo -E bash -
sudo apt-get install -y nodejs git
```

自己构建模组还需要 Java 21：`sudo apt-get install -y openjdk-21-jdk-headless`。

## 2. 构建并启动控制程序

```bash
git clone https://github.com/wuhanhao456/minecraft-codex-companion.git
cd minecraft-codex-companion
npm ci
npm run build          # protocol + 控制程序 + Dashboard
npm run start -w @mc/control-plane
```

`package-lock.json` 默认走 `registry.npmmirror.com`，国内网络直接用即可；在海外服务器上很慢时可以参照 CI，临时把地址换成 `registry.npmjs.org` 再 `npm ci`，装完 `git checkout package-lock.json`。

控制程序和 Dashboard 都在 `http://127.0.0.1:8765`，MCP 在 `http://127.0.0.1:8765/mcp`，stdio 方式是 `node apps/control-plane/dist/mcp-stdio.js`。

常用环境变量：

- `PORT`：端口，默认 8765。
- `MC_COMPANION_STATE_DIR`：状态目录，默认 `~/.local/share/MinecraftCodexCompanion`。
- `MC_BRIDGE_TOKEN`：指定桥接令牌（至少 16 个字符），不设时自动生成到状态目录的 `bridge-token.txt`。

### 用 systemd 常驻

```ini
# ~/.config/systemd/user/mc-companion.service
[Unit]
Description=Minecraft Codex Companion control plane

[Service]
WorkingDirectory=%h/minecraft-codex-companion
ExecStart=/usr/bin/node apps/control-plane/dist/server.js
Restart=on-failure

[Install]
WantedBy=default.target
```

```bash
systemctl --user daemon-reload
systemctl --user enable --now mc-companion
loginctl enable-linger "$USER"   # 不登录也保持运行
```

### 在没有桌面的机器上打开 Dashboard

控制程序默认只监听本机。在局域网里可以打开远程模式（见 [REMOTE.zh-CN.md](REMOTE.zh-CN.md)），用浏览器加令牌直接访问；或者从自己的电脑用 SSH 端口转发访问：

```bash
ssh -L 8765:127.0.0.1:8765 user@服务器
```

然后在本机浏览器打开 `http://127.0.0.1:8765`。

## 3. API Key 的保存方式

在 Dashboard 里给“自定义 Codex 接口”“Claude 接口”“Hermes”填写的 API Key：

- Windows 上用 DPAPI 加密。
- Linux / macOS 上用 AES-256-GCM 加密，密钥是状态目录里的 `secret-key.bin`（权限 600）。它和 `bridge-token.txt` 一样，依赖操作系统的文件权限：能以同一用户身份读取状态目录的人就能解出 Key。不要把状态目录放到共享盘或备份到公开位置。

也可以不经过 Dashboard，直接用环境变量，例如 Hermes 的 `MC_HERMES_URL`、`MC_HERMES_API_KEY`。

## 4. 让游戏客户端连上控制程序

Windows 启动器会自动写客户端配置；Linux 上手动做一次：

1. 把 NeoForge 模组 JAR 放进游戏实例的 `mods/`。自己构建：`cd mods/neoforge-1.21.1 && ./gradlew build`，产物在 `build/libs/`。
2. 启动一次游戏，生成 `config/minecraft-codex-companion.json`，然后退出。
3. 把状态目录里 `bridge-token.txt` 的内容填进该文件的 `token`，`serverUrl` 保持 `ws://127.0.0.1:8765/bridge`（改了端口就同步改）。
4. 先启动控制程序，再进游戏。Dashboard 显示桥接已连接即可。

专用服务器上的服务端配置仍是 `config/minecraft-codex-companion-server.json`，与操作系统无关。

## 5. AI 接入

- **Codex**：`npm ci` 已安装 Linux 版 Codex 二进制（`@openai/codex-linux-x64` 或 arm64）。用 `npx codex login` 登录（无桌面时用 `npx codex login --device-auth` 设备码登录），Dashboard 里的“跟随 Codex”就会使用这个登录。
- **Hermes**：Hermes 在 Linux 上原生运行，配置在 `~/.hermes/config.yaml`，合并 `agent-kit/hermes-config.example.yaml` 即可，详见 [HERMES-AGENT.zh-CN.md](HERMES-AGENT.zh-CN.md)。Hermes 放在另一台 Linux 服务器上时，在玩家电脑上设置 `MC_HERMES_URL=http://服务器:端口` 并用 `MC_HERMES_ALLOW_HOSTS` 放行该主机。
- **DSH**：Linux 上直接以 `dsh` 命令运行，不需要 shell。找不到命令时用 `MC_DSH_COMMAND` 指定完整路径，详见 [DSH-AGENT.zh-CN.md](DSH-AGENT.zh-CN.md)。

离线验证这三条接入：`npm run smoke:offline && npm run smoke:hermes && npm run smoke:dsh`。

## 尚未支持

- Windows 便携启动器、HMCL 安装/更新、单文件 EXE、反重力（Antigravity）接入和 `scripts/*.ps1` 实机脚本只支持 Windows。`npm run build:neoforge` 也走 PowerShell，Linux 上直接用 `./gradlew build`。
- 远程模式（`MC_REMOTE_LISTEN`）让另一台电脑上的游戏、浏览器和 MCP 客户端带令牌连进来，见 [REMOTE.zh-CN.md](REMOTE.zh-CN.md)。多位玩家共用一个控制程序还没验证。
- 以上 Linux 流程已在 CI 和云端容器里通过构建、单元测试和离线冒烟测试，还没有在真实的 Ubuntu 游戏客户端或专用服务器上实机验证。
