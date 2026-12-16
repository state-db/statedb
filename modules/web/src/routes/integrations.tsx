import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { ExternalLink, GitPullRequest, Unplug } from "lucide-react";
import { useEffect, useRef, useState } from "react";
import { toast } from "@ui-sdk/react/toast";
import { Button } from "@ui-sdk/react/button";

import {
  SdkCallout,
  SdkConfirmDialog,
  SdkLoadError,
  SdkSkeleton,
  SdkTextField,
  SdkToneBadge,
  type SdkCalloutTone,
} from "@/components/sdk/controls";
import { sdkButtonClass, sdkCardClass } from "@/components/sdk/styles";
import { api, type CurrentUser } from "@/lib/api";
import { cn } from "@/lib/utils";

type IntegrationUser = Pick<CurrentUser, "siteAdmin" | "organizations">;

export function canManageIntegrations(user: IntegrationUser) {
  return user.siteAdmin || user.organizations.some((org) => org.role === "owner");
}

export function canManageOrg(user: IntegrationUser, name: string | null) {
  return Boolean(name && (user.siteAdmin || user.organizations.some((org) => org.name === name && org.role === "owner")));
}

const SETUP_DISABLED = "Set STATEDB_REPORTS_PUBLIC_BASE_URL and restart state-db to connect GitHub.";

export type ConnectionNotice = { tone: SdkCalloutTone; message: string };

export function connectionNotice(result?: string): ConnectionNotice | null {
  switch (result) {
    case "connected":
      return { tone: "info", message: "GitHub connected. Future completed runs can publish PR reports." };
    case "installation-updated":
      return {
        tone: "info",
        message: "GitHub installation updated. Existing connections are checked below; select Connect GitHub to link a new installation.",
      };
    case "registered":
      return { tone: "info", message: "GitHub App created. Connect an organization below." };
    case "denied":
      return { tone: "warning", message: "GitHub authorization was cancelled. Nothing was connected." };
    case "installation-pending":
      return { tone: "warning", message: "The GitHub installation needs approval. After approval, select Connect GitHub again." };
    case "restart":
      return { tone: "warning", message: "The GitHub App changed during setup. Select Connect GitHub again." };
    case "verification-failed":
      return {
        tone: "destructive",
        message: "Could not verify GitHub access. Use an account with access to the installation and select Connect GitHub again.",
      };
    default:
      return null;
  }
}

export function IntegrationsPage({
  user,
  selectedOrg,
  onSelectOrg,
  github,
  org,
}: {
  user: CurrentUser;
  selectedOrg: string | null;
  onSelectOrg: (org: string) => void;
  github?: string;
  org?: string;
}) {
  const queryClient = useQueryClient();
  const [githubOrganization, setGithubOrganization] = useState("");
  const restoredOrg = useRef(false);
  useEffect(() => {
    if (!restoredOrg.current && org && canManageOrg(user, org)) {
      restoredOrg.current = true;
      onSelectOrg(org);
    }
  }, [org, user, onSelectOrg]);
  const allowed = canManageOrg(user, selectedOrg);
  const appQuery = useQuery({
    queryKey: ["github-app", user.siteAdmin ? "site" : selectedOrg],
    queryFn: () => user.siteAdmin ? api.admin.github.status() : api.orgs.vcs.app(selectedOrg!),
    enabled: user.siteAdmin || allowed,
  });
  const connectionsQuery = useQuery({
    queryKey: ["vcs-connections", selectedOrg],
    queryFn: () => api.orgs.vcs.connections(selectedOrg!),
    enabled: allowed && Boolean(appQuery.data?.configured),
  });
  const createApp = useMutation({
    mutationFn: () => api.admin.github.manifest(githubOrganization),
    onSuccess: submitManifest,
    meta: { errorToast: true },
  });
  const connect = useMutation({
    mutationFn: (organization: string) => api.orgs.vcs.connect(organization),
    onSuccess: ({ url }) => window.location.assign(url),
    meta: { errorToast: true },
  });
  const disconnect = useMutation({
    mutationFn: (organization: string) => api.orgs.vcs.disconnect(organization),
    onSuccess: async (_, organization) => {
      await queryClient.invalidateQueries({ queryKey: ["vcs-connections", organization] });
      toast.success(`GitHub disconnected from ${organization}`);
    },
    meta: { errorToast: true },
  });
  const app = appQuery.data;
  const connection = connectionsQuery.data?.find((c) => c.enabled);
  const notice = connectionNotice(github);

  return (
    <div className="flex flex-col gap-6">
      <div className="flex flex-col gap-1">
        <h1 className="text-2xl font-semibold tracking-tight">Integrations</h1>
        <p className="text-sm text-muted-foreground">Connect GitHub pull requests to state-db previews.</p>
      </div>
      {notice && (
        <SdkCallout tone={notice.tone} title={`GitHub setup${org ? ` · ${org}` : ""}`}>
          {notice.message}
        </SdkCallout>
      )}
      {!user.siteAdmin && !allowed ? (
        <SdkCallout title="Select an organization">Select an organization you own to connect GitHub.</SdkCallout>
      ) : appQuery.error ? (
        <SdkLoadError
          title="Could not load the GitHub App"
          error={appQuery.error}
          onRetry={() => void appQuery.refetch()}
          retryLabel="Retry loading the GitHub App"
        />
      ) : appQuery.isLoading ? (
        <SdkSkeleton className="h-56 w-full" />
      ) : app && !app.setupEnabled && !app.configured ? (
        <SdkCallout tone="warning" title="GitHub setup is disabled">{SETUP_DISABLED}</SdkCallout>
      ) : !app?.configured ? (
        <section aria-label="Set up the GitHub App" className={cn(sdkCardClass, "flex flex-col gap-4 p-4 sm:p-6")}>
          <div className="flex flex-col gap-1">
            <h2 className="text-base font-semibold">Set up the GitHub App</h2>
            <p className="text-sm text-muted-foreground">Create one App for this state-db deployment.</p>
          </div>
          {user.siteAdmin ? (
            <>
              <SdkTextField
                label="GitHub organization"
                value={githubOrganization}
                onValueChange={setGithubOrganization}
                placeholder="acme"
                description="Leave blank to create the App under your personal GitHub account."
                className="max-w-md"
              />
              <div>
                <Button
                  disabled={createApp.isPending}
                  onClick={() => createApp.mutate()}
                  className={sdkButtonClass("primary")}
                >
                  <GitPullRequest className="size-4" aria-hidden="true" />
                  Create GitHub App
                </Button>
              </div>
            </>
          ) : (
            <p className="text-sm">A site administrator must create the GitHub App first.</p>
          )}
        </section>
      ) : (
        <section aria-label="GitHub connection" className={cn(sdkCardClass, "flex flex-col gap-4 p-4 sm:p-6")}>
          <div className="flex flex-col gap-1">
            <h2 className="text-base font-semibold">GitHub{selectedOrg ? ` · ${selectedOrg}` : ""}</h2>
            <p className="text-sm text-muted-foreground">
              App: {app.slug}. Choose repository access on GitHub; state-db completes the connection when you return.
            </p>
          </div>
          <div className="flex flex-col gap-3 text-sm">
            {!allowed ? (
              <p>Select an organization you own to connect GitHub.</p>
            ) : connectionsQuery.isLoading ? (
              <SdkSkeleton className="h-20 w-full" />
            ) : connectionsQuery.error ? (
              <SdkLoadError
                title="Could not load the connection"
                error={connectionsQuery.error}
                onRetry={() => void connectionsQuery.refetch()}
                retryLabel="Retry loading the connection"
              />
            ) : connection ? (
              <>
                <div>
                  <SdkToneBadge tone={connection.error ? "warning" : "success"}>
                    {connection.error ? "Needs attention" : "Connected"}
                  </SdkToneBadge>
                </div>
                {connection.error ? (
                  <SdkCallout tone="warning" title="Check GitHub access">{connection.error}</SdkCallout>
                ) : (
                  <dl className="grid grid-cols-[auto_1fr] gap-x-4 gap-y-1">
                    <dt className="text-muted-foreground">Account</dt>
                    <dd>{connection.accountLogin}</dd>
                    <dt className="text-muted-foreground">Access</dt>
                    <dd>{connection.repositorySelection === "all" ? "All repositories" : "Selected repositories"}</dd>
                  </dl>
                )}
              </>
            ) : (
              <p>No GitHub account connected.{app.setupEnabled ? "" : ` ${SETUP_DISABLED}`}</p>
            )}
          </div>
          <div className="flex flex-wrap gap-2">
            {allowed && connectionsQuery.isSuccess && app.setupEnabled && (!connection || connection.error) && (
              <Button
                disabled={connect.isPending || disconnect.isPending}
                onClick={() => connect.mutate(selectedOrg!)}
                className={sdkButtonClass("primary")}
              >
                <GitPullRequest className="size-4" aria-hidden="true" />
                {connection ? "Reconnect GitHub" : "Connect GitHub"}
              </Button>
            )}
            {connection?.managementUrl && (
              <a href={connection.managementUrl} target="_blank" rel="noreferrer" className={sdkButtonClass("outline")}>
                Manage repositories
                <ExternalLink className="size-4" aria-hidden="true" />
              </a>
            )}
            {allowed && connection && selectedOrg && (
              <SdkConfirmDialog
                trigger={<><Unplug className="size-4" aria-hidden="true" />Disconnect</>}
                triggerLabel={`Disconnect GitHub from ${selectedOrg}`}
                triggerDisabled={disconnect.isPending || connect.isPending}
                title={`Disconnect GitHub from ${selectedOrg}?`}
                description="Completed runs stop publishing pull request reports for this organization. The GitHub App stays installed on GitHub; connect again to resume."
                confirmLabel="Remove connection"
                agentConfirmation={`Disconnects GitHub from ${selectedOrg}; pull request reports stop until it is connected again`}
                pendingAnnouncement="Disconnecting GitHub"
                onConfirm={() => disconnect.mutateAsync(selectedOrg).catch(() => undefined)}
              />
            )}
            {user.siteAdmin && app.htmlUrl && (
              <a href={app.htmlUrl} target="_blank" rel="noreferrer" className={sdkButtonClass("ghost")}>
                View App
                <ExternalLink className="size-4" aria-hidden="true" />
              </a>
            )}
          </div>
        </section>
      )}
    </div>
  );
}

function submitManifest(submission: { actionUrl: string; manifest: string }) {
  const form = document.createElement("form");
  form.method = "post";
  form.action = submission.actionUrl;
  const manifest = document.createElement("input");
  manifest.type = "hidden";
  manifest.name = "manifest";
  manifest.value = submission.manifest;
  form.append(manifest);
  document.body.append(form);
  form.submit();
}
