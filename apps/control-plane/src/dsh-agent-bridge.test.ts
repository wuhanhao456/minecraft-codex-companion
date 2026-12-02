import { EventEmitter } from "node:events";
import { mkdtemp, mkdir, readFile, rm, writeFile } from "node:fs/promises";
import os from "node:os";
import path from "node:path";
import { PassThrough } from "node:stream";
import { afterEach, describe, expect, it } from "vitest";
import type { ChatMessage } from "@mc/protocol";
import {
  DshAgentBridge,
  DshAgentError,
  dshMcpPatchYaml,
  isDshRecoveryMessage,
  parseDshJsonStream,
} from "./dsh-agent-bridge.js";

const directories: string[] = [];
afterEach(async () => {
  await Promise.all(directories.splice(0).map((directory) => rm(directory, { recursive: true, force: true })));
});

async function tempDirectory(): Promise<string> {
  const directory = await mkdtemp(path.join(os.tmpdir(), "mc-dsh-"));
  directories.push(directory);
  return directory;
}

interface SpawnCall {
  command: string;
  args: readonly string[];
  cwd: string | undefined;
  stdin: string;
}

type Script = (call: SpawnCall) => { stdout: string; stderr?: string; exitCode: number } | "enoent";

function fakeSpawn(script: Script) {
  const calls: SpawnCall[] = [];
  const spawn = (command: string, args: readonly string[], options: { cwd?: string | URL | undefined }) => {
    const child = new EventEmitter() as EventEmitter & {
      stdin: PassThrough; stdout: PassThrough; stderr: PassThrough; kill: () => boolean;
    };
    child.stdin = new PassThrough();
    child.stdout = new PassThrough();
    child.stderr = new PassThrough();
    child.kill = () => true;
    const call: SpawnCall = { command, args, cwd: options.cwd?.toString(), stdin: "" };
    calls.push(call);
    let input = "";
    child.stdin.on("data", (chunk: Buffer) => { input += chunk.toString("utf8"); });
    child.stdin.on("end", () => {
      call.stdin = input;
      const result = script(call);
      setImmediate(() => {
        if (result === "enoent") {
          child.emit("error", Object.assign(new Error("spawn dsh ENOENT"), { code: "ENOENT" }));
          return;
        }
        child.stdout.end(result.stdout);
        child.stderr.end(result.stderr ?? "");
        setImmediate(() => child.emit("close", result.exitCode));
      });
    });
    return child as never;
  };
  return { spawn, calls };
}

function message(text: string, sequence = 1): ChatMessage {
  return {
    sequence,
    at: new Date(0).toISOString(),
    companionId: "npc-1",
    sender: "Steve",
    message: text,
  } as ChatMessage;
}

const persona = { mode: "inherit", displayName: "", personality: "", speakingStyle: "", memoryNotes: "" } as never;

function events(sessionId: string, text = "ok"): string {
  return [
    JSON.stringify({ type: "session", sessionId, cwd: "/x" }),
    JSON.stringify({ type: "tool_call", name: "mcp__minecraft_codex_companion__mc_chat" }),
    JSON.stringify({ type: "final", sessionId, reason: "completed", text }),
    "",
  ].join("\n");
}

describe("dsh helpers", () => {
  it("builds a patch that mounts the Minecraft MCP server", () => {
    const yaml = dshMcpPatchYaml("http://127.0.0.1:8765/mcp");
    expect(yaml).toContain("'@deepseek-ai/dsh-mcp-client'");
    expect(yaml).toContain("serverName: minecraft_codex_companion");
    expect(yaml).toContain("transport: streamable-http");
    expect(yaml).toContain('url: "http://127.0.0.1:8765/mcp"');
  });

  it("parses the headless JSON stream", () => {
    expect(parseDshJsonStream(events("session-abc", "done"))).toEqual({
      sessionId: "session-abc", finalText: "done", reason: "completed", error: null,
    });
    expect(parseDshJsonStream('noise\n{"type":"error","message":"boom"}\n')).toMatchObject({ finalText: null, error: "boom" });
  });

  it("recognizes the reset command", () => {
    expect(isDshRecoveryMessage("重置 DSH 会话")).toBe(true);
    expect(isDshRecoveryMessage("reset dsh")).toBe(true);
    expect(isDshRecoveryMessage("给我做一把剑")).toBe(false);
  });
});

describe("DshAgentBridge", () => {
  it("starts a session, then continues it with --session-id", async () => {
    const state = await tempDirectory();
    const fake = fakeSpawn((call) => ({
      stdout: events(call.args.includes("--session-id") ? call.args[call.args.indexOf("--session-id") + 1]! : "session-1"),
      exitCode: 0,
    }));
    const bridge = new DshAgentBridge({
      stateDirectory: state,
      mcpUrl: "http://127.0.0.1:8765/mcp",
      spawn: fake.spawn,
      platform: "linux",
      environment: {},
    });
    await expect(bridge.trigger(message("你好"), persona)).resolves.toMatchObject({ sessionId: "session-1" });
    await bridge.trigger(message("跟我来", 2), persona);

    expect(fake.calls).toHaveLength(2);
    const [first, second] = fake.calls;
    expect(first!.command).toBe("dsh");
    expect(first!.args).toEqual(expect.arrayContaining(["--profile", "headless", "--json", "--approval-policy", "never", "-"]));
    expect(first!.args).not.toContain("--session-id");
    expect(second!.args).toEqual(expect.arrayContaining(["--session-id", "session-1"]));
    expect(first!.cwd).toBe(path.join(state, "dsh", "workspace"));
    expect(first!.stdin).toContain("mcp__minecraft_codex_companion__");
    expect(first!.stdin).toContain("owner=dsh-autoplay");

    const patch = first!.args[first!.args.indexOf("--patch") + 1]!;
    expect(await readFile(patch, "utf8")).toContain("minecraft_codex_companion");
    expect(await bridge.status()).toMatchObject({ sessionId: "session-1", turnCount: 2 });
  });

  it("copies the play-minecraft Skill into the DSH workspace", async () => {
    const state = await tempDirectory();
    const skill = path.join(await tempDirectory(), "play-minecraft");
    await mkdir(skill, { recursive: true });
    await writeFile(path.join(skill, "SKILL.md"), "---\nname: play-minecraft\n---\n");
    const fake = fakeSpawn(() => ({ stdout: events("session-1"), exitCode: 0 }));
    const bridge = new DshAgentBridge({
      stateDirectory: state, mcpUrl: "http://x/mcp", skillDirectory: skill, spawn: fake.spawn, platform: "linux", environment: {},
    });
    await bridge.trigger(message("hi"), persona);
    const copied = await readFile(path.join(state, "dsh", "workspace", ".agents", "skills", "play-minecraft", "SKILL.md"), "utf8");
    expect(copied).toContain("play-minecraft");
  });

  it("starts a fresh session once when the stored one cannot be adopted", async () => {
    const state = await tempDirectory();
    await mkdir(path.join(state, "dsh"), { recursive: true });
    await writeFile(path.join(state, "dsh", "dsh-session.json"), JSON.stringify({ version: 1, sessionId: "session-old", turnCount: 4 }));
    const fake = fakeSpawn((call) => call.args.includes("--session-id")
      ? { stdout: '{"type":"error","message":"session \\"session-old\\" does not exist"}\n', exitCode: 1 }
      : { stdout: events("session-new"), exitCode: 0 });
    const bridge = new DshAgentBridge({ stateDirectory: state, mcpUrl: "http://x/mcp", spawn: fake.spawn, platform: "linux", environment: {} });
    await expect(bridge.trigger(message("hi"), persona)).resolves.toMatchObject({ sessionId: "session-new" });
    expect(fake.calls).toHaveLength(2);
    expect(await bridge.status()).toMatchObject({ sessionId: "session-new", turnCount: 1 });
  });

  it("reports a missing dsh command clearly", async () => {
    const state = await tempDirectory();
    const fake = fakeSpawn(() => "enoent");
    const bridge = new DshAgentBridge({
      stateDirectory: state, mcpUrl: "http://x/mcp", spawn: fake.spawn, platform: "linux", environment: { MC_DSH_COMMAND: "/opt/dsh" },
    });
    const failure = await bridge.trigger(message("hi"), persona).catch((caught: unknown) => caught);
    expect(failure).toBeInstanceOf(DshAgentError);
    expect((failure as DshAgentError).code).toBe("DSH_NOT_INSTALLED");
    expect((failure as DshAgentError).message).toContain("/opt/dsh");
  });

  it("fails a turn that ends without a final answer and forgets the session on reset", async () => {
    const state = await tempDirectory();
    let fail = false;
    const fake = fakeSpawn(() => fail
      ? { stdout: "", stderr: "dsh: provider: DEEPSEEK_API_KEY missing", exitCode: 1 }
      : { stdout: events("session-1"), exitCode: 0 });
    const bridge = new DshAgentBridge({ stateDirectory: state, mcpUrl: "http://x/mcp", spawn: fake.spawn, platform: "linux", environment: {} });
    await bridge.trigger(message("hi"), persona);
    fail = true;
    await expect(bridge.trigger(message("again", 2), persona)).rejects.toThrow(/DSH 本轮没有完成/);
    const reset = await bridge.resetSession();
    expect(reset.sessionId).toBeNull();
  });

  it("quotes arguments through a shell on Windows", async () => {
    const state = await tempDirectory();
    const fake = fakeSpawn(() => ({ stdout: events("session-1"), exitCode: 0 }));
    const bridge = new DshAgentBridge({
      stateDirectory: state, mcpUrl: "http://x/mcp", spawn: fake.spawn, platform: "win32",
      environment: { MC_DSH_COMMAND: "C:\\Program Files\\dsh\\dsh.cmd" },
    });
    await bridge.trigger(message("hi"), persona);
    expect(fake.calls[0]!.args).toEqual([]);
    expect(fake.calls[0]!.command.startsWith('"C:\\Program Files\\dsh\\dsh.cmd" --profile headless')).toBe(true);
  });
});
