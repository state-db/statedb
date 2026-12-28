import { Button } from "@ui-sdk/react/button";
import { Layers } from "lucide-react";
import { useState } from "react";

import {
  SdkInfoTooltip,
  SdkSkeleton,
  SdkStatusPill,
  SdkTimestamp,
  SdkToneBadge,
} from "@/components/sdk/controls";
import { focusRing } from "@/components/sdk/styles";
import { DriftBadge, isDrifted } from "@/components/stack/drift";
import { workspaceKindLabel, workspaceKindRules } from "@/components/stack/workspace-kind";
import { type Workspace, type WorkspaceLastUpdate } from "@/lib/api";
import { cn } from "@/lib/utils";

export type StackFilter = "all" | "running" | "failed" | "drifted";

export function useScopedPage(scopeKey: string) {
  const [state, setState] = useState({ scopeKey, page: 1 });
  const page = state.scopeKey === scopeKey ? state.page : 1;
  const setPage = (nextPage: number) => setState({ scopeKey, page: nextPage });
  return [page, setPage] as const;
}

const rowGridClass =
  "md:grid md:grid-cols-[minmax(0,1.3fr)_minmax(0,2fr)_5.5rem_6.5rem] md:items-center md:gap-4";

export function StacksTable({
  rows,
  grouped,
  showKind,
}: {
  rows: Workspace[];
  grouped: boolean;
  showKind: boolean;
}) {
  return (
    <section aria-label="Stacks" className="overflow-hidden rounded-xl border bg-card">
      <StacksTableHead />
      {grouped ? (
        groupByProject(rows).map((group) => (
          <section
            key={`${group.org}/${group.project}`}
            aria-label={`${group.org}/${group.project} ${workspaceKindRules(group.rows[0]?.kind).noun}s`}
            className="border-t first:border-t-0 md:first:border-t"
          >
            <ProjectGroupHeading group={group} />
            <StackRows rows={group.rows} showKind={showKind} />
          </section>
        ))
      ) : (
        <StackRows rows={rows} showKind={showKind} />
      )}
    </section>
  );
}

function StacksTableHead() {
  return (
    <div
      aria-hidden="true"
      className={cn(
        "hidden border-b bg-muted/30 px-4 py-2 text-[11px] font-medium text-muted-foreground",
        rowGridClass,
      )}
    >
      <span>Stack</span>
      <span>Last update</span>
      <span className="text-right">Resources</span>
      <span>State</span>
    </div>
  );
}

function ProjectGroupHeading({ group }: { group: ProjectGroup }) {
  const summary = summarizeStacks(group.rows);
  return (
    <div className="flex flex-wrap items-center justify-between gap-2 border-b bg-muted/45 px-3 py-2 sm:px-4">
      <h2 className="flex min-w-0 items-center gap-2 text-sm font-semibold">
        <Layers className="size-3.5 shrink-0 text-primary" aria-hidden="true" />
        <span className="min-w-0 wrap-anywhere">
          <span className="font-normal text-muted-foreground">{group.org} / </span>
          {group.project}
        </span>
      </h2>
      <div className="flex flex-wrap items-center gap-1.5">
        {summary.failed > 0 && (
          <SdkToneBadge tone="destructive">{summary.failed} failed</SdkToneBadge>
        )}
        {summary.drifted > 0 && (
          <SdkToneBadge tone="warning">{summary.drifted} drifted</SdkToneBadge>
        )}
        <SdkToneBadge tone="muted" className="font-mono">
          {summary.stacks} {pluralize(workspaceKindRules(group.rows[0]?.kind).noun, summary.stacks)}
        </SdkToneBadge>
        <SdkToneBadge tone="muted" className="font-mono">
          {formatResourceTotal(summary.resources, summary.resourcesUncounted)}{" "}
          {pluralize("resource", summary.resources)}
        </SdkToneBadge>
      </div>
    </div>
  );
}

function StackRows({ rows, showKind }: { rows: Workspace[]; showKind: boolean }) {
  return (
    <ul className="divide-y divide-border/70">
      {rows.map((row) => (
        <StackRow key={row.id} row={row} showKind={showKind} />
      ))}
    </ul>
  );
}

function StackRow({ row, showKind }: { row: Workspace; showKind: boolean }) {
  const running = isActiveUpdate(row);
  return (
    <li
      className={cn(
        "grid grid-cols-[minmax(0,1fr)_auto] gap-x-3 gap-y-1.5 px-3 py-2.5 transition-colors hover:bg-accent/40 sm:px-4",
        rowGridClass,
      )}
    >
      <div className="flex min-w-0 items-center gap-2">
        <Button
          aria-label={`Open ${workspaceKindRules(row.kind).noun} ${row.org}/${row.project}/${row.stack}`}
          render={workspaceKindRules(row.kind).stackLink(row.org, row.project, row.stack)}
          className={cn(
            "min-w-0 truncate rounded text-sm font-semibold text-primary hover:underline",
            focusRing,
          )}
        >
          {row.stack}
        </Button>
        {showKind && (
          <SdkToneBadge tone="outline" className="font-mono">
            {workspaceKindLabel(row.kind)}
          </SdkToneBadge>
        )}
        {isDrifted(row.drift) && <DriftBadge drift={row.drift} />}
      </div>

      <div className="col-span-2 row-start-2 flex min-w-0 flex-wrap items-center gap-x-2 gap-y-1 text-xs md:col-span-1 md:row-start-auto">
        {row.lastUpdate ? (
          <>
            <SdkStatusPill status={row.lastUpdate.status} />
            <SdkToneBadge tone="secondary" className="font-mono">
              {row.lastUpdate.kind}
            </SdkToneBadge>
            <LastUpdateVersion update={row.lastUpdate} />
            <SdkTimestamp value={row.lastUpdate.startedAt} />
          </>
        ) : (
          <span className="text-muted-foreground">No updates</span>
        )}
      </div>

      <div className="col-span-2 row-start-3 font-mono text-xs text-muted-foreground tabular-nums md:col-span-1 md:row-start-auto md:text-right md:text-sm md:text-foreground">
        {row.resourceCount === null ? (
          <span className="text-muted-foreground">Encrypted</span>
        ) : (
          <>
            {row.resourceCount.toLocaleString()}
            <span className="md:sr-only"> {pluralize("resource", row.resourceCount)}</span>
          </>
        )}
      </div>

      <div className="col-start-2 row-start-1 flex items-center justify-end md:col-start-auto md:row-start-auto md:justify-start">
        {running ? <RunningIndicator row={row} /> : <SdkToneBadge tone="muted">idle</SdkToneBadge>}
      </div>
    </li>
  );
}

function RunningIndicator({ row }: { row: Workspace }) {
  return (
    <SdkInfoTooltip
      label={`Run details for ${row.org}/${row.project}/${row.stack}`}
      content={runningIndicatorLabel(row)}
    >
      <SdkToneBadge tone="info">
        <span className="size-1.5 rounded-full bg-current animate-pulse" aria-hidden="true" />
        running
      </SdkToneBadge>
    </SdkInfoTooltip>
  );
}

export function runningIndicatorLabel(row: Workspace): string {
  const actor = row.lastUpdate?.actor;
  const actorLabel = actor?.displayName ?? actor?.email ?? null;
  const lockedAtLabel = row.lock ? formatLockTimestamp(row.lock.lockedAt) : null;
  if (actorLabel && lockedAtLabel) return `${actorLabel} started this run · active since ${lockedAtLabel}`;
  if (actorLabel) return `${actorLabel} started this run`;
  if (lockedAtLabel) return `Update in progress since ${lockedAtLabel}`;
  return "Update in progress";
}

function LastUpdateVersion({ update }: { update: WorkspaceLastUpdate }) {
  const label = lastUpdateVersionLabel(update);
  return label ? <span className="font-mono text-muted-foreground">{label}</span> : null;
}

export function lastUpdateVersionLabel(update: WorkspaceLastUpdate): string | null {
  return update.version === null ? null : `v${update.version}`;
}

function formatLockTimestamp(value: string) {
  const lockedAt = new Date(value);
  return Number.isNaN(lockedAt.getTime()) ? value : lockedAt.toISOString();
}

export function StacksTableSkeleton() {
  return (
    <div aria-busy="true" aria-label="Loading stacks" className="overflow-hidden rounded-xl border bg-card">
      <StacksTableHead />
      <ul className="divide-y divide-border/70">
        {["a", "b", "c", "d", "e"].map((key) => (
          <li key={key} className={cn("flex flex-col gap-2 px-3 py-3 sm:px-4", rowGridClass)}>
            <SdkSkeleton className="h-4 w-36" />
            <SdkSkeleton className="h-4 w-full max-w-72" />
            <SdkSkeleton className="h-4 w-12 md:ml-auto" />
            <SdkSkeleton className="h-4 w-16" />
          </li>
        ))}
      </ul>
    </div>
  );
}

type ProjectGroup = {
  org: string;
  project: string;
  rows: Workspace[];
};

function groupByProject(rows: Workspace[]): ProjectGroup[] {
  const groups = new Map<string, ProjectGroup>();
  for (const row of rows) {
    const key = `${row.org}/${row.project}`;
    const group =
      groups.get(key) ??
      groups
        .set(key, { org: row.org, project: row.project, rows: [] })
        .get(key)!;
    group.rows.push(row);
  }
  return Array.from(groups.values());
}

export function matchesSearch(row: Workspace, search: string) {
  const term = search.trim().toLowerCase();
  if (!term) {
    return true;
  }
  return [row.org, row.project, row.stack]
    .some((value) => value.toLowerCase().includes(term));
}

export function matchesFilter(row: Workspace, filter: StackFilter) {
  if (filter === "all") return true;
  if (filter === "running") return isActiveUpdate(row);
  if (filter === "failed") return isFailedUpdate(row);
  if (filter === "drifted") return isDrifted(row.drift);
  return true;
}

export function isActiveUpdate(row: Workspace) {
  return row.lock !== null || row.lastUpdate?.status === "in-progress";
}

export function isFailedUpdate(row: Workspace) {
  if (typeof row.failed === "boolean") return row.failed;
  return row.lastUpdate?.status === "failed" && row.lastUpdate.version !== null;
}

export function summarizeStacks(rows: Workspace[]) {
  return {
    projects: new Set(rows.map((row) => `${row.org}/${row.project}`)).size,
    stacks: rows.length,
    resources: rows.reduce((total, row) => total + (row.resourceCount ?? 0), 0),
    resourcesUncounted: rows.some((row) => row.resourceCount === null),
    failed: rows.filter(isFailedUpdate).length,
    drifted: rows.filter((row) => isDrifted(row.drift)).length,
    active: rows.filter(isActiveUpdate).length,
  };
}

/** A total of known counts reads "N+" when workspaces with unreadable state are left out of it. */
export function formatResourceTotal(total: number, uncounted: boolean) {
  return `${total.toLocaleString()}${uncounted ? "+" : ""}`;
}

export function pluralize(noun: string, count: number) {
  return count === 1 ? noun : `${noun}s`;
}

export function compareWorkspace(a: Workspace, b: Workspace) {
  return (
    a.org.localeCompare(b.org) ||
    a.project.localeCompare(b.project) ||
    a.stack.localeCompare(b.stack)
  );
}

export function hasMultipleKinds(rows: Workspace[]) {
  return new Set(rows.map((row) => row.kind)).size > 1;
}
