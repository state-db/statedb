import { afterEach, describe, expect, mock, spyOn, test } from "bun:test";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { cleanup, render, screen, waitFor } from "@testing-library/react";
import { createAgent } from "@ui-sdk/react/agent";
import { toast } from "@ui-sdk/react/toast";

import { SdkToaster } from "@/components/sdk/controls";
import { api, type AdminCompactionJob, type AdminLock } from "@/lib/api";
import { AdminOperationsPage } from "@/routes/admin-operations";
import { createTestRouter } from "@/test/dom";

let approveConfirm = false;
const agent = createAgent({
  allow: (step) => !step.confirm || approveConfirm,
});

afterEach(() => {
  cleanup();
  mock.restore();
  toast.dismiss();
  window.localStorage.clear();
  approveConfirm = false;
});

function lock(stack: string, overrides: Partial<AdminLock> = {}): AdminLock {
  return {
    lockId: `lock-${stack}`,
    stackId: `stack-${stack}`,
    org: "acme",
    project: "infra",
    stack,
    holder: { kind: "human", id: "u1", displayName: "Alice", email: "alice@example.test", fallback: "alice" },
    acquiredAt: "2026-06-01T10:00:00Z",
    heartbeatAt: "2026-06-01T10:00:30Z",
    expiresAt: "2099-01-01T00:00:00Z",
    update: { id: `update-${stack}`, kind: "update", version: 7, preview: false },
    ...overrides,
  };
}

const LOCKS = [
  lock("prod"),
  lock("staging", {
    holder: { kind: "service", id: "s1", displayName: "deploy-bot", email: null, fallback: "deploy-bot" },
    update: { id: "update-staging", kind: "preview", version: null, preview: true },
  }),
];

const JOBS: AdminCompactionJob[] = [
  {
    id: "job-1",
    stackId: "stack-prod",
    org: "acme",
    project: "infra",
    stack: "prod",
    status: "failed",
    attempts: 3,
    errorMessage: "snapshot checksum mismatch",
    createdAt: "2026-06-01T09:00:00Z",
    startedAt: "2026-06-01T09:00:05Z",
    completedAt: "2026-06-01T09:00:09Z",
  },
];

function renderPage({ locks = LOCKS, jobs = JOBS }: { locks?: AdminLock[]; jobs?: AdminCompactionJob[] } = {}) {
  spyOn(api.admin.operations, "locks").mockImplementation(() => Promise.resolve(locks));
  spyOn(api.admin.operations, "compactionJobs").mockImplementation(() => Promise.resolve(jobs));
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const { Provider } = createTestRouter(
    () => (
      <QueryClientProvider client={client}>
        <AdminOperationsPage />
        <SdkToaster />
      </QueryClientProvider>
    ),
    "/console/admin/operations",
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

describe("Admin operations page", () => {
  test("names every control and shows lock and job details", async () => {
    renderPage();
    await screen.findByRole("table", { name: "Active locks" });
    await screen.findByRole("table", { name: "Compaction jobs" });

    const labels = namedControls();
    for (const label of [
      "Force unlock acme/infra/prod",
      "Force unlock acme/infra/staging",
      "Sort locks by Stack",
      "Sort locks by Locked by",
      "Sort jobs by Stack",
      "Sort jobs by Status",
    ]) {
      expect(labels, `${label} is missing from the snapshot`).toContain(label);
    }
    expect(new Set(labels).size, "control names are unique").toBe(labels.length);
    expect(screen.getByRole("link", { name: "Update #7" })).toBeTruthy();
    expect(screen.getByRole("link", { name: "Preview" })).toBeTruthy();
    expect(screen.getByText("service")).toBeTruthy();
    expect(screen.getByText("snapshot checksum mismatch")).toBeTruthy();
  });

  test("shows empty states", async () => {
    renderPage({ locks: [], jobs: [] });
    expect(await screen.findByText("No stacks are locked")).toBeTruthy();
    expect(await screen.findByText("No compaction jobs")).toBeTruthy();
  });

  test("force unlocks a stack only after the person approves", async () => {
    const forceUnlock = spyOn(api.workspaces, "forceUnlock").mockImplementation(() => Promise.resolve());
    renderPage();
    await screen.findByRole("table", { name: "Active locks" });

    const steps = [{ ref: "Force unlock acme/infra/staging", action: "press", args: ["Release lock"] }];
    expect((await agent.act({ steps })).ok).toBe(false);
    expect(forceUnlock).not.toHaveBeenCalled();

    approveConfirm = true;
    const confirmed = await agent.act({ steps });
    expect(confirmed.ok, confirmed.error?.message).toBe(true);
    await waitFor(() => expect(forceUnlock).toHaveBeenCalledTimes(1));
    expect(forceUnlock.mock.calls[0].slice(0, 4)).toEqual(["acme", "infra", "staging", "lock-staging"]);
    expect(await screen.findByText("acme/infra/staging unlocked")).toBeTruthy();
  });

  test("reports a failed force unlock", async () => {
    spyOn(api.workspaces, "forceUnlock").mockImplementation(() => Promise.reject(new Error("lock already released")));
    renderPage();
    await screen.findByRole("table", { name: "Active locks" });

    approveConfirm = true;
    const result = await agent.act({
      steps: [{ ref: "Force unlock acme/infra/prod", action: "press", args: ["Release lock"] }],
    });
    expect(result.ok, result.error?.message).toBe(true);
    expect(await screen.findByText("Could not force unlock stack")).toBeTruthy();
    expect(await screen.findByText("lock already released")).toBeTruthy();
  });

  test("cancel keeps the lock", async () => {
    const forceUnlock = spyOn(api.workspaces, "forceUnlock").mockImplementation(() => Promise.resolve());
    renderPage();
    const trigger = await screen.findByRole("button", { name: "Force unlock acme/infra/prod" });

    trigger.click();
    const cancel = await screen.findByRole("button", { name: "Cancel" });
    expect(screen.getByRole("alertdialog", { name: "Force unlock acme/infra/prod?" })).toBeTruthy();
    cancel.click();
    await waitFor(() => expect(screen.queryByRole("alertdialog")).toBeNull());
    expect(forceUnlock).not.toHaveBeenCalled();
  });
});
