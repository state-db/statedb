import { keepPreviousData, useQuery, type UseQueryResult } from "@tanstack/react-query";
import { Link } from "@tanstack/react-router";
import { Button } from "@ui-sdk/react/button";
import { Tabs, TabsIndicator, TabsList, TabsPanel, TabsTab } from "@ui-sdk/react/tabs";
import { useDeferredValue, useMemo, useRef, useState } from "react";

import {
  SdkDataTable,
  SdkLoadError,
  SdkOptionSelect,
  SdkSearchField,
  SdkSkeleton,
  SdkTimestamp,
  SdkToneBadge,
  type SdkColumn,
  type SelectOption,
} from "@/components/sdk/controls";
import { sdkButtonClass, sdkCardClass, sdkTabsIndicatorClass, sdkTabsTabClass } from "@/components/sdk/styles";
import {
  api,
  type AuditCredential,
  type AuditEvent,
  type AuditFilters,
  type CurrentUser,
  type DataAccessRow,
} from "@/lib/api";
import { cn } from "@/lib/utils";

const ALL = "*";
const ALL_ACTIONS = "all";
const ALL_CREDENTIALS = "all";
const EMPTY_EVENTS: AuditEvent[] = [];
const EMPTY_ROWS: DataAccessRow[] = [];

export type AuditTab = "management" | "access";

/** Management actions, in the order the audit design lists them. */
export const MANAGEMENT_ACTIONS = [
  "lock.force_unlock",
  "update.cancel",
  "state.import",
  "state.force_write",
  "state.rollback",
  "stack.delete",
  "stack.rename",
  "project.create",
  "project.rename",
  "project.delete",
  "workspace.move",
  "workspace.repository_set",
  "workspace.repository_clear",
  "token.create",
  "token.revoke",
  "member.add",
  "member.role_change",
  "member.remove",
  "org.create",
  "org.delete",
  "auth.login",
  "auth.break_glass_login",
] as const;

/** State and secret reads, recorded per 15-minute window. */
export const ACCESS_ACTIONS = ["state.export", "state.download", "secrets.decrypt", "output.read_sensitive"] as const;

type Period = "all" | "1d" | "7d" | "30d" | "365d";

const PERIODS: SelectOption<Period>[] = [
  { value: "all", label: "All time" },
  { value: "1d", label: "Last 24 hours" },
  { value: "7d", label: "Last 7 days" },
  { value: "30d", label: "Last 30 days" },
  { value: "365d", label: "Last 365 days" },
];

const CREDENTIALS: Record<AuditCredential, string> = {
  console_session: "Console",
  oidc_cli_token: "CLI token",
  service_account_token: "Service token",
  break_glass: "Break-glass",
};

const CREDENTIAL_OPTIONS: SelectOption<string>[] = [
  { value: ALL_CREDENTIALS, label: "All credentials" },
  ...(Object.entries(CREDENTIALS) as [AuditCredential, string][]).map(([value, label]) => ({ value, label })),
];

export function credentialLabel(credential: string): string {
  return CREDENTIALS[credential as AuditCredential] ?? credential;
}

/** Organizations whose audit log the user may read; site administrators also read every organization at once. */
export function auditOrganizations(user: Pick<CurrentUser, "siteAdmin" | "organizations">): string[] {
  return user.organizations
    .filter((org) => user.siteAdmin || org.role === "owner")
    .map((org) => org.name);
}

export function canReadAuditLog(user: Pick<CurrentUser, "siteAdmin" | "organizations">, org?: string): boolean {
  if (user.siteAdmin) return true;
  const owned = auditOrganizations(user);
  return org === undefined ? owned.length > 0 : owned.includes(org);
}

export function since(period: Period, now = Date.now()): string | undefined {
  if (period === "all") return undefined;
  const days = Number.parseInt(period, 10);
  return new Date(now - days * 24 * 60 * 60 * 1000).toISOString();
}

export function actorLabel(event: { actorName: string | null; actorCredential: string | null }): string {
  if (event.actorName) return event.actorName;
  if (event.actorCredential === "break_glass") return "break-glass";
  return "unknown";
}

/** Client addresses shown in a row before the rest collapse into a count. */
export const SHOWN_CLIENT_IPS = 2;

/** Detail fields as `key=value` pairs in recorded order. */
export function detailSummary(detail: Record<string, unknown>): string {
  return Object.entries(detail)
    .map(([key, value]) => `${key}=${typeof value === "string" ? value : JSON.stringify(value)}`)
    .join(" ");
}

/**
 * Access detail as `key=a, b` lists; a full list ends with the count of reads it could not
 * name, which the row records under `more`.
 */
export function accessDetailSummary(detail: Record<string, unknown>): string {
  const more = (detail.more ?? {}) as Record<string, unknown>;
  return Object.entries(detail)
    .filter(([key]) => key !== "more")
    .map(([key, value]) => {
      const values = Array.isArray(value) ? value.map(String).join(", ") : String(value);
      const unnamed = Number(more[key] ?? 0);
      return unnamed > 0 ? `${key}=${values} and ${unnamed.toLocaleString()} more` : `${key}=${values}`;
    })
    .join(" ");
}

/** Loads one page and records the cursor of the next, so the next step is one request. */
export async function loadPage<P extends { nextCursor: string | null }>(
  page: number,
  cursors: Map<number, string | null>,
  load: (cursor: string | null) => Promise<P>,
): Promise<P> {
  const result = await load(cursors.get(page) ?? null);
  if (result.nextCursor) cursors.set(page + 1, result.nextCursor);
  return result;
}

function ActorCell({ name, credential }: { name: string; credential: string | null }) {
  return (
    <div className="flex min-w-0 flex-col items-start gap-1">
      <span className="max-w-56 truncate">{name}</span>
      {credential && (
        <SdkToneBadge tone={credential === "break_glass" ? "warning" : "outline"}>{credentialLabel(credential)}</SdkToneBadge>
      )}
    </div>
  );
}

function TargetCell({ name, kind, org, siteWide }: { name: string | null; kind: string; org: string | null; siteWide: boolean }) {
  return (
    <div className="min-w-0">
      <div className="max-w-56 truncate">{name ?? "—"}</div>
      <div className="text-xs text-muted-foreground">{siteWide && org ? `${kind} · ${org}` : kind}</div>
    </div>
  );
}

function DetailCell({ summary }: { summary: string }) {
  // Wrapping, not truncation, lets the table shrink this column instead of scrolling sideways.
  return (
    <code className="line-clamp-3 block min-w-40 max-w-80 font-mono text-xs wrap-anywhere text-muted-foreground" title={summary}>
      {summary || "—"}
    </code>
  );
}

function managementColumns(siteWide: boolean): SdkColumn<AuditEvent>[] {
  return [
    {
      id: "time",
      header: "Time",
      cell: (event) => <SdkTimestamp value={event.createdAt} className="whitespace-nowrap" />,
    },
    {
      id: "action",
      header: "Action",
      cell: (event) => (
        <span className="flex flex-wrap items-center gap-1.5">
          <code className="font-mono text-xs">{event.action}</code>
          {event.outcome === "denied" && <SdkToneBadge tone="destructive">denied</SdkToneBadge>}
        </span>
      ),
    },
    {
      id: "actor",
      header: "Actor",
      cell: (event) => <ActorCell name={actorLabel(event)} credential={event.actorCredential} />,
    },
    {
      id: "target",
      header: "Target",
      cell: (event) => <TargetCell name={event.targetName} kind={event.targetKind} org={event.org} siteWide={siteWide} />,
    },
    {
      id: "client",
      header: "Client",
      cell: (event) => (
        <span className="font-mono text-xs" title={event.userAgent ?? undefined}>
          {event.clientIp ?? "—"}
        </span>
      ),
    },
    {
      id: "detail",
      header: "Detail",
      cell: (event) => <DetailCell summary={detailSummary(event.detail)} />,
    },
  ];
}

function accessColumns(siteWide: boolean): SdkColumn<DataAccessRow>[] {
  return [
    {
      id: "time",
      header: "Time",
      cell: (row) => (
        <div className="flex flex-col whitespace-nowrap">
          <SdkTimestamp value={row.lastSeenAt} />
          {row.firstSeenAt !== row.lastSeenAt && (
            <span className="text-xs text-muted-foreground">
              from <SdkTimestamp value={row.firstSeenAt} />
            </span>
          )}
        </div>
      ),
    },
    {
      id: "action",
      header: "Action",
      cell: (row) => <code className="font-mono text-xs">{row.action}</code>,
    },
    {
      id: "actor",
      header: "Actor",
      cell: (row) => <ActorCell name={actorLabel(row)} credential={row.actorCredential} />,
    },
    {
      id: "target",
      header: "Target",
      cell: (row) => <TargetCell name={row.targetName} kind={row.targetKind} org={row.org} siteWide={siteWide} />,
    },
    {
      id: "count",
      header: "Reads",
      cell: (row) => (
        <div className="whitespace-nowrap tabular-nums">
          <div>{requestLabel(row.requestCount)}</div>
          {row.itemCount > 0 && <div className="text-xs text-muted-foreground">{itemLabel(row)}</div>}
        </div>
      ),
    },
    {
      id: "client",
      header: "Clients",
      cell: (row) => (
        <span className="flex flex-col font-mono text-xs" title={[...row.clientIps, row.lastUserAgent ?? ""].join("\n").trim()}>
          {row.clientIps.length === 0 && "—"}
          {row.clientIps.slice(0, SHOWN_CLIENT_IPS).map((ip) => (
            <span key={ip}>{ip}</span>
          ))}
          {row.clientIps.length > SHOWN_CLIENT_IPS && (
            <span className="text-muted-foreground">+{row.clientIps.length - SHOWN_CLIENT_IPS} more</span>
          )}
        </span>
      ),
    },
    {
      id: "detail",
      header: "Detail",
      cell: (row) => <DetailCell summary={accessDetailSummary(row.detail)} />,
    },
  ];
}

export function requestLabel(count: number): string {
  return count === 1 ? "1 request" : `${count.toLocaleString()} requests`;
}

export function itemLabel(row: Pick<DataAccessRow, "action" | "itemCount">): string {
  const noun = row.action === "secrets.decrypt" ? "secret" : "output";
  return `${row.itemCount.toLocaleString()} ${noun}${row.itemCount === 1 ? "" : "s"}`;
}

export function AuditLogPage({
  user,
  selectedOrg,
  search,
}: {
  user: CurrentUser;
  selectedOrg: string | null;
  search: { org?: string; targetId?: string; target?: string };
}) {
  const organizations = auditOrganizations(user);
  const adminOrgs = useQuery({
    queryKey: ["admin", "orgs"],
    queryFn: () => api.admin.orgs.list(),
    enabled: user.siteAdmin,
  });
  const scopeOptions: SelectOption<string>[] = useMemo(() => {
    const names = user.siteAdmin && adminOrgs.data ? adminOrgs.data.map((org) => org.name) : organizations;
    return [
      ...(user.siteAdmin ? [{ value: ALL, label: "All organizations" }] : []),
      ...[...new Set(names)].map((name) => ({ value: name, label: name })),
    ];
  }, [user.siteAdmin, adminOrgs.data, organizations]);

  const initialScope =
    search.org ?? (user.siteAdmin ? ALL : selectedOrg && organizations.includes(selectedOrg) ? selectedOrg : organizations[0]);
  const [tab, setTab] = useState<AuditTab>("management");
  const [scope, setScope] = useState<string>(initialScope ?? ALL);
  const [action, setAction] = useState<string>(ALL_ACTIONS);
  const [credential, setCredential] = useState<string>(ALL_CREDENTIALS);
  const [actor, setActor] = useState("");
  const [target, setTarget] = useState(search.targetId ? "" : (search.target ?? ""));
  const [period, setPeriod] = useState<Period>("all");
  const [from, setFrom] = useState<string | undefined>(undefined);
  const [page, setPage] = useState(1);
  const deferredActor = useDeferredValue(actor.trim());
  const deferredTarget = useDeferredValue(target.trim());

  const filters: AuditFilters = {
    action: action === ALL_ACTIONS ? undefined : action,
    actor: deferredActor || undefined,
    credential: credential === ALL_CREDENTIALS ? undefined : (credential as AuditCredential),
    target: deferredTarget || undefined,
    targetId: search.targetId,
    from,
  };
  const filterKey = JSON.stringify([tab, scope, filters]);
  // The cursor trail of the current tab and filter set only.
  const trail = useRef({ key: filterKey, cursors: new Map<number, string | null>([[1, null]]) });
  const [pagedKey, setPagedKey] = useState(filterKey);
  if (pagedKey !== filterKey) {
    setPagedKey(filterKey);
    setPage(1);
  }
  function knownCursors(): Map<number, string | null> {
    if (trail.current.key !== filterKey) {
      trail.current = { key: filterKey, cursors: new Map([[1, null]]) };
    }
    return trail.current.cursors;
  }

  // A step forward waits for the page on screen, which supplies the next cursor.
  function stepTo(next: number) {
    if (next > page && !knownCursors().has(next)) return;
    setPage(next);
  }

  const events = useQuery({
    queryKey: ["audit", filterKey, page],
    queryFn: () =>
      loadPage(page, knownCursors(), (cursor) =>
        scope === ALL ? api.admin.audit(filters, cursor) : api.orgs.audit(scope, filters, cursor),
      ),
    placeholderData: keepPreviousData,
    enabled: tab === "management",
  });
  const access = useQuery({
    queryKey: ["audit", "access", filterKey, page],
    queryFn: () =>
      loadPage(page, knownCursors(), (cursor) =>
        scope === ALL ? api.admin.auditAccess(filters, cursor) : api.orgs.auditAccess(scope, filters, cursor),
      ),
    placeholderData: keepPreviousData,
    enabled: tab === "access",
  });

  const siteWide = scope === ALL;
  const eventColumns = useMemo(() => managementColumns(siteWide), [siteWide]);
  const rowColumns = useMemo(() => accessColumns(siteWide), [siteWide]);
  const actions = tab === "management" ? MANAGEMENT_ACTIONS : ACCESS_ACTIONS;
  const actionOptions: SelectOption<string>[] = [
    { value: ALL_ACTIONS, label: "All actions" },
    ...actions.map((value) => ({ value, label: value })),
  ];

  return (
    <div className="flex flex-col gap-6">
      <div>
        <h1 className="text-2xl font-semibold tracking-tight">Audit log</h1>
        <p className="text-sm text-muted-foreground">
          Management actions, and every state and secret read counted in 15-minute windows.
        </p>
      </div>
      {search.targetId && (
        <div className={cn(sdkCardClass, "flex flex-wrap items-center justify-between gap-3 p-3 text-sm")}>
          <span>
            Events for <span className="font-medium">{search.target ?? search.targetId}</span>
          </span>
          <Button
            render={<Link to="/console/admin/audit" search={scope === ALL ? {} : { org: scope }} />}
            className={sdkButtonClass("ghost", "sm")}
          >
            Show every target
          </Button>
        </div>
      )}
      <Tabs
        value={tab}
        onValueChange={(next) => {
          if (next !== "management" && next !== "access") return;
          setTab(next);
          setAction(ALL_ACTIONS);
        }}
        className="flex flex-col gap-4"
      >
        <TabsList aria-label="Audit log sections" className="relative flex flex-wrap gap-0.5 border-b">
          <TabsTab value="management" className={sdkTabsTabClass}>
            Management
          </TabsTab>
          <TabsTab value="access" className={sdkTabsTabClass}>
            State &amp; secret access
          </TabsTab>
          <TabsIndicator className={sdkTabsIndicatorClass} />
        </TabsList>
        <div className="flex flex-wrap items-center gap-3">
          {scopeOptions.length > 1 && (
            <SdkOptionSelect
              label="Choose organization"
              options={scopeOptions}
              value={scope}
              onValueChange={setScope}
              className="h-9 w-full text-sm sm:w-56"
            />
          )}
          <SdkOptionSelect
            label="Filter by action"
            options={actionOptions}
            value={action}
            onValueChange={setAction}
            className="h-9 w-full text-sm sm:w-60"
          />
          <SdkOptionSelect
            label="Filter by credential"
            options={CREDENTIAL_OPTIONS}
            value={credential}
            onValueChange={setCredential}
            className="h-9 w-full text-sm sm:w-44"
          />
          <SdkOptionSelect
            label="Choose period"
            options={PERIODS}
            value={period}
            onValueChange={(value) => {
              setPeriod(value);
              setFrom(since(value));
            }}
            className="h-9 w-full text-sm sm:w-44"
          />
          <SdkSearchField
            label="Search actors"
            clearLabel="Clear actor search"
            value={actor}
            onValueChange={setActor}
            placeholder="Actor email or name"
            className="w-full sm:w-56"
          />
          {!search.targetId && (
            <SdkSearchField
              label="Search targets"
              clearLabel="Clear target search"
              value={target}
              onValueChange={setTarget}
              placeholder="Stack, workspace, or token"
              className="w-full sm:w-56"
            />
          )}
        </div>
        <TabsPanel value="management">
          <AuditTable
            query={events}
            label="Audit events"
            noun="events"
            rows={events.data?.events ?? EMPTY_EVENTS}
            columns={eventColumns}
            emptyDescription="No recorded actions match these filters."
            page={page}
            onPageChange={stepTo}
          />
        </TabsPanel>
        <TabsPanel value="access">
          <AuditTable
            query={access}
            label="State and secret reads"
            noun="records"
            rows={access.data?.rows ?? EMPTY_ROWS}
            columns={rowColumns}
            emptyDescription="No state or secret reads match these filters."
            page={page}
            onPageChange={stepTo}
          />
        </TabsPanel>
      </Tabs>
    </div>
  );
}

function AuditTable<T extends { id: string }>({
  query,
  label,
  noun,
  rows,
  columns,
  emptyDescription,
  page,
  onPageChange,
}: {
  query: UseQueryResult<{ total: number; pageSize: number }>;
  label: string;
  noun: string;
  rows: T[];
  columns: SdkColumn<T>[];
  emptyDescription: string;
  page: number;
  onPageChange: (page: number) => void;
}) {
  if (query.isLoading) {
    return (
      <div className={cn(sdkCardClass, "flex flex-col gap-2 p-4")}>
        <SdkSkeleton className="h-8 w-full" />
        <SdkSkeleton className="h-12 w-full" />
        <SdkSkeleton className="h-12 w-full" />
      </div>
    );
  }
  if (query.isError) {
    return (
      <SdkLoadError
        title="Could not load the audit log"
        retryLabel="Retry loading the audit log"
        error={query.error}
        onRetry={() => void query.refetch()}
      />
    );
  }
  if (!query.isSuccess) return null;
  const total = query.data.total;
  return (
    <SdkDataTable
      label={label}
      noun={noun}
      rows={rows}
      rowKey={(row) => row.id}
      columns={columns}
      emptyTitle={`No ${noun}`}
      emptyDescription={emptyDescription}
      serverPaging={{
        page,
        pageCount: Math.max(1, Math.ceil(total / query.data.pageSize)),
        pageSize: query.data.pageSize,
        totalItems: total,
        onPageChange,
        stepOnly: true,
      }}
    />
  );
}
