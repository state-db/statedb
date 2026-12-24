-- Management actions on stacks, workspaces, projects, tokens, memberships, and sign-in.
-- Rows carry ids and names instead of foreign keys, so an event outlives what it names.
CREATE TABLE public.audit_events (
    id uuid PRIMARY KEY,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    org_id uuid,
    org_name text,
    action text NOT NULL,
    outcome text NOT NULL,
    actor_user_id uuid,
    actor_token_id uuid,
    actor_credential text,
    target_kind text NOT NULL,
    target_id uuid,
    target_name text,
    client_ip text,
    user_agent text,
    detail jsonb DEFAULT '{}'::jsonb NOT NULL,
    CONSTRAINT audit_events_action_check
        CHECK ((action = ANY (ARRAY[
            'state.import'::text,
            'state.force_write'::text,
            'state.rollback'::text,
            'lock.force_unlock'::text,
            'update.cancel'::text,
            'stack.delete'::text,
            'stack.rename'::text,
            'project.create'::text,
            'project.rename'::text,
            'project.delete'::text,
            'workspace.move'::text,
            'workspace.repository_set'::text,
            'workspace.repository_clear'::text,
            'token.create'::text,
            'token.revoke'::text,
            'member.add'::text,
            'member.role_change'::text,
            'member.remove'::text,
            'org.create'::text,
            'org.delete'::text,
            'auth.login'::text,
            'auth.break_glass_login'::text
        ]))),
    CONSTRAINT audit_events_outcome_check
        CHECK ((outcome = ANY (ARRAY['succeeded'::text, 'denied'::text]))),
    CONSTRAINT audit_events_actor_credential_check
        CHECK ((actor_credential = ANY (ARRAY[
            'console_session'::text,
            'oidc_cli_token'::text,
            'service_account_token'::text,
            'break_glass'::text
        ]))),
    CONSTRAINT audit_events_target_kind_check
        CHECK ((target_kind = ANY (ARRAY[
            'stack'::text,
            'workspace'::text,
            'project'::text,
            'token'::text,
            'member'::text,
            'org'::text,
            'site'::text
        ])))
);

CREATE INDEX audit_events_org_id_idx ON public.audit_events USING btree (org_id, created_at DESC, id DESC);
CREATE INDEX audit_events_target_id_idx ON public.audit_events USING btree (target_id, created_at DESC, id DESC)
    WHERE (target_id IS NOT NULL);
CREATE INDEX audit_events_actor_user_id_idx ON public.audit_events USING btree (actor_user_id, created_at DESC, id DESC)
    WHERE (actor_user_id IS NOT NULL);
CREATE INDEX audit_events_created_at_idx ON public.audit_events USING btree (created_at DESC, id DESC);

-- Rows are never changed. Only the retention job deletes them, after setting
-- statedb.audit_purge for its own transaction.
CREATE FUNCTION public.trg_audit_events_append_only() RETURNS trigger
    LANGUAGE plpgsql
    AS $$
BEGIN
    IF TG_OP = 'DELETE' AND current_setting('statedb.audit_purge', true) = 'on' THEN
        RETURN OLD;
    END IF;
    RAISE EXCEPTION 'audit_events is append-only (%)', TG_OP
        USING ERRCODE = 'insufficient_privilege';
END;
$$;

CREATE TRIGGER trg_audit_events_append_only
    BEFORE UPDATE OR DELETE ON public.audit_events
    FOR EACH ROW EXECUTE FUNCTION public.trg_audit_events_append_only();

CREATE TRIGGER trg_audit_events_no_truncate
    BEFORE TRUNCATE ON public.audit_events
    FOR EACH STATEMENT EXECUTE FUNCTION public.trg_audit_events_append_only();

-- State and secret reads, one row per 15-minute bucket per target, action, actor, and credential.
CREATE TABLE public.audit_data_access (
    id uuid PRIMARY KEY,
    bucket_start timestamp with time zone NOT NULL,
    first_seen_at timestamp with time zone NOT NULL,
    last_seen_at timestamp with time zone NOT NULL,
    org_id uuid NOT NULL,
    org_name text,
    action text NOT NULL,
    actor_user_id uuid NOT NULL,
    actor_token_id uuid,
    actor_credential text NOT NULL,
    target_kind text NOT NULL,
    target_id uuid NOT NULL,
    target_name text,
    request_count bigint NOT NULL,
    item_count bigint NOT NULL,
    client_ips text[] DEFAULT '{}'::text[] NOT NULL,
    last_user_agent text,
    detail jsonb DEFAULT '{}'::jsonb NOT NULL,
    CONSTRAINT audit_data_access_action_check
        CHECK ((action = ANY (ARRAY[
            'state.export'::text,
            'state.download'::text,
            'secrets.decrypt'::text,
            'output.read_sensitive'::text
        ]))),
    CONSTRAINT audit_data_access_actor_credential_check
        CHECK ((actor_credential = ANY (ARRAY[
            'console_session'::text,
            'oidc_cli_token'::text,
            'service_account_token'::text,
            'break_glass'::text
        ]))),
    CONSTRAINT audit_data_access_target_kind_check
        CHECK ((target_kind = ANY (ARRAY['stack'::text, 'workspace'::text]))),
    CONSTRAINT audit_data_access_counts_check CHECK (((request_count > 0) AND (item_count >= 0))),
    CONSTRAINT audit_data_access_client_ips_check CHECK ((cardinality(client_ips) <= 16)),
    CONSTRAINT audit_data_access_seen_check
        CHECK (((bucket_start <= first_seen_at) AND (first_seen_at <= last_seen_at)))
);

-- COALESCE instead of NULLS NOT DISTINCT keeps the key PostgreSQL 14-compatible.
CREATE UNIQUE INDEX audit_data_access_bucket_key ON public.audit_data_access USING btree (
    bucket_start, target_id, action, actor_user_id, actor_credential,
    COALESCE(actor_token_id, '00000000-0000-0000-0000-000000000000'::uuid));
-- bucket_start never changes, so paging and retention stay stable while reads update rows.
CREATE INDEX audit_data_access_org_id_idx ON public.audit_data_access USING btree (org_id, bucket_start DESC, id DESC);
CREATE INDEX audit_data_access_target_id_idx ON public.audit_data_access USING btree (target_id, bucket_start DESC, id DESC);
CREATE INDEX audit_data_access_actor_user_id_idx ON public.audit_data_access USING btree (actor_user_id, bucket_start DESC, id DESC);
CREATE INDEX audit_data_access_bucket_start_idx ON public.audit_data_access USING btree (bucket_start DESC, id DESC);

-- Runs inside the upsert so concurrent reads in one bucket keep every distinct value.
CREATE FUNCTION public.audit_data_access_merge_detail(kept jsonb, read jsonb, cap integer) RETURNS jsonb
    LANGUAGE plpgsql IMMUTABLE
    AS $$
DECLARE
    detail_key text;
    detail_values jsonb;
    detail_value jsonb;
    list jsonb;
    more jsonb := COALESCE(kept -> 'more', '{}'::jsonb);
BEGIN
    FOR detail_key, detail_values IN SELECT key, value FROM jsonb_each(read) LOOP
        FOR detail_value IN SELECT value FROM jsonb_array_elements(detail_values) LOOP
            list := COALESCE(kept -> detail_key, '[]'::jsonb);
            IF list @> jsonb_build_array(detail_value) THEN
                CONTINUE;
            ELSIF jsonb_array_length(list) < cap THEN
                kept := jsonb_set(kept, ARRAY[detail_key], list || jsonb_build_array(detail_value));
            ELSE
                more := jsonb_set(more, ARRAY[detail_key],
                    to_jsonb(COALESCE((more ->> detail_key)::bigint, 0) + 1));
            END IF;
        END LOOP;
    END LOOP;
    IF more <> '{}'::jsonb THEN
        kept := jsonb_set(kept, '{more}', more);
    END IF;
    RETURN kept;
END;
$$;

-- A row only grows: counts, the last-seen time, the client list, and the detail lists never go back.
CREATE FUNCTION public.trg_audit_data_access_monotonic() RETURNS trigger
    LANGUAGE plpgsql
    AS $$
BEGIN
    IF TG_OP = 'DELETE' AND current_setting('statedb.audit_purge', true) = 'on' THEN
        RETURN OLD;
    END IF;
    IF TG_OP = 'UPDATE' THEN
        IF NEW.id = OLD.id
            AND NEW.bucket_start = OLD.bucket_start
            AND NEW.first_seen_at = OLD.first_seen_at
            AND NEW.org_id = OLD.org_id
            AND NEW.org_name IS NOT DISTINCT FROM OLD.org_name
            AND NEW.action = OLD.action
            AND NEW.actor_user_id = OLD.actor_user_id
            AND NEW.actor_token_id IS NOT DISTINCT FROM OLD.actor_token_id
            AND NEW.actor_credential = OLD.actor_credential
            AND NEW.target_kind = OLD.target_kind
            AND NEW.target_id = OLD.target_id
            AND NEW.target_name IS NOT DISTINCT FROM OLD.target_name
            AND NEW.request_count >= OLD.request_count
            AND NEW.item_count >= OLD.item_count
            AND NEW.last_seen_at >= OLD.last_seen_at
            AND NEW.client_ips[1:cardinality(OLD.client_ips)] = OLD.client_ips
            AND NOT EXISTS (
                SELECT 1 FROM jsonb_each(OLD.detail) AS old_detail(key, value)
                WHERE NOT COALESCE(CASE
                    WHEN old_detail.key = 'more' THEN NOT EXISTS (
                        SELECT 1 FROM jsonb_each_text(old_detail.value) AS old_more(key, value)
                        WHERE NOT COALESCE(
                            (NEW.detail #>> ARRAY['more', old_more.key])::bigint
                                >= old_more.value::bigint, false))
                    ELSE NEW.detail -> old_detail.key @> old_detail.value
                END, false)) THEN
            RETURN NEW;
        END IF;
    END IF;
    RAISE EXCEPTION 'audit_data_access rows only grow (%)', TG_OP
        USING ERRCODE = 'insufficient_privilege';
END;
$$;

CREATE TRIGGER trg_audit_data_access_monotonic
    BEFORE UPDATE OR DELETE ON public.audit_data_access
    FOR EACH ROW EXECUTE FUNCTION public.trg_audit_data_access_monotonic();

CREATE TRIGGER trg_audit_data_access_no_truncate
    BEFORE TRUNCATE ON public.audit_data_access
    FOR EACH STATEMENT EXECUTE FUNCTION public.trg_audit_data_access_monotonic();
