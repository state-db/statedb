import { afterEach, describe, expect, mock, spyOn, test } from "bun:test";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import {
  createMemoryHistory,
  createRootRoute,
  createRoute,
  createRouter,
  Outlet,
  RouterProvider,
} from "@tanstack/react-router";
import { act, cleanup, render, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { createAgent } from "@ui-sdk/react/agent";
import { toast } from "@ui-sdk/react/toast";
import { useState } from "react";

import { PULUMI_SECRET_SIG, PULUMI_SIG_KEY } from "@/components/console/SecretBadge";
import { focusRing } from "@/components/sdk/styles";
import { StackActivityView } from "@/components/stack/StackActivityPanel";
import type { StackTab } from "@/components/stack/stack-model";
import { workspaceKindRules } from "@/components/stack/workspace-kind";
import { api, type PulumiResource, type RepositoryLink, type StackDetail, type UpdateHistoryPage, type Workspace } from "@/lib/api";
import { StackDetailPage, StackDetailView } from "@/routes/stack-detail";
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
    canRename: true,
    lock: null,
    lastUpdate: {
      id: "upd-14",
      githubRepository: "acme/platform",
      source: { "ci.pr.number": "418", "git.head": "6c22ef1" + "a".repeat(33) },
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
  total: 4,
  updates: [
    {
      id: "00000000-0000-0000-0000-0000000upd15",
      version: 15,
      kind: "update",
      status: "succeeded",
      message: "Rotate bucket suffix",
      summary: { resourceChanges: { replace: 2, same: 3 } },
      actor: null,
      startedAt: "2026-12-01T09:00:00Z",
      endedAt: "2026-12-01T09:00:05Z",
    },
    {
      id: "00000000-0000-0000-0000-0000000upd14",
      version: 14,
      kind: "update",
      status: "succeeded",
      message: "Roll out bucket policy",
      githubRepository: "acme/platform",
      source: { "ci.pr.number": "418", "git.head": "6c22ef1" + "a".repeat(33) },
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
      id: "00000000-0000-0000-0000-0000000prev1",
      version: null,
      kind: "preview",
      status: "failed",
      message: "Dry run failed on validation",
      githubRepository: "acme/platform",
      source: { "ci.pr.number": "418", "ci.pr.headSHA": "3c56297" + "b".repeat(33) },
      summary: { resourceChanges: { delete: 1 } },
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
      startedAt: "2026-11-29T12:00:00Z",
      endedAt: "2026-11-29T12:00:15Z",
    },
    {
      id: "00000000-0000-0000-0000-0000000prev2",
      version: null,
      kind: "preview",
      status: "succeeded",
      message: "Follow-up dry run",
      summary: null,
      actor: null,
      startedAt: "2026-11-28T12:00:00Z",
      endedAt: "2026-11-28T12:00:10Z",
    },
  ],
};

async function renderStack({
  detail = makeStackDetail(),
  initialTab = "resources",
  isAdmin = true,
  canReadAudit = false,
  siblingStacks = [],
  onSelectStack = mock(() => {}),
  onForceUnlock = mock(() => {}),
  onCompact = mock(() => {}),
  onDeleteStack = mock(() => {}),
  onSetRepository,
  activity = SAMPLE_ACTIVITY.updates,
}: {
  detail?: StackDetail;
  activity?: UpdateHistoryPage["updates"];
  initialTab?: StackTab;
  isAdmin?: boolean;
  canReadAudit?: boolean;
  siblingStacks?: Workspace[];
  onSelectStack?: (stackName: string) => void;
  onForceUnlock?: () => void;
  onCompact?: () => void;
  onDeleteStack?: () => void;
  onSetRepository?: (link: RepositoryLink) => Promise<unknown>;
} = {}) {
  let showDetail: (next: StackDetail) => void = () => {};
  function Harness() {
    const [current, setCurrent] = useState(detail);
    showDetail = setCurrent;
    const [tab, setTab] = useState<StackTab>(initialTab);
    const [kind, setKind] = useState("all");
    const [status, setStatus] = useState("all");
    const [page, setPage] = useState(1);

    const filteredUpdates = activity.filter(
      (u) => (kind === "all" || u.kind === kind) && (status === "all" || u.status === status),
    );

    return (
      <StackDetailView
        detail={current}
        tab={tab}
        onTabChange={setTab}
        isAdmin={isAdmin}
        canReadAudit={canReadAudit}
        siblingStacks={siblingStacks}
        onSelectStack={onSelectStack}
        onRefresh={() => {}}
        onForceUnlock={onForceUnlock}
        onCompact={onCompact}
        onDeleteStack={onDeleteStack}
        onSetRepository={onSetRepository}
        activitySlot={
          <StackActivityView
            org={detail.org}
            project={detail.project}
            stack={detail.name}
            workspaceKind={workspaceKindRules(detail.kind)}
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
          />
        }
      />
    );
  }

  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const { Provider, router } = createTestRouter(() => (
    <QueryClientProvider client={client}>
      <Harness />
    </QueryClientProvider>
  ));
  render(<Provider />);
  await screen.findByRole("heading", { name: "prod" });
  const rerender = (next: StackDetail) => act(() => showDetail(next));
  return { onSelectStack, onForceUnlock, onCompact, onDeleteStack, router, rerender };
}

function assertEveryControlNamed() {
  return assertNoLabelCollisions(agent);
}

async function agentAct(steps: Parameters<typeof agent.act>[0]["steps"]) {
  return agent.act({ steps });
}

describe("Stack detail workspace", () => {
  test("lets the workspace title row wrap so a long name keeps its width on a phone", async () => {
    await renderStack();

    const title = await screen.findByRole("heading", { level: 1 });
    // The title and its switcher form one unit that wraps as a whole among the badges.
    expect(title.parentElement?.parentElement?.className).toContain("flex-wrap");
  });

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
    expect(screen.getByRole("button", { name: "Inspect assets-bucket (aws:s3/bucket:Bucket)" })).toBeTruthy();
    expect(screen.queryByRole("button", { name: "Inspect bucket-suffix (random:index/randomId:RandomId)" })).toBeNull();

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

  test("links an owner to the stack's audit events", async () => {
    await renderStack({ canReadAudit: true });
    const link = screen.getByRole("link", { name: "View audit log for platform/prod" });
    const href = new URL(link.getAttribute("href") ?? "", "http://console.test");
    expect(href.pathname).toBe("/console/admin/audit");
    expect(href.searchParams.get("org")).toBe("acme");
    expect(href.searchParams.get("target")).toBe("platform/prod");
    expect(href.searchParams.get("targetId")).toBeTruthy();
  });

  test("hides the audit link from readers who cannot audit", async () => {
    await renderStack();
    expect(screen.queryByRole("link", { name: /^View audit log/ })).toBeNull();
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

    await user.click(
      screen.getByRole("button", {
        name: "Inspect pending-delete copy of bucket-suffix (random:index/randomId:RandomId)",
      }),
    );
    expect(await screen.findByText("0ld0ld00")).toBeTruthy();
    await user.keyboard("{Escape}");
    await user.click(
      await screen.findByRole("button", { name: "Inspect bucket-suffix (random:index/randomId:RandomId)" }),
    );
    expect(await screen.findByText("9f2a11bc")).toBeTruthy();
    await user.keyboard("{Escape}");

    await user.click(await screen.findByRole("button", { name: "Inspect platform-prod (pulumi:pulumi:Stack)" }));
    const stack = await screen.findByRole("dialog", { name: "Resource inspector: platform-prod" });
    await user.click(within(stack).getByRole("tab", { name: "Relationships" }));
    await user.click(
      screen.getByRole("button", { name: "Open dependent pending-delete copy of core-vpc (awsx:ec2:Vpc)" }),
    );
    const oldVpc = await screen.findByRole("dialog", { name: "Resource inspector: core-vpc" });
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
    const inspectTrigger = screen.getByRole("button", { name: "Inspect assets-bucket (aws:s3/bucket:Bucket)" });
    await user.click(inspectTrigger);
    const inspector = await screen.findByRole("dialog", { name: "Resource inspector: assets-bucket" });
    assertEveryControlNamed();
    expect(within(inspector).getByText("arn:aws:s3:::assets-bucket-9f2a")).toBeTruthy();
    expect(within(inspector).getByText("Input differs")).toBeTruthy();
    expect(within(inspector).getByText("2", { selector: "pre" })).toBeTruthy();
    expect(within(inspector).getByText("3", { selector: "pre" })).toBeTruthy();

    await user.click(within(inspector).getByRole("button", { name: "Toggle internal properties" }));
    expect(within(inspector).getByText("__internal")).toBeTruthy();

    await user.click(within(inspector).getByRole("tab", { name: "Relationships" }));
    await user.click(screen.getByRole("button", { name: "Open dependency bucket-suffix (random:index/randomId:RandomId)" }));
    expect(await screen.findByRole("dialog", { name: "Resource inspector: bucket-suffix" })).toBeTruthy();
    expect(screen.getByText("Used by (1)")).toBeTruthy();

    await user.click(screen.getByRole("button", { name: "Back to assets-bucket (aws:s3/bucket:Bucket)" }));
    expect(await screen.findByRole("dialog", { name: "Resource inspector: assets-bucket" })).toBeTruthy();

    await user.keyboard("{Escape}");
    await waitFor(() => expect(screen.queryByRole("dialog", { name: "Resource inspector: assets-bucket" })).toBeNull());
    await waitFor(() => expect(document.activeElement).toBe(inspectTrigger));
  });

  test("disambiguates resources that share a logical name or folded name in the list and inspector", async () => {
    const user = userEvent.setup();
    const sharedBucketUrn = "urn:pulumi:prod::platform::aws:s3/bucket:Bucket::assets";
    const sharedPolicyUrn = "urn:pulumi:prod::platform::aws:s3/bucketPolicy:BucketPolicy::assets";
    const hyphenUrn = "urn:pulumi:prod::platform::aws:lambda/function:Function::api-prod";
    const underscoreUrn = "urn:pulumi:prod::platform::aws:lambda/function:Function::api_prod";
    await renderStack({
      detail: makeStackDetail({
        resources: [
          { urn: STACK_URN, type: "pulumi:pulumi:Stack", custom: false },
          { urn: sharedBucketUrn, type: "aws:s3/bucket:Bucket", custom: true, parent: STACK_URN },
          {
            urn: sharedPolicyUrn,
            type: "aws:s3/bucketPolicy:BucketPolicy",
            custom: true,
            parent: STACK_URN,
            dependencies: [sharedBucketUrn],
          },
          { urn: hyphenUrn, type: "aws:lambda/function:Function", custom: true, parent: STACK_URN },
          { urn: underscoreUrn, type: "aws:lambda/function:Function", custom: true, parent: STACK_URN },
        ],
      }),
    });

    const labels = assertEveryControlNamed().map((entry) => entry.label);
    expect(labels).toContain("Inspect assets (aws:s3/bucket:Bucket)");
    expect(labels).toContain("Inspect assets (aws:s3/bucketPolicy:BucketPolicy)");
    expect(labels.filter((label) => label?.startsWith("Inspect api-prod (aws:lambda/function:Function) [#"))).toHaveLength(1);
    expect(labels.filter((label) => label?.startsWith("Inspect api_prod (aws:lambda/function:Function) [#"))).toHaveLength(1);

    await user.click(screen.getByRole("button", { name: "Inspect assets (aws:s3/bucketPolicy:BucketPolicy)" }));
    const inspector = await screen.findByRole("dialog", { name: "Resource inspector: assets" });
    await user.click(within(inspector).getByRole("tab", { name: "Relationships" }));
    expect(
      screen.getByRole("button", { name: "Open dependency assets (aws:s3/bucket:Bucket)" }),
    ).toBeTruthy();
    assertEveryControlNamed();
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

    const opened = await agentAct([{ ref: "Inspect assets-bucket (aws:s3/bucket:Bucket)", action: "press" }]);
    expect(opened.ok, opened.error?.message).toBe(true);
    expect(screen.getByRole("complementary", { name: "Resource inspector: assets-bucket" })).toBeTruthy();
    expect(
      screen.getByRole("button", { name: "Inspect assets-bucket (aws:s3/bucket:Bucket)" }).getAttribute("aria-current"),
    ).toBe("true");
    expect(screen.queryByRole("dialog")).toBeNull();

    await user.click(screen.getByRole("button", { name: "Inspect bucket-suffix (random:index/randomId:RandomId)" }));
    expect(screen.getByRole("complementary", { name: "Resource inspector: bucket-suffix" })).toBeTruthy();
    assertEveryControlNamed();
  });

  test("filters activity and renders semantic run links with unique labels", async () => {
    const { router } = await renderStack({ initialTab: "activity" });
    const labels = assertEveryControlNamed().map((entry) => entry.label);
    expect(screen.getByRole("tab", { name: "Runs" })).toBeTruthy();
    expect(screen.getByRole("tab", { name: "State history" })).toBeTruthy();
    expect(labels).toContain("Open run Update v14 (#000upd14)");
    expect(labels).toContain("Open run Preview (#000prev1)");
    expect(labels).toContain("Open run Preview (#000prev2)");
    expect(labels).toContain("Actor details for Ada Lovelace on Update v14 (#000upd14)");
    expect(labels).toContain("Actor details for Ada Lovelace on Preview (#000prev1)");

    // A run that only replaced resources shows the replacements, not "No changes".
    expect(screen.getByText("±2")).toBeTruthy();
    expect(screen.queryByText("No changes")).toBeNull();

    const updateLink = screen.getByRole("link", { name: "Open run Update v14 (#000upd14)" });
    expect(updateLink.getAttribute("href")).toBe("/console/acme/platform/prod/updates/14");
    expect(updateLink.className).toContain(focusRing);
    const pr = screen.getByRole("link", { name: /Open PR #418 in acme\/platform on Update v14/ });
    expect(pr.getAttribute("href")).toBe("https://github.com/acme/platform/pull/418");
    const commit = screen.getByRole("link", { name: /Open commit 6c22ef1 in acme\/platform on Update v14/ });
    expect(commit.getAttribute("href")).toBe("https://github.com/acme/platform/commit/6c22ef1" + "a".repeat(33));
    expect(screen.getByRole("link", { name: /Open commit 3c56297/ })).toBeTruthy();

    const filtered = await agentAct([{ ref: "Filter runs by status", action: "setValue", args: ["failed"] }]);
    expect(filtered.ok, filtered.error?.message).toBe(true);
    expect(screen.getByText("Dry run failed on validation")).toBeTruthy();
    expect(screen.queryByText("Roll out bucket policy")).toBeNull();

    const previewLink = screen.getByRole("link", { name: "Open run Preview (#000prev1)" });
    expect(previewLink.getAttribute("href")).toBe(
      "/console/acme/platform/prod/previews/00000000-0000-0000-0000-0000000prev1",
    );
    expect(previewLink.className).toContain(focusRing);
    assertEveryControlNamed();

    const opened = await agentAct([{ ref: "Open run Preview (#000prev1)", action: "press" }]);
    expect(opened.ok, opened.error?.message).toBe(true);
    await waitFor(() =>
      expect(router.state.location.pathname).toBe(
        "/console/acme/platform/prod/previews/00000000-0000-0000-0000-0000000prev1",
      ),
    );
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
    expect(screen.getByRole("link", { name: "Open active run Preview in progress" }).getAttribute("href")).toEndWith("/previews/preview-15");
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

  test("bases stack deletion eligibility on assembled resources rather than compacted resourceCount", async () => {
    await renderStack({
      initialTab: "settings",
      detail: makeStackDetail({ resources: [], resourceCount: 4 }),
    });
    expect(screen.getByRole("button", { name: "Delete stack" }).hasAttribute("disabled")).toBe(false);
    expect(screen.queryByText(/Destroy the stack’s resources/)).toBeNull();

    cleanup();

    await renderStack({
      initialTab: "settings",
      detail: makeStackDetail({
        resources: [{ urn: STACK_URN, type: "pulumi:pulumi:Stack", custom: false }],
        resourceCount: 1,
      }),
    });
    expect(screen.getByRole("button", { name: "Delete stack" }).hasAttribute("disabled")).toBe(false);
    expect(screen.queryByText(/Destroy the stack’s resources/)).toBeNull();

    cleanup();

    await renderStack({
      initialTab: "settings",
      detail: makeStackDetail({ resourceCount: 0 }),
    });
    expect(screen.getByRole("button", { name: "Delete stack" }).hasAttribute("disabled")).toBe(true);
    expect(screen.getByText(/Destroy the stack’s resources/)).toBeTruthy();
  });

  test("shows a Terraform workspace with its outputs, connect block, and no Pulumi-only controls", async () => {
    const root = "urn:tofu:prod::tofu:workspace::prod";
    await renderStack({
      initialTab: "settings",
      detail: makeStackDetail({
        kind: "tofu",
        project: "default",
        pulumiVersion: "OpenTofu 1.9.0",
        resourceCount: 1,
        resources: [
          {
            urn: root,
            type: "tofu:workspace",
            custom: false,
            outputs: {
              endpoint: "https://example.test",
              token: { [PULUMI_SIG_KEY]: PULUMI_SECRET_SIG },
            },
          },
          {
            urn: "urn:tofu:prod::random:random_pet::random_pet.name",
            type: "random:random_pet",
            custom: true,
            parent: root,
            outputs: { id: "fond-cat" },
          },
        ],
      }),
    });

    expect(screen.getByText("OpenTofu 1.9.0")).toBeTruthy();
    expect(screen.getByText("State v14")).toBeTruthy();
    expect(screen.getAllByText("Lock").length).toBeGreaterThan(0);
    expect(screen.queryByText("Update lock")).toBeNull();
    expect(screen.queryByRole("button", { name: "Compact now" })).toBeNull();
    const labels = assertEveryControlNamed().map((entry) => entry.label);
    expect(labels).toContain("Copy cloud block for prod");
    expect(document.body.textContent).toContain('organization = "acme"');
    expect(document.body.textContent).not.toContain("project =");

    const outputs = await agentAct([{ ref: "Workspace sections", action: "select", args: ["Outputs"] }]);
    expect(outputs.ok, outputs.error?.message).toBe(true);
    expect(screen.getByText("endpoint")).toBeTruthy();
    expect(document.body.textContent).toContain("tofu output -json");
    expect(document.body.textContent).not.toContain("pulumi stack output");

    const resources = await agentAct([{ ref: "Workspace sections", action: "select", args: ["Resources"] }]);
    expect(resources.ok, resources.error?.message).toBe(true);
    expect(document.body.textContent).toContain("1 resource");
  });

  test("shows drift in the header and lists what the latest check found", async () => {
    const drift = spyOn(api.workspaces, "drift").mockResolvedValue({
      drift: {
        status: "drifted",
        resources: 2,
        outputs: 1,
        checkedAt: "2026-12-17T06:00:00Z",
        checkId: "chk-1",
        checkVersion: null,
      },
      windowSeconds: 604_800,
      resources: [
        {
          urn: "urn:tofu:prod::aws:aws_db_instance::aws_db_instance.main",
          name: "aws_db_instance.main",
          type: "aws:aws_db_instance",
          op: "update",
          stateful: true,
          paths: ["allocated_storage"],
        },
        {
          urn: "urn:tofu:prod::local:local_file::local_file.marker",
          name: "local_file.marker",
          type: "local:local_file",
          op: "delete",
          stateful: false,
          paths: [],
        },
      ],
      outputs: [{ name: "endpoint", kind: "update" }],
      truncated: false,
    });
    const detail = makeStackDetail({
      kind: "tofu",
      project: "default",
      drift: {
        status: "drifted",
        resources: 2,
        outputs: 1,
        checkedAt: "2026-12-17T06:00:00Z",
        checkId: "chk-1",
        checkVersion: null,
      },
    });
    await renderStack({ detail, isAdmin: false });

    expect(screen.getByText("Drifted (2 resources, 1 output)")).toBeTruthy();
    expect(screen.getByRole("tablist", { name: "Workspace sections" })).toBeTruthy();
    expect(screen.getByRole("toolbar", { name: "Workspace actions" })).toBeTruthy();
    const section = screen.getByRole("region", { name: "Drift" });
    const list = await within(section).findByRole("list", { name: "Drifted resources" });
    expect(drift).toHaveBeenCalledWith("acme", "-", "prod");
    expect(within(list).getByText("aws_db_instance.main")).toBeTruthy();
    expect(within(list).getByText("deleted")).toBeTruthy();
    expect(within(section).getByRole("alert").textContent).toContain(
      "Drift on 1 stateful resource. The next terraform apply may revert the changes. To keep them, update your Terraform configuration first.",
    );
    expect(section.textContent).toContain("endpoint");
    const link = within(section).getByRole("link", { name: "Open latest drift check of prod" });
    expect(link.getAttribute("href")).toBe("/console/acme/-/workspaces/prod/plans/chk-1");
    assertEveryControlNamed();
  });

  test("names Pulumi's own command in a Pulumi stack's drift caution", async () => {
    const drift = {
      status: "drifted" as const,
      resources: 1,
      outputs: 0,
      checkedAt: "2026-12-17T06:00:00Z",
      checkId: "chk-1",
      checkVersion: null,
    };
    spyOn(api.workspaces, "drift").mockResolvedValue({
      drift,
      windowSeconds: 604_800,
      resources: [
        {
          urn: BUCKET_URN,
          name: "assets-bucket",
          type: "aws:s3/bucket:Bucket",
          op: "update",
          stateful: true,
          paths: ["versioning.enabled"],
        },
      ],
      outputs: [],
      truncated: false,
    });
    await renderStack({ detail: makeStackDetail({ drift }) });

    expect((await screen.findByRole("alert")).textContent).toContain(
      "The next pulumi up may revert the changes. To keep them, update your Pulumi program first.",
    );
    const pr = screen.getByRole("link", { name: /Open PR #418 in acme\/platform on latest run/ });
    expect(pr.getAttribute("href")).toBe("https://github.com/acme/platform/pull/418");
    const inspect = screen.getByRole("button", { name: /Inspect drifted resource assets-bucket/ });
    await userEvent.setup().click(inspect);
    expect(await screen.findByRole("tab", { name: "Properties" })).toBeTruthy();
  });

  test("opens an in-sync check from Runs and returns to the resource inventory", async () => {
    const user = userEvent.setup();
    await renderStack({
      initialTab: "activity",
      detail: makeStackDetail({
        drift: {
          status: "in-sync", resources: 0, outputs: 0, checkedAt: "2026-12-27T06:00:00Z",
          checkId: "chk-2", checkVersion: null,
        },
      }),
    });
    expect(screen.queryByRole("region", { name: "Drift" })).toBeNull();
    await user.click(screen.getByRole("button", { name: /Show drift details/ }));
    expect(screen.getByRole("link", { name: /Open latest drift check/ })).toBeTruthy();
    await user.click(screen.getByRole("button", { name: /Hide drift details/ }));
    expect(screen.queryByRole("region", { name: "Drift" })).toBeNull();
    expect(screen.getByRole("tab", { name: /Resources/ }).getAttribute("aria-selected")).toBe("true");
  });

  test("tells a stack with no recent drift check how to run one", async () => {
    await renderStack({
      detail: makeStackDetail({
        drift: {
          status: "unknown",
          resources: 0,
          outputs: 0,
          checkedAt: null,
          checkId: null,
          checkVersion: null,
        },
      }),
    });
    expect(screen.getByText("Drift unknown")).toBeTruthy();
    expect(screen.queryByRole("region", { name: "Drift" })).toBeNull();
    await userEvent.setup().click(screen.getByRole("button", { name: /Show drift details/ }));
    expect(document.body.textContent).toContain("pulumi refresh --preview-only");
    expect(screen.queryByRole("link", { name: /^Open latest drift check/ })).toBeNull();
  });

  test("names the window an expired drift check fell out of and keeps listing what it found", async () => {
    const expired = {
      status: "unknown" as const,
      resources: 0,
      outputs: 0,
      checkedAt: "2026-12-01T06:00:00Z",
      checkId: "chk-old",
      checkVersion: null,
    };
    spyOn(api.workspaces, "drift").mockResolvedValue({
      drift: expired,
      windowSeconds: 604_800,
      resources: [
        {
          urn: "urn:pulumi:prod::network::aws:ec2/securityGroup:SecurityGroup::web",
          name: "web",
          type: "aws:ec2/securityGroup:SecurityGroup",
          op: "update",
          stateful: false,
          paths: ["ingress"],
        },
      ],
      outputs: [],
      truncated: false,
    });
    await renderStack({ detail: makeStackDetail({ drift: expired }) });
    const section = screen.getByRole("region", { name: "Drift" });
    const list = await within(section).findByRole("list", { name: "Drifted resources" });
    expect(within(list).getByText("web")).toBeTruthy();
    expect(screen.getByText("Drift unknown")).toBeTruthy();
    expect(section.textContent).toContain(
      "The latest drift check no longer applies: it is older than 7 days, or state was written after it.",
    );
    expect(within(section).getByRole("link", { name: "Open latest drift check of prod" })).toBeTruthy();
  });

  test("lets a user who can rename the workspace edit its repository", async () => {
    const onSetRepository = mock((link: RepositoryLink) => Promise.resolve(link));
    const detail = makeStackDetail({
      kind: "tofu",
      project: "default",
      canRename: true,
      tags: { "vcs:owner": "acme", "vcs:repo": "infra" },
    });
    const { rerender } = await renderStack({ initialTab: "settings", isAdmin: false, detail, onSetRepository });
    expect(document.body.textContent).toContain("at the repository root");
    expect(JSON.stringify(agent.snapshot())).not.toContain("Delete stack");

    const open = await agentAct([{ ref: "Edit repository of prod", action: "click" }]);
    expect(open.ok, open.error?.message).toBe(true);
    const invalid = await agentAct([
      { ref: "GitHub repository", action: "setValue", args: ["not a repo"] },
      { ref: "Save repository", action: "click" },
    ]);
    expect(invalid.ok, invalid.error?.message).toBe(true);
    expect(screen.getByText("Use owner/name, such as acme/infra.")).toBeTruthy();
    expect(onSetRepository).not.toHaveBeenCalled();

    const saved = await agentAct([
      { ref: "GitHub repository", action: "setValue", args: ["acme/network"] },
      { ref: "Directory in the repository", action: "setValue", args: ["cloud/prod"] },
      { ref: "Save repository", action: "click" },
    ]);
    expect(saved.ok, saved.error?.message).toBe(true);
    await waitFor(() =>
      expect(onSetRepository).toHaveBeenCalledWith({ repository: "acme/network", directory: "cloud/prod" }),
    );
    await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());

    rerender({ ...detail, tags: { "vcs:owner": "acme", "vcs:repo": "network", "vcs:root": "cloud/prod" } });
    const reopened = await agentAct([{ ref: "Edit repository of prod", action: "click" }]);
    expect(reopened.ok, reopened.error?.message).toBe(true);
    expect(screen.getByLabelText<HTMLInputElement>("GitHub repository").value).toBe("acme/network");
    expect(screen.getByLabelText<HTMLInputElement>("Directory in the repository").value).toBe("cloud/prod");
  });

  test("hides the repository editor from a user who cannot rename the workspace", async () => {
    const onSetRepository = mock(async () => {});
    await renderStack({
      initialTab: "settings",
      isAdmin: false,
      detail: makeStackDetail({ kind: "tofu", project: "default", canRename: false }),
      onSetRepository,
    });
    expect(document.body.textContent).toContain("Not linked.");
    expect(JSON.stringify(agent.snapshot())).not.toContain("Edit repository of prod");
    const refused = await agentAct([{ ref: "Edit repository of prod", action: "click" }]);
    expect(refused.ok).toBe(false);
    expect(onSetRepository).not.toHaveBeenCalled();
  });

  test("explains a Terraform workspace whose state is encrypted", async () => {
    await renderStack({
      initialTab: "resources",
      detail: makeStackDetail({ kind: "tofu", project: "default", resourceCount: null, resources: [] }),
    });

    expect(screen.getByText("State is encrypted")).toBeTruthy();
    expect(document.body.textContent).not.toContain("pulumi up");
  });

  test("calls a Terraform workspace a workspace where it offers deletion", async () => {
    await renderStack({
      initialTab: "settings",
      detail: makeStackDetail({ kind: "tofu", project: "default", resourceCount: 0, resources: [] }),
    });

    expect(screen.getByRole("button", { name: "Delete workspace" }).hasAttribute("disabled")).toBe(false);
    expect(screen.queryByRole("button", { name: "Delete stack" })).toBeNull();
    expect(document.body.textContent).toContain("Removes the workspace’s state and run history permanently.");
  });

  test("offers no deletion and no resource count for a workspace whose state is encrypted", async () => {
    await renderStack({
      initialTab: "settings",
      detail: makeStackDetail({ kind: "tofu", project: "default", resourceCount: null, resources: [] }),
    });

    expect(screen.getByRole("button", { name: "Delete workspace" }).hasAttribute("disabled")).toBe(true);
    expect(document.body.textContent).toContain("state is encrypted");
    expect(screen.getByRole("tab", { name: /Resources/ }).textContent).toBe("Resources");
  });

  test("lists no resources for an encrypted workspace whose state carries a workspace entry", async () => {
    const [entry] = makeStackDetail().resources;
    await renderStack({
      initialTab: "resources",
      detail: makeStackDetail({
        kind: "tofu",
        project: "default",
        resourceCount: null,
        resources: [{ ...entry, type: "tofu:workspace", name: "prod", custom: false }],
      }),
    });

    expect(screen.getByText("State is encrypted")).toBeTruthy();
    expect(document.body.textContent).toContain("state-db cannot list its resources");
    expect(document.body.textContent).not.toMatch(/\b0 resources?\b/);
    expect(document.body.textContent).not.toContain("tofu:workspace");
    expect(screen.getByRole("tab", { name: /Resources/ }).textContent).toBe("Resources");
  });

  test("calls a Terraform workspace a workspace in its identifiers and lock", async () => {
    await renderStack({
      initialTab: "settings",
      detail: makeStackDetail({
        kind: "tofu",
        project: "default",
        lock: { lockId: "lock-99", lockedBy: "user-1", lockedAt: "2026-12-01T00:00:00Z" },
      }),
    });

    expect(screen.getByText("Workspace UUID")).toBeTruthy();
    expect(screen.getByRole("button", { name: "Copy workspace UUID" })).toBeTruthy();
    expect(screen.queryByText("Stack UUID")).toBeNull();
    const confirm = screen.getByRole("button", { name: "Force unlock" });
    await userEvent.click(confirm);
    const sentence = screen
      .getByRole("button", { name: "Confirm force unlock" })
      .getAttribute("data-agent-confirm");
    expect(sentence).toContain("workspace prod");
    expect(sentence).not.toContain("stack");
  });

  test("tells an OpenTofu workspace to read secret outputs with tofu, and a Terraform one with terraform", async () => {
    await renderStack({
      initialTab: "outputs",
      detail: makeStackDetail({ kind: "tofu", project: "default", pulumiVersion: "OpenTofu 1.9.0" }),
    });
    expect(document.body.textContent).toContain("tofu output -json");
    expect(document.body.textContent).not.toContain("terraform output -json");

    cleanup();
    await renderStack({
      initialTab: "outputs",
      detail: makeStackDetail({ kind: "tofu", project: "default", pulumiVersion: "Terraform 1.10.5" }),
    });
    expect(document.body.textContent).toContain("terraform output -json");
  });

  test("calls a Terraform workspace a workspace when it has no outputs", async () => {
    await renderStack({
      initialTab: "outputs",
      detail: makeStackDetail({ kind: "tofu", project: "default", resourceCount: 0, resources: [] }),
    });

    expect(screen.getByText("This workspace has no outputs")).toBeTruthy();
    expect(document.body.textContent).not.toContain("pulumi.export");
  });

  test("calls a Terraform workspace a workspace when it has no runs", async () => {
    await renderStack({
      initialTab: "activity",
      detail: makeStackDetail({ kind: "tofu", project: "default" }),
      activity: [],
    });

    await screen.findByText("No updates yet");
    expect(document.body.textContent).toContain("for this workspace will appear here");
    expect(document.body.textContent).not.toContain("this stack");
  });

  test("summarizes each run in the activity list by what it changes", async () => {
    const [template] = SAMPLE_ACTIVITY.updates;
    const row = (id: string, summary: UpdateHistoryPage["updates"][number]["summary"]) => ({
      ...template,
      id,
      version: null,
      kind: "preview",
      summary,
    });
    await renderStack({
      initialTab: "activity",
      detail: makeStackDetail({ kind: "tofu", project: "default" }),
      activity: [
        row("pulumi-replacements", { resourceChanges: { replace: 2, same: 1 } }),
        row("plan", { resourceChanges: { delete: 1, move: 1, replace: 1 } }),
        row("outputs-only", { resourceChanges: { same: 3 }, outputChanges: 1 }),
        row("import", { resourceChanges: { import: 1, same: 2 } }),
        row("forget", { resourceChanges: { discard: 2 } }),
        row("nothing", { resourceChanges: { same: 3 } }),
      ],
    });

    const rows = await screen.findAllByRole("listitem");
    expect(rows[0].textContent).toContain("±2");
    expect(rows[0].textContent).not.toContain("No changes");
    expect(rows[1].textContent).toContain("-1");
    expect(rows[1].textContent).toContain("±1");
    expect(rows[1].textContent).toContain("→1");
    expect(rows[2].textContent).toContain("1 output changed");
    expect(rows[2].textContent).not.toContain("No changes");
    expect(rows[3].textContent).toContain("1 imported");
    expect(rows[3].textContent).not.toContain("No changes");
    expect(rows[4].textContent).toContain("2 forgotten");
    expect(rows[4].textContent).not.toContain("No changes");
    expect(rows[5].textContent).toContain("No changes");
  });

  test("offers a state download only when the workspace has state to export", async () => {
    await renderStack({
      detail: makeStackDetail({ kind: "tofu", project: "default", stateExportable: false }),
    });
    expect(screen.queryByRole("button", { name: /Download state/ })).toBeNull();

    cleanup();

    await renderStack({
      detail: makeStackDetail({ kind: "tofu", project: "default", stateExportable: true }),
    });
    expect(screen.getByRole("button", { name: /Download state/ })).toBeTruthy();
  });

  test("names the switcher for a Terraform workspace", async () => {
    await renderStack({
      detail: makeStackDetail({ kind: "tofu", project: "default" }),
      siblingStacks: [{
        id: "ws-2",
        kind: "tofu",
        org: "acme",
        project: "default",
        projectCreatedAt: "2026-06-01T10:00:00Z",
        stack: "staging",
        version: 9,
        resourceCount: 3,
        lastUpdate: null,
        lock: null,
      }],
    });
    expect(screen.getByRole("button", { name: "Switch workspace" })).toBeTruthy();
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

    // The chevron shares a row with the title, so it never wraps onto a line of its own.
    const switcher = screen.getByRole("button", { name: "Switch stack" });
    expect(switcher.parentElement).toBe(screen.getByRole("heading", { level: 1 }).parentElement);

    await user.click(switcher);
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

  test("expands internal properties when a property search matches them", async () => {
    const user = userEvent.setup();
    await renderStack();
    await user.click(screen.getByRole("button", { name: "Inspect assets-bucket (aws:s3/bucket:Bucket)" }));
    const inspector = await screen.findByRole("dialog", { name: "Resource inspector: assets-bucket" });
    const toggle = within(inspector).getByRole("button", { name: "Toggle internal properties" });
    expect(toggle.getAttribute("aria-expanded")).toBe("false");

    const search = within(inspector).getByRole("searchbox", { name: "Search properties" });
    await user.type(search, "__internal");
    expect(toggle.getAttribute("aria-expanded")).toBe("true");
    expect(within(inspector).getByText("__internal")).toBeTruthy();

    await user.clear(search);
    expect(toggle.getAttribute("aria-expanded")).toBe("false");
  });

  test("handles blocked localStorage when rendering and switching resource views", async () => {
    const getItem = spyOn(Storage.prototype, "getItem").mockImplementation(() => {
      throw new DOMException("Storage disabled", "SecurityError");
    });
    const setItem = spyOn(Storage.prototype, "setItem").mockImplementation(() => {
      throw new DOMException("Storage disabled", "SecurityError");
    });

    await renderStack();
    expect(getItem).toHaveBeenCalledWith("statedb.resources.view");

    const switched = await agentAct([{ ref: "Resource view", action: "setValue", args: ["Tree"] }]);
    expect(switched.ok, switched.error?.message).toBe(true);
    expect(setItem).toHaveBeenCalledWith("statedb.resources.view", "tree");
    expect(screen.getByRole("tree", { name: "Resource hierarchy" })).toBeTruthy();
  });

  test("invalidates workspace lists and removes the deleted stack from the query cache", async () => {
    const emptyStack = makeStackDetail({ resources: [], resourceCount: 0 });
    spyOn(api.user, "get").mockResolvedValue({
      id: "user-1",
      iss: "https://issuer.test",
      sub: "ada",
      email: "ada@acme.test",
      name: "Ada Lovelace",
      siteAdmin: true,
      organizations: [{ name: "acme", displayName: "Acme", role: "owner" }],
    });
    spyOn(api.workspaces, "get").mockResolvedValue(emptyStack);
    const list = spyOn(api.workspaces, "list").mockResolvedValue({
      items: [],
      total: 0,
      page: 1,
      pageSize: 50,
    });
    const del = spyOn(api.workspaces, "delete").mockResolvedValue();

    const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    const listKey = ["workspaces", { org: "acme", project: "platform" }] as const;
    client.setQueryData(listKey, { items: [{ id: "ws-platform-prod", stack: "prod" }], total: 1 });

    const rootRoute = createRootRoute({
      component: () => (
        <QueryClientProvider client={client}>
          <Outlet />
        </QueryClientProvider>
      ),
    });
    const consoleRoute = createRoute({
      getParentRoute: () => rootRoute,
      path: "/console",
      component: () => <div>Console home</div>,
    });
    const stackRoute = createRoute({
      getParentRoute: () => rootRoute,
      path: "/console/$org/$project/$stack",
      component: () => (
        <StackDetailPage
          org="acme"
          project="platform"
          stack="prod"
          tab="settings"
          onTabChange={() => {}}
        />
      ),
    });
    const router = createRouter({
      routeTree: rootRoute.addChildren([consoleRoute, stackRoute]),
      history: createMemoryHistory({ initialEntries: ["/console/acme/platform/prod"] }),
    });

    render(<RouterProvider router={router} />);
    await screen.findByRole("heading", { name: "prod" });
    expect(client.getQueryData<StackDetail>(["workspace", "acme", "platform", "prod"])).toEqual(emptyStack);

    approveConfirm = true;
    const deleted = await agentAct([
      { ref: "Delete stack", action: "press" },
      { ref: "Confirm stack name", action: "setValue", args: ["prod"] },
      { ref: "Delete prod permanently?", action: "press", args: ["Delete permanently"] },
    ]);
    expect(deleted.ok, deleted.error?.message).toBe(true);

    await waitFor(() => expect(del).toHaveBeenCalledWith("acme", "platform", "prod"));
    await screen.findByText("Console home");
    expect(router.state.location.pathname).toBe("/console");
    await waitFor(() => expect(client.getQueryData(["workspace", "acme", "platform", "prod"])).toBeUndefined());
    expect(client.getQueryState(listKey)?.isInvalidated).toBe(true);
    expect(list).toHaveBeenCalledTimes(2);
  });

  test("downloads a Terraform workspace's state with sensitive values redacted", async () => {
    const user = userEvent.setup();
    spyOn(globalThis, "fetch").mockResolvedValue(new Response(JSON.stringify({
      version: 2,
      deployment: {
        version: 4,
        outputs: { password: { value: { [PULUMI_SIG_KEY]: PULUMI_SECRET_SIG }, sensitive: true } },
        resources: [{ type: "random_pet", name: "name", instances: [{ attributes: { id: "fond-cat" } }] }],
      },
    })));
    const createUrl = spyOn(URL, "createObjectURL").mockReturnValue("blob:state");
    spyOn(URL, "revokeObjectURL").mockImplementation(() => {});
    const download = spyOn(HTMLAnchorElement.prototype, "click").mockImplementation(function (this: HTMLAnchorElement) {
      expect(this.download).toBe("default-prod.redacted.tfstate");
    });

    await renderStack({
      detail: makeStackDetail({ kind: "tofu", project: "default", resources: [], stateExportable: true }),
    });
    await user.click(screen.getByRole("button", { name: "Download state" }));

    await waitFor(() => expect(download).toHaveBeenCalledTimes(1));
    const state = await (createUrl.mock.calls[0][0] as Blob).text();
    expect(state).toContain('"value": "[secret]"');
    expect(state).toContain("fond-cat");
  });
});
