#!/usr/bin/env node
// Sets the release version everywhere a release build checks it, or verifies
// that every place agrees.
//
//   node scripts/bump-version.mjs 0.1.15   # write the new version
//   node scripts/bump-version.mjs --check  # exit 1 if any file disagrees
//
// The Release workflow publishes a stable GitHub Release for tag v<version>
// once a commit with a new root package.json version lands on main.
import { readFileSync, writeFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const root = join(dirname(fileURLToPath(import.meta.url)), "..");
const SEMVER = /^\d+\.\d+\.\d+(?:-[0-9A-Za-z.-]+)?$/;

const workspacePackages = [
  "package.json",
  "packages/protocol/package.json",
  "apps/control-plane/package.json",
  "apps/dashboard/package.json",
  "apps/mineflayer-worker/package.json",
  "apps/portable-launcher/package.json",
];
// Files that carry the version as plain text; every listed pattern must match.
const textFiles = [
  { path: "agent-kit/manifest.json", patterns: [(v) => `"version": "${v}"`] },
  { path: "agent-kit/README.md", patterns: [(v) => `MinecraftCodexCompanion-AgentKit-v${v}.zip`] },
  { path: "agent-kit/README.zh-CN.md", patterns: [(v) => `MinecraftCodexCompanion-AgentKit-v${v}.zip`] },
  { path: "portable-docs/README.md", patterns: [(v) => `MinecraftCodexCompanion-AgentKit-v${v}.zip`] },
  { path: "portable-docs/README.zh-CN.md", patterns: [(v) => `MinecraftCodexCompanion-AgentKit-v${v}.zip`] },
  { path: "scripts/build-portable.ps1", patterns: [(v) => `version = '${v}'`] },
  {
    path: "apps/portable-launcher/native/AssemblyInfo.cs",
    patterns: [
      (v) => `AssemblyVersion("${assemblyVersion(v)}")`,
      (v) => `AssemblyFileVersion("${assemblyVersion(v)}")`,
    ],
  },
];

function assemblyVersion(version) {
  return `${version.split("-")[0]}.0`;
}

function read(path) {
  return readFileSync(join(root, path), "utf8");
}

function write(path, text) {
  writeFileSync(join(root, path), text);
}

function readJson(path) {
  return JSON.parse(read(path));
}

function writeJson(path, value) {
  const original = read(path);
  const eol = original.includes("\r\n") ? "\r\n" : "\n";
  write(path, JSON.stringify(value, null, 2).replace(/\n/g, eol) + eol);
}

function protocolPins(pkg) {
  return ["dependencies", "devDependencies", "peerDependencies"]
    .map((field) => pkg[field]?.["@mc/protocol"])
    .filter((pin) => pin !== undefined);
}

function check(version) {
  const problems = [];
  for (const path of workspacePackages) {
    const pkg = readJson(path);
    if (pkg.version !== version) problems.push(`${path}: version ${pkg.version}`);
    for (const pin of protocolPins(pkg)) {
      if (pin !== version) problems.push(`${path}: @mc/protocol pinned to ${pin}`);
    }
  }
  const lock = readJson("package-lock.json");
  if (lock.version !== version) problems.push(`package-lock.json: version ${lock.version}`);
  for (const path of workspacePackages) {
    const key = path === "package.json" ? "" : dirname(path);
    const entry = lock.packages?.[key];
    if (!entry) {
      problems.push(`package-lock.json: missing packages["${key}"]`);
      continue;
    }
    if (entry.version !== version) problems.push(`package-lock.json packages["${key}"]: version ${entry.version}`);
    for (const pin of protocolPins(entry)) {
      if (pin !== version) problems.push(`package-lock.json packages["${key}"]: @mc/protocol pinned to ${pin}`);
    }
  }
  for (const { path, patterns } of textFiles) {
    const text = read(path);
    for (const pattern of patterns) {
      if (!text.includes(pattern(version))) problems.push(`${path}: missing ${pattern(version)}`);
    }
  }
  return problems;
}

function bump(from, to) {
  for (const path of workspacePackages) {
    const pkg = readJson(path);
    pkg.version = to;
    for (const field of ["dependencies", "devDependencies", "peerDependencies"]) {
      if (pkg[field]?.["@mc/protocol"] !== undefined) pkg[field]["@mc/protocol"] = to;
    }
    writeJson(path, pkg);
  }
  const lock = readJson("package-lock.json");
  lock.version = to;
  for (const path of workspacePackages) {
    const entry = lock.packages[path === "package.json" ? "" : dirname(path)];
    entry.version = to;
    for (const field of ["dependencies", "devDependencies", "peerDependencies"]) {
      if (entry[field]?.["@mc/protocol"] !== undefined) entry[field]["@mc/protocol"] = to;
    }
  }
  writeJson("package-lock.json", lock);
  for (const { path, patterns } of textFiles) {
    let text = read(path);
    for (const pattern of patterns) {
      text = text.split(pattern(from)).join(pattern(to));
    }
    write(path, text);
  }
}

const arg = process.argv[2];
const current = readJson("package.json").version;
if (!arg || arg === "--help" || arg === "-h") {
  console.log("Usage: node scripts/bump-version.mjs <new-version> | --check");
  console.log(`Current version: ${current}`);
  process.exit(arg ? 0 : 1);
}
if (arg === "--check") {
  const problems = check(current);
  if (problems.length > 0) {
    console.error(`Version ${current} is not consistent:\n  ${problems.join("\n  ")}`);
    process.exit(1);
  }
  console.log(`All release files agree on version ${current}.`);
  process.exit(0);
}

const next = arg.replace(/^v/, "");
if (!SEMVER.test(next)) {
  console.error(`Not a semantic version: ${arg}`);
  process.exit(1);
}
const before = check(current);
if (before.length > 0) {
  console.error(`Fix these before bumping from ${current}:\n  ${before.join("\n  ")}`);
  process.exit(1);
}
bump(current, next);
const after = check(next);
if (after.length > 0) {
  console.error(`Bump left inconsistencies:\n  ${after.join("\n  ")}`);
  process.exit(1);
}
console.log(`Version ${current} -> ${next}. Commit and merge to main to publish release v${next}.`);
