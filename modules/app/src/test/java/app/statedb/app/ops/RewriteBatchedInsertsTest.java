package app.statedb.app.ops;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.agroal.api.AgroalDataSource;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.Properties;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.junit.jupiter.api.Test;

/**
 * Verifies pgjdbc {@code reWriteBatchedInserts} is active on the configured Agroal datasource, with
 * a direct pgjdbc control connection proving the 8-row batch probe distinguishes rewritten ({@link
 * Statement#SUCCESS_NO_INFO}) from non-rewritten ({@code 1}) batches.
 */
@QuarkusTest
class RewriteBatchedInsertsTest {

  // pgjdbc rewrites in power-of-two blocks; any other size leaves rows reported individually.
  private static final int BATCH_SIZE = 8;

  @Inject AgroalDataSource dataSource;

  @ConfigProperty(name = "quarkus.datasource.jdbc.url")
  String jdbcUrl;

  @ConfigProperty(name = "quarkus.datasource.username")
  String username;

  @ConfigProperty(name = "quarkus.datasource.password")
  String password;

  @Test
  void defaultDatasourceRewritesBatchedInsertsAndDisabledConnectionReportsIndividualCounts()
      throws Exception {
    try (Connection connection = dataSource.getConnection()) {
      assertBatchUpdateCount(connection, Statement.SUCCESS_NO_INFO);
    }

    Properties props = new Properties();
    props.setProperty("user", username);
    props.setProperty("password", password);
    props.setProperty("reWriteBatchedInserts", "false");
    try (Connection connection = DriverManager.getConnection(jdbcUrl, props)) {
      assertBatchUpdateCount(connection, 1);
    }
  }

  private static void assertBatchUpdateCount(Connection connection, int expectedUpdateCount)
      throws Exception {
    connection.setAutoCommit(false);
    try (Statement create = connection.createStatement()) {
      create.execute("CREATE TEMPORARY TABLE rewrite_batched_inserts_probe (id integer)");
    }
    try (PreparedStatement insert =
        connection.prepareStatement("INSERT INTO rewrite_batched_inserts_probe (id) VALUES (?)")) {
      for (int i = 0; i < BATCH_SIZE; i++) {
        insert.setInt(1, i);
        insert.addBatch();
      }
      int[] updateCounts = insert.executeBatch();
      connection.commit();
      for (int updateCount : updateCounts) {
        assertEquals(expectedUpdateCount, updateCount);
      }
    }
  }
}
