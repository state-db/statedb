package app.statedb.app.identity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import app.statedb.app.DatabaseTest;
import app.statedb.persistence.auth.ApiToken;
import app.statedb.persistence.auth.ApiTokenHasher;
import app.statedb.persistence.identity.OrgMember;
import app.statedb.persistence.identity.Organization;
import app.statedb.persistence.identity.User;
import io.quarkus.hibernate.orm.panache.Panache;
import io.quarkus.test.TestTransaction;
import io.quarkus.test.junit.QuarkusTest;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

/**
 * Schema-contract tests for the identity tables. These pin the promises that callers above this
 * layer (TokenAuthFilter, Cedar entity loaders, admin handlers) rely on. They map to the design doc
 * — see {@code design/db-schema.md} §Correctness invariants — and exist to fail loudly if a future
 * migration weakens an FK / UNIQUE / CHECK / CASCADE that the rest of the codebase assumes.
 *
 * <p>Each negative case is a separate {@code @Test} because a constraint violation marks the JTA
 * transaction rollback-only; further DB work in the same method would fail for unrelated reasons.
 */
@QuarkusTest
class IdentityConstraintsTest extends DatabaseTest {

  // -----------------------------------------------------------------------------------------
  // Foreign keys
  // -----------------------------------------------------------------------------------------

  @Test
  @TestTransaction
  void apiTokenRequiresExistingOrg() {
    User user = newUser();
    user.persistAndFlush();

    // service_account is the kind that carries an org_id (oidc tokens are account-scoped); use it
    // so the org foreign key is the constraint under test, not the org-scope CHECK.
    ApiToken token = new ApiToken();
    token.tokenHash = "sha256:" + "a".repeat(64);
    token.userId = user.id;
    token.orgId = UUID.randomUUID();
    token.kind = ApiToken.Kind.service_account;
    token.expiresAt = futureExpiry();

    assertThrows(Exception.class, token::persistAndFlush);
  }

  @Test
  @TestTransaction
  void apiTokenRequiresExistingUser() {
    Organization org = newOrg("acme-fk-user");
    org.persistAndFlush();

    ApiToken token = new ApiToken();
    token.tokenHash = "sha256:" + "b".repeat(64);
    token.userId = UUID.randomUUID();
    token.orgId = org.id;
    token.kind = ApiToken.Kind.service_account;
    token.expiresAt = futureExpiry();

    assertThrows(Exception.class, token::persistAndFlush);
  }

  @Test
  @TestTransaction
  void orgMemberRequiresExistingOrgAndUser() {
    OrgMember member = new OrgMember();
    member.orgId = UUID.randomUUID();
    member.userId = UUID.randomUUID();
    member.role = OrgMember.Role.owner;

    assertThrows(Exception.class, member::persistAndFlush);
  }

  // -----------------------------------------------------------------------------------------
  // Uniqueness
  // -----------------------------------------------------------------------------------------

  @Test
  @TestTransaction
  void usersIssSubIsUnique() {
    User a = newUser();
    a.persistAndFlush();

    User dup = new User();
    dup.iss = a.iss;
    dup.sub = a.sub;
    dup.email = "different@example.com";

    assertThrows(Exception.class, dup::persistAndFlush);
  }

  @Test
  @TestTransaction
  void apiTokenHashIsUnique() {
    Organization org = newOrg("acme-tok-uniq");
    org.persistAndFlush();
    User user = newUser();
    user.persistAndFlush();

    String sharedHash = "sha256:" + "c".repeat(64);
    ApiToken first = new ApiToken();
    first.tokenHash = sharedHash;
    first.userId = user.id;
    first.orgId = org.id;
    first.kind = ApiToken.Kind.service_account;
    first.expiresAt = futureExpiry();
    first.persistAndFlush();

    ApiToken collision = new ApiToken();
    collision.tokenHash = sharedHash;
    collision.userId = user.id;
    collision.orgId = org.id;
    collision.kind = ApiToken.Kind.service_account;
    collision.expiresAt = futureExpiry();

    assertThrows(Exception.class, collision::persistAndFlush);
  }

  // -----------------------------------------------------------------------------------------
  // CHECK constraints
  //
  // Java's enum types make it impossible for application code to write an unknown value, so
  // these tests bypass the entity layer and INSERT raw SQL — the goal is to verify the DB-side
  // CHECK is still in place after a future migration, not that the Java mapping forbids it.
  // -----------------------------------------------------------------------------------------

  @Test
  @TestTransaction
  void apiTokenKindIsConstrainedToKnownValues() {
    Organization org = newOrg("acme-kind-check");
    org.persistAndFlush();
    User user = newUser();
    user.persistAndFlush();

    assertThrows(
        Exception.class,
        () ->
            Panache.getEntityManager()
                .createNativeQuery(
                    "INSERT INTO api_tokens (id, token_hash, user_id, org_id, kind)"
                        + " VALUES (?, ?, ?, ?, 'wildcat')")
                .setParameter(1, UUID.randomUUID())
                .setParameter(2, "sha256:" + "d".repeat(64))
                .setParameter(3, user.id)
                .setParameter(4, org.id)
                .executeUpdate());
  }

  @Test
  @TestTransaction
  void oidcTokenMustNotCarryAnOrg() {
    User user = newUser();
    user.persistAndFlush();

    // Account-scoped: an oidc token with an org_id violates api_tokens_org_scope.
    ApiToken token = new ApiToken();
    token.tokenHash = "sha256:" + "h".repeat(64);
    token.userId = user.id;
    token.orgId = UUID.randomUUID();
    token.kind = ApiToken.Kind.oidc;
    token.expiresAt = futureExpiry();

    assertThrows(Exception.class, token::persistAndFlush);
  }

  @Test
  @TestTransaction
  void serviceAccountTokenMustCarryAnOrg() {
    User user = newUser();
    user.persistAndFlush();

    // Org-scoped: a service_account token without an org_id violates api_tokens_org_scope.
    ApiToken token = new ApiToken();
    token.tokenHash = "sha256:" + "i".repeat(64);
    token.userId = user.id;
    token.orgId = null;
    token.kind = ApiToken.Kind.service_account;
    token.expiresAt = futureExpiry();

    assertThrows(Exception.class, token::persistAndFlush);
  }

  @Test
  @TestTransaction
  void oidcTokenCannotCarryServiceAccountAccessProfile() {
    User user = newUser();
    user.persistAndFlush();

    ApiToken token = new ApiToken();
    token.tokenHash = "sha256:" + "p".repeat(64);
    token.userId = user.id;
    token.kind = ApiToken.Kind.oidc;
    token.storedProfile = ApiToken.AccessProfile.stack_lifecycle;
    token.expiresAt = futureExpiry();

    assertThrows(Exception.class, token::persistAndFlush);
  }

  // Release 0.2.0 authenticates by bare hash and ignores restrictions, so a restricted token must
  // never be stored under the bare form 0.2.0 matches, nor in a profile it cannot read.
  private static final String BARE = "sha256:" + "k".repeat(64);
  private static final String PREFIXED = ApiTokenHasher.RESTRICTED_PREFIX + BARE;

  @Test
  @TestTransaction
  void restrictedTokensAreStoredUnderThePrefixedHashOnly() {
    Organization org = newOrg("acme-restricted-ok");
    org.persistAndFlush();
    User user = newUser();
    user.persistAndFlush();

    insertServiceToken(org.id, user.id, PREFIXED + "1", "deploy", true, "all", null);
    insertServiceToken(org.id, user.id, PREFIXED + "2", "deploy", false, "only", "dev");
    insertServiceToken(org.id, user.id, PREFIXED + "3", "stack_lifecycle", false, "except", "prod");
    insertServiceToken(org.id, user.id, BARE + "4", "deploy", false, "all", null);
  }

  @Test
  @TestTransaction
  void previewOnlyTokenWithABareHashIsRejected() {
    Organization org = newOrg("acme-preview-bare");
    org.persistAndFlush();
    User user = newUser();
    user.persistAndFlush();

    assertRefusedBy(
        "api_tokens_restricted_hash_check",
        () -> insertServiceToken(org.id, user.id, BARE, "deploy", true, "all", null));
  }

  @Test
  @TestTransaction
  void stackLimitedTokenWithABareHashIsRejected() {
    Organization org = newOrg("acme-scoped-bare");
    org.persistAndFlush();
    User user = newUser();
    user.persistAndFlush();

    assertRefusedBy(
        "api_tokens_restricted_hash_check",
        () -> insertServiceToken(org.id, user.id, BARE, "deploy", false, "only", "dev"));
  }

  @Test
  @TestTransaction
  void unrestrictedTokenWithAPrefixedHashIsRejected() {
    Organization org = newOrg("acme-prefixed-plain");
    org.persistAndFlush();
    User user = newUser();
    user.persistAndFlush();

    assertRefusedBy(
        "api_tokens_restricted_hash_check",
        () -> insertServiceToken(org.id, user.id, PREFIXED, "deploy", false, "all", null));
  }

  @Test
  @TestTransaction
  void previewIsNotAStoredAccessProfile() {
    Organization org = newOrg("acme-preview-profile");
    org.persistAndFlush();
    User user = newUser();
    user.persistAndFlush();

    assertRefusedBy(
        "api_tokens_access_profile_check",
        () -> insertServiceToken(org.id, user.id, PREFIXED, "preview", true, "all", null));
  }

  @Test
  @TestTransaction
  void oidcTokenCannotBePreviewOnly() {
    User user = newUser();
    user.persistAndFlush();

    assertRefusedBy(
        "api_tokens_preview_only_check",
        () ->
            Panache.getEntityManager()
                .createNativeQuery(
                    "INSERT INTO api_tokens (id, token_hash, user_id, kind, preview_only, expires_at)"
                        + " VALUES (?, ?, ?, 'oidc', true, now() + interval '1 hour')")
                .setParameter(1, UUID.randomUUID())
                .setParameter(2, PREFIXED)
                .setParameter(3, user.id)
                .executeUpdate());
  }

  @Test
  @TestTransaction
  void orgMemberRoleIsConstrainedToKnownValues() {
    Organization org = newOrg("acme-role-check");
    org.persistAndFlush();
    User user = newUser();
    user.persistAndFlush();

    assertThrows(
        Exception.class,
        () ->
            Panache.getEntityManager()
                .createNativeQuery(
                    "INSERT INTO org_members (org_id, user_id, role) VALUES (?, ?, 'emperor')")
                .setParameter(1, org.id)
                .setParameter(2, user.id)
                .executeUpdate());
  }

  @Test
  @TestTransaction
  void apiTokenRequiresExpiry() {
    Organization org = newOrg("acme-token-expiry");
    org.persistAndFlush();
    User user = newUser();
    user.persistAndFlush();

    ApiToken token = new ApiToken();
    token.tokenHash = "sha256:" + "j".repeat(64);
    token.userId = user.id;
    token.orgId = org.id;
    token.kind = ApiToken.Kind.service_account;

    assertThrows(Exception.class, token::persistAndFlush);
  }

  // -----------------------------------------------------------------------------------------
  // Cascade behaviour
  // -----------------------------------------------------------------------------------------

  @Test
  @TestTransaction
  void deletingOrgCascadesToTokensAndMembersButLeavesUsers() {
    Organization org = newOrg("acme-cascade-org");
    org.persistAndFlush();
    User user = newUser();
    user.persistAndFlush();
    persistMembership(org.id, user.id, OrgMember.Role.owner);
    persistToken(org.id, user.id, "e");

    Organization.deleteById(org.id);
    Organization.flush();

    assertEquals(0, ApiToken.count("orgId", org.id), "tokens should cascade with the org");
    assertEquals(
        0, OrgMember.count("orgId", org.id), "membership rows should cascade with the org");
    assertEquals(1, User.count("id", user.id), "user must outlive the org they were a member of");
  }

  @Test
  @TestTransaction
  void deletingUserCascadesToTokensAndMembersButLeavesOrg() {
    Organization org = newOrg("acme-cascade-user");
    org.persistAndFlush();
    User user = newUser();
    user.persistAndFlush();
    persistMembership(org.id, user.id, OrgMember.Role.owner);
    persistToken(org.id, user.id, "f");

    User.deleteById(user.id);
    User.flush();

    assertEquals(0, ApiToken.count("userId", user.id), "tokens should cascade with the user");
    assertEquals(
        0, OrgMember.count("userId", user.id), "membership rows should cascade with the user");
    assertEquals(1, Organization.count("id", org.id), "org must outlive a deleted user");
  }

  /**
   * Per {@code design/db-schema.md} §Identity and access: removing a user from an org must
   * invalidate their tokens for that org "without deleting the row." The token row stays;
   * authorization code is responsible for re-checking {@code org_members} on every request. This
   * test guards against someone "helpfully" adding {@code ON DELETE CASCADE} from {@code
   * org_members} → {@code api_tokens} in a future migration, which would break the design.
   */
  @Test
  @TestTransaction
  void removingMembershipDoesNotDeleteTokens() {
    Organization org = newOrg("acme-membership-only");
    org.persistAndFlush();
    User user = newUser();
    user.persistAndFlush();
    persistMembership(org.id, user.id, OrgMember.Role.member);
    UUID tokenId = persistToken(org.id, user.id, "g");

    long deleted = OrgMember.delete("orgId = ?1 and userId = ?2", org.id, user.id);
    assertEquals(1, deleted);
    OrgMember.flush();

    assertEquals(1, ApiToken.count("id", tokenId), "token row must survive membership removal");
  }

  // -----------------------------------------------------------------------------------------
  // Helpers
  // -----------------------------------------------------------------------------------------

  private static Organization newOrg(String name) {
    Organization org = new Organization();
    org.name = name;
    org.displayName = name;
    return org;
  }

  private static User newUser() {
    User u = new User();
    u.iss = "https://accounts.google.com";
    u.sub = "test-" + UUID.randomUUID();
    u.email = "test@example.com";
    return u;
  }

  private static void persistMembership(UUID orgId, UUID userId, OrgMember.Role role) {
    OrgMember m = new OrgMember();
    m.orgId = orgId;
    m.userId = userId;
    m.role = role;
    m.persistAndFlush();
  }

  // Org-scoped service_account token: the kind that carries an org_id, so it exercises the
  // api_tokens.org_id foreign-key cascade these tests assert on.
  private static UUID persistToken(UUID orgId, UUID userId, String hashSeed) {
    ApiToken t = new ApiToken();
    t.tokenHash = "sha256:" + hashSeed.repeat(64);
    t.userId = userId;
    t.orgId = orgId;
    t.kind = ApiToken.Kind.service_account;
    t.expiresAt = futureExpiry();
    t.persistAndFlush();
    assertNotNull(t.id);
    return t.id;
  }

  private static void assertRefusedBy(String constraint, Executable insert) {
    Throwable thrown = assertThrows(Exception.class, insert);
    for (Throwable t = thrown; t != null; t = t.getCause()) {
      if (t.getMessage() != null && t.getMessage().contains("\"" + constraint + "\"")) {
        return;
      }
    }
    throw new AssertionError("expected " + constraint + " to refuse the row, got " + thrown);
  }

  private static void insertServiceToken(
      UUID orgId,
      UUID userId,
      String hash,
      String profile,
      boolean previewOnly,
      String scope,
      String patterns) {
    Panache.getEntityManager()
        .createNativeQuery(
            "INSERT INTO api_tokens (id, token_hash, user_id, org_id, kind, access_profile,"
                + " preview_only, stack_scope, stack_patterns, expires_at)"
                + " VALUES (?, ?, ?, ?, 'service_account', ?, ?, ?, ?, now() + interval '1 hour')")
        .setParameter(1, UUID.randomUUID())
        .setParameter(2, hash)
        .setParameter(3, userId)
        .setParameter(4, orgId)
        .setParameter(5, profile)
        .setParameter(6, previewOnly)
        .setParameter(7, scope)
        .setParameter(8, patterns)
        .executeUpdate();
  }

  private static Instant futureExpiry() {
    return Instant.now().plusSeconds(60 * 60);
  }
}
