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

  /** Builds the view from a token row's stored columns. */
  public ServiceAccountView(
      UUID id,
      UUID tokenId,
      String name,
      AccessProfile storedProfile,
      boolean previewOnly,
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
    this(
        id,
        tokenId,
        name,
        AccessProfile.effective(storedProfile, previewOnly),
        stackScope,
        stackPatterns,
        orgName,
        orgDisplayName,
        createdAt,
        tokenExpiresAt,
        tokenLastUsedAt,
        tokenRevokedAt,
        accountDeactivatedAt,
        createdById,
        createdByName,
        createdByEmail,
        revokedById,
        revokedByName,
        revokedByEmail);
  }

  public StackScope scope() {
    return StackScope.of(stackScope, stackPatterns);
  }
}
