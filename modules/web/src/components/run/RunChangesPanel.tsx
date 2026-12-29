import { Button } from "@ui-sdk/react/button";
import {
  ChevronsDownUp,
  ChevronsUpDown,
  CircleAlert,
  CircleCheck,
  LoaderCircle,
  X,
} from "lucide-react";
import { useMemo } from "react";

import { EmptyState } from "@/components/console/EmptyState";
import { countPropertyInternalDiffs } from "@/components/run/change-diff";
import { classifyChange, ResourceChangeCard } from "@/components/run/ResourceChangeCard";
import {
  sortChangedResources,
  type ResourceEventStatus,
} from "@/components/run/run-events";
import {
  canonicalOperationCategory,
  changesEmptyState,
  matchesResourceQuery,
  type OperationFilter,
} from "@/components/run/run-model";
import { RunOutputsCard } from "@/components/run/RunOutputsCard";
import {
  buildUnchangedItems,
  UNCHANGED_PAGE_SIZE,
  UnchangedResourcesCard,
} from "@/components/run/UnchangedResourcesCard";
import {
  SdkCheckbox,
  SdkPagination,
  SdkSearchField,
  SdkSegmentedTabs,
  type SegmentedOption,
} from "@/components/sdk/controls";
import { sdkButtonClass } from "@/components/sdk/styles";
import { PULUMI_WORKSPACE, TOFU_WORKSPACE } from "@/components/stack/workspace-kind";
import type{ RunChanges, RunResourceChange } from "@/lib/api";
import { resourceLabelMap } from "@/lib/utils";

const PAGE_SIZE = 25;
// Resources whose rendered diff fits in this many lines start open.
const SMALL_DIFF_LINES = 40;

export type ChangeOperationTab = "all" | "replace" | "delete" | "update" | "create";

export interface RunChangesViewState {
  query: string;
  operation: ChangeOperationTab;
  showInternal: boolean;
  expandMode: "default" | "all" | "none";
  expanded: Record<string, boolean>;
  page: number;
  unchangedOpen: boolean;
  unchangedPage: number;
}

export function createInitialChangesState(): RunChangesViewState {
  return {
    query: "",
    operation: "all",
    showInternal: false,
    expandMode: "default",
    expanded: {},
    page: 1,
    unchangedOpen: false,
    unchangedPage: 1,
  };
}

function matchesChangeSearch(
  change: RunResourceChange,
  needle: string,
  showInternal: boolean,
): boolean {
  if (!needle) return true;
  if (
    change.name.toLowerCase().includes(needle) ||
    change.type.toLowerCase().includes(needle) ||
    change.urn.toLowerCase().includes(needle)
  ) {
    return true;
  }
  return change.properties.some(
    (property) =>
      (showInternal || !property.internal) && property.path.toLowerCase().includes(needle),
  );
}

function matchesOperationTab(op: string, tab: OperationFilter): boolean {
  if (tab === "all") return true;
  const cat = canonicalOperationCategory(op);
  if (tab === "update") return cat === "update" || cat === "refresh";
  return cat === tab;
}

export function RunChangesPanel({
  noun,
  changes,
  eventStatuses,
  truncated,
  live,
  preview,
  refresh,
  status,
  state,
  onStateChange,
}: {
  noun: string;
  changes: RunChanges;
  eventStatuses: Map<string, ResourceEventStatus>;
  truncated: boolean;
  live: boolean;
  preview: boolean;
  refresh: boolean;
  status: string;
  state: RunChangesViewState;
  onStateChange: (updater: (current: RunChangesViewState) => RunChangesViewState) => void;
}) {
  const orderedChanged = useMemo(
    () => sortChangedResources(changes.changed, eventStatuses),
    [changes.changed, eventStatuses],
  );

  const changedOutputs = useMemo(
    () => changes.outputs.filter((output) => output.kind !== "same"),
    [changes.outputs],
  );

  const categoryCounts = useMemo(() => {
    const counts = { replace: 0, delete: 0, update: 0, create: 0 };
    for (const change of orderedChanged) {
      const cat = canonicalOperationCategory(change.op);
      if (cat === "replace") counts.replace += 1;
      else if (cat === "delete") counts.delete += 1;
      else if (cat === "update" || cat === "refresh") counts.update += 1;
      else if (cat === "create") counts.create += 1;
    }
    return counts;
  }, [orderedChanged]);

  const operationOptions = useMemo<SegmentedOption<ChangeOperationTab>[]>(() => {
    const presentCategories: SegmentedOption<ChangeOperationTab>[] = [];
    if (categoryCounts.replace > 0) {
      presentCategories.push({ value: "replace", label: `Replace (${categoryCounts.replace})` });
    }
    if (categoryCounts.delete > 0) {
      presentCategories.push({ value: "delete", label: `Delete (${categoryCounts.delete})` });
    }
    if (categoryCounts.update > 0) {
      presentCategories.push({ value: "update", label: `Update (${categoryCounts.update})` });
    }
    if (categoryCounts.create > 0) {
      presentCategories.push({ value: "create", label: `Create (${categoryCounts.create})` });
    }
    if (presentCategories.length < 2) return [];
    return [{ value: "all", label: `All (${orderedChanged.length})` }, ...presentCategories];
  }, [categoryCounts, orderedChanged.length]);

  const needle = state.query.trim().toLowerCase();
  const filterActive = Boolean(needle) || state.operation !== "all";

  const filteredChanged = useMemo(
    () =>
      orderedChanged.filter(
        (change) =>
          matchesOperationTab(change.op, state.operation) &&
          matchesChangeSearch(change, needle, state.showInternal),
      ),
    [needle, orderedChanged, state.operation, state.showInternal],
  );

  const pageCount = Math.max(1, Math.ceil(filteredChanged.length / PAGE_SIZE));
  const safePage = Math.min(Math.max(1, state.page), pageCount);
  const pageItems = useMemo(
    () => filteredChanged.slice((safePage - 1) * PAGE_SIZE, safePage * PAGE_SIZE),
    [filteredChanged, safePage],
  );

  const classifiedPage = useMemo(
    () => new Map(pageItems.map((change) => [change.urn, classifyChange(change, state.showInternal)])),
    [pageItems, state.showInternal],
  );
  const resourceLabels = useMemo(() => resourceLabelMap(pageItems), [pageItems]);

  const internalCount = useMemo(
    () =>
      filteredChanged.reduce(
        (sum, change) =>
          sum +
          change.properties.reduce(
            (inner, property) => inner + countPropertyInternalDiffs(property),
            0,
          ),
        0,
      ),
    [filteredChanged],
  );

  function isCardOpen(change: RunResourceChange): boolean {
    if (change.urn in state.expanded) {
      return state.expanded[change.urn];
    }
    if (state.expandMode === "all") return true;
    if (state.expandMode === "none") return false;
    const ev = eventStatuses.get(change.urn);
    if (ev?.failed || ev?.inFlight) return true;
    return (classifiedPage.get(change.urn)?.lineCount ?? 0) <= SMALL_DIFF_LINES;
  }

  const allPageOpen = pageItems.length > 0 && pageItems.every(isCardOpen);

  function resetFilters() {
    onStateChange((current) => ({
      ...current,
      query: "",
      operation: "all",
      page: 1,
      unchangedPage: 1,
    }));
  }

  const workspaceKind = noun === TOFU_WORKSPACE.noun ? TOFU_WORKSPACE : PULUMI_WORKSPACE;
  const empty = changesEmptyState({
    refresh,
    live,
    status,
    truncated,
    groups: changes,
    changedOutputsCount: changedOutputs.length,
    driftTool: workspaceKind.driftTool,
  });

  const allUnchanged = useMemo(
    () => buildUnchangedItems(changes.unchanged, changes.activity),
    [changes.activity, changes.unchanged],
  );

  const filteredUnchanged = useMemo(
    () =>
      needle
        ? allUnchanged.filter((item) => matchesResourceQuery(item.change, needle))
        : allUnchanged,
    [allUnchanged, needle],
  );

  const unchangedPageCount = Math.max(1, Math.ceil(filteredUnchanged.length / UNCHANGED_PAGE_SIZE));
  const safeUnchangedPage = Math.min(Math.max(1, state.unchangedPage), unchangedPageCount);
  const unchangedPageItems = useMemo(
    () =>
      filteredUnchanged.slice(
        (safeUnchangedPage - 1) * UNCHANGED_PAGE_SIZE,
        safeUnchangedPage * UNCHANGED_PAGE_SIZE,
      ),
    [filteredUnchanged, safeUnchangedPage],
  );

  const hasUnchanged = allUnchanged.length > 0;
  const showOutputs = changedOutputs.length > 0 || (live && orderedChanged.length > 0);

  return (
    <section aria-label="Resource changes" className="flex flex-col gap-3.5">
      {truncated && (
        <div
          role="alert"
          className="flex items-start gap-2.5 rounded-xl border border-warning/35 bg-warning/8 px-4 py-3 text-xs"
        >
          <CircleAlert size={15} className="mt-0.5 shrink-0 text-warning" aria-hidden="true" />
          <div>
            <p className="font-semibold text-foreground">Change list truncated</p>
            <p className="mt-0.5 text-muted-foreground">
              This run exceeded the event limit. The changes shown here are incomplete.
            </p>
          </div>
        </div>
      )}

      {orderedChanged.length > 0 && (
        <div className="flex flex-wrap items-center justify-between gap-2.5">
          <div className="flex flex-wrap items-center gap-2">
            <SdkSearchField
              label="Filter changes"
              clearLabel="Clear change query"
              placeholder="Filter by resource, type, or property…"
              value={state.query}
              onValueChange={(value) =>
                onStateChange((current) => ({
                  ...current,
                  query: value,
                  page: 1,
                  unchangedPage: 1,
                }))
              }
              className="w-full sm:w-64"
            />

            {operationOptions.length > 0 && (
              <SdkSegmentedTabs<ChangeOperationTab>
                label="Filter by operation"
                value={state.operation}
                onValueChange={(value) =>
                  onStateChange((current) => ({
                    ...current,
                    operation: value,
                    page: 1,
                  }))
                }
                options={operationOptions}
              />
            )}

            {filterActive && (
              <Button
                aria-label="Clear change filters"
                onClick={resetFilters}
                className={sdkButtonClass("ghost", "icon")}
              >
                <X className="size-3.5" aria-hidden="true" />
              </Button>
            )}
          </div>

          <div className="flex flex-wrap items-center gap-3">
            <span className="text-xs text-muted-foreground tabular-nums">
              {live && "Changes so far · "}
              {filterActive
                ? `${filteredChanged.length.toLocaleString()} of ${orderedChanged.length.toLocaleString()} changed ${orderedChanged.length === 1 ? "resource" : "resources"}`
                : `${orderedChanged.length.toLocaleString()} changed ${orderedChanged.length === 1 ? "resource" : "resources"}`}
            </span>

            {filteredChanged.length > 2 && (
              <Button
                aria-label={allPageOpen ? "Collapse all changes" : "Expand all changes"}
                onClick={() =>
                  onStateChange((current) => ({
                    ...current,
                    expandMode: allPageOpen ? "none" : "all",
                    expanded: {},
                  }))
                }
                className={sdkButtonClass("ghost", "icon")}
              >
                {allPageOpen ? (
                  <ChevronsDownUp className="size-3.5" aria-hidden="true" />
                ) : (
                  <ChevronsUpDown className="size-3.5" aria-hidden="true" />
                )}
              </Button>
            )}

            {internalCount > 0 && (
              <SdkCheckbox
                label="Include internal properties"
                count={internalCount}
                checked={state.showInternal}
                onCheckedChange={(checked) =>
                  onStateChange((current) => ({ ...current, showInternal: checked }))
                }
              />
            )}
          </div>
        </div>
      )}

      {orderedChanged.length === 0 ? (
        !showOutputs && (
          <EmptyState
            icon={live ? LoaderCircle : CircleCheck}
            title={empty.title}
            description={empty.description}
            className="min-h-48 bg-card"
          />
        )
      ) : filteredChanged.length === 0 ? (
        <EmptyState
          title="No changes match"
          description="Try a different search term or operation filter."
          className="min-h-48 bg-card"
          action={
            <Button onClick={resetFilters} className={sdkButtonClass("outline", "sm")}>
              Reset change filters
            </Button>
          }
        />
      ) : (
        null
      )}

      {filteredChanged.length > 0 || hasUnchanged || showOutputs ? (
        <div className="overflow-hidden rounded-xl border border-shelf bg-abyss text-mist">
          {/* Positioned, so absolute sr-only spans clip with the rows, not the page. */}
          <div className="scroll-thin relative overflow-x-auto">
            <div className="w-max min-w-full p-4 font-mono text-xs leading-5 whitespace-pre">
              {(filteredChanged.length > 0 || hasUnchanged) && (
                <div className="grid grid-cols-[1rem_2ch_max-content_max-content_max-content_minmax(0,1fr)] gap-x-[2ch]">
                  {pageItems.map((change) => (
                      <ResourceChangeCard
                        key={`${change.sequence}-${change.urn}`}
                        change={change}
                        resourceLabel={
                          resourceLabels.get(change.urn) ?? `${change.name} (${change.type})`
                        }
                        classified={
                          classifiedPage.get(change.urn) ?? classifyChange(change, state.showInternal)
                        }
                        eventStatus={eventStatuses.get(change.urn)}
                        open={isCardOpen(change)}
                        onOpenChange={(nextOpen) =>
                          onStateChange((current) => ({
                            ...current,
                            expanded: { ...current.expanded, [change.urn]: nextOpen },
                          }))
                        }
                        onShowInternal={() =>
                          onStateChange((current) => ({ ...current, showInternal: true }))
                        }
                        refresh={refresh}
                        preview={preview}
                      />
                    ))}

                  {hasUnchanged && (
                    <UnchangedResourcesCard
                      items={unchangedPageItems}
                      totalCount={allUnchanged.length}
                      filteredCount={filteredUnchanged.length}
                      unchangedCount={changes.unchanged.length}
                      activityCount={changes.activity.length}
                      filtered={Boolean(needle)}
                      open={state.unchangedOpen}
                      onOpenChange={(open) =>
                        onStateChange((current) => ({
                          ...current,
                          unchangedOpen: open,
                          unchangedPage: 1,
                        }))
                      }
                      spaced={filteredChanged.length > 0}
                    />
                  )}
                </div>
              )}

              {showOutputs && (
                <RunOutputsCard
                  noun={noun}
                  outputs={changedOutputs}
                  live={live}
                  spaced={filteredChanged.length > 0 || hasUnchanged}
                />
              )}
            </div>
          </div>
        </div>
      ) : null}

      {filteredChanged.length > 0 && pageCount > 1 && (
        <SdkPagination
          label="Changed resources pagination"
          jumpLabel="Jump to changed resources page"
          noun="changed resources"
          totalItems={filteredChanged.length}
          page={safePage}
          pageCount={pageCount}
          pageSize={PAGE_SIZE}
          onPageChange={(page) => onStateChange((current) => ({ ...current, page }))}
        />
      )}

      {hasUnchanged && state.unchangedOpen && unchangedPageCount > 1 && (
        <SdkPagination
          label="Unchanged resources pagination"
          jumpLabel="Jump to unchanged resources page"
          noun="resources"
          totalItems={filteredUnchanged.length}
          page={safeUnchangedPage}
          pageCount={unchangedPageCount}
          pageSize={UNCHANGED_PAGE_SIZE}
          onPageChange={(unchangedPage) =>
            onStateChange((current) => ({ ...current, unchangedPage }))
          }
        />
      )}
    </section>
  );
}
