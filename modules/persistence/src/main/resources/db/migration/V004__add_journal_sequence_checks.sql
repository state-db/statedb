ALTER TABLE public.journal_entries
    ADD CONSTRAINT journal_entries_sequence_positive
        CHECK (sequence_id > 0 AND wire_sequence_id > 0);

ALTER TABLE public.stack_state
    ADD CONSTRAINT stack_state_journal_seq_nonnegative
        CHECK (journal_seq >= 0);
