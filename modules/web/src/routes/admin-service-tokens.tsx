import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { Button } from "@ui-sdk/react/button";
import { toast } from "@ui-sdk/react/toast";
import { formatDistanceToNow } from "date-fns";
import { KeyRound, Trash2 } from "lucide-react";
import { Fragment, useDeferredValue, useMemo, useRef, useState, type Ref } from "react";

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
import {
  api,
  type CurrentUser,
  type MintedServiceAccount,
  type ServiceAccount,
  type StackScopeMode,
} from "@/lib/api";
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

type TokenCan = "preview" | "deploy";

const CAN_OPTIONS: { value: TokenCan; label: string }[] = [
  { value: "preview", label: "Preview only" },
  { value: "deploy", label: "Deploy" },
];

const SCOPE_OPTIONS: { value: StackScopeMode; label: string }[] = [
  { value: "all", label: "All stacks" },
  { value: "except", label: "All except" },
  { value: "only", label: "Only" },
];

/** Splits patterns as an operator types them, comma- or space-separated. */
export function stackPatterns(value: string): string[] {
  return value.split(/[\s,]+/).filter(Boolean);
}

/** Raised when a create response does not confirm the stack scope that was asked for. */
export class UnconfirmedScopeError extends Error {
  constructor(
    readonly org: string,
    readonly name: string,
  ) {
    super(
      `An earlier release answered, so the service token "${name}" in ${org} was not limited to the stacks you chose. ` +
        "Revoke it from the list, then mint it again after the upgrade finishes.",
    );
  }
}

/**
 * Whether a create response carries exactly the requested stack scope. A replica from before stack
 * scopes ignores the request and omits the fields, so only a matching echo counts.
 */
export function confirmsStackScope(
  requested: { stackScope: StackScopeMode; stackPatterns: string[] },
  created: Pick<MintedServiceAccount, "stackScope" | "stackPatterns">,
): boolean {
  if (requested.stackScope === "all") return true;
  const patterns = [...new Set(requested.stackPatterns)];
  return (
    created.stackScope === requested.stackScope &&
    created.stackPatterns !== undefined &&
    created.stackPatterns.length === patterns.length &&
    created.stackPatterns.every((pattern, index) => pattern === patterns[index])
  );
}

/** The stacks a token reaches, e.g. "All except prod, *-prod"; lines break only between patterns. */
function StackScopeSummary({ account }: { account: Pick<ServiceAccount, "stackScope" | "stackPatterns"> }) {
  if (account.stackScope === undefined) {
    return (
      <span
        className="whitespace-nowrap text-muted-foreground"
        title="The release that served this list does not report stack scopes."
      >
        Unknown
      </span>
    );
  }
  if (account.stackScope === "all") return <span className="whitespace-nowrap">All stacks</span>;
  return (
    <span className="text-xs">
      <span className="whitespace-nowrap">{account.stackScope === "except" ? "All except" : "Only"}</span>{" "}
      {(account.stackPatterns ?? []).map((pattern, index) => (
        <Fragment key={pattern}>
          {index > 0 && ", "}
          <code className="font-mono whitespace-nowrap">{pattern}</code>
        </Fragment>
      ))}
    </span>
  );
}

const EXPIRY_OPTIONS: { value: "30" | "90" | "365"; label: string }[] = [
  { value: "30", label: "30 days" },
  { value: "90", label: "90 days" },
  { value: "365", label: "365 days" },
];

export function AdminServiceTokensPage({ user, selectedOrg }: { user: CurrentUser; selectedOrg: string | null }) {
  const queryClient = useQueryClient();
  const [filter, setFilter] = useState<ServiceAccountFilter>("active");
  const [minted, setMinted] = useState<MintedServiceAccount | null>(null);
  const [unconfirmed, setUnconfirmed] = useState<UnconfirmedScopeError | null>(null);
  const mintTriggerRef = useRef<HTMLButtonElement>(null);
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
    meta: { errorToast: true, fallbackError: "Could not revoke token" },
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
          </div>
        ),
      },
      {
        id: "can",
        header: "Can",
        cell: (account) => (
          <div className="flex flex-wrap items-center gap-1.5">
            {account.accessProfile === "preview" ? (
              <SdkToneBadge tone="outline">Preview only</SdkToneBadge>
            ) : (
              <SdkToneBadge tone="secondary">Deploy</SdkToneBadge>
            )}
            {account.accessProfile === "stack-lifecycle" && <SdkToneBadge>Create &amp; delete</SdkToneBadge>}
          </div>
        ),
      },
      {
        id: "stacks",
        header: "Stacks",
        cell: (account) => <StackScopeSummary account={account} />,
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
          triggerRef={mintTriggerRef}
          organizations={manageableOrgs}
          preferredOrg={selectedOrg}
          activeAccounts={activeQuery.data ?? []}
          onMinted={async (value) => {
            setUnconfirmed(null);
            await queryClient.invalidateQueries({ queryKey: KEY });
            setMinted(value);
          }}
          onUnconfirmed={async (error) => {
            setUnconfirmed(error);
            await queryClient.invalidateQueries({ queryKey: KEY });
          }}
        />
      </div>

      {unconfirmed && (
        <SdkCallout tone="warning" title="The token was not limited">
          <p>{unconfirmed.message}</p>
          <div className="mt-2">
            <Button onClick={() => setUnconfirmed(null)} className={sdkButtonClass("outline", "sm")}>
              Dismiss
            </Button>
          </div>
        </SdkCallout>
      )}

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
        finalFocus={() => mintTriggerRef.current}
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
  triggerRef,
  organizations,
  preferredOrg,
  activeAccounts,
  onMinted,
  onUnconfirmed,
}: {
  triggerRef?: Ref<HTMLButtonElement>;
  organizations: Array<{ name: string; displayName: string }>;
  preferredOrg: string | null;
  activeAccounts: ServiceAccount[];
  onMinted: (value: MintedServiceAccount) => Promise<unknown> | void;
  onUnconfirmed: (error: UnconfirmedScopeError) => Promise<unknown> | void;
}) {
  const initialOrg = organizations.some((org) => org.name === preferredOrg)
    ? (preferredOrg ?? "")
    : organizations.length === 1
      ? organizations[0].name
      : "";
  const [name, setName] = useState("");
  const [org, setOrg] = useState("");
  const [expiry, setExpiry] = useState<"30" | "90" | "365">("90");
  const [can, setCan] = useState<TokenCan>("deploy");
  const [stackLifecycle, setStackLifecycle] = useState(false);
  const [scope, setScope] = useState<StackScopeMode>("all");
  const [patternText, setPatternText] = useState("");
  const [submitted, setSubmitted] = useState(false);
  const patterns = stackPatterns(patternText);
  const deferredPatterns = useDeferredValue(patterns.join(","));
  const reach = useQuery({
    queryKey: ["service-accounts", "reach", org, scope, deferredPatterns],
    queryFn: () =>
      api.serviceAccounts.reach(org, {
        stackScope: scope,
        stackPatterns: scope === "all" ? [] : stackPatterns(deferredPatterns),
      }),
    enabled: Boolean(org) && (scope === "all" || deferredPatterns.length > 0),
    retry: false,
  });
  const mint = useMutation({
    mutationFn: async () => {
      const request = {
        name: name.trim(),
        expiresInDays: Number(expiry) as 30 | 90 | 365,
        accessProfile: can === "preview" ? ("preview" as const) : stackLifecycle ? ("stack-lifecycle" as const) : ("deploy" as const),
        stackScope: scope,
        stackPatterns: scope === "all" ? [] : patterns,
      };
      const created = await api.serviceAccounts.create(org, request);
      // The raw token leaves this function only when the scope is confirmed.
      if (!confirmsStackScope(request, created)) throw new UnconfirmedScopeError(org, created.name);
      return created;
    },
    onSuccess: onMinted,
    onError: (error) => {
      if (error instanceof UnconfirmedScopeError) void onUnconfirmed(error);
    },
    meta: { errorToast: true, fallbackError: "Could not mint token" },
  });
  const duplicate = activeAccounts.some((account) => account.org === org && account.name === name.trim());

  return (
    <SdkFormDialog
      triggerRef={triggerRef}
      trigger={
        <>
          <KeyRound className="size-4" aria-hidden="true" />
          Mint service token
        </>
      }
      triggerDisabled={organizations.length === 0}
      title="Mint a service token"
      description="Creates an org-scoped CI identity. Choose what it can do and which stacks it reaches; both are fixed once it is minted."
      submitLabel={`Mint token for ${org || "organization"}`}
      pending={mint.isPending}
      onOpenChange={(open) => {
        if (!open) return;
        setName("");
        setOrg(initialOrg);
        setExpiry("90");
        setCan("deploy");
        setStackLifecycle(false);
        setScope("all");
        setPatternText("");
        setSubmitted(false);
      }}
      onSubmit={async () => {
        setSubmitted(true);
        if (!name.trim() || !org || (scope !== "all" && patterns.length === 0)) return false;
        try {
          await mint.mutateAsync();
        } catch (error) {
          // The page explains it and the dialog closes, so the form cannot mint another unlimited token.
          if (!(error instanceof UnconfirmedScopeError)) throw error;
        }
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
      <SdkOptionSelect
        label="Organization for the token"
        showLabel
        required
        placeholder="Select an organization"
        options={organizations.map((organization) => ({ value: organization.name, label: organization.displayName }))}
        value={org}
        onValueChange={setOrg}
        error={submitted && !org ? "Organization is required." : undefined}
        description={org ? `This credential is worth nothing outside ${org}.` : undefined}
        className="h-9 w-full text-sm"
      />
      <SdkOptionSelect
        label="Token expiry"
        showLabel
        options={EXPIRY_OPTIONS}
        value={expiry}
        onValueChange={setExpiry}
        className="h-9 w-full text-sm"
      />
      <div className="flex flex-col gap-1.5">
        <span className="text-sm font-medium">Can</span>
        <SdkSegmentedTabs label="Choose what the token can do" options={CAN_OPTIONS} value={can} onValueChange={setCan} />
        <p className="text-xs text-muted-foreground">
          {can === "preview"
            ? "Runs pulumi preview, reading state and secrets. It cannot lock, apply, or write state."
            : "Runs previews and deployments."}
        </p>
      </div>
      {can === "deploy" && (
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
      )}
      <div className="flex flex-col gap-1.5">
        <span className="text-sm font-medium">Stacks</span>
        <SdkSegmentedTabs
          label="Choose which stacks the token reaches"
          options={SCOPE_OPTIONS}
          value={scope}
          onValueChange={setScope}
        />
      </div>
      {scope !== "all" && (
        <SdkTextField
          label="Stack patterns"
          value={patternText}
          onValueChange={setPatternText}
          required
          placeholder="prod, *-prod"
          error={submitted && patterns.length === 0 ? "Add at least one pattern." : undefined}
          description="Stack names, or project/stack. * matches any characters. Separate with commas."
        />
      )}
      {org && <ReachSummary scope={scope} reach={reach.data} error={reach.error} loading={reach.isFetching} />}
    </SdkFormDialog>
  );
}

function ReachSummary({
  scope,
  reach,
  error,
  loading,
}: {
  scope: StackScopeMode;
  reach: { reached: number; total: number; excluded: string[] } | undefined;
  error: unknown;
  loading: boolean;
}) {
  if (error instanceof Error) {
    return (
      <p role="alert" className="text-xs text-destructive">
        {error.message}
      </p>
    );
  }
  if (!reach) {
    return loading ? <SdkSkeleton className="h-4 w-2/3" /> : null;
  }
  return (
    <p aria-live="polite" className="text-xs text-muted-foreground">
      Reaches {reach.reached} of {reach.total} stacks today; new stacks follow the same patterns.
      {scope !== "all" && reach.excluded.length > 0 && (
        <>
          {" "}
          Excluded: <span className="font-mono">{reach.excluded.join(", ")}</span>
          {reach.total - reach.reached > reach.excluded.length ? ", …" : ""}
        </>
      )}
    </p>
  );
}
