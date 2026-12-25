import { afterEach, describe, expect, mock, spyOn, test } from "bun:test";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { cleanup, render, screen, waitFor } from "@testing-library/react";
import { createAgent } from "@ui-sdk/react/agent";
import { toast } from "@ui-sdk/react/toast";

import { WorkspaceExplorer } from "@/components/console/WorkspaceExplorer";
import {
  api,
  type ProjectDirectoryEntry,
  type RecentUpdatesResponse,
  type Workspace,
  type WorkspaceDirectoryResponse,
} from "@/lib/api";
import { FirstRunOnboarding } from "@/routes/home";
import { assertNoLabelCollisions } from "@/test/agent";
import { createTestRouter } from "@/test/dom";

const agent = createAgent();

afterEach(() => {
  cleanup();
  mock.restore();
  toast.dismiss();
  window.localStorage.clear();
});

function project(overrides: Partial<ProjectDirectoryEntry> & { project: string }): ProjectDirectoryEntry {
  return {
    org: "acme",
    projectCreatedAt: "2026-06-01T10:00:00Z",
    vcsKind: "github.com",
    vcsOwner: "acme",
    vcsRepo: "infra",
    vcsRoot: null,
    stackCount: 2,
    resourceCount: 10,
    runningCount: 0,
    failedCount: 0,
    lastActivityAt: "2026-11-30T15:00:00Z",
    ...overrides,
  };
}

function stack(projectName: string, name: string, overrides: Partial<Workspace> = {}): Workspace {
  return {
    id: `${projectName}-${name}`,
    kind: "pulumi",
    org: "acme",
    project: projectName,
    projectCreatedAt: "2026-06-01T10:00:00Z",
    stack: name,
    version: 3,
    resourceCount: 5,
    lastUpdate: {
      id: `${projectName}-${name}-run`,
      version: 3,
      kind: "update",
      status: "succeeded",
      startedAt: "2026-11-30T15:00:00Z",
      actor: null,
    },
    lock: null,
    ...overrides,
  };
}

const DIRECTORY: WorkspaceDirectoryResponse = {
  overview: { stacks: 3, projects: 2, resources: 15, failed: 1, running: 0 },
  projects: [
    project({ project: "network", vcsRoot: "network", failedCount: 1 }),
    project({ project: "scratch", vcsOwner: null, vcsRepo: null, vcsKind: null, stackCount: 1, resourceCount: 5 }),
  ],
};

const RECENT: RecentUpdatesResponse = {
  running: [],
  recent: [
    {
      id: "aaaaaaaa-0000-0000-0000-000000000001",
      org: "acme",
      project: "network",
      stack: "prod",
      version: 3,
      dryRun: false,
      kind: "update",
      status: "failed",
      message: null,
      summary: { resourceChanges: { create: 1 } },
      actor: null,
      startedAt: "2026-11-30T15:00:00Z",
      endedAt: "2026-11-30T15:01:00Z",
      prNumber: null,
    },
  ],
};

const NETWORK_STACKS = [stack("network", "prod"), stack("network", "dev")];

function mockApi({
  directory = DIRECTORY,
  recent = RECENT,
}: {
  directory?: WorkspaceDirectoryResponse | Error;
  recent?: RecentUpdatesResponse;
} = {}) {
  spyOn(api.workspaces, "directory").mockImplementation(() =>
    directory instanceof Error ? Promise.reject(directory) : Promise.resolve(directory),
  );
  spyOn(api.workspaces, "recentUpdates").mockImplementation(() => Promise.resolve(recent));
  spyOn(api.workspaces, "list").mockImplementation((filters) => {
    const items = filters?.project === "network" ? NETWORK_STACKS : [...NETWORK_STACKS, stack("scratch", "sandbox")];
    return Promise.resolve({ items, page: 1, pageSize: 25, total: items.length });
  });
}

function renderExplorer(props: Partial<Parameters<typeof WorkspaceExplorer>[0]> = {}) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const { Provider } = createTestRouter(
    () => (
      <QueryClientProvider client={client}>
        <WorkspaceExplorer org={null} emptyState={<FirstRunOnboarding />} {...props} />
      </QueryClientProvider>
    ),
    "/console",
  );
  render(<Provider />);
}

function namedControls() {
  return assertNoLabelCollisions(agent).map((entry) => entry.label);
}

describe("Home page", () => {
  test("names every control and lets an agent search, filter, and expand a project", async () => {
    mockApi();
    renderExplorer();
    await screen.findByRole("heading", { name: "Stacks" });
    await screen.findByRole("link", { name: "Open project acme/network" });
    await screen.findByRole("link", { name: /Open update v3 of acme\/network\/prod/ });

    const labels = namedControls();
    for (const label of [
      "Explorer status filter",
      "Search stacks",
      "Layout view",
      "Toggle repository acme/infra",
      "Toggle standalone projects",
      "Toggle stacks for acme/network",
      "Open project acme/scratch",
      "Recent updates filter",
      "Include previews",
    ]) {
      expect(labels, `${label} is missing from the snapshot`).toContain(label);
    }
    expect(new Set(labels).size, "control names are unique").toBe(labels.length);

    const expand = await agent.act({
      steps: [{ ref: "Toggle stacks for acme/network", action: "toggle" }],
    });
    expect(expand.ok, expand.error?.message).toBe(true);
    await screen.findByRole("link", { name: "Open stack acme/network/dev" });

    const filter = await agent.act({
      steps: [
        { ref: "Explorer status filter", action: "setValue", args: ["failed"] },
        { ref: "Include previews", action: "setChecked", args: [true] },
      ],
    });
    expect(filter.ok, filter.error?.message).toBe(true);
    await waitFor(() =>
      expect(screen.queryByRole("link", { name: "Open project acme/scratch" })).toBeNull(),
    );
    await waitFor(() =>
      expect(api.workspaces.recentUpdates).toHaveBeenCalledWith(
        expect.objectContaining({ includePreviews: true }),
      ),
    );

    const search = await agent.act({
      steps: [{ ref: "Search stacks", action: "setValue", args: ["zzz"] }],
    });
    expect(search.ok, search.error?.message).toBe(true);
    await screen.findByText("No stacks or projects match");
  });

  test("summarizes a recent update by what it replaces and deletes", async () => {
    mockApi({
      recent: {
        running: [],
        recent: [
          {
            ...RECENT.recent[0],
            summary: { resourceChanges: { replace: 2, delete: 1, same: 4 } },
          },
        ],
      },
    });
    renderExplorer();
    const update = await screen.findByRole("link", { name: /Open update v3 of acme\/network\/prod/ });

    expect(update.textContent).toContain("±2");
    expect(update.textContent).toContain("-1");
  });

  test("counts an imported or forgotten resource in a recent update", async () => {
    mockApi({
      recent: {
        running: [],
        recent: [
          { ...RECENT.recent[0], summary: { resourceChanges: { import: 1, discard: 1, same: 4 } } },
        ],
      },
    });
    renderExplorer();
    const update = await screen.findByRole("link", { name: /Open update v3 of acme\/network\/prod/ });

    expect(update.textContent).toContain("1 imported");
    expect(update.textContent).toContain("1 forgotten");
  });

  test("tells a site administrator on the home screen that the selected organization needs membership", async () => {
    mockApi({
      directory: {
        overview: { stacks: 0, projects: 0, resources: 0, failed: 0, running: 0 },
        projects: [],
        membershipRequired: true,
      },
    });
    renderExplorer({ org: "newco" });

    await screen.findByText("You are not a member of newco");
    expect(document.body.textContent).not.toContain("Pulumi");
  });

  test("tells a site administrator who is not a member of an organization to add themselves", async () => {
    mockApi({
      directory: {
        overview: { stacks: 0, projects: 0, resources: 0, failed: 0, running: 0 },
        projects: [],
        membershipRequired: true,
      },
    });
    renderExplorer({ org: "newco", scopedToOrg: true, showManageMembers: true });

    await screen.findByText("You are not a member of newco");
    expect(document.body.textContent).not.toContain("No stacks in this organization");
    expect(document.body.textContent).not.toContain("clear");
    expect(screen.getAllByRole("link", { name: "Manage members" }).length).toBeGreaterThan(0);
  });

  test("shows a replacement in a recent update once", async () => {
    const [first] = RECENT.recent;
    mockApi({
      recent: {
        running: [],
        recent: [{ ...first, summary: { resourceChanges: { replace: 2, same: 3 } } }],
      },
    });
    renderExplorer();
    const link = await screen.findByRole("link", { name: /Open update v3 of acme\/network\/prod/ });

    expect(link.closest("li")?.textContent).toContain("±2 replaced");
    expect(link.closest("li")?.textContent).not.toContain("No changes");
  });

  test("switches to the table layout and remembers it", async () => {
    mockApi();
    renderExplorer();
    await screen.findByRole("link", { name: "Open project acme/network" });

    const result = await agent.act({
      steps: [{ ref: "Layout view", action: "setValue", args: ["table"] }],
    });
    expect(result.ok, result.error?.message).toBe(true);
    await screen.findByRole("link", { name: "Open stack acme/scratch/sandbox" });
    expect(screen.getByRole("heading", { name: /acme \/\s*network/ })).toBeTruthy();
    expect(window.localStorage.getItem("state-db-home-view")).toBe("table");
    namedControls();
  });

  test("shows onboarding with named copy controls when there are no stacks", async () => {
    mockApi({ directory: { overview: { stacks: 0, projects: 0, resources: 0, failed: 0, running: 0 }, projects: [] } });
    renderExplorer();
    await screen.findByRole("heading", { name: "Connect your Pulumi CLI" });

    const labels = namedControls();
    for (const label of [
      "Copy login command",
      "Copy console domain export",
      "Copy pulumi up command",
      "Open tokens",
    ]) {
      expect(labels).toContain(label);
    }
    expect(screen.getByText(/pulumi login http:\/\/localhost:5173\/pulumi/)).toBeTruthy();
  });

  test("offers a retry when the directory fails to load", async () => {
    mockApi({ directory: new Error("backend unavailable") });
    renderExplorer();
    // The directory query retries twice with backoff before it reports the error.
    await screen.findByText("Could not load stacks", undefined, { timeout: 6_000 });
    expect(screen.getByText("backend unavailable")).toBeTruthy();
    expect(namedControls()).toContain("Retry loading stacks");
  }, 10_000);

  test("shows manage members only when the caller may manage the organization", async () => {
    mockApi();
    renderExplorer({ org: "acme", scopedToOrg: true, showManageMembers: true });
    await screen.findByRole("heading", { name: "acme" });
    expect(screen.getByRole("link", { name: /Manage members/ })).toBeTruthy();

    cleanup();
    renderExplorer({ org: "acme", scopedToOrg: true, showManageMembers: false });
    await screen.findByRole("heading", { name: "acme" });
    expect(screen.queryByRole("link", { name: /Manage members/ })).toBeNull();
  });
});
