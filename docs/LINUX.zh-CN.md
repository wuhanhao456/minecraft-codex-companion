# 在 Ubuntu / Linux 上运行

控制程序、MCP 服务和控制面板都能在 Linux 上运行；CI 在 `ubuntu-latest` 上构建并测试它们。

## 先弄清楚：桥接在游戏客户端里

模组分两半：NPC 和任务引擎跑在**服务端**（单机时就是内置服务器），连接控制程序的桥接跑在**玩家的游戏客户端**里，按客户端 `config/wayfellow.json` 里的 `serverUrl` 去连控制程序。

| 场景 | 能不能用 | 说明 |
| --- | --- | --- |
| Ubuntu 桌面当玩家电脑（游戏 + 控制程序 + AI 同一台） | 可以 | 按本文安装 |
| 游戏在 Windows，控制程序和 AI 在局域网里的 Ubuntu 上 | 可以 | 远程模式，见 [REMOTE.zh-CN.md](REMOTE.zh-CN.md) |
| 无桌面的 Ubuntu 专用服务器 | 模组可以装 | 控制程序和 AI 仍跟着每个玩家，因为桥接在客户端 |

## 1. 安装依赖

需要 Node.js 24 或更高版本。Ubuntu 软件源里的 `nodejs` 太旧，用 NodeSource 或 nvm：

```bash
curl -fsSL https://deb.nodesource.com/setup_24.x | sudo -E bash -
sudo apt-get install -y nodejs git
```

自己构建模组还需要 Java 21：`sudo apt-get install -y openjdk-21-jdk-headless`。

## 2. 构建并启动

```bash
git clone https://github.com/wuhanhao456/wus-wayfellow.git
cd wus-wayfellow
npm ci
npm run build
npm run start -w @mc/control-plane
```

`package-lock.json` 默认走 `registry.npmmirror.com`。海外服务器上很慢时，参照 CI 临时把地址换成 `registry.npmjs.org` 再 `npm ci`，装完 `git checkout package-lock.json`。

控制面板在 `http://127.0.0.1:8765`，MCP 在 `http://127.0.0.1:8765/mcp`。环境变量见[使用说明](USER-GUIDE.zh-CN.md#8-环境变量)。

### 用 systemd 常驻

```ini
# ~/.config/systemd/user/wayfellow.service
[Unit]
Description=wu's Wayfellow control program

[Service]
WorkingDirectory=%h/wus-wayfellow
Environment=PORT=8765
ExecStart=/usr/bin/node apps/control-plane/dist/server.js
Restart=on-failure

[Install]
WantedBy=default.target
```

```bash
systemctl --user daemon-reload
systemctl --user enable --now wayfellow
loginctl enable-linger "$USER"   # 不登录也保持运行
```

### 在没有桌面的机器上打开控制面板

在局域网里打开远程模式（见 [REMOTE.zh-CN.md](REMOTE.zh-CN.md)）用浏览器加令牌访问，或者从自己的电脑用 SSH 端口转发：

```bash
ssh -L 8765:127.0.0.1:8765 user@服务器
```

## 3. 密钥的保存方式

"聊天时叫醒 AI"里填的密钥在所有系统上都用 AES-256-GCM 加密，密钥是状态目录里的 `secret-key.bin`（权限 600）。能以同一用户身份读取状态目录的人就能解出它，不要把状态目录放到共享盘或公开备份里。

## 4. 让游戏连上控制程序

1. 把模组 JAR 放进游戏实例的 `mods/`。自己构建：`npm run build:mod`，产物在 `mods/neoforge-1.21.1/build/libs/`。
2. 启动一次游戏，生成 `config/wayfellow.json`，退出。
3. 把控制面板"游戏电脑上的模组设置"里的 `serverUrl` 和 `token` 填进去（也可以进游戏按 Alt + G 在设置里填）。
4. 先启动控制程序，再进游戏。面板顶栏显示"游戏已连接"即可。

## 5. 接 AI

在 AI 的 MCP 设置里加控制面板给的通用配置。AI 和控制程序在同一台机器上时就是：

```json
{ "mcpServers": { "wayfellow": { "type": "http", "url": "http://127.0.0.1:8765/mcp" } } }
```

只在收到消息时才行动的 AI（例如 Hermes 的 OpenAI 兼容 API，默认 `http://127.0.0.1:8642/v1`），再在面板的"聊天时叫醒 AI"里填地址和密钥。

## 从 0.1.x 升级

0.2.0 把控制程序改成了"一个通用 MCP + 一个伙伴"。已经在用旧版的机器：

1. `git pull`、`npm ci`、`npm run build`，然后 `systemctl --user restart wayfellow`。端口、远程端口和令牌不变，`systemd` 服务和 AI 那边的 MCP 地址都不用改。
2. **游戏电脑上的模组 JAR 必须同时换成 0.6.0**，新旧版本互相连不上。
3. MCP 工具名全部换了（例如 `mc_get_context` → `mc_status`，`mc_assign_task` → `mc_do`）。AI 重新连接后会读到新工具；如果 AI 的配置里按名字过滤了工具（例如只放行 `mc_*`），通配写法不用改。
4. 旧版里配置的 Hermes 接口会自动迁移成"聊天时叫醒 AI"，保留地址、模型和密钥；旧版"自由聊天"开着时它就是开启状态。旧 Windows 版用 DPAPI 保存的密钥读不出来，会被丢掉并在动态里提示你重新填写。
5. 旧版的 AI 配置、技能、目标、知识库等状态文件不会再被读取，也不会被删除，确认没问题后可以手动清理。
6. 伙伴名字是旧默认名时，AI 下次连上会自己重新取名和写人设。
