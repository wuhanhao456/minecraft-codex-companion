import { mkdtemp, readFile } from "node:fs/promises";
import os from "node:os";
import path from "node:path";
import { describe, expect, it, vi } from "vitest";
import type { ChatMessage } from "@mc/protocol";
import type { RuntimeAiProvider } from "./ai-provider-store.js";
import {
  HERMES_OWNER,
  HermesAgentBridge,
  HermesAgentError,
  isHermesRecoveryMessage,
} from "./hermes-agent-bridge.js";
import { hermesMcpConfigYaml } from "./hermes-config.js";

interface RecordedRequest {
  url: string;
  method: string;
  headers: Record<string, string>;
  body: unknown;
}

function provider(overrides: Partial<RuntimeAiProvider> = {}): RuntimeAiProvider {
  return {
    id: "hermes-1",
    name: "Local Hermes",
    kind: "hermes-agent",
    baseUrl: "http://127.0.0.1:8642",
    model: "hermes-agent",
    mcpUrl: null,
    apiKey: "fixture-hermes-key",
    ...overrides,
  };
}

function message(sequence: number, text = "帮我砍 8 个原木"): ChatMessage {
  return {
    sequence,
    at: new Date("2026-11-30T12:00:00.000Z").toISOString(),
    companionId: "codex-neoforge",
    sender: "PlayerOne",
    message: text,
  };
}

function completion(content: string): Response {
  return new Response(JSON.stringify({
    id: "chatcmpl-test",
    object: "chat.completion",
    model: "hermes-agent",
    choices: [{ index: 0, message: { role: "assistant", content }, finish_reason: "stop" }],
  }), { status: 200, headers: { "content-type": "application/json" } });
}

function recordingFetch(responses: Array<() => Response>) {
  const requests: RecordedRequest[] = [];
  const fetchImpl = (async (input: string | URL | Request, init?: RequestInit) => {
    const headers = Object.fromEntries(Object.entries((init?.headers ?? {}) as Record<string, string>));
    requests.push({
      url: String(input),
      method: init?.method ?? "GET",
      headers,
      body: typeof init?.body === "string" ? JSON.parse(init.body) : undefined,
    });
    const next = responses.shift();
    if (!next) throw new Error("unexpected request");
    return next();
  }) as typeof fetch;
  return { requests, fetchImpl };
}

async function stateDirectory(): Promise<string> {
  return mkdtemp(path.join(os.tmpdir(), "mc-hermes-"));
}

describe("HermesAgentBridge", () => {
  it("forwards only the new player message into one pinned Hermes session", async () => {
    const directory = await stateDirectory();
    const { requests, fetchImpl } = recordingFetch([
      () => completion("ok"),
      () => completion("ok again"),
    ]);
    let counter = 0;
    const bridge = new HermesAgentBridge({
      stateDirectory: directory,
      resolveProvider: async () => provider(),
      environment: {},
      fetchImpl,
      createSessionId: () => `mc-companion-fixture-${++counter}`,
    });

    const first = await bridge.trigger(message(1), {
      mode: "inherit", displayName: "", personality: "", speakingStyle: "", memoryNotes: "",
    });
    await bridge.trigger(message(2, "跟着我"), {
      mode: "inherit", displayName: "", personality: "", speakingStyle: "", memoryNotes: "",
    });

    expect(first.sessionId).toBe("mc-companion-fixture-1");
    expect(requests).toHaveLength(2);
    for (const request of requests) {
      expect(request.url).toBe("http://127.0.0.1:8642/v1/chat/completions");
      expect(request.method).toBe("POST");
      expect(request.headers.Authorization).toBe("Bearer fixture-hermes-key");
      expect(request.headers["X-Hermes-Session-Id"]).toBe("mc-companion-fixture-1");
    }
    expect(requests[0]!.headers["Idempotency-Key"]).toBe("mc-chat-1");
    expect(requests[1]!.headers["Idempotency-Key"]).toBe("mc-chat-2");
    const body = requests[0]!.body as { model: string; stream: boolean; messages: Array<{ role: string; content: string }> };
    expect(body.model).toBe("hermes-agent");
    expect(body.stream).toBe(false);
    expect(body.messages).toHaveLength(1);
    expect(body.messages[0]!.role).toBe("user");
    expect(body.messages[0]!.content).toContain("帮我砍 8 个原木");
    expect(body.messages[0]!.content).toContain(`owner=${HERMES_OWNER}`);
    expect(body.messages[0]!.content).toContain("Hermes");
    expect(body.messages[0]!.content).not.toContain("反重力");

    const persisted = JSON.parse(await readFile(path.join(directory, "hermes-session.json"), "utf8")) as {
      sessionId: string;
      turnCount: number;
    };
    expect(persisted).toMatchObject({ sessionId: "mc-companion-fixture-1", turnCount: 2 });
    expect(JSON.stringify(persisted)).not.toContain("fixture-hermes-key");
  });

  it("uses the one-use smart-mode interaction id and Hermes owner", async () => {
    const { requests, fetchImpl } = recordingFetch([() => completion("done")]);
    const bridge = new HermesAgentBridge({
      stateDirectory: await stateDirectory(),
      resolveProvider: async () => provider(),
      environment: {},
      fetchImpl,
    });
    await bridge.trigger(message(7), {
      persona: { mode: "inherit", displayName: "", personality: "", speakingStyle: "", memoryNotes: "" },
      actionMode: "smart",
      tokenBudget: 512,
    }, { interactionId: "mc-ai-7-fixture" });
    const prompt = (requests[0]!.body as { messages: Array<{ content: string }> }).messages[0]!.content;
    expect(prompt).toContain("mc_submit_ai_decision");
    expect(prompt).toContain("\"mc-ai-7-fixture\"");
    expect(requests[0]!.headers["Idempotency-Key"]).toBe("mc-mc-ai-7-fixture");
  });

  it("does not let an in-flight turn restore a session the player reset", async () => {
    const directory = await stateDirectory();
    let releaseTurn!: () => void;
    const turnGate = new Promise<void>((resolve) => { releaseTurn = resolve; });
    let markTurnStarted!: () => void;
    const turnStarted = new Promise<void>((resolve) => { markTurnStarted = resolve; });
    const fetchImpl = (async (input: string | URL | Request) => {
      if (String(input).endsWith("/health")) return new Response("{\"status\":\"ok\"}", { status: 200 });
      markTurnStarted();
      await turnGate;
      return completion("late");
    }) as typeof fetch;
    let counter = 0;
    const bridge = new HermesAgentBridge({
      stateDirectory: directory,
      resolveProvider: async () => provider(),
      environment: {},
      fetchImpl,
      createSessionId: () => `mc-companion-fixture-${++counter}`,
    });
    const inFlight = bridge.trigger(message(1), {
      mode: "inherit", displayName: "", personality: "", speakingStyle: "", memoryNotes: "",
    });
    await turnStarted;
    const reset = await bridge.resetSession();
    expect(reset.sessionId).toBe("mc-companion-fixture-2");
    releaseTurn();
    await inFlight;
    const persisted = JSON.parse(await readFile(path.join(directory, "hermes-session.json"), "utf8")) as {
      sessionId: string;
    };
    expect(persisted.sessionId).toBe("mc-companion-fixture-2");
  });

  it("builds a lazy turn context only when the queued turn starts", async () => {
    let releaseFirst!: () => void;
    const firstGate = new Promise<void>((resolve) => { releaseFirst = resolve; });
    let calls = 0;
    const fetchImpl = (async () => {
      calls += 1;
      if (calls === 1) await firstGate;
      return completion("ok");
    }) as typeof fetch;
    const bridge = new HermesAgentBridge({
      stateDirectory: await stateDirectory(),
      resolveProvider: async () => provider(),
      environment: {},
      fetchImpl,
    });
    const smart = {
      persona: { mode: "inherit" as const, displayName: "", personality: "", speakingStyle: "", memoryNotes: "" },
      actionMode: "smart" as const,
      tokenBudget: 512,
    };
    const first = bridge.trigger(message(1), smart, () => ({ interactionId: "mc-ai-first" }));
    const factory = vi.fn(() => ({ interactionId: "mc-ai-second" }));
    const second = bridge.trigger(message(2), smart, factory);
    await new Promise((resolve) => setTimeout(resolve, 20));
    expect(factory).not.toHaveBeenCalled();
    releaseFirst();
    await Promise.all([first, second]);
    expect(factory).toHaveBeenCalledTimes(1);
  });

  it("refuses to run a turn without the Hermes API_SERVER_KEY", async () => {
    const { requests, fetchImpl } = recordingFetch([]);
    const bridge = new HermesAgentBridge({
      stateDirectory: await stateDirectory(),
      resolveProvider: async () => provider({ apiKey: null }),
      environment: {},
      fetchImpl,
    });
    await expect(bridge.trigger(message(1), {
      mode: "inherit", displayName: "", personality: "", speakingStyle: "", memoryNotes: "",
    })).rejects.toMatchObject({ code: "HERMES_API_KEY_MISSING" });
    expect(requests).toHaveLength(0);
  });

  it("reports an unconfigured Hermes instead of guessing an endpoint", async () => {
    const bridge = new HermesAgentBridge({
      stateDirectory: await stateDirectory(),
      resolveProvider: async () => null,
      environment: {},
      fetchImpl: recordingFetch([]).fetchImpl,
    });
    await expect(bridge.trigger(message(1), {
      mode: "inherit", displayName: "", personality: "", speakingStyle: "", memoryNotes: "",
    })).rejects.toMatchObject({ code: "HERMES_NOT_CONFIGURED" });
    const status = await bridge.status();
    expect(status).toMatchObject({ configured: false, available: false });
  });

  it("starts its own session once when another Hermes surface owns the pinned id", async () => {
    const { requests, fetchImpl } = recordingFetch([
      () => new Response(JSON.stringify({ error: { code: "permission_denied", message: "session owned by cli" } }), { status: 409 }),
      () => completion("ok"),
    ]);
    let counter = 0;
    const bridge = new HermesAgentBridge({
      stateDirectory: await stateDirectory(),
      resolveProvider: async () => provider(),
      environment: {},
      fetchImpl,
      createSessionId: () => `mc-companion-fixture-${++counter}`,
    });
    const result = await bridge.trigger(message(1), {
      mode: "inherit", displayName: "", personality: "", speakingStyle: "", memoryNotes: "",
    });
    expect(requests.map((request) => request.headers["X-Hermes-Session-Id"])).toEqual([
      "mc-companion-fixture-1",
      "mc-companion-fixture-2",
    ]);
    expect(result.sessionId).toBe("mc-companion-fixture-2");
  });

  it("maps a rejected key to an actionable, secret-free error", async () => {
    const { fetchImpl } = recordingFetch([
      () => new Response(JSON.stringify({ error: { message: "Invalid gateway API key (API_SERVER_KEY)" } }), { status: 401 }),
    ]);
    const bridge = new HermesAgentBridge({
      stateDirectory: await stateDirectory(),
      resolveProvider: async () => provider(),
      environment: {},
      fetchImpl,
    });
    const failure = await bridge.trigger(message(1), {
      mode: "inherit", displayName: "", personality: "", speakingStyle: "", memoryNotes: "",
    }).catch((caught: unknown) => caught);
    expect(failure).toBeInstanceOf(HermesAgentError);
    expect((failure as HermesAgentError).code).toBe("HERMES_AUTH_FAILED");
    expect((failure as Error).message).not.toContain("fixture-hermes-key");
  });

  it("keeps Hermes on loopback unless the host is explicitly allowlisted", async () => {
    const remote = provider({ baseUrl: "https://hermes.example.test" });
    const blocked = new HermesAgentBridge({
      stateDirectory: await stateDirectory(),
      resolveProvider: async () => remote,
      environment: {},
      fetchImpl: recordingFetch([]).fetchImpl,
    });
    await expect(blocked.trigger(message(1), {
      mode: "inherit", displayName: "", personality: "", speakingStyle: "", memoryNotes: "",
    })).rejects.toMatchObject({ code: "HERMES_NOT_CONFIGURED" });

    const { requests, fetchImpl } = recordingFetch([() => completion("ok")]);
    const allowed = new HermesAgentBridge({
      stateDirectory: await stateDirectory(),
      resolveProvider: async () => remote,
      environment: { MC_HERMES_ALLOW_HOSTS: "hermes.example.test" },
      fetchImpl,
    });
    await allowed.trigger(message(1), {
      mode: "inherit", displayName: "", personality: "", speakingStyle: "", memoryNotes: "",
    });
    expect(requests[0]!.url).toBe("https://hermes.example.test/v1/chat/completions");
  });

  it("accepts an OpenAI-style /v1 base URL without doubling the path", async () => {
    const { requests, fetchImpl } = recordingFetch([() => completion("ok")]);
    const bridge = new HermesAgentBridge({
      stateDirectory: await stateDirectory(),
      resolveProvider: async () => provider({ baseUrl: "http://localhost:8642/v1" }),
      environment: {},
      fetchImpl,
    });
    await bridge.trigger(message(1), {
      mode: "inherit", displayName: "", personality: "", speakingStyle: "", memoryNotes: "",
    });
    expect(requests[0]!.url).toBe("http://localhost:8642/v1/chat/completions");
  });

  it("tests liveness and the API key, and resets to a fresh session on request", async () => {
    const { requests, fetchImpl } = recordingFetch([
      () => new Response(JSON.stringify({ status: "ok" }), { status: 200 }),
      () => new Response(JSON.stringify({ object: "list", data: [{ id: "hermes-agent" }] }), { status: 200 }),
      () => new Response(JSON.stringify({ status: "ok" }), { status: 200 }),
    ]);
    let counter = 0;
    const bridge = new HermesAgentBridge({
      stateDirectory: await stateDirectory(),
      resolveProvider: async () => provider(),
      environment: {},
      fetchImpl,
      createSessionId: () => `mc-companion-fixture-${++counter}`,
    });
    await expect(bridge.test(provider())).resolves.toContain("Hermes API Server 可用");
    expect(requests[0]!.url).toBe("http://127.0.0.1:8642/health");
    expect(requests[0]!.headers.Authorization).toBeUndefined();
    expect(requests[1]!.url).toBe("http://127.0.0.1:8642/v1/models");
    expect(requests[1]!.headers.Authorization).toBe("Bearer fixture-hermes-key");

    const reset = await bridge.resetSession();
    expect(reset).toMatchObject({ available: true, sessionId: "mc-companion-fixture-1", turnCount: 0 });
  });
});

describe("Hermes chat commands and config", () => {
  it("recognizes only complete Hermes recovery commands", () => {
    expect(isHermesRecoveryMessage("恢复 Hermes")).toBe(true);
    expect(isHermesRecoveryMessage("重置hermes会话")).toBe(true);
    expect(isHermesRecoveryMessage("reset hermes!")).toBe(true);
    expect(isHermesRecoveryMessage("hermes 帮我恢复生命")).toBe(false);
  });

  it("renders a loopback-only Hermes MCP snippet without secrets", () => {
    const yaml = hermesMcpConfigYaml({
      mcpUrl: "http://127.0.0.1:8765/mcp",
      nodePath: "C:\\Program Files\\nodejs\\node.exe",
      stdioScript: "C:\\Companion\\dist\\mcp-stdio.js",
    });
    expect(yaml).toContain("mcp_servers:");
    expect(yaml).toContain("  minecraft_codex_companion:");
    expect(yaml).toContain("url: \"http://127.0.0.1:8765/mcp\"");
    expect(yaml).toContain("include: [\"mc_*\"]");
    expect(yaml).toContain("\"C:\\\\Program Files\\\\nodejs\\\\node.exe\"");
    expect(yaml).toContain("API_SERVER_ENABLED=true");
    expect(yaml).not.toMatch(/Bearer|sk-|API_SERVER_KEY=[A-Za-z0-9]/u);
  });
});
