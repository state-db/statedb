import { describe, expect, test } from "bun:test";

import type { AuditEventsPage } from "@/lib/api";
import {
  accessDetailSummary,
  actorLabel,
  auditOrganizations,
  canReadAuditLog,
  credentialLabel,
  detailSummary,
  itemLabel,
  loadPage,
  requestLabel,
  since,
} from "@/routes/audit-log";

const OWNER = {
  siteAdmin: false,
  organizations: [
    { name: "north", displayName: "North", role: "owner" as const },
    { name: "east", displayName: "East", role: "member" as const },
  ],
};

function page(nextCursor: string | null): AuditEventsPage {
  return { events: [], nextCursor, total: 150, pageSize: 50 };
}

describe("audit log", () => {
  test("owners audit only the organizations they own; site administrators audit every one", () => {
    expect(auditOrganizations(OWNER)).toEqual(["north"]);
    expect(canReadAuditLog(OWNER, "north")).toBe(true);
    expect(canReadAuditLog(OWNER, "east")).toBe(false);
    expect(canReadAuditLog(OWNER)).toBe(true);
    expect(canReadAuditLog({ ...OWNER, organizations: [OWNER.organizations[1]] })).toBe(false);
    expect(canReadAuditLog({ siteAdmin: true, organizations: [] }, "anywhere")).toBe(true);
  });

  test("loads one page and remembers the cursor of the next", async () => {
    const cursors = new Map<number, string | null>([[1, null]]);
    const loaded: (string | null)[] = [];
    const load = (cursor: string | null) => {
      loaded.push(cursor);
      return Promise.resolve(page(cursor === null ? "c2" : null));
    };

    await loadPage(1, cursors, load);
    await loadPage(2, cursors, load);
    expect(loaded).toEqual([null, "c2"]);
    expect([...cursors.entries()]).toEqual([[1, null], [2, "c2"]]);
  });

  test("labels actors, details, and periods", () => {
    expect(actorLabel({ actorName: "dev@example.test", actorCredential: "oidc_cli_token" })).toBe("dev@example.test");
    expect(actorLabel({ actorName: null, actorCredential: "break_glass" })).toBe("break-glass");
    expect(actorLabel({ actorName: null, actorCredential: null })).toBe("unknown");
    expect(detailSummary({ force: true, from: "app/dev", serial: 3 })).toBe("force=true from=app/dev serial=3");
    expect(accessDetailSummary({ outputs: ["password", "token"], stateVersions: [4] })).toBe(
      "outputs=password, token stateVersions=4",
    );
    expect(accessDetailSummary({ outputs: ["a", "b"], via: ["api"], more: { outputs: 1200 } })).toBe(
      "outputs=a, b and 1,200 more via=api",
    );
    expect(credentialLabel("oidc_cli_token")).toBe("CLI token");
    expect(credentialLabel("future_kind")).toBe("future_kind");
    expect(requestLabel(1)).toBe("1 request");
    expect(requestLabel(1200)).toBe("1,200 requests");
    expect(itemLabel({ action: "secrets.decrypt", itemCount: 1 })).toBe("1 secret");
    expect(itemLabel({ action: "output.read_sensitive", itemCount: 3 })).toBe("3 outputs");
    expect(since("all")).toBeUndefined();
    expect(since("1d", Date.parse("2026-06-02T00:00:00Z"))).toBe("2026-06-01T00:00:00.000Z");
  });
});
