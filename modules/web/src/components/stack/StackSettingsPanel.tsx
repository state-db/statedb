import { Button } from "@ui-sdk/react/button";
import { Lock, Trash2, Unlock } from "lucide-react";
import { useState, type ReactNode } from "react";

import {
  SdkConfirmDialog,
  SdkCopyButton,
  SdkFormDialog,
  SdkTextField,
  SdkTimestamp,
} from "@/components/sdk/controls";
import { sdkButtonClass } from "@/components/sdk/styles";
import {
  terraformCloudBlock,
  terraformCredentialsBlock,
  terraformTokenVariable,
} from "@/components/stack/stack-model";
import { canDeleteStack, capitalize, workspaceKindRules } from "@/components/stack/workspace-kind";
import { useCliEndpoints } from "@/hooks/useCliEndpoints";
import type { RepositoryLink, StackDetail, WorkspaceLock } from "@/lib/api";

interface SettingsProps {
  detail: StackDetail;
  isAdmin: boolean;
  onForceUnlock: (lockId: string) => Promise<unknown> | void;
  onCompact: () => Promise<unknown> | void;
  onDeleteStack: () => Promise<unknown> | void;
  onSetRepository?: (link: RepositoryLink) => Promise<unknown>;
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
  onSetRepository,
  isUnlocking,
  isCompacting,
  isDeleting,
}: SettingsProps) {
  const tags = Object.entries(detail.tags);
  const running = detail.lastUpdate?.status === "in-progress";
  const workspaceKind = workspaceKindRules(detail.kind);
  const canDelete = canDeleteStack(detail);

  return (
    <section aria-label={`${capitalize(workspaceKind.noun)} settings`} className="divide-y rounded-xl border bg-card">
      <Setting title="Metadata">
        <dl className="space-y-3">
          <Metadata label="Created"><SdkTimestamp value={detail.createdAt} /></Metadata>
          <Metadata label="Workspace ID"><code>{detail.workspaceId}</code></Metadata>
          <Metadata label={`${capitalize(workspaceKind.noun)} UUID`}>
            <div className="flex items-center gap-2">
              <code className="wrap-anywhere">{detail.id}</code>
              <SdkCopyButton value={detail.id} label={`Copy ${workspaceKind.noun} UUID`} />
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

      <Setting title={workspaceKind.lockLabel} action={isAdmin && detail.lock && (
        <UnlockDialog key={detail.lock.lockId} noun={workspaceKind.noun} stack={detail.name} lock={detail.lock} pending={isUnlocking} onConfirm={onForceUnlock} />
      )}>
        {detail.lock ? (
          <p className="flex flex-wrap items-center gap-x-1.5 gap-y-1">
            <Lock size={14} className="text-warning" aria-hidden="true" />
            <span className="font-medium text-warning">Locked</span> since <SdkTimestamp value={detail.lock.lockedAt} />
          </p>
        ) : <p>Unlocked</p>}
      </Setting>

      {workspaceKind.settingsSection === "connect" ? (
        <>
          <Setting title="Connect">
            <TerraformConnect detail={detail} />
          </Setting>
          <Setting
            title="Repository"
            action={detail.canRename && onSetRepository && <EditRepository detail={detail} onSave={onSetRepository} />}
          >
            <LinkedRepository detail={detail} />
          </Setting>
        </>
      ) : (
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
        {isAdmin && (running || detail.lock) && <p className="mt-1 text-xs text-muted-foreground">Compaction is available after the active operation releases the {workspaceKind.noun}.</p>}
      </Setting>
      )}

      {isAdmin && (
        <Setting title="Deletion" action={
          <DeleteDialog
            name={detail.name}
            noun={workspaceKind.noun}
            stackRef={[detail.org, detail.project, detail.name].join("/")}
            disabled={!canDelete || isDeleting}
            onConfirm={onDeleteStack}
          />
        }>
          <p>Removes the {workspaceKind.noun}’s state and run history permanently.</p>
          {!canDelete && (
            <p className="mt-1 text-xs text-muted-foreground">
              {running || detail.lock
                ? `Wait until the ${workspaceKind.noun} is unlocked.`
                : workspaceKind.stateUnreadable(detail)
                  ? `The state is encrypted, so state-db cannot tell whether the ${workspaceKind.noun} still manages resources.`
                  : workspaceKind.destroyHint}
            </p>
          )}
        </Setting>
      )}
    </section>
  );
}

const REPOSITORY = /^[A-Za-z0-9][A-Za-z0-9-]{0,38}\/[A-Za-z0-9._-]{1,100}$/;

function LinkedRepository({ detail }: { detail: StackDetail }) {
  const owner = detail.tags["vcs:owner"];
  const repo = detail.tags["vcs:repo"];
  if (!owner || !repo) {
    return (
      <p>
        Not linked. The console groups workspaces by the repository and directory their
        configuration lives in; a deploy run of the GitHub Action records them.
      </p>
    );
  }
  const root = detail.tags["vcs:root"];
  return (
    <p>
      <code>
        {owner}/{repo}
      </code>
      {root ? (
        <>
          {" "}in <code>{root}/</code>
        </>
      ) : (
        " at the repository root"
      )}
    </p>
  );
}

function EditRepository({
  detail,
  onSave,
}: {
  detail: StackDetail;
  onSave: (link: RepositoryLink) => Promise<unknown>;
}) {
  const linked =
    detail.tags["vcs:owner"] && detail.tags["vcs:repo"]
      ? `${detail.tags["vcs:owner"]}/${detail.tags["vcs:repo"]}`
      : "";
  const [repository, setRepository] = useState(linked);
  const [directory, setDirectory] = useState(detail.tags["vcs:root"] ?? "");
  const [submitted, setSubmitted] = useState(false);
  const [pending, setPending] = useState(false);
  const error =
    submitted && repository.trim() && !REPOSITORY.test(repository.trim())
      ? "Use owner/name, such as acme/infra."
      : undefined;

  return (
    <SdkFormDialog
      trigger="Edit"
      triggerLabel={`Edit repository of ${detail.name}`}
      triggerClassName={sdkButtonClass("outline")}
      title={`Repository of ${detail.name}`}
      description="Where the configuration lives on GitHub. Leave the repository empty to unlink it."
      submitLabel="Save repository"
      pending={pending}
      onOpenChange={(open) => {
        if (!open) {
          setRepository(linked);
          setDirectory(detail.tags["vcs:root"] ?? "");
          setSubmitted(false);
        }
      }}
      onSubmit={async () => {
        setSubmitted(true);
        if (repository.trim() && !REPOSITORY.test(repository.trim())) return false;
        setPending(true);
        try {
          await onSave({ repository: repository.trim(), directory: directory.trim() });
        } catch {
          return false;
        } finally {
          setPending(false);
        }
      }}
    >
      <SdkTextField
        label="GitHub repository"
        value={repository}
        onValueChange={setRepository}
        placeholder="acme/infra"
        error={error}
        inputClassName="font-mono"
      />
      <SdkTextField
        label="Directory in the repository"
        value={directory}
        onValueChange={setDirectory}
        placeholder="network/prod"
        description="Empty for the repository root."
        inputClassName="font-mono"
      />
    </SdkFormDialog>
  );
}

function TerraformConnect({ detail }: { detail: StackDetail }) {
  const { host } = useCliEndpoints();
  const block = terraformCloudBlock(detail, host);
  const tokenVariable = terraformTokenVariable(host);
  return (
    <div className="space-y-2">
      <p>Add this block to the configuration, then run <code>terraform init</code> or <code>tofu init</code>.</p>
      <div className="flex items-start gap-2">
        <pre className="min-w-0 flex-1 overflow-x-auto rounded-md bg-muted p-3 font-mono text-xs">{block}</pre>
        <SdkCopyButton value={block} label={`Copy cloud block for ${detail.name}`} />
      </div>
      {tokenVariable ? (
        <p className="text-xs text-muted-foreground">
          Authenticate with an API token from your account tokens page, exported as <code>{tokenVariable}</code>.
        </p>
      ) : (
        <>
          <p className="text-xs text-muted-foreground">
            Authenticate with an API token from your account tokens page, set in the CLI configuration file (<code>~/.terraformrc</code> or <code>~/.tofurc</code>):
          </p>
          <pre className="overflow-x-auto rounded-md bg-muted p-3 font-mono text-xs">{terraformCredentialsBlock(host)}</pre>
        </>
      )}
    </div>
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

function UnlockDialog({ noun, stack, lock, pending, onConfirm }: {
  noun: string;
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
      agentConfirmation={`Releases the lock on ${noun} ${stack} and cancels the active operation`}
      pendingAnnouncement={`Releasing ${noun} lock`}
      pending={pending}
      onConfirm={() => onConfirm(lock.lockId)}
    />
  );
}

function DeleteDialog({ name, noun, stackRef, disabled, onConfirm }: {
  name: string;
  noun: string;
  stackRef: string;
  disabled?: boolean;
  onConfirm: SettingsProps["onDeleteStack"];
}) {
  return (
    <SdkConfirmDialog
      trigger={<><Trash2 size={14} aria-hidden="true" /> Delete {noun}</>}
      triggerDisabled={disabled}
      title={`Delete ${name} permanently?`}
      description={`This removes this ${noun}, its state, and its complete run history.`}
      confirmLabel="Delete permanently"
      agentConfirmation={`Permanently deletes ${noun} ${stackRef} and its run history`}
      pendingAnnouncement={`Deleting ${noun}`}
      pending={disabled}
      requireText={{
        label: `Confirm ${noun} name`,
        value: name,
        hint: <>Type <code className="text-foreground">{name}</code> to enable deletion.</>,
      }}
      onConfirm={onConfirm}
    />
  );
}
