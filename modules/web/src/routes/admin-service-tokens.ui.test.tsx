import { afterEach, describe, expect, mock, spyOn, test } from "bun:test";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { createAgent } from "@ui-sdk/react/agent";
import { toast } from "@ui-sdk/react/toast";

import { api, type CurrentUser, type ServiceAccount } from "@/lib/api";
import { AdminServiceTokensPage } from "@/routes/admin-service-tokens";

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

const RAW_TOKEN = "sdb_service_0123456789abcdef";

const OWNER: CurrentUser = {
  id: "u-owner",
  iss: "https://issuer.test",
  sub: "owner",
  email: "owner@example.test",
  name: "Owner",
  siteAdmin: false,
  organizations: [
    { name: "acme", displayName: "Acme", role: "owner" },
    { name: "beta", displayName: "Beta", role: "owner" },
  ],
};

function account(id: string, tokenId: string, overrides: Partial<ServiceAccount> = {}): ServiceAccount {
  return {
    id,
    tokenId,
    name: "ci-deploy",
    accessProfile: "deploy",
    org: "acme",
    orgDisplayName: "Acme",
    createdAt: "2026-06-01T10:00:00Z",
    tokenExpiresAt: "2099-01-01T00:00:00Z",
    tokenLastUsedAt: null,
    tokenRevokedAt: null,
    accountDeactivatedAt: null,
    createdById: "u-owner",
    createdByName: "Owner",
    createdByEmail: "owner@example.test",
    revokedById: null,
    revokedByName: null,
    revokedByEmail: null,
    ...overrides,
  };
}

// Same-name tokens from a rotation; their ids share the host prefix.
const ACCOUNTS = [
  account("sa-1", "7f000001-aaaa-bbbb-cccc-0000000000a1"),
  account("sa-2", "7f000001-aaaa-bbbb-cccc-0000000000a2"),
];

function renderPage({ user = OWNER, accounts = ACCOUNTS }: { user?: CurrentUser; accounts?: ServiceAccount[] } = {}) {
  const list = spyOn(api.serviceAccounts, "list").mockImplementation(() => Promise.resolve(accounts));
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  render(
    <QueryClientProvider client={client}>
      <AdminServiceTokensPage user={user} selectedOrg={null} />
    </QueryClientProvider>,
  );
  return { list };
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

describe("Service tokens page", () => {
  test("names every control and tells rotated tokens apart", async () => {
    renderPage();
    await screen.findByRole("table", { name: "Service tokens" });

    const labels = namedControls();
    for (const label of [
      "Mint service token",
      "Token status",
      "Search service tokens",
      "Sort by Description",
      "Sort by Organization",
      "Revoke service token ci-deploy #000000a1",
      "Revoke service token ci-deploy #000000a2",
    ]) {
      expect(labels, `${label} is missing from the snapshot`).toContain(label);
    }
    expect(new Set(labels).size, "control names are unique").toBe(labels.length);
  });

  test("lists inactive tokens on request", async () => {
    const { list } = renderPage();
    await screen.findByRole("table", { name: "Service tokens" });

    const result = await agent.act({ steps: [{ ref: "Token status", action: "setValue", args: ["Inactive"] }] });
    expect(result.ok, result.error?.message).toBe(true);
    await waitFor(() => expect(list).toHaveBeenCalledWith("inactive"));
  });

  test("disables minting for a user who owns no organization", async () => {
    renderPage({ user: { ...OWNER, organizations: [{ name: "acme", displayName: "Acme", role: "member" }] } });
    await screen.findByRole("table", { name: "Service tokens" });
    expect(screen.getByRole("button", { name: "Mint service token" }).hasAttribute("disabled")).toBe(true);
  });

  test("mints a token from every field and shows it once, hidden from agents", async () => {
    const create = spyOn(api.serviceAccounts, "create").mockImplementation((_org, input) =>
      Promise.resolve({ id: "sa-3", name: input.name, token: RAW_TOKEN, expiresAt: "2099-01-01T00:00:00Z", accessProfile: "stack-lifecycle" }),
    );
    renderPage();
    await screen.findByRole("table", { name: "Service tokens" });

    const opened = await agent.act({ steps: [{ ref: "Mint service token", action: "press" }] });
    expect(opened.ok, opened.error?.message).toBe(true);
    const dialog = await screen.findByRole("dialog", { name: "Mint a service token" });

    fireEvent.click(within(dialog).getByRole("button", { name: "Mint token for organization" }));
    await within(dialog).findByText("Description is required.");
    expect(within(dialog).getByText("Organization is required.")).toBeTruthy();
    expect(create).not.toHaveBeenCalled();

    const minted = await agent.act({
      steps: [
        { ref: "Token description", action: "setValue", args: ["github-actions/deploy"] },
        { ref: "Organization for the token", action: "setValue", args: ["beta"] },
        { ref: "Token expiry", action: "setValue", args: ["30"] },
        { ref: "Allow this token to create and delete stacks", action: "toggle" },
        { ref: "Mint token for beta", action: "press" },
      ],
    });
    expect(minted.ok, minted.error?.message).toBe(true);
    await waitFor(() => expect(create).toHaveBeenCalledTimes(1));
    expect(create.mock.calls[0].slice(0, 2)).toEqual([
      "beta",
      { name: "github-actions/deploy", expiresInDays: 30, accessProfile: "stack-lifecycle" },
    ]);

    const shown = await screen.findByRole("dialog", { name: "Your service token" });
    expect(shown.textContent).toContain(RAW_TOKEN);
    expect(JSON.stringify(agent.snapshot())).not.toContain(RAW_TOKEN);
    const dismissed = await agent.act({ steps: [{ ref: "Your service token", action: "close" }] });
    expect(dismissed.ok, dismissed.error?.message).toBe(true);
    await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());
  });

  test("revokes a token only after the person approves", async () => {
    const revoke = spyOn(api.serviceAccounts, "revoke").mockImplementation(() => Promise.resolve());
    renderPage();
    await screen.findByRole("table", { name: "Service tokens" });

    const steps = [{ ref: "Revoke service token ci-deploy #000000a2", action: "press", args: ["Revoke token"] }];
    expect((await agent.act({ steps })).ok).toBe(false);
    expect(revoke).not.toHaveBeenCalled();

    approveConfirm = true;
    const confirmed = await agent.act({ steps });
    expect(confirmed.ok, confirmed.error?.message).toBe(true);
    await waitFor(() => expect(revoke).toHaveBeenCalledTimes(1));
    expect(revoke.mock.calls[0].slice(0, 2)).toEqual(["acme", "sa-2"]);
  });
});
