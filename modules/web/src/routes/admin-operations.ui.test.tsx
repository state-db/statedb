import { afterEach, describe, expect, mock, spyOn, test } from "bun:test";
import { QueryClientProvider } from "@tanstack/react-query";
import { cleanup, render, screen, waitFor, within } from "@testing-library/react";
import { createAgent } from "@ui-sdk/react/agent";
import { toast } from "@ui-sdk/react/toast";

import { SdkToaster } from "@/components/sdk/controls";
import { focusRing } from "@/components/sdk/styles";
import { api, type AdminCompactionJob, type AdminLock } from "@/lib/api";
import { createQueryClient } from "@/lib/query-client";
import { AdminOperationsPage } from "@/routes/admin-operations";
import { assertNoLabelCollisions } from "@/test/agent";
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
  lock("prod", {
    lockId: "00000000-0000-0000-0000-0000lockprod",
    update: { id: "00000000-0000-0000-0000-0000updprod7", kind: "update", version: 7, preview: false },
  }),
  lock("prod-eu", {
    lockId: "00000000-0000-0000-0000-00lockprodeu",
    update: { id: "00000000-0000-0000-0000-000updprodeu", kind: "update", version: 8, preview: false },
  }),
  lock("staging", {
    lockId: "00000000-0000-0000-0000-0000lockstag",
    holder: { kind: "service", id: "s1", displayName: "deploy-bot", email: null, fallback: "deploy-bot" },
    update: { id: "00000000-0000-0000-0000-0000prevstag", kind: "preview", version: null, preview: true },
  }),
  lock("dev", {
    lockId: "00000000-0000-0000-0000-00000lockdev",
    holder: { kind: "service", id: "s2", displayName: "preview-bot", email: null, fallback: "preview-bot" },
    update: { id: "00000000-0000-0000-0000-00000prevdev", kind: "preview", version: null, preview: true },
  }),
];

const JOBS: AdminCompactionJob[] = [
  {
    id: "00000000-0000-0000-0000-00000000job1",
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
  {
    id: "00000000-0000-0000-0000-00000000job2",
    stackId: "stack-prod",
    org: "acme",
    project: "infra",
    stack: "prod",
    status: "completed",
    attempts: 1,
    errorMessage: null,
    createdAt: "2026-06-01T08:00:00Z",
    startedAt: "2026-06-01T08:00:02Z",
    completedAt: "2026-06-01T08:00:04Z",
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
  const { Provider, router } = createTestRouter(
    () => (
      <QueryClientProvider client={client}>
        <AdminOperationsPage />
        <SdkToaster />
      </QueryClientProvider>
    ),
    "/console/admin/operations",
  );
  render(<Provider />);
  return { client, locksSpy, jobsSpy, router };
}

function namedControls() {
  return assertNoLabelCollisions(agent).map((entry) => entry.label);
}

describe("Admin operations page", () => {
  test("names every control and shows lock and job details", async () => {
    const { router } = renderPage();
    await screen.findByRole("table", { name: "Active locks" });
    await screen.findByRole("table", { name: "Compaction jobs" });

    const labels = namedControls();
    for (const label of [
      "Open locked stack acme/infra/prod (#lockprod)",
      "Open locked stack acme/infra/prod-eu (#ckprodeu)",
      "Open locked stack acme/infra/staging (#lockstag)",
      "Open compaction stack acme/infra/prod (#0000job1)",
      "Open compaction stack acme/infra/prod (#0000job2)",
      "Open update #7 (#updprod7) for acme/infra/prod",
      "Open update #8 (#pdprodeu) for acme/infra/prod-eu",
      "Open preview (#prevstag) for acme/infra/staging",
      "Open preview (#0prevdev) for acme/infra/dev",
      "Force unlock acme/infra/prod (#lockprod)",
      "Force unlock acme/infra/prod-eu (#ckprodeu)",
      "Force unlock acme/infra/staging (#lockstag)",
      "Sort locks by Stack",
      "Sort locks by Locked by",
      "Sort jobs by Stack",
      "Sort jobs by Status",
    ]) {
      expect(labels, `${label} is missing from the snapshot`).toContain(label);
    }
    expect(new Set(labels).size, "control names are unique").toBe(labels.length);

    const stackLink = screen.getByRole("link", { name: "Open locked stack acme/infra/prod (#lockprod)" });
    expect(stackLink.getAttribute("href")).toBe("/console/acme/infra/prod");
    expect(stackLink.className).toContain(focusRing);

    const updateLink = screen.getByRole("link", { name: "Open update #7 (#updprod7) for acme/infra/prod" });
    expect(updateLink.getAttribute("href")).toBe("/console/acme/infra/prod/updates/7");
    expect(updateLink.className).toContain(focusRing);

    const previewLink = screen.getByRole("link", { name: "Open preview (#prevstag) for acme/infra/staging" });
    expect(previewLink.getAttribute("href")).toBe(
      "/console/acme/infra/staging/previews/00000000-0000-0000-0000-0000prevstag",
    );
    expect(previewLink.className).toContain(focusRing);

    const stagingRow = previewLink.closest("tr")!;
    expect(within(stagingRow).getByText("deploy-bot")).toBeTruthy();
    expect(within(stagingRow).getByText("service")).toBeTruthy();
    expect(screen.getByText("snapshot checksum mismatch")).toBeTruthy();

    const openStack = await agent.act({
      steps: [{ ref: "Open locked stack acme/infra/prod (#lockprod)", action: "press" }],
    });
    expect(openStack.ok, openStack.error?.message).toBe(true);
    await waitFor(() => expect(router.state.location.pathname).toBe("/console/acme/infra/prod"));

    const openUpdate = await agent.act({
      steps: [{ ref: "Open update #7 (#updprod7) for acme/infra/prod", action: "press" }],
    });
    expect(openUpdate.ok, openUpdate.error?.message).toBe(true);
    await waitFor(() => expect(router.state.location.pathname).toBe("/console/acme/infra/prod/updates/7"));

    const openPreview = await agent.act({
      steps: [{ ref: "Open preview (#prevstag) for acme/infra/staging", action: "press" }],
    });
    expect(openPreview.ok, openPreview.error?.message).toBe(true);
    await waitFor(() =>
      expect(router.state.location.pathname).toBe(
        "/console/acme/infra/staging/previews/00000000-0000-0000-0000-0000prevstag",
      ),
    );
  });

  test("shows a Terraform workspace lock, which has no update or expiry", async () => {
    renderPage({ locks: [lock("network", { update: null, expiresAt: "2126-06-01T10:00:00Z" })], jobs: [] });
    await screen.findByRole("table", { name: "Active locks" });

    expect(screen.getByText("Terraform lock")).toBeTruthy();
    expect(screen.getByText("When unlocked")).toBeTruthy();
    expect(namedControls()).toContain("Force unlock acme/infra/network (#-network)");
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

    const steps = [{ ref: "Force unlock acme/infra/staging (#lockstag)", action: "press", args: ["Release lock"] }];
    expect((await agent.act({ steps })).ok).toBe(false);
    expect(forceUnlock).not.toHaveBeenCalled();

    approveConfirm = true;
    const confirmed = await agent.act({ steps });
    expect(confirmed.ok, confirmed.error?.message).toBe(true);
    await waitFor(() => expect(forceUnlock).toHaveBeenCalledTimes(1));
    expect(forceUnlock.mock.calls[0].slice(0, 4)).toEqual([
      "acme",
      "infra",
      "staging",
      "00000000-0000-0000-0000-0000lockstag",
    ]);
    expect(await screen.findByText("acme/infra/staging unlocked")).toBeTruthy();
  });

  test("force unlocks a Terraform workspace through the sentinel project", async () => {
    const forceUnlock = spyOn(api.workspaces, "forceUnlock").mockImplementation(() => Promise.resolve());
    renderPage({ locks: [lock("network", { kind: "tofu", project: "default", update: null })], jobs: [] });
    await screen.findByRole("table", { name: "Active locks" });

    approveConfirm = true;
    const result = await agent.act({
      steps: [{ ref: "Force unlock acme/default/network (#-network)", action: "press", args: ["Release lock"] }],
    });
    expect(result.ok, result.error?.message).toBe(true);
    await waitFor(() => expect(forceUnlock).toHaveBeenCalledTimes(1));
    expect(forceUnlock.mock.calls[0].slice(0, 4)).toEqual(["acme", "-", "network", "lock-network"]);
  });

  test("reports a failed force unlock", async () => {
    spyOn(api.workspaces, "forceUnlock").mockImplementation(() => Promise.reject(new Error("lock already released")));
    renderPage();
    await screen.findByRole("table", { name: "Active locks" });

    approveConfirm = true;
    const result = await agent.act({
      steps: [{ ref: "Force unlock acme/infra/prod (#lockprod)", action: "press", args: ["Release lock"] }],
    });
    expect(result.ok, result.error?.message).toBe(true);
    expect(await screen.findByText("Could not force unlock stack")).toBeTruthy();
    expect(await screen.findByText("lock already released")).toBeTruthy();
  });

  test("cancel keeps the lock", async () => {
    const forceUnlock = spyOn(api.workspaces, "forceUnlock").mockImplementation(() => Promise.resolve());
    renderPage();
    const trigger = await screen.findByRole("button", { name: "Force unlock acme/infra/prod (#lockprod)" });

    trigger.click();
    const cancel = await screen.findByRole("button", { name: "Cancel" });
    expect(screen.getByRole("alertdialog", { name: "Confirm unlock of acme/infra/prod (#lockprod)?" })).toBeTruthy();
    namedControls();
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

    const trigger = await screen.findByRole("button", { name: "Force unlock acme/infra/prod (#lockprod)" });
    await screen.findByRole("table", { name: "Compaction jobs" });

    trigger.click();
    expect(await screen.findByRole("alertdialog", { name: "Confirm unlock of acme/infra/prod (#lockprod)?" })).toBeTruthy();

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
    expect(screen.getByRole("alertdialog", { name: "Confirm unlock of acme/infra/prod (#lockprod)?" })).toBeTruthy();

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
