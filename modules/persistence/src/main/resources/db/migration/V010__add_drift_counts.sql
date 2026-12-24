-- A drift check is a succeeded dry-run refresh: `pulumi refresh --preview-only`, or a
-- Terraform refresh-only plan uploaded from CI. Its counts are stored on the run so the
-- console can list and filter drifted stacks without reading events.
ALTER TABLE public.stack_updates
    ADD COLUMN drifted_resources integer,
    ADD COLUMN drifted_outputs integer;

-- Every existing row has both columns null, so skipping validation skips only a table scan.
ALTER TABLE public.stack_updates
    ADD CONSTRAINT stack_updates_drift_counts_check CHECK (
        (drifted_resources IS NULL) = (drifted_outputs IS NULL)
        AND (drifted_resources IS NULL OR (drifted_resources >= 0 AND drifted_outputs >= 0))
    ) NOT VALID;

-- The latest succeeded refresh of each stack decides its drift status.
CREATE INDEX idx_updates_refresh_ended
    ON public.stack_updates USING btree (stack_id, ended_at DESC)
    WHERE kind = 'refresh' AND status = 'succeeded';
