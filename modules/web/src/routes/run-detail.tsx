import { queryOptions, useQuery, type QueryClient } from "@tanstack/react-query";
import { Link, useNavigate } from "@tanstack/react-router";
import { Button } from "@ui-sdk/react/button";
import { ArrowLeft } from "lucide-react";
import { useEffect, useRef, useState } from "react";
import { toast } from "@ui-sdk/react/toast";

import { EmptyState } from "@/components/console/EmptyState";
import { SdkLoadError } from "@/components/sdk/controls";
import { sdkButtonClass } from "@/components/sdk/styles";
import { RunDetailView } from "@/components/run/RunDetailView";
import {
  defaultRunTab,
  runTitle,
  type RunLocator,
  type RunTab,
} from "@/components/run/run-model";
import { useRunEvents } from "@/components/run/use-run-events";
import { Skeleton } from "@/components/ui/skeleton";
import { api, NotFoundError, type RunDetail, type UpdateHistoryPage, type UpdateHistoryRow } from "@/lib/api";

export { RunDetailView } from "@/components/run/RunDetailView";
export {
  changeSummary,
  formatEventLine,
  formatRunDuration,
  jsonDiffLines,
  maskConfig,
  resourceRows,
  stripAnsi,
  validateRunTab,
  type RunLocator,
  type RunTab,
} from "@/components/run/run-model";

type RunFetcher = typeof api.workspaces.run;

export function RunDetailPage({
  org,
  project,
  stack,
  locator,
  tab,
  onTabChange,
}: {
  org: string;
  project: string;
  stack: string;
  locator: RunLocator;
  tab?: RunTab;
  onTabChange?: (tab: RunTab) => void;
}) {
  const navigate = useNavigate();
  const query = useQuery(runQueryOptions(org, project, stack, locator));
  const historyQuery = useQuery({
    queryKey: ["stack-updates", org, project, stack, 1, "all", "all"],
    queryFn: () => api.workspaces.updates(org, project, stack, { page: 1 }),
    staleTime: 30_000,
  });

  if (query.isLoading) return <RunDetailSkeleton />;
  if (query.error instanceof NotFoundError && !query.data) {
    const title =
      "version" in locator
        ? `No update v${locator.version} on this stack`
        : "Preview not found";
    return (
      <div className="mx-auto w-full max-w-[92rem]">
        <EmptyState
          title={title}
          description="The run does not exist or you do not have access to it."
          action={
            <Button
              render={
                <Link
                  to="/console/$org/$project/$stack"
                  params={{ org, project, stack }}
                />
              }
              className={sdkButtonClass("outline", "sm")}
            >
              <ArrowLeft size={14} aria-hidden="true" />
              View stack
            </Button>
          }
        />
      </div>
    );
  }
  if (!query.data) {
    return (
      <div className="mx-auto w-full max-w-[92rem]">
        <SdkLoadError
          title="Could not load run"
          error={query.error}
          retryLabel="Retry loading run"
          onRetry={() => void query.refetch()}
        />
      </div>
    );
  }

  function handleSelectRun(row: UpdateHistoryRow) {
    if (row.version === null) {
      void navigate({
        to: "/console/$org/$project/$stack/previews/$updateId",
        params: { org, project, stack, updateId: row.id },
      });
    } else {
      void navigate({
        to: "/console/$org/$project/$stack/updates/$version",
        params: { org, project, stack, version: String(row.version) },
      });
    }
  }

  return (
    <RunSession
      key={`${org}/${project}/${stack}/${query.data.id}`}
      org={org}
      project={project}
      stack={stack}
      run={query.data}
      history={historyQuery.data}
      controlledTab={tab}
      onControlledTabChange={onTabChange}
      onSelectRun={handleSelectRun}
      runRefreshError={query.isError ? query.error : null}
      onRetryRun={() => void query.refetch()}
    />
  );
}

function RunSession({
  org,
  project,
  stack,
  run,
  history,
  controlledTab,
  onControlledTabChange,
  onSelectRun,
  runRefreshError,
  onRetryRun,
}: {
  org: string;
  project: string;
  stack: string;
  run: RunDetail;
  history?: UpdateHistoryPage;
  controlledTab?: RunTab;
  onControlledTabChange?: (tab: RunTab) => void;
  onSelectRun: (row: UpdateHistoryRow) => void;
  runRefreshError: unknown;
  onRetryRun: () => void;
}) {
  const [fallbackTab, setFallbackTab] = useState<RunTab>(() => defaultRunTab(run.status));
  const previousStatus = useRef<string>(run.status);

  const eventFeed = useRunEvents({
    org,
    project,
    stack,
    runId: run.id,
    status: run.status,
  });

  useEffect(() => {
    const prev = previousStatus.current;
    if (prev === "in-progress" && run.status !== "in-progress") {
      toast(`${runTitle(run)} ${run.status}`);
    }
    previousStatus.current = run.status;
  }, [run]);

  const activeTab = controlledTab ?? fallbackTab;

  function handleTabChange(nextTab: RunTab) {
    setFallbackTab(nextTab);
    onControlledTabChange?.(nextTab);
  }

  return (
    <RunDetailView
      org={org}
      project={project}
      stack={stack}
      run={run}
      history={history}
      eventFeed={{
        events: eventFeed.events,
        phase: eventFeed.phase,
        error: eventFeed.error,
      }}
      tab={activeTab}
      onTabChange={handleTabChange}
      onSelectRun={onSelectRun}
      runRefreshError={runRefreshError}
      onRetryRun={onRetryRun}
      onRetryEvents={eventFeed.retry}
    />
  );
}

export function runQueryOptions(
  org: string,
  project: string,
  stack: string,
  locator: RunLocator,
  fetchRun: RunFetcher = api.workspaces.run,
) {
  return queryOptions({
    queryKey: ["run", org, project, stack, locator],
    queryFn: ({ signal }) => fetchRun(org, project, stack, locator, signal),
    // Keep the loader result fresh long enough for the component mount to reuse it.
    staleTime: 5_000,
    refetchInterval: (current) =>
      current.state.data?.status === "in-progress" ? 3_000 : false,
  });
}

/** Starts the run request during route load without blocking shell rendering. */
export function prefetchRun(
  client: QueryClient,
  org: string,
  project: string,
  stack: string,
  locator: RunLocator,
  fetchRun: RunFetcher = api.workspaces.run,
): void {
  void client.prefetchQuery(runQueryOptions(org, project, stack, locator, fetchRun));
}

function RunDetailSkeleton() {
  return (
    <div
      aria-busy="true"
      aria-label="Loading run"
      className="mx-auto w-full max-w-[92rem] space-y-5"
    >
      <div className="space-y-4 rounded-t-xl border bg-card p-5">
        <div className="flex items-center justify-between gap-4">
          <Skeleton className="h-9 w-56" />
          <Skeleton className="h-8 w-44" />
        </div>
        <div className="grid grid-cols-2 gap-4 border-t pt-3 sm:grid-cols-3">
          <Skeleton className="h-9 w-28" />
          <Skeleton className="h-9 w-40" />
          <Skeleton className="col-span-2 h-9 w-56 sm:col-span-1" />
        </div>
      </div>
      <Skeleton className="h-96 w-full rounded-xl" />
    </div>
  );
}
