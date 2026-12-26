package app.statedb.persistence.audit;

import app.statedb.persistence.auth.AuthenticatedPrincipal;
import app.statedb.persistence.bootstrap.BootstrapProvisioner;
import java.util.UUID;

/** Who acted: the user, the API token if any, and the credential kind. */
public record AuditActor(UUID userId, UUID tokenId, String credential) {

  public static final String BREAK_GLASS = "break_glass";

  public static final AuditActor NONE = new AuditActor(null, null, null);

  public static AuditActor of(AuthenticatedPrincipal principal) {
    if (principal == null) {
      return NONE;
    }
    // A break-glass sign-in opens a console session as the bootstrap administrator.
    if (principal.credential().kind() == AuthenticatedPrincipal.CredentialKind.console_session
        && BootstrapProvisioner.BOOTSTRAP_ISS.equals(principal.iss())) {
      return breakGlass(principal.userId());
    }
    return new AuditActor(
        principal.userId(), principal.apiTokenId(), principal.credential().kind().name());
  }

  /** A user acting through a token whose kind the caller does not have at hand. */
  public static AuditActor viaToken(UUID userId, UUID tokenId) {
    return new AuditActor(userId, tokenId, null);
  }

  public static AuditActor consoleSession(UUID userId) {
    return new AuditActor(
        userId, null, AuthenticatedPrincipal.CredentialKind.console_session.name());
  }

  /** A console session by the user with this issuer, which may be the break-glass administrator. */
  public static AuditActor consoleSession(UUID userId, String iss) {
    return BootstrapProvisioner.BOOTSTRAP_ISS.equals(iss)
        ? breakGlass(userId)
        : consoleSession(userId);
  }

  public static AuditActor breakGlass(UUID userId) {
    return new AuditActor(userId, null, BREAK_GLASS);
  }
}
