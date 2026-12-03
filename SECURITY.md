# Security policy

## What stays on your computer

wu's Wayfellow is built around a local boundary:

- The Dashboard, the game bridge and the HTTP MCP server listen on loopback by default. The optional remote listener (`MC_REMOTE_LISTEN`, see `docs/REMOTE.zh-CN.md`) requires a remote access token on every request except the bridge, which authenticates with the bridge token.
- API keys are stored in the local state directory, encrypted with Windows DPAPI, or with AES-256-GCM and an owner-only key file on Linux and macOS.
- Worlds, screenshots, logs, launcher accounts, bridge tokens and local AI settings are never part of the source tree or the release files.
- Remote AI providers receive redacted text only, never local files or images.
- The Antigravity integration only adds the Minecraft MCP entry to the chosen configuration, and backs the file up first.

Release builds fail if they find local paths, credentials, state files, worlds or unsafe links in the package. The published installer is also scanned with an offline ClamAV database; scan reports never upload files or hashes.

## Reporting a vulnerability

Use GitHub's private vulnerability reporting for this repository. Please do not include real API keys, account data, worlds or private logs; a minimal reproduction with made-up data is best. Do not open a public issue for security problems.

## Supported versions

Only the latest release is supported. The main line is NeoForge 1.21.1 with HMCL; Forge 1.20.1 receives maintenance fixes only. Microsoft-account login through HMCL and the official Minecraft Launcher have not been through live acceptance yet.
