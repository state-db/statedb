import { afterEach, describe, expect, mock, spyOn, test } from "bun:test";
import { QueryClientProvider } from "@tanstack/react-query";
import { cleanup, render, screen, waitFor } from "@testing-library/react";
import { createAgent } from "@ui-sdk/react/agent";
import { toast } from "@ui-sdk/react/toast";

import { SdkToaster } from "@/components/sdk/controls";
import { api, type AdminCompactionJob, type AdminLock } from "@/lib/api";
import { createQueryClient } from "@/lib/query-client";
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

function renderPage({
  locks = () => Promise.resolve(LOCKS),
  jobs = () => Promise.resolve(JOBS),
}: {
  locks?: AdminLock[] | (() => Promise<AdminLock[]>);
  jobs?: AdminCompactionJob[] | (() => Promise<AdminCompactionJob[]>);
} = {}) {
  const locksSpy = spyOn(api.admin.operations, "locks").mockImplementation(
    typeof locks === "function" ? locks : () => Promise.resolve(locks),
  );
  const jobsSpy = spyOn(api.admin.operations, "compactionJobs").mockImplementation(
    typeof jobs === "function" ? jobs : () => Promise.resolve(jobs),
  );
  const client = createQueryClient({ retry: false, retryDelay: 0 });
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
  return { client, locksSpy, jobsSpy };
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

  test("shows load errors when initial requests fail", async () => {
    renderPage({
      locks: () => Promise.reject(new Error("locks unavailable")),
      jobs: () => Promise.reject(new Error("jobs unavailable")),
    });

    expect(await screen.findByText("Could not load active locks")).toBeTruthy();
    expect(await screen.findByText("Could not load compaction jobs")).toBeTruthy();
    expect(screen.queryByRole("table", { name: "Active locks" })).toBeNull();
    expect(screen.queryByRole("table", { name: "Compaction jobs" })).toBeNull();
  });

  test("keeps loaded tables and open confirm dialog mounted when background refreshes fail", async () => {
    let failLocks = false;
    let failJobs = false;
    const { client } = renderPage({
      locks: () => (failLocks ? Promise.reject(new Error("locks poll timeout")) : Promise.resolve(LOCKS)),
      jobs: () => (failJobs ? Promise.reject(new Error("jobs poll timeout")) : Promise.resolve(JOBS)),
    });

    const trigger = await screen.findByRole("button", { name: "Force unlock acme/infra/prod" });
    await screen.findByRole("table", { name: "Compaction jobs" });

    trigger.click();
    expect(await screen.findByRole("alertdialog", { name: "Force unlock acme/infra/prod?" })).toBeTruthy();

    failLocks = true;
    failJobs = true;
    await client.refetchQueries({ queryKey: ["admin", "operations"] });

    expect(await screen.findByText("Could not refresh active locks")).toBeTruthy();
    expect(await screen.findByText("Could not refresh compaction jobs")).toBeTruthy();
    expect(screen.getByText(/locks poll timeout/)).toBeTruthy();
    expect(screen.getByText(/jobs poll timeout/)).toBeTruthy();
    expect(screen.queryByText("Could not load active locks")).toBeNull();
    expect(screen.queryByText("Could not load compaction jobs")).toBeNull();
    expect(screen.getByRole("table", { name: "Active locks" })).toBeTruthy();
    expect(screen.getByRole("table", { name: "Compaction jobs" })).toBeTruthy();
    expect(screen.getByRole("alertdialog", { name: "Force unlock acme/infra/prod?" })).toBeTruthy();

    screen.getByRole("button", { name: "Cancel" }).click();
    await waitFor(() => expect(screen.queryByRole("alertdialog")).toBeNull());

    const labels = namedControls();
    expect(labels).toContain("Retry refreshing locks");
    expect(labels).toContain("Retry refreshing compaction jobs");
    expect(new Set(labels).size, "control names are unique").toBe(labels.length);

    failLocks = false;
    failJobs = false;
    const retried = await agent.act({
      steps: [
        { ref: "Retry refreshing locks", action: "press" },
        { ref: "Retry refreshing compaction jobs", action: "press" },
      ],
    });
    expect(retried.ok, retried.error?.message).toBe(true);
    await waitFor(() => {
      expect(screen.queryByText("Could not refresh active locks")).toBeNull();
      expect(screen.queryByText("Could not refresh compaction jobs")).toBeNull();
    });
  });
});
