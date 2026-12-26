package app.statedb.app.audit;

import static io.quarkus.narayana.jta.QuarkusTransaction.requiringNew;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.statedb.app.DatabaseTest;
import app.statedb.app.Races;
import app.statedb.persistence.audit.AuditActor;
import app.statedb.persistence.audit.AuditClient;
import app.statedb.persistence.audit.AuditDetail;
import app.statedb.persistence.audit.AuditEvent;
import app.statedb.persistence.audit.AuditTarget;
import app.statedb.persistence.audit.DataAccess;
import app.statedb.persistence.audit.DataAccessAction;
import app.statedb.persistence.audit.DataAccessLog;
import app.statedb.persistence.stack.StackRef;
import com.fasterxml.jackson.databind.JsonNode;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** Storage rules for data access rows: buckets, capped detail, concurrent writers. */
@QuarkusTest
class DataAccessStoreTest extends DatabaseTest {

  private static final String ORG = "audit-access-store";

  @Inject DataAccessLog log;

  @Test
  void readsInOneBucketShareARowAndCapTheirClientAddresses() throws Exception {
    Reader reader = reader();
    AccessRows.awaitFreshBucket(em);
    for (int i = 0; i < 20; i++) {
      reader.read(1, "203.0.113." + (i % 18));
    }
    reader.read(2, "203.0.113.0");

    DataAccess row = AccessRows.only(DataAccessAction.SECRETS_DECRYPT);
    assertEquals(21, row.requestCount);
    assertEquals(22, row.itemCount);
    assertEquals(DataAccessLog.CLIENT_IP_LIMIT, row.clientIps.size());
    assertEquals("203.0.113.0", row.clientIps.getFirst());
    assertEquals("203.0.113.15", row.clientIps.getLast());
    assertEquals("ua-20", row.lastUserAgent);
  }

  @Test
  void readsInOneBucketKeepEachDistinctNameUpToTheCap() throws Exception {
    Reader reader = reader();
    AccessRows.awaitFreshBucket(em);
    reader.read(1, "203.0.113.1", AuditDetail.of("outputs", "password", "stateVersions", 4));
    reader.read(1, "203.0.113.1", AuditDetail.of("outputs", "token", "stateVersions", 4));
    reader.read(1, "203.0.113.1", AuditDetail.of("outputs", "password", "stateVersions", 5));

    DataAccess row = AccessRows.only(DataAccessAction.SECRETS_DECRYPT);
    assertEquals("[\"password\",\"token\"]", row.detail.path("outputs").toString());
    assertEquals("[4,5]", row.detail.path("stateVersions").toString());
    assertTrue(row.detail.path(DataAccessLog.MORE).isMissingNode());

    for (int i = 0; i < 20; i++) {
      reader.read(1, "203.0.113.1", AuditDetail.of("outputs", "out-" + i));
    }
    row = AccessRows.only(DataAccessAction.SECRETS_DECRYPT);
    JsonNode outputs = row.detail.path("outputs");
    assertEquals(DataAccessLog.DETAIL_VALUE_LIMIT, outputs.size());
    assertEquals("password", outputs.get(0).asText());
    assertEquals("out-13", outputs.get(DataAccessLog.DETAIL_VALUE_LIMIT - 1).asText());
    assertEquals(6, row.detail.path(DataAccessLog.MORE).path("outputs").asInt());
    assertEquals("[4,5]", row.detail.path("stateVersions").toString());
  }

  @Test
  void aReadInANewBucketStartsANewRow() throws Exception {
    Reader reader = reader();
    AccessRows.awaitFreshBucket(em);
    reader.read(1, "203.0.113.1");
    // Raw SQL: moves the row to the previous bucket, which the trigger forbids any writer to do.
    requiringNew()
        .run(
            () -> {
              em.createNativeQuery("SELECT set_config('statedb.audit_purge', 'on', true)")
                  .getSingleResult();
              em.createNativeQuery(
                      "INSERT INTO audit_data_access SELECT gen_random_uuid(),"
                          + " bucket_start - interval '15 minutes',"
                          + " first_seen_at - interval '15 minutes',"
                          + " last_seen_at - interval '15 minutes', org_id, org_name, action,"
                          + " actor_user_id, actor_token_id, actor_credential, target_kind,"
                          + " target_id, target_name, 5, item_count, client_ips, last_user_agent,"
                          + " detail FROM audit_data_access")
                  .executeUpdate();
              em.createNativeQuery("DELETE FROM audit_data_access WHERE request_count = 1")
                  .executeUpdate();
            });

    reader.read(1, "203.0.113.2");

    List<DataAccess> rows = AccessRows.all();
    assertEquals(2, rows.size());
    assertEquals(5, rows.get(0).requestCount);
    assertEquals(List.of("203.0.113.1"), rows.get(0).clientIps);
    assertEquals(1, rows.get(1).requestCount);
    assertEquals(List.of("203.0.113.2"), rows.get(1).clientIps);
    assertTrue(rows.get(0).bucketStart.isBefore(rows.get(1).bucketStart));
  }

  @Test
  void concurrentReadsInTwoTransactionsBothCount() throws Exception {
    Reader reader = reader();
    AccessRows.awaitFreshBucket(em);

    // The second upsert waits on the first's uncommitted row, then merges into it.
    Races.holdThenContend(
        em,
        () -> reader.upsert(2, "203.0.113.1"),
        "%INSERT INTO audit_data_access%",
        () -> requiringNew().run(() -> reader.upsert(3, "203.0.113.2")));

    DataAccess row = AccessRows.only(DataAccessAction.SECRETS_DECRYPT);
    assertEquals(2, row.requestCount);
    assertEquals(5, row.itemCount);
    assertEquals(List.of("203.0.113.1", "203.0.113.2"), row.clientIps);
  }

  @Test
  void rowsOnlyGrowAndOnlyTheRetentionJobDeletesThem() throws Exception {
    Reader reader = reader();
    reader.read(1, "203.0.113.1");
    UUID id = AccessRows.only(DataAccessAction.SECRETS_DECRYPT).id;
    String where = " WHERE id = '" + id + "'";

    for (String sql :
        new String[] {
          "UPDATE audit_data_access SET request_count = request_count - 1" + where,
          "UPDATE audit_data_access SET item_count = item_count - 1" + where,
          "UPDATE audit_data_access SET action = 'state.export'" + where,
          "UPDATE audit_data_access SET bucket_start = bucket_start - interval '15 minutes'"
              + where,
          "UPDATE audit_data_access SET first_seen_at = first_seen_at + interval '1 second'"
              + where,
          "UPDATE audit_data_access SET actor_user_id = gen_random_uuid()" + where,
          "UPDATE audit_data_access SET actor_token_id = gen_random_uuid()" + where,
          "UPDATE audit_data_access SET actor_credential = 'break_glass'" + where,
          "UPDATE audit_data_access SET target_id = gen_random_uuid()" + where,
          "UPDATE audit_data_access SET target_name = 'other'" + where,
          "UPDATE audit_data_access SET org_id = gen_random_uuid()" + where,
          "UPDATE audit_data_access SET client_ips = '{}'" + where,
          "UPDATE audit_data_access SET detail = '{\"via\": []}'" + where,
          "UPDATE audit_data_access SET detail = '{}'" + where,
          "UPDATE audit_data_access SET detail = '{\"via\": [\"other\"]}'" + where,
          "UPDATE audit_data_access SET last_seen_at = last_seen_at - interval '1 second'" + where,
          "DELETE FROM audit_data_access" + where,
          "TRUNCATE audit_data_access"
        }) {
      assertThrows(
          Exception.class,
          () -> requiringNew().run(() -> em.createNativeQuery(sql).executeUpdate()),
          sql);
    }
    requiringNew()
        .run(
            () ->
                em.createNativeQuery(
                        "UPDATE audit_data_access SET request_count = request_count + 1,"
                            + " client_ips = client_ips || '{203.0.113.9}',"
                            + " detail = '{\"via\": [\"test\", \"api\"]}'"
                            + where)
                    .executeUpdate());

    DataAccess row = AccessRows.only(DataAccessAction.SECRETS_DECRYPT);
    assertEquals(2, row.requestCount);
    assertEquals(List.of("203.0.113.1", "203.0.113.9"), row.clientIps);
    assertEquals("[\"test\",\"api\"]", row.detail.path("via").toString());
  }

  @Test
  void anOverflowCountOnlyGrows() throws Exception {
    Reader reader = reader();
    reader.read(1, "203.0.113.1");
    String where = " WHERE id = '" + AccessRows.only(DataAccessAction.SECRETS_DECRYPT).id + "'";
    // Raw SQL: no writer sets an overflow count directly, so the test seeds one.
    String seed = "UPDATE audit_data_access SET detail = detail || '{\"more\": {\"via\": 3}}'";
    requiringNew().run(() -> em.createNativeQuery(seed + where).executeUpdate());

    for (String more : new String[] {"{}", "{\"via\": 2}"}) {
      String sql = "UPDATE audit_data_access SET detail = detail || '{\"more\": " + more + "}'";
      assertThrows(
          Exception.class,
          () -> requiringNew().run(() -> em.createNativeQuery(sql + where).executeUpdate()),
          sql);
    }
  }

  private Reader reader() {
    StackRef ref = db.seedStack(ORG, "app", "dev");
    return new Reader(
        log,
        new AuditActor(UUID.randomUUID(), null, "console_session"),
        new AuditTarget(AuditEvent.TargetKind.stack, ref.stackId(), "app/dev", ref.orgId(), ORG));
  }

  /** One actor reading one target, as the read hooks record it. */
  private static final class Reader {
    private final DataAccessLog log;
    private final AuditActor actor;
    private final AuditTarget target;
    private final AtomicInteger requests = new AtomicInteger();

    Reader(DataAccessLog log, AuditActor actor, AuditTarget target) {
      this.log = log;
      this.actor = actor;
      this.target = target;
    }

    void read(int items, String ip) {
      read(items, ip, AuditDetail.of("via", "test"));
    }

    void read(int items, String ip, JsonNode detail) {
      requiringNew().run(() -> upsert(items, ip, detail));
    }

    void upsert(int items, String ip) {
      upsert(items, ip, AuditDetail.of("via", "test"));
    }

    void upsert(int items, String ip, JsonNode detail) {
      log.upsert(
          actor,
          DataAccessAction.SECRETS_DECRYPT,
          target,
          items,
          detail,
          new AuditClient.Info(ip, "ua-" + requests.getAndIncrement()));
    }
  }
}
