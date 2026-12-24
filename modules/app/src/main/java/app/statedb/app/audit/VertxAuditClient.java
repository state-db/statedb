package app.statedb.app.audit;

import app.statedb.persistence.audit.AuditClient;
import io.quarkus.arc.Arc;
import io.quarkus.vertx.http.runtime.CurrentVertxRequest;
import io.vertx.core.http.HttpHeaders;
import io.vertx.core.net.SocketAddress;
import io.vertx.ext.web.RoutingContext;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

/** Reads the client from the current Vert.x request, as forwarded-header handling resolved it. */
@ApplicationScoped
public class VertxAuditClient implements AuditClient {

  @Inject CurrentVertxRequest request;

  @Override
  public Info current() {
    if (!Arc.container().requestContext().isActive()) {
      return Info.NONE;
    }
    RoutingContext rc = request.getCurrent();
    if (rc == null) {
      return Info.NONE;
    }
    SocketAddress remote = rc.request().remoteAddress();
    return new Info(
        remote == null ? null : remote.hostAddress(),
        rc.request().getHeader(HttpHeaders.USER_AGENT));
  }
}
