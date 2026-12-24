package app.statedb.persistence.audit;

import com.fasterxml.jackson.databind.JsonNode;
import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** State and secret reads by one actor and credential on one target within a 15-minute bucket. */
@Entity
@Immutable
@Table(name = "audit_data_access")
public class DataAccess extends PanacheEntityBase {

  @Id public UUID id;

  @Column(name = "bucket_start", nullable = false)
  public Instant bucketStart;

  @Column(name = "first_seen_at", nullable = false)
  public Instant firstSeenAt;

  @Column(name = "last_seen_at", nullable = false)
  public Instant lastSeenAt;

  @Column(name = "org_id", nullable = false)
  public UUID orgId;

  @Column(name = "org_name")
  public String orgName;

  @Column(nullable = false)
  public String action;

  @Column(name = "actor_user_id", nullable = false)
  public UUID actorUserId;

  @Column(name = "actor_token_id")
  public UUID actorTokenId;

  @Column(name = "actor_credential", nullable = false)
  public String actorCredential;

  @Enumerated(EnumType.STRING)
  @Column(name = "target_kind", nullable = false, columnDefinition = "text")
  public AuditEvent.TargetKind targetKind;

  @Column(name = "target_id", nullable = false)
  public UUID targetId;

  @Column(name = "target_name")
  public String targetName;

  @Column(name = "request_count", nullable = false)
  public long requestCount;

  @Column(name = "item_count", nullable = false)
  public long itemCount;

  @JdbcTypeCode(SqlTypes.ARRAY)
  @Column(name = "client_ips", columnDefinition = "text[]", nullable = false)
  public List<String> clientIps;

  @Column(name = "last_user_agent")
  public String lastUserAgent;

  @JdbcTypeCode(SqlTypes.JSON)
  @Column(columnDefinition = "jsonb", nullable = false)
  public JsonNode detail;
}
