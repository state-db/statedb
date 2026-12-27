import { Button } from "@ui-sdk/react/button";
import {
  Menu,
  MenuContent,
  MenuItem,
  MenuSeparator,
  MenuTrigger,
} from "@ui-sdk/react/menu";
import { TabsIndicator, TabsList, TabsTab } from "@ui-sdk/react/tabs";
import { Toolbar, ToolbarButton } from "@ui-sdk/react/toolbar";
import {
  ArrowLeft,
  ArrowUpRight,
  ChevronDown,
  Download,
  Eye,
  GitCommitHorizontal,
  Layers,
  RefreshCw,
  Trash2,
} from "lucide-react";
import { useId, useMemo } from "react";

import {
  extractResourceEventStatuses,
  runFailureSummary,
  type ResourceEventStatus,
} from "@/components/run/run-events";
import {
  computeUniqueIdPrefixes,
  countChangedOutputs,
  displayRunDuration,
  isDisplayableDiagnostic,
  resolveRunAttribution,
  resolveRunRuntimeInfo,
  resolveRunSummary,
  runTitle,
  terraformReview,
  type RunEventFeedState,
} from "@/components/run/run-model";
import {
  SdkInfoTooltip,
  SdkStatusPill,
  SdkTimestamp,
  SdkToneBadge,
} from "@/components/sdk/controls";
import {
  sdkButtonClass,
  sdkMenuContentClass,
  sdkMenuItemClass,
  sdkMenuSeparatorClass,
  sdkTabsIndicatorClass,
  sdkTabsTabClass,
} from "@/components/sdk/styles";
import { workspaceKindRules } from "@/components/stack/workspace-kind";
import type { RunDetail, UpdateHistoryPage, UpdateHistoryRow } from "@/lib/api";
import { cn } from "@/lib/utils";

export function RunHeader({
  org,
  project,
  stack,
  run,
  history,
  eventFeed,
  now,
  onSelectRun,
  eventStatuses: externalEventStatuses,
}: {
  org: string;
  project: string;
  stack: string;
  run: RunDetail;
  history?: UpdateHistoryPage;
  eventFeed: RunEventFeedState;
  now: number;
  onSelectRun?: (row: UpdateHistoryRow) => void;
  eventStatuses?: Map<string, ResourceEventStatus>;
}) {
  const titleId = useId();
  const workspaceKind = workspaceKindRules(run.workspaceKind);
  const live = run.status === "in-progress";
  const attribution = useMemo(() => resolveRunAttribution(run, history), [run, history]);
  const runtimeInfo = useMemo(() => resolveRunRuntimeInfo(run), [run]);
  const summaryInfo = useMemo(() => resolveRunSummary(run), [run]);
  const computedStatuses = useMemo(
    () => externalEventStatuses ?? extractResourceEventStatuses(eventFeed.events, run.status === "in-progress"),
    [eventFeed.events, externalEventStatuses, run.status],
  );
  const failure = useMemo(
    () => runFailureSummary(run, computedStatuses),
    [computedStatuses, run],
  );

  const recentRuns = useMemo(
    () => (history?.updates ?? []).filter((item) => item.id !== run.id),
    [history, run.id],
  );
  const previewPrefixes = useMemo(
    () =>
      computeUniqueIdPrefixes(
        recentRuns.filter((item) => item.version === null).map((item) => item.id),
      ),
    [recentRuns],
  );

  const changesBadgeCount = run.changes.changed.length + countChangedOutputs(run.changes.outputs);
  const logBadgeCount = useMemo(
    () => eventFeed.events.filter(isDisplayableDiagnostic).length,
    [eventFeed.events],
  );

  const duration = displayRunDuration(run, now);
  const actor = attribution.actor;
  const hasActorDetails = Boolean(
    actor && (actor.principalId || actor.credentialId || actor.accessProfile),
  );

  const title = run.message?.trim() || runTitle(run);
  const review = workspaceKind.planReview ? terraformReview(run.metadata) : null;
  const ciRunCaption = run.ciRun ? workspaceKind.ciRunCaption(run.ciRun) : null;
  const changeParts = useMemo(() => {
    const parts: { count: number; label: string }[] = [];
    if (summaryInfo.counts.replaced > 0) {
      parts.push({ count: summaryInfo.counts.replaced, label: "replaced" });
    }
    if (summaryInfo.counts.deleted > 0) {
      parts.push({ count: summaryInfo.counts.deleted, label: "deleted" });
    }
    if (summaryInfo.counts.updated > 0) {
      parts.push({ count: summaryInfo.counts.updated, label: "updated" });
    }
    if (summaryInfo.counts.created > 0) {
      parts.push({ count: summaryInfo.counts.created, label: "created" });
    }
    if (summaryInfo.counts.moved > 0) {
      parts.push({ count: summaryInfo.counts.moved, label: "moved" });
    }
    if (summaryInfo.counts.imported > 0) {
      parts.push({ count: summaryInfo.counts.imported, label: "imported" });
    }
    if (summaryInfo.counts.forgotten > 0) {
      parts.push({ count: summaryInfo.counts.forgotten, label: "forgotten" });
    }
    if (summaryInfo.counts.outputs > 0) {
      parts.push({
        count: summaryInfo.counts.outputs,
        label: summaryInfo.counts.outputs === 1 ? "output changed" : "outputs changed",
      });
    }
    if (summaryInfo.counts.unchanged > 0 || parts.length === 0) {
      parts.push({ count: summaryInfo.counts.unchanged, label: "unchanged" });
    }
    return parts;
  }, [summaryInfo.counts]);

  return (
    <header aria-labelledby={titleId} className="overflow-clip rounded-t-xl border border-b-0 bg-card">
      <div className="bg-linear-to-br from-primary/9 via-transparent to-transparent px-4 pt-3.5 sm:px-6 sm:pt-4">
        <div className="flex flex-wrap items-start justify-between gap-x-6 gap-y-2.5">
          <div className="flex min-w-0 items-start gap-3">
            <span className="mt-0.5 grid size-9 shrink-0 place-items-center rounded-xl bg-primary/12 text-primary">
              <RunKindIcon kind={run.kind} preview={run.version === null} />
            </span>

            <div className="min-w-0">
              <div className="flex flex-wrap items-center gap-x-2.5 gap-y-1">
                <h1
                  id={titleId}
                  className="min-w-0 wrap-anywhere text-2xl leading-tight font-semibold tracking-tight text-foreground"
                >
                  {title}
                </h1>
                <SdkStatusPill status={run.status} />
              </div>
              <p className="mt-0.5 font-mono text-xs text-muted-foreground wrap-anywhere">
                {workspaceKind.displayPath(org, project, stack)} · {runTitle(run)}
              </p>
            </div>
          </div>

          <div className="flex flex-wrap items-center gap-1.5">
            <Toolbar aria-label="Run navigation" className="flex items-center gap-1.5">
              <ToolbarButton
                render={workspaceKind.stackLink(org, project, stack)}
                className={sdkButtonClass("outline", "sm")}
              >
                <ArrowLeft size={14} aria-hidden="true" />
                View {workspaceKind.noun}
              </ToolbarButton>
            </Toolbar>

            <Menu>
              <MenuTrigger className={sdkButtonClass("outline", "sm")}>
                Recent runs
                <ChevronDown size={14} aria-hidden="true" />
              </MenuTrigger>
              <MenuContent
                align="end"
                sideOffset={6}
                className={cn(sdkMenuContentClass, "w-80")}
              >
                {recentRuns.map((item) => {
                  const label = workspaceKind.runMenuItemLabel(item, previewPrefixes);
                  const targetLink = workspaceKind.runLink(org, project, stack, item);
                  return (
                    <MenuItem
                      key={item.id}
                      value={item.id}
                      onSelect={onSelectRun ? () => onSelectRun(item) : undefined}
                      render={onSelectRun ? undefined : targetLink}
                      className={cn(sdkMenuItemClass, "justify-between")}
                    >
                      <span className="min-w-0 flex-1 truncate font-medium">{label}</span>
                      <span
                        aria-hidden="true"
                        className="flex shrink-0 items-center gap-1.5 text-[11px] text-muted-foreground"
                      >
                        <SdkTimestamp value={item.startedAt} />
                        <SdkStatusPill status={item.status} />
                      </span>
                    </MenuItem>
                  );
                })}
                {recentRuns.length > 0 && <MenuSeparator className={sdkMenuSeparatorClass} />}
                <MenuItem
                  value="all-activity"
                  render={workspaceKind.stackLink(org, project, stack, "activity")}
                  className={cn(sdkMenuItemClass, "justify-between")}
                >
                  <span>All activity</span>
                  <ArrowUpRight size={13} aria-hidden="true" />
                </MenuItem>
              </MenuContent>
            </Menu>
          </div>
        </div>

        <dl className="my-3 grid grid-cols-2 gap-x-4 gap-y-2.5 border-t border-border pt-2.5 sm:grid-cols-4 sm:gap-6">
          <div>
            <dt className="text-[11px] font-medium text-muted-foreground">Started</dt>
            <dd className="mt-0.5 flex flex-wrap items-baseline gap-x-2 gap-y-0.5 text-sm">
              <SdkTimestamp value={run.startedAt} className="text-foreground" />
              <span className="font-mono text-xs font-medium tabular-nums text-muted-foreground">
                {duration}
              </span>
            </dd>
          </div>

          <div className="min-w-0">
            <dt className="text-[11px] font-medium text-muted-foreground">Actor</dt>
            <dd className="mt-0.5 text-sm">
              {actor && hasActorDetails ? (
                <SdkInfoTooltip
                  label={`Actor details for ${attribution.label}`}
                  content={
                    <div className="flex flex-col gap-0.5 font-mono text-[11px]">
                      {actor.principalId && <span>Principal: {actor.principalId}</span>}
                      {actor.credentialId && <span>Credential: {actor.credentialId}</span>}
                      {actor.accessProfile && <span>Access: {actor.accessProfile}</span>}
                    </div>
                  }
                >
                  <span className="font-medium text-foreground">{attribution.label}</span>
                </SdkInfoTooltip>
              ) : (
                <span className="font-medium text-foreground">{attribution.label}</span>
              )}
            </dd>
          </div>

          <div className="min-w-0">
            <dt className="text-[11px] font-medium text-muted-foreground">{workspaceKind.clientLabel}</dt>
            <dd className="mt-0.5 flex flex-wrap items-baseline gap-x-2 gap-y-0.5 text-sm">
              {runtimeInfo.pulumiVersion || runtimeInfo.runtime ? (
                <>
                  {runtimeInfo.pulumiVersion && (
                    <span className="font-mono text-foreground">{runtimeInfo.pulumiVersion}</span>
                  )}
                  {runtimeInfo.runtime && (
                    <span className="font-mono text-xs text-muted-foreground">
                      {runtimeInfo.runtime}
                    </span>
                  )}
                </>
              ) : (
                <span className="text-muted-foreground">—</span>
              )}
            </dd>
          </div>

          <div className="min-w-0">
            <dt className="text-[11px] font-medium text-muted-foreground">Changes</dt>
            <dd className="mt-0.5 flex flex-wrap items-baseline gap-x-3 gap-y-0.5 text-sm">
              {changeParts.map((part) => (
                <span key={part.label} className="inline-flex items-baseline gap-1 whitespace-nowrap">
                  <span className="font-mono tabular-nums text-foreground">
                    {part.count.toLocaleString()}
                  </span>
                  <span className="text-xs text-muted-foreground">{part.label}</span>
                </span>
              ))}
              {run.changesTruncated && (
                <span className="text-xs text-muted-foreground">partial</span>
              )}
            </dd>
          </div>
          {review && (
            <div className="min-w-0">
              <dt className="text-[11px] font-medium text-muted-foreground">Review</dt>
              <dd className="mt-0.5 flex flex-wrap items-center gap-x-2 gap-y-1 text-sm">
                {review.pullRequest && (
                  <span className="text-foreground">PR #{review.pullRequest}</span>
                )}
                {review.commit && (
                  <span className="font-mono text-xs text-muted-foreground">
                    {review.commit.slice(0, 7)}
                  </span>
                )}
                {review.planId && (
                  <Button
                    render={workspaceKind.runLink(org, project, stack, {
                      id: review.planId,
                      version: null,
                    })}
                    className={sdkButtonClass("outline", "sm")}
                  >
                    {review.role === "applied" ? "Open applied plan" : "Open reviewed plan"}
                  </Button>
                )}
                {review.matches !== null && (
                  <SdkToneBadge tone={review.matches ? "success" : "destructive"}>
                    {review.matches ? "Matches review" : "Differs from review"}
                  </SdkToneBadge>
                )}
              </dd>
            </div>
          )}
          {run.ciRun && (
            <div className="min-w-0">
              <dt className="text-[11px] font-medium text-muted-foreground">CI</dt>
              <dd className="mt-0.5 flex flex-wrap items-center gap-x-2 gap-y-1 text-sm">
                {ciRunCaption && (
                  <span className="min-w-0 wrap-anywhere text-foreground">{ciRunCaption}</span>
                )}
                <Button
                  render={<a href={run.ciRun.url} target="_blank" rel="noreferrer" />}
                  className={sdkButtonClass("outline", "sm")}
                >
                  Open CI run
                  <ArrowUpRight size={13} aria-hidden="true" />
                </Button>
              </dd>
            </div>
          )}
        </dl>

        {run.status === "failed" && (
          <p
            role="alert"
            className="mb-2.5 border-l-2 border-destructive pl-3 text-xs text-muted-foreground"
          >
            {failure ? (
              <>
                Failed while {operationGerund(failure.op)}{" "}
                <span className="font-mono text-foreground">{failure.name}</span>.
              </>
            ) : (
              "Run failed."
            )}
          </p>
        )}

        {live && (
          <p
            role="status"
            className="mb-2.5 border-l-2 border-primary pl-3 text-xs text-muted-foreground"
          >
            {eventFeed.phase === "error" ? "Event updates interrupted" : "Receiving run events"}
          </p>
        )}
      </div>

      <TabsList
        aria-label="Run sections"
        className="relative flex flex-wrap items-center gap-0.5 border-t px-2 sm:px-4"
      >
        <SectionTab value="changes" label="Changes" count={changesBadgeCount} />
        {workspaceKind.runLog && (
          <>
            <SectionTab
              value="log"
              label="Log"
              count={logBadgeCount > 0 ? logBadgeCount : undefined}
            />
            <SectionTab value="configuration" label="Configuration" />
          </>
        )}
        <TabsIndicator className={sdkTabsIndicatorClass} />
      </TabsList>
    </header>
  );
}

function operationGerund(op: string): string {
  if (op === "create") return "creating";
  if (op === "delete") return "deleting";
  if (op === "replace") return "replacing";
  if (op === "refresh") return "refreshing";
  return "updating";
}

function SectionTab({ value, label, count }: { value: string; label: string; count?: number }) {
  return (
    <TabsTab
      value={value}
      className={cn(sdkTabsTabClass, "min-h-9 px-2 py-2 sm:px-3 sm:text-sm")}
    >
      {label}
      {count !== undefined && (
        <span
          aria-hidden="true"
          className="rounded bg-muted px-1.5 font-mono text-[11px] tabular-nums text-muted-foreground"
        >
          {count.toLocaleString()}
        </span>
      )}
    </TabsTab>
  );
}

function RunKindIcon({ kind, preview }: { kind: string; preview: boolean }) {
  if (preview || kind === "preview") return <Eye size={18} aria-hidden="true" />;
  if (kind === "refresh") return <RefreshCw size={18} aria-hidden="true" />;
  if (kind === "destroy") return <Trash2 size={18} aria-hidden="true" />;
  if (kind === "import") return <Download size={18} aria-hidden="true" />;
  if (kind === "update") return <Layers size={18} aria-hidden="true" />;
  return <GitCommitHorizontal size={18} aria-hidden="true" />;
}
