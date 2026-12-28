import { Link } from "@tanstack/react-router";
import type { ReactElement } from "react";

import { maskSecrets, type StackTab } from "@/components/stack/stack-model";
import type { CiRun, PulumiResource, StackDetail, UpdateHistoryRow } from "@/lib/api";

type Checkpoint = { version: number; deployment: Record<string, unknown> };

/** A run as its console address needs it: applied runs by version, the rest by id. */
export interface RunAddress {
  id: string;
  version: number | null;
}

/** The project segment that addresses a Terraform workspace by organization and name. */
export const TOFU_PATH_PROJECT = "-";

/** What the console shows and allows for one kind of workspace. */
export interface WorkspaceKindRules {
  /** The project segment of console and API paths; a Terraform workspace's project is not in it. */
  pathProject(project: string): string;
  stackLink(org: string, project: string, stack: string, tab?: StackTab): ReactElement;
  runLink(org: string, project: string, stack: string, run: RunAddress): ReactElement;
  projectLink(org: string, project: string): ReactElement;
  /** How headers name the stack; a Terraform workspace is named by organization alone. */
  displayPath(org: string, project: string, stack: string): string;
  /** What the console calls the thing: "stack" for Pulumi, "workspace" for Terraform. */
  noun: string;
  /** The stack switcher lists the other stacks of the project. */
  listsSiblings: boolean;
  /** The header links the project, which the stack's address does not name. */
  projectChip: boolean;
  /** Badge beside the stack name; null for Pulumi, the default kind. */
  badge: string | null;
  lockLabel: string;
  versionLabel: string;
  /** Label for the run header's tool version field. */
  clientLabel: string;
  toolVersion(version: string): string;
  runLabel(kind: string, version: number | null): string;
  runMenuItemLabel(row: UpdateHistoryRow, previewPrefixes: Map<string, string>): string;
  /** Runs record engine events, so they have a log and configuration. */
  runLog: boolean;
  filtersRunsByKind: boolean;
  /** Runs carry the commit, pull request, and plan they were reviewed with. */
  planReview: boolean;
  /** What names a run's CI run beside its link: the CI system, or the workflow and job. */
  ciRunCaption(run: CiRun): string | null;
  settingsSection: "compaction" | "connect";
  /** The tool a drift check compares state with, as drift messages name it. */
  driftTool: string;
  /** The command that changes infrastructure. */
  applyCommand: string;
  /** What the user edits to change infrastructure. */
  codeNoun: string;
  /** How to run the scheduled drift check that reports to state-db. */
  driftCheckHint: string;
  emptyResourcesHint: string;
  emptyOutputsHint: string;
  emptyActivityHint: string;
  destroyHint: string;
  secretsCommand(detail: StackDetail): string | undefined;
  countResources(resources: PulumiResource[]): number;
  hasResources(detail: StackDetail): boolean;
  stateUnreadable(detail: StackDetail): boolean;
  canDownloadState(detail: StackDetail): boolean;
  redactedExport(checkpoint: Checkpoint, project: string, stack: string): { json: string; filename: string };
  /** State history shows each version's Terraform serial. */
  showsSerial: boolean;
  /** What restoring an earlier version does, for the confirmation dialog. */
  restoreDescription(version: number): string;
}

export const PULUMI_WORKSPACE: WorkspaceKindRules = {
  pathProject: (project) => project,
  stackLink: (org, project, stack, tab) => (
    <Link to="/console/$org/$project/$stack" params={{ org, project, stack }} search={{ tab }} />
  ),
  runLink: (org, project, stack, run) =>
    run.version === null ? (
      <Link
        to="/console/$org/$project/$stack/previews/$updateId"
        params={{ org, project, stack, updateId: run.id }}
      />
    ) : (
      <Link
        to="/console/$org/$project/$stack/updates/$version"
        params={{ org, project, stack, version: String(run.version) }}
      />
    ),
  projectLink: (org, project) => <Link to="/console/$org/$project" params={{ org, project }} />,
  displayPath: (org, project, stack) => `${org} / ${project} / ${stack}`,
  noun: "stack",
  listsSiblings: true,
  projectChip: false,
  badge: null,
  lockLabel: "Update lock",
  versionLabel: "Checkpoint",
  clientLabel: "Pulumi",
  toolVersion: (version) => `Pulumi ${version}`,
  runLabel: (kind, version) =>
    version === null
      ? kind === "refresh" ? "Drift check" : "Preview"
      : `${capitalize(kind)} v${version}`,
  runMenuItemLabel: (row, previewPrefixes) =>
    row.version === null
      ? `Open ${row.kind === "refresh" ? "drift check" : "preview"} (${previewPrefixes.get(row.id) ?? row.id})`
      : `Open ${capitalize(row.kind)} (v${row.version})`,
  runLog: true,
  filtersRunsByKind: true,
  planReview: false,
  // The Pulumi CLI reports its CI system but not the workflow or job.
  ciRunCaption: (run) => run.system,
  settingsSection: "compaction",
  driftTool: "Pulumi",
  applyCommand: "pulumi up",
  codeNoun: "Pulumi program",
  driftCheckHint: "Run pulumi refresh --preview-only on a schedule in CI to check this stack for drift.",
  emptyResourcesHint: "Run pulumi up on this stack to deploy resources.",
  emptyOutputsHint: "Export values with pulumi.export(...).",
  emptyActivityHint: "Update and preview runs for this stack will appear here.",
  destroyHint: "Destroy the stack’s resources with the Pulumi CLI before deleting it.",
  secretsCommand: () => undefined,
  countResources: (resources) => resources.length,
  hasResources: (detail) => !detail.resources.every((resource) => resource.type === "pulumi:pulumi:Stack"),
  stateUnreadable: () => false,
  canDownloadState: () => true,
  redactedExport: (checkpoint, project, stack) => {
    const deployment = { ...checkpoint.deployment };
    if ("secrets_providers" in deployment) deployment.secrets_providers = "[secret]";
    return {
      json: JSON.stringify(maskSecrets({ ...checkpoint, deployment }), null, 2),
      filename: `${project}-${stack}.redacted.json`,
    };
  },
  showsSerial: false,
  restoreDescription: (version) =>
    `Writes checkpoint v${version} as a new version, the same way pulumi stack import does. Resources change only on the next pulumi up.`,
};

/**
 * Terraform and OpenTofu: applies are state versions ("State vN"), CI plans are "Plan", and CI
 * refresh-only plans are "Drift check".
 */
export const TOFU_WORKSPACE: WorkspaceKindRules = {
  pathProject: () => TOFU_PATH_PROJECT,
  stackLink: (org, _project, workspace, tab) => (
    <Link to="/console/$org/-/workspaces/$workspace" params={{ org, workspace }} search={{ tab }} />
  ),
  runLink: (org, _project, workspace, run) =>
    run.version === null ? (
      <Link
        to="/console/$org/-/workspaces/$workspace/plans/$planId"
        params={{ org, workspace, planId: run.id }}
      />
    ) : (
      <Link
        to="/console/$org/-/workspaces/$workspace/runs/$version"
        params={{ org, workspace, version: String(run.version) }}
      />
    ),
  projectLink: (org, project) => (
    <Link to="/console/$org/-/projects/$project" params={{ org, project }} />
  ),
  displayPath: (org, _project, workspace) => `${org} / ${workspace}`,
  noun: "workspace",
  listsSiblings: false,
  projectChip: true,
  badge: "Terraform",
  lockLabel: "Lock",
  versionLabel: "Version",
  clientLabel: "CLI",
  toolVersion: (version) => version,
  runLabel: (kind, version) =>
    version === null ? (kind === "refresh" ? "Drift check" : "Plan") : `State v${version}`,
  runMenuItemLabel: (row, previewPrefixes) =>
    row.version === null
      ? `Open ${row.kind === "refresh" ? "drift check" : "plan"} (${previewPrefixes.get(row.id) ?? row.id})`
      : `Open State (v${row.version})`,
  runLog: false,
  filtersRunsByKind: false,
  planReview: true,
  ciRunCaption: (run) => [run.workflow, run.job].filter(Boolean).join(" / ") || null,
  settingsSection: "connect",
  driftTool: "Terraform",
  applyCommand: "terraform apply",
  codeNoun: "Terraform configuration",
  driftCheckHint:
    "Run the state-db GitHub Action with mode: drift on a schedule in CI to check this workspace for drift.",
  emptyResourcesHint: "Run terraform apply in this workspace to deploy resources.",
  emptyOutputsHint: "Declare output blocks in the configuration.",
  emptyActivityHint: "Plan and apply runs for this workspace will appear here.",
  destroyHint: "Run terraform destroy (or tofu destroy) before deleting the workspace.",
  secretsCommand: (detail) =>
    detail.pulumiVersion?.startsWith("OpenTofu") ? "tofu output -json" : "terraform output -json",
  // Count resource instances, not the workspace and module entries.
  countResources: (resources) => resources.filter((resource) => resource.custom !== false).length,
  // Terraform state has no root resource; an unreadable (encrypted) state has no count.
  hasResources: (detail) => detail.resourceCount !== 0,
  stateUnreadable: (detail) => detail.resourceCount === null && detail.lastUpdate !== null,
  canDownloadState: (detail) => detail.stateExportable === true,
  redactedExport: (checkpoint, project, stack) => ({
    json: JSON.stringify(maskSecrets(checkpoint.deployment), null, 2),
    filename: `${project}-${stack}.redacted.tfstate`,
  }),
  showsSerial: true,
  restoreDescription: (version) =>
    `Writes state v${version} as a new version with the next serial and the same lineage. Infrastructure changes only on the next terraform apply.`,
};

/** Rules for a workspace kind; responses that predate Terraform workspaces omit it. */
export function workspaceKindRules(kind: string | undefined): WorkspaceKindRules {
  return kind === "tofu" ? TOFU_WORKSPACE : PULUMI_WORKSPACE;
}

/** The kind a path's project segment addresses; "-" is reserved from Pulumi project names. */
export function kindForPathProject(project: string): "pulumi" | "tofu" {
  return project === TOFU_PATH_PROJECT ? "tofu" : "pulumi";
}

/** Display name for a workspace kind; `tofu` covers both Terraform and OpenTofu. */
export function workspaceKindLabel(kind: string | undefined): string {
  if (kind === "tofu") return "Terraform";
  if (kind === undefined || kind === "pulumi") return "Pulumi";
  return kind;
}

/** Deletion needs an empty state and no run or lock holding the stack. */
export function canDeleteStack(detail: StackDetail): boolean {
  const running = detail.lastUpdate?.status === "in-progress";
  return !workspaceKindRules(detail.kind).hasResources(detail) && !running && !detail.lock;
}

export function capitalize(value: string): string {
  return value.length > 0 ? `${value[0].toUpperCase()}${value.slice(1)}` : value;
}
