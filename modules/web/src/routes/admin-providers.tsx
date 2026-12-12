import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import {
  AlertDialog,
  AlertDialogBackdrop,
  AlertDialogClose,
  AlertDialogContent,
  AlertDialogDescription,
  AlertDialogTitle,
} from "@ui-sdk/react/alert-dialog";
import { toast } from "@ui-sdk/react/toast";
import { Pencil, Plus } from "lucide-react";
import { useMemo, useState } from "react";

import {
  SdkCopyButton,
  SdkDataTable,
  SdkFormDialog,
  SdkInfoTooltip,
  SdkLoadError,
  SdkPasswordField,
  SdkSkeleton,
  SdkSwitch,
  SdkTextField,
  SdkToneBadge,
  type SdkColumn,
} from "@/components/sdk/controls";
import { sdkButtonClass, sdkCardClass, sdkDialogBackdropClass, sdkDialogContentClass } from "@/components/sdk/styles";
import { useUnauthorizedRedirect } from "@/hooks/useUnauthorizedRedirect";
import { api, type OidcProvider, type OidcProviderWrite, UnauthorizedError } from "@/lib/api";
import { cn } from "@/lib/utils";

const PROVIDERS_KEY = ["admin", "providers"] as const;
const NAME_PATTERN = /^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$/;

export type ProviderForm = {
  name: string;
  issuerUrl: string;
  clientId: string;
  clientSecret: string;
  scopes: string;
};

export function AdminProvidersPage() {
  const queryClient = useQueryClient();
  // The last enabled provider shows as off while its disable is awaiting confirmation.
  const [confirmDisable, setConfirmDisable] = useState<OidcProvider | null>(null);
  const query = useQuery({
    queryKey: PROVIDERS_KEY,
    queryFn: api.admin.providers.list,
    retry: (count, error) => !(error instanceof UnauthorizedError) && count < 2,
  });
  const unauthorized = useUnauthorizedRedirect(query.error);

  const toggle = useMutation({
    mutationFn: ({ provider, enabled }: { provider: OidcProvider; enabled: boolean }) =>
      api.admin.providers.update(provider.id, { enabled }),
    // Show the new state at once; the refetch below restores the server's value if the change fails.
    onMutate: ({ provider, enabled }) => {
      queryClient.setQueryData<OidcProvider[]>(PROVIDERS_KEY, (providers = []) =>
        providers.map((item) => (item.id === provider.id ? { ...item, enabled } : item)),
      );
    },
    onSuccess: (provider) => {
      toast.success(provider.enabled ? `${provider.name} enabled` : `${provider.name} disabled`);
    },
    onError: (error) => toast.error(errorMessage(error)),
    onSettled: () => void queryClient.invalidateQueries({ queryKey: PROVIDERS_KEY }),
  });
  const toggleProvider = toggle.mutate;

  const providers = query.data;
  const columns = useMemo<SdkColumn<OidcProvider>[]>(() => {
    const enabledCount = (providers ?? []).filter((provider) => provider.enabled).length;
    return [
      {
        id: "name",
        header: "Name",
        sortValue: (provider) => provider.name,
        cell: (provider) => (
          <div className="flex items-center gap-2">
            <span className="font-medium">{provider.name}</span>
            {provider.envManaged && (
              <SdkInfoTooltip
                label={`Why ${provider.name} is read-only`}
                content="Environment configuration wins on every boot, so this provider is read-only."
              >
                <SdkToneBadge>env-managed</SdkToneBadge>
              </SdkInfoTooltip>
            )}
          </div>
        ),
      },
      {
        id: "issuer",
        header: "Issuer URL",
        cell: (provider) => (
          <span className="block max-w-72 truncate" title={provider.issuerUrl}>
            {provider.issuerUrl}
          </span>
        ),
      },
      {
        id: "client",
        header: "Client ID",
        cell: (provider) => (
          <code className="block max-w-56 truncate text-xs" title={provider.clientId}>
            {provider.clientId}
          </code>
        ),
      },
      {
        id: "callback",
        header: "Callback URL",
        cell: (provider) => {
          const value = callbackUrl(provider);
          return (
            <div className="flex max-w-80 items-center gap-1">
              <code className="truncate text-xs" title={value}>
                {value}
              </code>
              <SdkCopyButton
                value={value}
                label={`Copy callback URL for ${provider.name}`}
                toastMessage="Callback URL copied"
              />
            </div>
          );
        },
      },
      {
        id: "enabled",
        header: "Enabled",
        cell: (provider) => (
          <SdkSwitch
            label={`Enable ${provider.name}`}
            hideLabel
            checked={provider.enabled && confirmDisable?.id !== provider.id}
            disabled={provider.envManaged}
            onCheckedChange={(enabled) => {
              if (!enabled && provider.enabled && enabledCount === 1) {
                setConfirmDisable(provider);
                return;
              }
              toggleProvider({ provider, enabled });
            }}
          />
        ),
      },
      {
        id: "actions",
        header: "Actions",
        hideHeader: true,
        className: "w-12 text-right",
        cell: (provider) => (provider.envManaged ? null : <ProviderDialog provider={provider} />),
      },
    ];
  }, [providers, confirmDisable, toggleProvider]);

  if (unauthorized) return null;

  return (
    <div className="flex flex-col gap-6">
      <div className="flex flex-wrap items-end justify-between gap-3">
        <div>
          <h1 className="text-2xl font-semibold tracking-tight">OIDC providers</h1>
          <p className="text-sm text-muted-foreground">
            Manage the identity providers users can use to sign in to the console.
          </p>
        </div>
        <ProviderDialog provider={null} />
      </div>

      {query.isLoading && (
        <div className={cn(sdkCardClass, "flex flex-col gap-2 p-4")}>
          <SdkSkeleton className="h-8 w-full" />
          <SdkSkeleton className="h-12 w-full" />
          <SdkSkeleton className="h-12 w-full" />
        </div>
      )}
      {query.isError && !unauthorized && (
        <SdkLoadError
          title="Could not load OIDC providers"
          retryLabel="Retry loading providers"
          error={query.error}
          onRetry={() => void query.refetch()}
        />
      )}
      {query.isSuccess && (
        <SdkDataTable
          label="OIDC providers"
          noun="providers"
          rows={query.data}
          rowKey={(provider) => provider.id}
          columns={columns}
          filter={{
            label: "Filter providers",
            placeholder: "Filter providers",
            matches: (provider, needle) => provider.name.toLowerCase().includes(needle),
          }}
          emptyTitle="No OIDC providers"
          emptyDescription="Add a provider to enable OIDC sign-in."
        />
      )}

      <AlertDialog
        open={confirmDisable !== null}
        onOpenChange={(open) => {
          if (!open) setConfirmDisable(null);
        }}
      >
        <AlertDialogBackdrop className={sdkDialogBackdropClass} />
        <AlertDialogContent className={sdkDialogContentClass}>
          <AlertDialogTitle className="text-lg font-semibold">Disable the last OIDC provider?</AlertDialogTitle>
          <AlertDialogDescription className="mt-1 text-sm text-muted-foreground">
            Users will no longer be able to sign in with OIDC. Only break-glass access will remain until a provider
            is enabled again.
          </AlertDialogDescription>
          <div className="mt-5 flex flex-wrap justify-end gap-2">
            <AlertDialogClose className={sdkButtonClass("outline")}>Cancel</AlertDialogClose>
            <AlertDialogClose
              value="confirm"
              action={() => {
                if (confirmDisable) toggleProvider({ provider: confirmDisable, enabled: false });
              }}
              data-agent-confirm={`Disables ${confirmDisable?.name ?? "the provider"}, the last enabled OIDC provider; only break-glass sign-in remains`}
              className={sdkButtonClass("destructive")}
            >
              Disable provider
            </AlertDialogClose>
          </div>
        </AlertDialogContent>
      </AlertDialog>
    </div>
  );
}

function ProviderDialog({ provider }: { provider: OidcProvider | null }) {
  const queryClient = useQueryClient();
  const editing = provider !== null;
  const [values, setValues] = useState<ProviderForm>(() => formValues(provider));
  const [submitted, setSubmitted] = useState(false);
  const errors = submitted ? providerErrors(values, editing) : {};
  const mutation = useMutation({
    mutationFn: (form: ProviderForm) => {
      const body = providerWrite(form, editing);
      return provider ? api.admin.providers.update(provider.id, body) : api.admin.providers.create(body);
    },
    onSuccess: (saved) => {
      void queryClient.invalidateQueries({ queryKey: PROVIDERS_KEY });
      toast.success(`${saved.name} ${editing ? "updated" : "added"}`);
    },
    onError: (error) => toast.error(errorMessage(error)),
  });
  const set = (field: keyof ProviderForm) => (value: string) => setValues((current) => ({ ...current, [field]: value }));

  return (
    <SdkFormDialog
      trigger={
        editing ? (
          <Pencil className="size-4" aria-hidden="true" />
        ) : (
          <>
            <Plus className="size-4" aria-hidden="true" />
            Add provider
          </>
        )
      }
      triggerLabel={provider ? `Edit ${provider.name}` : undefined}
      triggerClassName={editing ? sdkButtonClass("ghost", "icon") : undefined}
      title={provider ? `Edit ${provider.name}` : "Add an OIDC provider"}
      description={
        editing
          ? "Update the connection settings. Leave the secret blank to keep it unchanged."
          : "Enter the OIDC application details from your identity provider."
      }
      submitLabel={mutation.isPending ? "Saving…" : editing ? "Save changes" : "Create provider"}
      pending={mutation.isPending}
      onOpenChange={(open) => {
        if (!open) return;
        setValues(formValues(provider));
        setSubmitted(false);
      }}
      onSubmit={async () => {
        setSubmitted(true);
        if (Object.keys(providerErrors(values, editing)).length > 0) return false;
        await mutation.mutateAsync(values);
      }}
    >
      <SdkTextField
        label="Provider name"
        value={values.name}
        onValueChange={set("name")}
        required
        placeholder="company-sso"
        description="Used in the callback URL and cannot contain spaces."
        error={errors.name}
      />
      <SdkTextField
        label="Issuer URL"
        value={values.issuerUrl}
        onValueChange={set("issuerUrl")}
        required
        placeholder="https://id.example.com"
        error={errors.issuerUrl}
      />
      <SdkTextField
        label="Client ID"
        value={values.clientId}
        onValueChange={set("clientId")}
        required
        error={errors.clientId}
      />
      <SdkPasswordField
        label="Client secret"
        value={values.clientSecret}
        onValueChange={set("clientSecret")}
        required={!editing}
        placeholder={editing ? "••• unchanged" : undefined}
        description={editing ? "The saved secret is never returned by the API." : undefined}
        error={errors.clientSecret}
      />
      <SdkTextField
        label="Scopes"
        value={values.scopes}
        onValueChange={set("scopes")}
        required
        placeholder="openid, profile, email"
        description="Comma-separated. The openid scope is required."
        error={errors.scopes}
      />
    </SdkFormDialog>
  );
}

function callbackUrl(provider: OidcProvider) {
  return `${window.location.origin}/api/auth/callback/${provider.name}`;
}

function formValues(provider: OidcProvider | null): ProviderForm {
  return {
    name: provider?.name ?? "",
    issuerUrl: provider?.issuerUrl ?? "",
    clientId: provider?.clientId ?? "",
    clientSecret: "",
    scopes: provider?.scopes.join(", ") ?? "openid, profile, email",
  };
}

export function providerErrors(values: ProviderForm, editing: boolean): Partial<Record<keyof ProviderForm, string>> {
  const errors: Partial<Record<keyof ProviderForm, string>> = {};
  const name = values.name.trim();
  if (!name) errors.name = "Name is required.";
  else if (!NAME_PATTERN.test(name)) errors.name = "Use 1–63 lowercase letters, numbers, or hyphens.";
  const issuer = values.issuerUrl.trim();
  if (!issuer) errors.issuerUrl = "Issuer URL is required.";
  else if (!isHttpUrl(issuer)) errors.issuerUrl = "Enter an absolute HTTP(S) URL.";
  if (!values.clientId.trim()) errors.clientId = "Client ID is required.";
  if (!editing && !values.clientSecret) errors.clientSecret = "Client secret is required.";
  const scopes = parseScopes(values.scopes);
  if (scopes.length === 0) errors.scopes = "At least one scope is required.";
  else if (!scopes.includes("openid")) errors.scopes = "Scopes must include openid.";
  return errors;
}

export function parseScopes(value: string) {
  return [...new Set(value.split(",").map((scope) => scope.trim()).filter(Boolean))];
}

export function isHttpUrl(value: string) {
  try {
    const url = new URL(value);
    return (url.protocol === "https:" || url.protocol === "http:") && Boolean(url.hostname);
  } catch {
    return false;
  }
}

export function providerWrite(values: ProviderForm, editing: boolean): OidcProviderWrite {
  return {
    name: values.name.trim(),
    issuerUrl: values.issuerUrl.trim(),
    clientId: values.clientId.trim(),
    clientSecret: values.clientSecret || undefined,
    scopes: parseScopes(values.scopes),
    ...(!editing && { enabled: false }),
  };
}

function errorMessage(error: unknown) {
  return error instanceof Error && error.message !== "" ? error.message : "The provider could not be saved.";
}
