# 单文件安装包

除了便携 ZIP，还可以生成一个 `WusWayfellow-Setup.exe`。用户双击即可安装，不用先解压，也不需要管理员权限。

## 安装时发生了什么

1. 安装器从自身读出压缩包和每个文件的 SHA-256 清单。
2. 拒绝绝对路径、`..`、NTFS 备用数据流、Windows 设备名、重复路径和符号链接。
3. 解压到 `%LOCALAPPDATA%\WusWayfellow\Application\releases\<内容标识>`。
4. 逐个重新计算 SHA-256，全部一致才算装好。
5. 在同一磁盘内重命名成正式版本目录，再原子替换 `current.json`。
6. 从校验过的目录启动 `WusWayfellow.exe`。

配置、API Key、桥接令牌和运行日志由程序在用户状态目录里生成，**不在安装包里**。`current.json` 只记包标识和相对目录，不含本机绝对路径。

## 升级与损坏恢复

- 版本目录名由整个负载的内容算出，同样的内容会直接复用已经校验过的目录。
- 新版本先写进一个随机的临时目录，验证通过后才变成正式版本，不会把装了一半的版本设为当前版本。
- 安装时不删除旧版本。
- 已装的版本被改过、损坏或多了不认识的文件时，安装器不会删除、覆盖或继续运行它，而是另建一个干净的 `repair` 版本并切换过去。
- 只清理本次进程自己建的临时目录，不扫描、不删除用户的其他目录。

## 打包前的隐私检查

`scripts/build-single-exe.ps1` 在嵌入前会再检查一遍便携包目录：

- `portable-manifest.json` 必须覆盖所有文件的 SHA-256；
- 不允许 `.env`、密钥、PEM、运行配置、桥接令牌、日志、存档、截图和 saves 目录；
- 不允许重解析点；
- 扫描非依赖的文本文件，发现构建机用户目录、项目绝对路径、疑似 API Key 或 Bearer Token 就失败；
- 资源清单只含相对路径、大小和 SHA-256；
- 最后再扫一遍生成的 EXE，确认没有嵌入构建机路径。

构建和测试不调用外部 API，不读取用户已有配置，也不上传 EXE、哈希或扫描结果。

## 构建

```powershell
npm run build:single-exe     # 用已经通过检查的便携包目录生成
npm run release:single-exe   # 从源码重建便携包后再生成
```

输出在 `build\single-exe\`：`WusWayfellow-Setup.exe` 给用户下载，`SHA256SUMS.txt` 和 `single-exe-build.json` 给发布者校验和审计。

脚本用 Windows 自带的 .NET Framework 4.8 编译器 `csc.exe` 生成一个没有附带文件的 WinExe，压缩负载作为私有资源嵌入，运行时不下载任何框架或代码。Windows 10/11 自带兼容的 .NET Framework。

未签名的开发版可能触发 SmartScreen 提示。正式发布时提供代码签名证书指纹：

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/build-single-exe.ps1 `
  -BuildPortable `
  -RequireSignature `
  -SigningCertificateThumbprint $env:MC_COMPANION_SIGNING_CERT_SHA1
```

默认不请求时间戳服务器，避免构建时产生网络请求；只有显式传入 `-TimestampUrl` 才会请求 RFC 3161 时间戳。证书、私钥和指纹都不会写进负载或源码。

## 离线测试

```powershell
npm run test:single-exe
```

只使用系统临时目录和一个不联网、不启动 Minecraft 的假程序，覆盖：同样输入两次构建字节完全一致；嵌入包和逐文件哈希自检；解压、复核并真正启动装好的假程序；同版本重复安装直接复用；新版本原子切换且保留旧版本；已装目录出现陌生文件时改用 repair 目录；切换后不残留临时文件。
