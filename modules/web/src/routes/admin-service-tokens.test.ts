import { describe, expect, test } from "bun:test";

import {
  canManageServiceTokens,
  confirmsStackScope,
  expiryState,
  serviceAccountStatus,
  serviceTokenShortId,
} from "@/routes/admin-service-tokens";

const active = {
  tokenRevokedAt: null,
  accountDeactivatedAt: null,
  tokenExpiresAt: "2026-10-01T00:00:00Z",
};

describe("service token lifecycle", () => {
  test("site admins and owners can manage while ordinary members cannot", () => {
    expect(canManageServiceTokens({ siteAdmin: true, organizations: [] })).toBe(true);
    expect(canManageServiceTokens({
      siteAdmin: false,
      organizations: [{ name: "acme", displayName: "Acme", role: "owner" }],
    })).toBe(true);
    expect(canManageServiceTokens({
      siteAdmin: false,
      organizations: [{ name: "acme", displayName: "Acme", role: "member" }],
    })).toBe(false);
  });

  test("revocation takes precedence over expiry", () => {
    expect(serviceAccountStatus({
      ...active,
      tokenRevokedAt: "2026-07-01T00:00:00Z",
      tokenExpiresAt: "2026-06-01T00:00:00Z",
    }, Date.parse("2026-07-21T00:00:00Z"))).toBe("revoked");
  });

  test("expired and active credentials are distinguished at the current instant", () => {
    const now = Date.parse("2026-07-21T00:00:00Z");
    expect(serviceAccountStatus({ ...active, tokenExpiresAt: "2026-07-21T00:00:00Z" }, now)).toBe("expired");
    expect(serviceAccountStatus({ ...active, tokenExpiresAt: "2026-07-21T00:00:01Z" }, now)).toBe("active");
  });

  test("seven-day warning boundary is inclusive", () => {
    const now = Date.parse("2026-07-21T00:00:00Z");
    expect(expiryState("2026-07-28T00:00:00Z", now)).toBe("expiring");
    expect(expiryState("2026-07-28T00:00:01Z", now)).toBe("healthy");
  });

  test("same-name rotation can be distinguished by stable credential id", () => {
    expect(serviceTokenShortId("7f000001-aaaa-bbbb-cccc-1234567890ab")).toBe("567890ab");
    expect(serviceTokenShortId("7f000001-aaaa-bbbb-cccc-1234567891ab")).toBe("567891ab");
  });

  test("a created token confirms a limit only when it echoes exactly that scope", () => {
    const requested = { stackScope: "except" as const, stackPatterns: ["prod", "*-prod", "prod"] };
    expect(confirmsStackScope(requested, { stackScope: "except", stackPatterns: ["prod", "*-prod"] })).toBe(true);
    expect(confirmsStackScope(requested, {})).toBe(false);
    expect(confirmsStackScope(requested, { stackScope: "all", stackPatterns: [] })).toBe(false);
    expect(confirmsStackScope(requested, { stackScope: "only", stackPatterns: ["prod", "*-prod"] })).toBe(false);
    expect(confirmsStackScope(requested, { stackScope: "except", stackPatterns: ["prod"] })).toBe(false);
    expect(confirmsStackScope(requested, { stackScope: "except" })).toBe(false);
    expect(confirmsStackScope({ stackScope: "all", stackPatterns: [] }, {})).toBe(true);
  });
});
