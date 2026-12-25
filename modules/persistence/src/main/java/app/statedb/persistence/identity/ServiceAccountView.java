package app.statedb.persistence.identity;

import app.statedb.persistence.auth.ApiToken.AccessProfile;
import app.statedb.persistence.auth.StackScope;
import java.time.Instant;
import java.util.UUID;

/** One org service account with credential lifecycle and human audit attribution. */
public record ServiceAccountView(
    UUID id,
    UUID tokenId,
    String name,
    AccessProfile accessProfile,
    StackScope.Mode stackScope,
    String stackPatterns,
    String orgName,
    String orgDisplayName,
    Instant createdAt,
    Instant tokenExpiresAt,
    Instant tokenLastUsedAt,
    Instant tokenRevokedAt,
    Instant accountDeactivatedAt,
    UUID createdById,
    String createdByName,
    String createdByEmail,
    UUID revokedById,
    String revokedByName,
    String revokedByEmail) {

  public StackScope scope() {
    return StackScope.of(stackScope, stackPatterns);
  }
}
