import { afterEach, describe, expect, mock, spyOn, test } from "bun:test";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { cleanup, render, screen, waitFor } from "@testing-library/react";
import { createAgent } from "@ui-sdk/react/agent";
import { toast } from "@ui-sdk/react/toast";

import {
  api,
  type AuditEvent,
  type AuditEventsPage,
  type AuditFilters,
  type CurrentUser,
  type DataAccessPage,
  type DataAccessRow,
} from "@/lib/api";
import { AuditLogPage } from "@/routes/audit-log";
import { createTestRouter } from "@/test/dom";

const agent = createAgent({ allow: () => true });

afterEach(() => {
  cleanup();
  mock.restore();
  toast.dismiss();
});

const OWNER: CurrentUser = {
  id: "owner",
  iss: "https://issuer.test",
  sub: "owner",
  email: "owner@example.test",
  name: "Owner",
  siteAdmin: false,
  organizations: [
    { name: "north", displayName: "North", role: "owner" },
    { name: "south", displayName: "South", role: "owner" },
    { name: "east", displayName: "East", role: "member" },
  ],
};

const ADMIN: CurrentUser = { ...OWNER, id: "admin", siteAdmin: true, organizations: [] };

function event(id: string, overrides: Partial<AuditEvent> = {}): AuditEvent {
  return {
    id,
    createdAt: "2026-06-01T10:00:00Z",
    org: "north",
    action: "state.export",
    outcome: "succeeded",
    actorUserId: "user-1",
    actorName: "dev@example.test",
    actorTokenId: "token-1",
    actorCredential: "oidc_cli_token",
    targetKind: "stack",
    targetId: "stack-1",
    targetName: "app/dev",
    clientIp: "203.0.113.7",
    userAgent: "pulumi-cli/1 (3.259.0; darwin; cmd=stack-export)",
    detail: { via: "api" },
    ...overrides,
  };
}

function row(id: string, overrides: Partial<DataAccessRow> = {}): DataAccessRow {
  return {
    id,
    bucketStart: "2026-06-01T10:00:00Z",
    firstSeenAt: "2026-06-01T10:00:00Z",
    lastSeenAt: "2026-06-01T10:12:00Z",
    org: "north",
    action: "secrets.decrypt",
    actorUserId: "user-1",
    actorName: "ci@example.test",
    actorTokenId: "token-1",
    actorCredential: "service_account_token",
    targetKind: "stack",
    targetId: "stack-1",
    targetName: "app/dev",
    requestCount: 14,
    itemCount: 42,
    clientIps: ["203.0.113.7", "203.0.113.8", "203.0.113.9"],
    lastUserAgent: "pulumi-cli/1 (3.259.0; linux; cmd=up)",
    detail: {},
    ...overrides,
  };
}

function accessPage(rows: DataAccessRow[], nextCursor: string | null = null): DataAccessPage {
  return { rows, nextCursor, total: rows.length, pageSize: 50 };
}

function page(events: AuditEvent[], nextCursor: string | null, total = events.length): AuditEventsPage {
  return { events, nextCursor, total, pageSize: 50 };
}

function renderPage(user: CurrentUser, search: { org?: string; targetId?: string; target?: string } = {}, selectedOrg: string | null = null) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const { router, Provider } = createTestRouter(
    () => (
      <QueryClientProvider client={client}>
        <AuditLogPage user={user} selectedOrg={selectedOrg} search={search} />
      </QueryClientProvider>
    ),
    "/console/admin/audit",
  );
  render(<Provider />);
  return { router };
}

function namedControls() {
  const entries = agent
    .snapshot()
    .filter((entry) => !entry.offPage && entry.component !== "more" && entry.component !== "closed");
  for (const entry of entries) {
    expect(entry.label, `${entry.component} ${entry.ref} has no name`).toBeTruthy();
  }
  return entries.map((entry) => entry.label);
}

describe("Audit log page", () => {
  test("names every control and shows the owner's selected organization", async () => {
    const list = spyOn(api.orgs, "audit").mockResolvedValue(
      page([event("e1"), event("e2", { action: "lock.force_unlock", outcome: "denied", actorName: null, actorCredential: "break_glass", detail: { lockId: "l1" } })], null),
    );
    renderPage(OWNER, {}, "south");
    await screen.findByRole("table", { name: "Audit events" });

    expect(list).toHaveBeenCalledWith("south", expect.objectContaining({ action: undefined }), null);
    expect(screen.getByText("denied")).toBeTruthy();
    expect(screen.getByText("break-glass")).toBeTruthy();
    expect(screen.getByText("Break-glass")).toBeTruthy();
    expect(screen.getByText("CLI token")).toBeTruthy();
    expect(screen.getByText("via=api")).toBeTruthy();
    expect(screen.getByText("lockId=l1")).toBeTruthy();

    const labels = namedControls();
    for (const label of [
      "Audit log sections",
      "Choose organization",
      "Filter by action",
      "Filter by credential",
      "Choose period",
      "Search actors",
      "Search targets",
    ]) {
      expect(labels, `${label} is missing from the snapshot`).toContain(label);
    }
    expect(new Set(labels).size, "control names are unique").toBe(labels.length);
  });

  test("sends each filter to the server and starts again from the first page", async () => {
    const calls: { filters: AuditFilters; cursor: string | null }[] = [];
    spyOn(api.orgs, "audit").mockImplementation((_org: string, filters: AuditFilters, cursor: string | null) => {
      calls.push({ filters, cursor });
      return Promise.resolve(page([event(cursor ?? "first")], cursor ? null : "c2", 60));
    });
    renderPage(OWNER, { org: "north" });
    await screen.findByRole("table", { name: "Audit events" });
    const stepped = await agent.act({ steps: [{ ref: "Next events page", action: "press" }] });
    expect(stepped.ok, stepped.error?.message).toBe(true);
    await waitFor(() => expect(calls[calls.length - 1]?.cursor).toBe("c2"));

    const filtered = await agent.act({
      steps: [
        { ref: "Filter by action", action: "setValue", args: ["token.create"] },
        { ref: "Filter by credential", action: "setValue", args: ["break_glass"] },
        { ref: "Search actors", action: "setValue", args: ["dev@"] },
        { ref: "Choose period", action: "setValue", args: ["7d"] },
      ],
    });
    expect(filtered.ok, filtered.error?.message).toBe(true);
    await waitFor(() => expect(calls[calls.length - 1]?.filters.from).toBeDefined());
    const last = calls[calls.length - 1];
    expect(last?.filters).toMatchObject({ action: "token.create", actor: "dev@", credential: "break_glass" });
    expect(last?.cursor).toBeNull();
    expect(screen.getByText("Showing 1–50 of 60 events")).toBeTruthy();
  });

  test("steps between pages with one request each", async () => {
    const list = spyOn(api.orgs, "audit").mockImplementation((_org: string, _filters: AuditFilters, cursor: string | null) => {
      const next = cursor === null ? "c2" : cursor === "c2" ? "c3" : null;
      return Promise.resolve(page([event(`after-${cursor ?? "start"}`)], next, 120));
    });
    renderPage(OWNER, { org: "north" });
    await screen.findByRole("table", { name: "Audit events" });
    expect(screen.getByText("Showing 1–50 of 120 events")).toBeTruthy();
    expect(screen.queryByRole("button", { name: "Jump to events page" })).toBeNull();

    for (const ref of ["Next events page", "Next events page", "Previous events page"]) {
      const stepped = await agent.act({ steps: [{ ref, action: "press" }] });
      expect(stepped.ok, stepped.error?.message).toBe(true);
      await screen.findByText(/Showing/);
    }
    await waitFor(() => expect(list.mock.calls.map((call) => call[2])).toEqual([null, "c2", "c3", "c2"]));
  });

  test("ignores a second step while the next page loads", async () => {
    let release: (value: ReturnType<typeof page>) => void = () => {};
    const list = spyOn(api.orgs, "audit").mockImplementation((_org: string, _filters: AuditFilters, cursor: string | null) =>
      cursor === null
        ? Promise.resolve(page([event("first")], "c2", 120))
        : new Promise((resolve) => {
            release = resolve;
          }),
    );
    renderPage(OWNER, { org: "north" });
    await screen.findByRole("table", { name: "Audit events" });

    await agent.act({ steps: [{ ref: "Next events page", action: "press" }] });
    await agent.act({ steps: [{ ref: "Next events page", action: "press" }] });
    release(page([event("second")], "c3", 120));
    await screen.findByText("Showing 51–100 of 120 events");
    expect(list.mock.calls.map((call) => call[2])).toEqual([null, "c2"]);
  });

  test("reads every organization for a site administrator", async () => {
    spyOn(api.admin.orgs, "list").mockResolvedValue([
      { id: "1", name: "north", displayName: "North", members: 1, stacks: 2, createdAt: "2026-01-01T00:00:00Z" },
    ]);
    const site = spyOn(api.admin, "audit").mockResolvedValue(
      page([event("e1", { org: null, action: "auth.break_glass_login", targetKind: "site", targetName: "statedb" })], null),
    );
    renderPage(ADMIN);
    await screen.findByRole("table", { name: "Audit events" });

    expect(site).toHaveBeenCalledWith(expect.objectContaining({ targetId: undefined }), null);
    expect(screen.getByText("auth.break_glass_login")).toBeTruthy();
  });

  test("narrows to one target from a stack page", async () => {
    const list = spyOn(api.orgs, "audit").mockResolvedValue(page([event("e1")], null));
    renderPage(OWNER, { org: "north", targetId: "stack-1", target: "app/dev" });
    await screen.findByRole("table", { name: "Audit events" });

    expect(list).toHaveBeenCalledWith("north", expect.objectContaining({ targetId: "stack-1" }), null);
    expect(screen.getByText("app/dev", { selector: "span.font-medium" })).toBeTruthy();
    const link = screen.getByRole("link", { name: "Show every target" });
    expect(link.getAttribute("href")).toBe("/console/admin/audit?org=north");
    expect(namedControls()).not.toContain("Search targets");
  });
  test("shows rolled-up state and secret reads on their own tab", async () => {
    spyOn(api.orgs, "audit").mockResolvedValue(page([event("e1")], null));
    const access = spyOn(api.orgs, "auditAccess").mockResolvedValue(
      accessPage([
        row("r1"),
        row("r2", { action: "state.export", itemCount: 0, requestCount: 1, clientIps: [], actorCredential: "console_session", detail: { via: ["console"], versions: [7] } }),
        row("r3", {
          action: "output.read_sensitive",
          itemCount: 19,
          requestCount: 19,
          clientIps: ["203.0.113.10"],
          actorCredential: "oidc_cli_token",
          detail: { outputs: Array.from({ length: 16 }, (_, i) => `out-${i}`), stateVersions: [4], more: { outputs: 3 } },
        }),
      ]),
    );
    renderPage(OWNER, { org: "north" });
    await screen.findByRole("table", { name: "Audit events" });
    expect(access).not.toHaveBeenCalled();

    const opened = await agent.act({ steps: [{ ref: "Audit log sections", action: "select", args: ["State & secret access"] }] });
    expect(opened.ok, opened.error?.message).toBe(true);
    await screen.findByRole("table", { name: "State and secret reads" });
    expect(access).toHaveBeenCalledWith("north", expect.objectContaining({ action: undefined }), null);

    expect(screen.getByText("14 requests")).toBeTruthy();
    expect(screen.getByText("42 secrets")).toBeTruthy();
    expect(screen.getByText("1 request")).toBeTruthy();
    expect(screen.getByText("203.0.113.8")).toBeTruthy();
    expect(screen.queryByText("203.0.113.9")).toBeNull();
    expect(screen.getByText("+1 more")).toBeTruthy();
    expect(screen.getByText("Service token")).toBeTruthy();
    expect(screen.getByText("Console")).toBeTruthy();
    expect(screen.getByText("via=console versions=7")).toBeTruthy();
    expect(screen.getByText(/^outputs=out-0, out-1, .*out-15 and 3 more stateVersions=4$/)).toBeTruthy();

    const labels = namedControls();
    expect(new Set(labels).size, "control names are unique").toBe(labels.length);

    const filtered = await agent.act({
      steps: [
        { ref: "Filter by action", action: "setValue", args: ["secrets.decrypt"] },
        { ref: "Filter by credential", action: "setValue", args: ["service_account_token"] },
      ],
    });
    expect(filtered.ok, filtered.error?.message).toBe(true);
    await waitFor(() =>
      expect(access).toHaveBeenLastCalledWith(
        "north",
        expect.objectContaining({ action: "secrets.decrypt", credential: "service_account_token" }),
        null,
      ),
    );
  });

  test("keeps a stack's target filter on both tabs", async () => {
    const events = spyOn(api.orgs, "audit").mockResolvedValue(page([event("e1")], null));
    const access = spyOn(api.orgs, "auditAccess").mockResolvedValue(accessPage([row("r1")]));
    renderPage(OWNER, { org: "north", targetId: "stack-1", target: "app/dev" });
    await screen.findByRole("table", { name: "Audit events" });
    expect(events).toHaveBeenCalledWith("north", expect.objectContaining({ targetId: "stack-1" }), null);

    const opened = await agent.act({ steps: [{ ref: "Audit log sections", action: "select", args: ["State & secret access"] }] });
    expect(opened.ok, opened.error?.message).toBe(true);
    await screen.findByRole("table", { name: "State and secret reads" });
    expect(access).toHaveBeenCalledWith("north", expect.objectContaining({ targetId: "stack-1" }), null);
    expect(screen.getByText("app/dev", { selector: "span.font-medium" })).toBeTruthy();
  });

  test("wraps long details instead of widening the table", async () => {
    spyOn(api.orgs, "audit").mockResolvedValue(
      page(
        [
          event("e1", {
            action: "token.create",
            targetKind: "token",
            detail: {
              serviceAccountId: "0193e3a4-1111-7000-8000-000000000001",
              accessProfile: "stack_lifecycle",
              stackScope: "only",
              stackPatterns: "net/*,app/*,platform/prod-eu-west-1-network",
              expiresInDays: 365,
              expiresAt: "2027-06-01T10:00:00.123456789Z",
            },
          }),
        ],
        null,
      ),
    );
    renderPage(OWNER, { org: "north" });
    await screen.findByRole("table", { name: "Audit events" });
    const detail = screen.getByText(/^serviceAccountId=/);
    expect(detail.className).toContain("wrap-anywhere");
    expect(detail.className).not.toContain("truncate");
  });
});
