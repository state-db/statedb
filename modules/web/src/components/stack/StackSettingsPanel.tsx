import { Button } from "@ui-sdk/react/button";
import { Lock, Trash2, Unlock } from "lucide-react";
import type { ReactNode } from "react";

import { SdkConfirmDialog, SdkCopyButton, SdkTimestamp } from "@/components/sdk/controls";
import { sdkButtonClass } from "@/components/sdk/styles";
import type { StackDetail, WorkspaceLock } from "@/lib/api";

interface SettingsProps {
  detail: StackDetail;
  isAdmin: boolean;
  onForceUnlock: (lockId: string) => Promise<unknown> | void;
  onCompact: () => Promise<unknown> | void;
  onDeleteStack: () => Promise<unknown> | void;
  isUnlocking?: boolean;
  isCompacting?: boolean;
  isDeleting?: boolean;
}

export function StackSettingsPanel({
  detail,
  isAdmin,
  onForceUnlock,
  onCompact,
  onDeleteStack,
  isUnlocking,
  isCompacting,
  isDeleting,
}: SettingsProps) {
  const tags = Object.entries(detail.tags);
  const running = detail.lastUpdate?.status === "in-progress";
  const canDelete =
    detail.resources.every((resource) => resource.type === "pulumi:pulumi:Stack") &&
    !running &&
    !detail.lock;

  return (
    <section aria-label="Stack settings" className="divide-y rounded-xl border bg-card">
      <Setting title="Metadata">
        <dl className="space-y-3">
          <Metadata label="Created"><SdkTimestamp value={detail.createdAt} /></Metadata>
          <Metadata label="Workspace ID"><code>{detail.workspaceId}</code></Metadata>
          <Metadata label="Stack UUID">
            <div className="flex items-center gap-2">
              <code className="wrap-anywhere">{detail.id}</code>
              <SdkCopyButton value={detail.id} label="Copy stack UUID" />
            </div>
          </Metadata>
          {tags.length > 0 && (
            <Metadata label="Tags">
              <ul className="flex flex-wrap gap-1.5">
                {tags.map(([key, value]) => (
                  <li key={key} className="rounded bg-muted px-1.5 py-0.5 font-mono wrap-anywhere">{key}={value}</li>
                ))}
              </ul>
            </Metadata>
          )}
        </dl>
      </Setting>

      <Setting title="Update lock" action={isAdmin && detail.lock && (
        <UnlockDialog key={detail.lock.lockId} stack={detail.name} lock={detail.lock} pending={isUnlocking} onConfirm={onForceUnlock} />
      )}>
        {detail.lock ? (
          <p className="flex flex-wrap items-center gap-x-1.5 gap-y-1">
            <Lock size={14} className="text-warning" aria-hidden="true" />
            <span className="font-medium text-warning">Locked</span> since <SdkTimestamp value={detail.lock.lockedAt} />
          </p>
        ) : <p>Unlocked</p>}
      </Setting>

      <Setting title="Compaction" action={isAdmin && (
        <Button
          onClick={onCompact}
          disabled={isCompacting || Boolean(detail.lock) || running}
          pendingAnnouncement="Queueing compaction"
          className={sdkButtonClass("outline")}
        >
          Compact now
        </Button>
      )}>
        <p>Base snapshot <code>v{detail.baseSnapshotVersion}</code> · {detail.journalEntriesSinceCompaction.toLocaleString()} journal entries since snapshot</p>
        {isAdmin && (running || detail.lock) && <p className="mt-1 text-xs text-muted-foreground">Compaction is available after the active operation releases the stack.</p>}
      </Setting>

      {isAdmin && (
        <Setting title="Deletion" action={
          <DeleteDialog
            name={detail.name}
            stackRef={[detail.org, detail.project, detail.name].join("/")}
            disabled={!canDelete || isDeleting}
            onConfirm={onDeleteStack}
          />
        }>
          <p>Removes the stack’s state and run history permanently.</p>
          {!canDelete && (
            <p className="mt-1 text-xs text-muted-foreground">
              {running || detail.lock ? "Wait until the stack is unlocked." : "Destroy the stack’s resources with the Pulumi CLI before deleting it."}
            </p>
          )}
        </Setting>
      )}
    </section>
  );
}

function Setting({ title, action, children }: { title: string; action?: ReactNode; children: ReactNode }) {
  return (
    <section className="grid items-start gap-3 px-4 py-4 sm:px-5 md:grid-cols-[8.5rem_minmax(0,1fr)_auto]">
      <h2 className="text-sm font-semibold">{title}</h2>
      <div className="min-w-0 text-sm">{children}</div>
      {action && <div className="md:justify-self-end">{action}</div>}
    </section>
  );
}

function Metadata({ label, children }: { label: string; children: ReactNode }) {
  return (
    <div className="grid items-center gap-1 text-xs sm:grid-cols-[8rem_minmax(0,1fr)]">
      <dt className="text-muted-foreground">{label}</dt>
      <dd className="min-w-0 wrap-anywhere">{children}</dd>
    </div>
  );
}

function UnlockDialog({ stack, lock, pending, onConfirm }: {
  stack: string;
  lock: WorkspaceLock;
  pending?: boolean;
  onConfirm: SettingsProps["onForceUnlock"];
}) {
  return (
    <SdkConfirmDialog
      trigger={<><Unlock size={14} aria-hidden="true" /> Force unlock</>}
      title={`Force unlock ${stack}?`}
      description="This releases the current lock and cancels the operation that holds it."
      confirmLabel="Confirm force unlock"
      agentConfirmation={`Releases the lock on stack ${stack} and cancels the active operation`}
      pendingAnnouncement="Releasing stack lock"
      pending={pending}
      onConfirm={() => onConfirm(lock.lockId)}
    />
  );
}

function DeleteDialog({ name, stackRef, disabled, onConfirm }: {
  name: string;
  stackRef: string;
  disabled?: boolean;
  onConfirm: SettingsProps["onDeleteStack"];
}) {
  return (
    <SdkConfirmDialog
      trigger={<><Trash2 size={14} aria-hidden="true" /> Delete stack</>}
      triggerDisabled={disabled}
      title={`Delete ${name} permanently?`}
      description="This removes this stack, its state, and its complete run history."
      confirmLabel="Delete permanently"
      agentConfirmation={`Permanently deletes stack ${stackRef} and its run history`}
      pendingAnnouncement="Deleting stack"
      pending={disabled}
      requireText={{
        label: "Confirm stack name",
        value: name,
        hint: <>Type <code className="text-foreground">{name}</code> to enable deletion.</>,
      }}
      onConfirm={onConfirm}
    />
  );
}
