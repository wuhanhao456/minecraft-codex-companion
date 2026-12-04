# Security policy

## What stays on your computer

wu's Wayfellow is built around a local boundary:

- The dashboard, the game bridge and the HTTP MCP server listen on loopback by default. The optional remote listener (`MC_REMOTE_LISTEN`, see `docs/REMOTE.zh-CN.md`) requires a remote access token on every request except the bridge, which authenticates with the bridge token.
- The chat-wake API key is stored in the local state directory, encrypted with Windows DPAPI, or with AES-256-GCM and an owner-only key file on Linux and macOS.
- Worlds, screenshots, logs, launcher accounts, bridge tokens and local settings are never part of the source tree or the release files.
- Tool results sent to the AI are redacted for tokens and local paths.
- Blueprint files are read only from the game's schematic folders and the configured local folders, as data: commands and block-entity NBT are refused, and files read from the game computer are capped at 8 MB.

## Reporting a vulnerability

Use GitHub's private vulnerability reporting for this repository. Please do not include real API keys, account data, worlds or private logs; a minimal reproduction with made-up data is best. Do not open a public issue for security problems.

## Supported versions

Only the latest release is supported, on NeoForge 1.21.1.
