import { mkdtemp, readFile, rm, stat } from "node:fs/promises";
import type { AddressInfo } from "node:net";
import os from "node:os";
import path from "node:path";
import Fastify, { type FastifyInstance } from "fastify";
import websocket from "@fastify/websocket";
import WebSocket from "ws";
import { afterEach, describe, expect, it } from "vitest";
import {
  closeRemoteListener,
  isRemoteRequest,
  lanAddresses,
  loadOrCreateRemoteToken,
  parseRemoteListen,
  presentedToken,
  reachableHosts,
  redactAccessTokenInUrl,
  remoteConnectionGuide,
  registerRemoteAuth,
  resolveRemoteAccessConfig,
  startRemoteListener,
} from "./remote-access.js";

const TOKEN = "remote-test-token-0123456789abcdef";
const cleanups: Array<() => Promise<void>> = [];

afterEach(async () => {
  for (const cleanup of cleanups.splice(0).reverse()) await cleanup();
});

async function startApp(): Promise<{ app: FastifyInstance; local: string; remote: string; remoteWs: string }> {
  const app = Fastify();
  registerRemoteAuth(app, { token: TOKEN, tlsEnabled: false });
  await app.register(websocket);
  app.get("/api/ping", async (request) => ({ ok: true, remote: isRemoteRequest(request.raw) }));
  app.get("/", async (_request, reply) => reply.type("text/html").send("<div id=\"root\"></div>"));
  app.get("/bridge", { websocket: true }, (socket, request) => {
    socket.send(JSON.stringify({ remote: isRemoteRequest(request.raw) }));
  });
  app.get("/api/events", { websocket: true }, (socket) => socket.send("event"));
  await app.listen({ host: "127.0.0.1", port: 0 });
  const server = await startRemoteListener(app, { listen: { host: "127.0.0.1", port: 0 }, tls: null });
  // Runs in reverse: app.close() first terminates WebSockets from both listeners.
  cleanups.push(() => closeRemoteListener(server));
  cleanups.push(() => app.close());
  const localPort = (app.server.address() as AddressInfo).port;
  const remotePort = (server.address() as AddressInfo).port;
  return {
    app,
    local: `http://127.0.0.1:${localPort}`,
    remote: `http://127.0.0.1:${remotePort}`,
    remoteWs: `ws://127.0.0.1:${remotePort}`,
  };
}

function firstMessage(url: string, headers: Record<string, string> = {}): Promise<string> {
  return new Promise((resolve, reject) => {
    const socket = new WebSocket(url, { headers });
    socket.once("message", (data) => {
      resolve(String(data));
      socket.close();
    });
    socket.once("unexpected-response", (_request, response) => reject(new Error(`HTTP ${response.statusCode}`)));
    socket.once("error", reject);
  });
}

describe("parseRemoteListen", () => {
  it("accepts a port, host:port and bracketed IPv6", () => {
    expect(parseRemoteListen(undefined)).toBeNull();
    expect(parseRemoteListen(" ")).toBeNull();
    expect(parseRemoteListen("8766")).toEqual({ host: "0.0.0.0", port: 8766 });
    expect(parseRemoteListen("192.168.1.5:9000")).toEqual({ host: "192.168.1.5", port: 9000 });
    expect(parseRemoteListen("[::]:8766")).toEqual({ host: "::", port: 8766 });
    expect(parseRemoteListen("on")).toEqual({ host: "0.0.0.0", port: 8766 });
    expect(parseRemoteListen("off")).toBeNull();
  });

  it("rejects malformed values", () => {
    expect(() => parseRemoteListen("0.0.0.0:0")).toThrow();
    expect(() => parseRemoteListen("70000")).toThrow();
    expect(() => parseRemoteListen("::8766")).toThrow();
    expect(() => parseRemoteListen("host:abc")).toThrow();
  });

  it("requires the TLS certificate and key together", () => {
    expect(() => resolveRemoteAccessConfig({ MC_REMOTE_LISTEN: "8766", MC_REMOTE_TLS_CERT: "/x.pem" })).toThrow();
    expect(resolveRemoteAccessConfig({})).toBeNull();
    expect(resolveRemoteAccessConfig({ MC_REMOTE_LISTEN: "8766" })?.tls).toBeNull();
  });
});

describe("LAN connection guide", () => {
  it("lists external IPv4 addresses only", () => {
    expect(lanAddresses({
      lo: [{ address: "127.0.0.1", family: "IPv4", internal: true, netmask: "", mac: "", cidr: null }],
      eth0: [
        { address: "192.168.1.20", family: "IPv4", internal: false, netmask: "", mac: "", cidr: null },
        { address: "fe80::1", family: "IPv6", internal: false, netmask: "", mac: "", cidr: null, scopeid: 1 },
      ],
      wlan0: [{ address: "169.254.3.4", family: "IPv4", internal: false, netmask: "", mac: "", cidr: null }],
    })).toEqual(["192.168.1.20"]);
    expect(reachableHosts("0.0.0.0", ["192.168.1.20"])).toEqual(["192.168.1.20"]);
    expect(reachableHosts("10.0.0.5", ["192.168.1.20"])).toEqual(["10.0.0.5"]);
  });

  it("prints the client config lines, dashboard link and MCP header", () => {
    const guide = remoteConnectionGuide({
      hosts: ["192.168.1.20"], port: 8766, tls: false, bridgeToken: "bridge-token-123456", remoteToken: TOKEN,
    });
    expect(guide).toContain('"serverUrl": "ws://192.168.1.20:8766/bridge"');
    expect(guide).toContain('"token": "bridge-token-123456"');
    expect(guide).toContain(`http://192.168.1.20:8766/?access_token=${TOKEN}`);
    expect(guide).toContain(`Authorization: Bearer ${TOKEN}`);
  });

  it("URL-encodes a custom token in the login link", async () => {
    const custom = "abc+def/ghi&jkl#mno=pqrstuvwxyz";
    const guide = remoteConnectionGuide({
      hosts: ["192.168.1.20"], port: 8766, tls: false, bridgeToken: "bridge-token-123456", remoteToken: custom,
    });
    const link = /http:\/\/\S+access_token=\S+/u.exec(guide)![0];
    expect(new URL(link).searchParams.get("access_token")).toBe(custom);
  });

  it("brackets IPv6 hosts in the printed URLs", () => {
    const guide = remoteConnectionGuide({
      hosts: ["fd00::1234"], port: 8766, tls: false, bridgeToken: "bridge-token-123456", remoteToken: TOKEN,
    });
    expect(guide).toContain('"serverUrl": "ws://[fd00::1234]:8766/bridge"');
    expect(guide).toContain("http://[fd00::1234]:8766/mcp");
  });

  it("masks the login token in logged URLs", () => {
    expect(redactAccessTokenInUrl(`/?access_token=${TOKEN}`)).toBe("/?access_token=[REDACTED]");
    expect(redactAccessTokenInUrl(`/x?a=1&access_token=${TOKEN}&b=2`)).toBe("/x?a=1&access_token=[REDACTED]&b=2");
    expect(redactAccessTokenInUrl("/api/health")).toBe("/api/health");
  });
});

describe("loadOrCreateRemoteToken", () => {
  it("creates a private token file once and reuses it", async () => {
    const directory = await mkdtemp(path.join(os.tmpdir(), "mc-remote-token-"));
    cleanups.push(() => rm(directory, { recursive: true, force: true }));
    const first = await loadOrCreateRemoteToken(directory, {});
    expect(first).toMatch(/^[0-9a-f]{64}$/u);
    expect(await loadOrCreateRemoteToken(directory, {})).toBe(first);
    expect((await readFile(path.join(directory, "remote-token.txt"), "utf8")).trim()).toBe(first);
    if (process.platform !== "win32") {
      expect((await stat(path.join(directory, "remote-token.txt"))).mode & 0o777).toBe(0o600);
    }
  });

  it("rejects a short MC_REMOTE_TOKEN", async () => {
    await expect(loadOrCreateRemoteToken(os.tmpdir(), { MC_REMOTE_TOKEN: "too-short" })).rejects.toThrow();
    await expect(loadOrCreateRemoteToken(os.tmpdir(), { MC_REMOTE_TOKEN: TOKEN })).resolves.toBe(TOKEN);
  });
});

describe("presentedToken", () => {
  it("reads bearer, X-MC-Token and the session cookie", () => {
    expect(presentedToken({ authorization: `Bearer ${TOKEN}` })).toBe(TOKEN);
    expect(presentedToken({ "x-mc-token": TOKEN })).toBe(TOKEN);
    expect(presentedToken({ cookie: `a=1; mc_remote_token=${TOKEN}` })).toBe(TOKEN);
    expect(presentedToken({ authorization: "Basic abc" })).toBeUndefined();
  });
});

describe("remote listener", () => {
  it("leaves the loopback listener unauthenticated", async () => {
    const { local } = await startApp();
    const response = await fetch(`${local}/api/ping`);
    expect(response.status).toBe(200);
    expect(await response.json()).toEqual({ ok: true, remote: false });
  });

  it("requires the token for HTTP requests on the remote listener", async () => {
    const { remote } = await startApp();
    const missing = await fetch(`${remote}/api/ping`);
    expect(missing.status).toBe(401);
    expect((await missing.json()).error.code).toBe("REMOTE_TOKEN_REQUIRED");

    const wrong = await fetch(`${remote}/api/ping`, { headers: { authorization: "Bearer wrong-token-wrong-token-xx" } });
    expect(wrong.status).toBe(401);

    const ok = await fetch(`${remote}/api/ping`, { headers: { authorization: `Bearer ${TOKEN}` } });
    expect(ok.status).toBe(200);
    expect(await ok.json()).toEqual({ ok: true, remote: true });
  });

  it("shows a login page to browsers and turns a valid token link into a cookie", async () => {
    const { remote } = await startApp();
    const page = await fetch(`${remote}/`, { headers: { accept: "text/html" } });
    expect(page.status).toBe(401);
    expect(await page.text()).toContain("access_token");

    const login = await fetch(`${remote}/?access_token=${TOKEN}`, { redirect: "manual" });
    expect(login.status).toBe(303);
    expect(login.headers.get("location")).toBe("/");
    const cookie = login.headers.get("set-cookie") ?? "";
    expect(cookie).toContain("HttpOnly");
    expect(cookie).toContain("SameSite=Strict");
    expect(cookie).not.toContain("Secure");

    const dashboard = await fetch(`${remote}/`, { headers: { cookie: cookie.split(";")[0]! } });
    expect(dashboard.status).toBe(200);

    const bad = await fetch(`${remote}/?access_token=nope`, { redirect: "manual" });
    expect(bad.status).toBe(401);
    expect(bad.headers.get("set-cookie")).toBeNull();
  });

  it("never redirects off-site after login", async () => {
    const { remote } = await startApp();
    const response = await fetch(`${remote}//evil.example/x?access_token=${TOKEN}`, { redirect: "manual" });
    expect(response.status).toBe(303);
    const location = response.headers.get("location") ?? "";
    expect(location.startsWith("/")).toBe(true);
    expect(location.startsWith("//")).toBe(false);
  });

  it("lets the bridge authenticate itself but guards other WebSockets", async () => {
    const { remoteWs } = await startApp();
    expect(JSON.parse(await firstMessage(`${remoteWs}/bridge`))).toEqual({ remote: true });
    await expect(firstMessage(`${remoteWs}/api/events`)).rejects.toThrow("HTTP 401");
    expect(await firstMessage(`${remoteWs}/api/events`, { cookie: `mc_remote_token=${TOKEN}` })).toBe("event");
  });
});
