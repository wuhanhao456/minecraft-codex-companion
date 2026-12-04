import { createCipheriv, createDecipheriv, randomBytes } from "node:crypto";
import { chmod, mkdir, readFile, writeFile } from "node:fs/promises";
import path from "node:path";

export interface SecretProtector {
  protect(value: string): Promise<string>;
  unprotect(value: string): Promise<string>;
}

const LOCAL_KEY_FILE = "secret-key.bin";
const LOCAL_KEY_PREFIX = "local-aes:v1:";

/**
 * Secret storage on every platform. There is no always-available OS keyring
 * (a headless Ubuntu server has no Secret Service), so API keys are encrypted with AES-256-GCM under a random key kept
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

/** An owner-only local key file in the state directory, on every platform. */
export function createPlatformSecretProtector(options: { stateDirectory: string }): SecretProtector {
  return new LocalFileSecretProtector({ stateDirectory: options.stateDirectory });
}
