package app.statedb.app.ops;

import app.statedb.app.ManagedInstallerProfile;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;

/** {@code statedb.db.rewrite-batched-inserts=false}: pgjdbc must report a real count per row. */
@QuarkusTest
@TestProfile(ManagedInstallerProfile.class)
class RewriteBatchedInsertsDisabledTest extends AbstractRewriteBatchedInsertsTest {

  @Override
  int expectedUpdateCount() {
    return 1;
  }
}
