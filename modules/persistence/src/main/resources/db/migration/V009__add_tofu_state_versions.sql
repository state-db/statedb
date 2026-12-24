-- Terraform and OpenTofu workspaces are stacks whose workspace kind is 'tofu'.
-- Each row is one uploaded state file, stored byte-for-byte so its MD5 matches
-- what the CLI sent and client-side encrypted state round-trips unchanged.
-- version is the update version assigned under the stack_state row lock, so it
-- orders state versions independently of any server clock.
-- redacted_state is kept only for state that cannot be read (client-side
-- encryption): a format-4 shaped document built from the JSON renderings the
-- CLI uploads beside the state, with every value the CLI marks sensitive
-- removed. A rendering may arrive after its state. For unreadable state,
-- resource_count is set only from the first full rendering and is otherwise
-- NULL.
CREATE TABLE public.tofu_state_versions (
    id uuid PRIMARY KEY,
    stack_id uuid NOT NULL REFERENCES public.stacks(id) ON DELETE CASCADE,
    update_id uuid NOT NULL,
    version integer NOT NULL,
    serial bigint NOT NULL,
    lineage text NOT NULL,
    md5 text NOT NULL,
    state bytea NOT NULL,
    resource_count integer,
    redacted_state jsonb,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT tofu_state_versions_serial_check CHECK (serial >= 0),
    CONSTRAINT tofu_state_versions_md5_check CHECK (md5 ~ '^[0-9a-f]{32}$'),
    CONSTRAINT tofu_state_versions_resource_count_check CHECK (resource_count >= 0),
    CONSTRAINT tofu_state_versions_stack_version_key UNIQUE (stack_id, version),
    CONSTRAINT tofu_state_versions_update_fkey FOREIGN KEY (update_id, stack_id)
        REFERENCES public.stack_updates(id, stack_id) ON DELETE CASCADE
);

ALTER TABLE ONLY public.tofu_state_versions ALTER COLUMN state SET COMPRESSION lz4;

CREATE INDEX idx_tofu_state_versions_update
    ON public.tofu_state_versions (update_id, stack_id);

-- A state upload the CLI announced and has not yet sent. The CLI PUTs the raw
-- state to a URL that carries the upload token, without its API token, so the
-- row keeps the identity that created it. state_version_id is the id the CLI
-- was given and the one the finished state version takes. redacted_state
-- collects the redacted renderings that arrive before the state does.
CREATE TABLE public.tofu_state_uploads (
    id uuid PRIMARY KEY,
    stack_id uuid NOT NULL REFERENCES public.stacks(id) ON DELETE CASCADE,
    state_version_id uuid NOT NULL,
    user_id uuid NOT NULL REFERENCES public.users(id) ON DELETE CASCADE,
    api_token_id uuid REFERENCES public.api_tokens(id) ON DELETE SET NULL,
    serial bigint NOT NULL,
    lineage text NOT NULL,
    md5 text NOT NULL,
    force boolean NOT NULL,
    client text NOT NULL,
    redacted_state jsonb,
    token_hash bytea NOT NULL,
    expires_at timestamp with time zone NOT NULL,
    finalized_at timestamp with time zone,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT tofu_state_uploads_serial_check CHECK (serial >= 0),
    CONSTRAINT tofu_state_uploads_md5_check CHECK (md5 ~ '^[0-9a-f]{32}$'),
    CONSTRAINT tofu_state_uploads_state_version_key UNIQUE (state_version_id)
);

CREATE INDEX idx_tofu_state_uploads_stack ON public.tofu_state_uploads (stack_id, expires_at);
CREATE INDEX idx_tofu_state_uploads_user ON public.tofu_state_uploads (user_id);
CREATE INDEX idx_tofu_state_uploads_api_token ON public.tofu_state_uploads (api_token_id);
