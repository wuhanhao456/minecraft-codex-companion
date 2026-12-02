import { mkdtemp, readFile, rm, stat, writeFile } from "node:fs/promises";
import os from "node:os";
import path from "node:path";
import { afterEach, describe, expect, it } from "vitest";
import {
  LocalFileSecretProtector,
  WindowsDpapiSecretProtector,
  createPlatformSecretProtector,
} from "./secret-protector.js";

const directories: string[] = [];

async function stateDirectory(): Promise<string> {
  const directory = await mkdtemp(path.join(os.tmpdir(), "mc-secret-"));
  directories.push(directory);
  return directory;
}

afterEach(async () => {
  await Promise.all(directories.splice(0).map((directory) => rm(directory, { recursive: true, force: true })));
});

describe("LocalFileSecretProtector", () => {
  it("round-trips a secret without storing it in plain text", async () => {
    const directory = await stateDirectory();
    const protector = new LocalFileSecretProtector({ stateDirectory: directory });

    const sealed = await protector.protect("sk-test-secret-value");

    expect(sealed).toMatch(/^local-aes:v1:/u);
    expect(sealed).not.toContain("sk-test-secret-value");
    expect(await protector.unprotect(sealed)).toBe("sk-test-secret-value");
    expect(await new LocalFileSecretProtector({ stateDirectory: directory }).unprotect(sealed)).toBe("sk-test-secret-value");
  });

  it.skipIf(process.platform === "win32")("keeps the key file readable only by its owner", async () => {
    const directory = await stateDirectory();
    await new LocalFileSecretProtector({ stateDirectory: directory }).protect("value");

    const info = await stat(path.join(directory, "secret-key.bin"));
    expect(info.mode & 0o777).toBe(0o600);
    expect((await readFile(path.join(directory, "secret-key.bin"))).length).toBe(32);
  });

  it("rejects payloads sealed under another key or tampered with", async () => {
    const sealed = await new LocalFileSecretProtector({ stateDirectory: await stateDirectory() }).protect("value");
    const other = new LocalFileSecretProtector({ stateDirectory: await stateDirectory() });

    await expect(other.unprotect(sealed)).rejects.toThrow();
    await expect(other.unprotect("dpapi:v1:abc")).rejects.toThrow("Unsupported secret payload");
  });

  it("refuses a damaged key file instead of silently replacing it", async () => {
    const directory = await stateDirectory();
    await writeFile(path.join(directory, "secret-key.bin"), "short");

    await expect(new LocalFileSecretProtector({ stateDirectory: directory }).protect("value")).rejects.toThrow("damaged");
  });
});

describe("createPlatformSecretProtector", () => {
  it("uses DPAPI on Windows and the local key file elsewhere", () => {
    expect(createPlatformSecretProtector({ stateDirectory: "state", platform: "win32" })).toBeInstanceOf(WindowsDpapiSecretProtector);
    expect(createPlatformSecretProtector({ stateDirectory: "state", platform: "linux" })).toBeInstanceOf(LocalFileSecretProtector);
  });
});
