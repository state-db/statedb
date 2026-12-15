import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { Link } from "@tanstack/react-router";
import { Button } from "@ui-sdk/react/button";
import { toast } from "@ui-sdk/react/toast";
import { Info, Plus } from "lucide-react";
import { useMemo, useState } from "react";

import {
  SdkConfirmDialog,
  SdkDataTable,
  SdkFormDialog,
  SdkInfoTooltip,
  SdkLoadError,
  SdkSkeleton,
  SdkTextField,
  SdkTimestamp,
  type SdkColumn,
} from "@/components/sdk/controls";
import { sdkButtonClass, sdkCardClass } from "@/components/sdk/styles";
import { api, UnauthorizedError, type AdminOrganization } from "@/lib/api";
import { cn } from "@/lib/utils";

const KEY = ["admin", "orgs"] as const;
const RESERVED = new Set(["api", "pulumi", "tofu", "console", "assets", "cli-login", "welcome", "account", "user", "favicon.ico"]);
const GRAMMAR = /^[A-Za-z0-9._-]{1,100}$/;

export function orgNameError(name: string): string | undefined {
  if (name.length === 0) return "Enter a name.";
  if (!GRAMMAR.test(name)) return "Use 1–100 letters, numbers, dots, underscores, or hyphens.";
  if (RESERVED.has(name.toLowerCase())) return `${name} is reserved.`;
  return undefined;
}

export function AdminOrganizationsPage() {
  const qc = useQueryClient();
  const query = useQuery({ queryKey: KEY, queryFn: api.admin.orgs.list });
  const del = useMutation({
    mutationFn: (id: string) => api.admin.orgs.delete(id),
    onSuccess: () => {
      void qc.invalidateQueries({ queryKey: KEY });
      toast.success("Organization deleted");
    },
    onError: (error) => {
      if (!(error instanceof UnauthorizedError)) toast.error(error.message);
    },
  });
  const deleteOrg = del.mutateAsync;

  const columns = useMemo<SdkColumn<AdminOrganization>[]>(
    () => [
      {
        id: "name",
        header: "Name",
        sortValue: (org) => org.name.toLowerCase(),
        cell: (org) => <span className="font-medium">{org.name}</span>,
      },
      {
        id: "displayName",
        header: "Display name",
        sortValue: (org) => org.displayName.toLowerCase(),
        cell: (org) => org.displayName,
      },
      {
        id: "members",
        header: "Members",
        sortValue: (org) => org.members,
        cell: (org) => (
          <Button
            render={<Link to="/console/admin/orgs/$org" params={{ org: org.name }} />}
            aria-label={`${org.members} members in ${org.name}`}
            className={sdkButtonClass("ghost", "xs", "tabular-nums underline-offset-2 hover:underline")}
          >
            {org.members}
          </Button>
        ),
      },
      {
        id: "stacks",
        header: "Stacks",
        sortValue: (org) => org.stacks,
        cell: (org) => <span className="tabular-nums">{org.stacks}</span>,
      },
      {
        id: "created",
        header: "Created",
        sortValue: (org) => org.createdAt,
        cell: (org) => <SdkTimestamp value={org.createdAt} />,
      },
      {
        id: "actions",
        header: "Actions",
        hideHeader: true,
        className: "w-28",
        cell: (org) => (
          <div className="flex items-center justify-end gap-1.5">
            {org.stacks > 0 && (
              <SdkInfoTooltip
                label={`Why ${org.name} cannot be deleted`}
                content="Delete every stack in this organization first."
              >
                <Info className="size-3.5 text-muted-foreground" aria-hidden="true" />
              </SdkInfoTooltip>
            )}
            <SdkConfirmDialog
              trigger="Delete"
              triggerLabel={`Delete organization ${org.name}`}
              triggerDisabled={org.stacks > 0}
              title={`Delete ${org.name}?`}
              description="This permanently deletes the organization, its memberships, and all of its service tokens."
              confirmLabel="Delete forever"
              agentConfirmation={`Permanently deletes organization ${org.name}, its memberships, and its service tokens`}
              pendingAnnouncement="Deleting organization"
              requireText={{
                label: "Organization name",
                value: org.name,
                hint: (
                  <>
                    Type <code className="font-mono">{org.name}</code> to confirm.
                  </>
                ),
              }}
              onConfirm={() => deleteOrg(org.id).catch(() => undefined)}
            />
          </div>
        ),
      },
    ],
    [deleteOrg],
  );

  return (
    <div className="flex flex-col gap-6">
      <div className="flex flex-wrap items-end justify-between gap-3">
        <div>
          <h1 className="text-2xl font-semibold tracking-tight">Organizations</h1>
          <p className="text-sm text-muted-foreground">Create and retire empty tenants.</p>
        </div>
        <CreateOrganization />
      </div>
      {query.isLoading && (
        <div className={cn(sdkCardClass, "flex flex-col gap-2 p-4")}>
          <SdkSkeleton className="h-8 w-full" />
          <SdkSkeleton className="h-12 w-full" />
          <SdkSkeleton className="h-12 w-full" />
        </div>
      )}
      {query.isError && (
        <SdkLoadError
          title="Could not load organizations"
          retryLabel="Retry loading organizations"
          error={query.error}
          onRetry={() => void query.refetch()}
        />
      )}
      {query.isSuccess && (
        <SdkDataTable
          label="Organizations"
          noun="organizations"
          rows={query.data}
          rowKey={(org) => org.id}
          columns={columns}
          emptyTitle="No organizations"
          emptyDescription="Create an organization to give a team its own stacks."
        />
      )}
    </div>
  );
}

function CreateOrganization() {
  const qc = useQueryClient();
  const [name, setName] = useState("");
  const [displayName, setDisplayName] = useState("");
  const [submitted, setSubmitted] = useState(false);
  const mutation = useMutation({
    mutationFn: () => api.admin.orgs.create({ name, displayName: displayName.trim() }),
    onSuccess: () => {
      void qc.invalidateQueries({ queryKey: KEY });
      toast.success("Organization created");
    },
    onError: (error) => {
      if (!(error instanceof UnauthorizedError)) toast.error(error.message);
    },
  });

  const nameError = submitted || name.length > 0 ? orgNameError(name) : undefined;
  const displayNameError = submitted && displayName.trim().length === 0 ? "Enter a display name." : undefined;

  return (
    <SdkFormDialog
      trigger={
        <>
          <Plus className="size-4" aria-hidden="true" />
          Create organization
        </>
      }
      title="New organization"
      description="The name identifies the organization in stack URLs."
      submitLabel="Create"
      pending={mutation.isPending}
      onOpenChange={(open) => {
        if (!open) {
          setName("");
          setDisplayName("");
          setSubmitted(false);
        }
      }}
      onSubmit={async () => {
        setSubmitted(true);
        if (orgNameError(name) || displayName.trim().length === 0) return false;
        await mutation.mutateAsync();
      }}
    >
      <SdkTextField
        label="Organization name"
        value={name}
        onValueChange={setName}
        required
        placeholder="acme"
        error={nameError}
        inputClassName="font-mono"
      />
      <SdkTextField
        label="Organization display name"
        value={displayName}
        onValueChange={setDisplayName}
        required
        placeholder="Acme Corp"
        error={displayNameError}
      />
    </SdkFormDialog>
  );
}
