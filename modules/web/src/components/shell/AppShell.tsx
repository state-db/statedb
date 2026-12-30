import { Link, Outlet, useLocation, useNavigate } from "@tanstack/react-router";
import { useQuery } from "@tanstack/react-query";
import { Button } from "@ui-sdk/react/button";
import { Command, CommandEmpty, CommandInput, CommandItem, CommandList } from "@ui-sdk/react/command";
import { Drawer, DrawerBackdrop, DrawerContent, DrawerTitle, DrawerTrigger } from "@ui-sdk/react/drawer";
import { Menu, MenuContent, MenuGroup, MenuGroupLabel, MenuItem, MenuSeparator, MenuTrigger } from "@ui-sdk/react/menu";
import { Popover, PopoverContent, PopoverTitle, PopoverTrigger } from "@ui-sdk/react/popover";
import {
  Building2,
  ChevronDown,
  ChevronRight,
  Database,
  GitPullRequest,
  KeyRound,
  Layers,
  LogOut,
  Menu as MenuIcon,
  Moon,
  ScrollText,
  Search,
  ServerCog,
  Shield,
  Sun,
  Users,
  type LucideIcon,
} from "lucide-react";
import { createContext, useCallback, useContext, useEffect, useMemo, useState, type ReactNode } from "react";

import { BrandMark } from "@/components/brand/BrandMark";
import { CliHelpDrawer } from "@/components/console/CliSetupGuide";
import { SdkLoadError, SdkSkeleton } from "@/components/sdk/controls";
import {
  focusRing,
  sdkButtonClass,
  sdkDrawerBackdropClass,
  sdkDrawerContentLeftClass,
  sdkInputClass,
  sdkMenuContentClass,
  sdkMenuItemClass,
  sdkMenuSeparatorClass,
  sdkPopoverContentClass,
} from "@/components/sdk/styles";
import { useTheme } from "@/components/theme/ThemeProvider";
import { useCurrentUser } from "@/hooks/useCurrentUser";
import { useTerraformProjects } from "@/hooks/useTerraformProjects";
import { useMediaQuery } from "@/hooks/useMediaQuery";
import { api, UnauthorizedError, type CurrentUser, type OrgMembership } from "@/lib/api";
import { cn } from "@/lib/utils";

type ShellContextValue = {
  user: CurrentUser;
  selectedOrg: string | null;
  setSelectedOrg: (org: string | null) => void;
};

const ShellContext = createContext<ShellContextValue | null>(null);

export function useShell() {
  const context = useContext(ShellContext);
  if (!context) {
    throw new Error("useShell must be used within AppShell.");
  }
  return context;
}

export const DESKTOP_QUERY = "(min-width: 1024px)";

const SELECTED_ORG_STORAGE_KEY = "state-db-selected-org";

function readStoredOrg(): string | null {
  if (typeof window === "undefined") {
    return null;
  }
  try {
    return localStorage.getItem(SELECTED_ORG_STORAGE_KEY);
  } catch {
    return null;
  }
}

function writeStoredOrg(org: string | null) {
  try {
    if (org) {
      localStorage.setItem(SELECTED_ORG_STORAGE_KEY, org);
    } else {
      localStorage.removeItem(SELECTED_ORG_STORAGE_KEY);
    }
  } catch {
    // Storage can be blocked in private browsing.
  }
}

export function AppShell() {
  const { data: user, isLoading, error, refetch } = useCurrentUser();
  const desktop = useMediaQuery(DESKTOP_QUERY);
  const [selectedOrg, setSelectedOrgState] = useState<string | null>(readStoredOrg);

  const setSelectedOrg = useCallback((org: string | null) => {
    setSelectedOrgState(org);
    writeStoredOrg(org);
  }, []);

  const allOrgs = useQuery({
    queryKey: ["admin", "orgs"],
    queryFn: api.admin.orgs.list,
    enabled: Boolean(user?.siteAdmin),
  });

  const effectiveSelectedOrg = useMemo(() => {
    if (!user) {
      return selectedOrg;
    }
    if (!user.siteAdmin) {
      const valid = selectedOrg !== null && user.organizations.some((org) => org.name === selectedOrg);
      if (valid) {
        return selectedOrg;
      }
      return user.organizations.length === 1 ? user.organizations[0].name : null;
    }
    if (allOrgs.isSuccess && selectedOrg !== null && !allOrgs.data.some((org) => org.name === selectedOrg)) {
      return null;
    }
    return selectedOrg;
  }, [user, selectedOrg, allOrgs.isSuccess, allOrgs.data]);

  useEffect(() => {
    if (user && effectiveSelectedOrg !== selectedOrg) {
      writeStoredOrg(effectiveSelectedOrg);
    }
  }, [user, effectiveSelectedOrg, selectedOrg]);

  if (isLoading) {
    return (
      <div className="flex min-h-full flex-col gap-4 p-6">
        <SdkSkeleton className="h-8 w-48" />
        <SdkSkeleton className="h-64 w-full" />
      </div>
    );
  }

  if (!user) {
    if (error && !(error instanceof UnauthorizedError)) {
      return (
        <div className="p-6">
          <SdkLoadError title="Could not load your account" error={error} onRetry={() => void refetch()} />
        </div>
      );
    }
    return null;
  }

  return (
    <ShellContext.Provider value={{ user, selectedOrg: effectiveSelectedOrg, setSelectedOrg }}>
      <div className="flex min-h-full w-full bg-background text-foreground">
        {desktop && (
          <aside className="flex min-h-full w-64 shrink-0 flex-col border-r bg-sidebar text-sidebar-foreground">
            <SidebarBody user={user} />
          </aside>
        )}
        <div className="flex min-h-full min-w-0 flex-1 flex-col">
          <header className="flex h-14 shrink-0 items-center gap-3 border-b px-4">
            {!desktop && <NavigationDrawer user={user} />}
            <ConsoleBreadcrumb />
            <div className="ml-auto flex items-center gap-1">
              <CliHelpDrawer org={effectiveSelectedOrg} />
              <UserMenu user={user} />
            </div>
          </header>
          <main className="min-w-0 flex-1 p-4 sm:p-6">
            <Outlet />
          </main>
        </div>
      </div>
    </ShellContext.Provider>
  );
}

function NavigationDrawer({ user }: { user: CurrentUser }) {
  const { pathname } = useLocation();
  // Navigating away closes the drawer.
  const [openedAt, setOpenedAt] = useState<string | null>(null);

  return (
    <Drawer side="left" open={openedAt === pathname} onOpenChange={(open) => setOpenedAt(open ? pathname : null)}>
      <DrawerTrigger aria-label="Open navigation" className={sdkButtonClass("ghost", "icon")}>
        <MenuIcon size={18} aria-hidden="true" />
      </DrawerTrigger>
      <DrawerBackdrop className={sdkDrawerBackdropClass} />
      <DrawerContent className={sdkDrawerContentLeftClass}>
        <DrawerTitle className="sr-only">Navigation</DrawerTitle>
        <SidebarBody user={user} />
      </DrawerContent>
    </Drawer>
  );
}

type NavLink = { label: string; to: string; icon: LucideIcon };

// Organization owners reach these Manage pages for their own organizations.
const OWNER_ADMIN_PAGES = new Set(["/console/admin/tokens", "/console/admin/audit"]);

function SidebarBody({ user }: { user: CurrentUser }) {
  const { pathname } = useLocation();
  const { selectedOrg } = useShell();
  const org = terraformPathOrg(pathname) ?? selectedOrg;
  const terraformProjects = useTerraformProjects(org);
  const nav: NavLink[] = [
    { label: "Stacks", to: "/console", icon: Database },
    // Organizations that only use Pulumi have no Terraform projects and no link.
    ...(org && terraformProjects.data?.length
      ? [{ label: "Terraform projects", to: `/console/${encodeURIComponent(org)}/-/projects`, icon: Layers }]
      : []),
    { label: "Tokens", to: "/console/account/tokens", icon: KeyRound },
  ];
  const admin: NavLink[] = [
    { label: "Providers", to: "/console/admin/providers", icon: Shield },
    { label: "Orgs", to: "/console/admin/orgs", icon: Building2 },
    { label: "Users", to: "/console/admin/users", icon: Users },
    { label: "Service tokens", to: "/console/admin/tokens", icon: KeyRound },
    { label: "Operations", to: "/console/admin/operations", icon: ServerCog },
    { label: "Audit log", to: "/console/admin/audit", icon: ScrollText },
  ];
  const ownsOrganization = user.organizations.some((org) => org.role === "owner");
  const integrations: NavLink = { label: "Integrations", to: "/console/integrations", icon: GitPullRequest };
  const managementItems = user.siteAdmin
    ? [integrations, ...admin]
    : [...(ownsOrganization ? [integrations] : []), ...admin.filter((item) => OWNER_ADMIN_PAGES.has(item.to))];

  return (
    <>
      {/* The header's own border lines up with the content header's border-b. */}
      <div className="flex h-14 shrink-0 items-center gap-2 border-b px-4">
        <BrandMark className="size-8 shrink-0" />
        <span className="font-semibold tracking-tight">
          state<span className="text-[var(--tide-deep)] dark:text-[var(--tide-lit)]">db</span>
        </span>
      </div>
      <nav aria-label="Console" className="flex min-h-0 flex-1 flex-col gap-4 overflow-auto p-3">
        <NavList items={nav} pathname={pathname} />
        {(user.siteAdmin || ownsOrganization) && (
          <div className="flex flex-col gap-1">
            <h2 id="console-nav-manage" className="px-2 text-xs font-medium uppercase tracking-wide text-muted-foreground">
              Manage
            </h2>
            <NavList items={managementItems} pathname={pathname} labelledBy="console-nav-manage" />
          </div>
        )}
      </nav>
      <div className="mt-auto flex flex-col gap-2 p-3">
        <OrgSwitcher user={user} />
        {/* Static file bundled into the server jar; not served by the bun dev server. */}
        <a
          href="/THIRD-PARTY-NOTICES.txt"
          target="_blank"
          rel="noreferrer"
          className={cn("rounded-sm px-2 text-xs text-muted-foreground hover:text-foreground", focusRing)}
        >
          Open-source licenses
        </a>
      </div>
    </>
  );
}

const navItemClass = cn(
  "relative flex h-9 w-full items-center gap-2 rounded-md px-2 text-sm no-underline transition-colors",
  "hover:bg-sidebar-accent/60 hover:text-sidebar-accent-foreground",
  "aria-[current=page]:bg-sidebar-accent aria-[current=page]:font-medium aria-[current=page]:text-sidebar-accent-foreground",
  "aria-[current=page]:before:absolute aria-[current=page]:before:inset-y-1.5 aria-[current=page]:before:left-0 aria-[current=page]:before:w-0.5 aria-[current=page]:before:rounded-full aria-[current=page]:before:bg-sidebar-primary",
  focusRing,
);

function NavList({ items, pathname, labelledBy }: { items: NavLink[]; pathname: string; labelledBy?: string }) {
  return (
    <ul aria-labelledby={labelledBy} className="flex flex-col gap-1">
      {items.map(({ label, to, icon: Icon }) => (
        <li key={to}>
          <Button
            render={<Link to={to} activeOptions={{ exact: true }} />}
            aria-current={isActive(pathname, to) ? "page" : undefined}
            className={navItemClass}
          >
            <Icon size={16} aria-hidden="true" className="shrink-0" />
            <span className="truncate">{label}</span>
          </Button>
        </li>
      ))}
    </ul>
  );
}

const orgTriggerClass = cn(
  "flex h-9 w-full items-center gap-2 rounded-md px-2 text-sm transition-colors cursor-pointer",
  "hover:bg-sidebar-accent/60 hover:text-sidebar-accent-foreground data-open:bg-sidebar-accent",
  focusRing,
);

function OrgTriggerContent({ label }: { label: string }) {
  return (
    <>
      <Building2 size={16} aria-hidden="true" className="shrink-0" />
      <span className="truncate">{label}</span>
      <ChevronDown size={14} aria-hidden="true" className="ml-auto shrink-0" />
    </>
  );
}

function OrgSwitcher({ user }: { user: CurrentUser }) {
  const { selectedOrg, setSelectedOrg } = useShell();
  const navigate = useNavigate();
  const allOrgs = useQuery({ queryKey: ["admin", "orgs"], queryFn: api.admin.orgs.list, enabled: user.siteAdmin });
  const organizations: OrgMembership[] = user.siteAdmin
    ? (allOrgs.data ?? []).map((org) => ({ name: org.name, displayName: org.displayName, role: "admin" }))
    : user.organizations;
  const selected = organizations.find((org) => org.name === selectedOrg);

  if (user.siteAdmin && allOrgs.isPending) {
    return <SdkSkeleton className="h-9 w-full" />;
  }

  if (organizations.length === 0) {
    return <div className="rounded-md border border-sidebar-border p-2 text-sm text-muted-foreground">No organizations</div>;
  }

  if (!user.siteAdmin && organizations.length === 1) {
    return (
      <div className="flex items-center gap-2 rounded-md border border-sidebar-border p-2 text-sm">
        <Building2 size={16} aria-hidden="true" className="shrink-0" />
        <span className="truncate">{organizations[0].displayName}</span>
      </div>
    );
  }

  const label = selected?.displayName ?? "All organizations";

  // Admins see every org (unbounded), so they get a searchable, capped list.
  // Non-admins keep the plain menu, bounded by their memberships.
  if (user.siteAdmin) {
    return <AdminOrgSwitcher organizations={organizations} label={label} />;
  }

  const choose = (org: string | null) => {
    setSelectedOrg(org);
    void navigate(org ? { to: "/console/$org", params: { org } } : { to: "/console" });
  };

  return (
    <Menu>
      <MenuTrigger aria-label={`Organization: ${label}`} className={orgTriggerClass}>
        <OrgTriggerContent label={label} />
      </MenuTrigger>
      <MenuContent side="right" align="end" sideOffset={8} className={cn(sdkMenuContentClass, "w-56")}>
        <MenuItem value="all" onSelect={() => choose(null)} className={sdkMenuItemClass}>
          All organizations
        </MenuItem>
        <MenuSeparator className={sdkMenuSeparatorClass} />
        {organizations.map((org) => (
          <MenuItem key={org.name} value={org.name} onSelect={() => choose(org.name)} className={sdkMenuItemClass}>
            <span className="min-w-0 flex-1 truncate">{org.displayName}</span>{" "}
            <RoleBadge>{org.role}</RoleBadge>
          </MenuItem>
        ))}
      </MenuContent>
    </Menu>
  );
}

// Cap on org rows rendered at once; search narrows past it.
const MAX_ORG_RESULTS = 50;
const ALL_ORGS = "\u0000all";

function AdminOrgSwitcher({ organizations, label }: { organizations: OrgMembership[]; label: string }) {
  const { setSelectedOrg } = useShell();
  const navigate = useNavigate();
  const [open, setOpen] = useState(false);
  const [search, setSearch] = useState("");

  const query = search.trim().toLowerCase();
  const matches = useMemo(
    () =>
      query
        ? organizations.filter(
            (org) => org.displayName.toLowerCase().includes(query) || org.name.toLowerCase().includes(query),
          )
        : organizations,
    [organizations, query],
  );
  const shown = matches.slice(0, MAX_ORG_RESULTS);
  const hidden = matches.length - shown.length;
  const showAll = !query || "all organizations".includes(query);

  const choose = (value: string) => {
    const org = value === ALL_ORGS ? null : value;
    setSelectedOrg(org);
    setSearch("");
    setOpen(false);
    void navigate(org ? { to: "/console/$org", params: { org } } : { to: "/console" });
  };

  return (
    <Popover
      open={open}
      onOpenChange={(next) => {
        setOpen(next);
        if (!next) setSearch("");
      }}
    >
      <PopoverTrigger aria-label={`Organization: ${label}`} className={orgTriggerClass}>
        <OrgTriggerContent label={label} />
      </PopoverTrigger>
      <PopoverContent side="right" align="end" sideOffset={8} className={cn(sdkPopoverContentClass, "w-64 p-0")}>
        <PopoverTitle className="sr-only">Switch organization</PopoverTitle>
        <Command query={search} onQueryChange={setSearch} filter={false} onAction={choose}>
          <div className="flex items-center gap-2 border-b border-border px-3">
            <Search size={14} aria-hidden="true" className="shrink-0 text-muted-foreground" />
            <CommandInput
              aria-label="Search organizations"
              placeholder="Search organizations…"
              className={cn(sdkInputClass, "h-10")}
            />
          </div>
          {!showAll && shown.length === 0 && (
            <CommandEmpty className="px-3 py-6 text-center text-sm text-muted-foreground">No organizations found.</CommandEmpty>
          )}
          <CommandList className="max-h-72 overflow-y-auto p-1">
            {showAll && (
              <CommandItem value={ALL_ORGS} className={sdkMenuItemClass}>
                All organizations
              </CommandItem>
            )}
            {shown.map((org) => (
              <CommandItem key={org.name} value={org.name} label={org.displayName} className={sdkMenuItemClass}>
                <span className="truncate">{org.displayName}</span>
              </CommandItem>
            ))}
          </CommandList>
          {hidden > 0 && <p className="px-3 py-1.5 text-xs text-muted-foreground">{hidden} more — refine your search.</p>}
        </Command>
      </PopoverContent>
    </Popover>
  );
}

function RoleBadge({ children }: { children: ReactNode }) {
  return (
    <span className="ml-auto shrink-0 rounded border border-border px-1.5 py-0.5 text-[0.6875rem] leading-none text-muted-foreground">
      {children}
    </span>
  );
}

function UserMenu({ user }: { user: CurrentUser }) {
  const { theme, setTheme, resolvedTheme } = useTheme();
  const identity = user.email ?? user.name ?? user.id;
  const initials = (user.name ?? user.email ?? user.id)
    .split(/[\s@._-]+/)
    .filter(Boolean)
    .slice(0, 2)
    .map((part) => part[0]?.toUpperCase())
    .join("");
  const dark = resolvedTheme === "dark";

  return (
    <Menu>
      <MenuTrigger aria-label={`Account: ${identity}`} className={sdkButtonClass("ghost", "md", "gap-2 px-2")}>
        <span
          aria-hidden="true"
          className="flex size-9 shrink-0 items-center justify-center rounded-full bg-muted text-xs font-medium"
        >
          {initials}
        </span>
        <span className="hidden max-w-48 truncate md:inline">{identity}</span>
        <ChevronDown size={14} aria-hidden="true" />
      </MenuTrigger>
      <MenuContent align="end" sideOffset={6} className={cn(sdkMenuContentClass, "w-64")}>
        <MenuGroup>
          <MenuGroupLabel className="flex flex-col gap-1 px-2.5 py-1.5">
            <span className="truncate text-sm font-medium">{identity}</span>
            <span className="text-xs text-muted-foreground">{user.siteAdmin ? "Site admin" : "Console user"}</span>
          </MenuGroupLabel>
          <MenuSeparator className={sdkMenuSeparatorClass} />
          <MenuItem value="theme" onSelect={() => setTheme(dark ? "light" : "dark")} className={sdkMenuItemClass}>
            {dark ? <Sun size={14} aria-hidden="true" /> : <Moon size={14} aria-hidden="true" />}
            <span className="flex-1">{dark ? "Light mode" : "Dark mode"}</span>
            {theme === "system" && <> <RoleBadge>system</RoleBadge></>}
          </MenuItem>
          <MenuSeparator className={sdkMenuSeparatorClass} />
          <MenuItem
            value="sign-out"
            onSelect={() => {
              writeStoredOrg(null);
              window.location.href = "/api/auth/logout";
            }}
            className={sdkMenuItemClass}
          >
            <LogOut size={14} aria-hidden="true" />
            Sign out
          </MenuItem>
        </MenuGroup>
      </MenuContent>
    </Menu>
  );
}

// Words the console itself puts in a path. They keep their full width when the crumbs do not fit,
// so the organization, project, stack and run names shrink first.
const FIXED_CRUMBS = new Set([
  "console",
  "account",
  "tokens",
  "integrations",
  "admin",
  "providers",
  "orgs",
  "users",
  "operations",
  "audit",
  "workspaces",
  "projects",
  "runs",
  "plans",
  "updates",
  "previews",
]);

function ConsoleBreadcrumb() {
  const { pathname } = useLocation();
  const segments = pathname.replace(/^\/console\/?/, "").split("/").filter(Boolean);

  const crumbs = [
    { label: "console", to: "/console" },
    ...segments.flatMap((segment, index) => {
      // The Terraform route marker belongs in link targets only.
      if (index === 1 && segment === "-" && ["projects", "workspaces"].includes(segments[2])) {
        return [];
      }
      return [
        {
          label: decodeURIComponent(segment),
          to: `/console/${segments.slice(0, index + 1).join("/")}`,
        },
      ];
    }),
  ];

  return (
    <nav aria-label="Breadcrumb" className="min-w-0 flex-1">
      <ol className="flex min-w-0 items-center gap-1.5 text-sm text-muted-foreground">
        {crumbs.map((crumb, index) => {
          const last = index === crumbs.length - 1;
          return (
            <li
              key={crumb.to}
              className={cn(
                "flex items-center gap-1.5",
                FIXED_CRUMBS.has(crumb.label) ? "shrink-0" : "min-w-0",
                // A phone keeps the last two crumbs; the rest do not fit.
                index < crumbs.length - 2 && "max-sm:hidden",
              )}
            >
              {last ? (
                <span aria-current="page" className="truncate font-medium text-foreground">
                  {crumb.label}
                </span>
              ) : isBreadcrumbScreen(crumb.to) ? (
                <Link
                  to={crumb.to}
                  activeOptions={{ exact: true }}
                  className={cn("truncate rounded-sm hover:text-foreground", focusRing)}
                >
                  {crumb.label}
                </Link>
              ) : (
                <span className="truncate">{crumb.label}</span>
              )}
              {!last && <ChevronRight size={14} aria-hidden="true" className="shrink-0" />}
            </li>
          );
        })}
      </ol>
    </nav>
  );
}

const TERRAFORM_PROJECTS_PATH = /^\/console\/[^/]+\/-\/projects(\/|$)/;

/** The organization a Terraform page's path names, which the organization switcher may not match. */
function terraformPathOrg(pathname: string): string | null {
  const segment = /^\/console\/([^/]+)\/-\//.exec(pathname)?.[1];
  return segment ? decodeURIComponent(segment) : null;
}

function isActive(pathname: string, to: string) {
  if (to === "/console") {
    const firstSegment = getFirstConsoleSegment(pathname);
    return (
      pathname === "/console" ||
      (pathname.startsWith("/console/") &&
        firstSegment !== null &&
        !TERRAFORM_PROJECTS_PATH.test(pathname) &&
        !["account", "admin", "login", "integrations"].includes(firstSegment))
    );
  }
  return pathname === to || pathname.startsWith(`${to}/`);
}

function getFirstConsoleSegment(pathname: string) {
  const [firstSegment] = pathname.replace(/^\/console\/?/, "").split("/").filter(Boolean);
  return firstSegment ?? null;
}

// The "-", "workspaces", "plans" and "runs" segments of a Terraform path are not pages.
const TERRAFORM_SEGMENT_ONLY = /^\/console\/[^/]+\/-(\/workspaces(\/[^/]+\/(plans|runs))?)?$/;

function isBreadcrumbScreen(to: string) {
  if (to === "/console" || to === "/console/admin") {
    return true;
  }
  if (to === "/console/account") {
    return false;
  }
  if (/^\/console\/[^/]+$/.test(to)) {
    return false;
  }
  if (to.endsWith("/updates") || to.endsWith("/previews")) {
    return false;
  }
  return !TERRAFORM_SEGMENT_ONLY.test(to);
}
