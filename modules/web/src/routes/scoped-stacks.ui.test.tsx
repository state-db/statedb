import { afterEach, describe, expect, mock, spyOn, test } from "bun:test";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { createMemoryHistory, createRootRoute, createRoute, createRouter, RouterProvider } from "@tanstack/react-router";
import { cleanup, render, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { createAgent } from "@ui-sdk/react/agent";
import { toast } from "@ui-sdk/react/toast";

import { AppShell } from "@/components/shell/AppShell";
import { ThemeProvider } from "@/components/theme/ThemeProvider";
import {
  api,
  NotFoundError,
  type AdminOrganization,
  type CurrentUser,
  type Workspace,
  type WorkspaceDirectoryResponse,
} from "@/lib/api";
import { HomePage } from "@/routes/home";
import { NotFoundPage } from "@/routes/not-found";
import { OrgStacksPage, ProjectStacksPage } from "@/routes/scoped-stacks";
import { createTestRouter } from "@/test/dom";

const agent = createAgent();

afterEach(() => {
  cleanup();
  mock.restore();
  toast.dismiss();
  window.localStorage.clear();
});

function stack(name: string): Workspace {
  return {
    id: `network-${name}`,
    kind: "pulumi",
    org: "acme",
    project: "network",
    projectCreatedAt: "2026-06-01T10:00:00Z",
    stack: name,
    version: 3,
    resourceCount: 5,
    lastUpdate: {
      id: `network-${name}-run`,
      version: 3,
      kind: "update",
      status: "succeeded",
      startedAt: "2026-11-30T15:00:00Z",
      actor: null,
    },
    lock: null,
  };
}

function renderProject(list: () => Promise<{ items: Workspace[]; page: number; pageSize: number; total: number }>) {
  spyOn(api.workspaces, "list").mockImplementation(list);
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const { Provider } = createTestRouter(
    () => (
      <QueryClientProvider client={client}>
        <ProjectStacksPage org="acme" project="network" />
      </QueryClientProvider>
    ),
    "/console/acme/network",
  );
  render(<Provider />);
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

describe("Project stacks page", () => {
  test("names its search and lets an agent filter the stacks", async () => {
    const items = [stack("prod"), stack("dev")];
    renderProject(() => Promise.resolve({ items, page: 1, pageSize: 25, total: items.length }));
    await screen.findByRole("heading", { name: "network" });
    await screen.findByText("dev");

    const labels = namedControls();
    expect(labels).toContain("Search stacks in network");
    expect(new Set(labels).size, "control names are unique").toBe(labels.length);

    const search = await agent.act({
      steps: [{ ref: "Search stacks in network", action: "setValue", args: ["prod"] }],
    });
    expect(search.ok, search.error?.message).toBe(true);
    await waitFor(() => expect(screen.queryByText("dev")).toBeNull());
    expect(screen.getByText("prod")).toBeTruthy();

    const miss = await agent.act({
      steps: [{ ref: "Search stacks in network", action: "setValue", args: ["zzz"] }],
    });
    expect(miss.ok, miss.error?.message).toBe(true);
    await screen.findByText("No stacks match");
  });

  test("links back to all stacks when the project does not exist", async () => {
    renderProject(() => Promise.reject(new NotFoundError()));
    await screen.findByRole("heading", { name: "No such project" });
    const back = screen.getByRole("link", { name: "Back to all stacks" });
    expect(back.getAttribute("href")).toBe("/console");
  });

  test("retries a failed load", async () => {
    let calls = 0;
    renderProject(() => {
      calls += 1;
      return calls === 1
        ? Promise.reject(new Error("backend unavailable"))
        : Promise.resolve({ items: [stack("prod")], page: 1, pageSize: 25, total: 1 });
    });
    await screen.findByText("Could not load stacks");
    expect(screen.getByText("backend unavailable")).toBeTruthy();

    const retry = await agent.act({ steps: [{ ref: "Retry loading stacks", action: "click" }] });
    expect(retry.ok, retry.error?.message).toBe(true);
    await screen.findByText("prod");
  });
});

describe("Org stacks page", () => {
  const DEVELOPER: CurrentUser = {
    id: "u-dev",
    iss: "https://idp.test",
    sub: "developer",
    email: "dev@example.com",
    name: "Dev Eloper",
    siteAdmin: false,
    organizations: [
      { name: "acme", displayName: "Acme", role: "owner" },
      { name: "beta", displayName: "Beta Corp", role: "member" },
    ],
  };

  const ADMIN: CurrentUser = {
    ...DEVELOPER,
    id: "u-admin",
    sub: "admin",
    email: "admin@example.com",
    siteAdmin: true,
    organizations: [],
  };

  const GUEST: CurrentUser = {
    ...DEVELOPER,
    id: "u-guest",
    sub: "guest",
    email: "guest@example.com",
    organizations: [],
  };

  const ADMIN_ORGS: AdminOrganization[] = [
    { id: "org-acme", name: "acme", displayName: "Acme", members: 1, stacks: 1, createdAt: "2026-01-01T00:00:00Z" },
    { id: "org-beta", name: "beta", displayName: "Beta Corp", members: 1, stacks: 1, createdAt: "2026-01-01T00:00:00Z" },
  ];

  function directoryFor(org: string): WorkspaceDirectoryResponse {
    return {
      overview: { stacks: 1, projects: 1, resources: 5, failed: 0, running: 0 },
      projects: [
        {
          org,
          project: "network",
          projectCreatedAt: "2026-06-01T10:00:00Z",
          vcsKind: null,
          vcsOwner: null,
          vcsRepo: null,
          vcsRoot: null,
          stackCount: 1,
          resourceCount: 5,
          runningCount: 0,
          failedCount: 0,
          lastActivityAt: "2026-11-30T15:00:00Z",
        },
      ],
    };
  }

  function renderConsole({
    user,
    path,
    directory,
    orgs = () => Promise.resolve(ADMIN_ORGS),
  }: {
    user: CurrentUser;
    path: string;
    directory: (org?: string) => Promise<WorkspaceDirectoryResponse>;
    orgs?: () => Promise<AdminOrganization[]>;
  }) {
    const dirSpy = spyOn(api.workspaces, "directory").mockImplementation(directory);
    spyOn(api.user, "get").mockImplementation(() => Promise.resolve(user));
    spyOn(api.admin.orgs, "list").mockImplementation(orgs);
    spyOn(api.cliConnection, "get").mockImplementation(() => Promise.resolve({ publicBaseUrl: null }));
    spyOn(api.terraformProjects, "list").mockImplementation(() => Promise.resolve([]));
    spyOn(api.workspaces, "recentUpdates").mockImplementation(() => Promise.resolve({ running: [], recent: [] }));
    spyOn(api.workspaces, "list").mockImplementation(() =>
      Promise.resolve({ items: [], page: 1, pageSize: 25, total: 0 }),
    );
    const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    const rootRoute = createRootRoute({
      component: () => (
        <QueryClientProvider client={client}>
          <ThemeProvider>
            <AppShell />
          </ThemeProvider>
        </QueryClientProvider>
      ),
    });
    const homeRoute = createRoute({
      getParentRoute: () => rootRoute,
      path: "/console",
      component: HomePage,
    });
    const orgRoute = createRoute({
      getParentRoute: () => rootRoute,
      path: "/console/$org",
      component: function OrgRoute() {
        const { org } = orgRoute.useParams();
        return <OrgStacksPage org={org} />;
      },
    });
    const router = createRouter({
      routeTree: rootRoute.addChildren([homeRoute, orgRoute]),
      history: createMemoryHistory({ initialEntries: [path] }),
    });
    render(<RouterProvider router={router} />);
    return { router, dirSpy };
  }

  test("leaves storage empty when visiting an unknown organization and navigates home unfiltered", async () => {
    const { router, dirSpy } = renderConsole({
      user: DEVELOPER,
      path: "/console/foo",
      directory: (org) => (org === "foo" ? Promise.reject(new NotFoundError()) : Promise.resolve(directoryFor(org ?? "acme"))),
    });

    await screen.findByRole("heading", { name: "No such organization" });
    expect(window.localStorage.getItem("state-db-selected-org")).toBeNull();

    await userEvent.click(screen.getByRole("link", { name: "Back to all stacks" }));
    await waitFor(() => expect(router.state.location.pathname).toBe("/console"));
    await screen.findByRole("link", { name: "Open project acme/network" });
    expect(dirSpy).toHaveBeenLastCalledWith(undefined);
    expect(window.localStorage.getItem("state-db-selected-org")).toBeNull();
  });

  test("preserves the prior stored organization when visiting an unknown organization", async () => {
    window.localStorage.setItem("state-db-selected-org", "acme");
    const { router, dirSpy } = renderConsole({
      user: DEVELOPER,
      path: "/console/foo",
      directory: (org) => (org === "foo" ? Promise.reject(new NotFoundError()) : Promise.resolve(directoryFor(org ?? "acme"))),
    });

    await screen.findByRole("heading", { name: "No such organization" });
    expect(window.localStorage.getItem("state-db-selected-org")).toBe("acme");

    await userEvent.click(screen.getByRole("link", { name: "Back to all stacks" }));
    await waitFor(() => expect(router.state.location.pathname).toBe("/console"));
    await screen.findByRole("link", { name: "Open project acme/network" });
    expect(dirSpy).toHaveBeenLastCalledWith("acme");
    expect(window.localStorage.getItem("state-db-selected-org")).toBe("acme");
  });

  test("clears a stored missing organization on home instead of falling back to an empty table", async () => {
    window.localStorage.setItem("state-db-selected-org", "foo");
    const { dirSpy } = renderConsole({
      user: ADMIN,
      path: "/console",
      orgs: () => Promise.reject(new Error("orgs unavailable")),
      directory: (org) => (org === "foo" ? Promise.reject(new NotFoundError()) : Promise.resolve(directoryFor("acme"))),
    });

    await screen.findByRole("link", { name: "Open project acme/network" });
    await waitFor(() => expect(window.localStorage.getItem("state-db-selected-org")).toBeNull());
    expect(dirSpy).toHaveBeenLastCalledWith(undefined);
  });

  test("stores a visited organization once it loads for members and site admins", async () => {
    renderConsole({
      user: DEVELOPER,
      path: "/console/beta",
      directory: (org) => Promise.resolve(directoryFor(org ?? "beta")),
    });
    await screen.findByRole("link", { name: "Open project beta/network" });
    await waitFor(() => expect(window.localStorage.getItem("state-db-selected-org")).toBe("beta"));

    cleanup();
    window.localStorage.clear();
    renderConsole({
      user: ADMIN,
      path: "/console/beta",
      directory: (org) => Promise.resolve(directoryFor(org ?? "beta")),
    });
    await screen.findByRole("link", { name: "Open project beta/network" });
    await waitFor(() => expect(window.localStorage.getItem("state-db-selected-org")).toBe("beta"));
  });

  test("does not store a visited organization for a non-member guest", async () => {
    renderConsole({
      user: GUEST,
      path: "/console/acme",
      directory: (org) => Promise.resolve(directoryFor(org ?? "acme")),
    });
    await screen.findByRole("link", { name: "Open project acme/network" });
    expect(window.localStorage.getItem("state-db-selected-org")).toBeNull();
  });
});

describe("Not found page", () => {
  test("links home", async () => {
    const { Provider } = createTestRouter(() => <NotFoundPage />, "/console/nowhere");
    render(<Provider />);
    const home = await screen.findByRole("link", { name: "Go home" });
    expect(home.getAttribute("href")).toBe("/console");
  });
});
