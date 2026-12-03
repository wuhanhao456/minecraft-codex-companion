# Contributing to wu's Wayfellow

[简体中文](CONTRIBUTING.zh-CN.md)

Bug fixes, new companion abilities, modpack adapters, documentation and translations are all welcome.

## License of contributions

The project is licensed under the [PolyForm Noncommercial License 1.0.0](LICENSE). By sending a pull request you agree that your contribution is published under that license, and that the maintainer may also license it to others on other terms (for example a separate commercial license). Do not send code you cannot license that way.

Third-party material (code, models, textures, blueprints, skills, JARs) may only be added when its license allows redistribution. Record its source, version, license and SHA-256 next to the files, and add it to [NOTICE.md](NOTICE.md). Optional mods the companion supports, such as dragon or magic mods, are integrated, never bundled.

## Reporting a problem

1. Search the existing issues first.
2. If you can, reproduce it with the latest release in a separate instance and a throwaway world.
3. Leave out API keys, endpoints, account data, local paths, conversation text, full logs, screenshots and worlds unless a short redacted excerpt is essential.
4. Use the issue forms. Security problems go through [SECURITY.md](SECURITY.md), not public issues.

## Development setup

You need Node.js 24+. The NeoForge 1.21.1 mod builds with Java 21; the Forge 1.20.1 mod with Java 17. The Windows packaging and live scripts need PowerShell 5.1+; on Linux, see [docs/LINUX.zh-CN.md](docs/LINUX.zh-CN.md).

```powershell
npm install
npm run build
npm run typecheck
npm run build:neoforge
```

Keep each branch focused, and describe the change in terms of what a player sees.

## Tests to run

| You changed | Run |
| --- | --- |
| Docs only | Check links, Markdown rendering and the English/Chinese cross-links |
| TypeScript | The affected workspace tests and `npm run typecheck` (on Linux: `npm run test:linux`) |
| The NeoForge or Forge mod | That module's `gradlew build`, plus notes on any live test in a throwaway world |
| The installer or packaging | `npm run test:single-exe`; release candidates must also pass the package and antivirus gates |
| A task chain | Deterministic regression tests for parsing, prerequisites, interruption, persistence or delivery, whichever apply |

## Privacy and safety rules

- Never commit API keys, tokens, cookies, account files, private endpoint profiles, local paths, conversations, runtime state, logs, screenshots or worlds.
- Do not weaken the loopback-only defaults, redaction, path checks, permission checks or task validation to make a test pass.
- External skills, MCP metadata, blueprints, skins and libraries need a clear source and a compatible license.

## Pull requests

Explain the problem and the expected behavior, the Minecraft version, loader, AI entry or task chain affected, the tests you ran and their results, and which docs you updated.
