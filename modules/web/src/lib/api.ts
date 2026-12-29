// Typed client for the console API (/api/*). Same origin in prod (embedded in
// the Quarkus app); proxied to :8080 by the bun dev server in local dev.
//
// The SPA is a pure OIDC backend-for-frontend client: it never sees or stores
// tokens. "Logged in" means GET /api/user returned 200; a 401 means the session
// is missing/expired and the browser must be sent to the provider login route.

const BASE = "/api";

/** Thrown when the console session is absent or expired (HTTP 401). */
export class UnauthorizedError extends Error {
  constructor() {
    super("unauthorized");
    this.name = "UnauthorizedError";
  }
}

export class NotFoundError extends Error {
  constructor() {
    super("not found");
    this.name = "NotFoundError";
  }
}

async function request<T>(path: string, init?: RequestInit): Promise<T> {
  const controller = init?.signal ? undefined : new AbortController();
  const timeout = controller
    ? window.setTimeout(() => controller.abort(), 15_000)
    : undefined;
  const headers = new Headers(init?.headers);
  if (!headers.has("Content-Type")) {
    headers.set("Content-Type", "application/json");
  }
  // Marks this as a fetch() so quarkus-oidc answers an expired session with 499
  // instead of a redirect to the IdP that this cross-origin fetch can't follow.
  headers.set("X-Requested-With", "XMLHttpRequest");
  // Identifies a console bundle whose HTML shells are sent no-store so the
  // backend can clear stale pre-0.3.0 browser caches when an older bundle calls /api/*.
  headers.set("X-StateDB-Console", "1");

  try {
    const res = await fetch(`${BASE}${path}`, {
      ...init,
      headers,
      signal: init?.signal ?? controller?.signal,
    });
    if (res.status === 401 || res.status === 499) {
      throw new UnauthorizedError();
    }
    if (res.status === 404) {
      throw new NotFoundError();
    }
    if (!res.ok) {
      const body: unknown = await res.json().catch(() => ({ error: res.statusText }));
      // The console API reports `error`; routes shared with the Pulumi CLI report `message`.
      const { error, message } = body as { error?: string; message?: string };
      throw new Error(error ?? message ?? res.statusText);
    }
    const text = await res.text();
    return (text ? JSON.parse(text) : undefined) as T;
  } finally {
    if (timeout) {
      window.clearTimeout(timeout);
    }
  }
}

export interface OrgMembership {
  name: string;
  displayName: string;
  role: string;
}

export interface CurrentUser {
  id: string;
  iss: string;
  sub: string;
  email: string | null;
  name: string | null;
  siteAdmin: boolean;
  organizations: OrgMembership[];
}

export interface CliConnection {
  /** The configured public base URL, or null to use the address the browser reached. */
  publicBaseUrl: string | null;
}

export interface AuthProvider {
  name: string;
  displayName: string;
}

export interface AuthProviders {
  providers: AuthProvider[];
  /**
   * True when the server would honor a break-glass login (operator password
   * configured and no OIDC provider enabled). The loopback gate is still
   * enforced server-side on the POST.
   */
  breakGlass: boolean;
}

export interface MintedCliToken {
  id: string;
  token: string;
}

export interface OidcProvider {
  id: string;
  name: string;
  issuerUrl: string;
  clientId: string;
  scopes: string[];
  enabled: boolean;
  envManaged: boolean;
  createdAt: string;
  updatedAt: string;
}

export interface OidcProviderWrite {
  name?: string;
  issuerUrl?: string;
  clientId?: string;
  clientSecret?: string;
  scopes?: string[];
  enabled?: boolean;
}

export interface GitHubAppStatus {
  setupEnabled: boolean;
  configured: boolean;
  appId?: number | null;
  slug: string | null;
  owner: string | null;
  htmlUrl: string | null;
  installationUrl: string | null;
  version?: number | null;
}

export interface GitHubManifestSubmission {
  actionUrl: string;
  manifest: string;
}

export interface VcsConnection {
  id: string;
  kind: string;
  host: string;
  installationId: number;
  enabled: boolean;
  version: number;
  accountLogin: string | null;
  repositorySelection: string | null;
  managementUrl: string | null;
  error: string | null;
}

export interface AdminOrganization {
  id: string;
  name: string;
  displayName: string;
  members: number;
  stacks: number;
  createdAt: string;
}

export interface AdminUserOrg {
  name: string;
  displayName: string;
  role: string;
}
export interface AdminUser {
  id: string;
  iss: string;
  sub: string;
  email: string | null;
  displayName: string | null;
  principalType: "human" | "service";
  siteAdmin: boolean;
  lastLoginAt: string | null;
  createdAt: string;
  deactivatedAt: string | null;
  credentialStatus: "active" | "expired" | "revoked" | "no_credential" | null;
  organizations: AdminUserOrg[];
}
export interface AdminUsersPage {
  users: AdminUser[];
  page: number;
  pageSize: number;
  total: number;
}

export type HumanRole = "owner" | "member" | "viewer" | "guest";
export interface MemberGrant { stackId: string; project: string; stack: string; template: string; createdAt: string; }
export interface OrganizationMember {
  userId: string; email: string | null; displayName: string | null; role: HumanRole;
  joinedAt: string; grants: MemberGrant[];
}
export interface UserCandidate { id: string; email: string | null; displayName: string | null; }

export interface ApiToken {
  id: string;
  description: string;
  kind: "oidc" | "service_account";
  createdAt: string;
  expiresAt: string;
  lastUsedAt: string | null;
}

export interface ServiceAccount {
  id: string;
  tokenId: string;
  name: string;
  accessProfile: ServiceAccountTokenAccessProfile;
  stackScope: StackScopeMode;
  stackPatterns: string[];
  org: string;
  orgDisplayName: string;
  createdAt: string;
  tokenExpiresAt: string;
  tokenLastUsedAt: string | null;
  tokenRevokedAt: string | null;
  accountDeactivatedAt: string | null;
  createdById: string | null;
  createdByName: string | null;
  createdByEmail: string | null;
  revokedById: string | null;
  revokedByName: string | null;
  revokedByEmail: string | null;
}

export interface MintedServiceAccount {
  id: string;
  name: string;
  token: string;
  expiresAt: string;
  accessProfile: ServiceAccountTokenAccessProfile;
  stackScope: StackScopeMode;
  stackPatterns: string[];
}

export type ServiceAccountTokenAccessProfile = "deploy" | "stack-lifecycle" | "preview";

export type StackScopeMode = "all" | "except" | "only";

export interface StackScopeInput {
  stackScope: StackScopeMode;
  stackPatterns: string[];
}

export interface StackScopeReach {
  reached: number;
  total: number;
  excluded: string[];
}

export interface ActivityActor {
  kind: "human" | "service";
  principalId: string | null;
  credentialId: string | null;
  displayName: string | null;
  email: string | null;
  fallback: string;
  accessProfile: ServiceAccountTokenAccessProfile | null;
  revoked: boolean;
}

export interface WorkspaceLastUpdate {
  githubRepository?: string | null;
  source?: Record<string, string>;
  id: string;
  kind: string;
  status: "succeeded" | "failed" | "in-progress" | "cancelled" | string;
  startedAt: string;
  version: number | null;
  actor: ActivityActor | null;
}

export interface WorkspaceLock {
  lockId: string;
  lockedBy: string;
  lockedAt: string;
}

export interface AdminLockHolder {
  kind: "human" | "service";
  id: string | null;
  displayName: string | null;
  email: string | null;
  fallback: string;
}

export interface AdminLock {
  lockId: string;
  stackId: string;
  org: string;
  project: string;
  stack: string;
  kind?: string;
  holder: AdminLockHolder;
  acquiredAt: string;
  heartbeatAt: string;
  expiresAt: string;
  /** Null for a Terraform workspace lock, which belongs to no update. */
  update: {
    id: string;
    kind: string;
    version: number | null;
    preview: boolean;
  } | null;
}

export interface AdminCompactionJob {
  id: string;
  stackId: string;
  org: string;
  project: string;
  stack: string;
  status: "pending" | "running" | "completed" | "failed";
  attempts: number;
  errorMessage: string | null;
  createdAt: string;
  startedAt: string | null;
  completedAt: string | null;
}

export interface Workspace {
  id: string;
  kind: "pulumi" | "tofu" | string;
  org: string;
  project: string;
  projectCreatedAt: string;
  stack: string;
  version: number;
  resourceCount: number | null;
  lastUpdate: WorkspaceLastUpdate | null;
  lock: WorkspaceLock | null;
  failed?: boolean;
  /** Absent in responses that predate drift checks. */
  drift?: DriftStatus;
}

/**
 * A stack's drift from its latest drift check, which runs in the user's CI: `unknown` when no
 * check has finished within the window.
 */
export interface DriftStatus {
  status: "in-sync" | "drifted" | "unknown";
  resources: number;
  outputs: number;
  checkedAt: string | null;
  checkId: string | null;
  /** Null when the latest check was a dry run. */
  checkVersion: number | null;
}

export interface DriftedResource {
  urn: string;
  name: string;
  type: string;
  op: string;
  stateful: boolean;
  paths: string[];
}

export interface DriftDetail {
  drift: DriftStatus;
  windowSeconds: number;
  resources: DriftedResource[];
  outputs: { name: string; kind: string }[];
  truncated: boolean;
}

/** Names one Terraform leaf of the directory: a repository root, or a project with no repository. */
export interface TerraformLeafFilter {
  status?: string;
  org: string;
  vcsKind?: string | null;
  vcsOwner?: string | null;
  vcsRepo?: string | null;
  vcsRoot?: string | null;
  project?: string | null;
  page?: number;
}

export interface WorkspacePage {
  items: Workspace[];
  page: number;
  pageSize: number;
  total: number;
}

export interface WorkspaceOverview {
  stacks: number;
  projects: number;
  resources: number;
  failed: number;
  running: number;
  drifted?: number;
}

/** The engine's summary of a run; Terraform plans also count the outputs they change. */
export interface RunChangeSummary {
  resourceChanges?: Record<string, number>;
  outputChanges?: number;
}

export interface ProjectDirectoryEntry {
  org: string;
  project: string;
  /** "tofu" for a Terraform project; absent in responses that predate Terraform projects. */
  kind?: string;
  projectCreatedAt: string;
  vcsKind: string | null;
  vcsOwner: string | null;
  vcsRepo: string | null;
  vcsRoot: string | null;
  stackCount: number;
  resourceCount: number;
  /** Workspaces whose resources `resourceCount` leaves out because their state cannot be read. */
  unknownCount?: number;
  runningCount: number;
  failedCount: number;
  driftedCount?: number;
  lastActivityAt: string | null;
  /** The Terraform projects a leaf's workspaces belong to. */
  hcpProjects?: string[];
  /** A Terraform leaf's workspace names, for search; a Pulumi project lists its stacks on demand. */
  workspaceNames?: string[];
}

/** The repository and directory that hold a Terraform workspace's configuration. */
export interface RepositoryLink {
  repository: string;
  directory: string;
}

export interface TerraformProject {
  name: string;
  isDefault: boolean;
  /** Workspaces the caller can see; null when the response does not count them. */
  workspaces: number | null;
  canManage: boolean;
}

export interface WorkspaceDirectoryResponse {
  overview: WorkspaceOverview;
  projects: ProjectDirectoryEntry[];
  /** A site administrator who is not a member of the organization sees none of its stacks. */
  membershipRequired?: boolean;
}

export interface RecentUpdateRow {
  id: string;
  org: string;
  project: string;
  stack: string;
  workspaceKind?: string;
  version: number | null;
  dryRun: boolean;
  kind: string;
  status: "succeeded" | "failed" | "in-progress" | "cancelled" | string;
  message: string | null;
  summary: RunChangeSummary | null;
  actor: ActivityActor | null;
  startedAt: string;
  endedAt: string | null;
  prNumber: number | null;
  githubRepository?: string | null;
}

export interface RecentUpdatesResponse {
  running: RecentUpdateRow[];
  recent: RecentUpdateRow[];
}

export type PulumiValue = null | boolean | number | string | PulumiValue[] | {
  [key: string]: PulumiValue;
};

export interface PulumiResource {
  urn: string;
  type?: string;
  custom?: boolean;
  parent?: string;
  provider?: string;
  dependencies?: string[];
  inputs?: Record<string, PulumiValue>;
  outputs?: Record<string, PulumiValue>;
  created?: string;
  modified?: string;
  delete?: boolean;
  [key: string]: unknown;
}

export interface StackDetail {
  id: string;
  workspaceId: string;
  createdAt: string;
  org: string;
  project: string;
  name: string;
  version: number;
  resourceCount: number | null;
  lastUpdate: WorkspaceLastUpdate | null;
  lock: WorkspaceLock | null;
  /** Absent in responses that predate Terraform workspaces; treated as `pulumi`. */
  kind?: "pulumi" | "tofu" | string;
  resources: PulumiResource[];
  /** The Pulumi CLI version, or the Terraform/OpenTofu version of a `tofu` workspace. */
  pulumiVersion: string | null;
  tags: Record<string, string>;
  baseSnapshotVersion: number;
  journalEntriesSinceCompaction: number;
  /** Whether the caller may move the workspace or set its repository (`stack:Rename`). */
  canRename: boolean;
  /** Whether the console can export the current state; absent in responses that predate it. */
  stateExportable?: boolean;
  drift?: DriftStatus;
}

export interface UpdateHistoryRow {
  githubRepository?: string | null;
  source?: Record<string, string>;
  id: string;
  version: number | null;
  kind: string;
  status: string;
  message: string | null;
  summary: RunChangeSummary | null;
  actor: ActivityActor | null;
  startedAt: string;
  endedAt: string | null;
}

export interface UpdateHistoryPage {
  updates: UpdateHistoryRow[];
  page: number;
  pageSize: number;
  total: number;
}

/** One state version; `serial` is a Terraform workspace's, `resourceCount` null when unknown. */
export interface StateVersionRow {
  version: number;
  serial: number | null;
  createdAt: string;
  updateId: string;
  resourceCount: number | null;
  /** The version this one restored, when a restore wrote it. */
  restoredFrom: number | null;
  /** The server holds a readable copy; encrypted Terraform state has none. */
  downloadable: boolean;
  actor: ActivityActor | null;
}

export interface StateHistoryPage {
  versions: StateVersionRow[];
  page: number;
  pageSize: number;
  total: number;
  /** The caller holds stack:Rollback and stack:Lock. */
  canRestore: boolean;
}

/** Resources a restore adds, removes, and changes; `refusal` says why it would be refused. */
export interface RestorePreview {
  added: number;
  removed: number;
  changed: number;
  refusal: string | null;
  /** The current version the counts compare against. */
  currentVersion: number;
  /** Names the state the counts compare against; a restore passes it back. */
  currentState: string;
}

export interface RunDetail {
  actor?: ActivityActor | null;
  id: string;
  version: number | null;
  kind: string;
  status: string;
  message: string | null;
  runtime: string | null;
  pulumiVersion: string | null;
  startedAt: string;
  endedAt: string | null;
  summary: RunChangeSummary | null;
  changes: RunChanges;
  changesTruncated: boolean;
  config: Record<string, unknown>;
  options: Record<string, unknown>;
  metadata: Record<string, unknown>;
  /** The CI run that recorded the run; null when it sent no link the server accepts. */
  ciRun?: CiRun | null;
  githubRepository?: string | null;
  /** "tofu" for a Terraform workspace, whose runs carry no events, config, or options. */
  workspaceKind?: string;
}

/** A GitHub Actions run link, rebuilt by the server from the URL the client sent. */
export interface CiRun {
  url: string;
  system: string | null;
  workflow: string | null;
  job: string | null;
}

export interface RunChanges {
  changed: RunResourceChange[];
  unchanged: RunResourceChange[];
  activity: RunResourceChange[];
  outputs: RunOutputChange[];
}

export interface RunResourceChange {
  sequence: number;
  urn: string;
  type: string;
  name: string;
  op: string;
  properties: RunPropertyChange[];
  /** The type holds data, so deleting or replacing it can lose that data. */
  stateful: boolean;
  /** For a replacement, the properties that force it. */
  replaceReasons: string[];
  /** The URN the resource had before a planned move. */
  movedFrom?: string | null;
}

export interface RunPropertyChange {
  path: string;
  kind: string;
  internal: boolean;
  secret: boolean;
  oldPresent: boolean;
  oldValue: unknown;
  newPresent: boolean;
  newValue: unknown;
}

export interface RunOutputChange {
  key: string;
  kind: "add" | "remove" | "update" | "same";
  oldPresent: boolean;
  oldValue: unknown;
  newPresent: boolean;
  newValue: unknown;
}

export interface RunEvent {
  sequence: number;
  kind: string;
  severity: string | null;
  payload: Record<string, unknown>;
}

export interface RunEventsPage {
  events: RunEvent[];
  nextAfter: number | null;
}

/**
 * Break-glass login: posts the operator password to the Quarkus form-auth
 * endpoint (urlencoded, not JSON — the mechanism consumes it before JAX-RS).
 * 200 sets the encrypted session cookie; 401 covers wrong password and closed
 * gate (OIDC enabled / non-loopback source) alike.
 */
async function breakGlassLogin(password: string): Promise<void> {
  const res = await fetch("/api/auth/local", {
    method: "POST",
    headers: {
      "Content-Type": "application/x-www-form-urlencoded",
      "X-StateDB-Console": "1",
    },
    body: new URLSearchParams({ username: "admin", password }),
  });
  if (res.status === 401) {
    throw new UnauthorizedError();
  }
  if (!res.ok) {
    throw new Error(res.statusText);
  }
}

export interface AuditEvent {
  id: string;
  createdAt: string;
  org: string | null;
  action: string;
  outcome: "succeeded" | "denied";
  actorUserId: string | null;
  actorName: string | null;
  actorTokenId: string | null;
  actorCredential: string | null;
  targetKind: "stack" | "workspace" | "project" | "token" | "member" | "org" | "site";
  targetId: string | null;
  targetName: string | null;
  clientIp: string | null;
  userAgent: string | null;
  detail: Record<string, unknown>;
}

export interface AuditEventsPage {
  events: AuditEvent[];
  nextCursor: string | null;
  total: number;
  pageSize: number;
}

export type AuditCredential = "console_session" | "oidc_cli_token" | "service_account_token" | "break_glass";

export interface DataAccessRow {
  id: string;
  bucketStart: string;
  firstSeenAt: string;
  lastSeenAt: string;
  org: string | null;
  action: string;
  actorUserId: string;
  actorName: string | null;
  actorTokenId: string | null;
  actorCredential: AuditCredential;
  targetKind: "stack" | "workspace";
  targetId: string;
  targetName: string | null;
  requestCount: number;
  itemCount: number;
  clientIps: string[];
  lastUserAgent: string | null;
  detail: Record<string, unknown>;
}

export interface DataAccessPage {
  rows: DataAccessRow[];
  nextCursor: string | null;
  total: number;
  pageSize: number;
}

export interface AuditFilters {
  action?: string;
  actor?: string;
  credential?: AuditCredential;
  target?: string;
  targetId?: string;
  from?: string;
  to?: string;
}

const AUDIT_FILTER_KEYS = ["action", "actor", "credential", "target", "targetId", "from", "to"] as const;

function auditQuery(filters: AuditFilters, cursor: string | null, org?: string): string {
  const params = new URLSearchParams();
  for (const key of AUDIT_FILTER_KEYS) {
    const value = filters[key];
    if (value) params.set(key, value);
  }
  if (org) params.set("org", org);
  if (cursor) params.set("cursor", cursor);
  const encoded = params.toString();
  return encoded ? `?${encoded}` : "";
}

export const api = {
  auth: {
    providers: {
      list: () => request<AuthProviders>("/auth/providers"),
    },
    breakGlass: breakGlassLogin,
  },
  user: {
    get: () => request<CurrentUser>("/user"),
  },
  cliConnection: {
    get: () => request<CliConnection>("/cli-connection"),
  },
  tokens: {
    list: () => request<ApiToken[]>("/tokens"),
    mintCli: () =>
      request<MintedCliToken>("/auth/cli-mint", {
        method: "POST",
        body: "{}",
      }),
    revoke: (id: string) =>
      request<void>(`/tokens/${encodeURIComponent(id)}`, { method: "DELETE" }),
  },
  serviceAccounts: {
    list: (status: "active" | "inactive" | "all") =>
      request<ServiceAccount[]>(`/service-accounts?status=${status}`),
    create: (
      org: string,
      input: {
        name: string;
        expiresInDays: 30 | 90 | 365;
        accessProfile?: ServiceAccountTokenAccessProfile;
      } & Partial<StackScopeInput>,
    ) =>
      request<MintedServiceAccount>(
        `/orgs/${encodeURIComponent(org)}/service-accounts`,
        { method: "POST", body: JSON.stringify(input) },
      ),
    reach: (org: string, input: StackScopeInput) =>
      request<StackScopeReach>(
        `/orgs/${encodeURIComponent(org)}/service-accounts/reach`,
        { method: "POST", body: JSON.stringify(input) },
      ),
    revoke: (org: string, id: string) =>
      request<void>(
        `/orgs/${encodeURIComponent(org)}/service-accounts/${encodeURIComponent(id)}`,
        { method: "DELETE" },
      ),
  },
  admin: {
    github: {
      status: () => request<GitHubAppStatus>("/admin/vcs/github"),
      manifest: (githubOrganization: string) =>
        request<GitHubManifestSubmission>("/admin/vcs/github/manifest", {
          method: "POST",
          body: JSON.stringify({ githubOrganization }),
        }),
    },
    orgs: {
      list: () => request<AdminOrganization[]>("/admin/orgs"),
      create: (org: { name: string; displayName: string }) => request<AdminOrganization>("/admin/orgs", { method: "POST", body: JSON.stringify(org) }),
      delete: (id: string) => request<void>(`/admin/orgs/${encodeURIComponent(id)}`, { method: "DELETE" }),
    },
    users: {
      list: (page: number, includeService: boolean) =>
        request<AdminUsersPage>(
          `/admin/users?page=${page}&includeService=${includeService}`,
        ),
    },
    providers: {
      list: () => request<OidcProvider[]>("/admin/providers"),
      create: (provider: OidcProviderWrite) =>
        request<OidcProvider>("/admin/providers", {
          method: "POST",
          body: JSON.stringify(provider),
        }),
      update: (id: string, provider: OidcProviderWrite) =>
        request<OidcProvider>(`/admin/providers/${encodeURIComponent(id)}`, {
          method: "PATCH",
          body: JSON.stringify(provider),
        }),
      delete: (id: string) =>
        request<void>(`/admin/providers/${encodeURIComponent(id)}`, {
          method: "DELETE",
        }),
    },
    audit: (filters: AuditFilters, cursor: string | null, org?: string) =>
      request<AuditEventsPage>(`/admin/audit${auditQuery(filters, cursor, org)}`),
    auditAccess: (filters: AuditFilters, cursor: string | null, org?: string) =>
      request<DataAccessPage>(`/admin/audit/access${auditQuery(filters, cursor, org)}`),
    operations: {
      locks: () => request<AdminLock[]>("/admin/locks"),
      compactionJobs: () => request<AdminCompactionJob[]>("/admin/compaction-jobs"),
    },
  },
  orgs: {
    audit: (org: string, filters: AuditFilters, cursor: string | null) =>
      request<AuditEventsPage>(`/orgs/${encodeURIComponent(org)}/audit${auditQuery(filters, cursor)}`),
    auditAccess: (org: string, filters: AuditFilters, cursor: string | null) =>
      request<DataAccessPage>(`/orgs/${encodeURIComponent(org)}/audit/access${auditQuery(filters, cursor)}`),
    vcs: {
      app: (org: string) =>
        request<GitHubAppStatus>(`/orgs/${encodeURIComponent(org)}/vcs/app`),
      connections: (org: string) =>
        request<VcsConnection[]>(`/orgs/${encodeURIComponent(org)}/vcs/connections`),
      connect: (org: string) =>
        request<{ url: string }>(`/orgs/${encodeURIComponent(org)}/vcs/connect`, { method: "POST" }),
      disconnect: (org: string) =>
        request<void>(`/orgs/${encodeURIComponent(org)}/vcs/connections`, { method: "DELETE" }),
    },
    members: {
      list: (org: string) => request<OrganizationMember[]>(`/orgs/${encodeURIComponent(org)}/members`),
      candidates: (org: string) => request<UserCandidate[]>(`/orgs/${encodeURIComponent(org)}/members/candidates`),
      add: (org: string, userId: string, role: HumanRole) => request<OrganizationMember>(`/orgs/${encodeURIComponent(org)}/members`, { method: "POST", body: JSON.stringify({ userId, role }) }),
      update: (org: string, userId: string, role: HumanRole) => request<OrganizationMember>(`/orgs/${encodeURIComponent(org)}/members`, { method: "PATCH", body: JSON.stringify({ userId, role }) }),
      remove: (org: string, userId: string) => request<void>(`/orgs/${encodeURIComponent(org)}/members?userId=${encodeURIComponent(userId)}`, { method: "DELETE" }),
    },
  },
  terraformProjects: {
    list: (org: string) =>
      request<TerraformProject[]>(`/orgs/${encodeURIComponent(org)}/terraform-projects`),
    create: (org: string, name: string) =>
      request<TerraformProject>(`/orgs/${encodeURIComponent(org)}/terraform-projects`, {
        method: "POST",
        body: JSON.stringify({ name }),
      }),
    rename: (org: string, project: string, name: string) =>
      request<TerraformProject>(
        `/orgs/${encodeURIComponent(org)}/terraform-projects/${encodeURIComponent(project)}`,
        { method: "PATCH", body: JSON.stringify({ name }) },
      ),
    delete: (org: string, project: string) =>
      request<void>(
        `/orgs/${encodeURIComponent(org)}/terraform-projects/${encodeURIComponent(project)}`,
        { method: "DELETE" },
      ),
  },
  workspaces: {
    list: (filters?: {
      org?: string;
      project?: string;
      /** The kind to list, alone or with a project; Pulumi when omitted. */
      kind?: string;
      search?: string;
      status?: "running" | "failed" | "drifted";
      page?: number;
    }) => {
      const params = new URLSearchParams();
      if (filters?.org) params.set("org", filters.org);
      if (filters?.project) params.set("project", filters.project);
      if (filters?.kind && filters.kind !== "pulumi") params.set("kind", filters.kind);
      if (filters?.search) params.set("search", filters.search);
      if (filters?.status) params.set("status", filters.status);
      if (filters?.page) params.set("page", String(filters.page));
      const encoded = params.toString();
      const query = encoded ? `?${encoded}` : "";
      return request<WorkspacePage>(`/workspaces${query}`);
    },
    /** One page of a Terraform leaf: a repository directory, or a project's unlinked workspaces. */
    terraformLeaf: (leaf: TerraformLeafFilter) => {
      const params = new URLSearchParams({ org: leaf.org });
      for (const key of ["vcsKind", "vcsOwner", "vcsRepo", "vcsRoot", "project", "status"] as const) {
        const value = leaf[key];
        if (value) params.set(key, value);
      }
      if (leaf.page) params.set("page", String(leaf.page));
      return request<WorkspacePage>(`/workspaces/terraform-leaf?${params.toString()}`);
    },
    move: (org: string, workspace: string, project: string) =>
      request<void>(
        `/workspaces/${encodeURIComponent(org)}/-/${encodeURIComponent(workspace)}/project`,
        { method: "PUT", body: JSON.stringify({ project }) },
      ),
    setRepository: (org: string, workspace: string, link: RepositoryLink) =>
      request<void>(
        `/workspaces/${encodeURIComponent(org)}/-/${encodeURIComponent(workspace)}/repository`,
        { method: "PUT", body: JSON.stringify(link) },
      ),
    directory: (org?: string) => {
      const query = org ? `?org=${encodeURIComponent(org)}` : "";
      return request<WorkspaceDirectoryResponse>(`/workspaces/directory${query}`);
    },
    recentUpdates: (filters?: {
      org?: string;
      includePreviews?: boolean;
      status?: "running" | "failed";
      limit?: number;
    }) => {
      const params = new URLSearchParams();
      if (filters?.org) params.set("org", filters.org);
      if (filters?.includePreviews) params.set("includePreviews", "true");
      if (filters?.status) params.set("status", filters.status);
      if (filters?.limit) params.set("limit", String(filters.limit));
      const encoded = params.toString();
      const query = encoded ? `?${encoded}` : "";
      return request<RecentUpdatesResponse>(`/workspaces/updates/recent${query}`);
    },
    get: (org: string, project: string, stack: string) =>
      request<StackDetail>(
        `/workspaces/${encodeURIComponent(org)}/${encodeURIComponent(project)}/${encodeURIComponent(stack)}`,
      ),
    drift: (org: string, project: string, stack: string) =>
      request<DriftDetail>(
        `/workspaces/${encodeURIComponent(org)}/${encodeURIComponent(project)}/${encodeURIComponent(stack)}/drift`,
      ),
    exportState: (org: string, project: string, stack: string) =>
      request<{ version: number; deployment: Record<string, unknown> }>(
        `/workspaces/${encodeURIComponent(org)}/${encodeURIComponent(project)}/${encodeURIComponent(stack)}/export`,
      ),
    updates: (
      org: string,
      project: string,
      stack: string,
      filters: { page: number; kind?: string; status?: string },
    ) => {
      const search = new URLSearchParams({ page: String(filters.page) });
      if (filters.kind) search.set("kind", filters.kind);
      if (filters.status) search.set("status", filters.status);
      return request<UpdateHistoryPage>(
        `/workspaces/${encodeURIComponent(org)}/${encodeURIComponent(project)}/${encodeURIComponent(stack)}/updates?${search}`,
      );
    },
    stateVersions: (org: string, project: string, stack: string, page: number) =>
      request<StateHistoryPage>(
        `/workspaces/${encodeURIComponent(org)}/${encodeURIComponent(project)}/${encodeURIComponent(stack)}/state-versions?page=${page}`,
      ),
    downloadStateVersion: (org: string, project: string, stack: string, version: number) =>
      request<{ version: number; deployment: Record<string, unknown> }>(
        `/workspaces/${encodeURIComponent(org)}/${encodeURIComponent(project)}/${encodeURIComponent(stack)}/state-versions/${version}/download`,
      ),
    restorePreview: (org: string, project: string, stack: string, version: number) =>
      request<RestorePreview>(
        `/workspaces/${encodeURIComponent(org)}/${encodeURIComponent(project)}/${encodeURIComponent(stack)}/state-versions/${version}/restore-preview`,
      ),
    restoreStateVersion: (
      org: string,
      project: string,
      stack: string,
      version: number,
      currentState: string,
    ) =>
      request<{ version: number }>(
        `/workspaces/${encodeURIComponent(org)}/${encodeURIComponent(project)}/${encodeURIComponent(stack)}/state-versions/${version}/restore?current=${encodeURIComponent(currentState)}`,
        { method: "POST" },
      ),
    run: (
      org: string,
      project: string,
      stack: string,
      locator: { version: number } | { previewId: string },
      signal?: AbortSignal,
    ) => {
      const suffix = "version" in locator
        ? `updates/${locator.version}`
        : `previews/${encodeURIComponent(locator.previewId)}`;
      return request<RunDetail>(
        `/pulumi/stacks/${encodeURIComponent(org)}/${encodeURIComponent(project)}/${encodeURIComponent(stack)}/${suffix}`,
        { signal },
      );
    },
    runEvents: (
      org: string,
      project: string,
      stack: string,
      updateId: string,
      after: number,
      signal?: AbortSignal,
    ) => request<RunEventsPage>(
      `/pulumi/stacks/${encodeURIComponent(org)}/${encodeURIComponent(project)}/${encodeURIComponent(stack)}/updates/${encodeURIComponent(updateId)}/events?after=${after}`,
      { signal },
    ),
    forceUnlock: (org: string, project: string, stack: string, lockId: string) =>
      request<void>(
        `/admin/stacks/${encodeURIComponent(org)}/${encodeURIComponent(project)}/${encodeURIComponent(stack)}/lock?lockId=${encodeURIComponent(lockId)}`,
        { method: "DELETE" },
      ),
    compact: (org: string, project: string, stack: string) =>
      request<void>(
        `/admin/stacks/${encodeURIComponent(org)}/${encodeURIComponent(project)}/${encodeURIComponent(stack)}/compact`,
        { method: "POST" },
      ),
    delete: (org: string, project: string, stack: string) =>
      request<void>(
        `/pulumi/stacks/${encodeURIComponent(org)}/${encodeURIComponent(project)}/${encodeURIComponent(stack)}`,
        { method: "DELETE" },
      ),
  },
} as const;

const LOGIN_PATH = "/console/login";
let loginRedirectPending = false;

if (typeof window !== "undefined") {
  window.addEventListener("pageshow", (event) => {
    if (event.persisted) {
      loginRedirectPending = false;
    }
  });
}

export function isLoginPath(pathname = window.location.pathname): boolean {
  return pathname === LOGIN_PATH || pathname === `${LOGIN_PATH}/`;
}

export function isLoginRedirectPending(): boolean {
  return loginRedirectPending;
}

/**
 * Sends the browser to the console login route once per page load. No-ops when
 * already on the login page so provider discovery failures stay recoverable.
 */
export function redirectToLogin(
  navigate: (url: string) => void = (url) => {
    window.location.href = url;
  },
): void {
  if (loginRedirectPending || isLoginPath()) {
    return;
  }
  loginRedirectPending = true;
  const returnTo = `${window.location.pathname}${window.location.search}`;
  navigate(`${LOGIN_PATH}?returnTo=${encodeURIComponent(returnTo)}`);
}

export function resetLoginRedirectForTest(): void {
  loginRedirectPending = false;
}
