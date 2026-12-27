package app.statedb.persistence.tofu;

import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Pages a workspace's state versions as HCP Terraform lists them. */
@ApplicationScoped
public class TofuStateVersionFinder {

  /** One listed state version. */
  public record Item(
      boolean pending,
      UUID id,
      long serial,
      String lineage,
      String md5,
      Instant createdAt,
      Integer size,
      byte[] prefix) {}

  /** A page of the listing and the number of versions it pages through. */
  public record Page(List<Item> items, long total) {}

  // One statement pages both tables, so an upload that finalizes mid-read is listed once.
  private static final String LIST_SQL =
      """
      WITH listing AS (
        SELECT 0 AS kind, u.id AS upload_id, u.state_version_id AS id, 0 AS version, u.created_at
        FROM tofu_state_uploads u
        WHERE :pending AND u.stack_id = :stackId AND u.finalized_at IS NULL
          AND u.expires_at > :now
          AND NOT EXISTS (
            SELECT 1 FROM tofu_state_versions s
            WHERE s.stack_id = :stackId AND s.id = u.state_version_id)
        UNION ALL
        SELECT 1, NULL::uuid, v.id, v.version, v.created_at
        FROM tofu_state_versions v
        WHERE :finalized AND v.stack_id = :stackId
      ),
      page AS (
        SELECT * FROM listing
        ORDER BY kind, version DESC, created_at DESC
        OFFSET :offset LIMIT :limit
      )
      SELECT (SELECT count(*) FROM listing), p.kind, p.id,
        coalesce(u.serial, v.serial), coalesce(u.lineage, v.lineage), coalesce(u.md5, v.md5),
        p.created_at, octet_length(v.state), substring(v.state from 1 for 1024)
      FROM (SELECT 1) AS one
      LEFT JOIN page p ON true
      LEFT JOIN tofu_state_uploads u ON u.id = p.upload_id
      LEFT JOIN tofu_state_versions v ON p.kind = 1 AND v.id = p.id
      ORDER BY p.kind, p.version DESC, p.created_at DESC
      """;

  /** Pending uploads then stored versions, newest first; the flags choose which kinds to list. */
  @SuppressWarnings("unchecked")
  public Page list(UUID stackId, boolean pending, boolean finalized, long offset, int limit) {
    List<Object[]> rows =
        TofuStateVersion.getEntityManager()
            .createNativeQuery(LIST_SQL)
            .setParameter("stackId", stackId)
            .setParameter("pending", pending)
            .setParameter("finalized", finalized)
            .setParameter("now", Instant.now())
            .setParameter("offset", offset)
            .setParameter("limit", limit)
            .getResultList();
    List<Item> items = new ArrayList<>();
    for (Object[] r : rows) {
      if (r[1] != null) {
        items.add(
            new Item(
                ((Number) r[1]).intValue() == 0,
                (UUID) r[2],
                ((Number) r[3]).longValue(),
                (String) r[4],
                (String) r[5],
                instant(r[6]),
                r[7] == null ? null : ((Number) r[7]).intValue(),
                (byte[]) r[8]));
      }
    }
    return new Page(items, rows.isEmpty() ? 0 : ((Number) rows.get(0)[0]).longValue());
  }

  private static Instant instant(Object value) {
    if (value instanceof OffsetDateTime time) return time.toInstant();
    if (value instanceof Timestamp time) return time.toInstant();
    return (Instant) value;
  }
}
