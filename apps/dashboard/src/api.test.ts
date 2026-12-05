import { afterEach, describe, expect, it, vi } from "vitest";
import { fetchOverview, importSourceFor, mcpClientConfig, mcpStdioCommand, updateChatSettings, updateWake } from "./api.js";

afterEach(() => {
  vi.unstubAllGlobals();
});

function jsonResponse(body: unknown, status = 200) {
  return new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json" } });
}

describe("dashboard API", () => {
  it("reads the one-screen overview", async () => {
    const fetchMock = vi.fn().mockResolvedValue(jsonResponse({ companion: null, tasks: [] }));
    vi.stubGlobal("fetch", fetchMock);
    await expect(fetchOverview()).resolves.toMatchObject({ companion: null });
    expect(fetchMock).toHaveBeenCalledWith("/api/overview", expect.objectContaining({ headers: expect.any(Headers) }));
  });

  it("sends wake and chat settings as JSON and surfaces server errors", async () => {
    const fetchMock = vi.fn()
      .mockResolvedValueOnce(jsonResponse({ enabled: true }))
      .mockResolvedValueOnce(jsonResponse({ error: { message: "唤醒地址不是有效的 URL" } }, 400))
      .mockResolvedValueOnce(jsonResponse({ triggerMode: "mention", nearbyRadius: 16, localCommands: "always", updatedAt: null }));
    vi.stubGlobal("fetch", fetchMock);
    await updateWake({ enabled: true, url: "http://127.0.0.1:8642" });
    expect(fetchMock.mock.calls[0]![1]).toMatchObject({ method: "PUT", body: JSON.stringify({ enabled: true, url: "http://127.0.0.1:8642" }) });
    await expect(updateWake({ url: "nope" })).rejects.toThrow("唤醒地址不是有效的 URL");
    await updateChatSettings({ triggerMode: "mention", localCommands: "always" });
    expect(fetchMock.mock.calls[2]![0]).toBe("/api/chat-settings");
    expect(fetchMock.mock.calls[2]![1]).toMatchObject({ method: "PUT", body: JSON.stringify({ triggerMode: "mention", localCommands: "always" }) });
  });

  it("builds one generic MCP config for every agent", () => {
    expect(JSON.parse(mcpClientConfig("http://127.0.0.1:8765/mcp", null))).toEqual({
      mcpServers: { wayfellow: { type: "http", url: "http://127.0.0.1:8765/mcp" } },
    });
    expect(JSON.parse(mcpClientConfig("http://192.168.1.5:8766/mcp", "tok"))).toEqual({
      mcpServers: { wayfellow: { type: "http", url: "http://192.168.1.5:8766/mcp", headers: { Authorization: "Bearer tok" } } },
    });
    expect(mcpStdioCommand("http://h:1/mcp", "tok")).toBe('npx -y mcp-remote http://h:1/mcp --header "Authorization: Bearer tok"');
  });

  it("picks an importer by file extension", () => {
    expect(importSourceFor("windmill.NBT")).toBe("nbt");
    expect(importSourceFor("castle.schem")).toBe("schem");
    expect(importSourceFor("base.litematic")).toBe("litematic");
    expect(importSourceFor("logo.png")).toBe("pixel-art");
    expect(importSourceFor("notes.txt")).toBeNull();
  });
});
