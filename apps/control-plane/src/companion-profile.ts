import { mkdirSync, readFileSync, renameSync, writeFileSync } from "node:fs";
import path from "node:path";
import {
  companionProfileDraftSchema,
  companionProfileSchema,
  type CompanionProfile,
  type CompanionProfileDraft,
} from "@mc/protocol";

const FILE_NAME = "companion-profile.json";
/** The name the companion has before any AI agent chose one. */
export const DEFAULT_COMPANION_NAME = "Wayfellow";
/** Placeholder names of older versions; an install still using one is asked to pick a real name. */
const OLD_DEFAULT_NAMES = new Set(["Companion", "Codex", "Wayfellow"]);

/**
 * The one companion's identity. The connected AI agent writes it through
 * mc_set_profile; the player does not fill in a form. Older installs kept a
 * name and persona in chat-settings.json; those are imported once so an
 * existing companion keeps its name after the update.
 */
export class CompanionProfileStore {
  readonly #statePath: string | null;
  #profile: CompanionProfile;

  constructor(stateDirectory?: string) {
    this.#statePath = stateDirectory ? path.join(stateDirectory, FILE_NAME) : null;
    this.#profile = this.#load(stateDirectory) ?? {
      name: DEFAULT_COMPANION_NAME,
      persona: "",
      model: "",
      setBy: "default",
      updatedAt: new Date().toISOString(),
    };
  }

  get(): CompanionProfile {
    return { ...this.#profile };
  }

  /** True until an agent (or the player, from the Dashboard) chose the identity. */
  needsSetup(): boolean {
    return this.#profile.setBy === "default";
  }

  update(input: CompanionProfileDraft, setBy: CompanionProfile["setBy"] = "agent"): CompanionProfile {
    const draft = companionProfileDraftSchema.parse(input);
    this.#profile = companionProfileSchema.parse({
      ...this.#profile,
      ...Object.fromEntries(Object.entries(draft).filter(([, value]) => value !== undefined)),
      setBy,
      updatedAt: new Date().toISOString(),
    });
    this.#save();
    return this.get();
  }

  /** Forget the chosen identity so the next agent turn is asked to pick a new one. */
  reset(): CompanionProfile {
    this.#profile = { ...this.#profile, setBy: "default", updatedAt: new Date().toISOString() };
    this.#save();
    return this.get();
  }

  #load(stateDirectory?: string): CompanionProfile | null {
    if (!this.#statePath || !stateDirectory) return null;
    try {
      return companionProfileSchema.parse(JSON.parse(readFileSync(this.#statePath, "utf8")));
    } catch {
      // Fall through to the one-time import from the old chat settings.
    }
    try {
      const legacy = JSON.parse(readFileSync(path.join(stateDirectory, "chat-settings.json"), "utf8")) as {
        selectedCompanionName?: unknown;
        profiles?: Array<{ companionName?: unknown; persona?: { displayName?: unknown; personality?: unknown; speakingStyle?: unknown } }>;
      };
      const selected = typeof legacy.selectedCompanionName === "string" ? legacy.selectedCompanionName : "";
      const profile = legacy.profiles?.find((entry) => entry.companionName === selected) ?? legacy.profiles?.[0];
      const name = [profile?.persona?.displayName, profile?.companionName]
        .find((value): value is string => typeof value === "string" && value.trim().length > 0 && !OLD_DEFAULT_NAMES.has(value.trim()));
      if (!name) return null;
      const persona = [profile?.persona?.personality, profile?.persona?.speakingStyle]
        .filter((value): value is string => typeof value === "string" && value.trim().length > 0)
        .join("\n")
        .slice(0, 1_000);
      return companionProfileSchema.parse({
        name: name.trim().slice(0, 32),
        persona,
        model: "",
        setBy: "dashboard",
        updatedAt: new Date().toISOString(),
      });
    } catch {
      return null;
    }
  }

  #save(): void {
    if (!this.#statePath) return;
    try {
      mkdirSync(path.dirname(this.#statePath), { recursive: true });
      const temporary = `${this.#statePath}.${process.pid}.tmp`;
      writeFileSync(temporary, `${JSON.stringify(this.#profile, null, 2)}\n`, { encoding: "utf8", mode: 0o600 });
      renameSync(temporary, this.#statePath);
    } catch {
      // A read-only disk must not stop the companion; the profile stays in memory.
    }
  }
}
