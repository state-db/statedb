package app.statedb.persistence.auth;

import app.statedb.persistence.BaseEntity;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "api_tokens")
public class ApiToken extends BaseEntity {

  public enum Kind {
    oidc,
    service_account
  }

  /** Immutable authority selected when a credential is minted. */
  public enum AccessProfile {
    deploy("deploy"),
    stack_lifecycle("stack-lifecycle"),
    preview("preview");

    private final String wireValue;

    AccessProfile(String wireValue) {
      this.wireValue = wireValue;
    }

    @JsonValue
    public String wireValue() {
      return wireValue;
    }

    /** The {@code access_profile} column value: preview-only tokens are stored as deploy. */
    public AccessProfile stored() {
      return this == preview ? deploy : this;
    }

    /** The profile a token acts under, from its {@code access_profile} and {@code preview_only}. */
    public static AccessProfile effective(AccessProfile stored, boolean previewOnly) {
      return previewOnly ? preview : stored;
    }

    @JsonCreator
    public static AccessProfile fromWireValue(String value) {
      for (AccessProfile profile : values()) {
        if (profile.wireValue.equals(value)) {
          return profile;
        }
      }
      throw new IllegalArgumentException("unknown service account token access profile: " + value);
    }
  }

  @Column(name = "token_hash", nullable = false, unique = true)
  public String tokenHash;

  public String description;

  @Column(name = "user_id", nullable = false)
  public UUID userId;

  // Null means all_current_memberships credential scope, currently used by CLI OIDC tokens.
  // Non-null means single_org credential scope, currently used by service-account tokens.
  // Enforced by the api_tokens_org_scope CHECK constraint.
  @Column(name = "org_id")
  public UUID orgId;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, columnDefinition = "text")
  public Kind kind;

  // Never preview: release 0.2.0 cannot read it, so preview-only is previewOnly over deploy.
  @Enumerated(EnumType.STRING)
  @Column(name = "access_profile", nullable = false, columnDefinition = "text")
  public AccessProfile storedProfile = AccessProfile.deploy;

  @Column(name = "preview_only", nullable = false)
  public boolean previewOnly;

  @Enumerated(EnumType.STRING)
  @Column(name = "stack_scope", nullable = false, columnDefinition = "text")
  public StackScope.Mode stackScope = StackScope.Mode.all;

  @Column(name = "stack_patterns", columnDefinition = "text")
  public String stackPatterns;

  @Column(name = "last_used_at")
  public Instant lastUsedAt;

  @Column(name = "expires_at", nullable = false)
  public Instant expiresAt;

  @Column(name = "created_by_user_id")
  public UUID createdByUserId;

  @Column(name = "revoked_at")
  public Instant revokedAt;

  @Column(name = "revoked_by_user_id")
  public UUID revokedByUserId;

  public AccessProfile accessProfile() {
    return AccessProfile.effective(storedProfile, previewOnly);
  }
}
