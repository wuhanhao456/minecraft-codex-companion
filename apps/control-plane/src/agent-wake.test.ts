import { mkdtemp, rm, writeFile } from "node:fs/promises";
import os from "node:os";
import path from "node:path";
import { afterEach, describe, expect, it } from "vitest";
import { AgentWake, chatCompletionsUrl } from "./agent-wake.js";
import { LocalFileSecretProtector } from "./secret-protector.js";

const directories: string[] = [];

async function stateDirectory(): Promise<string> {
  const directory = await mkdtemp(path.join(os.tmpdir(), "mc-wake-"));
  directories.push(directory);
  return directory;
}

afterEach(async () => {
  await Promise.all(directories.splice(0).map((directory) => rm(directory, { recursive: true, force: true })));
});

async function until(check: () => boolean, timeoutMs = 2_000): Promise<void> {
  const deadline = Date.now() + timeoutMs;
  while (!check()) {
    if (Date.now() > deadline) throw new Error("timed out");
    await new Promise((resolve) => setTimeout(resolve, 5));
  }
}

function fakeAgent(answer = "好的", status = 200) {
  const calls: Array<{ url: string; headers: Record<string, string>; body: any }> = [];
  let release: (() => void) | null = null;
  let hold = false;
  const fetchImpl = (async (url: string, init: RequestInit) => {
    calls.push({ url, headers: init.headers as Record<string, string>, body: JSON.parse(String(init.body)) });
    if (hold) await new Promise<void>((resolve) => { release = resolve; });
    return new Response(JSON.stringify({ choices: [{ message: { content: answer } }] }), { status });
  }) as unknown as typeof fetch;
  return {
    calls,
    fetchImpl,
    holdNext() { hold = true; },
    release() { hold = false; release?.(); },
  };
}

describe("chatCompletionsUrl", () => {
  it("accepts a base URL, a /v1 URL or the full endpoint", () => {
    expect(chatCompletionsUrl("http://127.0.0.1:8642")).toBe("http://127.0.0.1:8642/v1/chat/completions");
    expect(chatCompletionsUrl("http://127.0.0.1:8642/v1/")).toBe("http://127.0.0.1:8642/v1/chat/completions");
    expect(chatCompletionsUrl("https://x.example/api/v1/chat/completions")).toBe("https://x.example/api/v1/chat/completions");
  });
});

describe("AgentWake", () => {
  it("does nothing until it is switched on with an address", async () => {
    const agent = fakeAgent();
    const wake = new AgentWake({ fetchImpl: agent.fetchImpl, speak: async () => undefined, agentSpeechCount: () => 0 });
    expect(wake.trigger({ summary: "wu: 你好", context: [] })).toBe(false);
    await expect(wake.update({ enabled: true })).rejects.toThrow(/地址/u);
    await expect(wake.update({ url: "ftp://x" })).rejects.toThrow();
    await expect(wake.update({ url: "http://user:pw@x" })).rejects.toThrow();
    expect(agent.calls).toHaveLength(0);
  });

  it("posts one OpenAI-compatible turn with the key and a stable session", async () => {
    const directory = await stateDirectory();
    const agent = fakeAgent("");
    const wake = new AgentWake({
      stateDirectory: directory,
      protector: new LocalFileSecretProtector({ stateDirectory: directory }),
      fetchImpl: agent.fetchImpl,
      speak: async () => undefined,
      agentSpeechCount: () => 0,
    });
    const settings = await wake.update({ url: "http://127.0.0.1:8642", apiKey: "sk-test-key-123456", enabled: true, model: "my-agent" });
    expect(settings).toMatchObject({ enabled: true, hasApiKey: true, model: "my-agent" });
    expect(JSON.stringify(settings)).not.toContain("sk-test");

    expect(wake.trigger({ summary: "wu: 帮我砍树", context: ["当前任务：无"] })).toBe(true);
    await until(() => wake.lastResult !== null);
    const [first] = agent.calls;
    expect(first!.url).toBe("http://127.0.0.1:8642/v1/chat/completions");
    expect(first!.headers.Authorization).toBe("Bearer sk-test-key-123456");
    expect(first!.body).toMatchObject({ model: "my-agent", stream: false });
    expect(first!.body.messages[0].content).toContain("帮我砍树");
    expect(first!.body.messages[0].content).toContain("mc_say");

    const reloaded = new AgentWake({
      stateDirectory: directory,
      protector: new LocalFileSecretProtector({ stateDirectory: directory }),
      fetchImpl: agent.fetchImpl,
      speak: async () => undefined,
      agentSpeechCount: () => 0,
    });
    expect(reloaded.settings()).toMatchObject({ enabled: true, hasApiKey: true });
    reloaded.trigger({ summary: "wu: 再来", context: [] });
    await until(() => agent.calls.length === 2);
    expect(agent.calls[1]!.headers["X-Session-Id"]).toBe(first!.headers["X-Session-Id"]);
  });

  it("speaks a text answer only when the agent did not use mc_say", async () => {
    const agent = fakeAgent("马上来");
    const spoken: string[] = [];
    let speech = 0;
    const wake = new AgentWake({
      fetchImpl: agent.fetchImpl,
      speak: async (message) => { spoken.push(message); },
      agentSpeechCount: () => speech,
    });
    await wake.update({ url: "http://127.0.0.1:1", enabled: true });
    wake.trigger({ summary: "wu: 过来", context: [] });
    await until(() => spoken.length === 1);
    expect(spoken).toEqual(["马上来"]);

    agent.holdNext();
    wake.trigger({ summary: "wu: 再过来", context: [] });
    await until(() => agent.calls.length === 2);
    speech += 1; // the agent called mc_say during its turn
    agent.release();
    await until(() => !wake.status().busy);
    expect(spoken).toHaveLength(1);
  });

  it("merges messages that arrive while the agent is busy", async () => {
    const agent = fakeAgent("");
    const wake = new AgentWake({ fetchImpl: agent.fetchImpl, speak: async () => undefined, agentSpeechCount: () => 0 });
    await wake.update({ url: "http://127.0.0.1:1", enabled: true });
    agent.holdNext();
    wake.trigger({ summary: "wu: 一", context: [] });
    await until(() => agent.calls.length === 1);
    wake.trigger({ summary: "wu: 二", context: [] });
    wake.trigger({ summary: "wu: 三", context: [] });
    agent.release();
    await until(() => agent.calls.length === 2 && !wake.status().busy);
    const merged = agent.calls[1]!.body.messages[0].content as string;
    expect(merged).toContain("wu: 二");
    expect(merged).toContain("wu: 三");
  });

  it("reports a rejected key without throwing into the game", async () => {
    const agent = fakeAgent("", 401);
    const warnings: string[] = [];
    const wake = new AgentWake({ fetchImpl: agent.fetchImpl, speak: async () => undefined, agentSpeechCount: () => 0, onWarning: (message) => warnings.push(message) });
    await wake.update({ url: "http://127.0.0.1:1", enabled: true });
    wake.trigger({ summary: "wu: hi", context: [] });
    await until(() => wake.lastResult !== null);
    expect(wake.lastResult).toMatchObject({ ok: false });
    expect(warnings[0]).toMatch(/密钥/u);
    await expect(wake.test()).rejects.toThrow(/密钥/u);
  });

  it("imports an older Hermes connection once", async () => {
    const directory = await stateDirectory();
    await writeFile(path.join(directory, "ai-providers.json"), JSON.stringify({
      providers: [{ kind: "hermes-agent", baseUrl: "http://127.0.0.1:8642", model: "hermes-agent", encryptedApiKey: null }],
    }));
    await writeFile(path.join(directory, "chat-settings.json"), JSON.stringify({
      profiles: [{ target: "hermes-agent", freeChatEnabled: true }],
    }));
    const wake = new AgentWake({ stateDirectory: directory, speak: async () => undefined, agentSpeechCount: () => 0 });
    expect(await wake.migrateLegacyHermes(directory)).toBe(true);
    expect(wake.settings()).toMatchObject({ enabled: true, url: "http://127.0.0.1:8642", model: "hermes-agent" });
    const again = new AgentWake({ stateDirectory: directory, speak: async () => undefined, agentSpeechCount: () => 0 });
    expect(await again.migrateLegacyHermes(directory)).toBe(false);
  });

  it("keeps a readable legacy key and drops one it cannot decrypt", async () => {
    const protector = new LocalFileSecretProtector({ stateDirectory: await stateDirectory() });
    const readable = await protector.protect("secret-key");
    for (const [stored, kept] of [[readable, true], ["dpapi:v1:AAAA", false]] as const) {
      const directory = await stateDirectory();
      await writeFile(path.join(directory, "ai-providers.json"), JSON.stringify({
        providers: [{ kind: "hermes-agent", baseUrl: "http://127.0.0.1:8642", model: "hermes-agent", encryptedApiKey: stored }],
      }));
      const warnings: string[] = [];
      const wake = new AgentWake({ stateDirectory: directory, protector, speak: async () => undefined, agentSpeechCount: () => 0, onWarning: (message) => warnings.push(message) });
      expect(await wake.migrateLegacyHermes(directory)).toBe(true);
      expect(wake.settings().hasApiKey).toBe(kept);
      expect(warnings.length).toBe(kept ? 0 : 1);
    }
  });
});
