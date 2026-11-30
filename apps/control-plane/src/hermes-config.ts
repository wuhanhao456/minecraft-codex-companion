/**
 * Hermes Agent configuration snippet shown by the Dashboard and shipped in the
 * AgentKit. It only references loopback endpoints and never embeds secrets: the
 * API_SERVER_KEY placeholder must be filled in by the user on both sides.
 */
export const HERMES_MCP_SERVER_NAME = "minecraft_codex_companion";

export interface HermesMcpConfigOptions {
  mcpUrl: string;
  nodePath?: string;
  stdioScript?: string;
  controlUrl?: string;
}

function yamlString(value: string): string {
  // JSON strings are valid YAML double-quoted scalars, including Windows paths.
  return JSON.stringify(value);
}

export function hermesMcpConfigYaml(options: HermesMcpConfigOptions): string {
  const lines = [
    "# Merge into Hermes config.yaml (Windows native: %LOCALAPPDATA%\\hermes\\config.yaml; Linux/WSL2: ~/.hermes/config.yaml).",
    "# Keep your other mcp_servers entries. Then run `/reload mcp` or restart `hermes gateway`.",
    "mcp_servers:",
    `  ${HERMES_MCP_SERVER_NAME}:`,
    `    url: ${yamlString(options.mcpUrl)}`,
    "    timeout: 120",
    "    tools:",
    "      include: [\"mc_*\"]",
    "      prompts: false",
    "      resources: false",
  ];
  if (options.nodePath && options.stdioScript) {
    lines.push(
      "",
      "# Alternative (stdio) if your Hermes cannot reach the HTTP endpoint:",
      `#   ${HERMES_MCP_SERVER_NAME}:`,
      `#     command: ${yamlString(options.nodePath)}`,
      `#     args: [${yamlString(options.stdioScript)}]`,
      `#     env: { MC_COMPANION_URL: ${yamlString(options.controlUrl ?? "http://127.0.0.1:8765")} }`,
    );
  }
  lines.push(
    "",
    "# To let Minecraft T chat wake Hermes automatically, also add to Hermes .env and restart `hermes gateway`:",
    "#   API_SERVER_ENABLED=true",
    "#   API_SERVER_KEY=<a long random value; enter the same value in Companion's Hermes Agent profile>",
  );
  return `${lines.join("\n")}\n`;
}
