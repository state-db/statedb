import { afterEach, describe, expect, mock, spyOn, test } from "bun:test";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { cleanup, render, screen, waitFor } from "@testing-library/react";
import { createAgent } from "@ui-sdk/react/agent";
import { toast } from "@ui-sdk/react/toast";

import { api, type AdminUser } from "@/lib/api";
import { AdminUsersPage } from "@/routes/admin-users";
import { createTestRouter } from "@/test/dom";

const agent = createAgent({ allow: () => true });

afterEach(() => {
  cleanup();
  mock.restore();
  toast.dismiss();
  window.localStorage.clear();
});

function user(email: string, overrides: Partial<AdminUser> = {}): AdminUser {
  return {
    id: `id-${email}`,
    iss: "https://issuer.test",
    sub: `sub-${email.split("@")[0]}`,
    email,
    displayName: email.split("@")[0],
    principalType: "human",
    siteAdmin: false,
    lastLoginAt: "2026-06-01T10:00:00Z",
    createdAt: "2026-05-01T10:00:00Z",
    deactivatedAt: null,
    credentialStatus: null,
    organizations: [],
    ...overrides,
  };
}

const HUMANS = [
  user("alice@example.test", { siteAdmin: true, organizations: [{ name: "north", displayName: "North", role: "owner" }] }),
  user("bob@example.test", {
    organizations: [
      { name: "north", displayName: "North", role: "member" },
      { name: "south", displayName: "South", role: "viewer" },
    ],
  }),
];
const SERVICE = user("ci@service.test", {
  principalType: "service",
  credentialStatus: "active",
  organizations: [{ name: "north", displayName: "North", role: "service" }],
});

function renderPage({ total = 2 }: { total?: number } = {}) {
  const list = spyOn(api.admin.users, "list").mockImplementation((page: number, includeService: boolean) =>
    Promise.resolve({ users: includeService ? [...HUMANS, SERVICE] : HUMANS, page, pageSize: 50, total }),
  );
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const { router, Provider } = createTestRouter(
    () => (
      <QueryClientProvider client={client}>
        <AdminUsersPage />
      </QueryClientProvider>
    ),
    "/console/admin/users",
  );
  render(<Provider />);
  return { list, router };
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

describe("Admin users page", () => {
  test("names every control", async () => {
    renderPage();
    await screen.findByRole("table", { name: "Users" });

    const labels = namedControls();
    for (const label of [
      "Show service accounts",
      "Copy identity of alice@example.test",
      "Copy identity of bob@example.test",
      "Why alice@example.test is a site admin",
      "Manage memberships of alice@example.test",
      "Manage memberships of bob@example.test",
    ]) {
      expect(labels, `${label} is missing from the snapshot`).toContain(label);
    }
    expect(labels.filter((label) => label?.startsWith("Sort by "))).toEqual([]);
    expect(new Set(labels).size, "control names are unique").toBe(labels.length);
  });

  test("shows service accounts when the switch is on", async () => {
    const { list } = renderPage();
    await screen.findByRole("table", { name: "Users" });
    expect(screen.queryByText("ci@service.test")).toBeNull();

    const toggled = await agent.act({ steps: [{ ref: "Show service accounts", action: "toggle" }] });
    expect(toggled.ok, toggled.error?.message).toBe(true);

    expect(await screen.findByText("ci@service.test")).toBeTruthy();
    expect(list).toHaveBeenLastCalledWith(1, true);
    // Service accounts are managed on the Service tokens screen, so they offer no membership link.
    expect(namedControls()).not.toContain("Manage memberships of ci@service.test");
  });

  test("links one membership directly and lists several in a menu", async () => {
    const { router } = renderPage();
    await screen.findByRole("table", { name: "Users" });

    const link = screen.getByRole("link", { name: "Manage memberships of alice@example.test" });
    expect(link.getAttribute("href")).toBe("/console/admin/orgs/north");

    const picked = await agent.act({
      steps: [{ ref: "Manage memberships of bob@example.test", action: "press", args: ["south"] }],
    });
    expect(picked.ok, picked.error?.message).toBe(true);
    await waitFor(() => expect(router.state.location.pathname).toBe("/console/admin/orgs/south"));
  });

  test("copies the <iss>:<sub> identity", async () => {
    let copied = "";
    Object.defineProperty(navigator, "clipboard", {
      configurable: true,
      value: {
        writeText: (text: string) => {
          copied = text;
          return Promise.resolve();
        },
      },
    });
    renderPage();
    await screen.findByRole("table", { name: "Users" });

    const pressed = await agent.act({ steps: [{ ref: "Copy identity of bob@example.test", action: "press" }] });
    expect(pressed.ok, pressed.error?.message).toBe(true);
    await waitFor(() => expect(copied).toBe("https://issuer.test:sub-bob"));

    const identityEl = screen.getByTitle("https://issuer.test:sub-bob");
    expect(identityEl.getAttribute("dir")).toBe("rtl");
    expect(identityEl.querySelector("bdi")?.textContent).toBe("https://issuer.test:sub-bob");
  });

  test("pages through the server's results", async () => {
    const { list } = renderPage({ total: 120 });
    await screen.findByRole("table", { name: "Users" });
    expect(screen.getByText("120 identities")).toBeTruthy();

    const jumped = await agent.act({ steps: [{ ref: "Jump to users page", action: "setValue", args: ["3"] }] });
    expect(jumped.ok, jumped.error?.message).toBe(true);
    await waitFor(() => expect(list).toHaveBeenLastCalledWith(3, false));
  });

  test("keeps rows and total aligned while toggling service accounts", async () => {
    let resolveHumans: ((value: { users: AdminUser[]; page: number; pageSize: number; total: number }) => void) | null = null;
    let call = 0;
    spyOn(api.admin.users, "list").mockImplementation((page: number, includeService: boolean) => {
      call += 1;
      if (call === 1) return Promise.resolve({ users: HUMANS, page, pageSize: 50, total: 2 });
      if (includeService) return Promise.resolve({ users: [...HUMANS, SERVICE], page, pageSize: 50, total: 3 });
      return new Promise((resolve) => {
        resolveHumans = resolve;
      });
    });
    const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    const { Provider } = createTestRouter(
      () => (
        <QueryClientProvider client={client}>
          <AdminUsersPage />
        </QueryClientProvider>
      ),
      "/console/admin/users",
    );
    render(<Provider />);
    await screen.findByRole("table", { name: "Users" });

    const showOn = await agent.act({ steps: [{ ref: "Show service accounts", action: "toggle" }] });
    expect(showOn.ok, showOn.error?.message).toBe(true);
    expect(await screen.findByText("ci@service.test")).toBeTruthy();
    expect(screen.getByText("3 identities")).toBeTruthy();

    client.removeQueries({ queryKey: ["admin", "users", 1, false] });
    const showOff = await agent.act({ steps: [{ ref: "Show service accounts", action: "toggle" }] });
    expect(showOff.ok, showOff.error?.message).toBe(true);
    // While the filtered page is still in flight, rows and total stay on the previous server response.
    expect(screen.getByText("ci@service.test")).toBeTruthy();
    expect(screen.getByText("3 identities")).toBeTruthy();

    resolveHumans!({ users: HUMANS, page: 1, pageSize: 50, total: 2 });
    await waitFor(() => expect(screen.queryByText("ci@service.test")).toBeNull());
    expect(screen.getByText("2 identities")).toBeTruthy();
  });
});
