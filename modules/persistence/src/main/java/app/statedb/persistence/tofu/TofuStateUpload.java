package app.statedb.persistence.tofu;

import app.statedb.persistence.BaseEntity;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** A state upload the CLI announced; its state arrives on a separate request. */
@Entity
@Table(name = "tofu_state_uploads")
public class TofuStateUpload extends BaseEntity {

  @Column(name = "stack_id", nullable = false)
  public UUID stackId;

  @Column(name = "state_version_id", nullable = false)
  public UUID stateVersionId;

  @Column(name = "user_id", nullable = false)
  public UUID userId;

  @Column(name = "api_token_id")
  public UUID apiTokenId;

  @Column(nullable = false)
  public long serial;

  @Column(nullable = false)
  public String lineage;

  @Column(nullable = false)
  public String md5;

  @Column(nullable = false)
  public boolean force;

  @Column(nullable = false)
  public String client;

  /** The {@link TofuRedactedState} parts received before the state. */
  @JdbcTypeCode(SqlTypes.JSON)
  @Column(name = "redacted_state", columnDefinition = "jsonb")
  public JsonNode redactedState;

  @Column(name = "token_hash", nullable = false)
  public byte[] tokenHash;

  @Column(name = "expires_at", nullable = false)
  public Instant expiresAt;

  @Column(name = "finalized_at")
  public Instant finalizedAt;
}
