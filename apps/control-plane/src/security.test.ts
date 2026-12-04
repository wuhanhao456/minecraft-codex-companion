import { describe, expect, it } from "vitest";
import {
  assertNetworkTargetAllowed,
  redactSensitiveData,
  redactSensitiveText,
} from "./security.js";

describe("MCP security", () => {
  it("redacts secret fields, token-shaped values, and local paths", () => {
    const fakeToken = ["sk", "private-token-1234567890"].join("-");
    const fakePath = ["C:", "Users", "PlayerOne", "key.txt"].join("\\");
    const fakeBearer = ["Bearer", "abcdefghijklmnop"].join(" ");
    const redacted = redactSensitiveData({
      apiKey: "plain-secret",
      message: `token ${fakeToken} at ${fakePath}`,
      nested: { authorization: fakeBearer },
    });
    const serialized = JSON.stringify(redacted);
    expect(serialized).not.toContain("plain-secret");
    expect(serialized).not.toContain(fakeToken);
    expect(serialized).not.toContain("Users\\\\PlayerOne");
    expect(serialized).toContain("REDACTED");
    expect(redactSensitiveText(["", "home", "test-user", ".config", "key"].join("/"))).toContain("LOCAL_PATH");
  });

  it("redacts arbitrary labeled keys and Base URLs from unstructured chat text", () => {
    const redacted = redactSensitiveText(
      "api_key=arbitrary-private-value base_url=https://private.example.test/v1",
    );
    expect(redacted).not.toContain("arbitrary-private-value");
    expect(redacted).not.toContain("private.example.test");
    expect(redacted.match(/\[REDACTED_SECRET\]/gu)).toHaveLength(2);
  });

  it("redacts unlabeled provider URLs from errors and player-visible text", () => {
    expect(redactSensitiveText("upstream failed at https://private.example.test/responses"))
      .toBe("upstream failed at [REDACTED_URL]");
  });

});
