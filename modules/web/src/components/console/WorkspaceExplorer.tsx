import { keepPreviousData, useQuery, useQueryClient } from "@tanstack/react-query";
import { Link, useLocation } from "@tanstack/react-router";
import { Button } from "@ui-sdk/react/button";
import { Collapsible, CollapsiblePanel, CollapsibleTrigger } from "@ui-sdk/react/collapsible";
import {
  ArrowUpRight,
  Building2,
  ChevronRight,
  ChevronsDownUp,
  ChevronsUpDown,
  Folder,
  FolderGit2,
  FolderOpen,
  FolderTree,
  FolderX,
  Layers,
  List,
  Search,
  Users,
} from "lucide-react";
import { useEffect, useMemo, useRef, useState, type CSSProperties, type ReactElement, type ReactNode } from "react";

import { EmptyState } from "@/components/console/EmptyState";
import {
  formatResourceTotal,
  hasMultipleKinds,
  matchesFilter,
  pluralize,
  StacksTable,
  StacksTableSkeleton,
} from "@/components/console/StacksTable";
import { DriftBadge } from "@/components/stack/drift";
import { capitalize, workspaceKindRules } from "@/components/stack/workspace-kind";
import {
  SdkLoadError,
  SdkPagination,
  SdkSearchField,
  SdkSegmentedTabs,
  SdkSkeleton,
  SdkSwitch,
  SdkTimestamp,
  SdkToneBadge,
} from "@/components/sdk/controls";
import { focusRing, sdkButtonClass } from "@/components/sdk/styles";
import {
  api,
  NotFoundError,
  type ProjectDirectoryEntry,
  type RecentUpdateRow,
  type TerraformLeafFilter,
  type Workspace,
  type WorkspaceOverview,
} from "@/lib/api";
import {
  buildRepositoryTree,
  collectCollapsibleKeys,
  computeDefaultCollapsedFolders,
  filterDirectoryProjects,
  INLINE_STACK_LIMIT,
  leafKey,
  leafLabel,
  leafProject,
  prioritizeInlineStacks,
  singleLeafProject,
  type DirectoryFolderNode,
  type DirectoryStatusFilter,
  type RunStatusFilter,
  type RepositoryGroup,
} from "@/lib/directory-tree";
import { changeTotal, summarizeChanges } from "@/lib/change-counts";
import { cn } from "@/lib/utils";

type HomeViewMode = "explorer" | "table";

const HOME_VIEW_STORAGE_KEY = "state-db-home-view";

function loadInitialViewMode(): HomeViewMode {
  if (typeof window === "undefined") return "explorer";
  try {
    const stored = window.localStorage.getItem(HOME_VIEW_STORAGE_KEY);
    return stored === "table" ? "table" : "explorer";
  } catch {
    return "explorer";
  }
}

const EMPTY_OVERVIEW: WorkspaceOverview = {
  stacks: 0,
  projects: 0,
  resources: 0,
  failed: 0,
  running: 0,
  drifted: 0,
};

// Keep each history entry's filters in memory so Back restores the previous view.
function useExplorerState<T>(scope: string, field: string, initial: () => T) {
  const client = useQueryClient();
  const [value, setValue] = useState(() =>
    client.getQueryData<T>(["explorer-state", scope, field]) ?? initial(),
  );
  useEffect(() => {
    client.setQueryData(["explorer-state", scope, field], value);
  }, [client, scope, field, value]);
  return [value, setValue] as const;
}

export function WorkspaceExplorer(props: ExplorerProps) {
  const key = useLocation({ select: (location) => location.state.__TSR_key });
  const scope = JSON.stringify([key, props.org, props.scopedToOrg]);
  return <Explorer key={scope} scope={scope} {...props} />;
}

interface ExplorerProps {
  org: string | null;
  scopedToOrg?: boolean;
  showManageMembers?: boolean;
  emptyState?: ReactNode;
  onOrgLoaded?: () => void;
  onOrgNotFound?: () => void;
}

function Explorer({
  scope,
  org,
  scopedToOrg = false,
  showManageMembers = false,
  emptyState,
  onOrgLoaded,
  onOrgNotFound,
}: ExplorerProps & { scope: string }) {
  const queryClient = useQueryClient();
  const [viewMode, setViewModeState] = useExplorerState<HomeViewMode>(scope, "view", loadInitialViewMode);
  const [search, setSearch] = useExplorerState(scope, "search", () => "");
  const [debouncedSearch, setDebouncedSearch] = useState(search.trim());
  const [dirFilter, setDirFilter] = useExplorerState<DirectoryStatusFilter>(scope, "filter", () => "all");
  const [railFilter, setRailFilter] = useExplorerState<RunStatusFilter>(scope, "recent", () => "all");
  const [includePreviews, setIncludePreviews] = useExplorerState(scope, "previews", () => false);

  const setViewMode = (next: HomeViewMode) => {
    setViewModeState(next);
    try {
      window.localStorage.setItem(HOME_VIEW_STORAGE_KEY, next);
    } catch {
      // Storage can be blocked in private browsing.
    }
  };

  const tableScopeKey = `${org ?? ""}|${dirFilter}|${debouncedSearch}`;
  const [pagination, setPagination] = useExplorerState(scope, "page", () => ({ key: tableScopeKey, page: 1 }));
  const tablePage = pagination.key === tableScopeKey ? pagination.page : 1;
  const setTablePage = (page: number) => setPagination({ key: tableScopeKey, page });

  useEffect(() => {
    const id = window.setTimeout(() => setDebouncedSearch(search.trim()), 250);
    return () => window.clearTimeout(id);
  }, [search]);

  const directoryQuery = useQuery({
    queryKey: ["workspaces", "directory", org ?? null],
    queryFn: () => api.workspaces.directory(org ?? undefined),
    refetchInterval: (result) => (result.state.data?.overview.running ? 15_000 : false),
  });

  // During a rolling deploy, a new browser bundle can hit an older backend replica
  // that returns 404 for /api/workspaces/directory. Fall back to the table view.
  const directoryUnavailable = !scopedToOrg && !org && directoryQuery.error instanceof NotFoundError;
  const effectiveViewMode: HomeViewMode = directoryUnavailable ? "table" : viewMode;

  useEffect(() => {
    if (scopedToOrg && org && directoryQuery.isSuccess) {
      onOrgLoaded?.();
    }
  }, [scopedToOrg, org, directoryQuery.isSuccess, onOrgLoaded]);

  useEffect(() => {
    if (org && directoryQuery.error instanceof NotFoundError) {
      onOrgNotFound?.();
    }
  }, [org, directoryQuery.error, onOrgNotFound]);

  const recentQuery = useQuery({
    queryKey: [
      "workspaces",
      "recent-updates",
      { org: org ?? null, includePreviews, status: railFilter },
    ],
    queryFn: () =>
      api.workspaces.recentUpdates({
        org: org ?? undefined,
        includePreviews,
        status: railFilter === "all" ? undefined : railFilter,
        limit: 25,
      }),
    enabled: effectiveViewMode === "explorer",
    refetchInterval: (result) =>
      result.state.data?.running.length ? 3_000 : 15_000,
  });

  const tableListQuery = useQuery({
    queryKey: [
      "workspaces",
      { org: org ?? null, search: debouncedSearch, filter: dirFilter, page: tablePage },
    ],
    queryFn: () =>
      api.workspaces.list({
        org: org ?? undefined,
        search: debouncedSearch || undefined,
        status: dirFilter === "all" ? undefined : dirFilter,
        page: tablePage,
      }),
    enabled: effectiveViewMode === "table",
    placeholderData: keepPreviousData,
    refetchInterval: (result) =>
      result.state.data?.items.some((row) => row.lastUpdate?.status === "in-progress")
        ? 3_000
        : false,
  });

  // When the recent updates rail sees runs start or finish while the directory is idle,
  // refresh the directory and the touched projects so counts and badges stay live.
  const activitySignature = useMemo(() => {
    if (!recentQuery.data) return null;
    const runningKey = recentQuery.data.running.map((r) => `${r.id}:${r.status}`).join(",");
    const latestRecent = recentQuery.data.recent[0];
    return `${runningKey}|${latestRecent ? `${latestRecent.id}:${latestRecent.status}` : ""}`;
  }, [recentQuery.data]);

  const lastSignatureRef = useRef<string | null>(null);
  useEffect(() => {
    if (activitySignature === null) return;
    if (lastSignatureRef.current !== null && lastSignatureRef.current !== activitySignature) {
      void queryClient.invalidateQueries({
        queryKey: ["workspaces", "directory", org ?? null],
      });
      const touchedProjects = new Set(
        [...(recentQuery.data?.running ?? []), ...(recentQuery.data?.recent.slice(0, 5) ?? [])].map(
          (r) => `${r.org}\0${r.project}`,
        ),
      );
      for (const pair of touchedProjects) {
        const [itemOrg, itemProject] = pair.split("\0");
        void queryClient.invalidateQueries({
          queryKey: ["workspaces", { org: itemOrg, project: itemProject }],
        });
        // A Terraform leaf can span projects, so each of the org's leaves refreshes.
        void queryClient.invalidateQueries({
          queryKey: ["workspaces", "terraform-leaf", { org: itemOrg }],
        });
      }
    }
    lastSignatureRef.current = activitySignature;
  }, [activitySignature, org, queryClient, recentQuery.data]);

  const stackSearchQuery = useQuery({
    queryKey: [
      "workspaces",
      "stack-search",
      { org: org ?? null, search: debouncedSearch, status: dirFilter },
    ],
    queryFn: () =>
      api.workspaces.list({
        org: org ?? undefined,
        search: debouncedSearch,
        status: dirFilter === "all" ? undefined : dirFilter,
        page: 1,
      }),
    enabled: viewMode === "explorer" && debouncedSearch.length >= 2,
  });

  const allProjects = useMemo(
    () => directoryQuery.data?.projects ?? [],
    [directoryQuery.data?.projects],
  );
  const overview = directoryQuery.data?.overview ?? EMPTY_OVERVIEW;

  const filteredProjects = useMemo(
    () => filterDirectoryProjects(allProjects, search, dirFilter),
    [allProjects, search, dirFilter],
  );

  const repoGroups = useMemo(
    () => buildRepositoryTree(filteredProjects),
    [filteredProjects],
  );

  const repoCount = useMemo(
    () =>
      new Set(
        allProjects
          .filter((p) => p.vcsOwner && p.vcsRepo)
          .map((p) => `${p.vcsKind ?? ""}|${p.vcsOwner}/${p.vcsRepo}`),
      ).size,
    [allProjects],
  );

  const showOrgPrefix = useMemo(
    () => !scopedToOrg && new Set(allProjects.map((p) => p.org)).size > 1,
    [scopedToOrg, allProjects],
  );

  if (scopedToOrg && directoryQuery.error instanceof NotFoundError) {
    return (
      <EmptyState
        icon={FolderX}
        title="No such organization"
        description={`The organization ${org} does not exist or you cannot access it.`}
        action={<BackToAllStacks />}
      />
    );
  }

  if (directoryQuery.error && !directoryUnavailable) {
    return (
      <SdkLoadError
        title="Could not load stacks"
        error={directoryQuery.error}
        retryLabel="Retry loading stacks"
        onRetry={() => void directoryQuery.refetch()}
      />
    );
  }

  const header = (
    <ExplorerHeader
      title={scopedToOrg && org ? org : "Stacks"}
      scopedToOrg={scopedToOrg}
      overview={overview}
      resourcesUncounted={allProjects.some((entry) => (entry.unknownCount ?? 0) > 0)}
      repoCount={repoCount}
      isLoading={directoryQuery.isLoading}
      org={org}
      showManageMembers={showManageMembers}
      filter={dirFilter}
      onFilterChange={setDirFilter}
      search={search}
      onSearchChange={setSearch}
      viewMode={viewMode}
      onViewModeChange={setViewMode}
    />
  );

  if (!directoryUnavailable && !directoryQuery.isLoading && overview.stacks === 0) {
    if (directoryQuery.data?.membershipRequired) {
      return (
        <div className="flex flex-col gap-4">
          {header}
          <EmptyState
            icon={Users}
            title={`You are not a member of ${org}`}
            description="Stacks are listed for members only. Add yourself as a member to see them."
          />
        </div>
      );
    }
    if (scopedToOrg) {
      return (
        <div className="flex flex-col gap-4">
          {header}
          <EmptyState
            icon={FolderX}
            title="No stacks in this organization"
            description="Stacks appear here after they are created with the CLI."
          />
        </div>
      );
    }
    return <>{emptyState}</>;
  }

  const tableResult = tableListQuery.data;
  const tableRows = tableResult?.items ?? [];

  return (
    <div className="flex flex-col gap-4">
      {header}

      {effectiveViewMode === "table" ? (
        <div className="flex flex-col gap-3">
          {tableListQuery.error && !(tableListQuery.error instanceof NotFoundError) ? (
            <SdkLoadError
              title="Could not load stacks"
              error={tableListQuery.error}
              retryLabel="Retry loading stacks"
              onRetry={() => void tableListQuery.refetch()}
            />
          ) : tableListQuery.isLoading ? (
            <StacksTableSkeleton />
          ) : tableRows.length === 0 ? (
            <EmptyState
              icon={Search}
              title="No stacks match"
              description="Try a different search or status filter."
            />
          ) : (
            <StacksTable rows={tableRows} grouped showKind={hasMultipleKinds(tableRows)} />
          )}
          {tableResult && (
            <SdkPagination
              label="Stack pages"
              jumpLabel="Jump to stack page"
              noun="stacks"
              totalItems={tableResult.total}
              page={tableResult.page}
              pageCount={Math.ceil(tableResult.total / tableResult.pageSize)}
              pageSize={tableResult.pageSize}
              onPageChange={setTablePage}
            />
          )}
        </div>
      ) : (
        <div className="grid grid-cols-1 gap-4 lg:grid-cols-[minmax(0,1.55fr)_minmax(19rem,1fr)] lg:items-start">
          <section className="flex min-w-0 flex-col gap-3" aria-label="Repository and project explorer">
            {debouncedSearch.length >= 2 && (
              <MatchingStacksCard
                onShowAll={() => setViewMode("table")}
                query={debouncedSearch}
                items={stackSearchQuery.data?.items ?? []}
                total={stackSearchQuery.data?.total ?? 0}
                isLoading={stackSearchQuery.isLoading}
                showOrgPrefix={showOrgPrefix}
              />
            )}

            {directoryQuery.isLoading ? (
              <ExplorerTreeSkeleton />
            ) : repoGroups.length === 0 ? (
              debouncedSearch.length >= 2 &&
              (stackSearchQuery.isLoading || (stackSearchQuery.data?.items.length ?? 0) > 0) ? null : (
                <EmptyState
                  icon={Search}
                  title="No stacks or projects match"
                  description="Try a different search term or status filter."
                />
              )
            ) : (
              <ExplorerTree
                scope={scope}
                filter={dirFilter}
                groups={repoGroups}
                showOrgPrefix={showOrgPrefix}
                isSearching={search.trim().length > 0}
              />
            )}
          </section>

          <aside className="min-w-0 lg:sticky lg:top-6" aria-label="Recent updates">
            <RecentUpdatesRail
              data={recentQuery.data}
              isLoading={recentQuery.isLoading}
              error={recentQuery.error}
              onRetry={() => void recentQuery.refetch()}
              filter={railFilter}
              onFilterChange={setRailFilter}
              includePreviews={includePreviews}
              onIncludePreviewsChange={setIncludePreviews}
              showOrgPrefix={showOrgPrefix}
            />
          </aside>
        </div>
      )}
    </div>
  );
}

function BackToAllStacks() {
  return (
    <Button render={<Link to="/console" />} className={sdkButtonClass("outline", "sm")}>
      Back to all stacks
    </Button>
  );
}

function ExplorerHeader({
  title,
  scopedToOrg,
  overview,
  resourcesUncounted,
  repoCount,
  isLoading,
  org,
  showManageMembers,
  filter,
  onFilterChange,
  search,
  onSearchChange,
  viewMode,
  onViewModeChange,
}: {
  title: string;
  scopedToOrg: boolean;
  overview: WorkspaceOverview;
  /** The resource total leaves out workspaces whose state cannot be read. */
  resourcesUncounted: boolean;
  repoCount: number;
  isLoading: boolean;
  org: string | null;
  showManageMembers: boolean;
  filter: DirectoryStatusFilter;
  onFilterChange: (next: DirectoryStatusFilter) => void;
  search: string;
  onSearchChange: (next: string) => void;
  viewMode: HomeViewMode;
  onViewModeChange: (next: HomeViewMode) => void;
}) {
  const TitleIcon = scopedToOrg ? Building2 : FolderTree;
  const stats: { label: string; value: number | string }[] = [
    ...(repoCount > 0 ? [{ label: repoCount === 1 ? "Repository" : "Repositories", value: repoCount }] : []),
    { label: pluralize("Project", overview.projects), value: overview.projects },
    { label: pluralize("Stack", overview.stacks), value: overview.stacks },
    {
      label: pluralize("Resource", overview.resources),
      value: formatResourceTotal(overview.resources, resourcesUncounted),
    },
  ];

  return (
    <header className="overflow-clip rounded-xl border bg-card">
      <div className="bg-linear-to-br from-primary/9 via-transparent to-transparent px-4 pt-3.5 sm:px-6 sm:pt-4">
        <div className="flex flex-wrap items-center justify-between gap-x-6 gap-y-2.5">
          <div className="flex min-w-0 items-center gap-3">
            <span className="grid size-9 shrink-0 place-items-center rounded-xl bg-primary/12 text-primary">
              <TitleIcon size={18} aria-hidden="true" />
            </span>
            <h1 className="min-w-0 wrap-anywhere text-2xl leading-tight font-semibold tracking-tight">
              {title}
            </h1>
          </div>

          {showManageMembers && org && (
            <Button
              render={<Link to="/console/admin/orgs/$org" params={{ org }} />}
              className={sdkButtonClass("outline", "sm")}
            >
              <Users size={14} aria-hidden="true" />
              Manage members
            </Button>
          )}
        </div>

        <dl className="my-3 grid grid-cols-2 gap-x-4 gap-y-2.5 border-t border-border pt-2.5 sm:flex sm:flex-wrap sm:gap-x-10">
          {stats.map((stat) => (
            <div key={stat.label}>
              <dt className="text-[11px] font-medium text-muted-foreground">{stat.label}</dt>
              <dd className="mt-0.5 font-mono text-sm font-semibold tabular-nums">
                {isLoading ? <SdkSkeleton className="h-5 w-10" /> : typeof stat.value === "number" ? stat.value.toLocaleString() : stat.value}
              </dd>
            </div>
          ))}
        </dl>
      </div>

      <div className="flex flex-wrap items-center gap-2 border-t bg-muted/25 px-3 py-2.5 sm:px-4">
        <SdkSegmentedTabs
          label="Explorer status filter"
          value={filter}
          onValueChange={onFilterChange}
          options={[
            {
              value: "all",
              label: (
                <>
                  All
                  <Count value={overview.stacks} />
                </>
              ),
            },
            {
              value: "running",
              label: (
                <>
                  {overview.running > 0 && (
                    <span className="size-1.5 rounded-full bg-info animate-pulse" aria-hidden="true" />
                  )}
                  Running
                  <Count value={overview.running} />
                </>
              ),
            },
            {
              value: "failed",
              label: (
                <>
                  Failed
                  <Count value={overview.failed} tone={overview.failed > 0 ? "destructive" : undefined} />
                </>
              ),
            },
            {
              value: "drifted",
              label: (
                <>
                  Drifted
                  <Count value={overview.drifted ?? 0} tone={overview.drifted ? "warning" : undefined} />
                </>
              ),
            },
          ]}
        />
        <SdkSearchField
          label="Search stacks"
          clearLabel="Clear stack search"
          placeholder="Search repos, folders, projects, stacks…"
          value={search}
          onValueChange={onSearchChange}
          className="order-last w-full sm:order-0 sm:w-auto sm:min-w-56 sm:flex-1 lg:max-w-sm"
        />
        <SdkSegmentedTabs
          label="Layout view"
          value={viewMode}
          onValueChange={onViewModeChange}
          options={[
            { value: "explorer", label: <><FolderTree size={14} aria-hidden="true" /> Explorer</> },
            { value: "table", label: <><List size={14} aria-hidden="true" /> Table</> },
          ]}
          className="ml-auto"
        />
      </div>
    </header>
  );
}

function Count({ value, tone }: { value: number; tone?: "destructive" | "warning" }) {
  return (
    <span
      className={cn(
        "font-mono text-[11px] tabular-nums text-muted-foreground",
        tone === "destructive" && "text-destructive",
        tone === "warning" && "text-warning",
      )}
    >
      {value.toLocaleString()}
    </span>
  );
}

function MatchingStacksCard({
  onShowAll,
  query,
  items,
  total,
  isLoading,
  showOrgPrefix,
}: {
  onShowAll: () => void;
  query: string;
  items: Workspace[];
  total: number;
  isLoading: boolean;
  showOrgPrefix: boolean;
}) {
  if (!isLoading && items.length === 0) {
    return null;
  }

  const shown = prioritizeInlineStacks(items).slice(0, 10);

  return (
    <section aria-label="Matching stacks" className="overflow-hidden rounded-xl border bg-card">
      <div className="flex items-center justify-between gap-2 border-b bg-muted/30 px-3 py-2 sm:px-4">
        <h2 className="min-w-0 truncate text-xs font-semibold">
          Matching stacks for &ldquo;{query}&rdquo;
        </h2>
        {!isLoading && (
          <SdkToneBadge tone="muted" className="font-mono">
            {total > shown.length ? `${shown.length} of ${total}` : total}
          </SdkToneBadge>
        )}
      </div>
      {isLoading ? (
        <div className="flex flex-col gap-1.5 p-3">
          <SdkSkeleton className="h-4 w-52" />
          <SdkSkeleton className="h-4 w-44" />
        </div>
      ) : (
        <ul className="divide-y divide-border/60">
          {shown.map((row) => (
            <li key={row.id}>
              <InlineStackRow
                row={row}
                depth={0}
                labelPrefix={showOrgPrefix ? `${row.org} / ${row.project} / ` : `${row.project} / `}
                actionPrefix={`Open matching ${workspaceKindRules(row.kind).noun}`}
              />
            </li>
          ))}
        </ul>
      )}
      {!isLoading && total > shown.length && (
        <Button onClick={onShowAll} className={cn(sdkButtonClass("ghost", "sm"), "w-full border-t")}>
          View all {total} results
        </Button>
      )}
    </section>
  );
}

function depthStyle(depth: number) {
  return { "--depth": depth } as CSSProperties;
}

const indentClass =
  "pl-[calc(0.75rem+min(var(--depth),4)*0.75rem)] sm:pl-[calc(1rem+var(--depth)*1.125rem)]";

function ExplorerTree({
  scope,
  filter,
  groups,
  showOrgPrefix,
  isSearching,
}: {
  scope: string;
  filter: DirectoryStatusFilter;
  groups: RepositoryGroup[];
  showOrgPrefix: boolean;
  isSearching: boolean;
}) {
  const [collapsedNodes, setCollapsedNodes] = useExplorerState(scope, "folders", () =>
    computeDefaultCollapsedFolders(groups),
  );
  const [expandedProjects, setExpandedProjects] = useExplorerState(scope, "projects", () => new Set<string>());

  const allCollapsibleKeys = useMemo(() => collectCollapsibleKeys(groups), [groups]);
  const allCollapsed =
    allCollapsibleKeys.length > 0 &&
    allCollapsibleKeys.every((key) => collapsedNodes.has(key));

  const [searchCollapsed, setSearchCollapsed] = useExplorerState(scope, "search-folders", () => new Set<string>());
  const effectiveCollapsed = isSearching ? searchCollapsed : collapsedNodes;
  const projectCount = groups.reduce((total, group) => total + group.projectCount, 0);

  const setCollapsed = (key: string, collapsed: boolean) => {
    const setFolders = isSearching ? setSearchCollapsed : setCollapsedNodes;
    setFolders((prev) => {
      const next = new Set(prev);
      if (collapsed) next.add(key);
      else next.delete(key);
      return next;
    });
  };

  const setProjectExpanded = (key: string, expanded: boolean) => {
    setExpandedProjects((prev) => {
      const next = new Set(prev);
      if (expanded) next.add(key);
      else next.delete(key);
      return next;
    });
  };

  const tree: TreeContext = {
    filter,
    collapsedNodes: effectiveCollapsed,
    setCollapsed,
    expandedProjects,
    setProjectExpanded,
    showOrgPrefix,
  };

  return (
    <div className="overflow-hidden rounded-xl border bg-card">
      <div className="flex min-h-10 items-center justify-between gap-2 border-b bg-muted/30 px-3 py-1.5 sm:px-4">
        <span role="status" className="text-xs font-medium text-muted-foreground">
          {`${groups.length} ${groups.length === 1 ? "group" : "groups"} · ${projectCount} ${pluralize("project", projectCount)}`}
        </span>
        {!isSearching && allCollapsibleKeys.length > 1 && (
          <Button
            onClick={() =>
              setCollapsedNodes(allCollapsed ? new Set() : new Set(allCollapsibleKeys))
            }
            className={sdkButtonClass("ghost", "xs")}
          >
            {allCollapsed ? (
              <>
                <ChevronsUpDown size={14} aria-hidden="true" />
                Expand all
              </>
            ) : (
              <>
                <ChevronsDownUp size={14} aria-hidden="true" />
                Collapse all
              </>
            )}
          </Button>
        )}
      </div>

      {groups.map((group) => (
        <RepositoryBranch key={group.key} group={group} tree={tree} />
      ))}
    </div>
  );
}

type TreeContext = {
  filter: DirectoryStatusFilter;
  collapsedNodes: Set<string>;
  setCollapsed: (key: string, collapsed: boolean) => void;
  expandedProjects: Set<string>;
  setProjectExpanded: (key: string, expanded: boolean) => void;
  showOrgPrefix: boolean;
};

function repositoryLabel(group: RepositoryGroup) {
  return group.standalone ? "projects not linked to a repository" : `${group.vcsOwner}/${group.vcsRepo}`;
}

function RepositoryBranch({ group, tree }: { group: RepositoryGroup; tree: TreeContext }) {
  const open = !tree.collapsedNodes.has(group.key);
  const label = repositoryLabel(group);

  return (
    <Collapsible
      open={open}
      onOpenChange={(next) => tree.setCollapsed(group.key, !next)}
      className="border-t first-of-type:border-t-0"
    >
      <CollapsibleTrigger
        aria-label={group.standalone ? `Toggle ${label}` : `Toggle repository ${label}`}
        className={cn(
          "group/trigger flex w-full cursor-pointer items-center justify-between gap-2 bg-muted/45 px-3 py-2 text-left transition-colors hover:bg-muted/80 focus-visible:-outline-offset-2 sm:px-4",
          focusRing,
        )}
      >
        <span className="flex min-w-0 items-center gap-2">
          <ChevronRight
            className="size-4 shrink-0 text-muted-foreground transition-transform duration-150 group-data-open/trigger:rotate-90"
            aria-hidden="true"
          />
          {group.standalone ? (
            <Folder className="size-4 shrink-0 text-warning" aria-hidden="true" />
          ) : (
            <FolderGit2 className="size-4 shrink-0 text-muted-foreground" aria-hidden="true" />
          )}
          <span className="min-w-0 truncate text-sm font-semibold">
            {group.standalone ? (
              "Not linked to a repository"
            ) : (
              <>
                <span className="font-normal text-muted-foreground">{group.vcsOwner} / </span>
                {group.vcsRepo}
              </>
            )}
          </span>
          {!group.standalone && group.vcsKind && group.vcsKind !== "github.com" && (
            <SdkToneBadge tone="outline" className="hidden font-mono sm:inline-flex">
              {group.vcsKind}
            </SdkToneBadge>
          )}
        </span>

        <span className="flex shrink-0 items-center gap-1.5">
          {group.runningCount > 0 && (
            <SdkToneBadge tone="info">
              <span className="size-1.5 rounded-full bg-current animate-pulse" aria-hidden="true" />
              {group.runningCount}
              <span className="hidden sm:inline">running</span>
            </SdkToneBadge>
          )}
          {group.failedCount > 0 && (
            <SdkToneBadge tone="destructive">
              {group.failedCount}
              <span className="hidden sm:inline">failed</span>
            </SdkToneBadge>
          )}
          <SdkToneBadge tone="muted" className="font-mono">
            {group.stackCount} {pluralize("stack", group.stackCount)}
          </SdkToneBadge>
        </span>
      </CollapsibleTrigger>

      <CollapsiblePanel>
        <div className="divide-y divide-border/60 border-t border-border/60">
          {group.rootProjects.map((project) => (
            <ProjectBranch
              key={leafKey(project)}
              entry={project}
              depth={1}
              tree={tree}
              isRepoRoot={!group.standalone}
            />
          ))}
          {group.folders.map((folder) => (
            <FolderBranch
              key={`${group.key}:${folder.path}`}
              repoKey={group.key}
              repoLabel={label}
              folder={folder}
              depth={1}
              tree={tree}
            />
          ))}
        </div>
      </CollapsiblePanel>
    </Collapsible>
  );
}

function FolderBranch({
  repoKey,
  repoLabel,
  folder,
  depth,
  tree,
}: {
  repoKey: string;
  repoLabel: string;
  folder: DirectoryFolderNode;
  depth: number;
  tree: TreeContext;
}) {
  const leaf = singleLeafProject(folder);
  if (leaf) {
    return (
      <ProjectBranch
        entry={leaf.project}
        depth={depth}
        tree={tree}
        isRepoRoot={false}
        pathPrefix={leaf.pathPrefix}
      />
    );
  }

  const folderKey = `${repoKey}:${folder.path}`;
  const open = !tree.collapsedNodes.has(folderKey);

  return (
    <Collapsible open={open} onOpenChange={(next) => tree.setCollapsed(folderKey, !next)}>
      <CollapsibleTrigger
        aria-label={`Toggle folder ${folder.path} in ${repoLabel}`}
        style={depthStyle(depth)}
        className={cn(
          "group/trigger flex w-full cursor-pointer items-center justify-between gap-2 py-1.5 pr-3 text-left text-xs text-muted-foreground transition-colors hover:bg-accent/45 hover:text-foreground focus-visible:-outline-offset-2 sm:pr-4",
          indentClass,
          focusRing,
        )}
      >
        <span className="flex min-w-0 items-center gap-1.5 font-mono">
          <ChevronRight
            className="size-3.5 shrink-0 transition-transform duration-150 group-data-open/trigger:rotate-90"
            aria-hidden="true"
          />
          {open ? (
            <FolderOpen className="size-3.5 shrink-0 text-primary/80" aria-hidden="true" />
          ) : (
            <Folder className="size-3.5 shrink-0 text-primary/80" aria-hidden="true" />
          )}
          <span className="truncate">{folder.label}/</span>
        </span>
        <span className="flex shrink-0 items-center gap-1.5 font-mono text-[11px]">
          {folder.runningCount > 0 && (
            <span className="size-1.5 rounded-full bg-info animate-pulse" title={`${folder.runningCount} running`} />
          )}
          {folder.failedCount > 0 && (
            <span className="size-1.5 rounded-full bg-destructive" title={`${folder.failedCount} failed`} />
          )}
          <span>{folder.stackCount}</span>
        </span>
      </CollapsibleTrigger>

      <CollapsiblePanel>
        <div className="divide-y divide-border/50 border-t border-border/50">
          {folder.projects.map((project) => (
            <ProjectBranch
              key={leafKey(project)}
              entry={project}
              depth={depth + 1}
              tree={tree}
              isRepoRoot={false}
            />
          ))}
          {folder.folders.map((child) => (
            <FolderBranch
              key={`${repoKey}:${child.path}`}
              repoKey={repoKey}
              repoLabel={repoLabel}
              folder={child}
              depth={depth + 1}
              tree={tree}
            />
          ))}
        </div>
      </CollapsiblePanel>
    </Collapsible>
  );
}

// A Terraform root module spans Terraform projects, so its name opens no page.
function ProjectName({
  link,
  label,
  children,
}: {
  link: ReactElement | null;
  label: string;
  children: ReactNode;
}) {
  const className = "flex min-w-0 items-center gap-1.5 rounded text-sm font-medium";
  if (!link) {
    return <span className={className}>{children}</span>;
  }
  return (
    <Button
      aria-label={label}
      render={link}
      className={cn(className, "hover:text-primary hover:underline", focusRing)}
    >
      {children}
    </Button>
  );
}

function ProjectBranch({
  entry,
  depth,
  tree,
  isRepoRoot,
  pathPrefix,
}: {
  entry: ProjectDirectoryEntry;
  depth: number;
  tree: TreeContext;
  isRepoRoot: boolean;
  pathPrefix?: string | null;
}) {
  const queryClient = useQueryClient();
  const projectRules = workspaceKindRules(entry.kind);
  const key = leafLabel(entry);
  const expandKey = leafKey(entry);
  const expanded = tree.expandedProjects.has(expandKey);
  const linkedProject = leafProject(entry);
  const listQuery = leafListQuery(entry, tree.filter);

  const prefetchProjectStacks = () => {
    void queryClient.prefetchQuery({ ...listQuery, staleTime: 15_000 });
  };

  return (
    <Collapsible open={expanded} onOpenChange={(next) => tree.setProjectExpanded(expandKey, next)}>
      <div
        style={depthStyle(depth)}
        onMouseEnter={prefetchProjectStacks}
        className={cn(
          "flex items-center justify-between gap-2 py-2 pr-3 transition-colors hover:bg-accent/45 sm:pr-4",
          indentClass,
          expanded && "bg-primary/6",
        )}
      >
        <div className="flex min-w-0 flex-1 items-center gap-1.5">
          <CollapsibleTrigger
            aria-label={`Toggle ${projectRules.noun}s for ${key}`}
            className={cn(
              "group/trigger grid size-6 shrink-0 cursor-pointer place-items-center rounded text-muted-foreground hover:bg-muted hover:text-foreground",
              focusRing,
            )}
          >
            <ChevronRight
              className="size-3.5 transition-transform duration-150 group-data-open/trigger:rotate-90"
              aria-hidden="true"
            />
          </CollapsibleTrigger>

          <Layers className="size-3.5 shrink-0 text-primary" aria-hidden="true" />

          <ProjectName
            link={linkedProject === null ? null : projectRules.projectLink(entry.org, linkedProject)}
            label={`Open project ${key}`}
          >
            {tree.showOrgPrefix && (
              <span className="shrink-0 font-normal text-muted-foreground">{entry.org} /</span>
            )}
            {pathPrefix && (
              <span className="hidden shrink-0 font-mono text-xs font-normal text-muted-foreground sm:inline">
                {pathPrefix}
              </span>
            )}
            <span className="truncate">{entry.project}</span>
            {isRepoRoot && (
              <span className="shrink-0 font-mono text-[11px] font-normal text-muted-foreground">/</span>
            )}
          </ProjectName>
          {projectRules.badge && (
            <SdkToneBadge tone="outline" className="hidden px-1.5 py-0 font-mono text-[10px] sm:inline-flex">
              {projectRules.badge}
            </SdkToneBadge>
          )}
          {linkedProject === null &&
            (entry.hcpProjects ?? []).map((hcpProject) => (
              <Button
                key={hcpProject}
                render={projectRules.projectLink(entry.org, hcpProject)}
                aria-label={`Open Terraform project ${hcpProject} of ${key}`}
                className={sdkButtonClass("outline", "xs", "hidden font-mono sm:inline-flex")}
              >
                {hcpProject}
              </Button>
            ))}
        </div>

        <div className="flex shrink-0 items-center gap-1.5">
          {entry.runningCount > 0 && (
            <SdkToneBadge tone="info">
              <span className="size-1.5 rounded-full bg-current animate-pulse" aria-hidden="true" />
              {entry.runningCount}
            </SdkToneBadge>
          )}
          {entry.failedCount > 0 && (
            <SdkToneBadge tone="destructive">
              {entry.failedCount}
              <span className="hidden sm:inline">failed</span>
            </SdkToneBadge>
          )}
          {(entry.driftedCount ?? 0) > 0 && (
            <SdkToneBadge tone="warning">
              {entry.driftedCount}
              <span className="hidden sm:inline">drifted</span>
            </SdkToneBadge>
          )}
          <span className="font-mono text-xs text-muted-foreground tabular-nums">
            {entry.stackCount} {pluralize(projectRules.noun, entry.stackCount)}
          </span>
          <span className="hidden w-16 text-right font-mono text-xs text-muted-foreground tabular-nums sm:inline">
            {formatResourceTotal(entry.resourceCount, (entry.unknownCount ?? 0) > 0)} res
          </span>
        </div>
      </div>

      <CollapsiblePanel>
        {expanded && <InlineProjectStacks key={tree.filter} filter={tree.filter} entry={entry} depth={depth + 1} />}
      </CollapsiblePanel>
    </Collapsible>
  );
}

// A Terraform leaf pages its own workspaces; a Pulumi project lists its stacks.
function leafListQuery(entry: ProjectDirectoryEntry, filter: DirectoryStatusFilter, page = 1) {
  if (entry.kind === "tofu") {
    const linked = Boolean(entry.vcsOwner && entry.vcsRepo);
    const leaf: TerraformLeafFilter = linked
      ? {
          org: entry.org,
          vcsKind: entry.vcsKind,
          vcsOwner: entry.vcsOwner,
          vcsRepo: entry.vcsRepo,
          vcsRoot: entry.vcsRoot,
          page,
        }
      : { org: entry.org, project: entry.project, page };
    if (filter !== "all") leaf.status = filter;
    return {
      queryKey: ["workspaces", "terraform-leaf", leaf],
      queryFn: () => api.workspaces.terraformLeaf(leaf),
    };
  }
  const filters = { org: entry.org, project: entry.project, kind: entry.kind };
  return {
    queryKey: ["workspaces", filters],
    queryFn: () => api.workspaces.list(filters),
  };
}

function InlineProjectStacks({
  entry,
  depth,
  filter,
}: {
  filter: DirectoryStatusFilter;
  entry: ProjectDirectoryEntry;
  depth: number;
}) {
  const { org } = entry;
  const label = leafLabel(entry);
  const [page, setPage] = useState(1);
  const query = useQuery({
    ...leafListQuery(entry, filter, page),
    placeholderData: keepPreviousData,
    refetchInterval: (result) =>
      result.state.data?.items.some(
        (row) => row.lock !== null || row.lastUpdate?.status === "in-progress",
      )
        ? 5_000
        : false,
  });

  if (query.isLoading) {
    return (
      <div style={depthStyle(depth)} className={cn("flex flex-col gap-1.5 bg-muted/30 py-2 pr-3", indentClass)}>
        <SdkSkeleton className="h-5 w-48" />
        <SdkSkeleton className="h-5 w-40" />
      </div>
    );
  }

  if (query.error) {
    return (
      <p role="alert" style={depthStyle(depth)} className={cn("bg-muted/30 py-2 pr-3 text-xs text-destructive", indentClass)}>
        Could not load {workspaceKindRules(entry.kind).noun}s for {label}.
      </p>
    );
  }

  const result = query.data;
  const noun = workspaceKindRules(entry.kind).noun;
  const allStacks = prioritizeInlineStacks((result?.items ?? []).filter((row) => matchesFilter(row, filter)));
  const total = entry.kind === "tofu" ? result?.total ?? 0 : allStacks.length;
  const linkedProject = leafProject(entry);
  const projectLink = linkedProject !== null && filter === "all"
    ? workspaceKindRules(entry.kind).projectLink(org, linkedProject)
    : null;
  // Without a project page to continue on, the leaf's workspaces are paged inline.
  const shown = projectLink ? allStacks.slice(0, INLINE_STACK_LIMIT) : allStacks;
  const remaining = total - shown.length;

  return (
    <ul
      aria-label={`${capitalize(noun)}s in ${label}`}
      className="divide-y divide-border/40 border-t border-border/40 bg-muted/30"
    >
      {shown.map((row) => (
        <li key={row.id}>
          <InlineStackRow row={row} depth={depth} actionPrefix={`Open ${noun}`} />
        </li>
      ))}
      {projectLink && remaining > 0 && (
        <li>
          <Button
            render={projectLink}
            aria-label={`View all ${total} ${noun}s in ${label}`}
            style={depthStyle(depth)}
            className={cn(
              "flex items-center gap-1 py-1.5 pr-3 text-xs font-medium text-primary hover:bg-accent/55 hover:underline focus-visible:-outline-offset-2",
              indentClass,
              focusRing,
            )}
          >
            View all {total} {noun}s
            <ArrowUpRight size={13} aria-hidden="true" />
          </Button>
        </li>
      )}
      {!projectLink && result && total > result.pageSize && (
        <li style={depthStyle(depth)} className={cn("py-1.5 pr-3", indentClass)}>
          <SdkPagination
            label={`${capitalize(noun)} pages of ${label}`}
            jumpLabel={`Jump to ${noun} page of ${label}`}
            noun={`${noun}s`}
            totalItems={total}
            page={result.page}
            pageCount={Math.ceil(total / result.pageSize)}
            pageSize={result.pageSize}
            onPageChange={setPage}
          />
        </li>
      )}
    </ul>
  );
}

type StackDotStatus = "running" | "failed" | "succeeded" | "idle";

function inlineStackStatus(row: Workspace): StackDotStatus {
  const running = row.lock !== null || row.lastUpdate?.status === "in-progress";
  if (running) return "running";
  const isApplied = row.lastUpdate?.version !== null;
  const failed =
    typeof row.failed === "boolean"
      ? row.failed
      : isApplied && row.lastUpdate?.status === "failed";
  if (failed) return "failed";
  if (isApplied && row.lastUpdate?.status === "succeeded") return "succeeded";
  return "idle";
}

const dotClass: Record<StackDotStatus, string> = {
  running: "bg-info animate-pulse",
  failed: "bg-destructive",
  succeeded: "bg-success",
  idle: "bg-muted-foreground/40",
};

function InlineStackRow({
  row,
  depth,
  labelPrefix,
  actionPrefix,
}: {
  row: Workspace;
  depth: number;
  labelPrefix?: string;
  actionPrefix: string;
}) {
  const status = inlineStackStatus(row);

  return (
    <Button
      aria-label={`${actionPrefix} ${row.org}/${row.project}/${row.stack}`}
      render={workspaceKindRules(row.kind).stackLink(row.org, row.project, row.stack)}
      style={depthStyle(depth)}
      className={cn(
        "flex items-center justify-between gap-2 py-1.5 pr-3 text-xs transition-colors hover:bg-accent/55 focus-visible:-outline-offset-2 sm:pr-4",
        indentClass,
        focusRing,
      )}
    >
      <span className="flex min-w-0 items-center gap-2">
        <span aria-hidden="true" title={status} className={cn("size-2 shrink-0 rounded-full", dotClass[status])} />
        <span className="sr-only">Status: {status}.</span>
        <span className="truncate font-medium text-foreground">
          {labelPrefix && <span className="font-normal text-muted-foreground">{labelPrefix}</span>}
          {row.stack}
        </span>
        {(status === "running" || status === "failed") && (
          <SdkToneBadge tone={status === "running" ? "info" : "destructive"} className="px-1.5 py-0 text-[10px]">
            {status}
          </SdkToneBadge>
        )}
        <DriftBadge drift={row.drift} compact />
        {row.lastUpdate && (
          <span className="hidden items-center gap-1 text-muted-foreground sm:inline-flex">
            <span>{row.lastUpdate.kind}</span>
            {row.lastUpdate.version !== null && <span className="font-mono">v{row.lastUpdate.version}</span>}
          </span>
        )}
      </span>

      <span className="flex shrink-0 items-center gap-3 text-muted-foreground">
        {row.lastUpdate && <SdkTimestamp value={row.lastUpdate.startedAt} className="hidden sm:inline" />}
        <span className="text-right font-mono tabular-nums sm:w-20">
          {row.resourceCount === null ? <span title="State is encrypted">encrypted</span> : `${row.resourceCount} res`}
        </span>
      </span>
    </Button>
  );
}

function RecentUpdatesRail({
  data,
  isLoading,
  error,
  onRetry,
  filter,
  onFilterChange,
  includePreviews,
  onIncludePreviewsChange,
  showOrgPrefix,
}: {
  data: { running: RecentUpdateRow[]; recent: RecentUpdateRow[] } | undefined;
  isLoading: boolean;
  error: unknown;
  onRetry: () => void;
  filter: RunStatusFilter;
  onFilterChange: (next: RunStatusFilter) => void;
  includePreviews: boolean;
  onIncludePreviewsChange: (next: boolean) => void;
  showOrgPrefix: boolean;
}) {
  const running = data?.running ?? [];
  const recent = data?.recent ?? [];

  return (
    <div className="overflow-hidden rounded-xl border bg-card">
      <div className="flex flex-col gap-2 border-b bg-muted/30 px-3 py-2.5 sm:px-4">
        <div className="flex flex-wrap items-center justify-between gap-2">
          <h2 className="text-sm font-semibold tracking-tight">Recent updates</h2>
          <SdkSegmentedTabs
            label="Recent updates filter"
            value={filter}
            onValueChange={onFilterChange}
            options={[
              { value: "all", label: "All" },
              { value: "running", label: "Running" },
              { value: "failed", label: "Failed" },
            ]}
            itemClassName="relative z-1 inline-flex h-6 items-center rounded-md px-2 text-[11px] font-medium transition-colors cursor-pointer select-none text-muted-foreground hover:text-foreground data-checked:text-foreground focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring"
          />
        </div>
        <SdkSwitch
          label="Include previews"
          checked={includePreviews}
          onCheckedChange={onIncludePreviewsChange}
        />
      </div>

      {isLoading ? (
        <div aria-busy="true" aria-label="Loading recent updates" className="divide-y divide-border/60">
          {["a", "b", "c", "d", "e", "f"].map((key) => (
            <div key={key} className="flex flex-col gap-1.5 px-3 py-2.5 sm:px-4">
              <SdkSkeleton className="h-4 w-44" />
              <SdkSkeleton className="h-3.5 w-32" />
            </div>
          ))}
        </div>
      ) : error ? (
        <div className="p-3">
          <SdkLoadError
            title="Could not load updates"
            error={error}
            retryLabel="Retry recent updates"
            onRetry={onRetry}
          />
        </div>
      ) : running.length === 0 && recent.length === 0 ? (
        <p className="px-4 py-8 text-center text-xs text-muted-foreground">
          {filter === "running"
            ? "No updates running right now."
            : filter === "failed"
              ? "No recent failed updates."
              : includePreviews
                ? "No recent updates yet."
                : "No recent applied updates. Turn on Include previews to show dry runs."}
        </p>
      ) : (
        <div>
          {running.length > 0 && (
            <section aria-label="Running now" className="border-b border-info/25 bg-info/8">
              <h3 className="flex items-center gap-1.5 px-3 pt-2 pb-1 text-[10px] font-semibold tracking-wider text-info uppercase sm:px-4">
                <span className="size-1.5 rounded-full bg-info animate-pulse" aria-hidden="true" />
                Running now · {running.length}
              </h3>
              <ul className="divide-y divide-info/15">
                {running.map((item) => (
                  <li key={item.id}>
                    <RecentUpdateItemRow item={item} showOrgPrefix={showOrgPrefix} />
                  </li>
                ))}
              </ul>
            </section>
          )}

          {recent.length > 0 && (
            <ul aria-label="Recent runs" className="divide-y divide-border/60">
              {recent.map((item) => (
                <li key={item.id}>
                  <RecentUpdateItemRow item={item} showOrgPrefix={showOrgPrefix} />
                </li>
              ))}
            </ul>
          )}
        </div>
      )}
    </div>
  );
}

function recentRunName(item: RecentUpdateRow) {
  const run = item.version !== null && !item.dryRun ? `${item.kind} v${item.version}` : `${item.kind} ${item.id.slice(0, 8)}`;
  return `${run} of ${item.org}/${item.project}/${item.stack}`;
}

function RecentUpdateItemRow({
  item,
  showOrgPrefix,
}: {
  item: RecentUpdateRow;
  showOrgPrefix: boolean;
}) {
  const isRunning = item.status === "in-progress";
  const isFailed = item.status === "failed";
  const isSucceeded = item.status === "succeeded";
  const statusLabel = isRunning ? "running" : item.status;
  const actorLabel = item.actor?.displayName ?? item.actor?.email ?? item.actor?.fallback ?? null;
  const counts = summarizeChanges(item.summary);

  const link = workspaceKindRules(item.workspaceKind).runLink(item.org, item.project, item.stack, {
    id: item.id,
    version: item.dryRun ? null : item.version,
  });

  const prUrl = item.githubRepository && item.prNumber && Number.isSafeInteger(item.prNumber)
    ? `https://github.com/${item.githubRepository}/pull/${item.prNumber}`
    : null;

  return (
    <div className="flex items-center">
      <Button
        aria-label={`Open ${recentRunName(item)}`}
        render={link}
        className={cn(
          "flex min-w-0 flex-1 flex-col gap-1 px-3 py-2 transition-colors hover:bg-accent/50 focus-visible:-outline-offset-2 sm:px-4",
          focusRing,
        )}
      >
        <span className="flex items-center justify-between gap-2">
          <span className="flex min-w-0 items-center gap-2 text-xs">
            <span
              aria-hidden="true"
              title={statusLabel}
              className={cn(
                "size-2 shrink-0 rounded-full",
                isRunning
                  ? "bg-info animate-pulse"
                  : isFailed
                    ? "bg-destructive"
                    : isSucceeded
                      ? "bg-success"
                      : "bg-muted-foreground/50",
              )}
            />
            <span className="sr-only">Status: {statusLabel}.</span>
            <span className="truncate font-medium text-foreground">
              {showOrgPrefix && <span className="font-normal text-muted-foreground">{item.org} / </span>}
              <span className="font-normal text-muted-foreground">{item.project} / </span>
              {item.stack}
            </span>
          </span>
          <SdkTimestamp value={item.startedAt} className="shrink-0 text-[11px]" />
        </span>

        <span className="flex flex-wrap items-center gap-1.5 pl-4 text-[11px] text-muted-foreground">
          <SdkToneBadge tone="secondary" className="font-mono">{item.kind}</SdkToneBadge>
          {(isFailed || item.status === "cancelled") && (
            <SdkToneBadge tone={isFailed ? "destructive" : "muted"}>{statusLabel}</SdkToneBadge>
          )}
          {item.version !== null && <span className="font-mono">v{item.version}</span>}
          {item.prNumber !== null && !prUrl && (
            <SdkToneBadge tone="outline" className="font-mono">PR #{item.prNumber}</SdkToneBadge>
          )}
          {counts && changeTotal(counts) > 0 && (
            <span className="inline-flex items-center gap-1 font-mono">
              {counts.created > 0 && <span className="text-success">+{counts.created}</span>}
              {counts.updated > 0 && <span className="text-warning">~{counts.updated}</span>}
              {counts.replaced > 0 && (
                <span className="text-replace">
                  ±{counts.replaced}
                  <span className="sr-only"> replaced</span>
                </span>
              )}
              {counts.deleted > 0 && <span className="text-destructive">-{counts.deleted}</span>}
              {counts.moved > 0 && (
                <span className="text-muted-foreground">
                  →{counts.moved}
                  <span className="sr-only"> moved</span>
                </span>
              )}
              {counts.imported > 0 && (
                <span className="font-sans text-muted-foreground">{counts.imported} imported</span>
              )}
              {counts.forgotten > 0 && (
                <span className="font-sans text-muted-foreground">{counts.forgotten} forgotten</span>
              )}
              {counts.outputs > 0 && (
                <span className="font-sans text-warning">
                  {counts.outputs} {counts.outputs === 1 ? "output" : "outputs"} changed
                </span>
              )}
            </span>
          )}
          {actorLabel && <span className="min-w-0 truncate">· {actorLabel}</span>}
        </span>
      </Button>
      {prUrl && (
        <Button
          render={<a href={prUrl} target="_blank" rel="noreferrer" />}
          aria-label={`Open PR #${item.prNumber} in ${item.githubRepository} for ${recentRunName(item)}`}
          className={cn(
            "mr-3 inline-flex min-h-7 shrink-0 items-center gap-1 rounded-sm text-xs font-medium text-primary hover:underline",
            focusRing,
          )}
        >
          PR #{item.prNumber}
          <ArrowUpRight size={12} aria-hidden="true" />
        </Button>
      )}
    </div>
  );
}

function ExplorerTreeSkeleton() {
  return (
    <div aria-busy="true" aria-label="Loading projects" className="divide-y overflow-hidden rounded-xl border bg-card">
      {["a", "b", "c", "d"].map((key) => (
        <div key={key} className="flex flex-col gap-2 p-3 sm:px-4">
          <SdkSkeleton className="h-5 w-52 max-w-full" />
          <div className="flex flex-col gap-1.5 pl-5">
            <SdkSkeleton className="h-4 w-64 max-w-full" />
            <SdkSkeleton className="h-4 w-56 max-w-full" />
          </div>
        </div>
      ))}
    </div>
  );
}
