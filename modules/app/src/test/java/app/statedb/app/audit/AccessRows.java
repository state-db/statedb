package app.statedb.app.audit;

import static io.quarkus.narayana.jta.QuarkusTransaction.requiringNew;

import app.statedb.persistence.audit.DataAccess;
import app.statedb.persistence.audit.DataAccessAction;
import jakarta.persistence.EntityManager;
import java.util.List;

/** Committed data access rows, read in a transaction of their own. */
public final class AccessRows {

  private AccessRows() {}

  public static List<DataAccess> all() {
    return requiringNew().call(() -> DataAccess.<DataAccess>list("order by bucketStart, id"));
  }

  public static List<DataAccess> of(DataAccessAction action) {
    return requiringNew()
        .call(
            () ->
                DataAccess.<DataAccess>list("action = ?1 order by bucketStart, id", action.wire()));
  }

  /** The single row recorded for {@code action}. */
  public static DataAccess only(DataAccessAction action) {
    List<DataAccess> rows = of(action);
    if (rows.size() != 1) {
      throw new AssertionError("expected one " + action.wire() + " row, found " + rows.size());
    }
    return rows.getFirst();
  }

  /** Waits until 30+ seconds remain in the 15-minute bucket, so a test's reads share one bucket. */
  public static void awaitFreshBucket(EntityManager em) throws InterruptedException {
    // Native SQL: the bucket boundary comes from the database clock, as the upsert computes it.
    double left =
        requiringNew()
            .call(
                () ->
                    ((Number)
                            em.createNativeQuery(
                                    "SELECT extract(epoch FROM date_bin('15 minutes', now(),"
                                        + " TIMESTAMPTZ '2020-01-01 00:00:00+00')"
                                        + " + interval '15 minutes' - now())")
                                .getSingleResult())
                        .doubleValue());
    if (left < 30) {
      Thread.sleep((long) (left * 1000) + 1000);
    }
  }
}
