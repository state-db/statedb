package app.statedb.persistence.tofu;

import com.fasterxml.jackson.databind.JsonNode;
import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** One uploaded Terraform or OpenTofu state file. Only a late redacted rendering changes a row. */
@Entity
@Table(name = "tofu_state_versions")
public class TofuStateVersion extends PanacheEntityBase {

  // Assigned by the writer: a two-step upload names its version before the state arrives.
  @Id public UUID id;

  // Set by the writer from the database clock, which also stamps the workspace lock.
  @Column(name = "created_at", nullable = false, updatable = false)
  public Instant createdAt;

  @Column(name = "stack_id", nullable = false)
  public UUID stackId;

  @Column(name = "update_id", nullable = false)
  public UUID updateId;

  /** The version of the update that wrote this state; orders a workspace's state versions. */
  @Column(nullable = false)
  public int version;

  @Column(nullable = false)
  public long serial;

  @Column(nullable = false)
  public String lineage;

  @Column(nullable = false)
  public String md5;

  @Column(nullable = false)
  public byte[] state;

  /** Resource instances in the state, or null when the state cannot be read. */
  @Column(name = "resource_count")
  public Integer resourceCount;

  /** For state that cannot be read, its {@link TofuRedactedState} when the CLI sent one. */
  @JdbcTypeCode(SqlTypes.JSON)
  @Column(name = "redacted_state", columnDefinition = "jsonb")
  public JsonNode redactedState;

  /** The state as the console and outputs read it: the state itself, else its redacted copy. */
  public Optional<TofuStateDocument> document() {
    return TofuStateDocument.parse(state).or(() -> TofuStateDocument.of(redactedState));
  }

  /** Metadata of a state version, read without loading the state itself. */
  public record Head(
      UUID id, Integer resourceCount, long serial, String lineage, String md5, Instant createdAt) {}

  /** The newest state version, which the CLI reads as the workspace's current state. */
  public static Optional<TofuStateVersion> current(UUID stackId) {
    return TofuStateVersion.<TofuStateVersion>find("stackId = ?1 order by version desc", stackId)
        .firstResultOptional();
  }

  /** Metadata of the current state version. */
  public static Optional<Head> currentHead(UUID stackId) {
    // A projection keeps the state bytes, which can be megabytes, out of listings and checks.
    List<Object[]> rows =
        getEntityManager()
            .createQuery(
                "select v.id, v.resourceCount, v.serial, v.lineage, v.md5, v.createdAt"
                    + " from TofuStateVersion v where v.stackId = :stackId order by v.version desc",
                Object[].class)
            .setParameter("stackId", stackId)
            .setMaxResults(1)
            .getResultList();
    return rows.stream()
        .findFirst()
        .map(
            r ->
                new Head(
                    (UUID) r[0],
                    (Integer) r[1],
                    ((Number) r[2]).longValue(),
                    (String) r[3],
                    (String) r[4],
                    (Instant) r[5]));
  }

  /** The stack a state version belongs to. */
  public static Optional<UUID> stackOf(UUID stateVersionId) {
    return getEntityManager()
        .createQuery("select v.stackId from TofuStateVersion v where v.id = :id", UUID.class)
        .setParameter("id", stateVersionId)
        .getResultStream()
        .findFirst();
  }
}
