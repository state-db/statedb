package app.statedb.persistence.audit;

import app.statedb.persistence.BaseEntity;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.util.UUID;
import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** One recorded sensitive action. Rows are append-only; see {@link AuditLog}. */
@Entity
@Immutable
@Table(name = "audit_events")
public class AuditEvent extends BaseEntity {

  public enum Outcome {
    succeeded,
    denied
  }

  public enum TargetKind {
    stack,
    workspace,
    project,
    token,
    member,
    org,
    site
  }

  @Column(name = "org_id")
  public UUID orgId;

  @Column(name = "org_name")
  public String orgName;

  @Column(nullable = false)
  public String action;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, columnDefinition = "text")
  public Outcome outcome;

  @Column(name = "actor_user_id")
  public UUID actorUserId;

  @Column(name = "actor_token_id")
  public UUID actorTokenId;

  @Column(name = "actor_credential")
  public String actorCredential;

  @Enumerated(EnumType.STRING)
  @Column(name = "target_kind", nullable = false, columnDefinition = "text")
  public TargetKind targetKind;

  @Column(name = "target_id")
  public UUID targetId;

  @Column(name = "target_name")
  public String targetName;

  @Column(name = "client_ip")
  public String clientIp;

  @Column(name = "user_agent")
  public String userAgent;

  @JdbcTypeCode(SqlTypes.JSON)
  @Column(columnDefinition = "jsonb", nullable = false)
  public JsonNode detail;
}
