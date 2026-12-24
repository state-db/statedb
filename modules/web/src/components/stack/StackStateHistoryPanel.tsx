import { useState } from "react";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { Button } from "@ui-sdk/react/button";
import { toast } from "@ui-sdk/react/toast";
import { ArrowUpRight, Download, History, LoaderCircle, RotateCcw } from "lucide-react";

import { EmptyState } from "@/components/console/EmptyState";
import {
  SdkCallout,
  SdkConfirmDialog,
  SdkLoadError,
  SdkPagination,
  SdkSkeleton,
  SdkTimestamp,
  SdkToneBadge,
} from "@/components/sdk/controls";
import { focusRing, sdkButtonClass } from "@/components/sdk/styles";
import { ActivityActorCell } from "@/components/stack/StackActivityPanel";
import { saveJson } from "@/components/stack/stack-model";
import { workspaceKindRules, type WorkspaceKindRules } from "@/components/stack/workspace-kind";
import { api, type StackDetail, type StateHistoryPage, type StateVersionRow } from "@/lib/api";

/** Earlier state versions of a stack, each downloadable and restorable as the current state. */
export function StackStateHistoryPanel({ detail }: { detail: StackDetail }) {
  const queryClient = useQueryClient();
  const workspaceKind = workspaceKindRules(detail.kind);
  const { org, name: stack } = detail;
  const project = workspaceKind.pathProject(detail.project);
  const [page, setPage] = useState(1);
  const historyKey = ["stack-state-versions", org, project, stack];

  const history = useQuery({
    queryKey: [...historyKey, page],
    queryFn: () => api.workspaces.stateVersions(org, project, stack, page),
  });

  const download = useMutation({
    mutationFn: async (version: number) => {
      const checkpoint = await api.workspaces.downloadStateVersion(org, project, stack, version);
      const file = workspaceKind.redactedExport(checkpoint, detail.project, `${stack}-v${version}`);
      saveJson(file.json, file.filename);
    },
    meta: { errorToast: "Could not download the state version" },
  });

  const restore = useMutation({
    mutationFn: ({ version, currentState }: { version: number; currentState: string }) =>
      api.workspaces.restoreStateVersion(org, project, stack, version, currentState),
    onSuccess: async (restored, { version }) => {
      toast.success(`Restored version ${version} as version ${restored.version}`);
      setPage(1);
      await Promise.all([
        queryClient.invalidateQueries({ queryKey: historyKey }),
        queryClient.invalidateQueries({ queryKey: ["workspace", org, project, stack] }),
        queryClient.invalidateQueries({ queryKey: ["stack-updates", org, project, stack] }),
      ]);
    },
    meta: { errorToast: "Could not restore the state version" },
  });

  return (
    <StackStateHistoryView
      org={org}
      project={project}
      stack={stack}
      displayPath={workspaceKind.displayPath(org, detail.project, stack)}
      workspaceKind={workspaceKind}
      data={history.data}
      isLoading={history.isLoading}
      error={history.error}
      page={page}
      onPageChange={setPage}
      onRetry={() => void history.refetch()}
      onDownload={(version) => download.mutateAsync(version)}
      onRestore={(version, currentState) => restore.mutateAsync({ version, currentState })}
      isRestoring={restore.isPending}
    />
  );
}

export function StackStateHistoryView({
  org,
  project,
  stack,
  displayPath,
  workspaceKind,
  data,
  isLoading,
  error,
  page,
  onPageChange,
  onRetry,
  onDownload,
  onRestore,
  isRestoring,
}: {
  org: string;
  project: string;
  stack: string;
  displayPath: string;
  workspaceKind: WorkspaceKindRules;
  data?: StateHistoryPage;
  isLoading: boolean;
  error: unknown;
  page: number;
  onPageChange: (page: number) => void;
  onRetry: () => void;
  onDownload: (version: number) => Promise<unknown>;
  onRestore: (version: number, currentState: string) => Promise<unknown>;
  isRestoring: boolean;
}) {
  if (isLoading) {
    return (
      <div className="flex flex-col gap-2">
        {Array.from({ length: 5 }, (_, index) => (
          <SdkSkeleton key={index} className="h-11 w-full rounded-lg" />
        ))}
      </div>
    );
  }
  if (error || !data) {
    return <SdkLoadError title="Could not load state history" error={error} onRetry={onRetry} />;
  }

  const pageCount = Math.max(1, Math.ceil(data.total / data.pageSize));
  const current = page === 1 ? data.versions[0]?.version : undefined;

  return (
    <section aria-label="State history" className="flex flex-col gap-3.5">
      <div className="flex flex-wrap items-center justify-between gap-2.5">
        <h2 className="text-sm font-semibold">State history</h2>
        <span className="text-xs text-muted-foreground tabular-nums">
          {data.total.toLocaleString()} {data.total === 1 ? "version" : "versions"}
        </span>
      </div>

      {data.versions.length === 0 ? (
        <EmptyState
          icon={History}
          title="No state versions yet"
          description="Each applied run writes a state version that appears here."
        />
      ) : (
        <ol aria-label="State versions" className="divide-y rounded-xl border bg-card">
          {data.versions.map((row) => (
            <StateVersionItem
              key={row.version}
              row={row}
              isCurrent={row.version === current}
              org={org}
              project={project}
              stack={stack}
              displayPath={displayPath}
              workspaceKind={workspaceKind}
              canRestore={data.canRestore}
              onDownload={onDownload}
              onRestore={onRestore}
              isRestoring={isRestoring}
            />
          ))}
        </ol>
      )}

      <SdkPagination
        label="State history pagination"
        jumpLabel="Jump to state history page"
        noun="versions"
        totalItems={data.total}
        page={page}
        pageCount={pageCount}
        pageSize={data.pageSize}
        onPageChange={onPageChange}
      />
    </section>
  );
}

function StateVersionItem({
  row,
  isCurrent,
  org,
  project,
  stack,
  displayPath,
  workspaceKind,
  canRestore,
  onDownload,
  onRestore,
  isRestoring,
}: {
  row: StateVersionRow;
  isCurrent: boolean;
  org: string;
  project: string;
  stack: string;
  displayPath: string;
  workspaceKind: WorkspaceKindRules;
  canRestore: boolean;
  onDownload: (version: number) => Promise<unknown>;
  onRestore: (version: number, currentState: string) => Promise<unknown>;
  isRestoring: boolean;
}) {
  const { version } = row;
  return (
    <li className="grid min-w-0 gap-2 px-4 py-3 sm:grid-cols-[minmax(0,1fr)_auto] sm:items-center sm:gap-6">
      <div className="flex min-w-0 flex-wrap items-center gap-x-2.5 gap-y-1">
        <Button
          render={workspaceKind.runLink(org, project, stack, { id: row.updateId, version })}
          aria-label={`Open the run that wrote version ${version} of ${stack}`}
          className={`inline-flex cursor-pointer items-center gap-1 rounded text-sm font-semibold text-primary hover:underline ${focusRing}`}
        >
          Version {version}
          <ArrowUpRight size={13} aria-hidden="true" />
        </Button>
        {isCurrent && <SdkToneBadge tone="success">Current</SdkToneBadge>}
        {row.restoredFrom !== null && (
          <SdkToneBadge tone="outline">Restored from v{row.restoredFrom}</SdkToneBadge>
        )}
        {workspaceKind.showsSerial && row.serial !== null && (
          <span className="font-mono text-xs text-muted-foreground tabular-nums">serial {row.serial}</span>
        )}
        <span className="text-xs text-muted-foreground tabular-nums">
          {row.resourceCount === null
            ? "resources unknown"
            : `${row.resourceCount.toLocaleString()} ${row.resourceCount === 1 ? "resource" : "resources"}`}
        </span>
      </div>
      <div className="flex flex-wrap items-center gap-x-3 gap-y-1.5 text-xs text-muted-foreground sm:justify-end">
        <ActivityActorCell actor={row.actor} runIdentity={`version ${version} of ${stack}`} />
        <SdkTimestamp value={row.createdAt} />
        {row.downloadable ? (
          <Button
            onClick={() => onDownload(version)}
            aria-label={`Download version ${version} of ${stack}`}
            pendingAnnouncement={`Downloading version ${version}`}
            className={sdkButtonClass("outline", "xs")}
          >
            <Download data-show="idle" className="size-3" aria-hidden="true" />
            <LoaderCircle data-show="pending" className="size-3 animate-spin" aria-hidden="true" />
            Download
          </Button>
        ) : (
          <span>Not downloadable: the state is encrypted</span>
        )}
        {canRestore && !isCurrent && (
          <RestoreVersionDialog
            org={org}
            project={project}
            stack={stack}
            displayPath={displayPath}
            version={version}
            workspaceKind={workspaceKind}
            onRestore={onRestore}
            isRestoring={isRestoring}
          />
        )}
      </div>
    </li>
  );
}

function RestoreVersionDialog({
  org,
  project,
  stack,
  displayPath,
  version,
  workspaceKind,
  onRestore,
  isRestoring,
}: {
  org: string;
  project: string;
  stack: string;
  displayPath: string;
  version: number;
  workspaceKind: WorkspaceKindRules;
  onRestore: (version: number, currentState: string) => Promise<unknown>;
  isRestoring: boolean;
}) {
  const [open, setOpen] = useState(false);
  // Each opening compares once; the restore confirms the state the user reviewed.
  const [opening, setOpening] = useState(0);
  const preview = useQuery({
    queryKey: ["stack-restore-preview", org, project, stack, version, opening],
    queryFn: () => api.workspaces.restorePreview(org, project, stack, version),
    enabled: open,
    staleTime: Infinity,
    gcTime: 0,
    refetchOnWindowFocus: false,
    refetchOnReconnect: false,
  });
  const refusal = preview.data?.refusal ?? null;

  return (
    <SdkConfirmDialog
      trigger={
        <>
          <RotateCcw className="size-3" aria-hidden="true" />
          Restore…
        </>
      }
      triggerLabel={`Restore version ${version} of ${stack}…`}
      triggerClassName={sdkButtonClass("outline", "xs", "text-destructive")}
      title={`Restore ${stack} to version ${version}?`}
      description={workspaceKind.restoreDescription(version)}
      confirmLabel="Restore state"
      agentConfirmation={`Restore ${displayPath} to version ${version}`}
      pendingAnnouncement={`Restoring version ${version}`}
      pending={isRestoring}
      confirmDisabled={!preview.data || refusal !== null}
      onOpenChange={(next) => {
        if (next) setOpening((count) => count + 1);
        setOpen(next);
      }}
      onConfirm={() => (preview.data ? onRestore(version, preview.data.currentState) : undefined)}
    >
      <div className="mt-4" aria-live="polite">
        {preview.isLoading ? (
          <p className="text-sm text-muted-foreground">Comparing with the current state…</p>
        ) : preview.error ? (
          <SdkCallout tone="destructive" title="Could not compare with the current state">
            {preview.error instanceof Error ? preview.error.message : String(preview.error)}
          </SdkCallout>
        ) : refusal !== null ? (
          <SdkCallout tone="destructive" title={`Version ${version} cannot be restored`}>
            {refusal}
          </SdkCallout>
        ) : preview.data ? (
          <RestoreSummary {...preview.data} />
        ) : null}
      </div>
    </SdkConfirmDialog>
  );
}

function RestoreSummary({ added, removed, changed }: { added: number; removed: number; changed: number }) {
  if (added + removed + changed === 0) {
    return <p className="text-sm text-muted-foreground">Resources match the current state.</p>;
  }
  return (
    <div className="flex flex-wrap items-center gap-2 text-sm">
      <span className="text-muted-foreground">Against the current state:</span>
      <span className="flex items-center gap-1 font-mono">
        {added > 0 && <SdkToneBadge tone="success">+{added} added</SdkToneBadge>}
        {changed > 0 && <SdkToneBadge tone="warning">~{changed} changed</SdkToneBadge>}
        {removed > 0 && <SdkToneBadge tone="destructive">-{removed} removed</SdkToneBadge>}
      </span>
    </div>
  );
}
