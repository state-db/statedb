package app.statedb.app.audit;

import static io.quarkus.narayana.jta.QuarkusTransaction.requiringNew;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import app.statedb.app.DatabaseTest;
import app.statedb.persistence.audit.AuditAction;
import app.statedb.persistence.audit.AuditActor;
import app.statedb.persistence.audit.AuditClient;
import app.statedb.persistence.audit.AuditEvent;
import app.statedb.persistence.audit.AuditEventPurger;
import app.statedb.persistence.audit.AuditLog;
import app.statedb.persistence.audit.AuditTarget;
import app.statedb.persistence.audit.DataAccessAction;
import app.statedb.persistence.audit.DataAccessLog;
import app.statedb.persistence.stack.StackRef;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Storage rules for audit events: append-only rows, transactional writes, and retention. */
@QuarkusTest
class AuditEventStoreTest extends DatabaseTest {

  @Inject AuditLog audit;
  @Inject AuditEventPurger purger;
  @Inject DataAccessLog dataAccess;

  @Test
  void eventsCannotBeChangedOrDeletedOutsideTheRetentionJob() {
    recordProjectCreate(db.seedOrg("audit-append-only"), "net");
    UUID id = AuditEvents.only(AuditAction.PROJECT_CREATE).id;

    for (String sql :
        new String[] {
          "UPDATE audit_events SET action = 'project.delete' WHERE id = '" + id + "'",
          "DELETE FROM audit_events WHERE id = '" + id + "'",
          "TRUNCATE audit_events"
        }) {
      assertThrows(
          Exception.class,
          () -> requiringNew().run(() -> em.createNativeQuery(sql).executeUpdate()),
          sql);
    }
    assertEquals("project.create", AuditEvents.only(AuditAction.PROJECT_CREATE).action);
  }

  @Test
  void aRolledBackActionLeavesNoEvent() {
    UUID orgId = db.seedOrg("audit-rollback");
    assertThrows(
        IllegalStateException.class,
        () ->
            requiringNew()
                .run(
                    () -> {
                      record(orgId, "net");
                      throw new IllegalStateException("the surrounding work failed");
                    }));

    assertEquals(0, AuditEvents.all().size());
  }

  @Test
  void retentionDeletesOnlyExpiredRowsFromBothTablesInBatches() {
    Instant now = Instant.now();
    int expired = 1500;
    // Raw SQL: Hibernate and the database stamp times, so backdated rows need a direct insert.
    requiringNew()
        .run(
            () -> {
              em.createNativeQuery(
                      "INSERT INTO audit_events (id, created_at, action, outcome, target_kind)"
                          + " SELECT gen_random_uuid(), ?1, 'stack.delete', 'succeeded', 'site'"
                          + " FROM generate_series(1, ?2)")
                  .setParameter(1, now.minus(Duration.ofDays(400)))
                  .setParameter(2, expired)
                  .executeUpdate();
              em.createNativeQuery(
                      "INSERT INTO audit_data_access (id, bucket_start, first_seen_at,"
                          + " last_seen_at, org_id, action, actor_user_id, actor_credential,"
                          + " target_kind, target_id, request_count, item_count)"
                          + " SELECT gen_random_uuid(), ts, ts, ts + interval '1 minute',"
                          + " gen_random_uuid(), 'state.export', gen_random_uuid(),"
                          + " 'oidc_cli_token', 'stack', gen_random_uuid(), 1, 0"
                          + " FROM generate_series(1, ?2), (SELECT CAST(?1 AS timestamptz) AS ts) t")
                  .setParameter(1, now.minus(Duration.ofDays(100)))
                  .setParameter(2, expired)
                  .executeUpdate();
            });
    UUID orgId = db.seedOrg("audit-retention");
    recordProjectCreate(orgId, "kept");
    StackRef stack = db.seedStack("audit-retention", "app", "dev");
    requiringNew()
        .run(
            () ->
                dataAccess.upsert(
                    new AuditActor(UUID.randomUUID(), null, "console_session"),
                    DataAccessAction.STATE_EXPORT,
                    AuditTarget.stack(stack),
                    0,
                    null,
                    AuditClient.Info.NONE));

    assertEquals(expired, purger.purgeEvents(now.minus(Duration.ofDays(365))));
    assertEquals(0, purger.purgeEvents(now.minus(Duration.ofDays(365))));
    assertEquals(expired, purger.purgeDataAccess(now.minus(Duration.ofDays(90))));
    assertEquals(0, purger.purgeDataAccess(now.minus(Duration.ofDays(90))));
    assertEquals(1, AuditEvents.all().size());
    assertEquals(
        AuditEvent.TargetKind.project, AuditEvents.only(AuditAction.PROJECT_CREATE).targetKind);
    assertEquals(stack.stackId(), AccessRows.only(DataAccessAction.STATE_EXPORT).targetId);
  }

  private void recordProjectCreate(UUID orgId, String name) {
    requiringNew().run(() -> record(orgId, name));
  }

  private void record(UUID orgId, String name) {
    audit.record(
        new AuditActor(UUID.randomUUID(), null, "console_session"),
        AuditAction.PROJECT_CREATE,
        AuditEvent.Outcome.succeeded,
        AuditTarget.project(orgId, UUID.randomUUID(), name),
        null);
  }
}
