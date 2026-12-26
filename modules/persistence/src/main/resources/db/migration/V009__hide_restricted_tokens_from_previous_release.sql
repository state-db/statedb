-- Release 0.2.0 finds a token by token_hash alone, ignores stack_scope, and cannot read an
-- access_profile of 'preview'. A preview-only or stack-limited token therefore keeps its hash
-- behind a prefix that 0.2.0 never computes, and preview-only is a flag over a 'deploy' profile.
ALTER TABLE public.api_tokens
    DROP CONSTRAINT api_tokens_access_profile_check,
    ADD COLUMN preview_only boolean DEFAULT false NOT NULL;

UPDATE public.api_tokens
   SET preview_only = true,
       access_profile = 'deploy'
 WHERE access_profile = 'preview';

UPDATE public.api_tokens
   SET token_hash = 'restricted:' || token_hash
 WHERE preview_only OR stack_scope <> 'all';

ALTER TABLE public.api_tokens
    ADD CONSTRAINT api_tokens_access_profile_check
        CHECK (
            (kind = 'oidc'::text AND access_profile = 'deploy'::text)
            OR (
                kind = 'service_account'::text
                AND access_profile = ANY (ARRAY['deploy'::text, 'stack_lifecycle'::text])
            )
        ),
    ADD CONSTRAINT api_tokens_preview_only_check
        CHECK (NOT preview_only OR kind = 'service_account'::text),
    ADD CONSTRAINT api_tokens_restricted_hash_check
        CHECK ((preview_only OR stack_scope <> 'all'::text) = (token_hash LIKE 'restricted:%'));
