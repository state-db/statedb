package app.statedb.app.ops;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.agroal.api.AgroalDataSource;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.eclipse.microprofile.config.Config;
import org.eclipse.microprofile.config.ConfigProvider;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.flywaydb.core.api.configuration.Configuration;
import org.flywaydb.core.api.exception.FlywayValidateException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

@QuarkusTest
class FlywayConfigurationTest {

  @Inject Flyway flyway;
  @Inject AgroalDataSource dataSource;
  @Inject jakarta.persistence.EntityManager em;

  @Test
  void optionalReportsDoNotAlterOrReferenceUpdateHistory() {
    // Native SQL inspects the database contract rather than application entity behavior.
    Number columns =
        (Number)
            em.createNativeQuery(
                    """
                    SELECT count(*) FROM information_schema.columns
                    WHERE table_schema = 'public' AND table_name = 'stack_updates'
                      AND column_name LIKE 'report_%'
                    """)
                .getSingleResult();
    assertEquals(0, columns.intValue());
    Number dependencies =
        (Number)
            em.createNativeQuery(
                    """
                    SELECT count(*) FROM pg_constraint
                    WHERE conrelid = 'report_deliveries'::regclass AND confrelid = 'stack_updates'::regclass
                    """)
                .getSingleResult();
    assertEquals(0, dependencies.intValue());
  }

  @Test
  void productionMigrationSafetySettingsReachEmbeddedFlyway() {
    Configuration configuration = flyway.getConfiguration();

    assertTrue(configuration.isValidateOnMigrate());
    assertTrue(configuration.isValidateMigrationNaming());
    assertTrue(configuration.isCleanDisabled());
    assertFalse(configuration.isBaselineOnMigrate());
    assertFalse(configuration.isOutOfOrder());
    assertFalse(configuration.isMixed());
    assertFalse(configuration.isGroup());
    assertFalse(configuration.isCreateSchemas());
    assertEquals("public", configuration.getDefaultSchema());
    assertArrayEquals(new String[] {"public"}, configuration.getSchemas());
    assertEquals("statedb_schema_history", configuration.getTable());
    assertEquals(10, configuration.getConnectRetries());
    assertEquals(6, configuration.getConnectRetriesInterval());
    assertEquals(300, configuration.getLockRetryCount());
    assertArrayEquals(
        new String[] {"*:future"},
        Arrays.stream(configuration.getIgnoreMigrationPatterns())
            .map(Object::toString)
            .toArray(String[]::new));
    assertEquals(
        "SET lock_timeout = '10s'; SET statement_timeout = '2min'", configuration.getInitSql());
    assertEquals("009", flyway.info().current().getVersion().getVersion());
    assertEquals("add tofu state versions", flyway.info().current().getDescription());

    Config config = ConfigProvider.getConfig();
    assertTrue(config.getValue("quarkus.datasource.active", Boolean.class));
    assertTrue(config.getValue("quarkus.flyway.active", Boolean.class));
    assertTrue(config.getValue("quarkus.flyway.migrate-at-start", Boolean.class));
    assertFalse(config.getValue("quarkus.flyway.clean-at-start", Boolean.class));
    assertFalse(config.getValue("quarkus.flyway.repair-at-start", Boolean.class));
  }

  @Test
  void historyIsSeededFromTheReleasedTableAndTheReleasedTableStaysUntouched(@TempDir Path dir)
      throws Exception {
    String schema = "flyway_history_seed";
    String freshSchema = "flyway_history_fresh";
    Path released = migrations(dir.resolve("released"), 3);
    Path current = migrations(dir.resolve("current"), 4);
    copyCallback(current);
    try {
      Flyway releasedFlyway = scratch(schema, "flyway_schema_history", released, null);
      releasedFlyway.migrate();
      String releasedHistory = history(schema, "flyway_schema_history");

      Flyway currentFlyway = scratch(schema, "statedb_schema_history", current, "*:future");
      currentFlyway.migrate();
      currentFlyway.migrate();

      assertEquals("1,2,3,4", versions(schema, "statedb_schema_history"));
      assertEquals(releasedHistory, history(schema, "flyway_schema_history"));
      assertEquals(releasedHistory, history(schema, "statedb_schema_history", 3));
      releasedFlyway.migrate();
      assertEquals("1,2,3", versions(schema, "flyway_schema_history"));

      // The previous release rejects a history that lists a version it does not package.
      scratch(schema, "flyway_schema_history", current, null).migrate();
      assertThrows(FlywayValidateException.class, releasedFlyway::migrate);

      scratch(freshSchema, "statedb_schema_history", current, "*:future").migrate();
      assertEquals("1,2,3,4", versions(freshSchema, "statedb_schema_history"));
      assertNull(regclass(freshSchema + ".flyway_schema_history"));
    } finally {
      dropSchema(schema);
      dropSchema(freshSchema);
    }
  }

  @Test
  void historyIsNotSeededUntilTheReleasedHistoryIsComplete(@TempDir Path dir) throws Exception {
    String schema = "flyway_history_partial";
    Path released = migrations(dir.resolve("released"), 2);
    Path current = migrations(dir.resolve("current"), 4);
    copyCallback(current);
    try {
      scratch(schema, "flyway_schema_history", released, null).migrate();
      Flyway currentFlyway = scratch(schema, "statedb_schema_history", current, "*:future");

      var incomplete = assertThrows(FlywayException.class, currentFlyway::migrate);
      assertTrue(incomplete.getMessage().contains("has not finished migrating"));
      assertNull(regclass(schema + ".statedb_schema_history"));

      migrations(released, 3);
      scratch(schema, "flyway_schema_history", released, null).migrate();
      execute(
          "UPDATE %s.flyway_schema_history SET success = false WHERE version = '3'"
              .formatted(schema));
      assertThrows(FlywayException.class, currentFlyway::migrate);
      assertNull(regclass(schema + ".statedb_schema_history"));

      execute("UPDATE %s.flyway_schema_history SET success = true".formatted(schema));
      currentFlyway.migrate();
      assertEquals("1,2,3,4", versions(schema, "statedb_schema_history"));
    } finally {
      dropSchema(schema);
    }
  }

  @Test
  void aReplicaThatWaitsForAnotherToSeedTheHistoryDoesNotSeedItAgain(@TempDir Path dir)
      throws Exception {
    String schema = "flyway_history_race";
    Path released = migrations(dir.resolve("released"), 3);
    Path current = migrations(dir.resolve("current"), 4);
    copyCallback(current);
    try (Connection seeder = dataSource.getConnection();
        Statement statement = seeder.createStatement()) {
      scratch(schema, "flyway_schema_history", released, null).migrate();
      Flyway waiting = scratch(schema, "statedb_schema_history", current, "*:future");

      seeder.setAutoCommit(false);
      statement.execute("SELECT pg_advisory_xact_lock(hashtext('statedb:flyway-history-seed'))");
      var migration = CompletableFuture.runAsync(waiting::migrate);
      awaitSeedLockWaiter(migration);
      statement.execute(
          "CREATE TABLE %1$s.statedb_schema_history (LIKE %1$s.flyway_schema_history INCLUDING ALL)"
              .formatted(schema));
      statement.execute(
          "INSERT INTO %1$s.statedb_schema_history SELECT * FROM %1$s.flyway_schema_history"
              .formatted(schema));
      seeder.commit();

      migration.get(30, TimeUnit.SECONDS);
      assertEquals("1,2,3,4", versions(schema, "statedb_schema_history"));
    } finally {
      dropSchema(schema);
    }
  }

  @Test
  void appliedMigrationsNewerThanTheImageAreAcceptedButChangedOrMissingOnesAreNot(@TempDir Path dir)
      throws Exception {
    String schema = "flyway_future_probe";
    Path newer = migrations(dir.resolve("newer"), 4);
    Path older = migrations(dir.resolve("older"), 3);
    try {
      scratch(schema, "statedb_schema_history", newer, "*:future").migrate();

      Flyway olderFlyway = scratch(schema, "statedb_schema_history", older, "*:future");
      olderFlyway.migrate();
      assertEquals(0, olderFlyway.info().pending().length);

      // A failed newer migration is tolerated too, so the older release restarts after a failed
      // upgrade.
      execute(
          "UPDATE %s.statedb_schema_history SET success = false WHERE version = '4'"
              .formatted(schema));
      olderFlyway.migrate();
      assertThrows(
          FlywayValidateException.class,
          scratch(schema, "statedb_schema_history", newer, "*:future")::migrate);
      execute("UPDATE %s.statedb_schema_history SET success = true".formatted(schema));

      Path ahead = migrations(dir.resolve("ahead"), 5);
      assertEquals(
          1, scratch(schema, "statedb_schema_history", ahead, "*:future").info().pending().length);

      Path changed = migrations(dir.resolve("changed"), 3);
      Files.writeString(changed.resolve("V2__step_2.sql"), "SELECT 2 /* edited */;");
      assertThrows(
          FlywayValidateException.class,
          scratch(schema, "statedb_schema_history", changed, "*:future")::migrate);

      Path missing = migrations(dir.resolve("missing"), 3);
      Files.delete(missing.resolve("V2__step_2.sql"));
      assertThrows(
          FlywayValidateException.class,
          scratch(schema, "statedb_schema_history", missing, "*:future")::migrate);
    } finally {
      dropSchema(schema);
    }
  }

  private void awaitSeedLockWaiter(CompletableFuture<Void> migration) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
    while ("0"
        .equals(
            query(
                """
                SELECT count(*) FROM pg_locks
                 WHERE locktype = 'advisory' AND NOT granted
                   AND database = (SELECT oid FROM pg_database WHERE datname = current_database())
                   AND objid = (hashtext('statedb:flyway-history-seed')::bigint & 4294967295)::oid
                """))) {
      assertFalse(migration.isDone(), "the migration must wait for the seed lock");
      assertTrue(System.nanoTime() < deadline, "no replica is waiting for the seed lock");
      Thread.sleep(20);
    }
  }

  private Flyway scratch(String schema, String table, Path location, String ignored) {
    var configuration =
        Flyway.configure()
            .dataSource(dataSource)
            .locations("filesystem:" + location)
            .defaultSchema(schema)
            .schemas(schema)
            .table(table)
            .createSchemas(true)
            .cleanDisabled(true);
    // Flyway 12 ignores future migrations by default, which 0.2.0 overrides with no patterns.
    configuration.ignoreMigrationPatterns(ignored == null ? new String[0] : new String[] {ignored});
    return configuration.load();
  }

  private static Path migrations(Path dir, int count) throws IOException {
    Files.createDirectories(dir);
    for (int version = 1; version <= count; version++) {
      Files.writeString(dir.resolve("V%d__step_%d.sql".formatted(version, version)), "SELECT 1;");
    }
    return dir;
  }

  private static void copyCallback(Path dir) throws IOException {
    try (InputStream callback =
        FlywayConfigurationTest.class.getResourceAsStream("/db/migration/afterConnect.sql")) {
      Files.copy(callback, dir.resolve("afterConnect.sql"), StandardCopyOption.REPLACE_EXISTING);
    }
  }

  private String versions(String schema, String table) throws SQLException {
    return query(
        "SELECT string_agg(version, ',' ORDER BY installed_rank) FROM %s.%s"
            .formatted(schema, table));
  }

  private String history(String schema, String table) throws SQLException {
    return history(schema, table, Integer.MAX_VALUE);
  }

  private String history(String schema, String table, int maxRank) throws SQLException {
    return query(
        """
        SELECT string_agg(installed_rank || '|' || coalesce(version, '-') || '|'
                          || coalesce(checksum::text, '-') || '|' || success,
                          ';' ORDER BY installed_rank)
        FROM %s.%s WHERE installed_rank <= %d
        """
            .formatted(schema, table, maxRank));
  }

  private String regclass(String name) throws SQLException {
    return query("SELECT to_regclass('%s')::text".formatted(name));
  }

  private void dropSchema(String schema) throws SQLException {
    execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
  }

  private void execute(String sql) throws SQLException {
    try (Connection connection = dataSource.getConnection();
        Statement statement = connection.createStatement()) {
      statement.execute(sql);
    }
  }

  private String query(String sql) throws SQLException {
    try (Connection connection = dataSource.getConnection();
        Statement statement = connection.createStatement();
        ResultSet result = statement.executeQuery(sql)) {
      result.next();
      return result.getString(1);
    }
  }

  @Test
  void embeddedFlywayRunsNontransactionalAndRepeatableMigrations() throws Exception {
    String probeSchema = "flyway_nontransactional";
    Flyway probe =
        Flyway.configure()
            .dataSource(dataSource)
            .locations("classpath:db/nontransactional")
            .defaultSchema(probeSchema)
            .schemas(probeSchema)
            .createSchemas(true)
            .cleanDisabled(true)
            .validateMigrationNaming(true)
            .load();

    probe.migrate();

    assertEquals("002", probe.info().current().getVersion().getVersion());
    try (Connection connection = dataSource.getConnection();
        Statement statement = connection.createStatement();
        ResultSet result =
            statement.executeQuery(
                "SELECT count(*) FROM pg_views"
                    + " WHERE schemaname = 'flyway_nontransactional'"
                    + " AND viewname = 'flyway_nontransactional_probe_view'")) {
      result.next();
      assertEquals(1, result.getInt(1));
    }
  }
}
