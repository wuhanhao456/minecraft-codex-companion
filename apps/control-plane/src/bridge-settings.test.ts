import type { CompanionProfile, WakeSettings, WakeSettingsDraft } from "@mc/protocol";
import { describe, expect, it, vi } from "vitest";
import { applyBridgeSettings, describeBridgeSettings, type BridgeSettingsDependencies } from "./bridge-settings.js";

function dependencies(overrides: { needsSetup?: boolean; url?: string; failWake?: boolean } = {}) {
  const profile: CompanionProfile = {
    name: "Pip",
    persona: "爱整理箱子的向导",
    model: "fox.json",
    setBy: overrides.needsSetup ? "default" : "agent",
    updatedAt: new Date(0).toISOString(),
  };
  let wake: WakeSettings = {
    enabled: false,
    url: overrides.url ?? "http://127.0.0.1:8642/v1",
    model: "",
    hasApiKey: false,
    updatedAt: new Date(0).toISOString(),
  };
  const resetProfile = vi.fn();
  const updateWake = vi.fn(async (input: WakeSettingsDraft) => {
    if (overrides.failWake) throw new Error("唤醒地址无效");
    wake = { ...wake, ...(input.enabled === undefined ? {} : { enabled: input.enabled }) };
    return wake;
  });
  const deps: BridgeSettingsDependencies = {
    profile: () => profile,
    needsSetup: () => overrides.needsSetup ?? false,
    resetProfile,
    wake: () => wake,
    updateWake,
  };
  return { deps, resetProfile, updateWake };
}

function fieldOf(descriptor: ReturnType<typeof describeBridgeSettings>, key: string) {
  return descriptor.sections.flatMap((section) => section.fields).find((field) => field.key === key);
}

describe("bridge settings", () => {
  it("shows the AI-chosen profile read-only and the wake switch", () => {
    const descriptor = describeBridgeSettings(dependencies().deps);
    expect(fieldOf(descriptor, "profile.name")).toMatchObject({ value: "Pip", readOnly: true });
    expect(fieldOf(descriptor, "profile.model")).toMatchObject({ value: "fox.json", readOnly: true });
    expect(fieldOf(descriptor, "wake.enabled")).toMatchObject({ type: "bool", value: false });
    expect(fieldOf(descriptor, "wake.enabled")?.readOnly).toBeUndefined();
  });

  it("waits for the AI to pick a name before showing one", () => {
    const descriptor = describeBridgeSettings(dependencies({ needsSetup: true }).deps);
    expect(fieldOf(descriptor, "profile.name")?.value).toContain("AI");
  });

  it("locks the wake switch until an address is filled in", () => {
    const descriptor = describeBridgeSettings(dependencies({ url: "" }).deps);
    expect(fieldOf(descriptor, "wake.enabled")).toMatchObject({ readOnly: true });
  });

  it("toggles wake, resets the profile and refuses AI-owned fields", async () => {
    const { deps, resetProfile, updateWake } = dependencies();
    const result = await applyBridgeSettings(deps, {
      "wake.enabled": true,
      "profile.askAgain": true,
      "profile.name": "Bob",
      "unknown.key": 1,
    });
    expect(updateWake).toHaveBeenCalledWith({ enabled: true });
    expect(resetProfile).toHaveBeenCalledOnce();
    expect(fieldOf(result.descriptor, "wake.enabled")?.value).toBe(true);
    expect(Object.keys(result.errors).sort()).toEqual(["profile.name", "unknown.key"]);
  });

  it("reports wake errors and bad values per field", async () => {
    const failing = dependencies({ failWake: true });
    expect((await applyBridgeSettings(failing.deps, { "wake.enabled": true })).errors["wake.enabled"]).toContain("无效");
    expect((await applyBridgeSettings(dependencies().deps, { "wake.enabled": "yes" })).errors["wake.enabled"]).toBeDefined();
  });
});
