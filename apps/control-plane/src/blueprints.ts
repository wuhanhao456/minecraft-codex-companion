import { readdir, readFile, stat } from "node:fs/promises";
import path from "node:path";
import type { BridgeFileEntry, BuildPlan } from "@mc/protocol";
import { MAX_BRIDGE_FILE_BYTES } from "@mc/protocol";
import { blueprintFormat, importBlueprintBytes } from "./build-importer.js";
import type { BuildPlanStore } from "./build-plan-store.js";
import { ControlError } from "./errors.js";

/**
 * Everything the AI can build, in one list:
 * - built-in templates and blueprints the player imported in the Dashboard;
 * - schematic files on the game computer (Create's `schematics/`, Litematica,
 *   WorldEdit), read through the bridge so remote mode works too;
 * - schematic folders on the control-program machine (state dir `blueprints/`
 *   plus MC_BLUEPRINT_DIRS).
 * The agent lists, inspects and builds by id; nobody has to confirm a plan.
 */

export type BlueprintOrigin = "built-in" | "imported" | "game" | "local";

export interface BlueprintEntry {
  /** plan:<uuid>, game:<root>/<path> or local:<index>/<path>. */
  id: string;
  name: string;
  origin: BlueprintOrigin;
  format: string;
  /** Relative file path for game/local files. */
  path?: string;
  bytes?: number;
  modifiedAt?: string;
  /** Known once the blueprint was parsed. */
  blockCount?: number;
  size?: { x: number; y: number; z: number };
}

export interface GameFileAccess {
  listFiles(kind: "blueprints"): Promise<BridgeFileEntry[]>;
  readFile(kind: "blueprints", path: string): Promise<Buffer>;
}

const MAX_LOCAL_FILES = 2_000;
const MAX_LOCAL_DEPTH = 5;

function displayName(filePath: string): string {
  return path.basename(filePath).replace(/\.[^.]+$/u, "").replace(/[_-]+/gu, " ").trim() || filePath;
}

export class BlueprintLibrary {
  readonly #plans: BuildPlanStore;
  readonly #localDirectories: string[];
  readonly #game: () => GameFileAccess | null;
  /** File id + size + mtime → parsed plan id, so a file is parsed once. */
  readonly #parsed = new Map<string, string>();

  constructor(options: {
    plans: BuildPlanStore;
    localDirectories?: string[];
    game: () => GameFileAccess | null;
  }) {
    this.#plans = options.plans;
    this.#localDirectories = [...new Set((options.localDirectories ?? []).map((entry) => path.resolve(entry)))];
    this.#game = options.game;
  }

  localDirectories(): string[] {
    return [...this.#localDirectories];
  }

  async list(query = ""): Promise<{ blueprints: BlueprintEntry[]; warnings: string[] }> {
    const warnings: string[] = [];
    const entries: BlueprintEntry[] = this.#plans.list().map((plan) => ({
      id: `plan:${plan.id}`,
      name: plan.name,
      origin: plan.builtIn ? "built-in" : "imported",
      format: plan.source,
      blockCount: plan.blocks.length,
      size: plan.size,
    }));
    const game = this.#game();
    if (game) {
      try {
        for (const file of await game.listFiles("blueprints")) {
          const format = blueprintFormat(file.path);
          if (!format) continue;
          entries.push({
            id: `game:${file.root}/${file.path}`,
            name: displayName(file.path),
            origin: "game",
            format,
            path: `${file.root}/${file.path}`,
            bytes: file.size,
            ...(file.modifiedAt ? { modifiedAt: file.modifiedAt } : {}),
            ...this.#parsedFacts(`game:${file.root}/${file.path}`, file.size, file.modifiedAt),
          });
        }
      } catch (caught) {
        warnings.push(`游戏电脑上的蓝图暂时读不到：${caught instanceof Error ? caught.message : String(caught)}`);
      }
    } else {
      warnings.push("游戏没有连接，暂时看不到游戏电脑上的 schematics 文件夹");
    }
    for (const [index, directory] of this.#localDirectories.entries()) {
      for (const file of await this.#scanLocal(directory)) {
        const id = `local:${index}/${file.path}`;
        entries.push({
          id,
          name: displayName(file.path),
          origin: "local",
          format: blueprintFormat(file.path) ?? "unknown",
          path: file.path,
          bytes: file.size,
          modifiedAt: file.modifiedAt,
          ...this.#parsedFacts(id, file.size, file.modifiedAt),
        });
      }
    }
    const needle = query.trim().toLocaleLowerCase("zh-CN");
    const filtered = needle
      ? entries.filter((entry) => `${entry.name} ${entry.path ?? ""}`.toLocaleLowerCase("zh-CN").includes(needle))
      : entries;
    return { blueprints: filtered, warnings };
  }

  /** Parses (once) and returns the build plan for a library id. */
  async load(id: string): Promise<BuildPlan> {
    if (id.startsWith("plan:")) return this.#plans.get(id.slice(5));
    // Accept a bare plan uuid too; agents sometimes pass the plan id directly.
    if (/^[0-9a-f-]{36}$/iu.test(id)) return this.#plans.get(id);
    if (id.startsWith("game:")) {
      const game = this.#game();
      if (!game) throw new ControlError({ code: "GAME_NOT_CONNECTED", message: "游戏没有连接，读不到游戏电脑上的蓝图", statusCode: 409 });
      const relative = id.slice(5);
      const listed = (await game.listFiles("blueprints")).find((file) => `${file.root}/${file.path}` === relative);
      if (!listed) throw this.#notFound(id);
      return this.#parse(id, listed.size, listed.modifiedAt, relative, () => game.readFile("blueprints", relative));
    }
    if (id.startsWith("local:")) {
      const match = /^local:(\d+)\/(.+)$/u.exec(id);
      const directory = match ? this.#localDirectories[Number(match[1])] : undefined;
      if (!match || !directory) throw this.#notFound(id);
      const relative = match[2]!;
      const absolute = path.resolve(directory, relative);
      if (!absolute.startsWith(directory + path.sep)) throw this.#notFound(id);
      const details = await stat(absolute).catch(() => null);
      if (!details?.isFile()) throw this.#notFound(id);
      if (details.size > MAX_BRIDGE_FILE_BYTES) {
        throw new ControlError({ code: "BLUEPRINT_TOO_LARGE", message: "蓝图文件超过 8 MB", statusCode: 413 });
      }
      return this.#parse(id, details.size, details.mtime.toISOString(), relative, () => readFile(absolute));
    }
    throw this.#notFound(id);
  }

  #parsedFacts(id: string, size: number, modifiedAt?: string): Pick<BlueprintEntry, "blockCount" | "size"> {
    const planId = this.#parsed.get(`${id}\u0000${size}\u0000${modifiedAt ?? ""}`);
    if (!planId) return {};
    try {
      const plan = this.#plans.get(planId);
      return { blockCount: plan.blocks.length, size: plan.size };
    } catch {
      return {};
    }
  }

  async #parse(id: string, size: number, modifiedAt: string | undefined, relative: string, read: () => Promise<Buffer>): Promise<BuildPlan> {
    const key = `${id}\u0000${size}\u0000${modifiedAt ?? ""}`;
    const cached = this.#parsed.get(key);
    if (cached) {
      try {
        return this.#plans.get(cached);
      } catch {
        this.#parsed.delete(key);
      }
    }
    let draft;
    try {
      draft = await importBlueprintBytes(displayName(relative), relative, await read());
    } catch (caught) {
      if (caught instanceof ControlError) throw caught;
      throw new ControlError({
        code: "BLUEPRINT_PARSE_FAILED",
        message: `蓝图 ${relative} 读取失败：${caught instanceof Error ? caught.message : String(caught)}`,
        statusCode: 422,
      });
    }
    const plan = this.#plans.preview(draft, { confirmed: true, origin: id });
    this.#parsed.set(key, plan.id);
    return plan;
  }

  async #scanLocal(directory: string): Promise<Array<{ path: string; size: number; modifiedAt: string }>> {
    const found: Array<{ path: string; size: number; modifiedAt: string }> = [];
    const walk = async (current: string, depth: number): Promise<void> => {
      if (depth > MAX_LOCAL_DEPTH || found.length >= MAX_LOCAL_FILES) return;
      const children = await readdir(current, { withFileTypes: true }).catch(() => []);
      for (const child of children) {
        if (found.length >= MAX_LOCAL_FILES) return;
        const absolute = path.join(current, child.name);
        if (child.isDirectory()) await walk(absolute, depth + 1);
        else if (child.isFile() && blueprintFormat(child.name)) {
          const details = await stat(absolute).catch(() => null);
          if (!details) continue;
          found.push({
            path: path.relative(directory, absolute).split(path.sep).join("/"),
            size: details.size,
            modifiedAt: details.mtime.toISOString(),
          });
        }
      }
    };
    await walk(directory, 0);
    return found;
  }

  #notFound(id: string): ControlError {
    return new ControlError({
      code: "BLUEPRINT_NOT_FOUND",
      message: `找不到蓝图 ${id}`,
      statusCode: 404,
      suggestedRecovery: "先用 mc_list_blueprints 查看可用蓝图。",
    });
  }
}
