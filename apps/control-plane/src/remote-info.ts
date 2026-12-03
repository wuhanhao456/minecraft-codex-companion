#!/usr/bin/env node
/**
 * Prints what the game PC needs to connect to this control plane over the LAN:
 * the client bridge config lines, a dashboard login link and the MCP header.
 * Run it on the machine that hosts the control plane, as the same user.
 */
import {
  DEFAULT_REMOTE_PORT,
  loadOrCreateRemoteToken,
  parseRemoteListen,
  reachableHosts,
  readRemoteAccessRecord,
  remoteConnectionGuide,
} from "./remote-access.js";
import { loadOrCreateBridgeToken, resolveStateDirectory } from "./runtime-config.js";

const stateDirectory = resolveStateDirectory();
const record = await readRemoteAccessRecord(stateDirectory);
const fromEnvironment = parseRemoteListen(process.env.MC_REMOTE_LISTEN);
const host = fromEnvironment?.host ?? record?.host ?? "0.0.0.0";
const port = fromEnvironment?.port ?? record?.port ?? DEFAULT_REMOTE_PORT;
const tls = record?.tls ?? Boolean(process.env.MC_REMOTE_TLS_CERT);

if (!record && !fromEnvironment) {
  console.error(`还没有以远程模式启动过控制程序。先用 MC_REMOTE_LISTEN=on 启动；下面按默认端口 ${DEFAULT_REMOTE_PORT} 显示。\n`);
}

process.stdout.write(remoteConnectionGuide({
  hosts: reachableHosts(host),
  port,
  tls,
  bridgeToken: await loadOrCreateBridgeToken(stateDirectory),
  remoteToken: await loadOrCreateRemoteToken(stateDirectory),
}));
