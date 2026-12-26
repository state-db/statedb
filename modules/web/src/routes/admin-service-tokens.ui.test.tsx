import { afterEach, describe, expect, mock, spyOn, test } from "bun:test";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { createAgent } from "@ui-sdk/react/agent";
import { toast } from "@ui-sdk/react/toast";

import { api, type AdminOrganization, type CurrentUser, type ServiceAccount } from "@/lib/api";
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
    stackScope: "all",
    stackPatterns: [],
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

const SITE_ADMIN: CurrentUser = {
  ...OWNER,
  id: "u-admin",
  sub: "admin",
  email: "admin@example.test",
  name: "Admin",
  siteAdmin: true,
};

const ADMIN_ORGS: AdminOrganization[] = [
  {
    id: "org-1",
    name: "acme",
    displayName: "Acme",
    members: 2,
    stacks: 3,
    createdAt: "2026-01-01T00:00:00Z",
  },
];

function renderPage({
  user = OWNER,
  accounts = ACCOUNTS,
  orgs = ADMIN_ORGS,
}: {
  user?: CurrentUser;
  accounts?: ServiceAccount[] | (() => Promise<ServiceAccount[]>);
  orgs?: AdminOrganization[] | (() => Promise<AdminOrganization[]>);
} = {}) {
  const list = spyOn(api.serviceAccounts, "list").mockImplementation(
    typeof accounts === "function" ? accounts : () => Promise.resolve(accounts),
  );
  const orgsList = spyOn(api.admin.orgs, "list").mockImplementation(
    typeof orgs === "function" ? orgs : () => Promise.resolve(orgs),
  );
  const reach = spyOn(api.serviceAccounts, "reach").mockImplementation((_org, input) =>
    Promise.resolve(
      input.stackScope === "all"
        ? { reached: 3, total: 3, excluded: [] }
        : { reached: 2, total: 3, excluded: ["network/prod"] },
    ),
  );
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  render(
    <QueryClientProvider client={client}>
      <AdminServiceTokensPage user={user} selectedOrg={null} />
    </QueryClientProvider>,
  );
  return { list, orgsList, reach, client };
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
      Promise.resolve({
        id: "sa-3",
        name: input.name,
        token: RAW_TOKEN,
        expiresAt: "2099-01-01T00:00:00Z",
        accessProfile: "stack-lifecycle",
        stackScope: "all",
        stackPatterns: [],
      }),
    );
    renderPage();
    await screen.findByRole("table", { name: "Service tokens" });

    const opened = await agent.act({ steps: [{ ref: "Mint service token", action: "press" }] });
    expect(opened.ok, opened.error?.message).toBe(true);
    const dialog = await screen.findByRole("dialog", { name: "Mint a service token" });

    fireEvent.click(within(dialog).getByRole("button", { name: "Mint token for organization" }));
    await within(dialog).findByText("Description is required.");
    const orgError = within(dialog).getByText("Organization is required.");
    const orgTrigger = within(dialog).getByRole("combobox", { name: "Organization for the token" });
    expect(orgTrigger.getAttribute("aria-required")).toBe("true");
    expect(orgTrigger.getAttribute("aria-invalid")).toBe("true");
    expect(orgError.id).toBeTruthy();
    expect(orgTrigger.getAttribute("aria-describedby")?.split(/\s+/)).toContain(orgError.id);
    expect(create).not.toHaveBeenCalled();

    const selectedOrg = await agent.act({
      steps: [{ ref: "Organization for the token", action: "setValue", args: ["beta"] }],
    });
    expect(selectedOrg.ok, selectedOrg.error?.message).toBe(true);
    expect(orgTrigger.getAttribute("aria-invalid")).toBeNull();
    expect(within(dialog).queryByText("Organization is required.")).toBeNull();
    const orgDescription = within(dialog).getByText("This credential is worth nothing outside beta.");
    expect(orgDescription.id).toBeTruthy();
    expect(orgTrigger.getAttribute("aria-describedby")?.split(/\s+/)).toContain(orgDescription.id);
    expect(orgTrigger.getAttribute("aria-describedby")?.split(/\s+/) ?? []).not.toContain(orgError.id);

    const minted = await agent.act({
      steps: [
        { ref: "Token description", action: "setValue", args: ["github-actions/deploy"] },
        { ref: "Token expiry", action: "setValue", args: ["30"] },
        { ref: "Allow this token to create and delete stacks", action: "toggle" },
        { ref: "Mint token for beta", action: "press" },
      ],
    });
    expect(minted.ok, minted.error?.message).toBe(true);
    await waitFor(() => expect(create).toHaveBeenCalledTimes(1));
    expect(create.mock.calls[0].slice(0, 2)).toEqual([
      "beta",
      {
        name: "github-actions/deploy",
        expiresInDays: 30,
        accessProfile: "stack-lifecycle",
        stackScope: "all",
        stackPatterns: [],
      },
    ]);

    const shown = await screen.findByRole("dialog", { name: "Your service token" });
    expect(shown.textContent).toContain(RAW_TOKEN);
    expect(JSON.stringify(agent.snapshot())).not.toContain(RAW_TOKEN);
    const dismissed = await agent.act({ steps: [{ ref: "Your service token", action: "close" }] });
    expect(dismissed.ok, dismissed.error?.message).toBe(true);
    await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());
    await waitFor(() => expect(document.activeElement).toBe(screen.getByRole("button", { name: "Mint service token" })));
  });

  test("mints a preview-only token kept off production", async () => {
    const create = spyOn(api.serviceAccounts, "create").mockImplementation((_org, input) =>
      Promise.resolve({
        id: "sa-3",
        name: input.name,
        token: RAW_TOKEN,
        expiresAt: "2099-01-01T00:00:00Z",
        accessProfile: "preview",
        stackScope: "except",
        stackPatterns: ["prod", "*-prod"],
      }),
    );
    const { reach } = renderPage();
    await screen.findByRole("table", { name: "Service tokens" });
    await agent.act({ steps: [{ ref: "Mint service token", action: "press" }] });
    const dialog = await screen.findByRole("dialog", { name: "Mint a service token" });

    const scoped = await agent.act({
      steps: [
        { ref: "Token description", action: "setValue", args: ["github-actions/pr"] },
        { ref: "Organization for the token", action: "setValue", args: ["acme"] },
        { ref: "Choose what the token can do", action: "setValue", args: ["Preview only"] },
        { ref: "Choose which stacks the token reaches", action: "setValue", args: ["All except"] },
      ],
    });
    expect(scoped.ok, scoped.error?.message).toBe(true);
    expect(within(dialog).queryByRole("checkbox", { name: "Allow this token to create and delete stacks" })).toBeNull();

    fireEvent.click(within(dialog).getByRole("button", { name: "Mint token for acme" }));
    await within(dialog).findByText("Add at least one pattern.");
    expect(create).not.toHaveBeenCalled();

    const minted = await agent.act({
      steps: [
        { ref: "Stack patterns", action: "setValue", args: ["prod, *-prod"] },
        { ref: "Mint token for acme", action: "press" },
      ],
    });
    expect(minted.ok, minted.error?.message).toBe(true);
    await waitFor(() =>
      expect(reach).toHaveBeenCalledWith("acme", { stackScope: "except", stackPatterns: ["prod", "*-prod"] }),
    );
    await waitFor(() => expect(create).toHaveBeenCalledTimes(1));
    expect(create.mock.calls[0]).toEqual([
      "acme",
      {
        name: "github-actions/pr",
        expiresInDays: 90,
        accessProfile: "preview",
        stackScope: "except",
        stackPatterns: ["prod", "*-prod"],
      },
    ]);
  });

  test("shows what each token can do and which stacks it reaches", async () => {
    renderPage({
      accounts: [
        account("sa-1", "7f000001-aaaa-bbbb-cccc-0000000000a1", {
          name: "pr-checks",
          accessProfile: "preview",
          stackScope: "except",
          stackPatterns: ["prod", "*-prod"],
        }),
        account("sa-2", "7f000001-aaaa-bbbb-cccc-0000000000a2", { name: "release" }),
      ],
    });
    const table = await screen.findByRole("table", { name: "Service tokens" });
    const [, preview, release] = within(table).getAllByRole("row");
    expect(preview.textContent).toContain("Preview only");
    expect(preview.textContent).toContain("All except prod, *-prod");
    expect(release.textContent).toContain("Deploy");
    expect(release.textContent).toContain("All stacks");
  });

  test("renders a scope an earlier release does not report as unknown rather than all stacks", async () => {
    const unscoped = account("sa-1", "7f000001-aaaa-bbbb-cccc-0000000000a1", { name: "legacy" });
    delete unscoped.stackScope;
    delete unscoped.stackPatterns;
    renderPage({ accounts: [unscoped, ACCOUNTS[1]] });
    const table = await screen.findByRole("table", { name: "Service tokens" });
    const [, legacy, current] = within(table).getAllByRole("row");
    expect(legacy.textContent).toContain("Unknown");
    expect(legacy.textContent).not.toContain("All stacks");
    expect(current.textContent).toContain("All stacks");
  });

  test.each([
    ["omits the scope", {}],
    ["echoes another scope", { stackScope: "all" as const, stackPatterns: [] }],
    ["echoes other patterns", { stackScope: "except" as const, stackPatterns: ["staging"] }],
  ])("withholds a token when an earlier release %s", async (_case, echo) => {
    const user = userEvent.setup();
    const clipboard = spyOn(navigator.clipboard, "writeText").mockImplementation(() => Promise.resolve());
    const create = spyOn(api.serviceAccounts, "create").mockImplementation((_org, input) =>
      Promise.resolve({
        id: "sa-3",
        name: input.name,
        token: RAW_TOKEN,
        expiresAt: "2099-01-01T00:00:00Z",
        accessProfile: "deploy",
        ...echo,
      }),
    );
    const { list, client } = renderPage();
    await screen.findByRole("table", { name: "Service tokens" });
    const listed = list.mock.calls.length;

    await user.click(screen.getByRole("button", { name: "Mint service token" }));
    await screen.findByRole("dialog", { name: "Mint a service token" });
    const minted = await agent.act({
      steps: [
        { ref: "Token description", action: "setValue", args: ["github-actions/pr"] },
        { ref: "Organization for the token", action: "setValue", args: ["acme"] },
        { ref: "Choose which stacks the token reaches", action: "setValue", args: ["All except"] },
        { ref: "Stack patterns", action: "setValue", args: ["prod, *-prod"] },
        { ref: "Mint token for acme", action: "press" },
      ],
    });
    expect(minted.ok, minted.error?.message).toBe(true);
    await waitFor(() => expect(create).toHaveBeenCalledTimes(1));

    const callout = await screen.findByText(/An earlier release answered/);
    expect(callout.textContent).toContain('"github-actions/pr" in acme was not limited');
    expect(callout.textContent).toContain("Revoke it from the list");
    expect(callout.textContent).toContain("after the upgrade finishes");
    await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());
    await waitFor(() => expect(list.mock.calls.length).toBeGreaterThan(listed));

    expect(screen.queryByRole("dialog", { name: "Your service token" })).toBeNull();
    expect(document.body.innerHTML).not.toContain(RAW_TOKEN);
    expect(clipboard).not.toHaveBeenCalled();
    expect(JSON.stringify(client.getMutationCache().getAll().map((mutation) => mutation.state))).not.toContain(
      RAW_TOKEN,
    );
    expect(JSON.stringify(client.getQueryCache().getAll().map((query) => query.state))).not.toContain(RAW_TOKEN);
  });

  test("shows a token whose create response confirms the requested scope", async () => {
    spyOn(api.serviceAccounts, "create").mockImplementation((_org, input) =>
      Promise.resolve({
        id: "sa-3",
        name: input.name,
        token: RAW_TOKEN,
        expiresAt: "2099-01-01T00:00:00Z",
        accessProfile: "deploy",
        stackScope: "only",
        stackPatterns: ["network/prod"],
      }),
    );
    renderPage();
    await screen.findByRole("table", { name: "Service tokens" });
    await agent.act({ steps: [{ ref: "Mint service token", action: "press" }] });
    const minted = await agent.act({
      steps: [
        { ref: "Token description", action: "setValue", args: ["release"] },
        { ref: "Organization for the token", action: "setValue", args: ["acme"] },
        { ref: "Choose which stacks the token reaches", action: "setValue", args: ["Only"] },
        { ref: "Stack patterns", action: "setValue", args: ["network/prod, network/prod"] },
        { ref: "Mint token for acme", action: "press" },
      ],
    });
    expect(minted.ok, minted.error?.message).toBe(true);
    const shown = await screen.findByRole("dialog", { name: "Your service token" });
    expect(shown.textContent).toContain(RAW_TOKEN);
    expect(screen.queryByText(/An earlier release answered/)).toBeNull();
  });

  test("ignores backdrop click and Escape on the one-time token dialog and returns focus on dismiss", async () => {
    const user = userEvent.setup();
    spyOn(api.serviceAccounts, "create").mockImplementation((_org, input) =>
      Promise.resolve({
        id: "sa-3",
        name: input.name,
        token: RAW_TOKEN,
        expiresAt: "2099-01-01T00:00:00Z",
        accessProfile: "deploy",
        stackScope: "all",
        stackPatterns: [],
      }),
    );
    renderPage();
    await screen.findByRole("table", { name: "Service tokens" });

    const trigger = screen.getByRole("button", { name: "Mint service token" });
    await user.click(trigger);
    await screen.findByRole("dialog", { name: "Mint a service token" });

    const minted = await agent.act({
      steps: [
        { ref: "Token description", action: "setValue", args: ["github-actions/deploy"] },
        { ref: "Organization for the token", action: "setValue", args: ["beta"] },
        { ref: "Mint token for beta", action: "press" },
      ],
    });
    expect(minted.ok, minted.error?.message).toBe(true);

    const shown = await screen.findByRole("dialog", { name: "Your service token" });
    await waitFor(() => expect(screen.queryByRole("dialog", { name: "Mint a service token" })).toBeNull());
    expect(shown.textContent).toContain(RAW_TOKEN);
    await waitFor(() => expect(shown.contains(document.activeElement)).toBe(true));

    await user.keyboard("{Escape}");
    expect(screen.getByRole("dialog", { name: "Your service token" })).toBeTruthy();

    const backdrop = document.querySelector<HTMLElement>('[data-slot="dialog-backdrop"]');
    expect(backdrop).not.toBeNull();
    await user.click(backdrop!);
    expect(screen.getByRole("dialog", { name: "Your service token" })).toBeTruthy();

    await user.click(within(shown).getByRole("button", { name: "I've copied it" }));
    await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());
    await waitFor(() => expect(document.activeElement).toBe(trigger));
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

  test("keeps loaded tokens visible when site-admin organizations query fails", async () => {
    let failOrgs = true;
    renderPage({
      user: SITE_ADMIN,
      orgs: () => (failOrgs ? Promise.reject(new Error("orgs unavailable")) : Promise.resolve(ADMIN_ORGS)),
    });

    await screen.findByRole("table", { name: "Service tokens" });
    expect(await screen.findByText("Could not load organizations")).toBeTruthy();
    expect(screen.getByText(/orgs unavailable/)).toBeTruthy();
    expect(screen.queryByText("Could not load service tokens")).toBeNull();
    expect(screen.getByRole("button", { name: "Mint service token" }).hasAttribute("disabled")).toBe(true);
    expect(screen.getByText("#000000a1")).toBeTruthy();

    const labels = namedControls();
    expect(labels).toContain("Retry loading organizations");
    expect(new Set(labels).size, "control names are unique").toBe(labels.length);

    failOrgs = false;
    const retried = await agent.act({ steps: [{ ref: "Retry loading organizations", action: "press" }] });
    expect(retried.ok, retried.error?.message).toBe(true);
    await waitFor(() => expect(screen.queryByText("Could not load organizations")).toBeNull());
    expect(screen.getByRole("button", { name: "Mint service token" }).hasAttribute("disabled")).toBe(false);
  });

  test("does not render tokens load error alongside skeleton when organizations fail while tokens are loading", async () => {
    let resolveAccounts: ((value: ServiceAccount[]) => void) | undefined;
    renderPage({
      user: SITE_ADMIN,
      accounts: () =>
        new Promise<ServiceAccount[]>((resolve) => {
          resolveAccounts = resolve;
        }),
      orgs: () => Promise.reject(new Error("orgs unavailable")),
    });

    expect(await screen.findByText("Could not load organizations")).toBeTruthy();
    expect(screen.queryByText("Could not load service tokens")).toBeNull();
    expect(screen.queryByRole("table", { name: "Service tokens" })).toBeNull();

    resolveAccounts?.(ACCOUNTS);
    await screen.findByRole("table", { name: "Service tokens" });
    expect(screen.getByText("Could not load organizations")).toBeTruthy();
    expect(screen.queryByText("Could not load service tokens")).toBeNull();
  });

  test("shows load error when primary tokens query fails", async () => {
    let failAccounts = true;
    renderPage({
      accounts: () => (failAccounts ? Promise.reject(new Error("tokens unavailable")) : Promise.resolve(ACCOUNTS)),
    });

    expect(await screen.findByText("Could not load service tokens")).toBeTruthy();
    expect(screen.getByText("tokens unavailable")).toBeTruthy();
    expect(screen.queryByRole("table", { name: "Service tokens" })).toBeNull();

    failAccounts = false;
    const retried = await agent.act({ steps: [{ ref: "Retry loading service tokens", action: "press" }] });
    expect(retried.ok, retried.error?.message).toBe(true);
    await screen.findByRole("table", { name: "Service tokens" });
  });
});
