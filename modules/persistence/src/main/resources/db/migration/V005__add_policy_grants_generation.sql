-- Every committed change to policy_grants, including FK cascades and manual
-- SQL, advances this single counter. Replicas poll it to know when to rebuild
-- their compiled Cedar policy set.
CREATE TABLE public.policy_grants_generation (
    singleton boolean DEFAULT true PRIMARY KEY CHECK (singleton),
    generation bigint DEFAULT 0 NOT NULL
);

INSERT INTO public.policy_grants_generation (singleton) VALUES (true);

-- The row lock also serializes grant-changing transactions, so commit order
-- matches generation order.
CREATE FUNCTION public.trg_bump_policy_grants_generation() RETURNS trigger
    LANGUAGE plpgsql
    AS $$
BEGIN
    UPDATE public.policy_grants_generation SET generation = generation + 1;
    RETURN NULL;
END;
$$;

-- Row-level, so statements that touch no grant (most stack deletions) do not
-- take the counter lock.
CREATE TRIGGER trg_policy_grants_generation_row
    AFTER INSERT OR UPDATE OR DELETE ON public.policy_grants
    FOR EACH ROW EXECUTE FUNCTION public.trg_bump_policy_grants_generation();

CREATE TRIGGER trg_policy_grants_generation_truncate
    AFTER TRUNCATE ON public.policy_grants
    FOR EACH STATEMENT EXECUTE FUNCTION public.trg_bump_policy_grants_generation();

-- Per-stack grants link to the stack's org/project/name path, so renaming a
-- granted stack changes the compiled set.
CREATE FUNCTION public.trg_bump_policy_grants_generation_on_stack_rename() RETURNS trigger
    LANGUAGE plpgsql
    AS $$
BEGIN
    IF EXISTS (SELECT 1 FROM public.policy_grants WHERE resource_stack_id = NEW.id) THEN
        UPDATE public.policy_grants_generation SET generation = generation + 1;
    END IF;
    RETURN NULL;
END;
$$;

CREATE TRIGGER trg_policy_grants_generation_stack_rename
    AFTER UPDATE OF name, project_id ON public.stacks
    FOR EACH ROW
    WHEN (OLD.name IS DISTINCT FROM NEW.name OR OLD.project_id IS DISTINCT FROM NEW.project_id)
    EXECUTE FUNCTION public.trg_bump_policy_grants_generation_on_stack_rename();
