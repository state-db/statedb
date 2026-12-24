-- A project belongs to one kind. Pulumi projects are implicit and named by
-- Pulumi.yaml; Terraform projects are created explicitly, can be empty, renamed,
-- and hold workspaces that move between them. A stack lives only in a project of
-- its own kind: stacks.kind repeats the workspace kind so composite foreign keys
-- can enforce that.
-- 0.2.0 inserts projects and stacks without a kind and names the unique key
-- (org_id, name), so both kinds share that key and the kind defaults stay.
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM public.workspaces WHERE kind = 'tofu') THEN
        RAISE EXCEPTION 'this database holds Terraform workspaces from a pre-release build; reset it before upgrading';
    END IF;
    -- Renaming a project's last stack away leaves the project row behind. The lock waits for a
    -- stack being moved in, which the delete would otherwise cascade to.
    PERFORM 1 FROM public.projects WHERE name = '-' FOR UPDATE;
    DELETE FROM public.projects p
        WHERE p.name = '-' AND NOT EXISTS (SELECT 1 FROM public.stacks s WHERE s.project_id = p.id);
    IF EXISTS (SELECT 1 FROM public.projects WHERE name = '-') THEN
        RAISE EXCEPTION 'a Pulumi project is named "-", which is reserved; rename it with "pulumi stack rename" on an earlier release before upgrading';
    END IF;
END
$$;

ALTER TABLE public.projects
    ADD COLUMN kind text DEFAULT 'pulumi'::text NOT NULL,
    ADD COLUMN is_default boolean DEFAULT false NOT NULL,
    ADD CONSTRAINT projects_kind_check CHECK ((kind = ANY (ARRAY['pulumi'::text, 'tofu'::text]))),
    -- The org's default Terraform project receives workspaces created without one.
    ADD CONSTRAINT projects_default_kind_check CHECK ((NOT is_default OR kind = 'tofu'::text)),
    -- '-' is the Terraform segment of console paths and Cedar names.
    ADD CONSTRAINT projects_pulumi_name_reserved CHECK ((kind <> 'pulumi'::text OR name <> '-'::text));

ALTER TABLE public.stacks
    DROP CONSTRAINT stacks_project_id_org_id_fkey,
    DROP CONSTRAINT stacks_workspace_id_org_id_fkey;

ALTER TABLE public.projects
    ADD CONSTRAINT projects_id_org_id_kind_key UNIQUE (id, org_id, kind);

CREATE UNIQUE INDEX projects_one_default_per_org ON public.projects USING btree (org_id) WHERE is_default;

ALTER TABLE public.workspaces
    ADD CONSTRAINT workspaces_id_org_id_kind_key UNIQUE (id, org_id, kind);

ALTER TABLE public.stacks
    ADD COLUMN kind text DEFAULT 'pulumi'::text NOT NULL;

ALTER TABLE public.stacks
    ADD CONSTRAINT stacks_project_kind_fkey FOREIGN KEY (project_id, org_id, kind)
        REFERENCES public.projects(id, org_id, kind) ON DELETE CASCADE,
    ADD CONSTRAINT stacks_workspace_kind_fkey FOREIGN KEY (workspace_id, org_id, kind)
        REFERENCES public.workspaces(id, org_id, kind) ON DELETE CASCADE;

-- The CLI addresses a Terraform workspace by organization and name alone.
CREATE UNIQUE INDEX stacks_tofu_name_per_org ON public.stacks USING btree (org_id, name) WHERE kind = 'tofu';
