package app.statedb.consoleapi.connection;

import app.statedb.consoleapi.auth.SessionPrincipal;
import app.statedb.persistence.vcs.VcsPublicUrl;
import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;

/**
 * The public URL the console shows in CLI setup commands. Null when unset; the console then uses
 * the address the browser reached it on.
 */
@Path("/api/cli-connection")
@SessionPrincipal
public class CliConnectionResource {

  @Inject VcsPublicUrl publicUrl;

  @GET
  @Produces(MediaType.APPLICATION_JSON)
  public CliConnection get() {
    return new CliConnection(publicUrl.enabled() ? publicUrl.base().toString() : null);
  }

  public record CliConnection(String publicBaseUrl) {}
}
