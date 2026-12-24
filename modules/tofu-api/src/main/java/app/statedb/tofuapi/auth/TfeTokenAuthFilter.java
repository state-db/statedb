package app.statedb.tofuapi.auth;

import app.statedb.persistence.auth.ApiTokenFinder;
import app.statedb.persistence.auth.ApiTokenHasher;
import app.statedb.persistence.auth.ApiTokenUsageRecorder;
import app.statedb.persistence.auth.AuthenticatedPrincipal;
import app.statedb.persistence.authz.CurrentPrincipal;
import app.statedb.tofuapi.JsonApi;
import io.smallrye.common.annotation.Blocking;
import jakarta.annotation.Priority;
import jakarta.inject.Inject;
import jakarta.ws.rs.Priorities;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerRequestFilter;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.ext.Provider;
import java.util.Optional;

/** Authenticates the Terraform API with the same state-db API tokens the Pulumi CLI uses. */
@Provider
@Priority(Priorities.AUTHENTICATION)
@Blocking
public class TfeTokenAuthFilter implements ContainerRequestFilter {

  public static final String API_PREFIX = "/tfe/api/v2/";

  private static final String SCHEME = "Bearer ";

  // go-tfe reads the API version from this unauthenticated ping before it has validated anything.
  private static final String PING = API_PREFIX + "ping";

  @Inject ApiTokenFinder tokenFinder;

  @Inject ApiTokenHasher tokenHasher;

  @Inject ApiTokenUsageRecorder usageRecorder;

  @Inject CurrentPrincipal currentPrincipal;

  @Override
  public void filter(ContainerRequestContext ctx) {
    String path = ctx.getUriInfo().getPath();
    path = path.startsWith("/") ? path : "/" + path;
    if (!path.startsWith(API_PREFIX) || path.equals(PING)) {
      return;
    }
    String header = ctx.getHeaderString(HttpHeaders.AUTHORIZATION);
    String raw =
        header != null && header.regionMatches(true, 0, SCHEME, 0, SCHEME.length())
            ? header.substring(SCHEME.length()).trim()
            : "";
    Optional<AuthenticatedPrincipal> principal =
        raw.isEmpty() ? Optional.empty() : tokenFinder.findValidByHash(tokenHasher.hash(raw));
    if (principal.isEmpty()) {
      ctx.abortWith(JsonApi.error(401, "unauthorized", null));
      return;
    }
    currentPrincipal.set(principal.get());
    usageRecorder.touch(principal.get().apiTokenId());
  }
}
