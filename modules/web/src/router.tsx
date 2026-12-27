import {
  createRootRoute,
  createRoute,
  Navigate,
  notFound,
  redirect,
  createRouter,
  Outlet,
} from "@tanstack/react-router";
import { AppShell, useShell } from "@/components/shell/AppShell";
import { TOFU_PATH_PROJECT } from "@/components/stack/workspace-kind";
import { queryClient } from "@/lib/query-client";
import { HomePage } from "@/routes/home";
import { LoginPage } from "@/routes/login";
import { NotFoundPage } from "@/routes/not-found";
import { OrgStacksPage, ProjectStacksPage } from "@/routes/scoped-stacks";
import { TerraformProjectPage, TerraformProjectsPage } from "@/routes/terraform-projects";
import { StackDetailPage, type StackTab } from "@/routes/stack-detail";
import { RunDetailPage, prefetchRun, validateRunTab, type RunTab } from "@/routes/run-detail";
import { AdminProvidersPage } from "@/routes/admin-providers";
import { AdminOrganizationsPage } from "@/routes/admin-orgs";
import { AdminUsersPage } from "@/routes/admin-users";
import { AdminOperationsPage } from "@/routes/admin-operations";
import { AuditLogPage, canReadAuditLog } from "@/routes/audit-log";
import {
  AdminServiceTokensPage,
  canManageServiceTokens,
} from "@/routes/admin-service-tokens";
import {
  canManageOrganizationMembers,
  OrganizationMembersPage,
} from "@/routes/org-members";
import { AccountTokensPage } from "@/routes/account-tokens";
import {
  canManageIntegrations,
  IntegrationsPage,
} from "@/routes/integrations";

// Bare root renders an <Outlet />; the
// shell wraps everything that needs the header/nav frame.
const rootRoute = createRootRoute({
  component: Outlet,
  notFoundComponent: NotFoundPage,
});

const rootIndexRedirectRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/",
  beforeLoad: () => {
    throw redirect({ to: "/console", replace: true });
  },
});

const accountTokensRedirectRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/account/tokens",
  beforeLoad: () => {
    throw redirect({ to: "/console/account/tokens", replace: true });
  },
});

// Newer Pulumi CLIs print /user/settings/tokens as the access-token page hint
// (older ones print /account/tokens). Both land on the same console screen.
const userSettingsTokensRedirectRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/user/settings/tokens",
  beforeLoad: () => {
    throw redirect({ to: "/console/account/tokens", replace: true });
  },
});

// `terraform login` and `tofu login` open /app/settings/tokens to have a token pasted back.
const terraformLoginTokensRedirectRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/app/settings/tokens",
  beforeLoad: () => {
    throw redirect({ to: "/console/account/tokens", replace: true });
  },
});

const stackRedirectRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/$org/$project/$stack",
  beforeLoad: ({ params }) => {
    throw redirect({
      to: "/console/$org/$project/$stack",
      params,
      replace: true,
    });
  },
});

function validateRunSearch(search: Record<string, unknown>): { tab?: RunTab } {
  const tab = validateRunTab(search.tab);
  return tab ? { tab } : {};
}

const updateRedirectRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/$org/$project/$stack/updates/$version",
  validateSearch: validateRunSearch,
  beforeLoad: ({ params, search }) => {
    if (!/^\d+$/.test(params.version)) {
      throw notFound();
    }
    throw redirect({
      to: "/console/$org/$project/$stack/updates/$version",
      params,
      search: search.tab ? { tab: search.tab } : {},
      replace: true,
    });
  },
});

const previewRedirectRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/$org/$project/$stack/previews/$updateId",
  validateSearch: validateRunSearch,
  beforeLoad: ({ params, search }) => {
    if (!isUuid(params.updateId)) {
      throw notFound();
    }
    throw redirect({
      to: "/console/$org/$project/$stack/previews/$updateId",
      params,
      search: search.tab ? { tab: search.tab } : {},
      replace: true,
    });
  },
});

const notFoundRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "$",
  component: NotFoundPage,
});

const shellRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/console",
  component: AppShell,
});

const indexRoute = createRoute({
  getParentRoute: () => shellRoute,
  path: "/",
  component: HomePage,
});

const loginRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/console/login",
  component: LoginPage,
});

const projectRoute = createRoute({
  getParentRoute: () => shellRoute,
  path: "$org/$project",
  component: ProjectStacksRoute,
});

const orgRoute = createRoute({
  getParentRoute: () => shellRoute,
  path: "$org",
  component: OrgStacksRoute,
});

function OrgStacksRoute() {
  const { org } = orgRoute.useParams();
  return <OrgStacksPage org={org} />;
}

function ProjectStacksRoute() {
  const { org, project } = projectRoute.useParams();
  return <ProjectStacksPage org={org} project={project} />;
}

const stackRoute = createRoute({
  getParentRoute: () => shellRoute,
  path: "$org/$project/$stack",
  validateSearch: validateStackSearch,
  component: StackDetailRoute,
});

function StackDetailRoute() {
  const { org, project, stack } = stackRoute.useParams();
  const { tab } = stackRoute.useSearch();
  const navigate = stackRoute.useNavigate();
  return (
    <StackDetailPage
      org={org}
      project={project}
      stack={stack}
      tab={tab ?? "resources"}
      onTabChange={(nextTab) =>
        void navigate({
          search: nextTab === "resources" ? {} : { tab: nextTab },
          replace: true,
        })
      }
    />
  );
}

const updateRoute = createRoute({
  getParentRoute: () => shellRoute,
  path: "$org/$project/$stack/updates/$version",
  validateSearch: validateRunSearch,
  beforeLoad: ({ params }) => {
    if (!/^\d+$/.test(params.version)) throw notFound();
  },
  loader: ({ params }) =>
    prefetchRun(queryClient, params.org, params.project, params.stack, {
      version: Number(params.version),
    }),
  component: UpdateDetailRoute,
});

function UpdateDetailRoute() {
  const { org, project, stack, version } = updateRoute.useParams();
  const { tab } = updateRoute.useSearch();
  const navigate = updateRoute.useNavigate();
  return (
    <RunDetailPage
      org={org}
      project={project}
      stack={stack}
      locator={{ version: Number(version) }}
      tab={tab}
      onTabChange={(nextTab) =>
        void navigate({
          search: { tab: nextTab },
          replace: true,
        })
      }
    />
  );
}

const previewRoute = createRoute({
  getParentRoute: () => shellRoute,
  path: "$org/$project/$stack/previews/$updateId",
  validateSearch: validateRunSearch,
  beforeLoad: ({ params }) => {
    if (!isUuid(params.updateId)) throw notFound();
  },
  loader: ({ params }) =>
    prefetchRun(queryClient, params.org, params.project, params.stack, {
      previewId: params.updateId,
    }),
  component: PreviewDetailRoute,
});

function PreviewDetailRoute() {
  const { org, project, stack, updateId } = previewRoute.useParams();
  const { tab } = previewRoute.useSearch();
  const navigate = previewRoute.useNavigate();
  return (
    <RunDetailPage
      org={org}
      project={project}
      stack={stack}
      locator={{ previewId: updateId }}
      tab={tab}
      onTabChange={(nextTab) =>
        void navigate({
          search: { tab: nextTab },
          replace: true,
        })
      }
    />
  );
}

function validateStackSearch(search: Record<string, unknown>): { tab?: StackTab } {
  return {
    tab:
      search.tab === "outputs" ||
      search.tab === "activity" ||
      search.tab === "history" ||
      search.tab === "settings"
        ? search.tab
        : undefined,
  };
}

// Terraform workspaces are named by organization alone; "-" is never a Pulumi project name.
const workspaceRoute = createRoute({
  getParentRoute: () => shellRoute,
  path: "$org/-/workspaces/$workspace",
  validateSearch: validateStackSearch,
  component: WorkspaceDetailRoute,
});

function WorkspaceDetailRoute() {
  const { org, workspace } = workspaceRoute.useParams();
  const { tab } = workspaceRoute.useSearch();
  const navigate = workspaceRoute.useNavigate();
  return (
    <StackDetailPage
      org={org}
      project={TOFU_PATH_PROJECT}
      stack={workspace}
      tab={tab ?? "resources"}
      onTabChange={(nextTab) =>
        void navigate({
          search: nextTab === "resources" ? {} : { tab: nextTab },
          replace: true,
        })
      }
    />
  );
}

const terraformProjectsRoute = createRoute({
  getParentRoute: () => shellRoute,
  path: "$org/-/projects",
  component: TerraformProjectsRoute,
});

function TerraformProjectsRoute() {
  const { org } = terraformProjectsRoute.useParams();
  return <TerraformProjectsPage org={org} />;
}

const terraformProjectRoute = createRoute({
  getParentRoute: () => shellRoute,
  path: "$org/-/projects/$project",
  component: TerraformProjectRoute,
});

function TerraformProjectRoute() {
  const { org, project } = terraformProjectRoute.useParams();
  return <TerraformProjectPage org={org} project={project} />;
}

const workspaceRunRoute = createRoute({
  getParentRoute: () => shellRoute,
  path: "$org/-/workspaces/$workspace/runs/$version",
  validateSearch: validateRunSearch,
  beforeLoad: ({ params }) => {
    if (!/^\d+$/.test(params.version)) throw notFound();
  },
  loader: ({ params }) =>
    prefetchRun(queryClient, params.org, TOFU_PATH_PROJECT, params.workspace, {
      version: Number(params.version),
    }),
  component: WorkspaceRunRoute,
});

function WorkspaceRunRoute() {
  const { org, workspace, version } = workspaceRunRoute.useParams();
  const { tab } = workspaceRunRoute.useSearch();
  const navigate = workspaceRunRoute.useNavigate();
  return (
    <RunDetailPage
      org={org}
      project={TOFU_PATH_PROJECT}
      stack={workspace}
      locator={{ version: Number(version) }}
      tab={tab}
      onTabChange={(nextTab) => void navigate({ search: { tab: nextTab }, replace: true })}
    />
  );
}

const workspacePlanRoute = createRoute({
  getParentRoute: () => shellRoute,
  path: "$org/-/workspaces/$workspace/plans/$planId",
  validateSearch: validateRunSearch,
  beforeLoad: ({ params }) => {
    if (!isUuid(params.planId)) throw notFound();
  },
  loader: ({ params }) =>
    prefetchRun(queryClient, params.org, TOFU_PATH_PROJECT, params.workspace, {
      previewId: params.planId,
    }),
  component: WorkspacePlanRoute,
});

function WorkspacePlanRoute() {
  const { org, workspace, planId } = workspacePlanRoute.useParams();
  const { tab } = workspacePlanRoute.useSearch();
  const navigate = workspacePlanRoute.useNavigate();
  return (
    <RunDetailPage
      org={org}
      project={TOFU_PATH_PROJECT}
      stack={workspace}
      locator={{ previewId: planId }}
      tab={tab}
      onTabChange={(nextTab) => void navigate({ search: { tab: nextTab }, replace: true })}
    />
  );
}

const accountTokensRoute = createRoute({
  getParentRoute: () => shellRoute,
  path: "account/tokens",
  component: AccountTokensPage,
});

const integrationsRoute = createRoute({
  getParentRoute: () => shellRoute,
  path: "integrations",
  validateSearch: (search: Record<string, unknown>): { github?: string; org?: string } => ({
    github: typeof search.github === "string" ? search.github : undefined,
    org: typeof search.org === "string" ? search.org : undefined,
  }),
  component: IntegrationsRoute,
});

function IntegrationsRoute() {
  const { user, selectedOrg, setSelectedOrg } = useShell();
  const { github, org } = integrationsRoute.useSearch();
  return canManageIntegrations(user) ? (
    <IntegrationsPage user={user} selectedOrg={selectedOrg} onSelectOrg={setSelectedOrg} github={github} org={org} />
  ) : (
    <Navigate to="/console" replace />
  );
}

const adminRoute = createRoute({
  getParentRoute: () => shellRoute,
  id: "admin-only",
  component: AdminRoute,
});

function AdminRoute() {
  const { user } = useShell();
  return user.siteAdmin ? <Outlet /> : <Navigate to="/console" replace />;
}

const adminIndexRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: "admin",
  beforeLoad: () => {
    throw redirect({ to: "/console/admin/providers", replace: true });
  },
});

const adminProvidersRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: "admin/providers",
  component: AdminProvidersPage,
});

const adminOrgsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: "admin/orgs",
  component: AdminOrganizationsPage,
});

const adminOrgMembersRoute = createRoute({
  getParentRoute: () => shellRoute,
  path: "admin/orgs/$org",
  component: AdminOrgMembersRoute,
});

function AdminOrgMembersRoute() {
  const { org } = adminOrgMembersRoute.useParams();
  const { user } = useShell();
  return canManageOrganizationMembers(user, org) ? (
    <OrganizationMembersPage org={org} />
  ) : (
    <Navigate to="/console/$org" params={{ org }} replace />
  );
}

const adminUsersRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: "admin/users",
  component: AdminUsersPage,
});

const adminTokensRoute = createRoute({
  getParentRoute: () => shellRoute,
  path: "admin/tokens",
  component: AdminTokensRoute,
});

function AdminTokensRoute() {
  const { user, selectedOrg } = useShell();
  return canManageServiceTokens(user) ? (
    <AdminServiceTokensPage user={user} selectedOrg={selectedOrg} />
  ) : (
    <Navigate to="/console" replace />
  );
}

const adminOperationsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: "admin/operations",
  component: AdminOperationsPage,
});

const auditRoute = createRoute({
  getParentRoute: () => shellRoute,
  path: "admin/audit",
  validateSearch: (search: Record<string, unknown>): { org?: string; targetId?: string; target?: string } => ({
    org: typeof search.org === "string" ? search.org : undefined,
    targetId: typeof search.targetId === "string" ? search.targetId : undefined,
    target: typeof search.target === "string" ? search.target : undefined,
  }),
  component: AuditRoute,
});

function AuditRoute() {
  const { user, selectedOrg } = useShell();
  const search = auditRoute.useSearch();
  return canReadAuditLog(user, search.org) ? (
    <AuditLogPage key={JSON.stringify(search)} user={user} selectedOrg={selectedOrg} search={search} />
  ) : (
    <Navigate to="/console" replace />
  );
}

const routeTree = rootRoute.addChildren([
  rootIndexRedirectRoute,
  accountTokensRedirectRoute,
  userSettingsTokensRedirectRoute,
  terraformLoginTokensRedirectRoute,
  stackRedirectRoute,
  updateRedirectRoute,
  previewRedirectRoute,
  loginRoute,
  shellRoute.addChildren([
    indexRoute,
    orgRoute,
    projectRoute,
    stackRoute,
    updateRoute,
    previewRoute,
    workspaceRoute,
    workspaceRunRoute,
    workspacePlanRoute,
    terraformProjectsRoute,
    terraformProjectRoute,
    accountTokensRoute,
    integrationsRoute,
    adminOrgMembersRoute,
    adminTokensRoute,
    auditRoute,
    adminRoute.addChildren([
      adminIndexRoute,
      adminProvidersRoute,
      adminOrgsRoute,
      adminUsersRoute,
      adminOperationsRoute,
    ]),
  ]),
  notFoundRoute,
]);

export const router = createRouter({ routeTree });

declare module "@tanstack/react-router" {
  interface Register {
    router: typeof router;
  }
}

function isUuid(value: string) {
  return /^[0-9a-f]{8}-[0-9a-f]{4}-[1-5][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(
    value,
  );
}
