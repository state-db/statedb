import { afterEach, describe, expect, mock, spyOn, test } from "bun:test";
import { cleanup, render, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { createAgent } from "@ui-sdk/react/agent";
import { toast } from "@ui-sdk/react/toast";
import { useState } from "react";

import { PULUMI_SECRET_SIG, PULUMI_SIG_KEY } from "@/components/console/SecretBadge";
import { StackActivityView } from "@/components/stack/StackActivityPanel";
import type { StackTab } from "@/components/stack/stack-model";
import type { PulumiResource, StackDetail, UpdateHistoryPage, Workspace } from "@/lib/api";
import { StackDetailView } from "@/routes/stack-detail";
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
  window.localStorage.clear();
});

const STACK_URN = "urn:pulumi:prod::platform::pulumi:pulumi:Stack::platform-prod";
const VPC_URN = "urn:pulumi:prod::platform::awsx:ec2:Vpc::core-vpc";
const BUCKET_URN = "urn:pulumi:prod::platform::aws:s3/bucket:Bucket::assets-bucket";
const RANDOM_URN = "urn:pulumi:prod::platform::random:index/randomId:RandomId::bucket-suffix";

function makeStackDetail(overrides: Partial<StackDetail> = {}): StackDetail {
  return {
    id: "11111111-2222-3333-4444-555555555555",
    workspaceId: "ws-platform-prod",
    createdAt: "2026-06-01T10:00:00Z",
    org: "acme",
    project: "platform",
    name: "prod",
    version: 14,
    resourceCount: 4,
    pulumiVersion: "3.234.0",
    tags: { env: "prod", team: "core" },
    baseSnapshotVersion: 10,
    journalEntriesSinceCompaction: 12,
    lock: null,
    lastUpdate: {
      id: "upd-14",
      kind: "update",
      status: "succeeded",
      startedAt: "2026-11-30T15:00:00Z",
      version: 14,
      actor: {
        kind: "human",
        principalId: "user-1",
        credentialId: null,
        displayName: "Ada Lovelace",
        email: "ada@acme.test",
        fallback: "user:1",
        accessProfile: null,
        revoked: false,
      },
    },
    resources: [
      {
        urn: STACK_URN,
        type: "pulumi:pulumi:Stack",
        custom: false,
        outputs: {
          bucketName: "assets-bucket-9f2a",
          endpointConfig: { host: "cdn.acme.test", tls: true },
          dbPassword: {
            [PULUMI_SIG_KEY]: PULUMI_SECRET_SIG,
            ciphertext: "v1:never-show-this-secret",
          },
        },
      },
      {
        urn: VPC_URN,
        type: "awsx:ec2:Vpc",
        custom: false,
        parent: STACK_URN,
        inputs: { cidrBlock: "10.0.0.0/16" },
        outputs: { cidrBlock: "10.0.0.0/16", vpcId: "vpc-0abc123" },
        created: "2026-06-01T10:01:00Z",
        modified: "2026-10-01T10:01:00Z",
      },
      {
        urn: BUCKET_URN,
        type: "aws:s3/bucket:Bucket",
        custom: true,
        parent: VPC_URN,
        dependencies: [RANDOM_URN],
        inputs: { acl: "private", replicas: 2, __internal: { rev: "1" } },
        outputs: {
          acl: "private",
          replicas: 3,
          arn: "arn:aws:s3:::assets-bucket-9f2a",
          __internal: { rev: "1" },
        },
        created: "2026-06-01T10:02:00Z",
        modified: "2026-11-30T15:01:00Z",
      },
      {
        urn: RANDOM_URN,
        type: "random:index/randomId:RandomId",
        custom: true,
        parent: STACK_URN,
        inputs: { byteLength: 4 },
        outputs: { byteLength: 4, hex: "9f2a11bc" },
        created: "2026-06-01T10:00:30Z",
        modified: "2026-06-01T10:00:30Z",
      },
    ],
    ...overrides,
  };
}

const SAMPLE_ACTIVITY: UpdateHistoryPage = {
  page: 1,
  pageSize: 20,
  total: 2,
  updates: [
    {
      id: "upd-14",
      version: 14,
      kind: "update",
      status: "succeeded",
      message: "Roll out bucket policy",
      summary: { resourceChanges: { create: 1, update: 2 } },
      actor: {
        kind: "human",
        principalId: "user-1",
        credentialId: null,
        displayName: "Ada Lovelace",
        email: "ada@acme.test",
        fallback: "user:1",
        accessProfile: null,
        revoked: false,
      },
      startedAt: "2026-11-30T15:00:00Z",
      endedAt: "2026-11-30T15:00:42Z",
    },
    {
      id: "prev-1",
      version: null,
      kind: "preview",
      status: "failed",
      message: "Dry run failed on validation",
      summary: { resourceChanges: { delete: 1 } },
      actor: null,
      startedAt: "2026-11-29T12:00:00Z",
      endedAt: "2026-11-29T12:00:15Z",
    },
  ],
};

async function renderStack({
  detail = makeStackDetail(),
  initialTab = "resources",
  isAdmin = true,
  siblingStacks = [],
  onSelectStack = mock(() => {}),
  onForceUnlock = mock(() => {}),
  onCompact = mock(() => {}),
  onDeleteStack = mock(() => {}),
  onOpenRun = mock(() => {}),
}: {
  detail?: StackDetail;
  initialTab?: StackTab;
  isAdmin?: boolean;
  siblingStacks?: Workspace[];
  onSelectStack?: (stackName: string) => void;
  onForceUnlock?: () => void;
  onCompact?: () => void;
  onDeleteStack?: () => void;
  onOpenRun?: (row: UpdateHistoryPage["updates"][number]) => void;
} = {}) {
  function Harness() {
    const [tab, setTab] = useState<StackTab>(initialTab);
    const [kind, setKind] = useState("all");
    const [status, setStatus] = useState("all");
    const [page, setPage] = useState(1);

    const filteredUpdates = SAMPLE_ACTIVITY.updates.filter(
      (u) => (kind === "all" || u.kind === kind) && (status === "all" || u.status === status),
    );

    return (
      <StackDetailView
        detail={detail}
        tab={tab}
        onTabChange={setTab}
        isAdmin={isAdmin}
        siblingStacks={siblingStacks}
        onSelectStack={onSelectStack}
        onRefresh={() => {}}
        onForceUnlock={onForceUnlock}
        onCompact={onCompact}
        onDeleteStack={onDeleteStack}
        activitySlot={
          <StackActivityView
            data={{ ...SAMPLE_ACTIVITY, updates: filteredUpdates, total: filteredUpdates.length }}
            isLoading={false}
            error={null}
            page={page}
            kind={kind}
            status={status}
            onPageChange={setPage}
            onKindChange={setKind}
            onStatusChange={setStatus}
            onRetry={() => {}}
            onRefresh={() => {}}
            onOpenRun={onOpenRun}
          />
        }
      />
    );
  }

  const { Provider } = createTestRouter(() => <Harness />);
  render(<Provider />);
  await screen.findByRole("heading", { name: "prod" });
  return { onSelectStack, onForceUnlock, onCompact, onDeleteStack, onOpenRun };
}

function assertEveryControlNamed() {
  const entries = agent
    .snapshot()
    .filter(
      (entry) =>
        !entry.offPage && entry.component !== "more" && entry.component !== "closed",
    );
  for (const entry of entries) {
    expect(entry.label, `${entry.component} ${entry.ref} has no name`).toBeTruthy();
  }
  return entries;
}

async function agentAct(steps: Parameters<typeof agent.act>[0]["steps"]) {
  return agent.act({ steps });
}

describe("Stack detail workspace", () => {
  test("names controls and lets an agent filter inventory, switch to hierarchy, and open outputs", async () => {
    await renderStack();

    const labels = assertEveryControlNamed().map((entry) => entry.label);
    for (const label of [
      "Stack actions",
      "Stack sections",
      "Filter resources",
      "Filter by provider",
      "Filter by resource kind",
      "Resource view",
    ]) {
      expect(labels, `${label} is missing from snapshot`).toContain(label);
    }

    const filter = await agentAct([{ ref: "Filter resources", action: "setValue", args: ["assets-bucket"] }]);
    expect(filter.ok, filter.error?.message).toBe(true);
    expect(screen.getByRole("button", { name: "Inspect assets-bucket" })).toBeTruthy();
    expect(screen.queryByRole("button", { name: "Inspect bucket-suffix" })).toBeNull();

    const tree = await agentAct([{ ref: "Resource view", action: "setValue", args: ["Tree"] }]);
    expect(tree.ok, tree.error?.message).toBe(true);
    const hierarchy = screen.getByRole("tree", { name: "Resource hierarchy" });
    expect(within(hierarchy).getByRole("treeitem", { name: /^core-vpc/ })).toBeTruthy();
    expect(within(hierarchy).getByRole("treeitem", { name: /^assets-bucket/ })).toBeTruthy();
    assertEveryControlNamed();

    const outputs = await agentAct([{ ref: "Stack sections", action: "select", args: ["Outputs"] }]);
    expect(outputs.ok, outputs.error?.message).toBe(true);
    expect(screen.getByText("bucketName")).toBeTruthy();
    expect(document.body.textContent).not.toContain("never-show-this-secret");
    assertEveryControlNamed();
  });

  test("keeps pending-delete copies of a replaced resource distinct from the live resource", async () => {
    const user = userEvent.setup();
    const errors = spyOn(console, "error");
    const warnings = spyOn(console, "warn");
    const live = makeStackDetail().resources;
    const pendingDelete = (urn: string, outputs: PulumiResource["outputs"]): PulumiResource => ({
      ...live.find((resource) => resource.urn === urn)!,
      outputs,
      delete: true,
    });
    await renderStack({
      detail: makeStackDetail({
        resources: [
          ...live,
          pendingDelete(RANDOM_URN, { byteLength: 4, hex: "0ld0ld00" }),
          pendingDelete(VPC_URN, { vpcId: "vpc-0old" }),
        ],
      }),
    });

    await user.click(screen.getByRole("button", { name: "Inspect pending-delete copy of bucket-suffix" }));
    expect(await screen.findByText("0ld0ld00")).toBeTruthy();
    await user.keyboard("{Escape}");
    await user.click(await screen.findByRole("button", { name: "Inspect bucket-suffix" }));
    expect(await screen.findByText("9f2a11bc")).toBeTruthy();
    await user.keyboard("{Escape}");

    await user.click(await screen.findByRole("button", { name: "Inspect platform-prod" }));
    const stack = await screen.findByRole("dialog", { name: "platform-prod" });
    await user.click(within(stack).getByRole("tab", { name: "Relationships" }));
    await user.click(screen.getByRole("button", { name: "Open pending-delete copy of core-vpc" }));
    const oldVpc = await screen.findByRole("dialog", { name: "core-vpc" });
    expect(within(oldVpc).getByText("Pending delete")).toBeTruthy();
    await user.click(within(oldVpc).getByRole("tab", { name: "Properties" }));
    expect(within(oldVpc).getByText("vpc-0old")).toBeTruthy();
    await user.keyboard("{Escape}");

    const tree = await agentAct([{ ref: "Resource view", action: "setValue", args: ["Tree"] }]);
    expect(tree.ok, tree.error?.message).toBe(true);
    const hierarchy = screen.getByRole("tree", { name: "Resource hierarchy" });
    expect(within(hierarchy).getAllByRole("treeitem", { name: /^bucket-suffix/ })).toHaveLength(1);
    expect(within(hierarchy).getByRole("treeitem", { name: "pending-delete copy of bucket-suffix" })).toBeTruthy();
    expect(within(hierarchy).getAllByRole("treeitem", { name: /^core-vpc/ })).toHaveLength(1);
    expect(within(hierarchy).getByRole("treeitem", { name: "pending-delete copy of core-vpc" })).toBeTruthy();
    expect(within(hierarchy).getAllByRole("treeitem", { name: /^assets-bucket/ })).toHaveLength(1);

    const duplicateKeys = [...errors.mock.calls, ...warnings.mock.calls]
      .map((args) => args.map(String).join(" "))
      .filter((message) => /same key|share the key/.test(message));
    expect(duplicateKeys).toEqual([]);
  });

  test("compares property inputs and outputs and follows relationships in the narrow inspector", async () => {
    const user = userEvent.setup();
    await renderStack();
    await user.click(screen.getByRole("button", { name: "Inspect assets-bucket" }));
    const inspector = await screen.findByRole("dialog", { name: "assets-bucket" });
    expect(within(inspector).getByText("arn:aws:s3:::assets-bucket-9f2a")).toBeTruthy();
    expect(within(inspector).getByText("Input differs")).toBeTruthy();
    expect(within(inspector).getByText("2", { selector: "pre" })).toBeTruthy();
    expect(within(inspector).getByText("3", { selector: "pre" })).toBeTruthy();

    await user.click(within(inspector).getByRole("button", { name: "Toggle internal properties" }));
    expect(within(inspector).getByText("__internal")).toBeTruthy();

    await user.click(within(inspector).getByRole("tab", { name: "Relationships" }));
    await user.click(screen.getByRole("button", { name: "Open bucket-suffix" }));
    expect(await screen.findByRole("dialog", { name: "bucket-suffix" })).toBeTruthy();
    expect(screen.getByText("Used by (1)")).toBeTruthy();

    await user.click(screen.getByRole("button", { name: "Back to assets-bucket" }));
    expect(await screen.findByRole("dialog", { name: "assets-bucket" })).toBeTruthy();

    await user.keyboard("{Escape}");
    await waitFor(() => expect(screen.queryByRole("dialog", { name: "assets-bucket" })).toBeNull());
  });

  test("keeps the inventory accessible while inspecting a resource in a wide workspace", async () => {
    const user = userEvent.setup();
    Object.defineProperty(HTMLElement.prototype, "clientWidth", { configurable: true, get: () => 1_024 });
    try {
      await renderStack();
    } finally {
      Reflect.deleteProperty(HTMLElement.prototype, "clientWidth");
    }
    expect(await screen.findByRole("separator", { name: "Resize resource inspector" })).toBeTruthy();

    const opened = await agentAct([{ ref: "Inspect assets-bucket", action: "press" }]);
    expect(opened.ok, opened.error?.message).toBe(true);
    expect(screen.getByRole("complementary", { name: "assets-bucket" })).toBeTruthy();
    expect(screen.getByRole("button", { name: "Inspect assets-bucket" }).getAttribute("aria-current")).toBe("true");
    expect(screen.queryByRole("dialog")).toBeNull();

    await user.click(screen.getByRole("button", { name: "Inspect bucket-suffix" }));
    expect(screen.getByRole("complementary", { name: "bucket-suffix" })).toBeTruthy();
    assertEveryControlNamed();
  });

  test("filters activity and opens a matching run", async () => {
    const { onOpenRun } = await renderStack({ initialTab: "activity" });
    const filtered = await agentAct([{ ref: "Filter activity by status", action: "setValue", args: ["failed"] }]);
    expect(filtered.ok, filtered.error?.message).toBe(true);
    expect(screen.getByText("Dry run failed on validation")).toBeTruthy();
    expect(screen.queryByText("Roll out bucket policy")).toBeNull();

    const opened = await agentAct([{ ref: "Open run Preview", action: "press" }]);
    expect(opened.ok, opened.error?.message).toBe(true);
    expect(onOpenRun).toHaveBeenCalledWith(SAMPLE_ACTIVITY.updates[1]);
  });

  test("links a live preview and confirms force unlock against the displayed lease", async () => {
    const base = makeStackDetail();
    const { onForceUnlock } = await renderStack({
      initialTab: "settings",
      detail: makeStackDetail({
        lastUpdate: { ...base.lastUpdate!, id: "preview-15", kind: "preview", version: null, status: "in-progress" },
        lock: { lockId: "lock-99", lockedBy: "user-1", lockedAt: "2026-12-01T00:00:00Z" },
      }),
    });
    expect(screen.getByRole("link", { name: "Preview in progress" }).getAttribute("href")).toEndWith("/previews/preview-15");
    expect(screen.getByText(/reflect checkpoint v14/)).toBeTruthy();
    expect(screen.getByRole("button", { name: "Compact now" }).hasAttribute("disabled")).toBe(true);
    expect(screen.getByRole("button", { name: "Delete stack" }).hasAttribute("disabled")).toBe(true);
    assertEveryControlNamed();

    const steps = [{ ref: "Force unlock", action: "press", args: ["Confirm force unlock"] }];
    expect((await agentAct(steps)).ok).toBe(false);
    expect(onForceUnlock).not.toHaveBeenCalled();

    approveConfirm = true;
    const confirmed = await agentAct(steps);
    expect(confirmed.ok, confirmed.error?.message).toBe(true);
    expect(onForceUnlock).toHaveBeenCalledWith("lock-99");
  });

  test("requires a stack name and human approval to delete an empty stack", async () => {
    const { onDeleteStack, onCompact } = await renderStack({
      initialTab: "settings",
      detail: makeStackDetail({ resources: [], resourceCount: 0 }),
    });

    const compacted = await agentAct([{ ref: "Compact now", action: "press" }]);
    expect(compacted.ok, compacted.error?.message).toBe(true);
    expect(onCompact).toHaveBeenCalledTimes(1);

    const opened = await agentAct([{ ref: "Delete stack", action: "press" }]);
    expect(opened.ok, opened.error?.message).toBe(true);
    expect(screen.getByRole("button", { name: "Delete permanently" }).hasAttribute("disabled")).toBe(true);

    const entered = await agentAct([{ ref: "Confirm stack name", action: "setValue", args: ["prod"] }]);
    expect(entered.ok, entered.error?.message).toBe(true);
    const steps = [{ ref: "Delete prod permanently?", action: "press", args: ["Delete permanently"] }];
    expect((await agentAct(steps)).ok).toBe(false);
    expect(onDeleteStack).not.toHaveBeenCalled();

    approveConfirm = true;
    const confirmed = await agentAct(steps);
    expect(confirmed.ok, confirmed.error?.message).toBe(true);
    expect(onDeleteStack).toHaveBeenCalledTimes(1);
  });

  test("supports navigation to sibling stacks", async () => {
    const user = userEvent.setup();
    const { onSelectStack } = await renderStack({
      siblingStacks: [{
        id: "ws-2",
        kind: "pulumi",
        org: "acme",
        project: "platform",
        projectCreatedAt: "2026-06-01T10:00:00Z",
        stack: "staging",
        version: 9,
        resourceCount: 3,
        lastUpdate: null,
        lock: null,
      }],
    });

    await user.click(screen.getByRole("button", { name: "Switch stack" }));
    await user.click(await screen.findByRole("menuitem", { name: /staging/ }));
    expect(onSelectStack).toHaveBeenCalledWith("staging");
  });

  test("redacts secrets from the downloadable state JSON", async () => {
    const user = userEvent.setup();
    const fetchState = spyOn(globalThis, "fetch").mockResolvedValue(new Response(JSON.stringify({
      version: 3,
      deployment: {
        resources: makeStackDetail().resources,
        secrets_providers: { state: { encryptedkey: "provider-ciphertext" } },
      },
    })));
    const createUrl = spyOn(URL, "createObjectURL").mockReturnValue("blob:state");
    spyOn(URL, "revokeObjectURL").mockImplementation(() => {});
    const download = spyOn(HTMLAnchorElement.prototype, "click").mockImplementation(() => {});

    await renderStack();
    await user.click(screen.getByRole("button", { name: "Download state" }));

    await waitFor(() => expect(download).toHaveBeenCalledTimes(1));
    expect(fetchState).toHaveBeenCalledWith("/api/workspaces/acme/platform/prod/export", expect.anything());
    const blob = createUrl.mock.calls[0][0];
    expect(blob).toBeInstanceOf(Blob);
    const state = await (blob as Blob).text();
    expect(state).toContain('"dbPassword": "[secret]"');
    expect(state).toContain("assets-bucket-9f2a");
    expect(state).not.toContain("never-show-this-secret");
    expect(state).not.toContain("provider-ciphertext");
  });
});
