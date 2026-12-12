import { FormEvent, useMemo, useState } from "react";
import { useQuery } from "@tanstack/react-query";
import { Button } from "@ui-sdk/react/button";
import { Field, FieldError, FieldLabel } from "@ui-sdk/react/field";
import {
  PasswordInput,
  PasswordInputControl,
  PasswordInputToggle,
} from "@ui-sdk/react/password-input";
import { Eye, EyeOff, Loader2 } from "lucide-react";

import { BrandMark } from "@/components/brand/BrandMark";
import { SdkCallout, SdkLoadError, SdkSkeleton } from "@/components/sdk/controls";
import { focusRing, sdkButtonClass, sdkInputGroupClass } from "@/components/sdk/styles";
import { api } from "@/lib/api";
import { cn } from "@/lib/utils";

export function LoginPage() {
  const searchParams = useMemo(
    () => new URLSearchParams(window.location.search),
    [],
  );
  const returnTo = safeReturnTo(searchParams.get("returnTo"));
  const failedProvider =
    searchParams.get("provider") ??
    searchParams.get("errorProvider") ??
    searchParams.get("error_provider");

  const providersQuery = useQuery({
    queryKey: ["auth", "providers"],
    queryFn: api.auth.providers.list,
  });

  return (
    <main className="flex min-h-full items-center justify-center bg-background p-4 sm:p-6">
      <section
        aria-labelledby="login-title"
        className="flex w-full max-w-sm flex-col gap-6 rounded-xl border bg-card p-6 text-card-foreground shadow-sm"
      >
        <header className="flex flex-col items-center gap-1.5 text-center">
          <BrandMark className="mb-2 h-12 w-12" />
          <div className="text-sm font-semibold text-muted-foreground">
            state<span className="text-[var(--tide-deep)] dark:text-[var(--tide-lit)]">db</span>
          </div>
          <h1 id="login-title" className="text-xl font-semibold tracking-tight">
            Sign in to statedb
          </h1>
          <p className="text-sm text-muted-foreground">
            Use your configured identity provider to open the console.
          </p>
        </header>
        <div className="flex flex-col gap-4">
          {failedProvider && (
            <SdkCallout tone="destructive" title="Sign-in failed">
              Sign-in failed at {failedProvider}.
            </SdkCallout>
          )}

          {providersQuery.isLoading && <ProviderSkeleton />}

          {providersQuery.isError && (
            <SdkLoadError
              title="Could not load sign-in providers"
              retryLabel="Retry loading sign-in providers"
              error={providersQuery.error}
              onRetry={() => void providersQuery.refetch()}
            />
          )}

          {providersQuery.isSuccess &&
            (providersQuery.data.providers.length > 0 ? (
              <ul aria-label="Sign-in providers" className="flex flex-col gap-2">
                {providersQuery.data.providers.map((provider) => (
                  <li key={provider.name}>
                    <Button
                      render={
                        <a
                          href={providerLoginUrl(provider.name, returnTo)}
                          referrerPolicy="no-referrer"
                        />
                      }
                      className={sdkButtonClass("outline", "md", "w-full justify-center")}
                    >
                      {provider.displayName || provider.name}
                    </Button>
                  </li>
                ))}
              </ul>
            ) : providersQuery.data.breakGlass ? (
              <BreakGlassForm returnTo={returnTo} />
            ) : (
              <SdkCallout title="No sign-in methods available">
                Configure an OIDC provider to sign in, or set
                STATEDB_LOCAL_GLASS_PASSWORD_HASH to enable break-glass access.
              </SdkCallout>
            ))}
        </div>
      </section>
    </main>
  );
}

function ProviderSkeleton() {
  return (
    <div className="flex flex-col gap-2">
      <SdkSkeleton className="h-9 w-full" />
      <SdkSkeleton className="h-9 w-full" />
    </div>
  );
}

function BreakGlassForm({ returnTo }: { returnTo: string }) {
  const [password, setPassword] = useState("");
  const [submitting, setSubmitting] = useState(false);
  const [failed, setFailed] = useState(false);

  async function onSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (password.length === 0) {
      return;
    }
    setSubmitting(true);
    setFailed(false);
    try {
      await api.auth.breakGlass(password);
      window.location.assign(returnTo);
    } catch {
      setFailed(true);
      setSubmitting(false);
    }
  }

  return (
    <form className="flex flex-col gap-4" onSubmit={(event) => void onSubmit(event)}>
      <SdkCallout tone="warning" title="No OIDC providers are enabled">
        Break-glass sign-in accepts the operator password from localhost only,
        unless remote access was explicitly allowed at deploy time.
      </SdkCallout>

      {failed && (
        <SdkCallout tone="destructive" title="Sign-in failed">
          Wrong password, or break-glass is not available from this address.
        </SdkCallout>
      )}

      <Field className="flex flex-col gap-1.5">
        <FieldLabel className="text-sm font-medium">Password</FieldLabel>
        <PasswordInput
          name="password"
          required
          value={password}
          onValueChange={(value) => setPassword(value)}
          className={cn(sdkInputGroupClass, "h-9 text-sm has-[[aria-invalid=true]]:border-destructive")}
        >
          <PasswordInputControl className="w-full min-w-0 bg-transparent text-sm text-foreground outline-none" />
          <PasswordInputToggle
            aria-label="Show password"
            className={cn(
              "inline-flex size-6 items-center justify-center rounded text-muted-foreground hover:text-foreground cursor-pointer",
              focusRing,
            )}
          >
            {(state) =>
              state.visible ? (
                <EyeOff className="size-4" aria-hidden="true" />
              ) : (
                <Eye className="size-4" aria-hidden="true" />
              )
            }
          </PasswordInputToggle>
        </PasswordInput>
        <FieldError match="valueMissing" className="text-xs text-destructive">
          Enter the operator password.
        </FieldError>
      </Field>
      <Button
        type="submit"
        disabled={submitting}
        className={sdkButtonClass("primary", "md", "w-full justify-center")}
      >
        {submitting && <Loader2 className="size-4 animate-spin" aria-hidden="true" />}
        Sign in
      </Button>
    </form>
  );
}

const CLI_LOGIN_PATH = "/api/auth/cli-login";

// Browsers read "/\host" as "//host", so compare the parsed origin, not the string prefix.
export function safeReturnTo(
  value: string | null,
  origin: string = window.location.origin,
): string {
  if (!value?.startsWith("/") || value.includes("\\")) {
    return "/console";
  }
  let url: URL;
  try {
    url = new URL(value, origin);
  } catch {
    return "/console";
  }
  const allowed =
    url.pathname === "/console" ||
    url.pathname.startsWith("/console/") ||
    url.pathname === CLI_LOGIN_PATH;
  return url.origin === origin && allowed
    ? url.pathname + url.search + url.hash
    : "/console";
}

function providerLoginUrl(provider: string, returnTo: string) {
  const params = new URLSearchParams({ returnTo });
  return `/api/auth/login/${encodeURIComponent(provider)}?${params}`;
}
