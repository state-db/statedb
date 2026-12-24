import { afterEach, describe, expect, mock, spyOn, test } from "bun:test";
import { focusManager, QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { cleanup, render, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { createAgent } from "@ui-sdk/react/agent";
import { toast } from "@ui-sdk/react/toast";
import { useState } from "react";

import { SdkToaster } from "@/components/sdk/controls";
import type { StackTab } from "@/components/stack/stack-model";
import { api, type ActivityActor, type StackDetail, type StateHistoryPage, type StateVersionRow } from "@/lib/api";
import { StackDetailView } from "@/routes/stack-detail";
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
  approveConfirm = false;
});

const ADA: ActivityActor = {
  kind: "human",
  principalId: "user-1",
  credentialId: null,
  displayName: "Ada Lovelace",
  email: "ada@acme.test",
  fallback: "user:1",
  accessProfile: null,
  revoked: false,
};

function detail(overrides: Partial<StackDetail> = {}): StackDetail {
  return {
    id: "11111111-2222-3333-4444-555555555555",
    workspaceId: "ws-prod",
    createdAt: "2026-06-01T10:00:00Z",
    org: "acme",
    project: "platform",
    name: "prod",
    version: 3,
    resourceCount: 2,
    pulumiVersion: "3.234.0",
    tags: {},
    baseSnapshotVersion: 1,
    journalEntriesSinceCompaction: 0,
    canRename: true,
    lock: null,
    lastUpdate: null,
    resources: [],
    ...overrides,
  };
}

function row(version: number, overrides: Partial<StateVersionRow> = {}): StateVersionRow {
  return {
    version,
    serial: null,
    createdAt: `2026-12-0${version}T10:00:00Z`,
    updateId: `00000000-0000-0000-0000-00000000000${version}`,
    resourceCount: version,
    restoredFrom: null,
    downloadable: true,
    actor: ADA,
    ...overrides,
  };
}

function page(versions: StateVersionRow[], canRestore = true): StateHistoryPage {
  return { versions, page: 1, pageSize: 50, total: versions.length, canRestore };
}

async function renderHistory(stack: StackDetail = detail()) {
  function Harness() {
    const [tab, setTab] = useState<StackTab>("history");
    return (
      <StackDetailView
        detail={stack}
        tab={tab}
        onTabChange={setTab}
        isAdmin={false}
        onForceUnlock={() => {}}
        onCompact={() => {}}
        onDeleteStack={() => {}}
      />
    );
  }
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const { Provider } = createTestRouter(() => (
    <QueryClientProvider client={client}>
      <Harness />
      <SdkToaster />
    </QueryClientProvider>
  ));
  render(<Provider />);
  await screen.findByRole("list", { name: "State versions" });
}

describe("State history", () => {
  test("lists versions with their run, serial, and resource count", async () => {
    spyOn(api.workspaces, "stateVersions").mockResolvedValue(
      page([row(2, { serial: 8, restoredFrom: 1 }), row(1, { serial: 7, resourceCount: null })]),
    );
    await renderHistory(detail({ kind: "tofu", project: "default" }));

    const labels = assertNoLabelCollisions(agent).map((entry) => entry.label);
    expect(labels).toContain("Download version 1 of prod");
    expect(labels).toContain("Restore version 1 of prod…");
    expect(labels).not.toContain("Restore version 2 of prod…");
    expect(screen.getByText("Current")).toBeTruthy();
    expect(screen.getByText("Restored from v1")).toBeTruthy();
    expect(screen.getByText("serial 8")).toBeTruthy();
    expect(screen.getByText("resources unknown")).toBeTruthy();
    const run = screen.getByRole("link", { name: "Open the run that wrote version 1 of prod" });
    expect(run.getAttribute("href")).toBe("/console/acme/-/workspaces/prod/runs/1");
  });

  test("offers no download for a version the server cannot read", async () => {
    spyOn(api.workspaces, "stateVersions").mockResolvedValue(
      page([row(2, { downloadable: false, resourceCount: null }), row(1)]),
    );
    await renderHistory(detail({ kind: "tofu", project: "default" }));
    expect(screen.queryByRole("button", { name: "Download version 2 of prod" })).toBeNull();
    expect(screen.getByText("Not downloadable: the state is encrypted")).toBeTruthy();
    expect(screen.getByRole("button", { name: "Download version 1 of prod" })).toBeTruthy();
  });

  test("hides restore from callers who cannot restore", async () => {
    spyOn(api.workspaces, "stateVersions").mockResolvedValue(page([row(2), row(1)], false));
    await renderHistory();
    expect(screen.queryByRole("button", { name: /^Restore version/ })).toBeNull();
    expect(screen.getByRole("button", { name: "Download version 1 of prod" })).toBeTruthy();
    expect(screen.queryByText(/serial/)).toBeNull();
  });

  test("downloads a version with secrets redacted", async () => {
    spyOn(api.workspaces, "stateVersions").mockResolvedValue(page([row(2), row(1)]));
    const fetchVersion = spyOn(api.workspaces, "downloadStateVersion").mockResolvedValue({
      version: 1,
      deployment: { secrets_providers: { state: { encryptedkey: "provider-ciphertext" } }, resources: [] },
    });
    const createUrl = spyOn(URL, "createObjectURL").mockReturnValue("blob:state");
    spyOn(URL, "revokeObjectURL").mockImplementation(() => {});
    const download = spyOn(HTMLAnchorElement.prototype, "click").mockImplementation(function (this: HTMLAnchorElement) {
      expect(this.download).toBe("platform-prod-v1.redacted.json");
    });
    await renderHistory();

    const pressed = await agent.act({ steps: [{ ref: "Download version 1 of prod", action: "press" }] });
    expect(pressed.ok, pressed.error?.message).toBe(true);
    await waitFor(() => expect(download).toHaveBeenCalledTimes(1));
    expect(fetchVersion).toHaveBeenCalledWith("acme", "platform", "prod", 1);
    const state = await (createUrl.mock.calls[0][0] as Blob).text();
    expect(state).not.toContain("provider-ciphertext");
  });

  test("shows what a restore changes and restores only with approval", async () => {
    const history = spyOn(api.workspaces, "stateVersions")
      .mockResolvedValueOnce(page([row(2), row(1)]))
      .mockResolvedValue(page([row(3, { restoredFrom: 1 }), row(2), row(1)]));
    spyOn(api.workspaces, "restorePreview").mockResolvedValue({ added: 1, removed: 2, changed: 0, refusal: null, currentVersion: 2, currentState: "2:5" });
    const restore = spyOn(api.workspaces, "restoreStateVersion").mockResolvedValue({ version: 3 });
    await renderHistory();

    const opened = await agent.act({ steps: [{ ref: "Restore version 1 of prod…", action: "press" }] });
    expect(opened.ok, opened.error?.message).toBe(true);
    await screen.findByText("+1 added");
    expect(screen.getByText("-2 removed")).toBeTruthy();
    const confirm = screen.getByRole("button", { name: "Restore state" });
    expect(confirm.getAttribute("data-agent-confirm")).toBe("Restore acme / platform / prod to version 1");

    const steps = [{ ref: "Restore prod to version 1?", action: "press", args: ["Restore state"] }];
    expect((await agent.act({ steps })).ok).toBe(false);
    expect(restore).not.toHaveBeenCalled();

    approveConfirm = true;
    const confirmed = await agent.act({ steps });
    expect(confirmed.ok, confirmed.error?.message).toBe(true);
    expect(restore).toHaveBeenCalledWith("acme", "platform", "prod", 1, "2:5");
    await screen.findByText("Restored version 1 as version 3");
    await screen.findByRole("link", { name: "Open the run that wrote version 3 of prod" });
    expect(history).toHaveBeenCalledTimes(2);
  });

  test("restores against the state the dialog showed, even after the window regains focus", async () => {
    spyOn(api.workspaces, "stateVersions").mockResolvedValue(page([row(2), row(1)]));
    const preview = spyOn(api.workspaces, "restorePreview")
      .mockResolvedValueOnce({ added: 1, removed: 0, changed: 0, refusal: null, currentVersion: 2, currentState: "2:5" })
      .mockResolvedValue({ added: 0, removed: 3, changed: 0, refusal: null, currentVersion: 3, currentState: "3:9" });
    const restore = spyOn(api.workspaces, "restoreStateVersion").mockResolvedValue({ version: 4 });
    await renderHistory();

    await agent.act({ steps: [{ ref: "Restore version 1 of prod…", action: "press" }] });
    await screen.findByText("+1 added");
    focusManager.setFocused(false);
    focusManager.setFocused(true);
    await new Promise((resolve) => setTimeout(resolve, 20));
    focusManager.setFocused(undefined);
    expect(preview).toHaveBeenCalledTimes(1);
    expect(screen.getByText("+1 added")).toBeTruthy();

    approveConfirm = true;
    const confirmed = await agent.act({
      steps: [{ ref: "Restore prod to version 1?", action: "press", args: ["Restore state"] }],
    });
    expect(confirmed.ok, confirmed.error?.message).toBe(true);
    expect(restore).toHaveBeenCalledWith("acme", "platform", "prod", 1, "2:5");
  });

  test("compares again each time the restore dialog opens", async () => {
    const user = userEvent.setup();
    spyOn(api.workspaces, "stateVersions").mockResolvedValue(page([row(2), row(1)]));
    const preview = spyOn(api.workspaces, "restorePreview")
      .mockResolvedValueOnce({ added: 1, removed: 0, changed: 0, refusal: null, currentVersion: 2, currentState: "2:5" })
      .mockResolvedValue({ added: 0, removed: 3, changed: 0, refusal: null, currentVersion: 3, currentState: "3:9" });
    await renderHistory();

    const trigger = screen.getByRole("button", { name: "Restore version 1 of prod…" });
    await user.click(trigger);
    await screen.findByText("+1 added");
    await user.keyboard("{Escape}");
    await waitFor(() => expect(screen.queryByText("+1 added")).toBeNull());
    await user.click(trigger);
    await screen.findByText("-3 removed");
    expect(preview).toHaveBeenCalledTimes(2);
  });

  test("explains a refused restore and keeps the confirm button disabled", async () => {
    spyOn(api.workspaces, "stateVersions").mockResolvedValue(page([row(2), row(1)]));
    spyOn(api.workspaces, "restorePreview").mockResolvedValue({
      added: 0,
      removed: 0,
      changed: 0,
      refusal: "the stack was renamed after version 1, so its resource URNs name the old stack",
      currentVersion: 2,
      currentState: "2:5",
    });
    const restore = spyOn(api.workspaces, "restoreStateVersion");
    await renderHistory();

    await agent.act({ steps: [{ ref: "Restore version 1 of prod…", action: "press" }] });
    await screen.findByText(/resource URNs name the old stack/);
    expect(screen.getByText("Version 1 cannot be restored")).toBeTruthy();
    expect(screen.getByRole("button", { name: "Restore state" }).hasAttribute("disabled")).toBe(true);
    expect(restore).not.toHaveBeenCalled();
  });

  test("opens and closes the restore dialog from the keyboard", async () => {
    const user = userEvent.setup();
    spyOn(api.workspaces, "stateVersions").mockResolvedValue(page([row(2), row(1)]));
    spyOn(api.workspaces, "restorePreview").mockResolvedValue({ added: 0, removed: 0, changed: 1, refusal: null, currentVersion: 2, currentState: "2:5" });
    await renderHistory();

    const trigger = screen.getByRole("button", { name: "Restore version 1 of prod…" });
    trigger.focus();
    await user.keyboard("{Enter}");
    await screen.findByText("~1 changed");
    await user.keyboard("{Escape}");
    await waitFor(() => expect(screen.queryByText("~1 changed")).toBeNull());
    await waitFor(() => expect(document.activeElement).toBe(trigger));
  });
});
