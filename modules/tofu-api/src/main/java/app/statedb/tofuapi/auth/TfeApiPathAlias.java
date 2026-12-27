package app.statedb.tofuapi.auth;

import jakarta.annotation.Priority;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerRequestFilter;
import jakarta.ws.rs.container.PreMatching;
import jakarta.ws.rs.ext.Provider;
import java.net.URI;

/** Serves the Terraform API at {@code /api/v2/} as well. */
@Provider
@PreMatching
@Priority(1)
public class TfeApiPathAlias implements ContainerRequestFilter {

  static final String ALIAS = "/api/v2/";

  @Override
  public void filter(ContainerRequestContext ctx) {
    URI uri = ctx.getUriInfo().getRequestUri();
    String path = uri.getRawPath();
    if (path == null || !path.startsWith(ALIAS)) {
      return;
    }
    String query = uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery();
    ctx.setRequestUri(
        URI.create(uri.getScheme() + "://" + uri.getRawAuthority() + "/tfe" + path + query));
  }
}
