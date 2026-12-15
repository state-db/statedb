import { keepPreviousData, useQuery } from "@tanstack/react-query";
import { Link, useNavigate } from "@tanstack/react-router";
import { Button } from "@ui-sdk/react/button";
import { Menu, MenuContent, MenuItem, MenuTrigger } from "@ui-sdk/react/menu";
import { ChevronDown } from "lucide-react";
import { useMemo, useState } from "react";

import {
  SdkCopyButton,
  SdkDataTable,
  SdkInfoTooltip,
  SdkLoadError,
  SdkSkeleton,
  SdkSwitch,
  SdkTimestamp,
  SdkToneBadge,
  type SdkColumn,
} from "@/components/sdk/controls";
import { sdkButtonClass, sdkCardClass, sdkMenuContentClass, sdkMenuItemClass } from "@/components/sdk/styles";
import { api, type AdminUser, type AdminUserOrg } from "@/lib/api";
import { cn } from "@/lib/utils";

const KEY = ["admin", "users"] as const;

export type UserFilter = "human" | "service" | "all";

/** The canonical `<iss>:<sub>` identity — the exact string an operator pastes into STATEDB_ADMIN_SUBJECTS. */
export function identityString(user: Pick<AdminUser, "iss" | "sub">): string {
  return `${user.iss}:${user.sub}`;
}

export function filterUsers(users: AdminUser[], filter: UserFilter): AdminUser[] {
  return filter === "all" ? users : users.filter((u) => u.principalType === filter);
}

/**
 * Orgs offered as "Manage memberships" targets. Service accounts are owned by the Service tokens
 * screen (S13) and excluded from org member management (S17), so they surface no target.
 */
export function manageOrgs(user: AdminUser): AdminUserOrg[] {
  return user.principalType === "human" ? user.organizations : [];
}

export function userName(user: Pick<AdminUser, "email" | "displayName" | "sub">): string {
  return user.email ?? user.displayName ?? user.sub;
}

/** Control names per user id; users sharing an email on the page are told apart by issuer. */
export function rowNames(users: AdminUser[]): Map<string, string> {
  const counts = new Map<string, number>();
  for (const user of users) counts.set(userName(user), (counts.get(userName(user)) ?? 0) + 1);
  return new Map(
    users.map((user) => {
      const name = userName(user);
      return [user.id, (counts.get(name) ?? 0) > 1 ? `${name} (${user.iss})` : name];
    }),
  );
}

function initial(user: AdminUser): string {
  const source = user.displayName ?? user.email ?? user.sub;
  return source.trim().charAt(0).toUpperCase() || "?";
}

function userColumns(names: Map<string, string>): SdkColumn<AdminUser>[] {
  const nameOf = (user: AdminUser) => names.get(user.id) ?? userName(user);
  return [
    {
      id: "user",
      header: "User",
      sortValue: (user) => (user.displayName ?? user.email ?? user.sub).toLowerCase(),
      cell: (user) => (
        <div className="flex min-w-0 items-center gap-3">
          <span
            aria-hidden="true"
            className="flex size-8 shrink-0 items-center justify-center rounded-full bg-muted text-xs font-medium"
          >
            {initial(user)}
          </span>
          <div className="min-w-0">
            <div className="flex flex-wrap items-center gap-1.5 font-medium">
              <span className="truncate">{user.displayName ?? "—"}</span>
              {user.principalType === "service" && user.credentialStatus && (
                <CredentialStatus value={user.credentialStatus} />
              )}
              {user.principalType === "human" && user.deactivatedAt && <SdkToneBadge tone="muted">inactive</SdkToneBadge>}
              {user.siteAdmin && (
                <SdkInfoTooltip
                  label={`Why ${nameOf(user)} is a site admin`}
                  content="Listed in STATEDB_ADMIN_SUBJECTS"
                >
                  <SdkToneBadge tone="outline">admin</SdkToneBadge>
                </SdkInfoTooltip>
              )}
            </div>
            <div className="truncate text-xs text-muted-foreground">{user.email ?? "no email"}</div>
          </div>
        </div>
      ),
    },
    {
      id: "identity",
      header: "Identity",
      cell: (user) => {
        const identity = identityString(user);
        return (
          <span className="flex max-w-52 min-w-0 items-center gap-1">
            {/* Truncate from the start: the subject at the end distinguishes identities from one issuer. */}
            <code className="min-w-0 flex-1 truncate text-left font-mono text-xs" dir="rtl" title={identity}>
              <bdi>{identity}</bdi>
            </code>
            <SdkCopyButton value={identity} label={`Copy identity of ${nameOf(user)}`} toastMessage="Identity copied" />
          </span>
        );
      },
    },
    {
      id: "orgs",
      header: "Organizations",
      cell: (user) =>
        user.organizations.length ? (
          <div className="flex flex-wrap gap-1">
            {user.organizations.map((org) => (
              <SdkToneBadge key={org.name}>
                {org.name} · {org.role}
              </SdkToneBadge>
            ))}
          </div>
        ) : (
          <span className="text-muted-foreground">—</span>
        ),
    },
    {
      id: "lastLogin",
      header: "Last login",
      sortValue: (user) => user.lastLoginAt,
      cell: (user) =>
        user.lastLoginAt ? <SdkTimestamp value={user.lastLoginAt} className="whitespace-nowrap" /> : <span className="text-muted-foreground">Never</span>,
    },
    {
      id: "created",
      header: "Created",
      sortValue: (user) => user.createdAt,
      cell: (user) => <SdkTimestamp value={user.createdAt} className="whitespace-nowrap" />,
    },
    {
      id: "actions",
      header: "Actions",
      hideHeader: true,
      className: "text-right",
      cell: (user) => <ManageMemberships user={user} name={nameOf(user)} />,
    },
  ];
}

export function AdminUsersPage() {
  const [page, setPage] = useState(1);
  const [showService, setShowService] = useState(false);
  const filter: UserFilter = showService ? "all" : "human";
  const query = useQuery({
    queryKey: [...KEY, page, showService],
    queryFn: () => api.admin.users.list(page, showService),
    placeholderData: keepPreviousData,
  });

  const rows = useMemo(() => filterUsers(query.data?.users ?? [], filter), [query.data, filter]);
  const columns = useMemo(() => userColumns(rowNames(rows)), [rows]);
  const total = query.data?.total ?? 0;

  return (
    <div className="flex flex-col gap-6">
      <div>
        <h1 className="text-2xl font-semibold tracking-tight">Users</h1>
        <p className="text-sm text-muted-foreground">Everyone who has signed in, plus service identities.</p>
      </div>
      <div className="flex flex-wrap items-center justify-between gap-3">
        <SdkSwitch
          label="Show service accounts"
          checked={showService}
          onCheckedChange={(checked) => {
            setShowService(checked);
            setPage(1);
          }}
        />
        {query.data && (
          <span className="text-sm text-muted-foreground tabular-nums">
            {total} {total === 1 ? "identity" : "identities"}
          </span>
        )}
      </div>
      {query.isLoading && (
        <div className={cn(sdkCardClass, "flex flex-col gap-2 p-4")}>
          <SdkSkeleton className="h-8 w-full" />
          <SdkSkeleton className="h-12 w-full" />
          <SdkSkeleton className="h-12 w-full" />
        </div>
      )}
      {query.isError && (
        <SdkLoadError
          title="Could not load users"
          retryLabel="Retry loading users"
          error={query.error}
          onRetry={() => void query.refetch()}
        />
      )}
      {query.isSuccess && (
        <SdkDataTable
          label="Users"
          noun="users"
          rows={rows}
          rowKey={(user) => user.id}
          columns={columns}
          emptyTitle="No users"
          emptyDescription="No identities match this filter yet."
          serverPaging={{
            page,
            pageCount: Math.max(1, Math.ceil(query.data.total / query.data.pageSize)),
            pageSize: query.data.pageSize,
            totalItems: query.data.total,
            onPageChange: setPage,
          }}
        />
      )}
    </div>
  );
}

function CredentialStatus({ value }: { value: NonNullable<AdminUser["credentialStatus"]> }) {
  if (value === "active") return <SdkToneBadge tone="success">active</SdkToneBadge>;
  if (value === "expired") return <SdkToneBadge tone="destructive">expired</SdkToneBadge>;
  return <SdkToneBadge tone="muted">{value === "no_credential" ? "no credential" : "revoked"}</SdkToneBadge>;
}

function ManageMemberships({ user, name }: { user: AdminUser; name: string }) {
  const navigate = useNavigate();
  const orgs = manageOrgs(user);
  const label = `Manage memberships of ${name}`;
  if (orgs.length === 0) return null;
  if (orgs.length === 1) {
    return (
      <Button
        aria-label={label}
        render={<Link to="/console/admin/orgs/$org" params={{ org: orgs[0].name }} />}
        className={sdkButtonClass("ghost", "sm", "whitespace-nowrap")}
      >
        Memberships
      </Button>
    );
  }
  return (
    <Menu>
      <MenuTrigger aria-label={label} className={sdkButtonClass("ghost", "sm", "gap-1 whitespace-nowrap")}>
        Memberships
        <ChevronDown className="size-3.5" aria-hidden="true" />
      </MenuTrigger>
      <MenuContent align="end" sideOffset={6} className={cn(sdkMenuContentClass, "w-48")}>
        {orgs.map((org) => (
          <MenuItem
            key={org.name}
            value={org.name}
            onSelect={() => void navigate({ to: "/console/admin/orgs/$org", params: { org: org.name } })}
            className={sdkMenuItemClass}
          >
            {org.name}
          </MenuItem>
        ))}
      </MenuContent>
    </Menu>
  );
}
