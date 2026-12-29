import {
  useMutation,
  useQuery,
  useQueryClient,
  type UseQueryResult,
} from "@tanstack/react-query";
import { Button } from "@ui-sdk/react/button";
import { toast } from "@ui-sdk/react/toast";
import { formatDistanceToNow } from "date-fns";
import { Unlock } from "lucide-react";
import { useEffect, useMemo, useState, type ReactNode } from "react";

import {
  SdkCallout,
  SdkConfirmDialog,
  SdkDataTable,
  SdkLoadError,
  SdkSkeleton,
  SdkTimestamp,
  SdkToneBadge,
  type SdkColumn,
  type ToneVariant,
} from "@/components/sdk/controls";
import { focusRing, sdkButtonClass, sdkCardClass } from "@/components/sdk/styles";
import { workspaceKindRules } from "@/components/stack/workspace-kind";
import {
  api,
  type AdminCompactionJob,
  type AdminLock,
} from "@/lib/api";
import { cn } from "@/lib/utils";

const LOCKS_KEY = ["admin", "operations", "locks"] as const;
const JOBS_KEY = ["admin", "operations", "compaction-jobs"] as const;

export function AdminOperationsPage() {
  const locks = useQuery({
    queryKey: LOCKS_KEY,
    queryFn: api.admin.operations.locks,
    refetchInterval: 5_000,
  });
  const jobs = useQuery({
    queryKey: JOBS_KEY,
    queryFn: api.admin.operations.compactionJobs,
    refetchInterval: 5_000,
  });

  return (
    <div className="flex flex-col gap-6">
      <div className="flex flex-col gap-1">
        <h1 className="text-2xl font-semibold tracking-tight">Operations</h1>
        <p className="text-sm text-muted-foreground">
          Diagnose active stack locks and compaction queue health.
        </p>
      </div>
      <LocksSection query={locks} />
      <CompactionSection query={jobs} />
    </div>
  );
}

function Section({ title, description, children }: { title: string; description: string; children: ReactNode }) {
  return (
    <section aria-label={title} className={`${sdkCardClass} flex flex-col gap-4 p-4 sm:p-6`}>
      <div className="flex flex-col gap-1">
        <h2 className="text-base font-semibold">{title}</h2>
        <p className="text-sm text-muted-foreground">{description}</p>
      </div>
      {children}
    </section>
  );
}

function LocksSection({ query }: { query: UseQueryResult<AdminLock[], Error> }) {
  const queryClient = useQueryClient();
  const unlock = useMutation({
    mutationFn: (lock: AdminLock) => {
      const project = workspaceKindRules(lock.kind).pathProject(lock.project);
      return api.workspaces.forceUnlock(lock.org, project, lock.stack, lock.lockId);
    },
    onSuccess: async (_, lock) => {
      const project = workspaceKindRules(lock.kind).pathProject(lock.project);
      toast.success(`${stackPath(lock)} unlocked`);
      await Promise.all([
        queryClient.invalidateQueries({ queryKey: LOCKS_KEY }),
        queryClient.invalidateQueries({
          queryKey: ["workspace", lock.org, project, lock.stack],
        }),
      ]);
    },
    meta: { errorToast: "Could not force unlock stack" },
  });
  const forceUnlock = unlock.mutateAsync;

  const columns = useMemo<SdkColumn<AdminLock>[]>(
    () => [
      {
        id: "stack",
        header: "Stack",
        sortValue: stackPath,
        cell: (lock) => (
          <StackLink
            item={lock}
            label={`Open locked stack ${stackPath(lock)} (#${lock.lockId.slice(-8)})`}
          />
        ),
      },
      { id: "holder", header: "Locked by", sortValue: (lock) => holderLabel(lock).toLowerCase(), cell: (lock) => <LockHolder lock={lock} /> },
      { id: "acquired", header: "Acquired", className: "whitespace-nowrap", sortValue: (lock) => lock.acquiredAt, cell: (lock) => <SdkTimestamp value={lock.acquiredAt} /> },
      { id: "expires", header: "Expires", sortValue: (lock) => lock.expiresAt, cell: (lock) => lock.update ? <Countdown expiresAt={lock.expiresAt} /> : "When unlocked" },
      { id: "update", header: "Update", cell: (lock) => <UpdateLink lock={lock} /> },
      {
        id: "action",
        header: "Action",
        hideHeader: true,
        className: "text-right",
        cell: (lock) => {
          const path = stackPath(lock);
          const shortId = lock.lockId.slice(-8);
          return (
            <SdkConfirmDialog
              trigger={<><Unlock className="size-4" aria-hidden="true" />Force unlock</>}
              triggerLabel={`Force unlock ${path} (#${shortId})`}
              triggerClassName={sdkButtonClass("destructive", "sm", "whitespace-nowrap")}
              title={`Confirm unlock of ${path} (#${shortId})?`}
              description={`Held by ${holderLabel(lock)}, acquired ${formatDistanceToNow(new Date(lock.acquiredAt), { addSuffix: true })}. ${lock.update ? "This cancels the update and releases its lease. A Pulumi process that is still running fails on its next request." : "This releases the Terraform workspace lock. A Terraform or OpenTofu run that is still going fails when it next writes state."}`}
              confirmLabel="Release lock"
              agentConfirmation={lock.update ? `Cancels the running update on ${path} and releases its lock; a Pulumi process still running fails` : `Releases the Terraform workspace lock on ${path}; a run still going fails when it next writes state`}
              pendingAnnouncement="Releasing lock"
              onConfirm={() => forceUnlock(lock).catch(() => undefined)}
            />
          );
        },
      },
    ],
    [forceUnlock],
  );

  return (
    <Section title="Active locks" description="Live Pulumi update leases and Terraform workspace locks. Expired leases are excluded.">
      {query.isLoading ? (
        <TableSkeleton />
      ) : query.error && !query.data ? (
        <SdkLoadError
          title="Could not load active locks"
          error={query.error}
          onRetry={() => void query.refetch()}
          retryLabel="Retry loading locks"
        />
      ) : (
        <>
          {query.isError && (
            <RefreshWarning
              title="Could not refresh active locks"
              error={query.error}
              retryLabel="Retry refreshing locks"
              onRetry={() => void query.refetch()}
            />
          )}
          <SdkDataTable
            label="Active locks"
            noun="lock"
            sortScope="locks"
            rows={query.data ?? []}
            rowKey={(lock) => lock.lockId}
            columns={columns}
            emptyTitle="No stacks are locked"
            emptyDescription="Stacks with a running Pulumi update or a locked Terraform workspace appear here."
          />
        </>
      )}
    </Section>
  );
}

const jobColumns: SdkColumn<AdminCompactionJob>[] = [
  {
    id: "stack",
    header: "Stack",
    className: "whitespace-nowrap",
    sortValue: stackPath,
    cell: (job) => (
      <StackLink
        item={job}
        label={`Open compaction stack ${stackPath(job)} (#${job.id.slice(-8)})`}
      />
    ),
  },
  { id: "status", header: "Status", sortValue: (job) => job.status, cell: (job) => <CompactionStatus status={job.status} /> },
  { id: "attempts", header: "Attempts", sortValue: (job) => job.attempts, cell: (job) => job.attempts },
  { id: "queued", header: "Queued", className: "whitespace-nowrap", sortValue: (job) => job.createdAt, cell: (job) => <SdkTimestamp value={job.createdAt} /> },
  {
    id: "progress",
    header: "Started / completed",
    className: "whitespace-nowrap",
    cell: (job) => (
      <>
        {job.startedAt ? (
          <div>Started <SdkTimestamp value={job.startedAt} /></div>
        ) : (
          <span className="text-muted-foreground">Not started</span>
        )}
        {job.completedAt && <div>Completed <SdkTimestamp value={job.completedAt} /></div>}
      </>
    ),
  },
  { id: "error", header: "Error", cell: (job) => <CompactionError job={job} /> },
];

function CompactionSection({ query }: { query: UseQueryResult<AdminCompactionJob[], Error> }) {
  return (
    <Section
      title="Compaction"
      description="Active queue entries followed by the 50 most recent completed or failed jobs."
    >
      {query.isLoading ? (
        <TableSkeleton />
      ) : query.error && !query.data ? (
        <SdkLoadError
          title="Could not load compaction jobs"
          error={query.error}
          onRetry={() => void query.refetch()}
          retryLabel="Retry loading compaction jobs"
        />
      ) : (
        <>
          {query.isError && (
            <RefreshWarning
              title="Could not refresh compaction jobs"
              error={query.error}
              retryLabel="Retry refreshing compaction jobs"
              onRetry={() => void query.refetch()}
            />
          )}
          <SdkDataTable
            label="Compaction jobs"
            noun="job"
            sortScope="jobs"
            rows={query.data ?? []}
            rowKey={(job) => job.id}
            columns={jobColumns}
            emptyTitle="No compaction jobs"
            emptyDescription="Queued and recent compaction jobs appear here."
          />
        </>
      )}
    </Section>
  );
}

function stackPath(item: Pick<AdminLock, "org" | "project" | "stack">): string {
  return `${item.org}/${item.project}/${item.stack}`;
}

function StackLink({
  item,
  label,
}: {
  item: Pick<AdminLock, "org" | "project" | "stack" | "kind">;
  label: string;
}) {
  return (
    <Button
      aria-label={label}
      render={workspaceKindRules(item.kind).stackLink(item.org, item.project, item.stack)}
      className={cn("inline-flex rounded font-medium hover:underline", focusRing)}
    >
      {stackPath(item)}
    </Button>
  );
}

function UpdateLink({ lock }: { lock: AdminLock }) {
  const update = lock.update;
  if (!update) {
    return <span className="text-muted-foreground">Terraform lock</span>;
  }
  const path = stackPath(lock);
  const shortId = update.id.slice(-8);
  return update.preview ? (
    <Button
      aria-label={`Open preview (#${shortId}) for ${path}`}
      render={workspaceKindRules(lock.kind).runLink(lock.org, lock.project, lock.stack, {
        id: update.id,
        version: null,
      })}
      className={cn("inline-flex whitespace-nowrap rounded hover:underline", focusRing)}
    >
      Preview
    </Button>
  ) : (
    <Button
      aria-label={`Open update #${update.version} (#${shortId}) for ${path}`}
      render={workspaceKindRules(lock.kind).runLink(lock.org, lock.project, lock.stack, update)}
      className={cn("inline-flex whitespace-nowrap rounded hover:underline", focusRing)}
    >
      Update #{update.version}
    </Button>
  );
}

function LockHolder({ lock }: { lock: AdminLock }) {
  return (
    <div className="flex items-center gap-2">
      <span>{holderLabel(lock)}</span>
      {lock.holder.kind === "service" && <SdkToneBadge tone="outline">service</SdkToneBadge>}
    </div>
  );
}

export function holderLabel(lock: Pick<AdminLock, "holder">): string {
  return lock.holder.displayName ?? lock.holder.email ?? lock.holder.fallback;
}

function Countdown({ expiresAt }: { expiresAt: string }) {
  const [now, setNow] = useState(() => Date.now());
  useEffect(() => {
    const timer = window.setInterval(() => setNow(Date.now()), 1_000);
    return () => window.clearInterval(timer);
  }, []);
  const iso = new Date(expiresAt).toISOString();
  return (
    <time dateTime={iso} title={iso} className="tabular-nums">
      {formatCountdown(expiresAt, now)}
    </time>
  );
}

export function formatCountdown(expiresAt: string, now: number): string {
  const seconds = Math.max(0, Math.ceil((new Date(expiresAt).getTime() - now) / 1_000));
  if (seconds === 0) return "expired";
  const minutes = Math.floor(seconds / 60);
  const remainder = seconds % 60;
  return minutes > 0 ? `${minutes}m ${remainder}s` : `${remainder}s`;
}

const statusTones: Record<AdminCompactionJob["status"], ToneVariant> = {
  pending: "muted",
  running: "info",
  completed: "success",
  failed: "destructive",
};

function CompactionStatus({ status }: { status: AdminCompactionJob["status"] }) {
  return <SdkToneBadge tone={statusTones[status]}>{status}</SdkToneBadge>;
}

function CompactionError({ job }: { job: AdminCompactionJob }) {
  if (!job.errorMessage) return <span className="text-muted-foreground">—</span>;
  const prefix = job.status === "pending" ? "Last attempt: " : "";
  return <p className="min-w-48 max-w-96 break-words">{prefix}{job.errorMessage}</p>;
}

function RefreshWarning({
  title,
  error,
  retryLabel,
  onRetry,
}: {
  title: string;
  error: unknown;
  retryLabel: string;
  onRetry: () => void;
}) {
  return (
    <SdkCallout tone="warning" title={title}>
      <p>
        Showing the last loaded data.
        {error instanceof Error && error.message ? ` ${error.message}` : ""}
      </p>
      <div className="mt-2">
        <Button onClick={onRetry} className={sdkButtonClass("outline", "sm")}>
          {retryLabel}
        </Button>
      </div>
    </SdkCallout>
  );
}

function TableSkeleton() {
  return (
    <div className="flex flex-col gap-3">
      <SdkSkeleton className="h-10 w-full" />
      <SdkSkeleton className="h-16 w-full" />
      <SdkSkeleton className="h-16 w-full" />
    </div>
  );
}
