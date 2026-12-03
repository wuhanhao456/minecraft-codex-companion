# 第三方内容引入规则

本项目会参考一些公开的建筑格式和工具，但只把许可清楚、可以安全再分发的内容放进发布包。本文记录这些取舍。

## 参考过但没有打包的项目

| 项目 | 许可 | 处理方式 |
| --- | --- | --- |
| [Litematica](https://github.com/maruohon/litematica) | LGPL-3.0 | 只用来核对 `.litematic` 格式，不复制代码或资源 |
| [ObjToSchematic](https://github.com/LucasDower/ObjToSchematic) | BSD-3-Clause | 可作为离线把模型转成结构的工具，便携包不附带 |
| [schematic4j](https://github.com/SandroHc/schematic4j) | MIT | Java 结构解析的备选；自带解析器已够用，暂不加依赖 |
| [Prismarine Schematic](https://github.com/PrismarineJS/prismarine-schematic) | MIT | 参考跨版本读写接口，没有加运行时依赖 |
| [EngineHub SchematicWebViewer](https://github.com/EngineHub/SchematicWebViewer) | MIT | 参考 `.schem` 预览，不复制也不运行它的前端 |
| [Sponge Schematic Specification](https://github.com/SpongePowered/Schematic-Specification) | 仓库未声明许可 | 只对照格式概念，许可明确前不复制规范文本 |

网上能找到的不少结构文件合集没有写明许可证。能公开下载不等于允许再分发，所以都没有导入。也没有找到同时满足"许可明确、版本兼容、不含命令 / NBT / 刷怪笼、可以审计"的刷线机或刷怪塔结构，内置模板因此全部自己生成。

## 现在的做法

- 你可以在本机导入 JSON、Sponge `.schem`、Litematica `.litematic` 和 PNG，文件不会上传。
- 导入后只生成待确认的预览，统一经过方块白名单、安全属性、体积和数量限制。
- 命令方块、结构方块、拼图方块、刷怪笼、传送门、方块实体 NBT 和自动执行内容一律拒绝。
- 九个内置模板都由项目自己生成，声明为 CC0-1.0；刷石机的水和岩浆用标准的桶交互放置，刷怪塔不含刷怪笼，所有模板都不含命令和 NBT。
- 外部 Skill 必须写明作者、许可和 HTTPS 来源，通过敏感数据检查后还要你在本机批准；内容哈希一变，批准就失效。

## 新内容的门槛

要把公开的 Skill、MCP 或建筑结构加进发布包，必须同时满足：

1. 许可证明确允许再分发；
2. 固定到某个版本或提交；
3. 不含安装脚本和可执行文件；
4. 默认没有网络和文件权限；
5. 不含密钥或本机路径；
6. 通过静态安全检查和离线测试；
7. 来源、版本、许可证和 SHA-256 记录在 [NOTICE.md](../NOTICE.md) 里。

任何一条不满足，就只能作为你自己选择的本地文件使用，不进入发布包。
