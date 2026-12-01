# CI 与发布稳定版

仓库有三个 GitHub Actions 工作流，都在 `.github/workflows/` 下。

## CI（`ci.yml`）

每次推送到 `main` 和每个 PR 都会运行（只改文档时跳过）：

- **Node**（Windows）：`npm ci`、版本一致性检查、`npm run build`、`npm run typecheck`、`npm test`。
  `npm test` 里有 PowerShell 测试和 Windows 路径逻辑，所以放在 Windows 上跑。
- **NeoForge 1.21.1**（Ubuntu）：`./gradlew build`，含单元测试。成功后上传开发版桥接 JAR，保留 3 天。

同一分支或 PR 有新推送时，旧的运行会自动取消。

## 发布稳定版（`release.yml`）

出新版本只需两步：

```bash
npm run version:bump -- 0.1.15   # 同步修改所有带版本号的文件
git commit -am "Release 0.1.15"   # 合并到 main
```

合并到 `main` 后 CI 先跑；CI 通过时，发布工作流发现 `v0.1.15` 还没有 Release，就会：

1. 在 Windows 上构建 Setup EXE（用 ClamAV 扫描）、AgentKit ZIP、NeoForge 1.21.1 与 Forge 1.20.1 桥接 JAR；
2. 创建标签 `v0.1.15` 和对应的 GitHub Release，标记为最新稳定版，说明里附 SHA-256 和自动生成的更新记录；
3. 只保留最新 3 个 Release，更早的 Release 连同附件一起删除（git 标签保留，旧版本仍可检出）。数量由 `release.yml` 里的 `KEEP_RELEASES` 控制。

**EXE 没变就不重新编译。** 发布前会对所有可能进入 EXE 和 JAR 的源文件算一个哈希（先把版本号抹掉，单纯改版本号不算变更），并和最新 Release 记录的哈希比较：

- 相同：直接沿用上一个 Release 的 Setup EXE 和两个 JAR（按它公布的 SHA-256 校验后再上传），只重新打 AgentKit ZIP，几分钟就能发完。沿用的 EXE 内部显示的仍是上一版的版本号。
- 不同，或上一个 Release 没有记录哈希：完整重新编译并用 ClamAV 扫描。
- 想强制重编：在 Actions 页面手动运行 Release，勾选 `force-rebuild`。

不计入哈希的只有：`docs/`、`.github/`、`agent-kit/`、根目录的 `*.md`、测试文件。

版本号带 `-`（如 `0.2.0-beta.1`）时发布为预发布版，不会成为“最新版”。

其他触发方式：

- 手动推送标签 `v<版本号>`：标签必须和 `package.json` 的版本一致，会先完整跑一遍 CI 再发布。
- 在 Actions 页面手动运行 Release：同样先跑 CI。
- 修改发布脚本的 PR：只做一次完整构建演练，不发布。

版本号没变时，CI 跑完后发布工作流只做一次约十秒的检查就结束。

`npm run version:check` 可检查所有文件的版本号是否一致；CI 和发布都会执行这项检查。

## 清理（`cleanup.yml`）

每周一 03:17 UTC 自动运行，也可在 Actions 页面手动运行（可选“只列出不删除”）：

- 删除 14 天前已结束的工作流运行（连同日志和附件）；
- 删除 3 天前的构建附件；
- 删除 PR 留下的缓存，以及 `main` 上 7 天没用过的缓存。

发布用的中间附件只保留 1 天，CI 的开发版 JAR 和测试报告只保留 3 天。
