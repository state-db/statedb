import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { useNavigate } from "@tanstack/react-router";
import { Tabs, TabsPanel } from "@ui-sdk/react/tabs";
import type { ReactNode } from "react";
import { toast } from "@ui-sdk/react/toast";

import { EmptyState } from "@/components/console/EmptyState";
import { StackActivityPanel } from "@/components/stack/StackActivityPanel";
import { StackHeader } from "@/components/stack/StackHeader";
import { StackOutputsPanel } from "@/components/stack/StackOutputsPanel";
import { StackResourcesPanel } from "@/components/stack/StackResourcesPanel";
import { StackSettingsPanel } from "@/components/stack/StackSettingsPanel";
import {
  stackOutputs,
  type StackTab,
} from "@/components/stack/stack-model";
import { useCurrentUser } from "@/hooks/useCurrentUser";
import { api, NotFoundError, UnauthorizedError, type StackDetail, type Workspace } from "@/lib/api";

export {
  activeRunActorLabel,
  activeRunTitle,
  buildPropertyRows,
  buildResourceRows,
  buildResourceTree,
  calculateChangeSummary,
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
  siblingStacks?: Workspace[];
  onSelectStack?: (stackName: string) => void;
  onRefresh?: () => Promise<unknown> | void;
  isRefreshing?: boolean;
  onForceUnlock: (lockId: string) => Promise<unknown> | void;
  onCompact: () => Promise<unknown> | void;
  onDeleteStack: () => Promise<unknown> | void;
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
  siblingStacks = [],
  onSelectStack,
  onRefresh,
  isRefreshing,
  onForceUnlock,
  onCompact,
  onDeleteStack,
  isUnlocking,
  isCompacting,
  isDeleting,
  activitySlot,
}: StackDetailViewProps) {
  return (
    <Tabs
      value={tab}
      onValueChange={(value) => {
        if (
          value === "resources" ||
          value === "outputs" ||
          value === "activity" ||
          value === "settings"
        ) {
          onTabChange(value);
        }
      }}
      className="mx-auto w-full max-w-[92rem] min-w-0"
    >
      <StackHeader
        detail={detail}
        outputCount={Object.keys(stackOutputs(detail.resources)).length}
        siblingStacks={siblingStacks}
        onRefresh={onRefresh}
        isRefreshing={isRefreshing}
        onSelectStack={onSelectStack}
      />

      <div className="border-t pt-4 sm:pt-5">
        <TabsPanel value="resources" keepMounted>
          <StackResourcesPanel resources={detail.resources} />
        </TabsPanel>

        <TabsPanel value="outputs">
          <StackOutputsPanel outputs={stackOutputs(detail.resources)} />
        </TabsPanel>

        <TabsPanel value="activity">
          {activitySlot ?? (
            <StackActivityPanel org={detail.org} project={detail.project} stack={detail.name} />
          )}
        </TabsPanel>

        <TabsPanel value="settings">
          <StackSettingsPanel
            detail={detail}
            isAdmin={isAdmin}
            onForceUnlock={onForceUnlock}
            onCompact={onCompact}
            onDeleteStack={onDeleteStack}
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

  const query = useQuery({
    queryKey,
    queryFn: () => api.workspaces.get(org, project, stack),
    refetchInterval: (current) =>
      current.state.data?.lastUpdate?.status === "in-progress" ? 3_000 : false,
  });

  const siblingsQuery = useQuery({
    queryKey: ["workspace-siblings", org, project],
    queryFn: () => api.workspaces.list({ org, project, page: 1 }),
    staleTime: 30_000,
  });

  const unlock = useMutation({
    mutationFn: (lockId: string) => api.workspaces.forceUnlock(org, project, stack, lockId),
    onSuccess: async () => {
      toast.success("Stack unlocked");
      await queryClient.invalidateQueries({ queryKey });
    },
    onError: (error) => {
      if (!(error instanceof UnauthorizedError)) {
        toast.error("Could not unlock stack", { description: error.message });
      }
    },
  });

  const compact = useMutation({
    mutationFn: () => api.workspaces.compact(org, project, stack),
    onSuccess: () => toast.success("Compaction queued"),
    onError: (error) => {
      if (!(error instanceof UnauthorizedError)) {
        toast.error("Could not queue compaction", { description: error.message });
      }
    },
  });

  const deleteStack = useMutation({
    mutationFn: () => api.workspaces.delete(org, project, stack),
    onSuccess: () => {
      toast.success("Stack deleted");
      void queryClient.invalidateQueries({ queryKey: ["workspace-siblings", org, project] });
      void navigate({ to: "/console" });
    },
    onError: (error) => {
      if (!(error instanceof UnauthorizedError)) {
        toast.error("Could not delete stack", { description: error.message });
      }
    },
  });

  if (query.isLoading) return <StackDetailSkeleton />;
  if (query.error instanceof NotFoundError) {
    return (
      <EmptyState
        title="Stack not found"
        description="This stack does not exist or you do not have access to it."
      />
    );
  }
  if (!query.data) {
    return (
      <SdkLoadError
        title="Could not load stack"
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
      siblingStacks={siblingsQuery.data?.items}
      onSelectStack={(nextStack) => {
        if (nextStack === stack) return;
        void navigate({
          to: "/console/$org/$project/$stack",
          params: { org, project, stack: nextStack },
        });
      }}
      onRefresh={() => query.refetch()}
      isRefreshing={query.isFetching && !query.isLoading}
      onForceUnlock={(lockId) => unlock.mutateAsync(lockId)}
      onCompact={() => compact.mutateAsync()}
      onDeleteStack={() => deleteStack.mutateAsync()}
      isUnlocking={unlock.isPending}
      isCompacting={compact.isPending}
      isDeleting={deleteStack.isPending}
    />
  );
}

function StackDetailSkeleton() {
  return (
    <div aria-busy="true" aria-label="Loading stack" className="mx-auto w-full max-w-[92rem] space-y-5">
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
