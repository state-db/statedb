import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { useNavigate } from "@tanstack/react-router";
import { Tabs, TabsPanel } from "@ui-sdk/react/tabs";
import { useState, type ReactNode } from "react";
import { toast } from "@ui-sdk/react/toast";

import { EmptyState } from "@/components/console/EmptyState";
import { StackActivityPanel } from "@/components/stack/StackActivityPanel";
import { StackHeader } from "@/components/stack/StackHeader";
import { StackOutputsPanel } from "@/components/stack/StackOutputsPanel";
import { StackResourcesPanel } from "@/components/stack/StackResourcesPanel";
import { StackSettingsPanel } from "@/components/stack/StackSettingsPanel";
import { StackStateHistoryPanel } from "@/components/stack/StackStateHistoryPanel";
import {
  stackOutputs,
  type StackTab,
} from "@/components/stack/stack-model";
import { kindForPathProject, workspaceKindRules } from "@/components/stack/workspace-kind";
import { useCurrentUser } from "@/hooks/useCurrentUser";
import { api, NotFoundError, type RepositoryLink, type StackDetail, type Workspace } from "@/lib/api";
import { canReadAuditLog } from "@/routes/audit-log";

export {
  activeRunActorLabel,
  activeRunTitle,
  buildPropertyRows,
  buildResourceRows,
  buildResourceTree,
  containsSecret,
  defaultTreeBranchOpen,
  filterAndSortResources,
  filterResourceRows,
  formatDuration,
  lastRunLabel,
  lastUpdateActorLabel,
  maskSecrets,
  pageResources,
  propertyPriorityRank,
  propertyValuesEquivalent,
  resourceName,
  resourceTreeIndentRem,
  resourceType,
  serializeOutput,
  stackOutputs,
  type MergedPropertyRow,
  type PropertySource,
  type ResourceListRow,
  type ResourcePage,
  type ResourceTreeModel,
  type StackTab,
} from "@/components/stack/stack-model";
import { SdkLoadError, SdkSkeleton } from "@/components/sdk/controls";

export interface StackDetailViewProps {
  detail: StackDetail;
  tab: StackTab;
  onTabChange: (tab: StackTab) => void;
  isAdmin: boolean;
  canReadAudit?: boolean;
  siblingStacks?: Workspace[];
  onSelectStack?: (stackName: string) => void;
  onRefresh?: () => Promise<unknown> | void;
  isRefreshing?: boolean;
  onForceUnlock: (lockId: string) => Promise<unknown> | void;
  onCompact: () => Promise<unknown> | void;
  onDeleteStack: () => Promise<unknown> | void;
  onSetRepository?: (link: RepositoryLink) => Promise<unknown>;
  isUnlocking?: boolean;
  isCompacting?: boolean;
  isDeleting?: boolean;
  activitySlot?: ReactNode;
}

export function StackDetailView({
  detail,
  tab,
  onTabChange,
  isAdmin,
  canReadAudit,
  siblingStacks = [],
  onSelectStack,
  onRefresh,
  isRefreshing,
  onForceUnlock,
  onCompact,
  onDeleteStack,
  onSetRepository,
  isUnlocking,
  isCompacting,
  isDeleting,
  activitySlot,
}: StackDetailViewProps) {
  const workspaceKind = workspaceKindRules(detail.kind);
  const [driftOverride, setDriftOverride] = useState<{ key: string; open: boolean }>();
  const drift = detail.drift;
  const driftKey = JSON.stringify([drift?.checkId, drift?.status, drift?.checkedAt]);
  const driftOpen = driftOverride?.key === driftKey
    ? driftOverride.open
    : drift?.status === "drifted" || (drift?.status === "unknown" && !!drift.checkedAt);
  return (
    <Tabs
      value={tab}
      onValueChange={(value) => {
        if (
          value === "resources" ||
          value === "outputs" ||
          value === "activity" ||
          value === "history" ||
          value === "settings"
        ) {
          onTabChange(value);
        }
      }}
      className="mx-auto w-full max-w-[92rem] min-w-0"
    >
      <StackHeader
        driftOpen={tab === "resources" && driftOpen}
        onToggleDrift={() => {
          setDriftOverride({ key: driftKey, open: tab !== "resources" || !driftOpen });
          if (tab !== "resources") onTabChange("resources");
        }}
        detail={detail}
        outputCount={Object.keys(stackOutputs(detail.resources)).length}
        siblingStacks={siblingStacks}
        onRefresh={onRefresh}
        isRefreshing={isRefreshing}
        onSelectStack={onSelectStack}
        canReadAudit={canReadAudit}
      />

      <div className="border-t pt-4 sm:pt-5">
        <TabsPanel value="resources" keepMounted>
          <StackResourcesPanel
            driftDetail={driftOpen ? detail : undefined}
            resources={detail.resources}
            workspaceKind={workspaceKind}
            stateUnreadable={workspaceKind.stateUnreadable(detail)}
          />
        </TabsPanel>

        <TabsPanel value="outputs">
          <StackOutputsPanel
            outputs={stackOutputs(detail.resources)}
            secretsCommand={workspaceKind.secretsCommand(detail)}
            noun={workspaceKind.noun}
            emptyHint={workspaceKind.emptyOutputsHint}
          />
        </TabsPanel>

        <TabsPanel value="activity">
          {activitySlot ?? (
            <StackActivityPanel
              org={detail.org}
              project={workspaceKind.pathProject(detail.project)}
              stack={detail.name}
              workspaceKind={workspaceKind}
            />
          )}
        </TabsPanel>

        <TabsPanel value="history">
          <StackStateHistoryPanel detail={detail} />
        </TabsPanel>

        <TabsPanel value="settings">
          <StackSettingsPanel
            detail={detail}
            isAdmin={isAdmin}
            onForceUnlock={onForceUnlock}
            onCompact={onCompact}
            onDeleteStack={onDeleteStack}
            onSetRepository={onSetRepository}
            isUnlocking={isUnlocking}
            isCompacting={isCompacting}
            isDeleting={isDeleting}
          />
        </TabsPanel>
      </div>
    </Tabs>
  );
}

export function StackDetailPage({
  org,
  project,
  stack,
  tab,
  onTabChange,
}: {
  org: string;
  project: string;
  stack: string;
  tab: StackTab;
  onTabChange: (tab: StackTab) => void;
}) {
  const queryClient = useQueryClient();
  const navigate = useNavigate();
  const user = useCurrentUser();
  const queryKey = ["workspace", org, project, stack];
  const { listsSiblings, noun } = workspaceKindRules(kindForPathProject(project));
  const Noun = `${noun[0].toUpperCase()}${noun.slice(1)}`;

  const query = useQuery({
    queryKey,
    queryFn: () => api.workspaces.get(org, project, stack),
    refetchInterval: (current) =>
      current.state.data?.lastUpdate?.status === "in-progress" ? 3_000 : false,
  });

  const siblingsQuery = useQuery({
    queryKey: ["workspace-siblings", org, project],
    queryFn: () => api.workspaces.list({ org, project, page: 1 }),
    enabled: listsSiblings,
    staleTime: 30_000,
  });

  const unlock = useMutation({
    mutationFn: (lockId: string) => api.workspaces.forceUnlock(org, project, stack, lockId),
    onSuccess: async () => {
      toast.success(`${Noun} unlocked`);
      await queryClient.invalidateQueries({ queryKey });
    },
    meta: { errorToast: `Could not unlock ${noun}` },
  });

  const compact = useMutation({
    mutationFn: () => api.workspaces.compact(org, project, stack),
    onSuccess: () => toast.success("Compaction queued"),
    meta: { errorToast: "Could not queue compaction" },
  });

  const setRepository = useMutation({
    mutationFn: (link: RepositoryLink) => api.workspaces.setRepository(org, stack, link),
    onSuccess: async (_, link) => {
      toast.success(link.repository ? "Repository saved" : "Repository cleared");
      await Promise.all([
        queryClient.invalidateQueries({ queryKey }),
        queryClient.invalidateQueries({ queryKey: ["workspaces"] }),
      ]);
    },
    meta: { errorToast: "Could not save the repository" },
  });

  const deleteStack = useMutation({
    mutationFn: () => api.workspaces.delete(org, project, stack),
    onSuccess: async () => {
      toast.success(`${Noun} deleted`);
      await Promise.all([
        queryClient.invalidateQueries({ queryKey: ["workspaces"] }),
        queryClient.invalidateQueries({ queryKey: ["workspace-siblings", org, project] }),
      ]);
      await navigate({ to: "/console" });
      queryClient.removeQueries({ queryKey });
    },
    meta: { errorToast: `Could not delete ${noun}` },
  });

  if (query.isLoading) return <StackDetailSkeleton noun={noun} />;
  if (query.error instanceof NotFoundError) {
    return (
      <EmptyState
        title={`${Noun} not found`}
        description={`This ${noun} does not exist or you do not have access to it.`}
      />
    );
  }
  if (!query.data) {
    return (
      <SdkLoadError
        title={`Could not load ${noun}`}
        error={query.error}
        onRetry={() => void query.refetch()}
      />
    );
  }

  return (
    <StackDetailView
      key={query.data.id}
      detail={query.data}
      tab={tab}
      onTabChange={onTabChange}
      isAdmin={user.data?.siteAdmin === true}
      canReadAudit={user.data !== undefined && canReadAuditLog(user.data, org)}
      siblingStacks={siblingsQuery.data?.items}
      onSelectStack={
        listsSiblings
          ? (nextStack) => {
              if (nextStack === stack) return;
              void navigate({
                to: "/console/$org/$project/$stack",
                params: { org, project, stack: nextStack },
              });
            }
          : undefined
      }
      onRefresh={() => query.refetch()}
      isRefreshing={query.isFetching && !query.isLoading}
      onForceUnlock={(lockId) => unlock.mutateAsync(lockId)}
      onCompact={() => compact.mutateAsync()}
      onDeleteStack={() => deleteStack.mutateAsync()}
      onSetRepository={(link) => setRepository.mutateAsync(link)}
      isUnlocking={unlock.isPending}
      isCompacting={compact.isPending}
      isDeleting={deleteStack.isPending}
    />
  );
}

function StackDetailSkeleton({ noun }: { noun: string }) {
  return (
    <div aria-busy="true" aria-label={`Loading ${noun}`} className="mx-auto w-full max-w-[92rem] space-y-5">
      <div className="space-y-5 rounded-t-xl border bg-card p-5">
        <SdkSkeleton className="h-10 w-44" />
        <div className="flex gap-6 border-t pt-4">
          <SdkSkeleton className="h-10 w-24" />
          <SdkSkeleton className="h-10 w-40" />
          <SdkSkeleton className="h-10 w-24" />
        </div>
      </div>
      <SdkSkeleton className="h-96 w-full rounded-xl" />
    </div>
  );
}
