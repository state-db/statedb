package app.statedb.consoleapi.auth;

import app.statedb.persistence.audit.AuditAction;
import app.statedb.persistence.audit.AuditActor;
import app.statedb.persistence.audit.AuditClient;
import app.statedb.persistence.audit.AuditEvent;
import app.statedb.persistence.audit.AuditLog;
import app.statedb.persistence.audit.AuditTarget;
import io.quarkus.security.AuthenticationFailedException;
import io.quarkus.security.identity.AuthenticationRequestContext;
import io.quarkus.security.identity.IdentityProvider;
import io.quarkus.security.identity.SecurityIdentity;
import io.quarkus.security.identity.request.UsernamePasswordAuthenticationRequest;
import io.quarkus.security.runtime.QuarkusSecurityIdentity;
import io.quarkus.vertx.http.runtime.security.HttpSecurityUtils;
import io.smallrye.mutiny.Uni;
import io.vertx.core.http.HttpHeaders;
import io.vertx.core.net.SocketAddress;
import io.vertx.ext.web.RoutingContext;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.util.UUID;

/**
 * Login-time half of break-glass: verifies the form POST to {@code /api/auth/local} against {@link
 * LocalGlass} policy. Every failure mode — gate closed, non-loopback source, wrong password — is
 * the same {@link AuthenticationFailedException}, which the location-less form mechanism turns into
 * a bare 401. The submitted username is ignored; a successful login is always the bootstrap admin.
 */
@ApplicationScoped
public class LocalGlassIdentityProvider
    implements IdentityProvider<UsernamePasswordAuthenticationRequest> {

  @Inject LocalGlass glass;
  @Inject AuditLog audit;

  @Override
  public Class<UsernamePasswordAuthenticationRequest> getRequestType() {
    return UsernamePasswordAuthenticationRequest.class;
  }

  @Override
  public Uni<SecurityIdentity> authenticate(
      UsernamePasswordAuthenticationRequest request, AuthenticationRequestContext context) {
    RoutingContext routing = HttpSecurityUtils.getRoutingContextAttribute(request);
    SocketAddress remote = routing == null ? null : routing.request().remoteAddress();
    AuditClient.Info client =
        new AuditClient.Info(
            remote == null ? null : remote.hostAddress(),
            routing == null ? null : routing.request().getHeader(HttpHeaders.USER_AGENT));
    return context.runBlocking(
        () -> {
          if (!glass.originAllowed(remote) || !glass.active()) {
            throw new AuthenticationFailedException("break-glass login is not available");
          }
          if (!glass.verify(request.getPassword().getPassword())) {
            audit.recordAttempt(
                AuditActor.breakGlass(null),
                AuditAction.BREAK_GLASS_LOGIN,
                AuditEvent.Outcome.denied,
                AuditTarget.site(),
                null,
                client);
            throw new AuthenticationFailedException("wrong break-glass password");
          }
          UUID adminId = glass.ensureAdminUser();
          audit.recordAttempt(
              AuditActor.breakGlass(adminId),
              AuditAction.BREAK_GLASS_LOGIN,
              AuditEvent.Outcome.succeeded,
              AuditTarget.site(),
              null,
              client);
          return QuarkusSecurityIdentity.builder()
              .setPrincipal(LocalGlassPrincipal.INSTANCE)
              .build();
        });
  }
}
