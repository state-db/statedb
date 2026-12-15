import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { Button } from "@ui-sdk/react/button";
import { toast } from "@ui-sdk/react/toast";
import { formatDistanceToNow } from "date-fns";
import { KeyRound, Trash2 } from "lucide-react";
import { useMemo, useState } from "react";

import { OneTimeTokenDialog } from "@/components/console/OneTimeTokenDialog";
import {
  SdkCallout,
  SdkCheckbox,
  SdkConfirmDialog,
  SdkDataTable,
  SdkFormDialog,
  SdkLoadError,
  SdkOptionSelect,
  SdkSegmentedTabs,
  SdkSkeleton,
  SdkTextField,
  SdkTimestamp,
  SdkToneBadge,
  type SdkColumn,
} from "@/components/sdk/controls";
import { sdkButtonClass, sdkCardClass } from "@/components/sdk/styles";
import { api, UnauthorizedError, type CurrentUser, type MintedServiceAccount, type ServiceAccount } from "@/lib/api";
import { cn } from "@/lib/utils";

export type ServiceAccountFilter = "active" | "inactive" | "all";
export type ServiceAccountStatus = "active" | "expired" | "revoked";

const KEY = ["service-accounts"] as const;
const EXPIRY_WARNING_MS = 7 * 24 * 60 * 60 * 1000;

export function canManageServiceTokens(
  user: Pick<CurrentUser, "siteAdmin" | "organizations">,
): boolean {
  return user.siteAdmin || user.organizations.some((org) => org.role === "owner");
}

export function serviceAccountStatus(
  account: Pick<ServiceAccount, "tokenRevokedAt" | "accountDeactivatedAt" | "tokenExpiresAt">,
  now = Date.now(),
): ServiceAccountStatus {
  if (account.tokenRevokedAt || account.accountDeactivatedAt) return "revoked";
  if (Date.parse(account.tokenExpiresAt) <= now) return "expired";
  return "active";
}

export function expiryState(
  value: string,
  now = Date.now(),
): "expired" | "expiring" | "healthy" {
  const remaining = Date.parse(value) - now;
  if (remaining <= 0) return "expired";
  return remaining <= EXPIRY_WARNING_MS ? "expiring" : "healthy";
}

function actor(name: string | null, email: string | null, fallback: string) {
  return name ?? email ?? fallback;
}

// Time-based ids share a host prefix, so the tail tells credentials apart.
export function serviceTokenShortId(tokenId: string): string {
  return tokenId.slice(-8);
}

const FILTERS: { value: ServiceAccountFilter; label: string }[] = [
  { value: "active", label: "Active" },
  { value: "inactive", label: "Inactive" },
  { value: "all", label: "All" },
];

const EXPIRY_OPTIONS: { value: "30" | "90" | "365"; label: string }[] = [
  { value: "30", label: "30 days" },
  { value: "90", label: "90 days" },
  { value: "365", label: "365 days" },
];

export function AdminServiceTokensPage({ user, selectedOrg }: { user: CurrentUser; selectedOrg: string | null }) {
  const queryClient = useQueryClient();
  const [filter, setFilter] = useState<ServiceAccountFilter>("active");
  const [minted, setMinted] = useState<MintedServiceAccount | null>(null);
  const query = useQuery({
    queryKey: [...KEY, filter],
    queryFn: () => api.serviceAccounts.list(filter),
  });
  const activeQuery = useQuery({
    queryKey: [...KEY, "active"],
    queryFn: () => api.serviceAccounts.list("active"),
  });
  const allOrgs = useQuery({
    queryKey: ["admin", "orgs"],
    queryFn: api.admin.orgs.list,
    enabled: user.siteAdmin,
  });
  const manageableOrgs = user.siteAdmin
    ? (allOrgs.data ?? []).map((org) => ({ name: org.name, displayName: org.displayName }))
    : user.organizations.filter((org) => org.role === "owner");

  const revoke = useMutation({
    mutationFn: (account: ServiceAccount) => api.serviceAccounts.revoke(account.org, account.id),
    onSuccess: async () => {
      await queryClient.invalidateQueries({ queryKey: KEY });
      toast.success("Service token revoked");
    },
    onError: (error) => {
      if (!(error instanceof UnauthorizedError)) {
        toast.error(error instanceof Error ? error.message : "Could not revoke token");
      }
    },
  });
  const revokeAccount = revoke.mutateAsync;

  const columns = useMemo<SdkColumn<ServiceAccount>[]>(
    () => [
      {
        id: "description",
        header: "Description",
        sortValue: (account) => account.name.toLowerCase(),
        cell: (account) => (
          <div className="flex flex-wrap items-center gap-1.5">
            <span className="font-medium">{account.name}</span>
            <SdkToneBadge tone="outline">#{serviceTokenShortId(account.tokenId)}</SdkToneBadge>
            {account.accessProfile === "stack-lifecycle" && <SdkToneBadge>Create &amp; delete</SdkToneBadge>}
          </div>
        ),
      },
      {
        id: "org",
        header: "Organization",
        sortValue: (account) => account.orgDisplayName.toLowerCase(),
        cell: (account) => account.orgDisplayName,
      },
      {
        id: "status",
        header: "Status",
        cell: (account) => <Status account={account} />,
      },
      {
        id: "createdBy",
        header: "Created by",
        cell: (account) => actor(account.createdByName, account.createdByEmail, account.createdById ?? "Unknown"),
      },
      {
        id: "created",
        header: "Created",
        sortValue: (account) => account.createdAt,
        cell: (account) => <SdkTimestamp value={account.createdAt} className="whitespace-nowrap" />,
      },
      {
        id: "expires",
        header: "Expires",
        sortValue: (account) => account.tokenExpiresAt,
        cell: (account) => <Expiry value={account.tokenExpiresAt} />,
      },
      {
        id: "lastUsed",
        header: "Last used",
        sortValue: (account) => account.tokenLastUsedAt,
        cell: (account) =>
          account.tokenLastUsedAt ? (
            <SdkTimestamp value={account.tokenLastUsedAt} className="whitespace-nowrap" />
          ) : (
            <span className="text-muted-foreground">Never</span>
          ),
      },
      {
        id: "actions",
        header: "Actions",
        hideHeader: true,
        className: "text-right",
        cell: (account) => {
          if (serviceAccountStatus(account) === "revoked") {
            return (
              <div className="flex flex-col items-end text-xs text-muted-foreground">
                <span>by {actor(account.revokedByName, account.revokedByEmail, account.revokedById ?? "Unknown")}</span>
                {account.tokenRevokedAt ? <SdkTimestamp value={account.tokenRevokedAt} /> : <span>Inactive</span>}
              </div>
            );
          }
          const name = `${account.name} #${serviceTokenShortId(account.tokenId)}`;
          return (
            <SdkConfirmDialog
              trigger={<Trash2 className="size-4" aria-hidden="true" />}
              triggerLabel={`Revoke service token ${name}`}
              triggerClassName={sdkButtonClass("ghost", "icon", "text-destructive")}
              title={`Revoke ${name}?`}
              description={`Prevents new CLI authentication to ${account.org} immediately and cannot be undone. A deployment already in progress may continue on its existing update lease; use Operations → Force unlock only when you intend to interrupt it.`}
              confirmLabel="Revoke token"
              agentConfirmation={`Revokes service token ${name} in ${account.org}; new CLI logins with it fail immediately`}
              pendingAnnouncement="Revoking service token"
              onConfirm={() => revokeAccount(account).catch(() => undefined)}
            />
          );
        },
      },
    ],
    [revokeAccount],
  );

  const rows = useMemo(() => {
    const accounts = [...(query.data ?? [])];
    if (filter === "active") {
      return accounts.sort((a, b) => Date.parse(a.tokenExpiresAt) - Date.parse(b.tokenExpiresAt));
    }
    return accounts.sort(
      (a, b) => Date.parse(b.tokenRevokedAt ?? b.createdAt) - Date.parse(a.tokenRevokedAt ?? a.createdAt),
    );
  }, [filter, query.data]);

  return (
    <div className="flex flex-col gap-6">
      <div className="flex flex-wrap items-end justify-between gap-3">
        <div>
          <h1 className="text-2xl font-semibold tracking-tight">Service tokens</h1>
          <p className="text-sm text-muted-foreground">Manage org-scoped credentials for CI/CD deployments.</p>
        </div>
        <MintDialog
          organizations={manageableOrgs}
          preferredOrg={selectedOrg}
          activeAccounts={activeQuery.data ?? []}
          onMinted={(value) => {
            setMinted(value);
            void queryClient.invalidateQueries({ queryKey: KEY });
          }}
        />
      </div>

      {user.siteAdmin && allOrgs.isError && (
        <SdkCallout tone="warning" title="Could not load organizations">
          <p>
            {allOrgs.data
              ? "Showing the last loaded organization list."
              : "Minting new service tokens is unavailable until the organization list loads."}
            {allOrgs.error instanceof Error && allOrgs.error.message ? ` ${allOrgs.error.message}` : ""}
          </p>
          <div className="mt-2">
            <Button onClick={() => void allOrgs.refetch()} className={sdkButtonClass("outline", "sm")}>
              Retry loading organizations
            </Button>
          </div>
        </SdkCallout>
      )}

      <div>
        <SdkSegmentedTabs label="Token status" options={FILTERS} value={filter} onValueChange={setFilter} />
      </div>

      {query.isLoading ? (
        <div className={cn(sdkCardClass, "flex flex-col gap-2 p-4")}>
          <SdkSkeleton className="h-8 w-full" />
          <SdkSkeleton className="h-12 w-full" />
          <SdkSkeleton className="h-12 w-full" />
        </div>
      ) : query.error && !query.data ? (
        <SdkLoadError
          title="Could not load service tokens"
          retryLabel="Retry loading service tokens"
          error={query.error}
          onRetry={() => void query.refetch()}
        />
      ) : (
        query.data && (
          <>
            {query.isError && (
              <SdkCallout tone="warning" title="Could not refresh service tokens">
                <p>
                  Showing the last loaded data.
                  {query.error instanceof Error && query.error.message ? ` ${query.error.message}` : ""}
                </p>
                <div className="mt-2">
                  <Button onClick={() => void query.refetch()} className={sdkButtonClass("outline", "sm")}>
                    Retry refreshing service tokens
                  </Button>
                </div>
              </SdkCallout>
            )}
            <SdkDataTable
              label="Service tokens"
              noun="service tokens"
              rows={rows}
              rowKey={(account) => account.id}
              columns={columns}
              filter={{
                label: "Search service tokens",
                placeholder: "Search description or organization",
                matches: (account, needle) =>
                  [account.name, account.org, account.orgDisplayName].some((value) => value.toLowerCase().includes(needle)),
              }}
              emptyTitle={filter === "active" ? "No active service tokens" : "No service tokens"}
              emptyDescription="Mint one credential per CI/CD service when you need it."
            />
          </>
        )
      )}

      <OneTimeTokenDialog
        rawToken={minted?.token ?? null}
        title="Your service token"
        description="Copy it now and store it in your CI secret manager. statedb cannot show this token again."
        onClose={() => setMinted(null)}
      />
    </div>
  );
}

function Status({ account }: { account: ServiceAccount }) {
  const status = serviceAccountStatus(account);
  if (status === "revoked") return <SdkToneBadge tone="muted">Revoked</SdkToneBadge>;
  if (status === "expired") return <SdkToneBadge tone="destructive">Expired</SdkToneBadge>;
  return <SdkToneBadge tone="success">Active</SdkToneBadge>;
}

function Expiry({ value }: { value: string }) {
  const state = expiryState(value);
  if (state === "expired") {
    return <SdkToneBadge tone="destructive">Expired {formatDistanceToNow(new Date(value))} ago</SdkToneBadge>;
  }
  if (state === "expiring") {
    return <SdkToneBadge tone="warning">Expires in {formatDistanceToNow(new Date(value))}</SdkToneBadge>;
  }
  return <SdkTimestamp value={value} className="whitespace-nowrap" />;
}

function MintDialog({
  organizations,
  preferredOrg,
  activeAccounts,
  onMinted,
}: {
  organizations: Array<{ name: string; displayName: string }>;
  preferredOrg: string | null;
  activeAccounts: ServiceAccount[];
  onMinted: (value: MintedServiceAccount) => void;
}) {
  const initialOrg = organizations.some((org) => org.name === preferredOrg)
    ? (preferredOrg ?? "")
    : organizations.length === 1
      ? organizations[0].name
      : "";
  const [name, setName] = useState("");
  const [org, setOrg] = useState("");
  const [expiry, setExpiry] = useState<"30" | "90" | "365">("90");
  const [stackLifecycle, setStackLifecycle] = useState(false);
  const [submitted, setSubmitted] = useState(false);
  const mint = useMutation({
    mutationFn: () =>
      api.serviceAccounts.create(org, {
        name: name.trim(),
        expiresInDays: Number(expiry) as 30 | 90 | 365,
        accessProfile: stackLifecycle ? "stack-lifecycle" : "deploy",
      }),
    onSuccess: onMinted,
    onError: (error) => {
      if (!(error instanceof UnauthorizedError)) {
        toast.error(error instanceof Error ? error.message : "Could not mint token");
      }
    },
  });
  const duplicate = activeAccounts.some((account) => account.org === org && account.name === name.trim());

  return (
    <SdkFormDialog
      trigger={
        <>
          <KeyRound className="size-4" aria-hidden="true" />
          Mint service token
        </>
      }
      triggerDisabled={organizations.length === 0}
      title="Mint a service token"
      description="Creates an org-scoped CI identity. Choose whether it can manage stack lifecycle."
      submitLabel={`Mint token for ${org || "organization"}`}
      pending={mint.isPending}
      onOpenChange={(open) => {
        if (!open) return;
        setName("");
        setOrg(initialOrg);
        setExpiry("90");
        setStackLifecycle(false);
        setSubmitted(false);
      }}
      onSubmit={async () => {
        setSubmitted(true);
        if (!name.trim() || !org) return false;
        await mint.mutateAsync();
      }}
    >
      <SdkTextField
        label="Token description"
        value={name}
        onValueChange={setName}
        required
        error={submitted && !name.trim() ? "Description is required." : undefined}
        description={
          duplicate
            ? "An active token already uses this description. Duplicates are allowed for rotation."
            : "One per service, e.g. github-actions/deploy."
        }
      />
      <div className="flex flex-col gap-1.5">
        <span className="text-sm font-medium" aria-hidden="true">Organization</span>
        <SdkOptionSelect
          label="Organization for the token"
          placeholder="Select an organization"
          options={organizations.map((organization) => ({ value: organization.name, label: organization.displayName }))}
          value={org}
          onValueChange={setOrg}
          className="h-9 w-full text-sm"
        />
        {submitted && !org ? (
          <p className="text-xs text-destructive">Organization is required.</p>
        ) : (
          org && <p className="text-xs text-muted-foreground">This credential is worth nothing outside {org}.</p>
        )}
      </div>
      <div className="flex flex-col gap-1.5">
        <span className="text-sm font-medium" aria-hidden="true">Expiry</span>
        <SdkOptionSelect
          label="Token expiry"
          options={EXPIRY_OPTIONS}
          value={expiry}
          onValueChange={setExpiry}
          className="h-9 w-full text-sm"
        />
      </div>
      <div className="flex flex-col gap-1">
        <SdkCheckbox
          label="Allow this token to create and delete stacks"
          checked={stackLifecycle}
          onCheckedChange={setStackLifecycle}
        />
        <p className="pl-6 text-xs text-muted-foreground">
          Intended for migrations and stack bootstrap. It still cannot rename or retag stacks, manage the
          organization, or act outside the selected organization.
        </p>
      </div>
    </SdkFormDialog>
  );
}
