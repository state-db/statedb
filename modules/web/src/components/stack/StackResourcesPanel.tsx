import { Button } from "@ui-sdk/react/button";
import { Resizable, ResizableHandle, ResizablePanel } from "@ui-sdk/react/resizable";
import {
  createTreeController,
  Tree,
  TreeGroup,
  TreeItem,
  TreeItemIndicator,
  TreeItemLabel,
  type TreeItemData,
} from "@ui-sdk/react/tree";
import { ChevronRight, ChevronsDownUp, ChevronsUpDown, List, Network, Package, PanelRight, X } from "lucide-react";
import { useEffect, useMemo, useRef, useState } from "react";

import { EmptyState } from "@/components/console/EmptyState";
import { SdkOptionSelect, SdkPagination, SdkSearchField, SdkSegmentedTabs } from "@/components/sdk/controls";
import { sdkButtonClass, sdkSegmentedClass } from "@/components/sdk/styles";
import { StackDriftSection } from "@/components/stack/StackDriftSection";
import { PendingDeleteBadge, ResourceInspector } from "@/components/stack/ResourceInspector";
import {
  buildResourceRows,
  buildResourceTree,
  buildTreeData,
  computeDependentsMap,
  computeProviderBreakdown,
  filterResourceRows,
  indexResourcesByUrn,
  pageResources,
  RESOURCE_PAGE_SIZE,
  resourceIdentities,
  resourceName,
  resourceType,
  sortResources,
  type ResourceIdentity,
  type ResourceKindFilter,
  type ResourceSortKey,
  type ViewMode,
} from "@/components/stack/stack-model";
import { capitalize, PULUMI_WORKSPACE, type WorkspaceKindRules } from "@/components/stack/workspace-kind";
import type { PulumiResource, StackDetail } from "@/lib/api";
import { resourceLabelMap } from "@/lib/utils";

const sortOptions: { value: ResourceSortKey; label: string }[] = [
  { value: "name", label: "Name" },
  { value: "type", label: "Type" },
  { value: "kind", label: "Kind" },
  { value: "provider", label: "Provider" },
  { value: "modified", label: "Recently modified" },
  { value: "created", label: "Recently created" },
];

const kindOptions: { value: ResourceKindFilter; label: string }[] = [
  { value: "all", label: "All kinds" },
  { value: "custom", label: "Custom resources" },
  { value: "component", label: "Components" },
];

const RESOURCE_VIEW_STORAGE_KEY = "statedb.resources.view";

function loadInitialResourceView(): ViewMode {
  if (typeof window === "undefined") return "flat";
  try {
    return window.localStorage.getItem(RESOURCE_VIEW_STORAGE_KEY) === "tree" ? "tree" : "flat";
  } catch {
    return "flat";
  }
}

export function StackResourcesPanel({
  resources,
  workspaceKind = PULUMI_WORKSPACE,
  stateUnreadable = false,
  driftDetail,
}: {
  resources: PulumiResource[];
  driftDetail?: StackDetail;
  workspaceKind?: WorkspaceKindRules;
  /** The workspace has state that statedb cannot read, such as client-side encrypted state. */
  stateUnreadable?: boolean;
}) {
  const workspace = useRef<HTMLElement>(null);
  const [wide, setWide] = useState(false);
  const [query, setQuery] = useState("");
  const [provider, setProvider] = useState("all");
  const [kind, setKind] = useState<ResourceKindFilter>("all");
  const [sort, setSort] = useState<ResourceSortKey>("name");
  const [page, setPage] = useState(1);
  const [trail, setTrail] = useState<string[]>([]);
  const [view, setView] = useState<ViewMode>(loadInitialResourceView);

  const hasResources = resources.length > 0;
  useEffect(() => {
    const element = workspace.current;
    if (!hasResources || stateUnreadable || !element) return;
    const measure = () => {
      if (element.clientWidth > 0) setWide(element.clientWidth >= 780);
    };
    measure();
    const observer = new ResizeObserver(measure);
    observer.observe(element);
    return () => observer.disconnect();
  }, [hasResources, stateUnreadable]);

  const selectedKey = trail[trail.length - 1] ?? null;
  const identities = useMemo(() => resourceIdentities(resources), [resources]);
  const resourcesByKey = useMemo(
    () => new Map(resources.map((resource) => [identities.get(resource)!.key, resource])),
    [resources, identities],
  );
  const resourcesByUrn = useMemo(() => indexResourcesByUrn(resources), [resources]);
  const resourceLabels = useMemo(
    () =>
      resourceLabelMap(
        resources.map((resource) => {
          const identity = identities.get(resource)!;
          return {
            urn: identity.key,
            name: identity.name,
            type: resourceType(resource),
          };
        }),
      ),
    [resources, identities],
  );
  const dependentsByUrn = useMemo(() => computeDependentsMap(resources), [resources]);
  const rows = useMemo(() => buildResourceRows(resources), [resources]);
  const providers = useMemo(() => computeProviderBreakdown(resources), [resources]);
  const providerFilter = providers.some((item) => item.provider === provider) ? provider : "all";
  const filtered = useMemo(() => filterResourceRows(rows, query, { provider: providerFilter, kind }), [rows, query, providerFilter, kind]);
  const filterActive = Boolean(query.trim()) || providerFilter !== "all" || kind !== "all";
  const sorted = useMemo(
    () => view === "flat" ? sortResources(filtered, sort, sort === "created" || sort === "modified" ? "desc" : "asc") : filtered,
    [filtered, sort, view],
  );
  const visible = pageResources(sorted, page, RESOURCE_PAGE_SIZE);
  const selected = selectedKey ? resourcesByKey.get(selectedKey) : undefined;
  const previous = resourcesByKey.get(trail[trail.length - 2] ?? "");
  const hasResourceKinds = resources.some((resource) => resource.custom === false)
    && resources.some((resource) => resource.custom !== false);

  const driftSection = driftDetail?.drift && (
    <StackDriftSection
      detail={driftDetail}
      drift={driftDetail.drift}
      canInspect={(urn) => !stateUnreadable && resourcesByUrn.has(urn)}
      onInspect={(urn) => {
        const target = resourcesByUrn.get(urn);
        if (!target) return;
        setTrail([identities.get(target)!.key]);
        if (wide) workspace.current?.scrollIntoView?.({ block: "nearest" });
      }}
    />
  );

  // Unreadable state still lists the workspace entry its CLI reports, which is no resource.
  if (stateUnreadable) {
    return (
      <>
        {driftSection}
        <EmptyState icon={Package} title="State is encrypted" description="The state is encrypted, so state-db cannot list its resources." />
      </>
    );
  }
  if (!hasResources) {
    return (
      <>
        {driftSection}
        <EmptyState icon={Package} title="No resources" description={workspaceKind.emptyResourcesHint} />
      </>
    );
  }
  const countOf = (items: PulumiResource[]) => workspaceKind.countResources(items);
  const total = countOf(resources);

  function clearFilters() {
    setQuery("");
    setProvider("all");
    setKind("all");
    setPage(1);
  }

  const list = (
    <div className="flex min-w-0 flex-col">
      <div className="flex flex-wrap items-center justify-between gap-2 border-b bg-muted/30 px-3 py-2 sm:px-4">
        <span role="status" className="text-xs font-medium text-muted-foreground">
          {filterActive
            ? `${countOf(filtered).toLocaleString()} of ${total.toLocaleString()} resources`
            : `${total.toLocaleString()} ${total === 1 ? "resource" : "resources"}`}
        </span>
        {view === "flat" && (
          <SdkOptionSelect label="Sort resources" value={sort} options={sortOptions} onValueChange={(value) => { setSort(value); setPage(1); }} />
        )}
      </div>
      <div className={wide ? "scroll-thin min-h-0 max-h-[min(42rem,65dvh)] overflow-y-auto" : undefined}>
        {visible.total === 0 ? (
          <EmptyState title="No resources match" description="Try a different name, type, or filter." action={
            <Button onClick={clearFilters} className={sdkButtonClass("outline")}>Reset resource filters</Button>
          } />
        ) : view === "tree" ? (
          <ResourceHierarchy
            key={JSON.stringify([query.trim(), providerFilter, kind, visible.page])}
            resources={filterActive ? visible.rows : filtered}
            allResources={resources}
            resourcesByKey={resourcesByKey}
            identities={identities}
            includeAncestors={filterActive}
            selectedKey={selectedKey}
            onSelect={(key) => setTrail([key])}
          />
        ) : (
          <ul aria-label="Resource inventory" className="divide-y divide-border">
            {visible.rows.map((resource) => {
              const identity = identities.get(resource)!;
              const key = identity.key;
              const label = resourceLabels.get(key) ?? `${identity.name} (${resourceType(resource)})`;
              return (
                <li key={key}>
                  <Button
                    aria-label={`Inspect ${label}`}
                    aria-current={key === selectedKey || undefined}
                    onClick={() => setTrail([key])}
                    className="group flex w-full min-w-0 cursor-pointer items-center gap-3 border-l-2 border-transparent px-3 py-2.5 text-left hover:bg-accent/55 focus-visible:-outline-offset-2 focus-visible:outline-2 focus-visible:outline-ring aria-[current=true]:border-primary aria-[current=true]:bg-primary/9 sm:px-4"
                  >
                    <ResourceIcon resource={resource} />
                    <span className="min-w-0 flex-1">
                      <span className="block truncate text-sm font-semibold" title={resourceName(resource)}>{resourceName(resource)}</span>
                      <span className="block truncate font-mono text-xs text-muted-foreground" title={resourceType(resource)}>{resourceType(resource)}</span>
                    </span>
                    <PendingDeleteBadge resource={resource} />
                    <ChevronRight size={15} className="shrink-0 text-muted-foreground group-aria-[current=true]:text-primary" aria-hidden="true" />
                  </Button>
                </li>
              );
            })}
          </ul>
        )}
      </div>
      {(view === "flat" || filterActive) && visible.pageCount > 1 && (
        <div className="border-t px-3 py-2 sm:px-4">
          <SdkPagination
            label="Resource pages"
            jumpLabel="Jump to resource page"
            noun="resources"
            totalItems={visible.total}
            page={visible.page}
            pageCount={visible.pageCount}
            pageSize={visible.pageSize}
            onPageChange={setPage}
          />
        </div>
      )}
    </div>
  );

  const inspector = selected && (
    <ResourceInspector
      resource={selected}
      identities={identities}
      resourcesByUrn={resourcesByUrn}
      resourceLabels={resourceLabels}
      dependents={dependentsByUrn.get(selected.urn) ?? []}
      previous={previous}
      mode={wide ? "pane" : "drawer"}
      onNavigate={(target) => {
        const key = identities.get(target)!.key;
        setTrail((current) => current[current.length - 1] === key ? current : [...current, key]);
      }}
      onBack={() => setTrail((current) => current.slice(0, -1))}
      onClose={() => setTrail([])}
    />
  );

  return (
    <>
      {driftSection}
      <section ref={workspace} aria-label={`${capitalize(workspaceKind.noun)} resources`} className="rounded-xl border bg-card">
        <div className="flex flex-wrap items-center gap-2 border-b px-3 py-3 sm:px-4">
          <SdkSearchField
            label="Filter resources"
            clearLabel="Clear resource search"
            placeholder="Find a resource…"
            value={query}
            onValueChange={(value) => { setQuery(value); setPage(1); }}
            className="w-full min-w-40 sm:w-64"
          />
          {providers.length > 1 && (
            <SdkOptionSelect
              label="Filter by provider"
              value={providerFilter}
              options={[
                { value: "all", label: "All providers" },
                ...providers.map(({ provider, count }) => ({ value: provider, label: `${provider} (${count})` })),
              ]}
              onValueChange={(value) => { setProvider(value); setPage(1); }}
            />
          )}
          {hasResourceKinds && (
            <SdkOptionSelect
              label="Filter by resource kind"
              value={kind}
              options={kindOptions}
              onValueChange={(value) => { setKind(value); setPage(1); }}
            />
          )}
          {filterActive && (
            <Button onClick={clearFilters} className={sdkButtonClass("ghost", "icon")} aria-label="Clear all resource filters">
              <X size={14} aria-hidden="true" />
            </Button>
          )}
          <SdkSegmentedTabs
            label="Resource view"
            value={view}
            onValueChange={(value: ViewMode) => {
              setView(value);
              setPage(1);
              try {
                window.localStorage.setItem(RESOURCE_VIEW_STORAGE_KEY, value);
              } catch {
                // Storage can be blocked in private browsing.
              }
            }}
            options={[
              { value: "flat", label: <><List size={14} aria-hidden="true" /> List</> },
              { value: "tree", label: <><Network size={14} aria-hidden="true" /> Tree</> },
            ]}
            className={`${sdkSegmentedClass} ml-auto`}
          />
        </div>

        {wide ? (
          <Resizable aria-label="Resource workspace" className="min-h-[27rem]" step={5}>
            <ResizablePanel id="resource-list" defaultSize={42} minSize={30} className="min-w-0">
              {list}
            </ResizablePanel>
            <ResizableHandle
              aria-label="Resize resource inspector"
              className="relative z-10 w-px shrink-0 cursor-col-resize touch-none bg-border after:absolute after:inset-y-0 after:-inset-x-1.5 hover:bg-primary focus-visible:bg-primary focus-visible:outline-2 focus-visible:outline-ring"
            />
            <ResizablePanel id="resource-inspector" minSize={38} className="min-w-0 bg-background/35">
              {inspector ?? (
                <div className="grid min-h-[27rem] place-items-center p-6">
                  <div className="text-center">
                    <span className="mx-auto mb-3 grid size-10 place-items-center rounded-lg bg-muted/80 text-muted-foreground">
                      <PanelRight size={19} aria-hidden="true" />
                    </span>
                    <p className="text-sm font-semibold">Select a resource</p>
                    <p className="mt-1 text-xs text-muted-foreground">Inspect its recorded state and dependencies.</p>
                  </div>
                </div>
              )}
            </ResizablePanel>
          </Resizable>
        ) : <>{list}{inspector}</>}
      </section>
    </>
  );
}

function ResourceIcon({ resource }: { resource: PulumiResource }) {
  const Icon = resource.custom === false ? Network : Package;
  return (
    <span className="grid size-7 shrink-0 place-items-center rounded-md bg-muted/75 text-muted-foreground">
      <Icon size={14} aria-hidden="true" />
    </span>
  );
}

function ResourceHierarchy({
  resources,
  allResources,
  resourcesByKey,
  identities,
  includeAncestors,
  selectedKey,
  onSelect,
}: {
  resources: PulumiResource[];
  allResources: PulumiResource[];
  resourcesByKey: Map<string, PulumiResource>;
  identities: Map<PulumiResource, ResourceIdentity>;
  includeAncestors: boolean;
  selectedKey: string | null;
  onSelect: (key: string) => void;
}) {
  const [controller] = useState(() => createTreeController());
  const hierarchy = useMemo(
    () => buildTreeData(buildResourceTree(resources, allResources, { includeAncestors })),
    [resources, allResources, includeAncestors],
  );

  return (
    <>
      {hierarchy.branchValues.length > 0 && (
        <div className="flex flex-wrap justify-end gap-1 border-b px-2 py-1">
          <Button onClick={() => controller.expandAll()} className={sdkButtonClass("ghost", "xs")}>
            <ChevronsUpDown size={14} aria-hidden="true" /> Expand all
          </Button>
          <Button onClick={() => controller.collapseAll()} className={sdkButtonClass("ghost", "xs")}>
            <ChevronsDownUp size={14} aria-hidden="true" /> Collapse all
          </Button>
        </div>
      )}
      <Tree
        aria-label="Resource hierarchy"
        items={hierarchy.items}
        defaultExpanded={hierarchy.defaultExpanded}
        value={selectedKey}
        onValueChange={(key) => { if (typeof key === "string") onSelect(key); }}
        onAction={onSelect}
        activation="manual"
        expandOnPress={false}
        controller={controller}
        className="p-1.5"
      >
        <HierarchyNodes items={hierarchy.items} resourcesByKey={resourcesByKey} identities={identities} />
      </Tree>
    </>
  );
}

function HierarchyNodes({
  items,
  resourcesByKey,
  identities,
}: {
  items: TreeItemData[];
  resourcesByKey: Map<string, PulumiResource>;
  identities: Map<PulumiResource, ResourceIdentity>;
}) {
  return items.map((item) => {
    const resource = resourcesByKey.get(item.value);
    const pending = resource?.delete === true;
    const branch = Boolean(item.children?.length);
    return (
      <TreeItem key={item.value} value={item.value} label={item.label} className="group/tree outline-none">
        <TreeItemLabel className="flex min-w-0 cursor-pointer items-center gap-1.5 rounded-md py-1.5 pr-2 pl-[calc(0.25rem+(min(var(--tree-level,1),7)-1)*0.8rem)] hover:bg-accent/55 group-focus-visible/tree:outline-2 group-focus-visible/tree:-outline-offset-2 group-focus-visible/tree:outline-ring data-selected:bg-primary/12">
          {branch ? (
            <TreeItemIndicator className="grid size-5 shrink-0 place-items-center rounded transition-transform hover:bg-accent data-expanded:rotate-90">
              <ChevronRight size={14} aria-hidden="true" />
            </TreeItemIndicator>
          ) : <span className="w-5 shrink-0" aria-hidden="true" />}
          {resource && <ResourceIcon resource={resource} />}
          {pending && <span className="sr-only">{item.label}</span>}
          <span className="min-w-0" aria-hidden={pending || undefined}>
            <span className="block truncate text-sm font-medium">{resource ? resourceName(resource) : item.label}</span>
            {resource && <span className="block truncate font-mono text-xs text-muted-foreground" title={resourceType(resource)}>{resourceType(resource)}</span>}
          </span>
          {pending && <span aria-hidden="true"><PendingDeleteBadge resource={resource} /></span>}
        </TreeItemLabel>
        {branch && item.children && (
          <TreeGroup><HierarchyNodes items={item.children} resourcesByKey={resourcesByKey} identities={identities} /></TreeGroup>
        )}
      </TreeItem>
    );
  });
}
