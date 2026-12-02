import { spawn } from "node:child_process";
import { createCipheriv, createDecipheriv, randomBytes } from "node:crypto";
import { existsSync } from "node:fs";
import { chmod, mkdir, readFile, writeFile } from "node:fs/promises";
import path from "node:path";

export interface SecretProtector {
  protect(value: string): Promise<string>;
  unprotect(value: string): Promise<string>;
}

function defaultHelperPath(): string {
  const configured = process.env.MC_COMPANION_SECRET_HELPER?.trim();
  if (configured) return path.resolve(configured);
  return path.join(path.dirname(process.execPath), "MinecraftCodexSecret.exe");
}

async function runHelper(helperPath: string, operation: "protect" | "unprotect", input: string): Promise<string> {
  if (process.platform !== "win32") {
    throw new Error("Windows DPAPI secret storage is only available on Windows");
  }
  if (!existsSync(helperPath)) {
    throw new Error(`The local DPAPI helper is missing: ${helperPath}`);
  }

  return new Promise<string>((resolve, reject) => {
    const child = spawn(helperPath, [operation], {
      windowsHide: true,
      shell: false,
      stdio: ["pipe", "pipe", "pipe"],
    });
    let stdout = "";
    let stderr = "";
    let settled = false;
    let timer: NodeJS.Timeout;
    const finish = (error?: Error, value?: string) => {
      if (settled) return;
      settled = true;
      clearTimeout(timer);
      if (error) reject(error);
      else resolve(value ?? "");
    };
    timer = setTimeout(() => {
      child.kill();
      finish(new Error("DPAPI operation timed out"));
    }, 10_000);

    child.stdout.setEncoding("utf8");
    child.stderr.setEncoding("utf8");
    child.stdout.on("data", (chunk: string) => {
      if (stdout.length < 128 * 1024) stdout += chunk;
    });
    child.stderr.on("data", (chunk: string) => {
      if (stderr.length < 16 * 1024) stderr += chunk;
    });
    child.once("error", (error) => finish(error));
    child.once("close", (code) => {
      const output = stdout.trim();
      if (code === 0 && output) finish(undefined, output);
      else finish(new Error(`DPAPI operation failed${stderr.trim() ? `: ${stderr.trim()}` : ""}`));
    });
    child.stdin.end(input, "utf8");
  });
}

export class WindowsDpapiSecretProtector implements SecretProtector {
  readonly #helperPath: string;

  constructor(options: { helperPath?: string } = {}) {
    this.#helperPath = path.resolve(options.helperPath ?? defaultHelperPath());
  }

  async protect(value: string): Promise<string> {
    const encoded = Buffer.from(value, "utf8").toString("base64");
    const cipher = await runHelper(this.#helperPath, "protect", encoded);
    return `dpapi:v1:${cipher}`;
  }

  async unprotect(value: string): Promise<string> {
    const prefix = "dpapi:v1:";
    if (!value.startsWith(prefix)) throw new Error("Unsupported secret payload");
    const encoded = await runHelper(this.#helperPath, "unprotect", value.slice(prefix.length));
    return Buffer.from(encoded, "base64").toString("utf8");
  }
}

const LOCAL_KEY_PREFIX = "local-aes:v1:";
const LOCAL_KEY_FILE = "secret-key.bin";

/**
 * Linux/macOS secret storage. Windows uses DPAPI; elsewhere there is no
 * always-available OS keyring (a headless Ubuntu server has no Secret
 * Service), so API keys are encrypted with AES-256-GCM under a random key kept
 * in the state directory with owner-only permissions, the same protection the
 * bridge token already has. Anyone who can read the state directory as this
 * user can read the keys.
 */
export class LocalFileSecretProtector implements SecretProtector {
  readonly #keyPath: string;
  #key: Promise<Buffer> | null = null;

  constructor(options: { stateDirectory: string }) {
    this.#keyPath = path.join(options.stateDirectory, LOCAL_KEY_FILE);
  }

  async protect(value: string): Promise<string> {
    const key = await this.#loadKey();
    const iv = randomBytes(12);
    const cipher = createCipheriv("aes-256-gcm", key, iv);
    const encrypted = Buffer.concat([cipher.update(value, "utf8"), cipher.final()]);
    const payload = Buffer.concat([iv, cipher.getAuthTag(), encrypted]);
    return `${LOCAL_KEY_PREFIX}${payload.toString("base64")}`;
  }

  async unprotect(value: string): Promise<string> {
    if (!value.startsWith(LOCAL_KEY_PREFIX)) throw new Error("Unsupported secret payload");
    const payload = Buffer.from(value.slice(LOCAL_KEY_PREFIX.length), "base64");
    if (payload.length < 28) throw new Error("Unsupported secret payload");
    const key = await this.#loadKey();
    const decipher = createDecipheriv("aes-256-gcm", key, payload.subarray(0, 12));
    decipher.setAuthTag(payload.subarray(12, 28));
    return Buffer.concat([decipher.update(payload.subarray(28)), decipher.final()]).toString("utf8");
  }

  #loadKey(): Promise<Buffer> {
    this.#key ??= this.#readOrCreateKey().catch((caught: unknown) => {
      this.#key = null;
      throw caught;
    });
    return this.#key;
  }

  async #readOrCreateKey(): Promise<Buffer> {
    try {
      const existing = await readFile(this.#keyPath);
      if (existing.length === 32) return existing;
      throw new Error(`The local secret key is damaged: ${this.#keyPath}`);
    } catch (caught) {
      const code = caught instanceof Error && "code" in caught ? (caught as NodeJS.ErrnoException).code : undefined;
      if (code !== "ENOENT") throw caught;
    }
    const key = randomBytes(32);
    await mkdir(path.dirname(this.#keyPath), { recursive: true });
    try {
      await writeFile(this.#keyPath, key, { mode: 0o600, flag: "wx" });
    } catch (caught) {
      const code = caught instanceof Error && "code" in caught ? (caught as NodeJS.ErrnoException).code : undefined;
      if (code === "EEXIST") return this.#readOrCreateKey();
      throw caught;
    }
    await chmod(this.#keyPath, 0o600);
    return key;
  }
}

/** DPAPI on Windows, an owner-only local key file everywhere else. */
export function createPlatformSecretProtector(options: { stateDirectory: string; platform?: NodeJS.Platform }): SecretProtector {
  return (options.platform ?? process.platform) === "win32"
    ? new WindowsDpapiSecretProtector()
    : new LocalFileSecretProtector({ stateDirectory: options.stateDirectory });
}
