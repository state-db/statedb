import { afterEach, describe, expect, mock, spyOn, test } from "bun:test";
import { QueryClientProvider } from "@tanstack/react-query";
import { cleanup, render, screen, waitFor } from "@testing-library/react";
import { createAgent } from "@ui-sdk/react/agent";
import { toast } from "@ui-sdk/react/toast";

import { SdkToaster } from "@/components/sdk/controls";
import { api, type CurrentUser, type GitHubAppStatus, type VcsConnection } from "@/lib/api";
import { createQueryClient } from "@/lib/query-client";
import { IntegrationsPage } from "@/routes/integrations";

let approveConfirm = false;
const agent = createAgent({
  allow: (step) => !step.confirm || approveConfirm,
});

afterEach(() => {
  cleanup();
  mock.restore();
  toast.dismiss();
  window.localStorage.clear();
  approveConfirm = false;
});

const OWNER: CurrentUser = {
  id: "u-owner",
  iss: "https://issuer.test",
  sub: "owner",
  email: "owner@example.test",
  name: "Owner",
  siteAdmin: false,
  organizations: [
    { name: "acme", displayName: "Acme", role: "owner" },
    { name: "beta", displayName: "Beta", role: "member" },
  ],
};

const SITE_ADMIN: CurrentUser = { ...OWNER, id: "u-admin", siteAdmin: true, organizations: [] };

const APP: GitHubAppStatus = {
  setupEnabled: true,
  configured: true,
  slug: "state-db-acme",
  owner: "acme",
  htmlUrl: "https://github.com/apps/state-db-acme",
  installationUrl: null,
};

const CONNECTION: VcsConnection = {
  id: "c1",
  kind: "github",
  host: "github.com",
  installationId: 42,
  enabled: true,
  version: 1,
  accountLogin: "acme-gh",
  repositorySelection: "all",
  managementUrl: "https://github.com/settings/installations/42",
  error: null,
};

function renderPage({
  user = OWNER,
  selectedOrg = "acme",
  app = APP,
  connections = [CONNECTION],
  connectionsError,
  github,
}: {
  user?: CurrentUser;
  selectedOrg?: string | null;
  app?: GitHubAppStatus;
  connections?: VcsConnection[];
  connectionsError?: Error;
  github?: string;
} = {}) {
  spyOn(api.orgs.vcs, "app").mockImplementation(() => Promise.resolve(app));
  spyOn(api.admin.github, "status").mockImplementation(() => Promise.resolve(app));
  spyOn(api.orgs.vcs, "connections").mockImplementation(() =>
    connectionsError ? Promise.reject(connectionsError) : Promise.resolve(connections));
  const client = createQueryClient({ retry: false });
  render(
    <QueryClientProvider client={client}>
      <IntegrationsPage user={user} selectedOrg={selectedOrg} onSelectOrg={() => {}} github={github} />
      <SdkToaster />
    </QueryClientProvider>,
  );
}

function namedControls() {
  const entries = agent
    .snapshot()
    .filter((entry) => !entry.offPage && entry.component !== "more" && entry.component !== "closed");
  for (const entry of entries) {
    expect(entry.label, `${entry.component} ${entry.ref} has no name`).toBeTruthy();
  }
  return entries.map((entry) => entry.label);
}

describe("Integrations page", () => {
  test("shows a connected organization and names its controls", async () => {
    renderPage();
    await screen.findByText("acme-gh");

    const labels = namedControls();
    expect(labels).toContain("Disconnect GitHub from acme");
    expect(new Set(labels).size, "control names are unique").toBe(labels.length);
    expect(screen.getByText("Connected")).toBeTruthy();
    expect(screen.getByText("All repositories")).toBeTruthy();
    expect(screen.getByRole("link", { name: "Manage repositories" }).getAttribute("href")).toBe(CONNECTION.managementUrl);
    expect(screen.queryByRole("button", { name: "Connect GitHub" })).toBeNull();
  });

  test("disconnects only after the person approves", async () => {
    const disconnect = spyOn(api.orgs.vcs, "disconnect").mockImplementation(() => Promise.resolve());
    renderPage();
    await screen.findByText("acme-gh");

    const steps = [{ ref: "Disconnect GitHub from acme", action: "press", args: ["Remove connection"] }];
    expect((await agent.act({ steps })).ok).toBe(false);
    expect(disconnect).not.toHaveBeenCalled();

    approveConfirm = true;
    const confirmed = await agent.act({ steps });
    expect(confirmed.ok, confirmed.error?.message).toBe(true);
    await waitFor(() => expect(disconnect).toHaveBeenCalledTimes(1));
    expect(disconnect.mock.calls[0][0]).toBe("acme");
    expect(await screen.findByText("GitHub disconnected from acme")).toBeTruthy();
  });

  test("cancel keeps the connection", async () => {
    const disconnect = spyOn(api.orgs.vcs, "disconnect").mockImplementation(() => Promise.resolve());
    renderPage();
    const trigger = await screen.findByRole("button", { name: "Disconnect GitHub from acme" });

    trigger.click();
    expect(await screen.findByRole("alertdialog", { name: "Disconnect GitHub from acme?" })).toBeTruthy();
    screen.getByRole("button", { name: "Cancel" }).click();
    await waitFor(() => expect(screen.queryByRole("alertdialog")).toBeNull());
    expect(disconnect).not.toHaveBeenCalled();
  });

  test("connects an organization without a connection", async () => {
    const connect = spyOn(api.orgs.vcs, "connect").mockImplementation(() => Promise.reject(new Error("GitHub is unavailable")));
    renderPage({ connections: [] });
    await screen.findByText("No GitHub account connected.");

    const result = await agent.act({ steps: [{ ref: "Connect GitHub", action: "press" }] });
    expect(result.ok, result.error?.message).toBe(true);
    await waitFor(() => expect(connect).toHaveBeenCalledWith("acme"));
    expect(await screen.findByText("GitHub is unavailable")).toBeTruthy();
  });

  test("offers reconnect and disconnect when access needs attention", async () => {
    renderPage({ connections: [{ ...CONNECTION, error: "The installation was suspended." }] });
    expect(await screen.findByText("The installation was suspended.")).toBeTruthy();
    expect(screen.getByText("Needs attention")).toBeTruthy();
    expect(screen.getByRole("button", { name: "Reconnect GitHub" })).toBeTruthy();
    expect(screen.getByRole("button", { name: "Disconnect GitHub from acme" })).toBeTruthy();
  });

  test("shows no connection controls for an organization the user does not own", async () => {
    renderPage({ selectedOrg: "beta" });
    await screen.findByText("Select an organization you own to connect GitHub.");
    expect(screen.queryByText("A site administrator must create the GitHub App first.")).toBeNull();
    expect(screen.queryByRole("button", { name: /connect/i })).toBeNull();
  });

  test("hides Connect GitHub when the connection fails to load", async () => {
    renderPage({ connectionsError: new Error("GitHub is unavailable") });
    await screen.findByText("Could not load the connection");
    expect(screen.queryByRole("button", { name: "Connect GitHub" })).toBeNull();
  });

  test("shows the GitHub callback notice", async () => {
    renderPage({ github: "connected" });
    const notice = await screen.findByText("GitHub connected. Future completed runs can publish PR reports.");
    expect(notice.closest('[role="alert"]')).toBeNull();
  });

  test("announces verification failure as an alert", async () => {
    renderPage({ github: "verification-failed" });
    const notice = await screen.findByText(/Could not verify GitHub access\./);
    expect(notice.closest('[role="alert"]')).not.toBeNull();
  });

  test("lets a site administrator create the GitHub App", async () => {
    const manifest = spyOn(api.admin.github, "manifest").mockImplementation(() => Promise.reject(new Error("manifest failed")));
    renderPage({ user: SITE_ADMIN, selectedOrg: null, app: { ...APP, configured: false, slug: null, htmlUrl: null } });
    await screen.findByText("Set up the GitHub App");

    const result = await agent.act({
      steps: [
        { ref: "GitHub organization", action: "setValue", args: ["acme-gh"] },
        { ref: "Create GitHub App", action: "press" },
      ],
    });
    expect(result.ok, result.error?.message).toBe(true);
    await waitFor(() => expect(manifest).toHaveBeenCalledWith("acme-gh"));
    expect(await screen.findByText("manifest failed")).toBeTruthy();
  });

  test("explains when GitHub setup is disabled", async () => {
    renderPage({ user: SITE_ADMIN, selectedOrg: null, app: { ...APP, setupEnabled: false, configured: false } });
    expect(await screen.findByText("GitHub setup is disabled")).toBeTruthy();
  });
});
