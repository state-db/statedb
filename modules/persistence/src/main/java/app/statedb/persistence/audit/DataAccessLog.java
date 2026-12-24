package app.statedb.persistence.audit;

import app.statedb.persistence.PersistenceIds;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;
import jakarta.transaction.Transactional.TxType;
import java.time.Duration;

/** Records state and secret reads in {@code audit_data_access}. */
@ApplicationScoped
public class DataAccessLog {

  /** The width of a row's bucket, as the upsert's {@code date_bin} computes it. */
  public static final Duration BUCKET = Duration.ofMinutes(15);

  /** Distinct client addresses kept per row, in first-seen order. */
  public static final int CLIENT_IP_LIMIT = 16;

  /** Distinct values kept per detail key, in first-seen order. */
  public static final int DETAIL_VALUE_LIMIT = 16;

  /** Detail key counting, per list, the reads whose value no longer fit. */
  public static final String MORE = "more";

  @Inject AuditLog audit;
  @Inject EntityManager em;

  /** Records a read by the request's principal, committed before the caller returns any state. */
  @Transactional(TxType.REQUIRES_NEW)
  public void record(DataAccessAction action, AuditTarget target, int items, JsonNode detail) {
    upsert(audit.actor(), action, target, items, detail, audit.client());
  }

  /** Adds one read to its bucket's row inside the caller's transaction. */
  @Transactional(TxType.MANDATORY)
  public void upsert(
      AuditActor actor,
      DataAccessAction action,
      AuditTarget target,
      int items,
      JsonNode detail,
      AuditClient.Info client) {
    // Native SQL: one ON CONFLICT upsert keeps concurrent reads from losing counts.
    em.createNativeQuery(
            """
            INSERT INTO audit_data_access AS a (
                id, bucket_start, first_seen_at, last_seen_at, org_id, org_name, action,
                actor_user_id, actor_token_id, actor_credential,
                target_kind, target_id, target_name,
                request_count, item_count, client_ips, last_user_agent, detail)
            VALUES (
                :id, date_bin('15 minutes', now(), TIMESTAMPTZ '2020-01-01 00:00:00+00'), now(), now(),
                CAST(:orgId AS uuid), CAST(:orgName AS text), :action,
                CAST(:userId AS uuid), CAST(:tokenId AS uuid), :credential,
                :targetKind, CAST(:targetId AS uuid), CAST(:targetName AS text),
                1, :items, array_remove(ARRAY[CAST(:ip AS text)], NULL), CAST(:userAgent AS text),
                CAST(:detail AS jsonb))
            ON CONFLICT (bucket_start, target_id, action, actor_user_id, actor_credential,
                (COALESCE(actor_token_id, '00000000-0000-0000-0000-000000000000'::uuid)))
            DO UPDATE SET
                last_seen_at = GREATEST(a.last_seen_at, EXCLUDED.last_seen_at),
                request_count = a.request_count + 1,
                item_count = a.item_count + EXCLUDED.item_count,
                client_ips = CASE
                    WHEN EXCLUDED.client_ips <@ a.client_ips
                        OR cardinality(a.client_ips) >= :ipLimit THEN a.client_ips
                    ELSE a.client_ips || EXCLUDED.client_ips
                END,
                last_user_agent = COALESCE(EXCLUDED.last_user_agent, a.last_user_agent),
                detail = audit_data_access_merge_detail(a.detail, EXCLUDED.detail, :detailLimit)
            """)
        .setParameter("id", PersistenceIds.newId())
        .setParameter("orgId", target.orgId())
        .setParameter(
            "orgName", target.orgName() != null ? target.orgName() : AuditLog.orgName(target))
        .setParameter("action", action.wire())
        .setParameter("userId", actor.userId())
        .setParameter("tokenId", actor.tokenId())
        .setParameter("credential", AuditLog.credential(actor))
        .setParameter("targetKind", target.kind().name())
        .setParameter("targetId", target.id())
        .setParameter("targetName", target.name())
        .setParameter("items", (long) items)
        .setParameter("ip", client.ip())
        .setParameter("userAgent", AuditLog.truncate(client.userAgent()))
        .setParameter("detail", listed(detail).toString())
        .setParameter("ipLimit", CLIENT_IP_LIMIT)
        .setParameter("detailLimit", DETAIL_VALUE_LIMIT)
        .executeUpdate();
  }

  /** Wraps each detail value in a one-element list, the shape the row's merge appends from. */
  private static ObjectNode listed(JsonNode detail) {
    ObjectNode listed = JsonNodeFactory.instance.objectNode();
    AuditLog.detail(detail)
        .properties()
        .forEach(
            field -> {
              if (field.getKey().equals(MORE)) {
                throw new IllegalArgumentException("detail key " + MORE + " is reserved");
              }
              listed.putArray(field.getKey()).add(field.getValue());
            });
    return listed;
  }
}
