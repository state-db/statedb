import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { Link } from "@tanstack/react-router";
import { Button } from "@ui-sdk/react/button";
import { toast } from "@ui-sdk/react/toast";
import { FolderX, Info, Layers, Plus } from "lucide-react";
import { useMemo, useState } from "react";

import { EmptyState } from "@/components/console/EmptyState";
import {
  SdkConfirmDialog,
  SdkDataTable,
  SdkFormDialog,
  SdkInfoTooltip,
  SdkLoadError,
  SdkOptionSelect,
  SdkSkeleton,
  SdkTextField,
  SdkTimestamp,
  SdkToneBadge,
  type SdkColumn,
} from "@/components/sdk/controls";
import { sdkButtonClass, sdkCardClass } from "@/components/sdk/styles";
import { TOFU_WORKSPACE } from "@/components/stack/workspace-kind";
import { api, NotFoundError, type TerraformProject, type Workspace } from "@/lib/api";
import { cn } from "@/lib/utils";

const GRAMMAR = /^[A-Za-z0-9._-]{1,100}$/;

export function projectNameError(name: string): string | undefined {
  if (name.trim().length === 0) return "Enter a name.";
  if (!GRAMMAR.test(name.trim())) return "Use 1–100 letters, numbers, dots, underscores, or hyphens.";
  return undefined;
}

function projectsKey(org: string) {
  return ["terraform-projects", org] as const;
}

function workspacesKey(org: string, project: string) {
  return ["workspaces", { org, project, kind: "tofu" }] as const;
}

/** An organization's Terraform projects, which group its workspaces as HCP Terraform does. */
export function TerraformProjectsPage({ org }: { org: string }) {
  const qc = useQueryClient();
  const query = useQuery({ queryKey: projectsKey(org), queryFn: () => api.terraformProjects.list(org) });
  const del = useMutation({
    mutationFn: (project: string) => api.terraformProjects.delete(org, project),
    onSuccess: async () => {
      await qc.invalidateQueries({ queryKey: projectsKey(org) });
      toast.success("Project deleted");
    },
    meta: { errorToast: true },
  });
  const deleteProject = del.mutateAsync;
  const canManage = query.data?.some((project) => project.canManage) ?? false;

  const columns = useMemo<SdkColumn<TerraformProject>[]>(
    () => [
      {
        id: "name",
        header: "Name",
        sortValue: (project) => project.name.toLowerCase(),
        cell: (project) => (
          <span className="flex items-center gap-2">
            <Button
              render={<Link to="/console/$org/-/projects/$project" params={{ org, project: project.name }} />}
              aria-label={`Open project ${project.name}`}
              className={sdkButtonClass("ghost", "xs", "font-medium underline-offset-2 hover:underline")}
            >
              {project.name}
            </Button>
            {project.isDefault && <SdkToneBadge tone="muted">Default</SdkToneBadge>}
          </span>
        ),
      },
      {
        id: "workspaces",
        header: "Workspaces",
        sortValue: (project) => project.workspaces ?? 0,
        cell: (project) => <span className="tabular-nums">{project.workspaces ?? 0}</span>,
      },
      {
        id: "actions",
        header: "Actions",
        hideHeader: true,
        className: "w-44",
        cell: (project) =>
          project.canManage ? (
            <div className="flex items-center justify-end gap-1.5">
              <RenameProject org={org} project={project.name} />
              {(project.isDefault || (project.workspaces ?? 0) > 0) && (
                <SdkInfoTooltip
                  label={`Why ${project.name} cannot be deleted`}
                  content={
                    project.isDefault
                      ? "New workspaces go into the default project, so it cannot be deleted."
                      : "Move or delete its workspaces first."
                  }
                >
                  <Info className="size-3.5 text-muted-foreground" aria-hidden="true" />
                </SdkInfoTooltip>
              )}
              <SdkConfirmDialog
                trigger="Delete"
                triggerLabel={`Delete project ${project.name}`}
                triggerDisabled={project.isDefault || (project.workspaces ?? 0) > 0}
                title={`Delete ${project.name}?`}
                description="The project is empty; deleting it removes only its name."
                confirmLabel="Delete forever"
                agentConfirmation={`Deletes the empty Terraform project ${project.name} in ${org}`}
                pendingAnnouncement="Deleting project"
                onConfirm={() => deleteProject(project.name).catch(() => undefined)}
              />
            </div>
          ) : null,
      },
    ],
    [org, deleteProject],
  );

  return (
    <div className="flex flex-col gap-6">
      <div className="flex flex-wrap items-end justify-between gap-3">
        <div>
          <h1 className="text-2xl font-semibold tracking-tight">Terraform projects</h1>
          <p className="text-sm text-muted-foreground">
            Projects group {org}&apos;s Terraform and OpenTofu workspaces. A workspace created without
            one goes into the default project.
          </p>
        </div>
        {(canManage || query.data?.length === 0) && <CreateProject org={org} />}
      </div>
      {query.isLoading && <TableSkeleton />}
      {query.isError && (
        <SdkLoadError
          title="Could not load projects"
          retryLabel="Retry loading projects"
          error={query.error}
          onRetry={() => void query.refetch()}
        />
      )}
      {query.isSuccess && (
        <SdkDataTable
          label="Terraform projects"
          noun="projects"
          rows={query.data}
          rowKey={(project) => project.name}
          columns={columns}
          emptyTitle="No Terraform projects"
          emptyDescription="The default project appears when the first workspace is created."
        />
      )}
    </div>
  );
}

/** One Terraform project's workspaces, which can move to another project. */
export function TerraformProjectPage({ org, project }: { org: string; project: string }) {
  const projects = useQuery({ queryKey: projectsKey(org), queryFn: () => api.terraformProjects.list(org) });
  const workspaces = useQuery({
    queryKey: workspacesKey(org, project),
    // An empty project lists as not found.
    queryFn: () =>
      api.workspaces
        .list({ org, project, kind: "tofu" })
        .then((page) => page.items)
        .catch((error: unknown) => {
          if (error instanceof NotFoundError) return [] as Workspace[];
          throw error;
        }),
  });
  const current = projects.data?.find((p) => p.name === project);
  const targets = (projects.data ?? []).filter((p) => p.name !== project).map((p) => p.name);

  const columns = useMemo<SdkColumn<Workspace>[]>(
    () => [
      {
        id: "name",
        header: "Workspace",
        sortValue: (row) => row.stack.toLowerCase(),
        cell: (row) => (
          <Button
            render={TOFU_WORKSPACE.stackLink(row.org, row.project, row.stack)}
            aria-label={`Open workspace ${row.stack}`}
            className={sdkButtonClass("ghost", "xs", "font-medium underline-offset-2 hover:underline")}
          >
            {row.stack}
          </Button>
        ),
      },
      {
        id: "resources",
        header: "Resources",
        sortValue: (row) => row.resourceCount ?? -1,
        cell: (row) =>
          row.resourceCount === null ? (
            <span title="State is encrypted">encrypted</span>
          ) : (
            <span className="tabular-nums">{row.resourceCount}</span>
          ),
      },
      {
        id: "updated",
        header: "Last state",
        sortValue: (row) => row.lastUpdate?.startedAt ?? "",
        cell: (row) => (row.lastUpdate ? <SdkTimestamp value={row.lastUpdate.startedAt} /> : "—"),
      },
      {
        id: "actions",
        header: "Actions",
        hideHeader: true,
        className: "w-28",
        cell: (row) =>
          current?.canManage && targets.length > 0 ? (
            <div className="flex justify-end">
              <MoveWorkspace org={org} from={project} workspace={row.stack} targets={targets} />
            </div>
          ) : null,
      },
    ],
    [org, project, current?.canManage, targets],
  );

  if (projects.isSuccess && !current) {
    return (
      <EmptyState
        icon={FolderX}
        title="No such project"
        description={`${org} has no Terraform project named ${project}, or you cannot see it.`}
        action={
          <Button
            render={<Link to="/console/$org/-/projects" params={{ org }} />}
            className={sdkButtonClass("outline", "sm")}
          >
            All Terraform projects
          </Button>
        }
      />
    );
  }

  return (
    <div className="flex flex-col gap-6">
      <div className="flex flex-wrap items-end justify-between gap-3">
        <div className="flex min-w-0 items-center gap-3">
          <span className="grid size-9 shrink-0 place-items-center rounded-xl bg-primary/12 text-primary">
            <Layers size={18} aria-hidden="true" />
          </span>
          <h1 className="min-w-0 wrap-anywhere text-2xl font-semibold tracking-tight">{project}</h1>
          <SdkToneBadge tone="outline" className="font-mono">
            {TOFU_WORKSPACE.badge}
          </SdkToneBadge>
          {current?.isDefault && <SdkToneBadge tone="muted">Default</SdkToneBadge>}
        </div>
        <Button
          render={<Link to="/console/$org/-/projects" params={{ org }} />}
          className={sdkButtonClass("outline", "sm")}
        >
          All Terraform projects
        </Button>
      </div>
      {(projects.isLoading || workspaces.isLoading) && <TableSkeleton />}
      {(projects.isError || workspaces.isError) && (
        <SdkLoadError
          title="Could not load the project"
          retryLabel="Retry loading the project"
          error={projects.error ?? workspaces.error}
          onRetry={() => {
            void projects.refetch();
            void workspaces.refetch();
          }}
        />
      )}
      {projects.isSuccess && workspaces.isSuccess && (
        <SdkDataTable
          label={`Workspaces in ${project}`}
          noun="workspaces"
          rows={workspaces.data}
          rowKey={(row) => row.id}
          columns={columns}
          emptyTitle="No workspaces"
          emptyDescription="Set this project in a configuration's cloud block, or move a workspace here."
        />
      )}
    </div>
  );
}

function TableSkeleton() {
  return (
    <div className={cn(sdkCardClass, "flex flex-col gap-2 p-4")}>
      <SdkSkeleton className="h-8 w-full" />
      <SdkSkeleton className="h-12 w-full" />
      <SdkSkeleton className="h-12 w-full" />
    </div>
  );
}

function CreateProject({ org }: { org: string }) {
  const qc = useQueryClient();
  const [name, setName] = useState("");
  const [submitted, setSubmitted] = useState(false);
  const mutation = useMutation({
    mutationFn: () => api.terraformProjects.create(org, name.trim()),
    onSuccess: async () => {
      await qc.invalidateQueries({ queryKey: projectsKey(org) });
      toast.success("Project created");
    },
    meta: { errorToast: true },
  });
  const error = submitted || name.length > 0 ? projectNameError(name) : undefined;

  return (
    <SdkFormDialog
      trigger={
        <>
          <Plus className="size-4" aria-hidden="true" />
          Create project
        </>
      }
      title="New Terraform project"
      description="Workspaces join it through the project setting of a cloud block, or by moving."
      submitLabel="Create"
      pending={mutation.isPending}
      onOpenChange={(open) => {
        if (!open) {
          setName("");
          setSubmitted(false);
        }
      }}
      onSubmit={async () => {
        setSubmitted(true);
        if (projectNameError(name)) return false;
        await mutation.mutateAsync();
      }}
    >
      <SdkTextField
        label="Project name"
        value={name}
        onValueChange={setName}
        required
        placeholder="networking"
        error={error}
        inputClassName="font-mono"
      />
    </SdkFormDialog>
  );
}

function RenameProject({ org, project }: { org: string; project: string }) {
  const qc = useQueryClient();
  const [name, setName] = useState(project);
  const [submitted, setSubmitted] = useState(false);
  const mutation = useMutation({
    mutationFn: () => api.terraformProjects.rename(org, project, name.trim()),
    onSuccess: async () => {
      await qc.invalidateQueries({ queryKey: projectsKey(org) });
      await qc.invalidateQueries({ queryKey: ["workspaces"] });
      toast.success("Project renamed");
    },
    meta: { errorToast: true },
  });
  const error = submitted ? projectNameError(name) : undefined;

  return (
    <SdkFormDialog
      trigger="Rename"
      triggerLabel={`Rename project ${project}`}
      triggerClassName={sdkButtonClass("ghost", "xs")}
      title={`Rename ${project}`}
      description="Its workspaces keep their names, addresses, and history."
      submitLabel="Save name"
      pending={mutation.isPending}
      onOpenChange={(open) => {
        if (!open) {
          setName(project);
          setSubmitted(false);
        }
      }}
      onSubmit={async () => {
        setSubmitted(true);
        if (projectNameError(name)) return false;
        await mutation.mutateAsync();
      }}
    >
      <SdkTextField
        label="New project name"
        value={name}
        onValueChange={setName}
        required
        error={error}
        inputClassName="font-mono"
      />
    </SdkFormDialog>
  );
}

function MoveWorkspace({
  org,
  from,
  workspace,
  targets,
}: {
  org: string;
  from: string;
  workspace: string;
  targets: string[];
}) {
  const qc = useQueryClient();
  const [target, setTarget] = useState("");
  const [submitted, setSubmitted] = useState(false);
  const mutation = useMutation({
    mutationFn: () => api.workspaces.move(org, workspace, target),
    onSuccess: async () => {
      await qc.invalidateQueries({ queryKey: projectsKey(org) });
      await qc.invalidateQueries({ queryKey: ["workspaces"] });
      toast.success(`Moved ${workspace} to ${target}`);
    },
    meta: { errorToast: true },
  });

  return (
    <SdkFormDialog
      trigger="Move"
      triggerLabel={`Move workspace ${workspace}`}
      triggerClassName={sdkButtonClass("ghost", "xs")}
      title={`Move ${workspace}`}
      description={`From ${from}. The workspace keeps its address, state, history, and sharing.`}
      submitLabel="Confirm move"
      pending={mutation.isPending}
      onOpenChange={(open) => {
        if (!open) {
          setTarget("");
          setSubmitted(false);
        }
      }}
      onSubmit={async () => {
        setSubmitted(true);
        if (!target) return false;
        await mutation.mutateAsync();
      }}
    >
      <SdkOptionSelect
        label="Target project"
        showLabel
        required
        placeholder="Choose a project"
        value={target}
        onValueChange={setTarget}
        error={submitted && !target ? "Choose a project." : undefined}
        options={targets.map((name) => ({ value: name, label: name }))}
      />
    </SdkFormDialog>
  );
}
