-- A service-account token can be preview-only, and can reach every stack in its organization,
-- every stack except those matching its patterns, or only those. Existing tokens keep deploy
-- access to every stack.
ALTER TABLE public.api_tokens
    DROP CONSTRAINT api_tokens_access_profile_check,
    ADD CONSTRAINT api_tokens_access_profile_check
        CHECK (
            (kind = 'oidc'::text AND access_profile = 'deploy'::text)
            OR (
                kind = 'service_account'::text
                AND access_profile = ANY (
                    ARRAY['deploy'::text, 'stack_lifecycle'::text, 'preview'::text]
                )
            )
        ),
    ADD COLUMN stack_scope text DEFAULT 'all'::text NOT NULL,
    ADD COLUMN stack_patterns text,
    ADD CONSTRAINT api_tokens_stack_scope_check
        CHECK (
            (stack_scope = 'all'::text AND stack_patterns IS NULL)
            OR (
                kind = 'service_account'::text
                AND stack_scope = ANY (ARRAY['except'::text, 'only'::text])
                AND stack_patterns IS NOT NULL
                AND stack_patterns ~ '^[A-Za-z0-9._*-]+(/[A-Za-z0-9._*-]+)?(,[A-Za-z0-9._*-]+(/[A-Za-z0-9._*-]+)?)*$'
            )
        );
