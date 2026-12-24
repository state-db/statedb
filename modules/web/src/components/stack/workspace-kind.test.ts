import { describe, expect, test } from "bun:test";

import {
  canDeleteStack,
  kindForPathProject,
  PULUMI_WORKSPACE,
  TOFU_WORKSPACE,
  workspaceKindRules,
} from "@/components/stack/workspace-kind";
import type { StackDetail, UpdateHistoryRow } from "@/lib/api";

function detail(overrides: Partial<StackDetail>): StackDetail {
  return {
    id: "stack-1",
    workspaceId: "workspace-1",
    createdAt: "2026-01-01T00:00:00Z",
    org: "acme",
    project: "network",
    name: "prod",
    version: 1,
    resourceCount: 0,
    lastUpdate: null,
    lock: null,
    resources: [],
    pulumiVersion: null,
    tags: {},
    baseSnapshotVersion: 0,
    journalEntriesSinceCompaction: 0,
    canRename: false,
    ...overrides,
  };
}

const APPLIED = {
  id: "update-1",
  kind: "update",
  status: "succeeded",
  startedAt: "2026-01-01T00:00:00Z",
  version: 1,
  actor: null,
} as unknown as NonNullable<StackDetail["lastUpdate"]>;

describe("workspaceKindRules", () => {
  test("treats tofu as Terraform and anything else as Pulumi", () => {
    expect(workspaceKindRules("tofu")).toBe(TOFU_WORKSPACE);
    expect(workspaceKindRules("pulumi")).toBe(PULUMI_WORKSPACE);
    expect(workspaceKindRules(undefined)).toBe(PULUMI_WORKSPACE);
  });

  test("names runs for each kind", () => {
    expect(PULUMI_WORKSPACE.runLabel("destroy", 3)).toBe("Destroy v3");
    expect(PULUMI_WORKSPACE.runLabel("preview", null)).toBe("Preview");
    expect(TOFU_WORKSPACE.runLabel("update", 3)).toBe("State v3");
    expect(TOFU_WORKSPACE.runLabel("preview", null)).toBe("Plan");
    expect(PULUMI_WORKSPACE.runLabel("refresh", null)).toBe("Drift check");
    expect(PULUMI_WORKSPACE.runLabel("refresh", 4)).toBe("Refresh v4");
    expect(TOFU_WORKSPACE.runLabel("refresh", null)).toBe("Drift check");

    const row = { id: "abcdef123456", version: null, kind: "preview" } as UpdateHistoryRow;
    const prefixes = new Map([["abcdef123456", "abcdef12"]]);
    expect(PULUMI_WORKSPACE.runMenuItemLabel(row, prefixes)).toBe("Open preview (abcdef12)");
    expect(TOFU_WORKSPACE.runMenuItemLabel(row, prefixes)).toBe("Open plan (abcdef12)");
    expect(TOFU_WORKSPACE.runMenuItemLabel({ ...row, kind: "refresh" }, prefixes)).toBe(
      "Open drift check (abcdef12)",
    );
    expect(TOFU_WORKSPACE.runMenuItemLabel({ ...row, version: 2, kind: "update" }, prefixes)).toBe("Open State (v2)");
  });
});

describe("console addresses", () => {
  test("Pulumi stacks live under their project", () => {
    expect(PULUMI_WORKSPACE.stackLink("acme", "network", "prod").props).toMatchObject({
      to: "/console/$org/$project/$stack",
      params: { org: "acme", project: "network", stack: "prod" },
    });
    expect(PULUMI_WORKSPACE.runLink("acme", "network", "prod", { id: "u1", version: 4 }).props).toMatchObject({
      to: "/console/$org/$project/$stack/updates/$version",
      params: { version: "4" },
    });
    expect(PULUMI_WORKSPACE.projectLink("acme", "network")).not.toBeNull();
  });

  test("Terraform workspaces live under the dash segment", () => {
    expect(TOFU_WORKSPACE.pathProject("default")).toBe("-");
    expect(TOFU_WORKSPACE.stackLink("acme", "default", "net").props).toMatchObject({
      to: "/console/$org/-/workspaces/$workspace",
      params: { org: "acme", workspace: "net" },
    });
    expect(TOFU_WORKSPACE.runLink("acme", "-", "net", { id: "p1", version: null }).props).toMatchObject({
      to: "/console/$org/-/workspaces/$workspace/plans/$planId",
      params: { planId: "p1" },
    });
    expect(TOFU_WORKSPACE.runLink("acme", "-", "net", { id: "u1", version: 2 }).props).toMatchObject({
      to: "/console/$org/-/workspaces/$workspace/runs/$version",
      params: { version: "2" },
    });
    expect(TOFU_WORKSPACE.projectLink("acme", "default").props).toMatchObject({
      to: "/console/$org/-/projects/$project",
      params: { org: "acme", project: "default" },
    });
    expect(kindForPathProject("-")).toBe("tofu");
    expect(kindForPathProject("network")).toBe("pulumi");
  });
});

describe("canDeleteStack", () => {
  test("a Pulumi stack with only its root resource can be deleted", () => {
    expect(canDeleteStack(detail({ resources: [{ urn: "root", type: "pulumi:pulumi:Stack" }] }))).toBe(true);
    expect(
      canDeleteStack(detail({ resources: [{ urn: "root", type: "pulumi:pulumi:Stack" }, { urn: "b", type: "aws:s3:Bucket" }] })),
    ).toBe(false);
  });

  test("a Terraform workspace needs a zero resource count", () => {
    expect(canDeleteStack(detail({ kind: "tofu", resourceCount: 0 }))).toBe(true);
    expect(canDeleteStack(detail({ kind: "tofu", resourceCount: 2 }))).toBe(false);
  });

  test("encrypted Terraform state has no count and cannot be deleted", () => {
    const encrypted = detail({ kind: "tofu", resourceCount: null, lastUpdate: APPLIED });
    expect(TOFU_WORKSPACE.stateUnreadable(encrypted)).toBe(true);
    expect(canDeleteStack(encrypted)).toBe(false);
  });

  test("a lock or a running update blocks deletion of either kind", () => {
    const lock = { lockId: "lock-1", lockedBy: "user:1", lockedAt: "2026-01-01T00:00:00Z" };
    expect(canDeleteStack(detail({ kind: "tofu", lock }))).toBe(false);
    expect(canDeleteStack(detail({ lock }))).toBe(false);
    expect(canDeleteStack(detail({ lastUpdate: { ...APPLIED, status: "in-progress" } }))).toBe(false);
  });
});
