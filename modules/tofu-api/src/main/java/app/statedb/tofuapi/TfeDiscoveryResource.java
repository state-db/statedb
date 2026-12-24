package app.statedb.tofuapi;

import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import java.util.Map;

/** Terraform remote service discovery. */
@Path("/.well-known/terraform.json")
public class TfeDiscoveryResource {

  @GET
  @Produces(MediaType.APPLICATION_JSON)
  public Map<String, String> discovery() {
    return Map.of(
        "tfe.v2", TfeRepresentations.API_PATH,
        "tfe.v2.1", TfeRepresentations.API_PATH,
        "tfe.v2.2", TfeRepresentations.API_PATH);
  }
}
