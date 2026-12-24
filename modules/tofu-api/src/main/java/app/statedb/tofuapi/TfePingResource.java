package app.statedb.tofuapi;

import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.core.Response;

/** go-tfe reads the API version header from this response before any other call. */
@Path("/tfe/api/v2/ping")
public class TfePingResource {

  @GET
  public Response ping() {
    return Response.noContent().build();
  }
}
