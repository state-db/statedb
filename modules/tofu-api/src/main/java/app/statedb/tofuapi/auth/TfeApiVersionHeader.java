package app.statedb.tofuapi.auth;

import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerResponseContext;
import jakarta.ws.rs.container.ContainerResponseFilter;
import jakarta.ws.rs.ext.Provider;

/** Advertises the HCP Terraform API version on every Terraform API response. */
@Provider
public class TfeApiVersionHeader implements ContainerResponseFilter {

  static final String API_VERSION = "2.6";

  @Override
  public void filter(ContainerRequestContext request, ContainerResponseContext response) {
    String path = request.getUriInfo().getPath();
    if (path.startsWith(TfeTokenAuthFilter.API_PREFIX)
        || path.startsWith(TfeTokenAuthFilter.API_PREFIX.substring(1))) {
      response.getHeaders().putSingle("TFP-API-Version", API_VERSION);
    }
  }
}
