import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { Collapsible, CollapsiblePanel, CollapsibleTrigger } from "@ui-sdk/react/collapsible";
import {
  Combobox,
  ComboboxContent,
  ComboboxEmpty,
  ComboboxInput,
  ComboboxItem,
  ComboboxItemIndicator,
  ComboboxLabel,
  ComboboxList,
} from "@ui-sdk/react/combobox";
import { Field, FieldError } from "@ui-sdk/react/field";
import { toast } from "@ui-sdk/react/toast";
import { Check, ChevronRight, Info, UserPlus } from "lucide-react";
import { useMemo, useState } from "react";

import {
  SdkConfirmDialog,
  SdkDataTable,
  SdkFormDialog,
  SdkInfoTooltip,
  SdkLoadError,
  SdkOptionSelect,
  SdkSkeleton,
  SdkTimestamp,
  type SdkColumn,
} from "@/components/sdk/controls";
import {
  sdkButtonClass,
  sdkCardClass,
  sdkSelectContentClass,
  sdkSelectItemClass,
  sdkStandaloneInputClass,
} from "@/components/sdk/styles";
import { api, type CurrentUser, type HumanRole, type OrganizationMember, type UserCandidate } from "@/lib/api";
import { cn } from "@/lib/utils";

const ROLE_OPTIONS: { value: HumanRole; label: string }[] = [
  { value: "owner", label: "Owner" },
  { value: "member", label: "Member" },
  { value: "viewer", label: "Viewer" },
  { value: "guest", label: "Guest" },
];

export function canManageOrganizationMembers(
  user: Pick<CurrentUser, "siteAdmin" | "organizations">,
  org: string,
) {
  return user.siteAdmin || user.organizations.some(
    (membership) => membership.name === org && membership.role === "owner",
  );
}

export function memberName(member: Pick<OrganizationMember, "email" | "displayName" | "userId">) {
  return member.email ?? member.displayName ?? member.userId;
}

export function candidateLabel(candidate: UserCandidate) {
  return candidate.email ?? candidate.displayName ?? candidate.id;
}

export function OrganizationMembersPage({ org }: { org: string }) {
  const qc = useQueryClient();
  const key = useMemo(() => ["org", org, "members"] as const, [org]);
  const query = useQuery({ queryKey: key, queryFn: () => api.orgs.members.list(org) });
  const owners = (query.data ?? []).filter((member) => member.role === "owner").length;
  const update = useMutation({
    mutationFn: ({ id, role }: { id: string; role: HumanRole }) => api.orgs.members.update(org, id, role),
    // Show the chosen role at once; the refetch below restores the server's value if the change fails.
    onMutate: ({ id, role }) => {
      qc.setQueryData<OrganizationMember[]>(key, (members = []) =>
        members.map((member) => (member.userId === id ? { ...member, role } : member)),
      );
    },
    meta: { errorToast: true },
    onSettled: () => void qc.invalidateQueries({ queryKey: key }),
  });
  const remove = useMutation({
    mutationFn: (id: string) => api.orgs.members.remove(org, id),
    onSuccess: async () => {
      await qc.invalidateQueries({ queryKey: key });
      toast.success("Member removed");
    },
    meta: { errorToast: true },
  });
  const changeRole = update.mutate;
  const removeMember = remove.mutateAsync;

  const columns = useMemo<SdkColumn<OrganizationMember>[]>(
    () => [
      {
        id: "user",
        header: "User",
        sortValue: (member) => memberName(member).toLowerCase(),
        cell: (member) => (
          <div className="flex min-w-0 flex-col">
            <span className="font-medium">{member.displayName ?? member.email ?? member.userId}</span>
            {member.displayName && member.email && (
              <span className="text-xs text-muted-foreground">{member.email}</span>
            )}
          </div>
        ),
      },
      {
        id: "role",
        header: "Role",
        sortValue: (member) => ROLE_OPTIONS.findIndex((option) => option.value === member.role),
        cell: (member) => (
          <SdkOptionSelect
            label={`Role for ${memberName(member)}`}
            options={ROLE_OPTIONS}
            value={member.role}
            disabled={isLastOwner(member, owners)}
            onValueChange={(role) => changeRole({ id: member.userId, role })}
            className="w-28"
          />
        ),
      },
      {
        id: "grants",
        header: "Granted stacks",
        cell: (member) => <Grants member={member} />,
      },
      {
        id: "joined",
        header: "Joined",
        sortValue: (member) => member.joinedAt,
        cell: (member) => <SdkTimestamp value={member.joinedAt} />,
      },
      {
        id: "actions",
        header: "Actions",
        hideHeader: true,
        className: "w-32",
        cell: (member) => {
          const name = memberName(member);
          const locked = isLastOwner(member, owners);
          return (
            <div className="flex items-center justify-end gap-1.5">
              {locked && (
                <SdkInfoTooltip
                  label={`Why ${name} cannot be changed or removed`}
                  content="An organization needs at least one owner."
                >
                  <Info className="size-3.5 text-muted-foreground" aria-hidden="true" />
                </SdkInfoTooltip>
              )}
              <SdkConfirmDialog
                trigger="Remove"
                triggerLabel={`Remove ${name}`}
                triggerDisabled={locked}
                title={`Remove ${name} from ${org}?`}
                description={`This revokes their access to every stack in ${org} on their next CLI request. Their login stays valid for other organizations.`}
                confirmLabel="Remove member"
                agentConfirmation={`Removes ${name} from organization ${org} and revokes their access to its stacks`}
                pendingAnnouncement="Removing member"
                onConfirm={() => removeMember(member.userId).catch(() => undefined)}
              />
            </div>
          );
        },
      },
    ],
    [org, owners, changeRole, removeMember],
  );

  return (
    <div className="flex flex-col gap-6">
      <div className="flex flex-wrap items-end justify-between gap-3">
        <div>
          <h1 className="text-2xl font-semibold tracking-tight">{org}</h1>
          <p className="text-sm text-muted-foreground">Organization members and guest access.</p>
        </div>
        <AddMember org={org} onAdded={() => qc.invalidateQueries({ queryKey: key })} />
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
          title="Could not load members"
          retryLabel="Retry loading members"
          error={query.error}
          onRetry={() => void query.refetch()}
        />
      )}
      {query.isSuccess && (
        <SdkDataTable
          label="Members"
          noun="members"
          rows={query.data}
          rowKey={(member) => member.userId}
          columns={columns}
          emptyTitle="No members"
          emptyDescription="Add a user to give them access to this organization."
        />
      )}
    </div>
  );
}

function isLastOwner(member: OrganizationMember, owners: number) {
  return member.role === "owner" && owners === 1;
}

function Grants({ member }: { member: OrganizationMember }) {
  if (member.role !== "guest") return <span className="text-muted-foreground">—</span>;
  if (member.grants.length === 0) return <span className="text-muted-foreground">None</span>;
  const count = member.grants.length;
  return (
    <Collapsible>
      <CollapsibleTrigger
        aria-label={`Show ${count} granted ${count === 1 ? "stack" : "stacks"} for ${memberName(member)}`}
        className={sdkButtonClass("ghost", "xs", "-ml-2 gap-1 tabular-nums data-open:[&_svg]:rotate-90")}
      >
        <ChevronRight className="size-3 transition-transform" aria-hidden="true" />
        {count}
      </CollapsibleTrigger>
      <CollapsiblePanel>
        <ul className="mt-1 flex flex-col gap-0.5 text-xs">
          {member.grants.map((grant) => (
            <li key={grant.stackId} className="font-mono">
              {grant.project}/{grant.stack} <span className="text-muted-foreground">· {grant.template}</span>
            </li>
          ))}
        </ul>
      </CollapsiblePanel>
    </Collapsible>
  );
}

function AddMember({ org, onAdded }: { org: string; onAdded: () => Promise<unknown> }) {
  const [open, setOpen] = useState(false);
  const [userId, setUserId] = useState<string | null>(null);
  const [role, setRole] = useState<HumanRole>("member");
  const [submitted, setSubmitted] = useState(false);
  const candidates = useQuery({
    queryKey: ["org", org, "candidates"],
    queryFn: () => api.orgs.members.candidates(org),
    enabled: open,
  });
  const add = useMutation({
    mutationFn: (id: string) => api.orgs.members.add(org, id, role),
    onSuccess: async () => {
      await onAdded();
      toast.success("Member added");
    },
    meta: { errorToast: true },
  });

  const userError = submitted && !userId ? "Choose a user to add." : undefined;

  return (
    <SdkFormDialog
      trigger={
        <>
          <UserPlus className="size-4" aria-hidden="true" />
          Add member
        </>
      }
      title={`Add a member to ${org}`}
      description="Guests see only the stacks granted to them."
      submitLabel="Add to organization"
      pending={add.isPending}
      onOpenChange={(next) => {
        setOpen(next);
        if (!next) {
          setUserId(null);
          setRole("member");
          setSubmitted(false);
        }
      }}
      onSubmit={async () => {
        setSubmitted(true);
        if (!userId) return false;
        await add.mutateAsync(userId);
      }}
    >
      {candidates.isError ? (
        <SdkLoadError
          title="Could not load users"
          retryLabel="Retry loading users"
          error={candidates.error}
          onRetry={() => void candidates.refetch()}
        />
      ) : (
        <Field invalid={userError ? true : undefined} className="flex flex-col gap-1.5">
          <Combobox value={userId} onValueChange={(next) => setUserId(next)}>
            <div className="flex flex-col gap-1.5">
              <ComboboxLabel className="text-sm font-medium">User to add</ComboboxLabel>
              <ComboboxInput
                placeholder={candidates.isLoading ? "Loading users…" : "Search by email or name"}
                aria-required="true"
                className={cn(sdkStandaloneInputClass, "aria-invalid:border-destructive")}
              />
            </div>
            <ComboboxContent sideOffset={4} className={cn(sdkSelectContentClass, "scroll-thin max-h-64 overflow-y-auto")}>
              <ComboboxEmpty className="px-2.5 py-1.5 text-xs text-muted-foreground empty:p-0">No users found.</ComboboxEmpty>
              <ComboboxList>
                {(candidates.data ?? []).map((candidate) => (
                  <ComboboxItem
                    key={candidate.id}
                    value={candidate.id}
                    label={candidateLabel(candidate)}
                    keywords={candidate.displayName ? [candidate.displayName] : undefined}
                    className={sdkSelectItemClass}
                  >
                    <span className="flex min-w-0 flex-col">
                      <span className="truncate">{candidateLabel(candidate)}</span>
                      {candidate.email && candidate.displayName && (
                        <span className="truncate text-muted-foreground">{candidate.displayName}</span>
                      )}
                    </span>
                    <ComboboxItemIndicator>
                      <Check className="size-3.5 shrink-0" aria-hidden="true" />
                    </ComboboxItemIndicator>
                  </ComboboxItem>
                ))}
              </ComboboxList>
            </ComboboxContent>
          </Combobox>
          {userError && (
            <FieldError match className="text-xs text-destructive">
              {userError}
            </FieldError>
          )}
        </Field>
      )}
      <SdkOptionSelect
        label="Role for the new member"
        showLabel
        options={ROLE_OPTIONS}
        value={role}
        onValueChange={setRole}
        className="h-9 w-full text-sm"
      />
    </SdkFormDialog>
  );
}
