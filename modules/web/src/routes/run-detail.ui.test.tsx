import { afterEach, describe, expect, mock, test } from "bun:test";
import { act, cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { createAgent } from "@ui-sdk/react/agent";
import { toast } from "@ui-sdk/react/toast";
import { useState } from "react";

import { PULUMI_SECRET_SIG, PULUMI_SIG_KEY } from "@/components/console/SecretBadge";
import {
  defaultRunTab,
  type RunEventFeedState,
  type RunTab,
  runTitle,
} from "@/components/run/run-model";
import { useRunEvents, type RunEventsFetcher } from "@/components/run/use-run-events";
import type { RunDetail, RunEvent, UpdateHistoryPage, UpdateHistoryRow } from "@/lib/api";
import { RunDetailView } from "@/routes/run-detail";
import { assertNoLabelCollisions } from "@/test/agent";
import { createTestRouter } from "@/test/dom";

const agent = createAgent();

afterEach(() => {
  cleanup();
  mock.restore();
  toast.dismiss();
});

const STACK_URN = "urn:pulumi:prod::platform::pulumi:pulumi:Stack::platform-prod";
const BUCKET_URN = "urn:pulumi:prod::platform::aws:s3/bucket:Bucket::assets";
const POLICY_URN = "urn:pulumi:prod::platform::aws:s3/bucketPolicy:BucketPolicy::assets";
const WORKER_URN = "urn:pulumi:prod::platform::aws:lambda/function:Function::worker";
const UNCHANGED_URN = "urn:pulumi:prod::platform::aws:ec2/vpc:Vpc::core-vpc";
const REFRESH_URN = "urn:pulumi:prod::platform::aws:rds/instance:Instance::primary-db";

function makeRun(overrides: Partial<RunDetail> = {}): RunDetail {
  return {
    id: "run-42-uuid",
    version: 42,
    kind: "update",
    status: "succeeded",
    message: "Roll out bucket policy and worker memory bump",
    runtime: "nodejs",
    pulumiVersion: "3.234.0",
    startedAt: "2026-11-30T15:00:00Z",
    endedAt: "2026-11-30T15:01:12Z",
    summary: {
      resourceChanges: {
        create: 1,
        update: 1,
        replace: 1,
        same: 1,
      },
    },
    changes: {
      changed: [
        {
          sequence: 1,
          urn: POLICY_URN,
          type: "aws:s3/bucketPolicy:BucketPolicy",
          name: "assets",
          op: "update",
          stateful: false,
          replaceReasons: [],
          properties: [
            {
              path: "policy",
              kind: "update",
              internal: false,
              secret: false,
              oldPresent: true,
              oldValue: '{"Version":"2012-10-17","Effect":"Deny"}',
              newPresent: true,
              newValue: '{"Version":"2012-10-17","Effect":"Allow"}',
            },
            {
              path: "__defaults",
              kind: "update",
              internal: true,
              secret: false,
              oldPresent: true,
              oldValue: ["acl"],
              newPresent: true,
              newValue: ["acl", "policy"],
            },
          ],
        },
        {
          sequence: 2,
          urn: BUCKET_URN,
          type: "aws:s3/bucket:Bucket",
          name: "assets",
          op: "create",
          stateful: false,
          replaceReasons: [],
          properties: [
            {
              path: "bucket",
              kind: "add",
              internal: false,
              secret: false,
              oldPresent: false,
              oldValue: null,
              newPresent: true,
              newValue: "assets-prod-9f2a",
            },
          ],
        },
        {
          sequence: 3,
          urn: WORKER_URN,
          type: "aws:lambda/function:Function",
          name: "worker",
          op: "replace",
          stateful: false,
          replaceReasons: [],
          properties: [
            {
              path: "memorySize",
              kind: "update-replace",
              internal: false,
              secret: false,
              oldPresent: true,
              oldValue: 256,
              newPresent: true,
              newValue: 512,
            },
          ],
        },
      ],
      unchanged: [
        {
          sequence: 4,
          urn: UNCHANGED_URN,
          type: "aws:ec2/vpc:Vpc",
          name: "core-vpc",
          op: "same",
          stateful: false,
          replaceReasons: [],
          properties: [],
        },
      ],
      activity: [
        {
          sequence: 5,
          urn: REFRESH_URN,
          type: "aws:rds/instance:Instance",
          name: "primary-db",
          op: "refresh",
          stateful: false,
          replaceReasons: [],
          properties: [],
        },
      ],
      outputs: [
        {
          key: "bucketName",
          kind: "update",
          oldPresent: true,
          oldValue: "assets-old",
          newPresent: true,
          newValue: "assets-prod-9f2a",
        },
        {
          key: "emptyOutput",
          kind: "add",
          oldPresent: false,
          oldValue: null,
          newPresent: true,
          newValue: null,
        },
        {
          key: "apiToken",
          kind: "same",
          oldPresent: true,
          oldValue: {
            [PULUMI_SIG_KEY]: PULUMI_SECRET_SIG,
            ciphertext: "v1:never-leak-output-cipher",
          },
          newPresent: true,
          newValue: {
            [PULUMI_SIG_KEY]: PULUMI_SECRET_SIG,
            ciphertext: "v1:never-leak-output-cipher",
          },
        },
      ],
    },
    changesTruncated: false,
    config: {
      "aws:region": { object: false, string: "us-east-1", secret: false },
      "db:password": { object: false, string: "do-not-render-config-secret", secret: true },
      "app:nested": {
        object: true,
        string: JSON.stringify({
          host: "db.internal",
          token: { secure: "v1:nested-config-cipher" },
        }),
        secret: false,
      },
    },
    options: {
      parallel: 16,
      refresh: true,
      dryRun: false,
    },
    metadata: {
      customField: "top-level-value",
      environment: {
        "vcs.kind": "github.com",
        "git.branch": "main",
        "git.author": "Grace Hopper",
        "exec.kind": "cli",
        "custom.extra": "env-level-value",
      },
    },
    ...overrides,
  };
}

const SAMPLE_HISTORY: UpdateHistoryPage = {
  page: 1,
  pageSize: 20,
  total: 4,
  updates: [
    {
      id: "run-42-uuid",
      version: 42,
      kind: "update",
      status: "succeeded",
      message: "Current run",
      summary: { resourceChanges: { create: 1 } },
      actor: {
        kind: "human",
        principalId: "user-1",
        credentialId: "cred-1",
        displayName: "Ada Lovelace",
        email: "ada@acme.test",
        fallback: "user:1",
        accessProfile: null,
        revoked: false,
      },
      startedAt: "2026-11-30T15:00:00Z",
      endedAt: "2026-11-30T15:01:12Z",
    },
    {
      id: "run-41-uuid",
      version: 41,
      kind: "refresh",
      status: "succeeded",
      message: "Nightly refresh",
      summary: null,
      actor: null,
      startedAt: "2026-11-29T15:00:00Z",
      endedAt: "2026-11-29T15:00:10Z",
    },
    {
      id: "aaaa1111-2222-3333-4444-555555555551",
      version: null,
      kind: "preview",
      status: "succeeded",
      message: "PR preview 1",
      summary: null,
      actor: null,
      startedAt: "2026-11-29T14:00:00Z",
      endedAt: "2026-11-29T14:00:05Z",
    },
    {
      id: "aaaa1111-2222-3333-4444-555555555552",
      version: null,
      kind: "preview",
      status: "failed",
      message: "PR preview 2",
      summary: null,
      actor: null,
      startedAt: "2026-11-29T14:00:00Z",
      endedAt: "2026-11-29T14:00:05Z",
    },
  ],
};

const SAMPLE_EVENTS: RunEvent[] = [
  {
    sequence: 1,
    kind: "resourcePre",
    severity: null,
    payload: {
      timestamp: 1000,
      resourcePreEvent: {
        metadata: {
          op: "same",
          urn: STACK_URN,
          type: "pulumi:pulumi:Stack",
        },
      },
    },
  },
  {
    sequence: 2,
    kind: "resourcePre",
    severity: null,
    payload: {
      timestamp: 1001,
      resourcePreEvent: {
        metadata: {
          op: "update",
          urn: POLICY_URN,
          type: "aws:s3/bucketPolicy:BucketPolicy",
          new: { parent: STACK_URN },
        },
      },
    },
  },
  {
    sequence: 3,
    kind: "diagnostic",
    severity: "warning",
    payload: {
      diagnosticEvent: {
        urn: POLICY_URN,
        message: "policy statement broadened\n",
      },
    },
  },
  {
    sequence: 4,
    kind: "resOutputs",
    severity: null,
    payload: {
      timestamp: 1005,
      resOutputsEvent: {
        metadata: {
          op: "update",
          urn: POLICY_URN,
          type: "aws:s3/bucketPolicy:BucketPolicy",
          new: { parent: STACK_URN },
        },
      },
    },
  },
  {
    sequence: 5,
    kind: "resourcePre",
    severity: null,
    payload: {
      timestamp: 1006,
      resourcePreEvent: {
        metadata: {
          op: "replace",
          urn: WORKER_URN,
          type: "aws:lambda/function:Function",
          new: { parent: STACK_URN },
        },
      },
    },
  },
  {
    sequence: 6,
    kind: "diagnostic",
    severity: "error",
    payload: {
      diagnosticEvent: {
        urn: WORKER_URN,
        message: "worker bundle exceeded size limit",
      },
    },
  },
  {
    sequence: 7,
    kind: "resOpFailed",
    severity: null,
    payload: {
      timestamp: 1009,
      resOpFailedEvent: {
        metadata: {
          op: "replace",
          urn: WORKER_URN,
          type: "aws:lambda/function:Function",
          new: { parent: STACK_URN },
        },
      },
    },
  },
  {
    sequence: 8,
    kind: "diagnostic",
    severity: "warning",
    payload: {
      diagnosticEvent: {
        urn: "",
        message: "stack-level deprecation warning",
      },
    },
  },
  {
    sequence: 9,
    kind: "diagnostic",
    severity: "debug",
    payload: {
      diagnosticEvent: {
        urn: "",
        message: "hidden debug noise",
      },
    },
  },
  {
    sequence: 10,
    kind: "summary",
    severity: null,
    payload: {
      summaryEvent: {
        durationSeconds: 72,
        resourceChanges: { create: 1, update: 1, replace: 1, same: 1 },
      },
    },
  },
];

function assertEveryControlNamed() {
  return assertNoLabelCollisions(agent);
}

async function agentAct(steps: Parameters<typeof agent.act>[0]["steps"]) {
  return agent.act({ steps });
}

async function renderRun({
  run = makeRun(),
  history = SAMPLE_HISTORY,
  eventFeed = { events: SAMPLE_EVENTS, phase: "ready", error: null },
  initialTab,
  onSelectRun = mock(() => {}),
  runRefreshError = null,
  onRetryRun = mock(() => {}),
  onRetryEvents = mock(() => {}),
  now = Date.parse("2026-11-30T15:02:00Z"),
}: {
  run?: RunDetail;
  history?: UpdateHistoryPage | null;
  eventFeed?: RunEventFeedState;
  initialTab?: RunTab;
  onSelectRun?: (row: UpdateHistoryRow) => void;
  runRefreshError?: unknown;
  onRetryRun?: () => void;
  onRetryEvents?: () => void;
  now?: number;
} = {}) {
  function Harness() {
    const [tab, setTab] = useState<RunTab>(initialTab ?? defaultRunTab(run.status));
    return (
      <RunDetailView
        org="acme"
        project="platform"
        stack="prod"
        run={run}
        history={history ?? undefined}
        eventFeed={eventFeed}
        tab={tab}
        onTabChange={setTab}
        onSelectRun={onSelectRun}
        runRefreshError={runRefreshError}
        onRetryRun={onRetryRun}
        onRetryEvents={onRetryEvents}
        now={now}
      />
    );
  }

  const { Provider } = createTestRouter(() => <Harness />, "/console/acme/platform/prod/updates/42");
  render(<Provider />);
  await screen.findByRole("heading", {
    level: 1,
    name: run.message?.trim() || runTitle(run),
  });
  return { onSelectRun, onRetryRun, onRetryEvents };
}

describe("Run detail workspace", () => {
  test("names every control and supports agent discovery and actions across Changes, Log, and Configuration", async () => {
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

    const { onSelectRun, onRetryRun, onRetryEvents } = await renderRun({
      runRefreshError: new Error("temporary 503"),
      eventFeed: { events: SAMPLE_EVENTS, phase: "error", error: new Error("stream dropped") },
    });

    const initialLabels = assertEveryControlNamed().map((entry) => entry.label);
    for (const label of [
      "Run navigation",
      "Recent runs",
      "Run sections",
      "Retry loading run",
      "Filter changes",
      "Filter by operation",
      "Collapse all changes",
      "Include internal properties",
      "Show unchanged resources",
    ]) {
      expect(initialLabels, `${label} missing from Changes snapshot`).toContain(label);
    }

    // Inline diffs render immediately: replacement cause, JSON document diff, plain create value, diagnostics
    expect(screen.getByText("forces replacement")).toBeTruthy();
    expect(screen.getByText("JSON document")).toBeTruthy();
    expect(screen.getByText("… 1 unchanged key")).toBeTruthy();
    expect(screen.getAllByText('"assets-prod-9f2a"').length).toBeGreaterThanOrEqual(2);
    expect(screen.getByText("worker bundle exceeded size limit")).toBeTruthy();

    // Retry loading run banner works
    const retryRun = await agentAct([{ ref: "Retry loading run", action: "press" }]);
    expect(retryRun.ok, retryRun.error?.message).toBe(true);
    expect(onRetryRun).toHaveBeenCalledTimes(1);

    // Recent runs menu shows distinct preview prefixes, All runs, and routes cleanly
    const openRecent = await agentAct([{ ref: "Recent runs", action: "press" }]);
    expect(openRecent.ok, openRecent.error?.message).toBe(true);
    assertEveryControlNamed();
    expect(screen.getByRole("menuitem", { name: "Open Refresh (v41)" })).toBeTruthy();
    expect(screen.getByRole("menuitem", { name: "All runs" })).toBeTruthy();
    expect(
      screen.getByRole("menuitem", { name: "Open preview (aaaa1111-2222-3333-4444-555555555551)" }),
    ).toBeTruthy();
    expect(
      screen.getByRole("menuitem", { name: "Open preview (aaaa1111-2222-3333-4444-555555555552)" }),
    ).toBeTruthy();

    const pickRefresh = await agentAct([
      { ref: "Recent runs", action: "press", args: ["Open Refresh (v41)"] },
    ]);
    expect(pickRefresh.ok, pickRefresh.error?.message).toBe(true);
    expect(onSelectRun).toHaveBeenCalledWith(SAMPLE_HISTORY.updates[1]);

    // Filter resources and toggle internal properties inline
    const searchPolicy = await agentAct([
      { ref: "Filter changes", action: "setValue", args: ["policy"] },
    ]);
    expect(searchPolicy.ok, searchPolicy.error?.message).toBe(true);
    expect(screen.getByText("JSON document")).toBeTruthy();
    expect(screen.queryByText("forces replacement")).toBeNull();

    const toggleInternal = await agentAct([
      { ref: "Include internal properties", action: "toggle" },
    ]);
    expect(toggleInternal.ok, toggleInternal.error?.message).toBe(true);
    expect(screen.getByText("__defaults")).toBeTruthy();

    const clearQuery = await agentAct([{ ref: "Clear change filters", action: "press" }]);
    expect(clearQuery.ok, clearQuery.error?.message).toBe(true);
    expect(screen.getByText("forces replacement")).toBeTruthy();

    // Unchanged card expands to show unchanged and refreshed resources
    const expandUnchanged = await agentAct([
      { ref: "Show unchanged resources", action: "press" },
    ]);
    expect(expandUnchanged.ok, expandUnchanged.error?.message).toBe(true);
    expect(screen.getByText("core-vpc")).toBeTruthy();
    expect(screen.getByText("primary-db")).toBeTruthy();
    expect(screen.getByText("refreshed")).toBeTruthy();

    // Switch to Log tab and exercise output mode, trace disclosure, jump to bottom, reconnect
    const toLog = await agentAct([{ ref: "Run sections", action: "select", args: ["Log"] }]);
    expect(toLog.ok, toLog.error?.message).toBe(true);
    const logLabels = assertEveryControlNamed().map((entry) => entry.label);
    for (const label of [
      "Output mode",
      "Jump to bottom",
      "Reconnect event stream",
      "Details for trace E0002",
      "Details for trace E0005",
    ]) {
      expect(logLabels, `${label} missing from Log snapshot`).toContain(label);
    }

    // Failed worker trace is auto-expanded; warning policy trace starts collapsed; stack diagnostic appears once in Log
    const logRegion = within(screen.getByRole("region", { name: "Run log output" }));
    expect(logRegion.getByText("worker bundle exceeded size limit")).toBeTruthy();
    expect(logRegion.getByText("stack-level deprecation warning")).toBeTruthy();
    expect(logRegion.queryByText("hidden debug noise")).toBeNull();
    expect(logRegion.getAllByText("worker bundle exceeded size limit")).toHaveLength(1);
    const logText = screen.getByRole("region", { name: "Run log output" }).textContent ?? "";
    expect(logText).toContain("[secret]");
    expect(logText).not.toContain("never-leak-output-cipher");

    const reconnect = await agentAct([{ ref: "Reconnect event stream", action: "press" }]);
    expect(reconnect.ok, reconnect.error?.message).toBe(true);
    expect(onRetryEvents).toHaveBeenCalledTimes(1);

    const diagOnly = await agentAct([
      { ref: "Output mode", action: "setValue", args: ["Diagnostics only"] },
    ]);
    expect(diagOnly.ok, diagOnly.error?.message).toBe(true);
    expect(logRegion.getByText("policy statement broadened")).toBeTruthy();
    expect(logRegion.getByText("worker bundle exceeded size limit")).toBeTruthy();

    // Switch to Configuration tab and verify search, metadata disclosure, and secret redaction
    const toConfig = await agentAct([
      { ref: "Run sections", action: "select", args: ["Configuration"] },
    ]);
    expect(toConfig.ok, toConfig.error?.message).toBe(true);
    const configLabels = assertEveryControlNamed().map((entry) => entry.label);
    for (const label of [
      "Find setting key",
      "Reveal additional metadata",
      "Copy recorded outputs",
    ]) {
      expect(configLabels, `${label} missing from Configuration snapshot`).toContain(label);
    }

    expect(document.body.textContent).not.toContain("do-not-render-config-secret");
    expect(document.body.textContent).not.toContain("v1:nested-config-cipher");
    expect(document.body.textContent).not.toContain("never-leak-output-cipher");

    const filterConfig = await agentAct([
      { ref: "Find setting key", action: "setValue", args: ["aws:region"] },
    ]);
    expect(filterConfig.ok, filterConfig.error?.message).toBe(true);
    expect(screen.getByText("us-east-1")).toBeTruthy();
    expect(screen.queryByText("db:password")).toBeNull();

    const revealMeta = await agentAct([
      { ref: "Reveal additional metadata", action: "press" },
    ]);
    expect(revealMeta.ok, revealMeta.error?.message).toBe(true);
    expect(screen.getByText(/top-level-value/)).toBeTruthy();
    expect(screen.getByText(/env-level-value/)).toBeTruthy();

    const copyOutputs = await agentAct([{ ref: "Copy recorded outputs", action: "press" }]);
    expect(copyOutputs.ok, copyOutputs.error?.message).toBe(true);
    expect(copied).toContain('"bucketName": "assets-prod-9f2a"');
    expect(copied).toContain('"emptyOutput": null');
    expect(copied).toContain('"apiToken": "[secret]"');
    expect(copied).not.toContain("never-leak-output-cipher");
  });

  test("hides nested __defaults until enabled, omits forces replacement on refresh updates, and formats text-to-JSON swaps", async () => {
    const user = userEvent.setup();
    const driftRefresh = makeRun({
      kind: "refresh",
      changes: {
        changed: [
          {
            sequence: 1,
            urn: "urn:pulumi:prod::app::docker:index/volume:Volume::config-volume",
            type: "docker:index/volume:Volume",
            name: "config-volume",
            op: "update",
            stateful: false,
            replaceReasons: [],
            properties: [
              {
                path: "labels[0].value",
                kind: "update-replace",
                internal: false,
                secret: false,
                oldPresent: true,
                oldValue: "prod",
                newPresent: true,
                newValue: "staging",
              },
              {
                path: "labels[1]",
                kind: "update-replace",
                internal: false,
                secret: false,
                oldPresent: true,
                oldValue: { label: "policy", value: '{"Effect":"Allow"}' },
                newPresent: true,
                newValue: { label: "hotfix", value: "manual-override", __defaults: [] },
              },
              {
                path: "labels[2].value",
                kind: "update-replace",
                internal: false,
                secret: false,
                oldPresent: true,
                oldValue: "core",
                newPresent: true,
                newValue: '{"Version":"2012-10-17"}',
              },
            ],
          },
        ],
        unchanged: [],
        activity: [],
        outputs: [],
      },
    });

    await renderRun({ run: driftRefresh, initialTab: "changes" });

    // Refresh updates must never display "forces replacement" even when property kinds end with -replace
    expect(screen.queryByText("forces replacement")).toBeNull();
    // Nested __defaults is stripped until "Show internal properties" is checked
    expect(screen.queryByText(/__defaults/)).toBeNull();
    // String -> JSON swap renders pretty-printed JSON with hint
    expect(screen.getByText("text → JSON")).toBeTruthy();
    expect(screen.getByText(/"Version": "2012-10-17"/)).toBeTruthy();

    const internalCheckbox = screen.getByRole("checkbox", { name: "Include internal properties" });
    internalCheckbox.focus();
    await user.keyboard(" ");
    expect(internalCheckbox.getAttribute("aria-checked")).toBe("true");
    expect(screen.getByText(/__defaults/)).toBeTruthy();
    assertEveryControlNamed();
  });

  test("handles attribution fallbacks, missing history, and terminal runs without endedAt", async () => {
    const runWithGit = makeRun({
      id: "unlisted-run",
      endedAt: null,
      status: "failed",
      runtime: null,
      pulumiVersion: null,
      metadata: {
        environment: {
          "git.author": "Margaret Hamilton",
          "pulumi.version": "3.240.0",
          "runtime.name": "python",
        },
      },
    });

    await renderRun({ run: runWithGit, history: null, initialTab: "log" });
    expect(screen.getByText("Git author")).toBeTruthy();
    expect(screen.getByText("Margaret Hamilton")).toBeTruthy();
    expect(screen.getByText("3.240.0")).toBeTruthy();
    expect(screen.getByText("python")).toBeTruthy();
    expect(screen.getByText("—")).toBeTruthy();

    cleanup();
    const runWithExec = makeRun({
      id: "exec-run",
      metadata: { environment: { "exec.agent": "github-actions" } },
    });
    await renderRun({ run: runWithExec, history: null });
    expect(screen.getByText("Execution")).toBeTruthy();
    expect(screen.getByText("github-actions")).toBeTruthy();

    cleanup();
    const runNoActor = makeRun({ id: "bare-run", metadata: {} });
    await renderRun({ run: runNoActor, history: null });
    expect(screen.getByText("Unknown")).toBeTruthy();

    expect(defaultRunTab("in-progress")).toBe("log");
    expect(defaultRunTab("failed")).toBe("log");
    expect(defaultRunTab("cancelled")).toBe("log");
    expect(defaultRunTab("succeeded")).toBe("changes");
  });

  test("shows No drift detected for clean refresh, truncated warning, output-only runs, and pagination at scale", async () => {
    // Clean refresh
    const cleanRefresh = makeRun({
      kind: "refresh",
      status: "succeeded",
      summary: { resourceChanges: { same: 3 } },
      changes: {
        changed: [],
        unchanged: [
          { sequence: 1, urn: UNCHANGED_URN, type: "aws:ec2/vpc:Vpc", name: "core-vpc", op: "same", stateful: false, replaceReasons: [], properties: [] },
        ],
        activity: [],
        outputs: [],
      },
    });
    await renderRun({ run: cleanRefresh, initialTab: "changes" });
    expect(screen.getByText("No drift detected")).toBeTruthy();

    // Truncated refresh must NOT claim no drift
    cleanup();
    await renderRun({
      run: { ...cleanRefresh, changesTruncated: true },
      initialTab: "changes",
    });
    expect(screen.getByText("Change list truncated")).toBeTruthy();
    expect(screen.getByText("No state changes recorded")).toBeTruthy();
    expect(screen.queryByText("No drift detected")).toBeNull();

    // Output-only run still renders the outputs block
    cleanup();
    const outputOnly = makeRun({
      changes: {
        changed: [],
        unchanged: [],
        activity: [],
        outputs: [
          {
            key: "nullableOut",
            kind: "update",
            oldPresent: false,
            oldValue: null,
            newPresent: true,
            newValue: null,
          },
        ],
      },
    });
    await renderRun({ run: outputOnly, initialTab: "changes" });
    expect(screen.getByRole("region", { name: "Stack outputs" })).toBeTruthy();
    expect(screen.getByRole("heading", { name: "Outputs:" })).toBeTruthy();
    expect(screen.getByText("added")).toBeTruthy();
    expect(screen.getByText("null")).toBeTruthy();

    // >25 changed resources paginate at 25, small diffs start open, and >50 unchanged paginate at 50
    cleanup();
    const manyChanges = Array.from({ length: 30 }, (_, i) => ({
      sequence: i + 1,
      urn: `urn:pulumi:prod::app::aws:s3/bucket:Bucket::bucket-${i + 1}`,
      type: "aws:s3/bucket:Bucket",
      name: `bucket-${i + 1}`,
      op: "create",
      stateful: false,
      replaceReasons: [],
      properties: [
        {
          path: "bucket",
          kind: "add",
          internal: false,
          secret: false,
          oldPresent: false,
          oldValue: null,
          newPresent: true,
          newValue: `b-${i + 1}`,
        },
      ],
    }));
    const manyUnchanged = Array.from({ length: 55 }, (_, i) => ({
      sequence: 100 + i,
      urn: `urn:pulumi:prod::app::aws:ec2/vpc:Vpc::vpc-${String(i + 1).padStart(2, "0")}`,
      type: "aws:ec2/vpc:Vpc",
      name: `vpc-${String(i + 1).padStart(2, "0")}`,
      op: "same",
      stateful: false,
      replaceReasons: [],
      properties: [],
    }));
    await renderRun({
      run: makeRun({
        changes: { changed: manyChanges, unchanged: manyUnchanged, activity: [], outputs: [] },
      }),
      initialTab: "changes",
    });
    const firstCreateTrigger = screen.getByRole("button", {
      name: "Toggle bucket-1 (aws:s3/bucket:Bucket) changes",
    });
    expect(firstCreateTrigger.getAttribute("aria-expanded")).toBe("true");
    expect(
      screen.queryByRole("button", { name: "Toggle bucket-30 (aws:s3/bucket:Bucket) changes" }),
    ).toBeNull();
    expect(screen.getByText("Showing 1–25 of 30 changed resources")).toBeTruthy();
    expect(screen.queryByRole("navigation", { name: "Unchanged resources pagination" })).toBeNull();

    const expandUnchanged = await agentAct([
      { ref: "Show unchanged resources", action: "press" },
    ]);
    expect(expandUnchanged.ok, expandUnchanged.error?.message).toBe(true);
    expect(screen.getByText("Showing 1–50 of 55 resources")).toBeTruthy();
    expect(screen.getByText("vpc-01")).toBeTruthy();
    expect(screen.queryByText("vpc-55")).toBeNull();

    const unchangedNav = screen.getByRole("navigation", { name: "Unchanged resources pagination" });
    expect(unchangedNav.closest(".bg-abyss")).toBeNull();
    expect(unchangedNav.closest(".w-max")).toBeNull();

    const nextUnchangedPage = await agentAct([
      { ref: "Unchanged resources pagination", action: "next" },
    ]);
    expect(nextUnchangedPage.ok, nextUnchangedPage.error?.message).toBe(true);
    expect(screen.getByText("Showing 51–55 of 55 resources")).toBeTruthy();
    expect(screen.getByText("vpc-55")).toBeTruthy();
    expect(screen.queryByText("vpc-01")).toBeNull();

    const collapseUnchanged = await agentAct([
      { ref: "Hide unchanged resources", action: "press" },
    ]);
    expect(collapseUnchanged.ok, collapseUnchanged.error?.message).toBe(true);
    expect(screen.queryByRole("navigation", { name: "Unchanged resources pagination" })).toBeNull();
  });

  test("clamps large diff blocks over 40 lines and expands them on demand", async () => {
    const largePolicy = JSON.stringify({
      Version: "2012-10-17",
      Statement: Array.from({ length: 10 }, (_, index) => ({
        Sid: `Stmt${index + 1}`,
        Effect: "Allow",
        Action: [`s3:GetObject`, `s3:ListBucket`],
        Resource: `arn:aws:s3:::bucket-${index + 1}/*`,
      })),
    });

    const run = makeRun({
      changes: {
        changed: [
          {
            sequence: 1,
            urn: POLICY_URN,
            type: "aws:s3/bucketPolicy:BucketPolicy",
            name: "assets",
            op: "update",
            stateful: false,
            replaceReasons: [],
            properties: [
              {
                path: "policy",
                kind: "update",
                internal: false,
                secret: false,
                oldPresent: true,
                oldValue: "none",
                newPresent: true,
                newValue: largePolicy,
              },
            ],
          },
        ],
        unchanged: [],
        activity: [],
        outputs: [],
      },
    });

    await renderRun({ run, initialTab: "changes" });

    assertEveryControlNamed();
    // A diff longer than the small-diff limit starts collapsed
    const toggleLabel = "Toggle assets (aws:s3/bucketPolicy:BucketPolicy) changes";
    const toggle = screen.getByRole("button", { name: toggleLabel });
    expect(toggle.getAttribute("aria-expanded")).toBe("false");
    const openResource = await agentAct([{ ref: toggleLabel, action: "press" }]);
    expect(openResource.ok, openResource.error?.message).toBe(true);
    expect(screen.getByText("text → JSON")).toBeTruthy();
    expect(screen.queryByText(/"Stmt10"/)).toBeNull();
    const showAllBtn = screen.getByRole("button", { name: /Show all \d+ lines of policy on assets \(aws:s3\/bucketPolicy:BucketPolicy\)/ });
    const expandLines = await agentAct([{ ref: showAllBtn.getAttribute("aria-label")!, action: "press" }]);
    expect(expandLines.ok, expandLines.error?.message).toBe(true);
    expect(screen.getByText(/"Stmt10"/)).toBeTruthy();
    expect(
      screen.getByRole("button", {
        name: "Show fewer lines of policy on assets (aws:s3/bucketPolicy:BucketPolicy)",
      }),
    ).toBeTruthy();
    assertEveryControlNamed();
  });

  test("shows a Terraform run as a state version with only its changes", async () => {
    const terraformRun = makeRun({
      workspaceKind: "tofu",
      message: null,
      runtime: "OpenTofu 1.9.0",
      pulumiVersion: null,
      version: 3,
      summary: null,
      config: {},
      options: {},
      metadata: {},
      changes: {
        changed: [
          {
            sequence: 0,
            urn: "urn:tofu:prod::random:random_pet::random_pet.name",
            type: "random:random_pet",
            name: "random_pet.name",
            op: "update",
            stateful: false,
            replaceReasons: [],
            properties: [
              {
                path: "id",
                kind: "update",
                internal: false,
                secret: false,
                oldPresent: true,
                oldValue: "fond-cat",
                newPresent: true,
                newValue: "bold-dog",
              },
            ],
          },
        ],
        unchanged: [],
        activity: [],
        outputs: [],
      },
    });
    await renderRun({
      run: terraformRun,
      history: null,
      eventFeed: { events: [], phase: "ready", error: null },
      initialTab: "log",
    });

    expect(screen.getByRole("heading", { level: 1, name: "State v3" })).toBeTruthy();
    expect(screen.getByText("CLI")).toBeTruthy();
    expect(screen.getByText("OpenTofu 1.9.0")).toBeTruthy();
    expect(screen.queryByRole("tab", { name: /Log/ })).toBeNull();
    expect(screen.queryByRole("tab", { name: /Configuration/ })).toBeNull();
    expect(screen.getByRole("tab", { name: /Changes/ }).getAttribute("aria-selected")).toBe("true");
    expect(document.body.textContent).toContain("bold-dog");
    assertEveryControlNamed();
  });

  test("links a Pulumi PR and its head when the checkout SHA is absent", async () => {
    const head = "6c22ef1" + "a".repeat(33);
    await renderRun({
      run: makeRun({
        githubRepository: "acme/platform",
        metadata: {
          environment: {
            "ci.pr.number": "418",
            "ci.pr.headSHA": head,
            "git.headName": "refs/heads/scale-workers",
          },
        },
      }),
    });

    expect(screen.getByText("scale-workers")).toBeTruthy();
    expect(screen.getByRole("link", { name: "Open PR #418 in acme/platform" }).getAttribute("href"))
      .toBe("https://github.com/acme/platform/pull/418");
    expect(screen.getByRole("link", { name: /Open commit 6c22ef1/ }).getAttribute("href"))
      .toBe(`https://github.com/acme/platform/commit/${head}`);
    assertEveryControlNamed();
  });

  test("keeps a PR without a repository as text", async () => {
    await renderRun({
      run: makeRun({ metadata: { environment: { "ci.pr.number": "24", "git.head": "../bad" } } }),
    });
    expect(screen.getByText("PR #24").closest("a")).toBeNull();
    expect(screen.queryByRole("link", { name: /Open commit/ })).toBeNull();
  });

  test("links a Terraform apply to the plan it applied", async () => {
    await renderRun({
      run: makeRun({
        workspaceKind: "tofu",
        version: 5,
        actor: SAMPLE_HISTORY.updates[0].actor,
        githubRepository: "acme/infra",
        message: null,
        runtime: "OpenTofu 1.9.0",
        pulumiVersion: null,
        config: {},
        options: {},
        metadata: {
          environment: { "git.head": "b".repeat(40), "ci.pr.number": "7" },
          plan: { applied: "11111111-2222-3333-4444-555555555555", matches: true },
        },
      }),
      history: null,
      eventFeed: { events: [], phase: "ready", error: null },
    });

    expect(screen.getByRole("link", { name: "Open PR #7 in acme/infra" }).getAttribute("href"))
      .toBe("https://github.com/acme/infra/pull/7");
    expect(screen.getByText("bbbbbbb")).toBeTruthy();
    expect(screen.getByText("Ada Lovelace")).toBeTruthy();
    expect(screen.getByText("Matches review")).toBeTruthy();
    const link = screen.getByRole("link", { name: "Open applied plan" });
    expect(link.getAttribute("href")).toBe(
      "/console/acme/-/workspaces/prod/plans/11111111-2222-3333-4444-555555555555",
    );
    assertEveryControlNamed();
  });

  test("links a Terraform plan to the CI run that recorded it", async () => {
    const url = "https://github.com/acme/infra/actions/runs/42/attempts/2";
    await renderRun({
      run: makeRun({
        workspaceKind: "tofu",
        kind: "preview",
        version: null,
        message: null,
        runtime: "Terraform 1.10.5",
        pulumiVersion: null,
        config: {},
        options: {},
        metadata: {},
        ciRun: { url, system: null, workflow: "deploy", job: "plan" },
      }),
      history: null,
      eventFeed: { events: [], phase: "ready", error: null },
    });

    expect(screen.getByText("deploy / plan")).toBeTruthy();
    const link = screen.getByRole("link", { name: "Open CI run" });
    expect(link.getAttribute("href")).toBe(url);
    expect(link.getAttribute("rel")).toBe("noreferrer");
    assertEveryControlNamed();
  });

  test("links a Pulumi run to the CI run the CLI reported", async () => {
    const url = "https://github.com/acme/app/actions/runs/7";
    await renderRun({
      run: makeRun({ ciRun: { url, system: "GitHub Actions", workflow: null, job: null } }),
    });

    expect(screen.getByText("GitHub Actions")).toBeTruthy();
    expect(screen.getByRole("link", { name: "Open CI run" }).getAttribute("href")).toBe(url);
    assertEveryControlNamed();
  });

  test("shows no CI run link for a run without one", async () => {
    await renderRun({ run: makeRun({ ciRun: null }) });
    expect(screen.queryByRole("link", { name: "Open CI run" })).toBeNull();
  });

  test("titles a Terraform plan from CI as a plan", async () => {
    await renderRun({
      run: makeRun({
        workspaceKind: "tofu",
        kind: "preview",
        version: null,
        message: null,
        runtime: "Terraform 1.10.5",
        pulumiVersion: null,
        config: {},
        options: {},
        metadata: {},
      }),
      history: null,
      eventFeed: { events: [], phase: "ready", error: null },
    });

    expect(screen.getByRole("heading", { level: 1, name: "Plan" })).toBeTruthy();
    expect(screen.getByText("Terraform 1.10.5")).toBeTruthy();
    assertEveryControlNamed();
  });

  test("calls a Terraform workspace a workspace in the link back to it", async () => {
    await renderRun({
      run: makeRun({ workspaceKind: "tofu", kind: "preview", version: null, changes: { changed: [], unchanged: [], activity: [], outputs: [] } }),
      history: null,
      eventFeed: { events: [], phase: "ready", error: null },
    });

    expect(screen.getByRole("link", { name: "View workspace" })).toBeTruthy();
    expect(screen.queryByText("View stack")).toBeNull();
    assertEveryControlNamed();
  });

  test("counts the outputs a refresh-only plan changes in the run header", async () => {
    await renderRun({
      run: makeRun({
        workspaceKind: "tofu",
        kind: "refresh",
        version: null,
        message: null,
        summary: { resourceChanges: {}, outputChanges: 1 },
        changes: { changed: [], unchanged: [], activity: [], outputs: [] },
      }),
      history: null,
      eventFeed: { events: [], phase: "ready", error: null },
    });

    const changes = screen.getByText("Changes", { selector: "dt" }).parentElement!;
    expect(changes.textContent).toContain("1output changed");
    expect(changes.textContent).not.toContain("unchanged");
    assertEveryControlNamed();
  });

  test("counts an import in the run header", async () => {
    await renderRun({
      run: makeRun({
        workspaceKind: "tofu",
        kind: "preview",
        version: null,
        message: null,
        summary: { resourceChanges: { import: 1, same: 2 } },
        changes: { changed: [], unchanged: [], activity: [], outputs: [] },
      }),
      history: null,
      eventFeed: { events: [], phase: "ready", error: null },
    });

    const changes = screen.getByText("Changes", { selector: "dt" }).parentElement!;
    expect(changes.textContent).toContain("1imported");
    expect(changes.textContent).toContain("2unchanged");
  });

  test("counts each applied action in the header: replace, import, forget and delete", async () => {
    const change = (sequence: number, name: string, op: string) => ({
      sequence,
      urn: `urn:tofu:prod::terraform:terraform_data::${name}`,
      type: "terraform:terraform_data",
      name,
      op,
      stateful: false,
      replaceReasons: [],
      properties: [],
    });
    await renderRun({
      run: makeRun({
        workspaceKind: "tofu",
        summary: null,
        changes: {
          changed: [
            change(1, "terraform_data.legacy", "discard"),
            change(2, "terraform_data.gone", "delete"),
            change(3, "terraform_data.swap", "replace"),
            change(4, "terraform_data.adopted", "import"),
          ],
          unchanged: [],
          activity: [],
          outputs: [],
        },
      }),
      history: null,
      eventFeed: { events: [], phase: "ready", error: null },
    });

    const changes = screen.getByText("Changes", { selector: "dt" }).parentElement!;
    expect(changes.textContent).toContain("1deleted");
    expect(changes.textContent).toContain("1forgotten");
    expect(changes.textContent).toContain("1replaced");
    expect(changes.textContent).toContain("1imported");
    expect(changes.textContent).not.toContain("other");
  });

  test("labels the rows of a finished plan by what they do, and those of a live one as checking", async () => {
    const resource = (sequence: number, name: string, op: string) => ({
      sequence,
      urn: `urn:tofu:prod::terraform:terraform_data::${name}`,
      type: "terraform:terraform_data",
      name,
      op,
      stateful: false,
      replaceReasons: [],
      properties: [],
    });
    const preEvent = (sequence: number, name: string, op: string): RunEvent => ({
      sequence,
      kind: "resourcePre",
      severity: null,
      payload: {
        timestamp: 1000 + sequence,
        resourcePreEvent: {
          metadata: { op, urn: `urn:tofu:prod::terraform:terraform_data::${name}`, type: "terraform:terraform_data" },
        },
      },
    });
    const plan = (status: string) =>
      makeRun({
        workspaceKind: "tofu",
        kind: "preview",
        version: null,
        message: null,
        status,
        changes: {
          changed: [resource(1, "terraform_data.old", "delete"), resource(2, "terraform_data.db", "replace")],
          unchanged: [],
          activity: [],
          outputs: [],
        },
      });
    const eventFeed: RunEventFeedState = {
      events: [preEvent(1, "terraform_data.old", "delete"), preEvent(2, "terraform_data.db", "replace")],
      phase: "ready",
      error: null,
    };

    await renderRun({ run: plan("succeeded"), history: null, eventFeed });
    const card = (name: string) =>
      screen.getByRole("button", { name: `Toggle ${name} (terraform:terraform_data) changes` });
    expect(within(card("terraform_data.old")).getByText("delete")).toBeTruthy();
    expect(within(card("terraform_data.db")).getByText("replace")).toBeTruthy();
    expect(document.body.textContent).not.toContain("checking");

    cleanup();
    await renderRun({ run: plan("in-progress"), history: null, eventFeed });
    expect(within(card("terraform_data.old")).getByText("checking")).toBeTruthy();
  });

  test("labels a moved Terraform resource as a move from its previous address", async () => {
    const moved = (sequence: number, name: string, movedFrom: string, op: string, properties: RunDetail["changes"]["changed"][number]["properties"] = []) => ({
      sequence,
      urn: `urn:tofu:prod::terraform:terraform_data::${name}`,
      type: "terraform:terraform_data",
      name,
      op,
      stateful: false,
      replaceReasons: [],
      movedFrom: `urn:tofu:prod::terraform:terraform_data::${movedFrom}`,
      properties,
    });
    const preEvent = (sequence: number, name: string, op: string): RunEvent => ({
      sequence,
      kind: "resourcePre",
      severity: null,
      payload: {
        timestamp: 1000 + sequence,
        resourcePreEvent: {
          metadata: { op, urn: `urn:tofu:prod::terraform:terraform_data::${name}`, type: "terraform:terraform_data" },
        },
      },
    });
    await renderRun({
      run: makeRun({
        workspaceKind: "tofu",
        kind: "preview",
        version: null,
        message: null,
        summary: null,
        changes: {
          changed: [
            moved(1, "terraform_data.subnet_a", "terraform_data.subnet", "move"),
            moved(2, "terraform_data.cache_b", "terraform_data.cache", "update", [
              {
                path: "input",
                kind: "update",
                internal: false,
                secret: false,
                oldPresent: true,
                oldValue: "x",
                newPresent: true,
                newValue: "y",
              },
            ]),
          ],
          unchanged: [],
          activity: [],
          outputs: [],
        },
      }),
      history: null,
      eventFeed: {
        events: [preEvent(1, "terraform_data.subnet_a", "move"), preEvent(2, "terraform_data.cache_b", "update")],
        phase: "ready",
        error: null,
      },
    });

    const toggle = (name: string) =>
      screen.getByRole("button", { name: `Toggle ${name} (terraform:terraform_data) changes` });
    const moveCard = toggle("terraform_data.subnet_a");
    expect(within(moveCard).getByText("move")).toBeTruthy();
    expect(moveCard.textContent).not.toContain("checking");
    expect(screen.getAllByText("moved from terraform_data.subnet")).toHaveLength(2);
    expect(document.body.textContent).not.toContain("No property changes recorded.");

    const changedCard = toggle("terraform_data.cache_b");
    expect(changedCard.textContent).toContain("moved from terraform_data.cache");
    expect(screen.getAllByText("moved from terraform_data.cache")).toHaveLength(1);
    expect(document.body.textContent).toContain("input");
    assertEveryControlNamed();
  });

  test("opens a preview with a callout naming its deletes and replacements, stateful ones first", async () => {
    const resource = (
      sequence: number,
      name: string,
      type: string,
      op: string,
      stateful: boolean,
      replaceReasons: string[] = [],
    ) => ({
      sequence,
      urn: `urn:tofu:prod::${type}::${name}`,
      type,
      name,
      op,
      stateful,
      replaceReasons,
      properties: [],
    });
    const deletes = Array.from({ length: 11 }, (_, i) =>
      resource(10 + i, `aws_sns_topic.t${i}`, "aws:aws_sns_topic", "delete", false),
    );
    await renderRun({
      run: makeRun({
        workspaceKind: "tofu",
        kind: "preview",
        version: null,
        message: null,
        changes: {
          changed: [
            ...deletes,
            resource(1, "aws_db_instance.main", "aws:aws_db_instance", "replace", true, [
              "engine",
              "identifier",
              "kms_key_id",
              "storage_encrypted",
            ]),
            resource(2, "aws_s3_bucket.logs", "aws:aws_s3_bucket", "discard", true),
          ],
          unchanged: [],
          activity: [],
          outputs: [],
        },
      }),
      history: null,
      eventFeed: { events: [], phase: "ready", error: null },
    });

    const callout = screen.getByRole("alert");
    expect(callout.textContent).toContain(
      "This plan deletes or replaces 1 stateful resource. Data in it can be lost; check backups first.",
    );
    expect(callout.textContent).toContain("1 replace · 11 deletes · 1 forget");
    const items = within(callout).getAllByRole("listitem");
    expect(items).toHaveLength(11);
    expect(items[0]?.textContent).toContain("aws_db_instance.main");
    expect(items[0]?.textContent).toContain("forced by engine, identifier, kms_key_id, and 1 more");
    expect(items[1]?.textContent).toContain("delete");
    expect(callout.textContent).not.toContain("aws_s3_bucket.logs");
    expect(items[10]?.textContent).toBe("and 3 more");
    assertEveryControlNamed();
  });

  test("warns without a data-loss alert when a stateful resource is only forgotten", async () => {
    await renderRun({
      run: makeRun({
        workspaceKind: "tofu",
        kind: "preview",
        version: null,
        message: null,
        changes: {
          changed: [
            {
              sequence: 1,
              urn: "urn:tofu:prod::aws:aws_s3_bucket::aws_s3_bucket.logs",
              type: "aws:aws_s3_bucket",
              name: "aws_s3_bucket.logs",
              op: "discard",
              stateful: true,
              replaceReasons: [],
              properties: [],
            },
          ],
          unchanged: [],
          activity: [],
          outputs: [],
        },
      }),
      history: null,
      eventFeed: { events: [], phase: "ready", error: null },
    });

    expect(screen.queryByRole("alert")).toBeNull();
    expect(screen.getByText(/This plan removes resources from state without deleting them/)).toBeTruthy();
    expect(screen.getByText(/1 forget/)).toBeTruthy();
    // The resource's own card and the run log use the same word.
    expect(document.body.textContent).not.toMatch(/discard/i);
  });

  test("shows no destructive callout on an applied run or a preview without deletes", async () => {
    await renderRun({ run: makeRun() });
    expect(screen.queryByText(/Destructive changes/)).toBeNull();

    cleanup();
    const createOnly = makeRun({
      version: null,
      kind: "preview",
      message: null,
      changes: {
        changed: makeRun().changes.changed.filter((change) => change.op !== "replace"),
        unchanged: [],
        activity: [],
        outputs: [],
      },
    });
    await renderRun({ run: createOnly, history: null });
    expect(screen.queryByText(/Destructive changes/)).toBeNull();
  });

  test("omits zero unchanged counts on create-only runs and activity-only unchanged cards", async () => {
    const createOnly = makeRun({
      summary: { resourceChanges: { create: 6 } },
      changes: {
        changed: [
          {
            sequence: 1,
            urn: BUCKET_URN,
            type: "aws:s3/bucket:Bucket",
            name: "assets",
            op: "create",
            stateful: false,
            replaceReasons: [],
            properties: [],
          },
        ],
        unchanged: [],
        activity: [
          {
            sequence: 2,
            urn: REFRESH_URN,
            type: "aws:rds/instance:Instance",
            name: "primary-db",
            op: "refresh",
            stateful: false,
            replaceReasons: [],
            properties: [],
          },
        ],
        outputs: [],
      },
    });
    await renderRun({ run: createOnly, initialTab: "changes" });
    expect(screen.queryByText("unchanged")).toBeNull();
    expect(screen.getByText("1 refreshed without changes")).toBeTruthy();
    expect(screen.queryByText(/0 unchanged/)).toBeNull();

    cleanup();
    const emptyRun = makeRun({
      summary: { resourceChanges: {} },
      changes: { changed: [], unchanged: [], activity: [], outputs: [] },
    });
    await renderRun({ run: emptyRun, initialTab: "changes" });
    expect(screen.getByText("unchanged")).toBeTruthy();
  });

  test("pauses follow on upward scroll and resumes on Jump to bottom in live Log", async () => {
    const liveRun = makeRun({ status: "in-progress", endedAt: null });
    await renderRun({
      run: liveRun,
      eventFeed: { events: SAMPLE_EVENTS, phase: "streaming", error: null },
      initialTab: "log",
    });

    expect(screen.getByText("Receiving run events")).toBeTruthy();
    expect(screen.getByText("Following live output")).toBeTruthy();

    const viewport = screen.getByRole("region", { name: "Run log output" });
    Object.defineProperty(viewport, "scrollHeight", { configurable: true, value: 1000 });
    Object.defineProperty(viewport, "clientHeight", { configurable: true, value: 300 });
    viewport.scrollTop = 100;
    fireEvent.scroll(viewport);

    expect(screen.getByText("Follow paused")).toBeTruthy();

    const jump = await agentAct([{ ref: "Jump to bottom", action: "press" }]);
    expect(jump.ok, jump.error?.message).toBe(true);
    expect(viewport.scrollTop).toBe(1000);
    expect(screen.getByText("Following live output")).toBeTruthy();
  });

  test("heads a diagnostic for a resource without a step with its type and name", async () => {
    const urn =
      "urn:pulumi:prod::platform::acme:web:Site$aws:s3/bucket:Bucket::site-logs";
    await renderRun({
      initialTab: "log",
      eventFeed: {
        events: [
          {
            sequence: 1,
            kind: "diagnostic",
            severity: "warning",
            payload: { diagnosticEvent: { urn, message: "bucket ACL is deprecated" } },
          },
        ],
        phase: "ready",
        error: null,
      },
    });

    const logText = screen.getByRole("region", { name: "Run log output" }).textContent ?? "";
    expect(logText).toContain("aws:s3/bucket:Bucket (site-logs):");
    expect(logText).not.toContain("pulumi:pulumi:Stack:");
    expect(logText).not.toContain("acme:web:Site");
  });

  test("useRunEvents drains multiple pages, preserves buffer on error, retries from cursor, and serializes final drain", async () => {
    const calls: { after: number; aborted?: boolean }[] = [];
    let failSecondPage = true;
    let resolveInFlight: ((val: { events: RunEvent[]; nextAfter: number | null }) => void) | null = null;
    let blockInFlight = false;

    const fetchEvents: RunEventsFetcher = (_org, _project, _stack, _id, after, signal) => {
      const record: { after: number; aborted?: boolean } = { after };
      calls.push(record);
      signal?.addEventListener("abort", () => {
        record.aborted = true;
      });

      if (after === -1) {
        return Promise.resolve({
          events: [{ sequence: 1, kind: "prelude", severity: null, payload: {} }],
          nextAfter: 1,
        });
      }
      if (after === 1 && failSecondPage) {
        failSecondPage = false;
        return Promise.reject(new Error("transient network error"));
      }
      if (after === 1) {
        return Promise.resolve({
          events: [{ sequence: 2, kind: "stdout", severity: null, payload: { stdoutEvent: { message: "ok" } } }],
          nextAfter: null,
        });
      }
      if (after === 2 && blockInFlight) {
        blockInFlight = false;
        return new Promise((resolve) => {
          resolveInFlight = resolve;
        });
      }
      return Promise.resolve({
        events: [{ sequence: 3, kind: "summary", severity: null, payload: { summaryEvent: {} } }],
        nextAfter: null,
      });
    };

    let latestState: ReturnType<typeof useRunEvents> | null = null;
    function HookHarness({ status }: { status: string }) {
      const state = useRunEvents({
        org: "acme",
        project: "platform",
        stack: "prod",
        runId: "run-live",
        status,
        fetchEvents,
        pollIntervalMs: 60_000,
      });
      latestState = state;
      return <div data-testid="count">{state.events.length}</div>;
    }

    const { rerender, unmount } = render(<HookHarness status="in-progress" />);

    await waitFor(() => expect(latestState?.phase).toBe("error"));
    // Page 1 stayed buffered despite page 2 failure
    expect(latestState!.events.map((e) => e.sequence)).toEqual([1]);

    // Retry resumes from cursor 1 (not -1)
    act(() => {
      latestState!.retry();
    });
    await waitFor(() => expect(latestState?.phase).toBe("streaming"));
    expect(latestState!.events.map((e) => e.sequence)).toEqual([1, 2]);
    expect(calls.map((c) => c.after)).toEqual([-1, 1, 1]);

    // Start an in-flight drain, then transition to succeeded before it completes -> serialized final drain
    blockInFlight = true;
    act(() => {
      latestState!.retry();
    });
    await waitFor(() => expect(resolveInFlight).not.toBeNull());

    rerender(<HookHarness status="succeeded" />);
    // Still only one request for after=2 in flight; final drain waits until it settles
    expect(calls.filter((c) => c.after === 2)).toHaveLength(1);

    act(() => {
      resolveInFlight!({
        events: [],
        nextAfter: null,
      });
    });

    await waitFor(() => expect(latestState?.phase).toBe("ready"));
    expect(latestState!.events.map((e) => e.sequence)).toEqual([1, 2, 3]);

    // Unmount aborts an in-flight request cleanly
    unmount();
    let aborted = false;
    const hangingFetch: RunEventsFetcher = (_o, _p, _s, _id, _after, signal) =>
      new Promise(() => {
        signal?.addEventListener("abort", () => {
          aborted = true;
        });
      });
    function AbortHarness() {
      useRunEvents({
        org: "acme",
        project: "platform",
        stack: "prod",
        runId: "run-abort",
        status: "in-progress",
        fetchEvents: hangingFetch,
        pollIntervalMs: 60_000,
      });
      return null;
    }
    const mounted = render(<AbortHarness />);
    mounted.unmount();
    expect(aborted).toBe(true);
  });

  test("keeps internal-only prompts and clamped diff expansion controls free of label collisions", async () => {
    const manyProps = (prefix: string) =>
      Array.from({ length: 32 }, (_, index) => ({
        path: `${prefix}${index}`,
        kind: "add" as const,
        internal: false,
        secret: false,
        oldPresent: false,
        oldValue: null,
        newPresent: true,
        newValue: `val-${index}`,
      }));

    const longObject = Object.fromEntries(
      Array.from({ length: 45 }, (_, index) => [`key_${index}`, `value-${index}`]),
    );
    const longScalar = "x".repeat(2_200);

    const run = makeRun({
      changes: {
        changed: [
          {
            sequence: 1,
            urn: POLICY_URN,
            type: "aws:s3/bucketPolicy:BucketPolicy",
            name: "assets",
            op: "update",
            stateful: false,
            replaceReasons: [],
            properties: [
              {
                path: "__defaults",
                kind: "update",
                internal: true,
                secret: false,
                oldPresent: true,
                oldValue: ["acl"],
                newPresent: true,
                newValue: ["acl", "policy"],
              },
            ],
          },
          {
            sequence: 2,
            urn: BUCKET_URN,
            type: "aws:s3/bucket:Bucket",
            name: "assets",
            op: "update",
            stateful: false,
            replaceReasons: [],
            properties: [
              {
                path: "__defaults",
                kind: "update",
                internal: true,
                secret: false,
                oldPresent: true,
                oldValue: ["bucket"],
                newPresent: true,
                newValue: ["bucket", "tags"],
              },
            ],
          },
          {
            sequence: 3,
            urn: WORKER_URN,
            type: "aws:lambda/function:Function",
            name: "worker",
            op: "create",
            stateful: false,
            replaceReasons: [],
            properties: [
              {
                path: "a_policy",
                kind: "add",
                internal: false,
                secret: false,
                oldPresent: false,
                oldValue: null,
                newPresent: true,
                newValue: longObject,
              },
              {
                path: "a_policyDocument",
                kind: "add",
                internal: false,
                secret: false,
                oldPresent: false,
                oldValue: null,
                newPresent: true,
                newValue: longScalar,
              },
              ...manyProps("env"),
            ],
          },
        ],
        unchanged: [],
        activity: [],
        outputs: [],
      },
    });

    await renderRun({
      run,
      initialTab: "changes",
      eventFeed: { events: [], phase: "ready", error: null },
    });
    const workerToggle = screen.getByRole("button", {
      name: "Toggle worker (aws:lambda/function:Function) changes",
    });
    expect(workerToggle.getAttribute("aria-expanded")).toBe("false");
    const expanded = await agentAct([
      { ref: "Toggle worker (aws:lambda/function:Function) changes", action: "press" },
    ]);
    expect(expanded.ok, expanded.error?.message).toBe(true);

    const labels = assertEveryControlNamed().map((entry) => entry.label);
    expect(labels).toContain("Include internal properties");
    expect(labels).toContain("Show all internal properties (assets (aws:s3/bucketPolicy:BucketPolicy))");
    expect(labels).toContain("Show all internal properties (assets (aws:s3/bucket:Bucket))");
    expect(labels).toContain("Show 14 more properties on worker (aws:lambda/function:Function)");
    expect(labels).toContain("Show all 47 lines of a_policy on worker (aws:lambda/function:Function)");
    expect(labels).toContain("Show full value of a_policyDocument on worker (aws:lambda/function:Function)");

    const reveal = await agentAct([
      { ref: "Show all internal properties (assets (aws:s3/bucketPolicy:BucketPolicy))", action: "press" },
    ]);
    expect(reveal.ok, reveal.error?.message).toBe(true);
    const policyCard = screen
      .getByRole("button", { name: "Toggle assets (aws:s3/bucketPolicy:BucketPolicy) changes" })
      .closest("[data-slot='collapsible']")!;
    const bucketCard = screen
      .getByRole("button", { name: "Toggle assets (aws:s3/bucket:Bucket) changes" })
      .closest("[data-slot='collapsible']")!;
    expect(within(policyCard as HTMLElement).getByText("__defaults")).toBeTruthy();
    expect(within(bucketCard as HTMLElement).getByText("__defaults")).toBeTruthy();
    assertEveryControlNamed();
  });
});
