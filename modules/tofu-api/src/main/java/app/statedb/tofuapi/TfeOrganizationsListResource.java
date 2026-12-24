package app.statedb.tofuapi;

import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

/** Organizations are created in the state-db console, not through the API. */
@Path("/tfe/api/v2/organizations")
public class TfeOrganizationsListResource {

  @POST
  @Consumes(MediaType.WILDCARD)
  public Response create() {
    throw JsonApi.failure(
        422, "not supported by state-db", "organizations are created in the state-db console");
  }
}
