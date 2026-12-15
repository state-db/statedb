import { describe, expect, test } from "bun:test";

import type { ApiToken } from "@/lib/api";
import { expirationState, tokenNames } from "@/routes/account-tokens";

describe("personal token one-time display", () => {
  test("marks tokens with less than two hours left as expiring", () => {
    const now = Date.parse("2026-07-19T12:00:00Z");
    expect(expirationState("2026-07-19T13:59:59Z", now)).toBe("expiring");
    expect(expirationState("2026-07-19T14:00:00Z", now)).toBe("active");
    expect(expirationState("2026-07-19T11:59:59Z", now)).toBe("expired");
  });
});

describe("token names", () => {
  test("always appends the id tail so duplicate and prefix descriptions stay distinct", () => {
    const token = (id: string, description: string): ApiToken => ({
      id,
      description,
      kind: "oidc",
      createdAt: "2026-07-19T12:00:00Z",
      expiresAt: "2026-07-20T12:00:00Z",
      lastUsedAt: null,
    });
    const names = tokenNames([
      token("7f000001-a268-1188-81a2-6871cf8b0000", "CLI token"),
      token("7f000001-a268-1188-81a2-6871d4e90001", "CLI token"),
      token("7f000001-a268-1188-81a2-6871eb840002", "deploy"),
      token("7f000001-a268-1188-81a2-6871eb840003", "deploy prod"),
    ]);
    expect(names.get("7f000001-a268-1188-81a2-6871cf8b0000")).toBe("CLI token #cf8b0000");
    expect(names.get("7f000001-a268-1188-81a2-6871d4e90001")).toBe("CLI token #d4e90001");
    expect(names.get("7f000001-a268-1188-81a2-6871eb840002")).toBe("deploy #eb840002");
    expect(names.get("7f000001-a268-1188-81a2-6871eb840003")).toBe("deploy prod #eb840003");
  });
});
