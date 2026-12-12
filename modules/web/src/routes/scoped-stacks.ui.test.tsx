import { afterEach, describe, expect, mock, spyOn, test } from "bun:test";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { cleanup, render, screen, waitFor } from "@testing-library/react";
import { createAgent } from "@ui-sdk/react/agent";
import { toast } from "@ui-sdk/react/toast";

import { api, NotFoundError, type Workspace } from "@/lib/api";
import { NotFoundPage } from "@/routes/not-found";
import { ProjectStacksPage } from "@/routes/scoped-stacks";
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
      return calls <= 3
        ? Promise.reject(new Error("backend unavailable"))
        : Promise.resolve({ items: [stack("prod")], page: 1, pageSize: 25, total: 1 });
    });
    // The page's query retries twice with backoff before it reports the error.
    await screen.findByText("Could not load stacks", undefined, { timeout: 6_000 });
    expect(screen.getByText("backend unavailable")).toBeTruthy();

    const retry = await agent.act({ steps: [{ ref: "Retry loading stacks", action: "click" }] });
    expect(retry.ok, retry.error?.message).toBe(true);
    await screen.findByText("prod");
  }, 10_000);
});

describe("Not found page", () => {
  test("links home", async () => {
    const { Provider } = createTestRouter(() => <NotFoundPage />, "/console/nowhere");
    render(<Provider />);
    const home = await screen.findByRole("link", { name: "Go home" });
    expect(home.getAttribute("href")).toBe("/console");
  });
});
