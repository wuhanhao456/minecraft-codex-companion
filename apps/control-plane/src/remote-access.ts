/**
 * Remote mode: an optional second listener for running the control plane on
 * another machine (for example an Ubuntu box that hosts the AI) while the game
 * client stays on the player's own PC.
 *
 * The loopback listener on 127.0.0.1:PORT keeps working exactly as before and
 * stays unauthenticated, so Codex, Hermes, DSH and the stdio MCP running on the
 * same machine need no changes. Everything that arrives through the remote
 * listener must present the remote access token, except the Minecraft bridge
 * WebSocket, which authenticates with the bridge token in its hello message.
 */
import { randomBytes, timingSafeEqual } from "node:crypto";
import { mkdir, readFile, writeFile } from "node:fs/promises";
import os from "node:os";
import http, { type IncomingMessage, type Server, type ServerResponse } from "node:http";
import https from "node:https";
import type { Duplex } from "node:stream";
import path from "node:path";
import type { FastifyInstance, FastifyReply, FastifyRequest } from "fastify";

export const REMOTE_TOKEN_MIN_LENGTH = 24;
export const DEFAULT_REMOTE_PORT = 8766;
export const REMOTE_TOKEN_COOKIE = "mc_remote_token";
const REMOTE_TOKEN_QUERY = "access_token";
const COOKIE_MAX_AGE_SECONDS = 30 * 24 * 60 * 60;

/** Paths that authenticate on their own instead of with the remote token. */
const SELF_AUTHENTICATED_PATHS = new Set(["/bridge"]);

export interface RemoteListenAddress {
  host: string;
  port: number;
}

export interface RemoteTlsFiles {
  certPath: string;
  keyPath: string;
}

export interface RemoteAccessConfig {
  listen: RemoteListenAddress;
  tls: RemoteTlsFiles | null;
}

const remoteRequests = new WeakSet<IncomingMessage>();

export function isRemoteRequest(request: IncomingMessage): boolean {
  return remoteRequests.has(request);
}

/**
 * Parses MC_REMOTE_LISTEN. Accepts "on" (all IPv4 interfaces, port 8766),
 * "8766", "0.0.0.0:8766", "[::]:8766" or "192.168.1.5:8766". A bare port
 * listens on all IPv4 interfaces.
 */
export function parseRemoteListen(value: string | undefined): RemoteListenAddress | null {
  const raw = value?.trim();
  if (!raw || ["0", "off", "false", "no"].includes(raw.toLowerCase())) return null;
  if (["1", "on", "true", "yes", "lan"].includes(raw.toLowerCase())) {
    return { host: "0.0.0.0", port: DEFAULT_REMOTE_PORT };
  }
  let host = "0.0.0.0";
  let portText = raw;
  const bracketed = /^\[([^\]]+)\]:(\d+)$/u.exec(raw);
  if (bracketed) {
    host = bracketed[1]!;
    portText = bracketed[2]!;
  } else if (raw.includes(":")) {
    const separator = raw.lastIndexOf(":");
    host = raw.slice(0, separator);
    portText = raw.slice(separator + 1);
    if (!host || host.includes(":")) {
      throw new Error(`MC_REMOTE_LISTEN 格式无效：${raw}（IPv6 地址请写成 [::]:8766）`);
    }
  }
  if (!/^\d{1,5}$/u.test(portText)) throw new Error(`MC_REMOTE_LISTEN 端口无效：${raw}`);
  const port = Number(portText);
  if (port < 1 || port > 65535) throw new Error(`MC_REMOTE_LISTEN 端口无效：${raw}`);
  return { host, port };
}

export function resolveRemoteAccessConfig(env: NodeJS.ProcessEnv = process.env): RemoteAccessConfig | null {
  const listen = parseRemoteListen(env.MC_REMOTE_LISTEN);
  if (!listen) return null;
  const certPath = env.MC_REMOTE_TLS_CERT?.trim();
  const keyPath = env.MC_REMOTE_TLS_KEY?.trim();
  if (Boolean(certPath) !== Boolean(keyPath)) {
    throw new Error("MC_REMOTE_TLS_CERT 和 MC_REMOTE_TLS_KEY 需要同时设置");
  }
  return {
    listen,
    tls: certPath && keyPath ? { certPath: path.resolve(certPath), keyPath: path.resolve(keyPath) } : null,
  };
}

export async function loadOrCreateRemoteToken(
  stateDirectory: string,
  env: NodeJS.ProcessEnv = process.env,
): Promise<string> {
  const fromEnvironment = env.MC_REMOTE_TOKEN?.trim();
  if (fromEnvironment) {
    if (fromEnvironment.length < REMOTE_TOKEN_MIN_LENGTH) {
      throw new Error(`MC_REMOTE_TOKEN 至少需要 ${REMOTE_TOKEN_MIN_LENGTH} 个字符`);
    }
    return fromEnvironment;
  }
  const tokenPath = path.join(stateDirectory, "remote-token.txt");
  try {
    const existing = (await readFile(tokenPath, "utf8")).trim();
    if (existing.length >= REMOTE_TOKEN_MIN_LENGTH) return existing;
  } catch (caught) {
    const code = caught instanceof Error && "code" in caught ? (caught as NodeJS.ErrnoException).code : undefined;
    if (code !== "ENOENT") throw caught;
  }
  const token = randomBytes(32).toString("hex");
  await mkdir(stateDirectory, { recursive: true });
  await writeFile(tokenPath, `${token}\n`, { encoding: "utf8", mode: 0o600 });
  return token;
}

function tokensMatch(actual: string, expected: string): boolean {
  const actualBytes = Buffer.from(actual, "utf8");
  const expectedBytes = Buffer.from(expected, "utf8");
  return actualBytes.length === expectedBytes.length && timingSafeEqual(actualBytes, expectedBytes);
}

function headerValue(value: string | string[] | undefined): string | undefined {
  return Array.isArray(value) ? value[0] : value;
}

export function readCookie(header: string | undefined, name: string): string | undefined {
  if (!header) return undefined;
  for (const part of header.split(";")) {
    const separator = part.indexOf("=");
    if (separator < 0) continue;
    if (part.slice(0, separator).trim() !== name) continue;
    try {
      return decodeURIComponent(part.slice(separator + 1).trim());
    } catch {
      return undefined;
    }
  }
  return undefined;
}

/** Token presented by a request: bearer header, X-MC-Token header, or session cookie. */
export function presentedToken(headers: IncomingMessage["headers"]): string | undefined {
  const authorization = headerValue(headers.authorization);
  const bearer = authorization ? /^Bearer\s+(.+)$/iu.exec(authorization.trim())?.[1]?.trim() : undefined;
  if (bearer) return bearer;
  const explicit = headerValue(headers["x-mc-token"])?.trim();
  if (explicit) return explicit;
  return readCookie(headerValue(headers.cookie), REMOTE_TOKEN_COOKIE);
}

export function isAuthorizedRemoteRequest(headers: IncomingMessage["headers"], token: string): boolean {
  const presented = presentedToken(headers);
  return presented !== undefined && tokensMatch(presented, token);
}

function requestIsSecure(request: FastifyRequest, tlsEnabled: boolean): boolean {
  if (tlsEnabled) return true;
  return headerValue(request.headers["x-forwarded-proto"])?.split(",")[0]?.trim().toLowerCase() === "https";
}

function sessionCookie(token: string, secure: boolean): string {
  return [
    `${REMOTE_TOKEN_COOKIE}=${encodeURIComponent(token)}`,
    "Path=/",
    "HttpOnly",
    "SameSite=Strict",
    `Max-Age=${COOKIE_MAX_AGE_SECONDS}`,
    ...(secure ? ["Secure"] : []),
  ].join("; ");
}

function wantsHtml(request: FastifyRequest): boolean {
  return request.method === "GET"
    && !request.url.startsWith("/api/")
    && !request.url.startsWith("/mcp")
    && (headerValue(request.headers.accept) ?? "").includes("text/html");
}

const LOGIN_PAGE = `<!doctype html>
<html lang="zh-CN"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>Minecraft Codex Companion</title>
<style>body{font-family:system-ui,sans-serif;max-width:28rem;margin:4rem auto;padding:0 1rem;color:#222;background:#fafafa}
input{width:100%;box-sizing:border-box;padding:.6rem;font:inherit;margin:.5rem 0}button{padding:.6rem 1.2rem;font:inherit}
@media (prefers-color-scheme:dark){body{background:#181818;color:#ddd}input{background:#222;color:#ddd;border:1px solid #444}}</style></head>
<body><h1>远程控制程序</h1><p>请输入服务器状态目录里 <code>remote-token.txt</code> 的内容（或 MC_REMOTE_TOKEN）。</p>
<form method="get" action="/"><input name="${REMOTE_TOKEN_QUERY}" type="password" autocomplete="current-password" required autofocus>
<button type="submit">登录</button></form></body></html>`;

/**
 * Adds the token check for requests that came in through the remote listener.
 * Loopback-listener requests are untouched.
 */
export function registerRemoteAuth(app: FastifyInstance, options: { token: string; tlsEnabled: boolean }): void {
  app.addHook("onRequest", async (request: FastifyRequest, reply: FastifyReply) => {
    if (!isRemoteRequest(request.raw)) return;
    const url = new URL(request.url, "http://remote.invalid");
    if (SELF_AUTHENTICATED_PATHS.has(url.pathname)) return;

    const fromQuery = url.searchParams.get(REMOTE_TOKEN_QUERY);
    if (fromQuery !== null && request.method === "GET") {
      url.searchParams.delete(REMOTE_TOKEN_QUERY);
      // Collapse leading slashes so the redirect can never become protocol-relative.
      const cleanUrl = `/${url.pathname.replace(/^\/+/u, "")}${url.search}`;
      if (tokensMatch(fromQuery.trim(), options.token)) {
        return reply
          .header("set-cookie", sessionCookie(options.token, requestIsSecure(request, options.tlsEnabled)))
          .header("cache-control", "no-store")
          .redirect(cleanUrl, 303);
      }
      return reply.code(401).header("cache-control", "no-store").type("text/html; charset=utf-8").send(LOGIN_PAGE);
    }

    if (isAuthorizedRemoteRequest(request.headers, options.token)) return;

    if (request.headers.upgrade) {
      // A refused WebSocket upgrade has no HTTP server behind it to close the
      // socket, so end it explicitly after the 401 is written.
      reply.raw.once("finish", () => request.raw.socket.destroy());
      return reply.code(401).header("connection", "close").send({
        error: { code: "REMOTE_TOKEN_REQUIRED", message: "远程访问需要令牌", retryable: false },
      });
    }

    if (wantsHtml(request)) {
      return reply.code(401).header("cache-control", "no-store").type("text/html; charset=utf-8").send(LOGIN_PAGE);
    }
    return reply
      .code(401)
      .header("www-authenticate", 'Bearer realm="minecraft-codex-companion"')
      .send({
        error: {
          code: "REMOTE_TOKEN_REQUIRED",
          message: "远程访问需要令牌：请求头 Authorization: Bearer <remote-token>",
          retryable: false,
        },
      });
  });
}

/**
 * Starts the remote listener and routes its HTTP requests and WebSocket
 * upgrades through the same Fastify instance as the loopback listener. Call it
 * after `app.listen()`, and close the returned server with closeRemoteListener.
 */
export async function startRemoteListener(
  app: FastifyInstance,
  config: RemoteAccessConfig,
): Promise<Server> {
  const onRequest = (request: IncomingMessage, response: ServerResponse) => {
    remoteRequests.add(request);
    app.routing(request, response);
  };
  const server: Server = config.tls
    ? https.createServer({
      cert: await readFile(config.tls.certPath),
      key: await readFile(config.tls.keyPath),
    }, onRequest)
    : http.createServer(onRequest);
  server.on("upgrade", (request: IncomingMessage, socket: Duplex, head: Buffer) => {
    remoteRequests.add(request);
    app.server.emit("upgrade", request, socket, head);
  });
  await new Promise<void>((resolve, reject) => {
    server.once("error", reject);
    server.listen(config.listen.port, config.listen.host, () => {
      server.off("error", reject);
      resolve();
    });
  });
  return server;
}

export async function closeRemoteListener(server: Server | null): Promise<void> {
  if (!server?.listening) return;
  await new Promise<void>((resolve) => {
    server.close(() => resolve());
    server.closeAllConnections();
  });
}

/** Host as it appears in a URL authority: IPv6 literals need brackets. */
export function urlHost(host: string): string {
  return host.includes(":") && !host.startsWith("[") ? `[${host}]` : host;
}

export function remoteListenDescription(config: RemoteAccessConfig): string {
  return `${config.tls ? "https" : "http"}://${urlHost(config.listen.host)}:${config.listen.port}`;
}

/**
 * Request URL with the one-time login token masked, for request logs. The
 * login link carries the remote token in its query string.
 */
export function redactAccessTokenInUrl(url: string): string {
  return url.replace(new RegExp(`([?&]${REMOTE_TOKEN_QUERY}=)[^&#]*`, "giu"), "$1[REDACTED]");
}

/** IPv4 addresses other machines on the LAN can use to reach this one. */
export function lanAddresses(
  interfaces: ReturnType<typeof os.networkInterfaces> = os.networkInterfaces(),
): string[] {
  const addresses: string[] = [];
  for (const entries of Object.values(interfaces)) {
    for (const entry of entries ?? []) {
      if (entry.internal || entry.family !== "IPv4") continue;
      if (entry.address.startsWith("169.254.")) continue;
      addresses.push(entry.address);
    }
  }
  return [...new Set(addresses)];
}

/** Hosts to show a user for a listener bound to `host`. */
export function reachableHosts(host: string, lan: string[] = lanAddresses()): string[] {
  if (host === "0.0.0.0" || host === "::") return lan.length > 0 ? lan : ["<服务器局域网IP>"];
  return [host];
}

export interface RemoteAccessRecord {
  host: string;
  port: number;
  tls: boolean;
}

/** Secret-free note in the state directory so `remote:info` can find the listener. */
export async function writeRemoteAccessRecord(stateDirectory: string, config: RemoteAccessConfig): Promise<void> {
  const record: RemoteAccessRecord = { host: config.listen.host, port: config.listen.port, tls: config.tls !== null };
  await mkdir(stateDirectory, { recursive: true });
  await writeFile(path.join(stateDirectory, "remote-access.json"), `${JSON.stringify(record, null, 2)}\n`, "utf8");
}

export async function readRemoteAccessRecord(stateDirectory: string): Promise<RemoteAccessRecord | null> {
  try {
    const parsed = JSON.parse(await readFile(path.join(stateDirectory, "remote-access.json"), "utf8")) as Partial<RemoteAccessRecord>;
    if (typeof parsed.host !== "string" || typeof parsed.port !== "number") return null;
    return { host: parsed.host, port: parsed.port, tls: parsed.tls === true };
  } catch {
    return null;
  }
}

/** Human-readable setup for the game PC: client config, dashboard link and MCP. */
export function remoteConnectionGuide(options: {
  hosts: string[];
  port: number;
  tls: boolean;
  bridgeToken: string;
  remoteToken: string;
}): string {
  const host = urlHost(options.hosts[0] ?? "<服务器局域网IP>");
  const httpScheme = options.tls ? "https" : "http";
  const wsScheme = options.tls ? "wss" : "ws";
  const base = `${httpScheme}://${host}:${options.port}`;
  const lines = [
    `服务器地址：${options.hosts.join("、")}（端口 ${options.port}）`,
    "",
    "1. 游戏电脑：把下面两行填进游戏实例的 config/minecraft-codex-companion.json，保存后游戏会自动重连：",
    `   "serverUrl": "${wsScheme}://${host}:${options.port}/bridge",`,
    `   "token": "${options.bridgeToken}",`,
    "",
    "2. 在游戏电脑的浏览器打开 Dashboard（链接里带令牌，打开一次后会记住 30 天）：",
    `   ${base}/?access_token=${encodeURIComponent(options.remoteToken)}`,
    "",
    "3. 游戏电脑上的 MCP 客户端（可选）：",
    `   地址 ${base}/mcp`,
    `   请求头 Authorization: Bearer ${options.remoteToken}`,
  ];
  if (options.hosts.length > 1) lines.push("", "有多个地址时，选和游戏电脑同一网段的那个。");
  return `${lines.join("\n")}\n`;
}
