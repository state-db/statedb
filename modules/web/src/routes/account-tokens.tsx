import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { Button } from "@ui-sdk/react/button";
import { toast } from "@ui-sdk/react/toast";
import { formatDistanceToNow } from "date-fns";
import { KeyRound, Trash2 } from "lucide-react";
import { useMemo, useRef, useState } from "react";

import { OneTimeTokenDialog } from "@/components/console/OneTimeTokenDialog";
import {
  SdkConfirmDialog,
  SdkDataTable,
  SdkLoadError,
  SdkSkeleton,
  SdkTimestamp,
  SdkToneBadge,
  type SdkColumn,
} from "@/components/sdk/controls";
import { sdkButtonClass, sdkCardClass } from "@/components/sdk/styles";
import { terraformCredentialsBlock, terraformTokenVariable } from "@/components/stack/stack-model";
import { useCliEndpoints } from "@/hooks/useCliEndpoints";
import { api, type ApiToken } from "@/lib/api";
import { cn } from "@/lib/utils";

const TOKENS_KEY = ["tokens"] as const;

export function AccountTokensPage() {
  const queryClient = useQueryClient();
  const { pulumiUrl, host } = useCliEndpoints();
  const tokenVariable = terraformTokenVariable(host);
  const [rawToken, setRawToken] = useState<string | null>(null);
  const createTriggerRef = useRef<HTMLButtonElement>(null);
  const query = useQuery({
    queryKey: TOKENS_KEY,
    queryFn: api.tokens.list,
  });
  const revoke = useMutation({
    mutationFn: api.tokens.revoke,
    onSuccess: (_, id) => {
      queryClient.setQueryData<ApiToken[]>(TOKENS_KEY, (tokens = []) =>
        tokens.filter((token) => token.id !== id),
      );
      toast.success("Token revoked");
    },
    meta: { errorToast: true, fallbackError: "Could not revoke token" },
  });
  const mintCli = useMutation({
    mutationFn: api.tokens.mintCli,
    onSuccess: (token) => {
      setRawToken(token.token);
      void queryClient.invalidateQueries({ queryKey: TOKENS_KEY });
    },
    meta: { errorToast: true, fallbackError: "Could not create token" },
  });

  const tokens = query.data;
  const revokeToken = revoke.mutateAsync;
  const columns = useMemo<SdkColumn<ApiToken>[]>(() => {
    const names = tokenNames(tokens ?? []);
    return [
      {
        id: "description",
        header: "Description",
        sortValue: (token) => token.description.toLowerCase(),
        cell: (token) => <span className="font-medium">{token.description}</span>,
      },
      {
        id: "kind",
        header: "Kind",
        cell: (token) => <SdkToneBadge>{token.kind}</SdkToneBadge>,
      },
      {
        id: "created",
        header: "Created",
        sortValue: (token) => token.createdAt,
        cell: (token) => <SdkTimestamp value={token.createdAt} />,
      },
      {
        id: "expires",
        header: "Expires",
        sortValue: (token) => token.expiresAt,
        cell: (token) => <Expiry value={token.expiresAt} />,
      },
      {
        id: "lastUsed",
        header: "Last used",
        sortValue: (token) => token.lastUsedAt,
        cell: (token) =>
          token.lastUsedAt ? <SdkTimestamp value={token.lastUsedAt} /> : <span className="text-muted-foreground">Never</span>,
      },
      {
        id: "actions",
        header: "Actions",
        hideHeader: true,
        className: "w-12 text-right",
        cell: (token) => {
          const name = names.get(token.id) ?? token.description;
          return (
            <SdkConfirmDialog
              trigger={<Trash2 className="size-4" aria-hidden="true" />}
              triggerLabel={`Revoke token ${name}`}
              triggerClassName={sdkButtonClass("ghost", "icon", "text-destructive")}
              title={`Revoke ${name}?`}
              description="CLI calls with this token fail immediately. This cannot be undone."
              confirmLabel="Revoke forever"
              agentConfirmation={`Revokes the ${token.kind} token ${name}; CLI calls that use it fail immediately`}
              pendingAnnouncement="Revoking token"
              onConfirm={() => revokeToken(token.id).catch(() => undefined)}
            />
          );
        },
      },
    ];
  }, [tokens, revokeToken]);

  return (
    <div className="flex flex-col gap-6">
      <div>
        <h1 className="text-2xl font-semibold tracking-tight">Personal access tokens</h1>
        <p className="text-muted-foreground">Create and revoke credentials for the Pulumi, Terraform and OpenTofu CLIs.</p>
      </div>

      <section aria-labelledby="cli-token-create" className={cn(sdkCardClass, "flex flex-col gap-4 p-6")}>
        <div className="flex flex-col gap-1">
          <h2 id="cli-token-create" className="font-semibold">Get a CLI token</h2>
          <p className="text-sm text-muted-foreground">
            Create a 24-hour token bound to your current identity. The token is shown only once.
          </p>
        </div>
        <p className="text-sm">
          Use it with <code className="font-mono">pulumi login</code>, <code className="font-mono">terraform login</code> or{" "}
          <code className="font-mono">tofu login</code> from your terminal.
        </p>
        <div>
          <Button
            ref={createTriggerRef}
            onClick={() => mintCli.mutate()}
            disabled={mintCli.isPending}
            className={sdkButtonClass("primary", "md")}
          >
            <KeyRound className="size-4" aria-hidden="true" />
            Create CLI token
          </Button>
        </div>
      </section>

      <section aria-labelledby="cli-token-use" className={cn(sdkCardClass, "flex flex-col gap-4 p-6")}>
        <div className="flex flex-col gap-1">
          <h2 id="cli-token-use" className="font-semibold">Use a CLI token</h2>
          <p className="text-sm text-muted-foreground">
            Add these lines to your shell profile (<code className="font-mono">~/.zshrc</code> or{" "}
            <code className="font-mono">~/.bashrc</code>) so Pulumi uses this statedb instance and prints links to
            this console.
          </p>
        </div>
        <Command value={`export PULUMI_BACKEND_URL=${pulumiUrl}\nexport PULUMI_CONSOLE_DOMAIN=${host}`} />
        <p className="text-sm text-muted-foreground">Then export the token you copied in your shell and log in.</p>
        <div className="flex flex-col gap-3">
          <Command value="export PULUMI_ACCESS_TOKEN=<your-token>" />
          <Command value="pulumi login" />
        </div>
      </section>

      <section aria-labelledby="tf-token-use" className={cn(sdkCardClass, "flex flex-col gap-4 p-6")}>
        <div className="flex flex-col gap-1">
          <h2 id="tf-token-use" className="font-semibold">Use a token with Terraform or OpenTofu</h2>
          <p className="text-sm text-muted-foreground">
            Pulumi, Terraform and OpenTofu share one token. Log in, or export it for the host.
          </p>
        </div>
        <div className="flex flex-col gap-3">
          <Command value={`terraform login ${host}`} />
          <Command value={`tofu login ${host}`} />
          {tokenVariable ? (
            <Command value={`export ${tokenVariable}=<your-token>`} />
          ) : (
            <Command value={terraformCredentialsBlock(host)} />
          )}
        </div>
      </section>

      <section aria-labelledby="token-list" className="flex flex-col gap-3">
        <div>
          <h2 id="token-list" className="text-lg font-semibold">Tokens</h2>
          <p className="text-sm text-muted-foreground">Revocation takes effect immediately.</p>
        </div>
        {query.isLoading && <TokenTableSkeleton />}
        {query.isError && (
          <SdkLoadError
            title="Could not load tokens"
            retryLabel="Retry loading tokens"
            error={query.error}
            onRetry={() => void query.refetch()}
          />
        )}
        {query.isSuccess && (
          <SdkDataTable
            label="Tokens"
            noun="tokens"
            rows={query.data}
            rowKey={(token) => token.id}
            columns={columns}
            emptyTitle="No tokens yet"
            emptyDescription="Create a 24-hour CLI token above when you need one."
          />
        )}
      </section>

      <OneTimeTokenDialog
        rawToken={rawToken}
        finalFocus={() => createTriggerRef.current}
        onClose={() => setRawToken(null)}
      />
    </div>
  );
}

// Append the id tail so prefix descriptions like "deploy" and "deploy prod" do not collide.
export function tokenNames(tokens: ApiToken[]): Map<string, string> {
  return new Map(
    tokens.map((token) => [token.id, `${token.description} #${token.id.slice(-8)}`]),
  );
}

function Expiry({ value }: { value: string }) {
  const state = expirationState(value);
  if (state === "expired") return <SdkToneBadge tone="destructive">Expired</SdkToneBadge>;
  if (state === "expiring") return <SdkToneBadge tone="warning">{formatDistanceToNow(new Date(value))}</SdkToneBadge>;
  return <SdkTimestamp value={value} />;
}

function Command({ value }: { value: string }) {
  return (
    <code className="overflow-x-auto rounded-md border bg-muted px-3 py-2 font-mono text-sm whitespace-pre">
      {value}
    </code>
  );
}

function TokenTableSkeleton() {
  return (
    <div className={cn(sdkCardClass, "flex flex-col gap-2 p-4")}>
      <SdkSkeleton className="h-8 w-full" />
      <SdkSkeleton className="h-12 w-full" />
      <SdkSkeleton className="h-12 w-full" />
    </div>
  );
}

export function expirationState(value: string, now = Date.now()) {
  const remaining = new Date(value).getTime() - now;
  if (remaining <= 0) return "expired";
  if (remaining < 7_200_000) return "expiring";
  return "active";
}
