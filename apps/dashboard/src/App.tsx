import { useCallback, useEffect, useMemo, useState, type ChangeEvent, type FormEvent, type ReactElement } from "react";
import type { BuildPlan, ChatLocalCommandsMode, ChatTriggerMode, CompanionAction, CompanionEvent, TaskRecord } from "@mc/protocol";
import {
  Bot,
  Box,
  Check,
  ClipboardCopy,
  Footprints,
  Gamepad2,
  Hammer,
  Home,
  MessageSquare,
  Octagon,
  PauseCircle,
  Plug,
  RefreshCw,
  RotateCcw,
  Search,
  Send,
  Sparkles,
  Upload,
  X,
} from "lucide-react";
import {
  assignTask,
  cancelTask,
  control,
  emergencyStop,
  fetchConnection,
  fetchOverview,
  importBlueprint,
  importSourceFor,
  listBlueprints,
  loadBlueprint,
  mcpClientConfig,
  mcpStdioCommand,
  resetProfile,
  resetWakeSession,
  retryTask,
  say,
  subscribeEvents,
  testWake,
  updateChatSettings,
  updateWake,
  type BlueprintEntry,
  type ConnectionInfo,
  type Overview,
} from "./api.js";
import { BuildViewport } from "./BuildViewport.js";
import { npcStatusView } from "./npc-status.js";

const TASK_STATUS: Record<TaskRecord["status"], string> = {
  queued: "排队",
  running: "进行中",
  paused: "暂停",
  succeeded: "完成",
  failed: "失败",
  cancelled: "已取消",
};

const ORIGIN_LABEL: Record<BlueprintEntry["origin"], string> = {
  "built-in": "内置",
  imported: "已导入",
  game: "游戏电脑",
  local: "本机文件夹",
};

function timeAgo(iso: string | null): string {
  if (!iso) return "从未";
  const seconds = Math.max(0, Math.round((Date.now() - Date.parse(iso)) / 1000));
  if (seconds < 60) return `${seconds} 秒前`;
  if (seconds < 3600) return `${Math.round(seconds / 60)} 分钟前`;
  return `${Math.round(seconds / 3600)} 小时前`;
}

function CopyBlock({ label, text }: { label: string; text: string }): ReactElement {
  const [copied, setCopied] = useState(false);
  const copy = async () => {
    try {
      await navigator.clipboard.writeText(text);
      setCopied(true);
      window.setTimeout(() => setCopied(false), 1500);
    } catch {
      setCopied(false);
    }
  };
  return (
    <div className="copy-block">
      <div className="copy-head">
        <span>{label}</span>
        <button type="button" className="ghost" onClick={copy} title="复制">
          {copied ? <Check size={14} /> : <ClipboardCopy size={14} />}
          {copied ? "已复制" : "复制"}
        </button>
      </div>
      <pre>{text}</pre>
    </div>
  );
}

export default function App(): ReactElement {
  const [overview, setOverview] = useState<Overview | null>(null);
  const [connection, setConnection] = useState<ConnectionInfo | null>(null);
  const [events, setEvents] = useState<CompanionEvent[]>([]);
  const [online, setOnline] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);

  const refresh = useCallback(async () => {
    try {
      setOverview(await fetchOverview());
      setError(null);
    } catch (caught) {
      setError(caught instanceof Error ? caught.message : String(caught));
    }
  }, []);

  useEffect(() => {
    void refresh();
    void fetchConnection().then(setConnection).catch(() => undefined);
    const timer = window.setInterval(() => void refresh(), 3_000);
    const stop = subscribeEvents({
      onBootstrap: (initial) => setEvents(initial.slice(-100)),
      onEvent: (event) => {
        setEvents((previous) => [...previous.slice(-99), event]);
        if (event.type === "task" || event.type === "connection" || event.data?.profile) void refresh();
      },
      onState: setOnline,
    });
    return () => {
      window.clearInterval(timer);
      stop();
    };
  }, [refresh]);

  const run = useCallback(async (action: () => Promise<unknown>, done?: string) => {
    try {
      await action();
      if (done) setNotice(done);
      setError(null);
      await refresh();
    } catch (caught) {
      setError(caught instanceof Error ? caught.message : String(caught));
    }
  }, [refresh]);

  const companion = overview?.companion ?? null;
  const profile = overview?.profile;
  const gameOnline = companion?.connected === true;
  const agentSeen = overview?.agent.lastSeenAt ?? null;
  const agentRecent = agentSeen !== null && Date.now() - Date.parse(agentSeen) < 5 * 60_000;
  const chatChannel = overview?.chatChannel;
  const chatStatusLabel = chatChannel
    ? chatChannel.aiConnected
      ? chatChannel.mode === "ai-both"
        ? "聊天已接 AI（唤醒+轮询）"
        : chatChannel.mode === "ai-wake"
          ? "聊天已接 AI（唤醒）"
          : "聊天已接 AI（轮询）"
      : chatChannel.mode === "local-only"
        ? "聊天仅本地指令"
        : "聊天链路未接上"
    : null;

  return (
    <div className="page">
      <header className="topbar">
        <div className="brand">
          <div className="brand-mark"><Sparkles size={18} /></div>
          <div>
            <h1>{profile?.needsSetup ? "等 AI 取名" : profile?.name ?? "Wayfellow"}</h1>
            <p>wu's Wayfellow · 个人 AI 伙伴</p>
          </div>
        </div>
        <div className="top-status">
          <span className={`pill ${gameOnline ? "ok" : ""}`}><Gamepad2 size={14} />{gameOnline ? "游戏已连接" : "游戏未连接"}</span>
          <span className={`pill ${agentRecent ? "ok" : ""}`}><Bot size={14} />{agentSeen ? `AI ${timeAgo(agentSeen)}活动` : "AI 还没连接"}</span>
          {chatStatusLabel && (
            <span className={`pill ${chatChannel?.aiConnected ? "ok" : "warn"}`} title={chatChannel?.warning ?? undefined}>
              <MessageSquare size={14} />{chatStatusLabel}
            </span>
          )}
          {!online && <span className="pill warn">控制程序连接中断</span>}
          <button type="button" className="stop" onClick={() => void run(emergencyStop, "已紧急停止")}>
            <Octagon size={16} />紧急停止
          </button>
        </div>
      </header>

      {(error || notice) && (
        <div className={`banner ${error ? "error" : ""}`} role="status">
          <span>{error ?? notice}</span>
          <button type="button" className="ghost" onClick={() => { setError(null); setNotice(null); }} aria-label="关闭"><X size={14} /></button>
        </div>
      )}

      <main className="grid">
        <div className="column">
          <CompanionCard overview={overview} run={run} />
          <ConnectCard overview={overview} connection={connection} run={run} />
        </div>
        <div className="column wide">
          <ActivityCard events={events} gameOnline={gameOnline} run={run} />
          <TasksCard tasks={overview?.tasks ?? []} run={run} />
          <BlueprintsCard gameOnline={gameOnline} run={run} />
        </div>
      </main>
    </div>
  );
}

type Run = (action: () => Promise<unknown>, done?: string) => Promise<void>;

function CompanionCard({ overview, run }: { overview: Overview | null; run: Run }): ReactElement {
  const companion = overview?.companion ?? undefined;
  const profile = overview?.profile;
  const view = npcStatusView(companion, overview?.tasks ?? []);
  const actions: Array<{ action: CompanionAction; label: string; icon: ReactElement }> = [
    { action: "recall", label: "召回", icon: <Home size={15} /> },
    { action: "follow", label: "跟随", icon: <Footprints size={15} /> },
    { action: "stay", label: "原地等待", icon: <PauseCircle size={15} /> },
  ];
  return (
    <section className="card">
      <div className="card-head">
        <h2>伙伴</h2>
        <button type="button" className="ghost" onClick={() => void run(resetProfile, "已请 AI 重新设定名字、人设和外观")} title="AI 下次行动时会重新设定自己">
          <RotateCcw size={14} />让 AI 重新设定
        </button>
      </div>
      {profile?.needsSetup ? (
        <p className="hint">还没有名字。AI 连上后会先给自己取名、写人设、挑外观，不需要你填。</p>
      ) : (
        <div className="profile">
          <div className="profile-name">{profile?.name}</div>
          {profile?.persona && <p className="persona">{profile.persona}</p>}
          <p className="muted">外观：{profile?.model || "默认"} · 由 {profile?.setBy === "agent" ? "AI" : "你"} 设定</p>
        </div>
      )}
      {companion ? (
        <>
          <dl className="stats">
            <div><dt>生命</dt><dd>{view.health}</dd></div>
            <div><dt>饱食</dt><dd>{view.food}</dd></div>
            <div><dt>状态</dt><dd>{view.mode || "--"}</dd></div>
            <div><dt>位置</dt><dd>{`${Math.round(companion.snapshot.position.x)}, ${Math.round(companion.snapshot.position.y)}, ${Math.round(companion.snapshot.position.z)}`}</dd></div>
            <div className="span"><dt>当前任务</dt><dd>{view.activeTask}</dd></div>
          </dl>
          {view.inventory.length > 0 && (
            <div className="chips">{view.inventory.slice(0, 18).map((item) => <span key={item} className="chip">{item}</span>)}</div>
          )}
          <div className="button-row">
            {actions.map(({ action, label, icon }) => (
              <button key={action} type="button" onClick={() => void run(() => control(action))} disabled={!companion.connected}>
                {icon}{label}
              </button>
            ))}
          </div>
        </>
      ) : (
        <p className="hint">进入装了模组的世界后，伙伴会出现在这里。</p>
      )}
    </section>
  );
}

function ConnectCard({ overview, connection, run }: { overview: Overview | null; connection: ConnectionInfo | null; run: Run }): ReactElement {
  const remoteAvailable = connection?.remote !== null && connection?.remote !== undefined;
  const [useRemote, setUseRemote] = useState(false);
  useEffect(() => {
    if (connection?.viewedRemotely && connection.remote) setUseRemote(true);
  }, [connection]);
  const target = useRemote && connection?.remote ? connection.remote : connection?.local;
  const token = useRemote && connection?.remote ? connection.remote.token : null;
  const wake = overview?.wake;
  const chat = overview?.chat;
  const chatChannel = overview?.chatChannel;
  const [url, setUrl] = useState("");
  const [model, setModel] = useState("");
  const [apiKey, setApiKey] = useState("");
  const [testResult, setTestResult] = useState<string | null>(null);
  const [triggerMode, setTriggerMode] = useState<ChatTriggerMode>("all");
  const [nearbyRadius, setNearbyRadius] = useState(16);
  const [localCommands, setLocalCommands] = useState<ChatLocalCommandsMode>("always");

  useEffect(() => {
    if (wake && !url) setUrl(wake.url);
    if (wake && !model) setModel(wake.model === "default" ? "" : wake.model);
    // Only seed the form once from the server.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [wake?.updatedAt]);

  const chatSyncedKey = chat ? (chat.updatedAt ?? "loaded") : "unloaded";
  useEffect(() => {
    if (!chat) return;
    setTriggerMode(chat.triggerMode);
    setNearbyRadius(chat.nearbyRadius);
    setLocalCommands(chat.localCommands);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [chatSyncedKey]);

  const saveWake = (event: FormEvent) => {
    event.preventDefault();
    void run(async () => {
      await updateWake({ url, model, ...(apiKey ? { apiKey } : {}) });
      setApiKey("");
    }, "唤醒设置已保存");
  };

  const saveChat = (event: FormEvent) => {
    event.preventDefault();
    const clampedRadius = Math.max(2, Math.min(128, Math.round(Number(nearbyRadius) || 16)));
    void run(async () => {
      await updateChatSettings({ triggerMode, nearbyRadius: clampedRadius, localCommands });
    }, "聊天设置已保存");
  };

  return (
    <section className="card">
      <div className="card-head">
        <h2><Plug size={16} />连接 AI</h2>
        {remoteAvailable && (
          <div className="segmented">
            <button type="button" className={!useRemote ? "active" : ""} onClick={() => setUseRemote(false)} disabled={connection?.viewedRemotely}>本机</button>
            <button type="button" className={useRemote ? "active" : ""} onClick={() => setUseRemote(true)}>局域网</button>
          </div>
        )}
      </div>
      <p className="hint">任何支持 MCP 的 AI 都用同一个地址，不分品牌。把下面的配置加进 AI 的 MCP 设置即可。</p>
      {chatChannel?.warning && <div className="chat-warning" role="status">{chatChannel.warning}</div>}
      {target ? (
        <>
          <CopyBlock label="MCP 地址" text={target.mcpUrl} />
          <CopyBlock label="通用 MCP 配置（JSON）" text={mcpClientConfig(target.mcpUrl, token)} />
          <details>
            <summary>AI 只支持命令行（stdio）方式时</summary>
            <CopyBlock label="启动命令" text={mcpStdioCommand(target.mcpUrl, token)} />
          </details>
          <details>
            <summary>游戏电脑上的模组设置（config/wayfellow.json）</summary>
            <CopyBlock
              label="填进 wayfellow.json"
              text={JSON.stringify({ serverUrl: target.bridgeUrl, token: connection?.bridgeToken ?? "" }, null, 2)}
            />
          </details>
        </>
      ) : <p className="muted">读取中…</p>}

      <details className="wake">
        <summary>聊天时叫醒 AI {wake?.enabled ? <span className="pill ok small">已开启</span> : <span className="pill small">关闭</span>}</summary>
        <p className="hint">会自己循环等消息的 AI 不用设置这里。只在玩家说话时才行动的 AI（例如提供 OpenAI 兼容接口的 agent 网关）填它的地址。</p>
        <form onSubmit={saveWake} className="form">
          <label>地址<input value={url} onChange={(event) => setUrl(event.target.value)} placeholder="http://127.0.0.1:8642/v1" /></label>
          <label>模型名（可空）<input value={model} onChange={(event) => setModel(event.target.value)} placeholder="default" /></label>
          <label>密钥{wake?.hasApiKey ? "（已保存，留空不变）" : "（可空）"}<input type="password" value={apiKey} onChange={(event) => setApiKey(event.target.value)} autoComplete="off" /></label>
          <div className="button-row">
            <button type="submit">保存</button>
            <button type="button" onClick={() => void run(() => updateWake({ enabled: !wake?.enabled }), wake?.enabled ? "已关闭唤醒" : "已开启唤醒")} disabled={!wake?.url && !url}>
              {wake?.enabled ? "关闭唤醒" : "开启唤醒"}
            </button>
            <button type="button" className="ghost" onClick={() => void run(async () => {
              const result = await testWake();
              setTestResult(`${result.ok ? "成功" : "失败"}：${result.message}`);
            })} disabled={!wake?.url}>测试</button>
            <button type="button" className="ghost" onClick={() => void run(resetWakeSession, "已开始新对话")}>新对话</button>
          </div>
        </form>
        {testResult && <p className="muted">{testResult}</p>}
        {wake?.status.last && <p className="muted">最近一次：{wake.status.last.ok ? "成功" : "失败"} · {wake.status.last.message}</p>}
      </details>

      <details className="wake">
        <summary>
          游戏内聊天触发与本地指令
          <span className={`pill small ${chat?.localCommands === "off" ? "" : "ok"}`}>
            {chat?.localCommands === "off" ? "本地指令关闭" : "本地指令开启"}
          </span>
        </summary>
        <p className="hint">支持直接通过游戏聊天派任务（挖矿/砍树/炼铁/去坐标）、改派当前任务或切换姿态（跟随/原地等/巡逻/回家），并在游戏内回复确认。</p>
        <form onSubmit={saveChat} className="form">
          <label>
            触发方式
            <select value={triggerMode} onChange={(event) => setTriggerMode(event.target.value as ChatTriggerMode)}>
              <option value="all">全部主人发言（单人推荐）</option>
              <option value="mention">仅 @提及 或叫名字（公共服推荐）</option>
              <option value="prefix">仅名字前缀（如 wu 挖矿）</option>
              <option value="nearby">邻近来话或 @提及</option>
            </select>
          </label>
          {triggerMode === "nearby" && (
            <label>
              邻近触发距离（2–128 格）
              <input
                type="number"
                min={2}
                max={128}
                value={nearbyRadius}
                onChange={(event) => setNearbyRadius(Number(event.target.value))}
              />
            </label>
          )}
          <label>
            本地基础指令
            <select value={localCommands} onChange={(event) => setLocalCommands(event.target.value as ChatLocalCommandsMode)}>
              <option value="always">始终启用本地基础指令（立刻执行并确认）</option>
              <option value="offline-only">仅 AI 聊天未接上时启用</option>
              <option value="off">关闭本地指令</option>
            </select>
          </label>
          <div className="button-row">
            <button type="submit">保存聊天设置</button>
          </div>
        </form>
      </details>
    </section>
  );
}

function ActivityCard({ events, gameOnline, run }: { events: CompanionEvent[]; gameOnline: boolean; run: Run }): ReactElement {
  const [message, setMessage] = useState("");
  const submit = (event: FormEvent) => {
    event.preventDefault();
    const text = message.trim();
    if (!text) return;
    void run(async () => {
      await say(text);
      setMessage("");
    });
  };
  const recent = useMemo(() => [...events].reverse().slice(0, 60), [events]);
  return (
    <section className="card">
      <div className="card-head"><h2>动态</h2></div>
      <ol className="events">
        {recent.length === 0 && <li className="muted">还没有动态。</li>}
        {recent.map((event) => (
          <li key={event.id} className={`event ${event.type}`}>
            <time>{new Date(event.at).toLocaleTimeString()}</time>
            <span>{event.message}</span>
          </li>
        ))}
      </ol>
      <form className="say" onSubmit={submit}>
        <input value={message} onChange={(event) => setMessage(event.target.value)} placeholder="让伙伴在游戏里说……" maxLength={256} disabled={!gameOnline} />
        <button type="submit" disabled={!gameOnline || !message.trim()}><Send size={15} />发送</button>
      </form>
    </section>
  );
}

function TasksCard({ tasks, run }: { tasks: TaskRecord[]; run: Run }): ReactElement {
  return (
    <section className="card">
      <div className="card-head"><h2>任务</h2><span className="muted">AI 安排的任务都在这里</span></div>
      {tasks.length === 0 ? <p className="muted">暂无任务。</p> : (
        <ul className="tasks">
          {tasks.slice(0, 15).map((task) => (
            <li key={task.id} className={`task ${task.status}`}>
              <div className="task-main">
                <strong>{task.spec.kind}</strong>
                <span className="badge">{TASK_STATUS[task.status]}</span>
                <span className="task-message">{task.message}</span>
              </div>
              <div className="task-side">
                {(task.status === "running" || task.status === "paused") && (
                  <progress max={1} value={task.progress} />
                )}
                {(task.status === "queued" || task.status === "running" || task.status === "paused") && (
                  <button type="button" className="ghost" onClick={() => void run(() => cancelTask(task.id))}>取消</button>
                )}
                {task.status === "failed" && (
                  <button type="button" className="ghost" onClick={() => void run(() => retryTask(task.id))}><RefreshCw size={13} />重试</button>
                )}
              </div>
            </li>
          ))}
        </ul>
      )}
    </section>
  );
}

function BlueprintsCard({ gameOnline, run }: { gameOnline: boolean; run: Run }): ReactElement {
  const [query, setQuery] = useState("");
  const [entries, setEntries] = useState<BlueprintEntry[]>([]);
  const [warnings, setWarnings] = useState<string[]>([]);
  const [selected, setSelected] = useState<{ entry: BlueprintEntry; plan: BuildPlan } | null>(null);
  const [loading, setLoading] = useState(false);

  const search = useCallback(async (text: string) => {
    setLoading(true);
    try {
      const result = await listBlueprints(text);
      setEntries(result.blueprints);
      setWarnings(result.warnings);
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    void search("");
  }, [search, gameOnline]);

  const open = (entry: BlueprintEntry) => void run(async () => {
    setSelected({ entry, plan: await loadBlueprint(entry.id) });
  });

  const upload = (event: ChangeEvent<HTMLInputElement>) => {
    const file = event.target.files?.[0];
    event.target.value = "";
    if (!file) return;
    const source = importSourceFor(file.name);
    if (!source) {
      void run(async () => { throw new Error("支持 .nbt（Create/原版结构）、.schem、.litematic、.json 和 .png"); });
      return;
    }
    void run(async () => {
      const bytes = new Uint8Array(await file.arrayBuffer());
      let binary = "";
      for (let index = 0; index < bytes.length; index += 0x8000) {
        binary += String.fromCharCode(...bytes.subarray(index, index + 0x8000));
      }
      await importBlueprint({
        name: file.name.replace(/\.[^.]+$/u, "").slice(0, 80) || "蓝图",
        source,
        origin: { x: 0, y: 0, z: 0 },
        fileName: file.name,
        dataBase64: btoa(binary),
        includeAir: false,
        image: { plane: "xy", maxWidth: 128, maxHeight: 128, alphaThreshold: 16 },
      });
      await search(query);
    }, `已导入 ${file.name}，AI 现在能找到它`);
  };

  return (
    <section className="card">
      <div className="card-head">
        <h2><Hammer size={16} />蓝图</h2>
        <label className="upload ghost">
          <Upload size={14} />导入文件
          <input type="file" accept=".nbt,.schem,.schematic,.litematic,.json,.png" onChange={upload} hidden />
        </label>
      </div>
      <p className="hint">AI 会自己在这里找蓝图、挑一个并决定建在哪。Create 原理图（schematics/*.nbt）、Litematica、WorldEdit 文件放进游戏电脑对应文件夹就能被找到。</p>
      <form className="search" onSubmit={(event) => { event.preventDefault(); void search(query); }}>
        <Search size={14} />
        <input value={query} onChange={(event) => setQuery(event.target.value)} placeholder="搜索蓝图" />
        <button type="submit" className="ghost" disabled={loading}>{loading ? "…" : "搜索"}</button>
      </form>
      {warnings.map((warning) => <p key={warning} className="muted">{warning}</p>)}
      <div className="blueprints">
        <ul className="blueprint-list">
          {entries.slice(0, 200).map((entry) => (
            <li key={entry.id}>
              <button type="button" className={selected?.entry.id === entry.id ? "active" : ""} onClick={() => open(entry)}>
                <Box size={14} />
                <span className="bp-name">{entry.name}</span>
                <span className="bp-meta">{ORIGIN_LABEL[entry.origin]} · {entry.format}{entry.blockCount ? ` · ${entry.blockCount} 方块` : ""}</span>
              </button>
            </li>
          ))}
          {entries.length === 0 && <li className="muted">没有找到蓝图。</li>}
        </ul>
        <div className="blueprint-preview">
          <BuildViewport plan={selected?.plan} />
          {selected && (
            <div className="preview-info">
              <strong>{selected.plan.name}</strong>
              <span className="muted">{selected.plan.size.x}×{selected.plan.size.y}×{selected.plan.size.z} · {selected.plan.blocks.length} 方块</span>
              <code className="muted">{selected.entry.id}</code>
              <button
                type="button"
                disabled={!gameOnline}
                onClick={() => void run(() => assignTask({ kind: "build", planId: selected.plan.id, placement: "companion", requestedBy: "dashboard" }), "已交给伙伴在它旁边建造")}
              >
                <Hammer size={14} />在伙伴旁边建造
              </button>
            </div>
          )}
        </div>
      </div>
    </section>
  );
}
