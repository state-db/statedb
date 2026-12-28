import { Tabs, TabsPanel } from "@ui-sdk/react/tabs";
import { useEffect, useMemo, useRef, useState } from "react";

import {
  createInitialChangesState,
  RunChangesPanel,
  type RunChangesViewState,
} from "@/components/run/RunChangesPanel";
import { DestructiveChangesCallout } from "@/components/run/DestructiveChangesCallout";
import { DriftCallout } from "@/components/stack/drift";
import { RunConfigurationPanel } from "@/components/run/RunConfigurationPanel";
import { extractResourceEventStatuses } from "@/components/run/run-events";
import { RunHeader } from "@/components/run/RunHeader";
import {
  createInitialLogState,
  RunLogPanel,
  type RunLogViewState,
} from "@/components/run/RunLogPanel";
import {
  validateRunTab,
  type RunEventFeedState,
  type RunTab,
} from "@/components/run/run-model";
import { SdkLoadError } from "@/components/sdk/controls";
import { workspaceKindRules } from "@/components/stack/workspace-kind";
import type { RunDetail, UpdateHistoryPage, UpdateHistoryRow } from "@/lib/api";

export interface RunDetailViewProps {
  org: string;
  project: string;
  stack: string;
  run: RunDetail;
  history?: UpdateHistoryPage;
  eventFeed: RunEventFeedState;
  tab: RunTab;
  onTabChange: (tab: RunTab) => void;
  onSelectRun?: (row: UpdateHistoryRow) => void;
  runRefreshError?: unknown;
  onRetryRun?: () => void;
  onRetryEvents?: () => void;
  now?: number;
}

export function RunDetailView({
  org,
  project,
  stack,
  run,
  history,
  eventFeed,
  tab,
  onTabChange,
  onSelectRun,
  runRefreshError,
  onRetryRun,
  onRetryEvents,
  now: injectedNow,
}: RunDetailViewProps) {
  const live = run.status === "in-progress";
  const clockNow = useLiveClock(live && injectedNow === undefined);
  const now = injectedNow ?? clockNow;

  const [changesState, setChangesState] = useState<RunChangesViewState>(createInitialChangesState);
  const [logState, setLogState] = useState<RunLogViewState>(() => createInitialLogState(live));
  const [configSearch, setConfigSearch] = useState("");
  const logScrollTopRef = useRef(0);
  const logInitializedRef = useRef(false);

  const eventStatuses = useMemo(
    () => extractResourceEventStatuses(eventFeed.events, live),
    [eventFeed.events, live],
  );

  return (
    <Tabs
      value={workspaceKindRules(run.workspaceKind).runLog ? tab : "changes"}
      onValueChange={(next) => {
        const parsed = validateRunTab(next);
        if (parsed) onTabChange(parsed);
      }}
      className="mx-auto w-full max-w-[92rem] min-w-0"
    >
      <RunHeader
        org={org}
        project={project}
        stack={stack}
        run={run}
        history={history}
        eventFeed={eventFeed}
        eventStatuses={eventStatuses}
        now={now}
        onSelectRun={onSelectRun}
      />

      <div className="border-t pt-4 sm:pt-5">
        {runRefreshError != null && onRetryRun && (
          <div className="mb-4">
            <SdkLoadError
              title="Could not refresh run"
              error={runRefreshError}
              retryLabel="Retry loading run"
              onRetry={onRetryRun}
            />
          </div>
        )}

        {run.version === null && (
          <div className="mb-4 empty:hidden">
            {run.kind === "refresh" ? (
              <DriftCallout
                resources={run.changes.changed}
                rules={workspaceKindRules(run.workspaceKind)}
              />
            ) : (
              <DestructiveChangesCallout
                changed={run.changes.changed}
                tofu={run.workspaceKind === "tofu"}
              />
            )}
          </div>
        )}

        <TabsPanel value="changes">
          <RunChangesPanel
            noun={workspaceKindRules(run.workspaceKind).noun}
            changes={run.changes}
            eventStatuses={eventStatuses}
            truncated={run.changesTruncated}
            live={live}
            preview={run.version === null}
            refresh={run.kind === "refresh"}
            status={run.status}
            state={changesState}
            onStateChange={setChangesState}
          />
        </TabsPanel>

        <TabsPanel value="log">
          <RunLogPanel
            eventFeed={eventFeed}
            changes={run.changes}
            live={live}
            preview={run.version === null}
            status={run.status}
            state={logState}
            scrollTopRef={logScrollTopRef}
            initializedRef={logInitializedRef}
            onStateChange={setLogState}
            onRetryEvents={onRetryEvents}
          />
        </TabsPanel>

        <TabsPanel value="configuration">
          <RunConfigurationPanel
            run={run}
            search={configSearch}
            onSearchChange={setConfigSearch}
          />
        </TabsPanel>
      </div>
    </Tabs>
  );
}

function useLiveClock(active: boolean): number {
  const [now, setNow] = useState(() => Date.now());
  useEffect(() => {
    if (!active) return;
    const id = window.setInterval(() => setNow(Date.now()), 1_000);
    return () => window.clearInterval(id);
  }, [active]);
  return now;
}
