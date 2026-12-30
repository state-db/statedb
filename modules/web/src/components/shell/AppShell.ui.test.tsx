import { afterEach, describe, expect, mock, spyOn, test } from "bun:test";
import { act, cleanup, render, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { createAgent } from "@ui-sdk/react/agent";
import { toast } from "@ui-sdk/react/toast";

import { AppShell, DESKTOP_QUERY } from "@/components/shell/AppShell";
import { ThemeProvider } from "@/components/theme/ThemeProvider";
import { api, UnauthorizedError, type AdminOrganization, type CurrentUser, type TerraformProject } from "@/lib/api";
import { createTestRouter, setMediaMatches } from "@/test/dom";

const agent = createAgent();

afterEach(() => {
  cleanup();
  mock.restore();
  toast.dismiss();
  window.localStorage.clear();
  document.documentElement.classList.remove("dark");
  setMediaMatches(() => false);
});

const ADMIN: CurrentUser = {
  id: "u-admin",
  iss: "https://idp.test",
  sub: "admin",
  email: "admin@example.com",
  name: "Admin Owner",
  siteAdmin: true,
  organizations: [],
};

const DEVELOPER: CurrentUser = {
  id: "u-dev",
  iss: "https://idp.test",
  sub: "developer",
  email: "dev@example.com",
  name: "Dev Eloper",
  siteAdmin: false,
  organizations: [
    { name: "acme", displayName: "Acme", role: "owner" },
    { name: "beta", displayName: "Beta Corp", role: "member" },
  ],
};

function adminOrg(name: string): AdminOrganization {
  return { id: `org-${name}`, name, displayName: name.toUpperCase(), members: 1, stacks: 0, createdAt: "2026-01-01T00:00:00Z" };
}

function renderShell({
  user,
  desktop,
  path = "/console",
  orgs = [adminOrg("acme"), adminOrg("beta")],
  terraformProjects = {},
  publicBaseUrl = null,
  getUser = () => Promise.resolve(user),
}: {
  user: CurrentUser;
  desktop: boolean;
  path?: string;
  orgs?: AdminOrganization[];
  /** Terraform projects by organization. */
  terraformProjects?: Record<string, TerraformProject[]>;
  publicBaseUrl?: string | null;
  getUser?: () => Promise<CurrentUser>;
}) {
  setMediaMatches((query) => desktop && query === DESKTOP_QUERY);
  spyOn(api.user, "get").mockImplementation(getUser);
  spyOn(api.admin.orgs, "list").mockImplementation(() => Promise.resolve(orgs));
  spyOn(api.cliConnection, "get").mockImplementation(() => Promise.resolve({ publicBaseUrl }));
  spyOn(api.terraformProjects, "list").mockImplementation((org) => Promise.resolve(terraformProjects[org] ?? []));
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const { router, Provider } = createTestRouter(
    () => (
      <QueryClientProvider client={client}>
        <ThemeProvider>
          <AppShell />
        </ThemeProvider>
      </QueryClientProvider>
    ),
    path,
  );
  const { container } = render(<Provider />);
  return { router, container, client };
}

function assertEveryControlNamed() {
  const entries = agent
    .snapshot()
    .filter((entry) => !entry.offPage && entry.component !== "more" && entry.component !== "closed");
  for (const entry of entries) {
    expect(entry.label, `${entry.component} ${entry.ref} has no name`).toBeTruthy();
  }
  return entries.map((entry) => entry.label);
}

describe("AppShell", () => {
  test("offers a retry when the current user fails to load", async () => {
    let failures = 1;
    renderShell({
      user: ADMIN,
      desktop: true,
      getUser: () => (failures-- > 0 ? Promise.reject(new Error("Server unavailable")) : Promise.resolve(ADMIN)),
    });

    expect(await screen.findByText("Could not load your account")).toBeTruthy();
    expect(screen.getByText("Server unavailable")).toBeTruthy();

    await userEvent.click(screen.getByRole("button", { name: "Retry" }));
    expect(await screen.findByRole("navigation", { name: "Console" })).toBeTruthy();
    expect(screen.queryByText("Could not load your account")).toBeNull();
  });

  test("renders nothing when the session is unauthorized", async () => {
    const { container, client } = renderShell({
      user: ADMIN,
      desktop: true,
      getUser: () => Promise.reject(new UnauthorizedError()),
    });

    await waitFor(() => expect(client.getQueryState(["current-user"])?.status).toBe("error"));
    await waitFor(() => expect(container.innerHTML).toBe(""));
  });

  test("renders one sidebar on desktop with the current page marked", async () => {
    renderShell({ user: ADMIN, desktop: true, path: "/console/admin/orgs" });

    const nav = await screen.findByRole("navigation", { name: "Console" });
    expect(screen.queryByRole("button", { name: "Open navigation" })).toBeNull();
    expect(screen.getAllByRole("navigation", { name: "Console" })).toHaveLength(1);

    const orgs = within(nav).getByRole("link", { name: "Orgs" });
    expect(orgs.getAttribute("aria-current")).toBe("page");
    expect(within(nav).getByRole("link", { name: "Stacks" }).getAttribute("aria-current")).toBeNull();
    for (const name of ["Tokens", "Integrations", "Providers", "Users", "Service tokens", "Operations", "Audit log"]) {
      expect(within(nav).getByRole("link", { name })).toBeTruthy();
    }
    expect(within(nav).getByRole("list", { name: "Manage" })).toBeTruthy();

    const crumbs = screen.getByRole("navigation", { name: "Breadcrumb" });
    expect(within(crumbs).getByRole("link", { name: "console" }).getAttribute("aria-current")).toBeNull();
    expect(within(crumbs).getByText("orgs").getAttribute("aria-current")).toBe("page");

    await screen.findByRole("button", { name: "Organization: All organizations" });
    const labels = assertEveryControlNamed();
    expect(labels).toContain("Account: admin@example.com");
  });

  test("links only the breadcrumb segments that are pages", async () => {
    renderShell({ user: ADMIN, desktop: true, path: "/console/acme/-/workspaces/net/plans/plan-1" });

    const crumbs = await screen.findByRole("navigation", { name: "Breadcrumb" });
    expect(within(crumbs).getByRole("link", { name: "net" }).getAttribute("href")).toBe(
      "/console/acme/-/workspaces/net",
    );
    expect(within(crumbs).queryByText("-")).toBeNull();
    for (const name of ["acme", "workspaces", "plans"]) {
      expect(within(crumbs).queryByRole("link", { name }), name).toBeNull();
      expect(within(crumbs).getByText(name)).toBeTruthy();
    }
    expect(within(crumbs).getByText("plan-1").getAttribute("aria-current")).toBe("page");
  });

  test("links a Terraform project and its list from the project breadcrumb", async () => {
    renderShell({ user: ADMIN, desktop: true, path: "/console/acme/-/projects/platform" });

    const crumbs = await screen.findByRole("navigation", { name: "Breadcrumb" });
    expect(within(crumbs).getByRole("link", { name: "projects" }).getAttribute("href")).toBe(
      "/console/acme/-/projects",
    );
    expect(within(crumbs).queryByText("-")).toBeNull();
  });

  test("links Terraform projects only for an organization that has them", async () => {
    const { router } = renderShell({
      user: DEVELOPER,
      desktop: true,
      terraformProjects: { acme: [{ name: "default", isDefault: true, workspaces: 1, canManage: true }] },
    });
    const nav = await screen.findByRole("navigation", { name: "Console" });
    expect(within(nav).queryByRole("link", { name: "Terraform projects" })).toBeNull();

    await agent.act({
      steps: [{ ref: "Organization: All organizations", action: "press", args: ["Acme owner"] }],
    });
    const link = await within(nav).findByRole("link", { name: "Terraform projects" });
    expect(link.getAttribute("aria-current")).toBeNull();

    await userEvent.click(link);
    await waitFor(() => expect(router.state.location.pathname).toBe("/console/acme/-/projects"));
    expect(within(nav).getByRole("link", { name: "Terraform projects" }).getAttribute("aria-current")).toBe("page");
    expect(within(nav).getByRole("link", { name: "Stacks" }).getAttribute("aria-current")).toBeNull();

    await agent.act({ steps: [{ ref: "Organization: Acme", action: "press", args: ["Beta Corp member"] }] });
    await waitFor(() => expect(router.state.location.pathname).toBe("/console/beta"));
    await waitFor(() => expect(within(nav).queryByRole("link", { name: "Terraform projects" })).toBeNull());
  });

  test("takes the Terraform projects link's organization from a Terraform page's path", async () => {
    renderShell({
      user: ADMIN,
      desktop: true,
      path: "/console/acme/-/projects/platform",
      terraformProjects: { acme: [{ name: "platform", isDefault: false, workspaces: 1, canManage: true }] },
    });
    const link = await screen.findByRole("link", { name: "Terraform projects" });
    expect(link.getAttribute("href")).toBe("/console/acme/-/projects");
    expect(link.getAttribute("aria-current")).toBe("page");
  });

  test("keeps a deep breadcrumb on one line and shows only the last two crumbs on a phone", async () => {
    renderShell({ user: ADMIN, desktop: false, path: "/console/acme/-/workspaces/net/plans/plan-1" });

    const crumbs = await screen.findByRole("navigation", { name: "Breadcrumb" });
    const list = within(crumbs).getByRole("list");
    expect(list.className).not.toContain("flex-wrap");
    const hiddenOnPhone = (text: string) =>
      within(crumbs).getByText(text).closest("li")?.className.includes("max-sm:hidden");
    for (const name of ["console", "acme", "workspaces", "net"]) {
      expect(hiddenOnPhone(name), name).toBe(true);
    }
    expect(hiddenOnPhone("plans")).toBe(false);
    expect(hiddenOnPhone("plan-1")).toBe(false);
  });

  test("shrinks the long names in a breadcrumb before the fixed words", async () => {
    renderShell({ user: ADMIN, desktop: true, path: "/console/acme/-/workspaces/net/plans/plan-1" });

    const crumbs = await screen.findByRole("navigation", { name: "Breadcrumb" });
    const item = (text: string) => within(crumbs).getByText(text).closest("li");
    for (const word of ["console", "workspaces", "plans"]) {
      expect(item(word)?.className, word).toContain("shrink-0");
      expect(item(word)?.className, word).not.toContain("min-w-0");
    }
    for (const name of ["acme", "net", "plan-1"]) {
      expect(item(name)?.className, name).toContain("min-w-0");
      expect(item(name)?.className, name).not.toContain("shrink-0");
    }
  });

  test("moves the navigation into a drawer on phones and closes it after navigating", async () => {
    const { router } = renderShell({ user: DEVELOPER, desktop: false });

    await screen.findByRole("button", { name: "Open navigation" });
    expect(screen.queryByRole("navigation", { name: "Console" })).toBeNull();
    assertEveryControlNamed();

    const opened = await agent.act({ steps: [{ ref: "Open navigation", action: "press" }] });
    expect(opened.ok, opened.error?.message).toBe(true);
    const nav = await screen.findByRole("navigation", { name: "Console" });
    expect(within(nav).getByRole("link", { name: "Integrations" })).toBeTruthy();
    expect(within(nav).queryByRole("link", { name: "Providers" })).toBeNull();

    await userEvent.click(within(nav).getByRole("link", { name: "Tokens" }));
    await waitFor(() => expect(router.state.location.pathname).toBe("/console/account/tokens"));
    await waitFor(() => expect(screen.queryByRole("navigation", { name: "Console" })).toBeNull());
  });

  test("switches between desktop and phone layouts when the viewport changes", async () => {
    renderShell({ user: DEVELOPER, desktop: true });
    await screen.findByRole("navigation", { name: "Console" });

    act(() => setMediaMatches(() => false));
    expect(screen.queryByRole("navigation", { name: "Console" })).toBeNull();
    expect(screen.getByRole("button", { name: "Open navigation" })).toBeTruthy();
  });

  test("lets a member switch organizations from a menu", async () => {
    const { router } = renderShell({ user: DEVELOPER, desktop: true });
    await screen.findByRole("navigation", { name: "Console" });

    const picked = await agent.act({
      steps: [{ ref: "Organization: All organizations", action: "press", args: ["Beta Corp member"] }],
    });
    expect(picked.ok, picked.error?.message).toBe(true);
    await waitFor(() => expect(router.state.location.pathname).toBe("/console/beta"));
    expect(window.localStorage.getItem("state-db-selected-org")).toBe("beta");
    expect(await screen.findByRole("button", { name: "Organization: Beta Corp" })).toBeTruthy();
  });

  test("lets an admin search organizations and caps the list", async () => {
    const orgs = Array.from({ length: 60 }, (_, index) => adminOrg(`org-${String(index).padStart(2, "0")}`));
    const { router } = renderShell({ user: ADMIN, desktop: true, orgs });
    const trigger = await screen.findByRole("button", { name: "Organization: All organizations" });

    await userEvent.click(trigger);
    expect(trigger.hasAttribute("data-open")).toBe(true);
    expect(trigger.className).toContain("data-open:bg-sidebar-accent");
    const dialog = await screen.findByRole("dialog", { name: "Switch organization" });
    expect(within(dialog).getAllByRole("option")).toHaveLength(51);
    expect(within(dialog).getByText("10 more — refine your search.")).toBeTruthy();

    await userEvent.type(within(dialog).getByRole("combobox", { name: "Search organizations" }), "org-42");
    await waitFor(() => expect(within(dialog).getAllByRole("option")).toHaveLength(1));
    await userEvent.click(within(dialog).getByRole("option", { name: "ORG-42" }));

    await waitFor(() => expect(router.state.location.pathname).toBe("/console/org-42"));
    expect(window.localStorage.getItem("state-db-selected-org")).toBe("org-42");
    await waitFor(() => expect(screen.queryByRole("dialog", { name: "Switch organization" })).toBeNull());
    expect(document.activeElement).toBe(screen.getByRole("button", { name: "Organization: ORG-42" }));
  });

  test("clears a stored unknown organization for a multi-org member on desktop and mobile", async () => {
    window.localStorage.setItem("state-db-selected-org", "foo");
    renderShell({ user: DEVELOPER, desktop: true });
    await screen.findByRole("button", { name: "Organization: All organizations" });
    await waitFor(() => expect(window.localStorage.getItem("state-db-selected-org")).toBeNull());

    cleanup();
    window.localStorage.setItem("state-db-selected-org", "foo");
    renderShell({ user: DEVELOPER, desktop: false });
    await screen.findByRole("button", { name: "Open navigation" });
    await waitFor(() => expect(window.localStorage.getItem("state-db-selected-org")).toBeNull());
  });

  test("replaces a stored unknown organization with a single-org member's organization", async () => {
    window.localStorage.setItem("state-db-selected-org", "foo");
    const singleOrgUser: CurrentUser = {
      ...DEVELOPER,
      organizations: [{ name: "acme", displayName: "Acme", role: "member" }],
    };
    renderShell({ user: singleOrgUser, desktop: true });
    await screen.findByText("Acme");
    await waitFor(() => expect(window.localStorage.getItem("state-db-selected-org")).toBe("acme"));
  });

  test("clears a stored unknown organization for a site admin once orgs load", async () => {
    window.localStorage.setItem("state-db-selected-org", "foo");
    renderShell({ user: ADMIN, desktop: true });
    await screen.findByRole("button", { name: "Organization: All organizations" });
    await waitFor(() => expect(window.localStorage.getItem("state-db-selected-org")).toBeNull());
  });

  test("toggles the theme from the account menu", async () => {
    renderShell({ user: ADMIN, desktop: true });
    await screen.findByRole("navigation", { name: "Console" });

    const toggled = await agent.act({
      steps: [{ ref: "Account: admin@example.com", action: "press", args: ["Dark mode system"] }],
    });
    expect(toggled.ok, toggled.error?.message).toBe(true);
    expect(document.documentElement.classList.contains("dark")).toBe(true);
    expect(window.localStorage.getItem("state-db-theme")).toBe("dark");

    await userEvent.click(screen.getByRole("button", { name: "Account: admin@example.com" }));
    expect(await screen.findByRole("menuitem", { name: "Light mode" })).toBeTruthy();
    expect(screen.getByRole("menuitem", { name: "Sign out" })).toBeTruthy();
  });

  test("shows CLI setup with the configured public URL from the header", async () => {
    const { router } = renderShell({ user: DEVELOPER, desktop: true, publicBaseUrl: "https://statedb.example.com/" });
    await screen.findByRole("navigation", { name: "Console" });

    const opened = await agent.act({ steps: [{ ref: "Show CLI setup", action: "press" }] });
    expect(opened.ok, opened.error?.message).toBe(true);
    const drawer = await screen.findByRole("dialog", { name: "Connect a CLI" });
    await waitFor(() =>
      expect(drawer.textContent).toContain("export PULUMI_BACKEND_URL=https://statedb.example.com/pulumi"),
    );
    expect(drawer.textContent).toContain("export PULUMI_CONSOLE_DOMAIN=statedb.example.com");
    assertEveryControlNamed();

    const pick = await agent.act({ steps: [{ ref: "Choose your tool", action: "setValue", args: ["terraform"] }] });
    expect(pick.ok, pick.error?.message).toBe(true);
    await within(drawer).findByRole("list", { name: "Terraform setup steps" });
    expect(drawer.textContent).toContain("terraform login statedb.example.com");
    expect(drawer.textContent).toContain('hostname     = "statedb.example.com"');

    await userEvent.keyboard("{Escape}");
    await waitFor(() => expect(screen.queryByRole("dialog", { name: "Connect a CLI" })).toBeNull());
    await waitFor(() =>
      expect(document.activeElement).toBe(screen.getByRole("button", { name: "Show CLI setup" })),
    );

    await userEvent.click(screen.getByRole("button", { name: "Show CLI setup" }));
    await screen.findByRole("dialog", { name: "Connect a CLI" });
    const followed = await agent.act({
      steps: [
        { ref: "Choose your tool", action: "setValue", args: ["pulumi"] },
        { ref: "Open tokens", action: "press" },
      ],
    });
    expect(followed.ok, followed.error?.message).toBe(true);
    await waitFor(() => expect(router.state.location.pathname).toBe("/console/account/tokens"));
    await waitFor(() => expect(screen.queryByRole("dialog", { name: "Connect a CLI" })).toBeNull());
  });
});
