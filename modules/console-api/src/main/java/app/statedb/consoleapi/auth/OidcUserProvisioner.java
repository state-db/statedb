package app.statedb.consoleapi.auth;

import app.statedb.persistence.audit.AuditAction;
import app.statedb.persistence.audit.AuditActor;
import app.statedb.persistence.audit.AuditClient;
import app.statedb.persistence.audit.AuditDetail;
import app.statedb.persistence.audit.AuditEvent;
import app.statedb.persistence.audit.AuditLog;
import app.statedb.persistence.audit.AuditTarget;
import app.statedb.persistence.identity.UserUpserter;
import io.quarkus.arc.Unremovable;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.oidc.AuthenticationCompletionAction;
import io.quarkus.security.AuthenticationCompletionException;
import io.smallrye.mutiny.Uni;
import io.vertx.core.http.HttpHeaders;
import io.vertx.core.net.SocketAddress;
import io.vertx.ext.web.RoutingContext;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.util.UUID;
import org.eclipse.microprofile.jwt.JsonWebToken;

/** Persists the console user once, within the OIDC code-flow completion, and records sign-in. */
@ApplicationScoped
@Unremovable
public class OidcUserProvisioner implements AuthenticationCompletionAction {

  // Set by quarkus-oidc on the identity; ProviderTenantConfigResolver names tenants by provider.
  private static final String TENANT_ID_ATTRIBUTE = "tenant-id";

  @Inject UserUpserter userUpserter;
  @Inject AuditLog audit;

  @Override
  public Uni<Void> action(AuthenticationCompletionContext context) {
    if (!(context.identity().getPrincipal() instanceof JsonWebToken jwt)
        || jwt.getIssuer() == null
        || jwt.getSubject() == null) {
      return Uni.createFrom()
          .failure(new AuthenticationCompletionException("OIDC identity is missing iss or sub"));
    }
    AuditClient.Info client = client(context.routingContext());
    Object provider = context.identity().getAttribute(TENANT_ID_ATTRIBUTE);

    return context
        .requestContext()
        .runBlocking(
            () -> {
              // One transaction: a sign-in that fails to record leaves last_login_at untouched.
              QuarkusTransaction.requiringNew()
                  .run(
                      () -> {
                        UUID userId =
                            userUpserter.upsertOnLogin(
                                jwt.getIssuer(),
                                jwt.getSubject(),
                                jwt.getClaim("email"),
                                jwt.getClaim("name"));
                        audit.record(
                            AuditActor.consoleSession(userId),
                            AuditAction.LOGIN,
                            AuditEvent.Outcome.succeeded,
                            AuditTarget.site(),
                            AuditDetail.of("provider", provider),
                            client);
                      });
              return context.identity();
            })
        .replaceWithVoid();
  }

  private static AuditClient.Info client(RoutingContext routing) {
    if (routing == null) {
      return AuditClient.Info.NONE;
    }
    SocketAddress remote = routing.request().remoteAddress();
    return new AuditClient.Info(
        remote == null ? null : remote.hostAddress(),
        routing.request().getHeader(HttpHeaders.USER_AGENT));
  }
}
