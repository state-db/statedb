-- Copies a complete flyway_schema_history once, because 0.2.0 reads only that table and rejects later versions.
DO $$
BEGIN
    IF to_regclass('${flyway:defaultSchema}.${flyway:table}') IS NULL
       AND to_regclass('${flyway:defaultSchema}.flyway_schema_history') IS NOT NULL THEN
        PERFORM pg_advisory_xact_lock(hashtext('statedb:flyway-history-seed'));
        -- to_regclass can repeat its cached answer from before the wait; a catalog query cannot.
        IF NOT EXISTS (SELECT 1 FROM pg_catalog.pg_tables
                        WHERE schemaname = '${flyway:defaultSchema}' AND tablename = '${flyway:table}') THEN
            -- A partial copy would never be corrected, so refuse until the earlier release is done.
            IF EXISTS (SELECT 1 FROM ${flyway:defaultSchema}.flyway_schema_history WHERE NOT success)
               OR (SELECT count(DISTINCT ltrim(version, '0'))
                     FROM ${flyway:defaultSchema}.flyway_schema_history
                    WHERE success AND ltrim(version, '0') IN ('1', '2', '3')) < 3 THEN
                RAISE EXCEPTION
                    'flyway_schema_history lacks a successful V001-V003 or has a failed migration: the earlier release has not finished migrating'
                    USING HINT = 'Let the earlier release finish migrating, or start it again, then retry.';
            END IF;
            CREATE TABLE ${flyway:defaultSchema}.${flyway:table}
                (LIKE ${flyway:defaultSchema}.flyway_schema_history INCLUDING ALL);
            INSERT INTO ${flyway:defaultSchema}.${flyway:table}
                SELECT * FROM ${flyway:defaultSchema}.flyway_schema_history;
        END IF;
    END IF;
END
$$;
