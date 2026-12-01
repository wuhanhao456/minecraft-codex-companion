import { Client } from "@modelcontextprotocol/sdk/client/index.js";
import { StreamableHTTPClientTransport } from "@modelcontextprotocol/sdk/client/streamableHttp.js";
import { getDefaultEnvironment, StdioClientTransport } from "@modelcontextprotocol/sdk/client/stdio.js";
import { fileURLToPath } from "node:url";
import path from "node:path";

const controlUrl = process.env.MC_COMPANION_URL
  ?? process.env.MC_MCP_URL?.replace(/\/mcp\/?$/u, "")
  ?? "http://127.0.0.1:8765";
const packageRoot = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "..");
const mcpServer = path.join(packageRoot, "apps", "control-plane", "dist", "mcp-stdio.js");
const stdio = new StdioClientTransport({
  command: process.execPath,
  args: [mcpServer],
  cwd: packageRoot,
  env: {
    ...getDefaultEnvironment(),
    MC_COMPANION_URL: controlUrl,
    ...(process.env.MC_COMPANION_STATE_DIR ? { MC_COMPANION_STATE_DIR: process.env.MC_COMPANION_STATE_DIR } : {}),
  },
  stderr: "pipe",
});
const http = new StreamableHTTPClientTransport(new URL("mcp", `${controlUrl.replace(/\/$/u, "")}/`));
const required = [
  "mc_get_context", "mc_list_goals", "mc_wait_task", "mc_retry_task", "mc_list_chat_messages", "mc_chat",
];

async function smoke(transport) {
  const client = new Client({ name: "minecraft-companion-portable-smoke", version: "1.0.0" });
  try {
    await client.connect(transport);
    const tools = await client.listTools();
    const context = await client.callTool({ name: "mc_get_context", arguments: {} });
    const inbox = await client.callTool({
      name: "mc_list_chat_messages",
      arguments: { afterSequence: 0, waitSeconds: 0 },
    });
    const names = new Set(tools.tools.map((tool) => tool.name));
    const replyRequirement = inbox.structuredContent?.replyRequirement;
    const contextReadable = Array.isArray(context.structuredContent?.companions)
      && JSON.parse(context.content[0].text).companions.length === context.structuredContent.companions.length;
    return {
      ok: required.every((name) => names.has(name)) && contextReadable && !inbox.isError,
      toolCount: names.size,
      replyRequirementVerified: typeof replyRequirement === "string"
        && replyRequirement.includes("mc_chat")
        && replyRequirement.includes("Minecraft"),
    };
  } finally {
    await client.close();
  }
}

const [stdioResult, httpResult] = await Promise.all([smoke(stdio), smoke(http)]);
console.log(JSON.stringify({
  ok: stdioResult.ok && httpResult.ok,
  endpoint: controlUrl,
  toolCount: httpResult.toolCount,
  replyRequirementVerified: stdioResult.replyRequirementVerified && httpResult.replyRequirementVerified,
  transports: { stdio: stdioResult.ok, http: httpResult.ok },
}));
