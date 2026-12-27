package app.statedb.tofuapi;

import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.PATCH;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

/** Top-level HCP Terraform routes for remote runs, variables, and VCS that state-db refuses. */
@Path("/tfe/api/v2/{feature: " + TfeUnsupportedResource.UNSUPPORTED + "}" + "{rest: (/.*)?}")
public class TfeUnsupportedResource {

  static final String UNSUPPORTED =
      "agent-pools|agents|applies|configuration-versions|notification-configurations"
          + "|oauth-clients|oauth-tokens|plans|policy-checks|policy-sets|run-triggers|runs|ssh-keys"
          + "|tasks|team-projects|team-workspaces|teams|varsets|vars";

  @GET
  public Response read(@PathParam("feature") String feature) {
    throw JsonApi.unsupported(feature);
  }

  @POST
  @Consumes(MediaType.WILDCARD)
  public Response create(@PathParam("feature") String feature) {
    throw JsonApi.unsupported(feature);
  }

  @PATCH
  @Consumes(MediaType.WILDCARD)
  public Response update(@PathParam("feature") String feature) {
    throw JsonApi.unsupported(feature);
  }

  @DELETE
  public Response delete(@PathParam("feature") String feature) {
    throw JsonApi.unsupported(feature);
  }
}
