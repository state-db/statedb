import { Button } from "@ui-sdk/react/button";
import { Menu, MenuContent, MenuItem, MenuSeparator, MenuTrigger } from "@ui-sdk/react/menu";
import { TabsIndicator, TabsList, TabsTab } from "@ui-sdk/react/tabs";
import { Toolbar, ToolbarButton } from "@ui-sdk/react/toolbar";
import { ArrowUpRight, ChevronDown, Download, Layers, Lock, RefreshCw, ScrollText } from "lucide-react";
import { Link } from "@tanstack/react-router";
import { useId, useState } from "react";
import { toast } from "@ui-sdk/react/toast";

import { SdkStatusPill, SdkTimestamp, SdkToneBadge } from "@/components/sdk/controls";
import {
  focusRing,
  sdkButtonClass,
  sdkMenuContentClass,
  sdkMenuItemClass,
  sdkMenuSeparatorClass,
  sdkTabsIndicatorClass,
  sdkTabsTabClass,
} from "@/components/sdk/styles";
import {
  activeRunTitle,
  lastUpdateActorLabel,
  saveJson,
} from "@/components/stack/stack-model";
import { ActivitySource } from "@/components/run/RunSource";
import { DriftBadge, driftLabel } from "@/components/stack/drift";
import { capitalize, workspaceKindRules } from "@/components/stack/workspace-kind";
import { api, redirectToLogin, UnauthorizedError, type StackDetail, type Workspace } from "@/lib/api";
import { cn } from "@/lib/utils";

export function StackHeader({
  detail,
  driftOpen,
  onToggleDrift,
  outputCount,
  siblingStacks,
  onSelectStack,
  onRefresh,
  isRefreshing,
  canReadAudit = false,
}: {
  detail: StackDetail;
  driftOpen: boolean;
  onToggleDrift: () => void;
  outputCount: number;
  siblingStacks: Workspace[];
  onSelectStack?: (name: string) => void;
  onRefresh?: () => Promise<unknown> | void;
  isRefreshing?: boolean;
  canReadAudit?: boolean;
}) {
  const titleId = useId();
  const [isDownloading, setIsDownloading] = useState(false);
  const { org, project, name, version, lastUpdate, lock } = detail;
  const running = lastUpdate?.status === "in-progress";
  const siblings = siblingStacks.filter((item) => item.stack !== name);
  const workspaceKind = workspaceKindRules(detail.kind);
  const auditTarget = detail.kind === "tofu" ? name : `${project}/${name}`;

  async function downloadState() {
    setIsDownloading(true);
    try {
      const checkpoint = await api.workspaces.exportState(
        org,
        workspaceKind.pathProject(project),
        name,
      );
      const file = workspaceKind.redactedExport(checkpoint, project, name);
      saveJson(file.json, file.filename);
    } catch (error) {
      if (error instanceof UnauthorizedError) {
        redirectToLogin();
        return;
      }
      toast.error(`Could not download ${workspaceKind.noun} state`, {
        description: error instanceof Error ? error.message : String(error),
      });
    } finally {
      setIsDownloading(false);
    }
  }

  return (
    <header aria-labelledby={titleId} className="overflow-clip rounded-t-xl border border-b-0 bg-card">
      <div className="bg-linear-to-br from-primary/9 via-transparent to-transparent px-4 pt-3.5 sm:px-6 sm:pt-4">
        <div className="flex flex-wrap items-center justify-between gap-x-6 gap-y-2.5">
          <div className="flex min-w-0 flex-wrap items-center gap-x-3 gap-y-1.5">
            <span className="grid size-9 shrink-0 place-items-center rounded-xl bg-primary/12 text-primary">
              <Layers size={18} aria-hidden="true" />
            </span>
            <div className="flex min-w-0 items-center gap-x-1.5">
              <h1 id={titleId} className="min-w-0 wrap-anywhere text-2xl leading-tight font-semibold tracking-tight">
                {name}
              </h1>
              {onSelectStack && (
                <Menu>
                  <MenuTrigger aria-label={`Switch ${workspaceKind.noun}`} className={sdkButtonClass("ghost", "icon")}>
                    <ChevronDown size={16} aria-hidden="true" />
                  </MenuTrigger>
                  <MenuContent align="start" sideOffset={6} className={sdkMenuContentClass}>
                    {siblings.map((sibling) => (
                      <MenuItem
                        key={sibling.id}
                        value={sibling.stack}
                        onSelect={() => onSelectStack(sibling.stack)}
                        className={sdkMenuItemClass}
                      >
                        <span className="min-w-0 flex-1 truncate">{sibling.stack}</span>
                        <span aria-hidden="true" className="font-mono text-muted-foreground">v{sibling.version}</span>
                      </MenuItem>
                    ))}
                    {siblings.length > 0 && <MenuSeparator className={sdkMenuSeparatorClass} />}
                    <MenuItem
                      value="project"
                      render={workspaceKind.projectLink(org, project)}
                      className={sdkMenuItemClass}
                    >
                      Browse project stacks <ArrowUpRight size={13} aria-hidden="true" />
                    </MenuItem>
                  </MenuContent>
                </Menu>
              )}
            </div>
            {workspaceKind.badge && (
              <SdkToneBadge tone="outline" className="font-mono">
                {workspaceKind.badge}
              </SdkToneBadge>
            )}
            {detail.drift && (
              <Button
                aria-label={`${driftOpen ? "Hide" : "Show"} drift details for ${name}: ${driftLabel(detail.drift)}`}
                aria-expanded={driftOpen}
                onClick={onToggleDrift}
                className={cn("inline-flex items-center gap-1 rounded-md hover:bg-accent", focusRing)}
              >
                <DriftBadge drift={detail.drift} />
                <ChevronDown size={13} aria-hidden="true" className={cn(driftOpen && "rotate-180")} />
              </Button>
            )}
            {workspaceKind.projectChip && (
              <Button
                render={workspaceKind.projectLink(org, project)}
                aria-label={`Open Terraform project ${project}`}
                className={sdkButtonClass("outline", "xs", "max-w-full truncate font-mono")}
              >
                {project}
              </Button>
            )}
          </div>

          <div className="flex items-center gap-1.5">
          {canReadAudit && (
            <Button
              render={<Link to="/console/admin/audit" search={{ org, targetId: detail.id, target: auditTarget }} />}
              aria-label={`View audit log for ${auditTarget}`}
              className={sdkButtonClass("ghost", "sm")}
            >
              <ScrollText size={14} aria-hidden="true" />
              Audit log
            </Button>
          )}
          <Toolbar aria-label={`${capitalize(workspaceKind.noun)} actions`} className="flex items-center gap-1.5">
            {onRefresh && (
              <ToolbarButton
                onClick={() => void onRefresh()}
                disabled={isRefreshing}
                className={sdkButtonClass("outline", "sm")}
              >
                <RefreshCw size={14} className={cn(isRefreshing && "animate-spin")} aria-hidden="true" />
                Refresh
              </ToolbarButton>
            )}
            {workspaceKind.canDownloadState(detail) && (
              <ToolbarButton
                onClick={() => void downloadState()}
                disabled={isDownloading}
                className={sdkButtonClass("outline", "sm")}
              >
                <Download size={14} aria-hidden="true" />
                Download state
              </ToolbarButton>
            )}
          </Toolbar>
          </div>
        </div>

        <dl className="my-3 grid grid-cols-2 gap-x-4 gap-y-2.5 border-t border-border pt-2.5 sm:grid-cols-[minmax(0,1fr)_minmax(0,1.6fr)_minmax(0,1fr)] sm:gap-6">
          <div>
            <dt className="text-[11px] font-medium text-muted-foreground">{workspaceKind.versionLabel}</dt>
            <dd className="mt-0.5 flex flex-wrap items-baseline gap-x-2 gap-y-0.5">
              <span className="font-mono text-sm font-semibold tabular-nums">v{version.toLocaleString()}</span>
              {detail.pulumiVersion && (
                <span className="text-xs text-muted-foreground">
                  {workspaceKind.toolVersion(detail.pulumiVersion)}
                </span>
              )}
            </dd>
          </div>
          <div className="order-last col-span-2 min-w-0 sm:order-0 sm:col-span-1">
            <dt className="text-[11px] font-medium text-muted-foreground">{running ? "Active run" : "Latest run"}</dt>
            {lastUpdate ? (
              <dd className="mt-0.5 flex flex-wrap items-center gap-x-2 gap-y-1">
                <RunLink detail={detail} run={lastUpdate} running={running}>
                  {running
                    ? activeRunTitle(lastUpdate)
                    : workspaceKind.runLabel(lastUpdate.kind, lastUpdate.version)}
                </RunLink>
                {!running && <SdkStatusPill status={lastUpdate.status} />}
                <span className="text-xs text-muted-foreground">
                  {lastUpdate.actor && <>{lastUpdateActorLabel(lastUpdate.actor)} · </>}
                  <SdkTimestamp value={lastUpdate.startedAt} />
                </span>
                <ActivitySource update={lastUpdate} runIdentity={running ? "active run" : "latest run"} />
              </dd>
            ) : <dd className="mt-0.5 text-sm">No runs yet</dd>}
          </div>
          <div>
            <dt className="text-[11px] font-medium text-muted-foreground">{workspaceKind.lockLabel}</dt>
            <dd className="mt-0.5 flex flex-wrap items-baseline gap-x-2 gap-y-0.5">
              <span className={cn("inline-flex items-center gap-1.5 text-sm font-medium", lock && "text-warning")}>
                {lock && <Lock size={13} aria-hidden="true" />}
                {lock ? "Locked" : "Unlocked"}
              </span>
              {lock && <span className="text-xs text-muted-foreground"><SdkTimestamp value={lock.lockedAt} /></span>}
            </dd>
          </div>
        </dl>
        {running && (
          <p role="status" className="mb-2.5 border-l-2 border-primary pl-3 text-xs text-muted-foreground">
            Resources and outputs reflect checkpoint v{version} while the run is in progress.
          </p>
        )}
      </div>

      <TabsList aria-label={`${capitalize(workspaceKind.noun)} sections`} className="relative flex flex-wrap items-center gap-0.5 border-t px-2 sm:px-4">
        <SectionTab
          value="resources"
          label="Resources"
          count={workspaceKind.stateUnreadable(detail) ? undefined : (detail.resourceCount ?? detail.resources.length)}
        />
        <SectionTab value="outputs" label="Outputs" count={outputCount} />
        <SectionTab value="activity" label="Runs" />
        <SectionTab value="history" label="State history" />
        <SectionTab value="settings" label="Settings" />
        <TabsIndicator className={sdkTabsIndicatorClass} />
      </TabsList>
    </header>
  );
}

function SectionTab({ value, label, count }: { value: string; label: string; count?: number }) {
  return (
    <TabsTab value={value} className={cn(sdkTabsTabClass, "min-h-9 px-2 py-2 sm:px-3 sm:text-sm")}>
      {label}
      {count !== undefined && (
        <span aria-hidden="true" className="rounded bg-muted px-1.5 font-mono text-[11px] tabular-nums text-muted-foreground">
          {count.toLocaleString()}
        </span>
      )}
    </TabsTab>
  );
}

function RunLink({
  detail: { org, project, name, kind },
  run,
  running,
  children,
}: {
  detail: StackDetail;
  run: NonNullable<StackDetail["lastUpdate"]>;
  running: boolean;
  children: string;
}) {
  const link = workspaceKindRules(kind).runLink(org, project, name, run);

  return (
    <Button
      aria-label={running ? `Open active run ${children}` : `Open latest run ${children}`}
      render={link}
      className={cn(
        "inline-flex items-center gap-1 rounded text-left text-sm font-semibold text-primary hover:underline",
        focusRing,
      )}
    >
      {children}
      <ArrowUpRight size={13} aria-hidden="true" />
    </Button>
  );
}
