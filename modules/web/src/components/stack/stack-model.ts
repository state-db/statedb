import type { TreeItemData } from "@ui-sdk/react/tree";

import { isPulumiSecret } from "@/lib/pulumi-secrets";
import type { PulumiResource, PulumiValue, WorkspaceLastUpdate } from "@/lib/api";

export type StackTab = "resources" | "outputs" | "activity" | "history" | "settings";
export type ViewMode = "flat" | "tree";
export type ResourceKindFilter = "all" | "custom" | "component";
export type ResourceSortKey = "type" | "name" | "provider" | "kind" | "created" | "modified";
export type SortDir = "asc" | "desc";

export function saveJson(json: string, filename: string) {
  const url = URL.createObjectURL(new Blob([json], { type: "application/json" }));
  const link = document.createElement("a");
  link.href = url;
  link.download = filename;
  link.click();
  setTimeout(() => URL.revokeObjectURL(url), 0);
}

export const RESOURCE_PAGE_SIZE = 50;
export const TREE_EXPAND_ALL_LIMIT = 200;
const RESOURCE_COLLATOR = new Intl.Collator();
const TREE_INDENT_REM = 1;
const TREE_MAX_INDENT_REM = 7;
const TREE_AUTO_EXPAND_FROM_DEPTH = 5;

export interface ResourcePage {
  page: number;
  pageCount: number;
  pageSize: number;
  total: number;
  start: number;
  end: number;
  rows: PulumiResource[];
}

export interface ResourceListRow {
  resource: PulumiResource;
  type: string;
  name: string;
  provider: string;
  kind: "custom" | "component";
  searchText: string;
}

export interface ResourceIdentity {
  key: string;
  name: string;
}

export interface ResourceTreeModel {
  identities: Map<PulumiResource, ResourceIdentity>;
  roots: PulumiResource[];
  children: Map<string, PulumiResource[]>;
  childCounts: Map<string, number>;
  autoExpanded: Set<string>;
}

export interface ProviderCount {
  provider: string;
  count: number;
}

export function resourceName(resource: PulumiResource): string {
  const parts = resource.urn.split("::");
  return parts[parts.length - 1] ?? resource.urn;
}

// Pulumi lets a URN repeat only when all but at most one of its entries has `delete: true`.
export function resourceIdentities(resources: PulumiResource[]): Map<PulumiResource, ResourceIdentity> {
  const byUrn = new Map<string, PulumiResource[]>();
  for (const resource of resources) {
    byUrn.set(resource.urn, [...(byUrn.get(resource.urn) ?? []), resource]);
  }
  const identities = new Map<PulumiResource, ResourceIdentity>();
  for (const [urn, entries] of byUrn) {
    const pending = entries.filter((resource) => resource.delete);
    entries.forEach((resource, index) => {
      const ordinal = pending.length > 1 ? ` ${pending.indexOf(resource) + 1}` : "";
      identities.set(resource, {
        key: index === 0 ? urn : JSON.stringify([urn, index]),
        name: resource.delete ? `pending-delete copy${ordinal} of ${resourceName(resource)}` : resourceName(resource),
      });
    });
  }
  return identities;
}

export function indexResourcesByUrn(resources: PulumiResource[]): Map<string, PulumiResource> {
  const byUrn = new Map<string, PulumiResource>();
  for (const resource of resources) {
    const existing = byUrn.get(resource.urn);
    if (!existing || (existing.delete && !resource.delete)) {
      byUrn.set(resource.urn, resource);
    }
  }
  return byUrn;
}

export function resourceType(resource: PulumiResource): string {
  const parts = resource.urn.split("::");
  return resource.type ?? parts[parts.length - 2] ?? "unknown";
}

export function resourceProvider(resource: PulumiResource): string {
  return resourceType(resource).split(":")[0] || "-";
}

export function providerUrn(provider: string): string {
  return provider.replace(/::[^:]+$/, "");
}

export function buildResourceRows(resources: PulumiResource[]): ResourceListRow[] {
  return resources
    .map((resource) => {
      const type = resourceType(resource);
      const name = resourceName(resource);
      const provider = resourceProvider(resource);
      const kind: "custom" | "component" = resource.custom === false ? "component" : "custom";
      return {
        resource,
        type,
        name,
        provider,
        kind,
        searchText: `${type} ${name} ${resource.urn}`.toLowerCase(),
      };
    })
    .sort(
      (a, b) =>
        RESOURCE_COLLATOR.compare(a.type, b.type) || RESOURCE_COLLATOR.compare(a.name, b.name),
    );
}

export function filterResourceRows(
  rows: ResourceListRow[],
  filter: string,
  options: { provider?: string; kind?: ResourceKindFilter } = {},
): PulumiResource[] {
  const needle = filter.trim().toLowerCase();
  const provider = options.provider && options.provider !== "all" ? options.provider : null;
  const kind = options.kind && options.kind !== "all" ? options.kind : null;

  return rows
    .filter((row) => {
      if (provider && row.provider !== provider) return false;
      if (kind && row.kind !== kind) return false;
      if (needle && !row.searchText.includes(needle)) return false;
      return true;
    })
    .map((row) => row.resource);
}

export function filterAndSortResources(resources: PulumiResource[], filter: string): PulumiResource[] {
  return filterResourceRows(buildResourceRows(resources), filter);
}

export function sortResources(
  resources: PulumiResource[],
  sortKey: ResourceSortKey,
  sortDir: SortDir,
): PulumiResource[] {
  const direction = sortDir === "asc" ? 1 : -1;
  return [...resources].sort((a, b) => {
    let cmp = 0;
    if (sortKey === "type") {
      cmp = RESOURCE_COLLATOR.compare(resourceType(a), resourceType(b));
    } else if (sortKey === "name") {
      cmp = RESOURCE_COLLATOR.compare(resourceName(a), resourceName(b));
    } else if (sortKey === "provider") {
      cmp = RESOURCE_COLLATOR.compare(resourceProvider(a), resourceProvider(b));
    } else if (sortKey === "kind") {
      const aKind = a.custom === false ? "component" : "custom";
      const bKind = b.custom === false ? "component" : "custom";
      cmp = RESOURCE_COLLATOR.compare(aKind, bKind);
    } else if (sortKey === "created") {
      cmp = (a.created ?? "").localeCompare(b.created ?? "");
    } else if (sortKey === "modified") {
      cmp = (a.modified ?? "").localeCompare(b.modified ?? "");
    }
    if (cmp !== 0) return cmp * direction;
    return (
      RESOURCE_COLLATOR.compare(resourceType(a), resourceType(b)) ||
      RESOURCE_COLLATOR.compare(resourceName(a), resourceName(b))
    );
  });
}

export function pageResources(
  resources: PulumiResource[],
  page: number,
  pageSize: number,
): ResourcePage {
  const total = resources.length;
  const pageCount = Math.max(1, Math.ceil(total / pageSize));
  const safePage = Math.min(Math.max(1, page), pageCount);
  const start = (safePage - 1) * pageSize;
  const end = Math.min(start + pageSize, total);
  return {
    page: safePage,
    pageCount,
    pageSize,
    total,
    start,
    end,
    rows: resources.slice(start, end),
  };
}

export function defaultTreeBranchOpen(
  depth: number,
  options: { expandAll?: boolean } = {},
): boolean {
  return options.expandAll === true || depth < 1 || depth >= TREE_AUTO_EXPAND_FROM_DEPTH;
}

export function resourceTreeIndentRem(depth: number): number {
  return Math.min(Math.max(0, depth), TREE_MAX_INDENT_REM) * TREE_INDENT_REM;
}

export function buildResourceTree(
  resources: PulumiResource[],
  allResources: PulumiResource[],
  options: { includeAncestors?: boolean } = {},
): ResourceTreeModel {
  const byUrn = indexResourcesByUrn(allResources);
  const included = new Set<PulumiResource>(resources);
  const autoExpanded = new Set<string>();

  if (options.includeAncestors) {
    for (const resource of resources) {
      const seen = new Set<string>([resource.urn]);
      let parent = resource.parent ? byUrn.get(resource.parent) : undefined;
      while (parent && !seen.has(parent.urn)) {
        included.add(parent);
        autoExpanded.add(parent.urn);
        seen.add(parent.urn);
        parent = parent.parent ? byUrn.get(parent.parent) : undefined;
      }
    }
  }

  const listed = new Set(allResources);
  const unlisted = resources.filter((resource) => !listed.has(resource));
  const ordered = [...allResources.filter((resource) => included.has(resource)), ...unlisted];
  const identities = resourceIdentities([...allResources, ...unlisted]);
  const visibleByUrn = indexResourcesByUrn(ordered);
  const children = new Map<string, PulumiResource[]>();

  for (const resource of ordered) {
    const parent = resource.parent ? visibleByUrn.get(resource.parent) : undefined;
    if (!parent) continue;
    const parentKey = identities.get(parent)!.key;
    const bucket = children.get(parentKey);
    if (bucket) {
      bucket.push(resource);
    } else {
      children.set(parentKey, [resource]);
    }
  }

  const childCounts = new Map<string, number>();
  for (const [parent, descendants] of children) {
    childCounts.set(parent, descendants.length);
  }

  return {
    identities,
    roots: ordered.filter((resource) => !resource.parent || !visibleByUrn.has(resource.parent)),
    children,
    childCounts,
    autoExpanded,
  };
}

export function buildTreeData(model: ResourceTreeModel): {
  items: TreeItemData[];
  defaultExpanded: string[];
  branchValues: string[];
} {
  const defaultExpanded: string[] = [];
  const branchValues: string[] = [];
  const totalCount =
    model.roots.length +
    Array.from(model.childCounts.values()).reduce((sum, count) => sum + count, 0);
  const expandAll = totalCount <= TREE_EXPAND_ALL_LIMIT;

  function toNode(resource: PulumiResource, depth: number): TreeItemData {
    const identity = model.identities.get(resource)!;
    const key = identity.key;
    const label = resource.delete ? identity.name : `${resourceName(resource)} ${resourceType(resource)}`;
    const kids = model.children.get(key) ?? [];
    if (kids.length > 0) {
      branchValues.push(key);
      if (model.autoExpanded.has(resource.urn) || defaultTreeBranchOpen(depth, { expandAll })) {
        defaultExpanded.push(key);
      }
      return {
        value: key,
        label,
        children: kids.map((child) => toNode(child, depth + 1)),
      };
    }
    return { value: key, label };
  }

  return {
    items: model.roots.map((root) => toNode(root, 0)),
    defaultExpanded,
    branchValues,
  };
}

export function computeProviderBreakdown(resources: PulumiResource[]): ProviderCount[] {
  const counts = new Map<string, number>();
  for (const resource of resources) {
    const provider = resourceProvider(resource);
    counts.set(provider, (counts.get(provider) ?? 0) + 1);
  }
  return Array.from(counts.entries())
    .map(([provider, count]) => ({ provider, count }))
    .sort((a, b) => b.count - a.count || RESOURCE_COLLATOR.compare(a.provider, b.provider));
}

export function computeDependentsMap(resources: PulumiResource[]): Map<string, PulumiResource[]> {
  const map = new Map<string, PulumiResource[]>();
  const add = (targetUrn: string, dependent: PulumiResource) => {
    const list = map.get(targetUrn);
    if (list) {
      if (!list.includes(dependent)) {
        list.push(dependent);
      }
    } else {
      map.set(targetUrn, [dependent]);
    }
  };

  for (const resource of resources) {
    if (resource.parent) add(resource.parent, resource);
    for (const dep of resource.dependencies ?? []) {
      add(dep, resource);
    }
  }
  return map;
}

const ROOT_RESOURCE_TYPES = new Set(["pulumi:pulumi:Stack", "tofu:workspace"]);

export function stackOutputs(resources: PulumiResource[]): Record<string, PulumiValue> {
  return resources.find((resource) => ROOT_RESOURCE_TYPES.has(resourceType(resource)))?.outputs ?? {};
}

export function serializeOutput(value: PulumiValue): string {
  return value !== null && typeof value === "object" ? JSON.stringify(value) : String(value);
}

export function containsSecret(value: unknown): boolean {
  if (isPulumiSecret(value)) return true;
  if (Array.isArray(value)) return value.some(containsSecret);
  if (value && typeof value === "object") return Object.values(value).some(containsSecret);
  return false;
}

export function maskSecrets(value: unknown): unknown {
  if (isPulumiSecret(value)) return "[secret]";
  if (Array.isArray(value)) return value.map(maskSecrets);
  if (value && typeof value === "object") {
    return Object.fromEntries(
      Object.entries(value).map(([key, child]) => [key, maskSecrets(child)]),
    );
  }
  return value;
}

export type PropertySource = "both" | "input" | "output";

export interface MergedPropertyRow {
  key: string;
  value: PulumiValue;
  source: PropertySource;
  differs: boolean;
  inputValue?: PulumiValue;
  outputValue?: PulumiValue;
}

const PROPERTY_PRIORITY = [
  "id",
  "arn",
  "name",
  "displayname",
  "hostname",
  "endpoint",
  "url",
  "domainname",
  "bucket",
  "region",
  "zone",
  "status",
  "state",
];

export function isInternalPropertyKey(key: string): boolean {
  return key.startsWith("__");
}

export function propertyPriorityRank(key: string): number {
  if (key.startsWith("__")) return PROPERTY_PRIORITY.length + 1;
  const rank = PROPERTY_PRIORITY.indexOf(key.toLowerCase());
  return rank === -1 ? PROPERTY_PRIORITY.length : rank;
}

// Providers often coerce passthrough primitives to strings (e.g. 2 -> "2"); compare structurally
// while treating same-string primitives as equivalent so real drifts stand out.
export function propertyValuesEquivalent(a: PulumiValue, b: PulumiValue): boolean {
  if (a === b) return true;
  if (Array.isArray(a) && Array.isArray(b)) {
    return (
      a.length === b.length &&
      a.every((value, index) => propertyValuesEquivalent(value, b[index]))
    );
  }
  if (Array.isArray(a) || Array.isArray(b)) return false;
  if (a !== null && b !== null && typeof a === "object" && typeof b === "object") {
    const aKeys = Object.keys(a);
    const bKeys = Object.keys(b);
    return (
      aKeys.length === bKeys.length &&
      aKeys.every(
        (key) =>
          Object.prototype.hasOwnProperty.call(b, key) &&
          propertyValuesEquivalent(a[key], b[key]),
      )
    );
  }
  if (a === null || b === null || typeof a === "object" || typeof b === "object") return false;
  return String(a) === String(b);
}

export function buildPropertyRows(
  inputs: Record<string, PulumiValue> | undefined,
  outputs: Record<string, PulumiValue> | undefined,
): MergedPropertyRow[] {
  const inputEntries = inputs ?? {};
  const outputEntries = outputs ?? {};
  const keys = new Set([...Object.keys(inputEntries), ...Object.keys(outputEntries)]);

  const rows = Array.from(keys).map((key): MergedPropertyRow => {
    const hasInput = Object.prototype.hasOwnProperty.call(inputEntries, key);
    const hasOutput = Object.prototype.hasOwnProperty.call(outputEntries, key);
    const inputValue = inputEntries[key];
    const outputValue = outputEntries[key];
    const source: PropertySource = hasInput && hasOutput ? "both" : hasOutput ? "output" : "input";
    return {
      key,
      value: hasOutput ? outputValue : inputValue,
      source,
      differs: source === "both" && !propertyValuesEquivalent(inputValue, outputValue),
      inputValue: hasInput ? inputValue : undefined,
      outputValue: hasOutput ? outputValue : undefined,
    };
  });

  return rows.sort((a, b) => {
    const rankDiff = propertyPriorityRank(a.key) - propertyPriorityRank(b.key);
    return rankDiff !== 0 ? rankDiff : RESOURCE_COLLATOR.compare(a.key, b.key);
  });
}

export function formatDuration(startedAt: string, endedAt: string | null): string {
  if (!endedAt) return "—";
  const seconds = Math.max(0, Math.round((Date.parse(endedAt) - Date.parse(startedAt)) / 1000));
  if (seconds < 60) return `${seconds}s`;
  const minutes = Math.floor(seconds / 60);
  return `${minutes}m ${seconds % 60}s`;
}

export function lastUpdateActorLabel(actor: NonNullable<WorkspaceLastUpdate["actor"]>): string {
  const label = actor.displayName ?? actor.email ?? actor.fallback;
  return actor.revoked ? `${label} (revoked)` : label;
}

export function lastRunLabel(update: WorkspaceLastUpdate): string {
  return update.version === null ? "Last run Preview" : `Last run v${update.version}`;
}

export function activeRunTitle(update: WorkspaceLastUpdate): string {
  return update.version === null
    ? "Preview in progress"
    : `Update v${update.version} in progress`;
}

export function activeRunActorLabel(update: WorkspaceLastUpdate): string | null {
  return update.actor ? lastUpdateActorLabel(update.actor) : null;
}

export function pluralize(noun: string, count: number): string {
  return count === 1 ? noun : `${noun}s`;
}

/** The `cloud` block that points Terraform or OpenTofu at this workspace. */
export function terraformCloudBlock(detail: { org: string; project: string; name: string }, host: string): string {
  const project = detail.project === "default" ? "" : `\n      project = "${detail.project}"`;
  return `terraform {
  cloud {
    hostname     = "${host}"
    organization = "${detail.org}"

    workspaces {
      name    = "${detail.name}"${project}
    }
  }
}`;
}

/**
 * Terraform and OpenTofu read a host's token from TF_TOKEN_ with dots as _ and dashes as __. A
 * host with a port has no variable form; its token goes in a CLI configuration credentials block.
 */
export function terraformTokenVariable(host: string): string | null {
  if (/:\d+$/.test(host)) return null;
  return `TF_TOKEN_${host.replace(/-/g, "__").replace(/\./g, "_")}`;
}

/** The CLI configuration block that stores a token for `host`. */
export function terraformCredentialsBlock(host: string): string {
  return `credentials "${host}" {
  token = "<API token>"
}`;
}
