package app.statedb.persistence.audit;

import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.scheduler.Scheduled;
import io.quarkus.scheduler.Scheduled.ConcurrentExecution;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import org.jboss.logging.Logger;

/** Deletes audit events and data access rows past their retention, in short batches. */
@ApplicationScoped
public class AuditEventPurger {

  private static final Logger LOG = Logger.getLogger(AuditEventPurger.class);

  static final int BATCH_SIZE = 1000;

  @Inject EntityManager em;
  @Inject AuditConfig config;

  @Scheduled(every = "6h", delayed = "10m", concurrentExecution = ConcurrentExecution.SKIP)
  void scheduled() {
    Instant now = Instant.now();
    purgeEvents(now.minus(config.retention()));
    purgeDataAccess(now.minus(config.dataAccessRetention()));
  }

  private static final String DELETE_EVENTS =
      "DELETE FROM audit_events WHERE id IN (SELECT id FROM audit_events"
          + " WHERE created_at < ?1 ORDER BY created_at LIMIT ?2 FOR UPDATE SKIP LOCKED)";

  private static final String DELETE_DATA_ACCESS =
      "DELETE FROM audit_data_access WHERE id IN (SELECT id FROM audit_data_access"
          + " WHERE bucket_start < ?1 ORDER BY bucket_start LIMIT ?2 FOR UPDATE SKIP LOCKED)";

  /** Deletes events created before {@code cutoff} and returns how many were deleted. */
  public long purgeEvents(Instant cutoff) {
    return purge("audit events", DELETE_EVENTS, cutoff);
  }

  /** Deletes data access rows whose bucket ended before {@code cutoff}; returns the count. */
  public long purgeDataAccess(Instant cutoff) {
    return purge("data access rows", DELETE_DATA_ACCESS, cutoff.minus(DataAccessLog.BUCKET));
  }

  private long purge(String what, String delete, Instant cutoff) {
    long total = 0;
    int deleted;
    do {
      deleted = QuarkusTransaction.requiringNew().call(() -> deleteBatch(delete, cutoff));
      total += deleted;
    } while (deleted == BATCH_SIZE);
    if (total > 0) {
      LOG.infof("purged %d %s older than %s", total, what, cutoff);
    }
    return total;
  }

  // Native SQL: the purge flag is a transaction-local setting, and Panache deletes take no LIMIT.
  private int deleteBatch(String delete, Instant cutoff) {
    em.createNativeQuery("SELECT set_config('statedb.audit_purge', 'on', true)").getSingleResult();
    return em.createNativeQuery(delete)
        .setParameter(1, cutoff)
        .setParameter(2, BATCH_SIZE)
        .executeUpdate();
  }
}
