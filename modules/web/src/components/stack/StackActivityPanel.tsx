import { useState } from "react";
import { useQuery } from "@tanstack/react-query";
import { Button } from "@ui-sdk/react/button";
import { Activity, ArrowUpRight, Filter, LoaderCircle, RefreshCw, X } from "lucide-react";

import { ActivitySource } from "@/components/run/RunSource";
import { EmptyState } from "@/components/console/EmptyState";
import {
  SdkInfoTooltip,
  SdkOptionSelect,
  SdkPagination,
  SdkLoadError,
  SdkSkeleton,
  SdkStatusPill,
  SdkTimestamp,
  SdkToneBadge,
} from "@/components/sdk/controls";
import { focusRing, sdkButtonClass } from "@/components/sdk/styles";
import {
  formatDuration,
  lastUpdateActorLabel,
} from "@/components/stack/stack-model";
import { capitalize, PULUMI_WORKSPACE, type WorkspaceKindRules } from "@/components/stack/workspace-kind";
import { changeTotal, summarizeChanges } from "@/lib/change-counts";
import {
  api,
  type ActivityActor,
  type UpdateHistoryPage,
  type UpdateHistoryRow,
} from "@/lib/api";

const KIND_OPTIONS = [
  { value: "all", label: "All kinds" },
  { value: "update", label: "update" },
  { value: "preview", label: "preview" },
  { value: "refresh", label: "refresh" },
  { value: "destroy", label: "destroy" },
  { value: "import", label: "import" },
  { value: "rename", label: "rename" },
];

const STATUS_OPTIONS = [
  { value: "all", label: "All statuses" },
  { value: "in-progress", label: "in-progress" },
  { value: "succeeded", label: "succeeded" },
  { value: "failed", label: "failed" },
  { value: "cancelled", label: "cancelled" },
];

export function StackActivityPanel({
  org,
  project,
  stack,
  workspaceKind = PULUMI_WORKSPACE,
}: {
  org: string;
  project: string;
  stack: string;
  workspaceKind?: WorkspaceKindRules;
}) {
  const [page, setPage] = useState(1);
  const [kind, setKind] = useState("all");
  const [status, setStatus] = useState("all");

  const history = useQuery({
    queryKey: ["stack-updates", org, project, stack, page, kind, status],
    queryFn: () =>
      api.workspaces.updates(org, project, stack, {
        page,
        kind: kind === "all" ? undefined : kind,
        status: status === "all" ? undefined : status,
      }),
    refetchInterval: (query) =>
      query.state.data?.updates.some((update) => update.status === "in-progress")
        ? 3_000
        : false,
  });

  return (
    <StackActivityView
      org={org}
      project={project}
      stack={stack}
      workspaceKind={workspaceKind}
      data={history.data}
      isLoading={history.isLoading}
      error={history.error}
      page={page}
      kind={kind}
      status={status}
      onPageChange={setPage}
      onKindChange={(next) => {
        setKind(next);
        setPage(1);
      }}
      onStatusChange={(next) => {
        setStatus(next);
        setPage(1);
      }}
      onRetry={() => void history.refetch()}
      onRefresh={() => history.refetch()}
    />
  );
}

export function StackActivityView({
  org,
  project,
  stack,
  data,
  isLoading,
  error,
  page,
  kind,
  status,
  onPageChange,
  onKindChange,
  onStatusChange,
  onRetry,
  onRefresh,
  workspaceKind = PULUMI_WORKSPACE,
}: {
  org: string;
  project: string;
  stack: string;
  workspaceKind?: WorkspaceKindRules;
  data?: UpdateHistoryPage;
  isLoading: boolean;
  error: unknown;
  page: number;
  kind: string;
  status: string;
  onPageChange: (page: number) => void;
  onKindChange: (kind: string) => void;
  onStatusChange: (status: string) => void;
  onRetry: () => void;
  onRefresh?: () => Promise<unknown> | void;
}) {
  const hasFilters = kind !== "all" || status !== "all";

  if (isLoading) {
    return (
      <div className="flex flex-col gap-2">
        {Array.from({ length: 5 }, (_, index) => (
          <SdkSkeleton key={index} className="h-11 w-full rounded-lg" />
        ))}
      </div>
    );
  }

  if (error || !data) {
    return (
      <SdkLoadError
        title="Could not load runs"
        error={error}
        onRetry={onRetry}
      />
    );
  }

  const pageCount = Math.max(1, Math.ceil(data.total / data.pageSize));

  return (
    <section aria-label={`${capitalize(workspaceKind.noun)} run history`} className="flex flex-col gap-3.5">
      <div className="flex flex-wrap items-center justify-between gap-2.5">
        <div className="flex flex-wrap items-center gap-2">
          {workspaceKind.filtersRunsByKind && (
            <SdkOptionSelect
              label="Filter runs by kind"
              icon={Filter}
              options={KIND_OPTIONS}
              value={kind}
              onValueChange={onKindChange}
              className="w-40"
            />
          )}
          <SdkOptionSelect
            label="Filter runs by status"
            options={STATUS_OPTIONS}
            value={status}
            onValueChange={onStatusChange}
            className="w-40"
          />
          {hasFilters && (
            <Button
              onClick={() => {
                onKindChange("all");
                onStatusChange("all");
              }}
              className={sdkButtonClass("ghost", "sm")}
            >
              <X className="size-3.5" aria-hidden="true" />
              Clear run filters
            </Button>
          )}
        </div>

        <div className="flex items-center gap-3">
          <span className="text-xs text-muted-foreground tabular-nums">
            {data.total.toLocaleString()} {data.total === 1 ? "run" : "runs"}
          </span>
          {onRefresh && (
            <Button
              onClick={onRefresh}
              pendingAnnouncement="Refreshing runs"
              className={sdkButtonClass("outline", "xs")}
            >
              <RefreshCw data-show="idle" className="size-3" aria-hidden="true" />
              <LoaderCircle data-show="pending" className="size-3 animate-spin" aria-hidden="true" />
              Refresh runs
            </Button>
          )}
        </div>
      </div>

      {data.updates.length === 0 ? (
        <EmptyState
          icon={Activity}
          title={hasFilters ? "No matching runs" : "No updates yet"}
          description={
            hasFilters
              ? "Try broadening the kind or status filters."
              : workspaceKind.emptyActivityHint
          }
          action={
            hasFilters && (
              <Button
                onClick={() => {
                  onKindChange("all");
                  onStatusChange("all");
                }}
                className={sdkButtonClass("outline", "sm")}
              >
                Reset run filters
              </Button>
            )
          }
        />
      ) : (
        <ol aria-label={`${capitalize(workspaceKind.noun)} runs`} className="divide-y rounded-xl border bg-card">
          {data.updates.map((update) => {
            const shortId = update.id.slice(-8);
            const label = workspaceKind.runLabel(update.kind, update.version);
            const runIdentity = `${label} (#${shortId})`;
            const duration = formatDuration(update.startedAt, update.endedAt);
            const runLink = workspaceKind.runLink(org, project, stack, update);

            return (
              <li key={update.id} className="grid min-w-0 gap-2 px-4 py-3 sm:grid-cols-[minmax(0,1fr)_auto] sm:gap-6">
                <div className="min-w-0">
                  <div className="flex flex-wrap items-center gap-x-2 gap-y-1">
                    <Button
                      render={runLink}
                      aria-label={`Open run ${runIdentity}`}
                      className={`inline-flex cursor-pointer items-center gap-1 rounded text-sm font-semibold text-primary hover:underline ${focusRing}`}
                    >
                      {label}
                      <ArrowUpRight size={13} aria-hidden="true" />
                    </Button>
                    <SdkStatusPill status={update.status} />
                    <ChangeSummary summary={update.summary} />
                  </div>
                  {update.message && <p className="mt-1 wrap-anywhere text-sm">{update.message}</p>}
                  <ActivitySource update={update} runIdentity={runIdentity} />
                </div>
                <div className="flex flex-wrap items-baseline gap-x-2 text-xs text-muted-foreground sm:flex-col sm:items-end sm:gap-1">
                  <ActivityActorCell actor={update.actor} runIdentity={runIdentity} />
                  <span className="flex flex-wrap items-center gap-2">
                    <SdkTimestamp value={update.startedAt} />
                    {update.endedAt && <span className="font-mono tabular-nums">{duration}</span>}
                  </span>
                </div>
              </li>
            );
          })}
        </ol>
      )}

      <SdkPagination
        label="Runs pagination"
        jumpLabel="Jump to runs page"
        noun="runs"
        totalItems={data.total}
        page={page}
        pageCount={pageCount}
        pageSize={data.pageSize}
        onPageChange={onPageChange}
      />
    </section>
  );
}

export function ActivityActorCell({ actor, runIdentity }: { actor: ActivityActor | null; runIdentity: string }) {
  if (!actor) return <span className="text-muted-foreground">Unknown</span>;
  const label = lastUpdateActorLabel(actor);
  const hasDetails = Boolean(actor.principalId || actor.credentialId || actor.accessProfile);
  if (!hasDetails) return <span className="text-foreground">{label}</span>;

  return (
    <SdkInfoTooltip
      label={`Actor details for ${label} on ${runIdentity}`}
      content={
        <div className="flex flex-col gap-0.5 font-mono text-[11px]">
          {actor.principalId && <span>Principal: {actor.principalId}</span>}
          {actor.credentialId && <span>Credential: {actor.credentialId}</span>}
          {actor.accessProfile && <span>Access: {actor.accessProfile}</span>}
        </div>
      }
    >
      <span className="text-foreground">{label}</span>
    </SdkInfoTooltip>
  );
}

function ChangeSummary({ summary }: { summary: UpdateHistoryRow["summary"] }) {
  const counts = summarizeChanges(summary);
  if (!counts) return null;
  if (changeTotal(counts) === 0) {
    return <span className="text-xs text-muted-foreground">No changes</span>;
  }
  return (
    <span className="flex items-center gap-1 font-mono">
      {counts.created > 0 && <SdkToneBadge tone="success">+{counts.created}</SdkToneBadge>}
      {counts.updated > 0 && <SdkToneBadge tone="warning">~{counts.updated}</SdkToneBadge>}
      {counts.replaced > 0 && (
        <SdkToneBadge tone="replace">
          ±{counts.replaced}
          <span className="sr-only"> replaced</span>
        </SdkToneBadge>
      )}
      {counts.deleted > 0 && <SdkToneBadge tone="destructive">-{counts.deleted}</SdkToneBadge>}
      {counts.moved > 0 && (
        <SdkToneBadge tone="muted">
          →{counts.moved}
          <span className="sr-only"> moved</span>
        </SdkToneBadge>
      )}
      {counts.imported > 0 && (
        <SdkToneBadge tone="muted" className="font-sans">
          {counts.imported} imported
        </SdkToneBadge>
      )}
      {counts.forgotten > 0 && (
        <SdkToneBadge tone="muted" className="font-sans">
          {counts.forgotten} forgotten
        </SdkToneBadge>
      )}
      {counts.outputs > 0 && (
        <SdkToneBadge tone="warning" className="font-sans">
          {counts.outputs} {counts.outputs === 1 ? "output" : "outputs"} changed
        </SdkToneBadge>
      )}
    </span>
  );
}
