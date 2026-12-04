# 参与 wu's Wayfellow

[English](CONTRIBUTING.md)

欢迎修 Bug、加新能力、写整合包适配、改文档和翻译。

## 贡献内容的许可

本项目使用 [PolyForm Noncommercial License 1.0.0](LICENSE)。提交 Pull Request 即表示你同意贡献内容按这个许可证发布，并且同意维护者可以按其他条款（例如单独的商业授权）再授权给他人。不能这样授权的代码请不要提交。

第三方内容（代码、模型、贴图、蓝图、Skill、JAR）只有在许可证允许再分发时才能加入。请在文件旁记录来源、版本、许可证和 SHA-256，并写进 [NOTICE.md](NOTICE.md)。伙伴支持的可选模组（魔法、Create 等）只做兼容，不随项目打包。

## 报告问题

1. 先搜一下已有的 Issue。
2. 尽量用最新版本、独立实例和临时世界复现。
3. 去掉 API Key、服务地址、账号数据、本机路径、对话内容、完整日志、截图和存档，除非一小段脱敏摘录确实必要。
4. 使用 Issue 表单。安全问题按 [SECURITY.md](SECURITY.md) 私下报告，不要开公开 Issue。

## 开发环境

需要 Node.js 24+，构建模组需要 Java 21。

```bash
npm ci
npm run build
npm run typecheck
npm test
npm run build:mod
```

每个分支只做一件事，描述改动时说清楚玩家能看到什么变化。

## 需要跑的测试

| 改了什么 | 跑什么 |
| --- | --- |
| 只改文档 | 检查链接、Markdown 渲染和中英文互链 |
| TypeScript | 受影响工作区的测试和 `npm run typecheck` |
| 模组 | `npm run build:mod`，并说明在临时世界做过的实机测试 |
| 任务链 | 按情况补充解析、前置条件、中断、持久化或交付的确定性回归测试 |

## 隐私与安全规则

- 不要提交 API Key、Token、Cookie、账号文件、私有服务地址配置、本机路径、对话、运行状态、日志、截图或存档。
- 不要为了让测试通过而放宽"只监听本机"、脱敏、路径检查、权限检查或任务校验。
- 蓝图、模型、皮肤和库必须来源清楚、许可证兼容。

## Pull Request

说明问题和预期行为、影响的功能或任务链、跑了哪些测试和结果，以及更新了哪些文档。
