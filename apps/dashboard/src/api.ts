import type {
  BuildImportRequest,
  BuildPlan,
  ChatControlSettings,
  ChatControlSettingsDraft,
  ChatLinkStatus,
  Companion,
  CompanionAction,
  CompanionEvent,
  CompanionProfile,
  TaskRecord,
  TaskSpec,
  WakeSettings,
  WakeSettingsDraft,
} from "@mc/protocol";

interface ApiErrorBody {
  error?: { code?: string; message?: string };
}

async function request<T>(path: string, init?: RequestInit): Promise<T> {
  const headers = new Headers(init?.headers);
  if (init?.body !== undefined && !headers.has("content-type")) headers.set("content-type", "application/json");
  const response = await fetch(path, { ...init, headers });
  if (!response.ok) {
    const body = await response.json().catch(() => ({})) as ApiErrorBody;
    throw new Error(body.error?.message ?? `请求失败 (${response.status})`);
  }
  if (response.status === 204) return undefined as T;
  return response.json() as Promise<T>;
}

export interface WakeStatus {
  configured: boolean;
  busy: boolean;
  queued: number;
  last: { at: string; ok: boolean; message: string } | null;
}

export interface Overview {
  companion: Companion | null;
  profile: CompanionProfile & { needsSetup: boolean };
  agent: { lastSeenAt: string | null; client: string | null };
  wake: WakeSettings & { status: WakeStatus };
  chat?: ChatControlSettings;
  chatChannel?: ChatLinkStatus;
  tasks: TaskRecord[];
}

export interface ConnectionInfo {
  local: { mcpUrl: string; bridgeUrl: string };
  remote: { hosts: string[]; mcpUrl: string; bridgeUrl: string; token: string } | null;
  bridgeToken: string;
  viewedRemotely: boolean;
}

export interface BlueprintEntry {
  id: string;
  name: string;
  origin: "built-in" | "imported" | "game" | "local";
  format: string;
  path?: string;
  bytes?: number;
  modifiedAt?: string;
  blockCount?: number;
  size?: { x: number; y: number; z: number };
}

export const fetchOverview = () => request<Overview>("/api/overview");
export const fetchConnection = () => request<ConnectionInfo>("/api/connection");

export const resetProfile = () => request<CompanionProfile>("/api/profile/reset", { method: "POST" });

export const updateWake = (draft: WakeSettingsDraft) => request<WakeSettings>("/api/wake", { method: "PUT", body: JSON.stringify(draft) });
export const testWake = () => request<{ ok: boolean; message: string }>("/api/wake/test", { method: "POST" });
export const resetWakeSession = () => request<{ ok: true }>("/api/wake/reset-session", { method: "POST" });
export const updateChatSettings = (draft: ChatControlSettingsDraft) => request<ChatControlSettings>("/api/chat-settings", { method: "PUT", body: JSON.stringify(draft) });

export const say = (message: string) => request<{ ok: true }>("/api/say", { method: "POST", body: JSON.stringify({ message }) });
export const control = (action: CompanionAction) => request<Companion>("/api/control", { method: "POST", body: JSON.stringify({ action }) });
export const emergencyStop = () => request<{ ok: true }>("/api/emergency-stop", { method: "POST", body: JSON.stringify({ disconnect: false }) });

export const assignTask = (spec: TaskSpec) => request<TaskRecord>("/api/tasks", { method: "POST", body: JSON.stringify({ spec }) });
export const cancelTask = (taskId: string) => request<TaskRecord>(`/api/tasks/${encodeURIComponent(taskId)}/cancel`, {
  method: "POST",
  body: JSON.stringify({ reason: "从控制面板取消" }),
});
export const retryTask = (taskId: string) => request<TaskRecord>(`/api/tasks/${encodeURIComponent(taskId)}/retry`, { method: "POST" });

export const listBlueprints = (query = "") =>
  request<{ blueprints: BlueprintEntry[]; warnings: string[] }>(`/api/blueprints?query=${encodeURIComponent(query)}`);
export const loadBlueprint = (id: string) => request<BuildPlan>(`/api/blueprints/plan?id=${encodeURIComponent(id)}`);
export const importBlueprint = (input: BuildImportRequest) =>
  request<BuildPlan>("/api/blueprints/import", { method: "POST", body: JSON.stringify(input) });

/** Which importer handles a file the player picked, by extension. */
export function importSourceFor(fileName: string): BuildImportRequest["source"] | null {
  const extension = fileName.toLowerCase().split(".").pop() ?? "";
  switch (extension) {
    case "nbt": return "nbt";
    case "schem": return "schem";
    case "litematic": return "litematic";
    case "json": return "json";
    case "png": return "pixel-art";
    default: return null;
  }
}

/** The one MCP entry every agent understands (Streamable HTTP, optional bearer token). */
export function mcpClientConfig(url: string, token: string | null): string {
  const server: Record<string, unknown> = { type: "http", url };
  if (token) server.headers = { Authorization: `Bearer ${token}` };
  return JSON.stringify({ mcpServers: { wayfellow: server } }, null, 2);
}

/** For agents that only speak stdio: a bridge command that forwards to the HTTP endpoint. */
export function mcpStdioCommand(url: string, token: string | null): string {
  return `npx -y mcp-remote ${url}${token ? ` --header "Authorization: Bearer ${token}"` : ""}`;
}

export function subscribeEvents(handlers: {
  onBootstrap(events: CompanionEvent[]): void;
  onEvent(event: CompanionEvent): void;
  onState(connected: boolean): void;
}): () => void {
  let socket: WebSocket | null = null;
  let reconnectTimer: number | null = null;
  let stopped = false;
  const connect = () => {
    const protocol = location.protocol === "https:" ? "wss:" : "ws:";
    socket = new WebSocket(`${protocol}//${location.host}/api/events`);
    socket.addEventListener("open", () => handlers.onState(true));
    socket.addEventListener("message", (message) => {
      const payload = JSON.parse(String(message.data)) as
        | { type: "bootstrap"; events: CompanionEvent[] }
        | { type: "event"; event: CompanionEvent };
      if (payload.type === "bootstrap") handlers.onBootstrap(payload.events);
      else handlers.onEvent(payload.event);
    });
    socket.addEventListener("close", () => {
      handlers.onState(false);
      if (!stopped) reconnectTimer = window.setTimeout(connect, 1_000);
    });
  };
  connect();
  return () => {
    stopped = true;
    if (reconnectTimer !== null) window.clearTimeout(reconnectTimer);
    socket?.close();
  };
}
