# Notices

wu's Wayfellow is released under the PolyForm Noncommercial License 1.0.0 (see `LICENSE`).
That license covers the project as a whole and every change made in this repository.
The parts listed below come from other people and keep their own terms. Nothing in
`LICENSE` replaces or narrows those terms.

## Upstream project (MIT)

This repository started as a fork of *minecraft-codex-companion* by Hakurei
(github.com/Hakurei-git/minecraft-codex-companion). Code and assets written there are used
under the MIT License, whose notice must stay with every copy:

```text
MIT License

Copyright (c) 2026 Hakurei

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

The same text is kept in `LICENSES/MIT-Hakurei.txt`. The upstream code as published by
Hakurei remains available from the upstream repository under the MIT License.

## Bundled third-party files

| Component | Where | License | Notes |
| --- | --- | --- | --- |
| Queen Cats & Dogs textures and reference geometry (Ronald Cabrera) | `assets/third_party/queen-cats-dogs/` and the NeoForge mod's default companion look | CC0-1.0 | See the README in that folder. |

npm packages that `npm ci` installs keep their own licenses in their folders (mostly MIT,
ISC, BSD and Apache-2.0).

Built-in build templates under `apps/control-plane` are declared CC0-1.0 in their
metadata, as they were published upstream.

## Referenced, not included

- Minecraft, NeoForge, JEI, Curios, Iron's Spells, Ars Nouveau, Sophisticated
  Storage/Backpacks, Create, Litematica, WorldEdit and the other supported mods are
  compiled against, detected at runtime, or have their published file formats read only. Their files are not redistributed.
- Yes Steve Model (YSM) support reads the published model format. No YSM or OpenYSM code
  is copied, and encrypted `.ysm` files are refused.

## Trademarks

Minecraft is a trademark of Mojang Synergies AB. Other names belong to their owners. wu's Wayfellow is not
affiliated with or endorsed by any of them.
