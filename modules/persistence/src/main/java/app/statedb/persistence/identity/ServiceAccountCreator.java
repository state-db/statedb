package app.statedb.persistence.identity;

import app.statedb.persistence.RequestValidationException;
import app.statedb.persistence.audit.AuditAction;
import app.statedb.persistence.audit.AuditDetail;
import app.statedb.persistence.audit.AuditLog;
import app.statedb.persistence.audit.AuditTarget;
import app.statedb.persistence.auth.ApiToken;
import app.statedb.persistence.auth.ApiToken.AccessProfile;
import app.statedb.persistence.auth.ApiTokenHasher;
import app.statedb.persistence.auth.RawApiTokens;
import app.statedb.persistence.auth.StackScope;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Set;
import java.util.UUID;

/**
 * Mints a CI machine identity in one transaction: a machine {@code users} row (reserved issuer
 * {@code local:service}, random subject), an {@code org_members} row with the {@code service} role,
 * and an org-pinned {@code kind=service_account} token.
 *
 * <p>The account is a first-class identity, not a pointer at the human who minted it — the human
 * leaving the org does not break CI. What the token can do is fixed by the service role's own grant
 * set ({@code policies/service.cedar}) and its access profile; the credential's {@code single_org}
 * scope pins it to this org and its stack scope to the stacks it reaches, and the membership join
 * in {@code ApiTokenFinder} means deleting the account (or just its membership) stops the token
 * from even authenticating.
 */
@ApplicationScoped
public class ServiceAccountCreator {

  /** Reserved issuer namespace for machine identities; no OIDC provider can collide with it. */
  public static final String SERVICE_ISS = "local:service";

  static final Set<Integer> ALLOWED_TTLS = Set.of(30, 90, 365);

  @Inject ApiTokenHasher hasher;
  @Inject AuditLog audit;

  /** The raw token to display once, plus the account it belongs to. */
  public record MintedServiceAccount(
      UUID accountId,
      String name,
      String rawToken,
      Instant expiresAt,
      AccessProfile accessProfile,
      StackScope stackScope) {}

  /**
   * @param expiresInDays mandatory token lifetime, restricted to the console's supported choices
   * @param createdByUserId human console actor who minted the credential
   * @throws RequestValidationException (400) on a blank name or unsupported lifetime
   */
  @Transactional
  public MintedServiceAccount create(
      UUID orgId, String name, Integer expiresInDays, UUID createdByUserId) {
    return create(orgId, name, expiresInDays, AccessProfile.deploy, createdByUserId);
  }

  @Transactional
  public MintedServiceAccount create(
      UUID orgId,
      String name,
      Integer expiresInDays,
      AccessProfile accessProfile,
      UUID createdByUserId) {
    return create(orgId, name, expiresInDays, accessProfile, StackScope.ALL, createdByUserId);
  }

  @Transactional
  public MintedServiceAccount create(
      UUID orgId,
      String name,
      Integer expiresInDays,
      AccessProfile accessProfile,
      StackScope stackScope,
      UUID createdByUserId) {
    if (name == null || name.isBlank() || name.strip().length() > 200) {
      throw new RequestValidationException("service account name must be 1-200 characters");
    }
    if (expiresInDays == null || !ALLOWED_TTLS.contains(expiresInDays)) {
      throw new RequestValidationException("expiresInDays must be one of 30, 90, or 365");
    }
    if (accessProfile == null) {
      accessProfile = AccessProfile.deploy;
    }
    if (stackScope == null) {
      stackScope = StackScope.ALL;
    }

    User account = new User();
    account.iss = SERVICE_ISS;
    account.sub = UUID.randomUUID().toString();
    account.displayName = name.strip();
    account.persist();

    OrgMember membership = new OrgMember();
    membership.orgId = orgId;
    membership.userId = account.id;
    membership.role = OrgMember.Role.service;
    membership.persist();

    String rawToken = RawApiTokens.generate();
    Instant expiresAt = Instant.now().plus(expiresInDays, ChronoUnit.DAYS);

    ApiToken token = new ApiToken();
    token.tokenHash = hasher.storedHash(rawToken, accessProfile, stackScope);
    token.description = name.strip();
    token.userId = account.id;
    token.orgId = orgId; // single_org credential scope: worth nothing outside this org
    token.kind = ApiToken.Kind.service_account;
    token.storedProfile = accessProfile.stored();
    token.previewOnly = accessProfile == AccessProfile.preview;
    token.stackScope = stackScope.mode();
    token.stackPatterns = stackScope.stored();
    token.expiresAt = expiresAt;
    token.createdByUserId = createdByUserId;
    token.persistAndFlush();
    audit.record(
        AuditAction.TOKEN_CREATE,
        AuditTarget.token(orgId, token.id, account.displayName),
        AuditDetail.of(
            "serviceAccountId",
            account.id,
            "accessProfile",
            accessProfile.name(),
            "stackScope",
            stackScope.mode().name(),
            "stackPatterns",
            stackScope.stored(),
            "expiresInDays",
            expiresInDays,
            "expiresAt",
            expiresAt));

    return new MintedServiceAccount(
        account.id, account.displayName, rawToken, expiresAt, accessProfile, stackScope);
  }
}
