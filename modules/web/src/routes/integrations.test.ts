import { describe, expect, test } from "bun:test";
import { canManageIntegrations, canManageOrg, connectionNotice } from "@/routes/integrations";

const owner = { siteAdmin: false, organizations: [{ name: "acme", displayName: "Acme", role: "owner" as const }] };

describe("GitHub setup authority", () => {
  test("restores only an organization the user can manage", () => {
    expect(canManageIntegrations(owner)).toBe(true);
    expect(canManageOrg(owner, "acme")).toBe(true);
    expect(canManageOrg(owner, "other-org")).toBe(false);
    expect(canManageOrg(owner, null)).toBe(false);
  });

  test("members cannot connect or disconnect", () => {
    const member = { siteAdmin: false, organizations: [{ name: "acme", displayName: "Acme", role: "member" as const }] };
    expect(canManageIntegrations(member)).toBe(false);
    expect(canManageOrg(member, "acme")).toBe(false);
  });

  test("site administrators can manage selected organizations", () => {
    expect(canManageOrg({ siteAdmin: true, organizations: [] }, "acme")).toBe(true);
  });
});

describe("GitHub callback feedback", () => {
  test("does not turn an arbitrary installation id into a success message", () => {
    expect(connectionNotice("9876")).toBeNull();

    const connected = connectionNotice("connected");
    expect(connected?.tone).toBe("info");
    expect(connected?.message).toContain("GitHub connected");

    const verificationFailed = connectionNotice("verification-failed");
    expect(verificationFailed?.tone).toBe("destructive");
    expect(verificationFailed?.message).toContain("Could not verify");

    const denied = connectionNotice("denied");
    expect(denied?.tone).toBe("warning");
    expect(denied?.message).toContain("Nothing was connected");

    const pending = connectionNotice("installation-pending");
    expect(pending?.tone).toBe("warning");
    expect(pending?.message).toContain("approval");

    const restart = connectionNotice("restart");
    expect(restart?.tone).toBe("warning");
    expect(restart?.message).toContain("changed during setup");
  });
});
