package app.statedb.tofuapi;

import app.statedb.persistence.tofu.TofuStateRejectedException;
import app.statedb.persistence.tofu.TofuStateUploads;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.util.UUID;

/** Receives the raw state the CLI announced with a state-version create. */
@Path("/tfe/uploads/{uploadId}/{token}")
public class TfeUploadsResource {

  @Inject TofuStateUploads uploads;

  @PUT
  @Path("state")
  @Consumes(MediaType.WILDCARD)
  public Response state(
      @PathParam("uploadId") String uploadId, @PathParam("token") String token, byte[] state) {
    try {
      uploads
          .receiveState(parse(uploadId), token, state == null ? new byte[0] : state)
          .orElseThrow(NotFoundException::new);
    } catch (TofuStateRejectedException e) {
      throw TfeWorkspacesResource.rejected(e);
    }
    return Response.ok().build();
  }

  @PUT
  @Path("json")
  @Consumes(MediaType.WILDCARD)
  public Response json(
      @PathParam("uploadId") String uploadId, @PathParam("token") String token, byte[] json) {
    if (!uploads.receiveJsonState(parse(uploadId), token, json)) {
      throw new NotFoundException();
    }
    return Response.ok().build();
  }

  private static UUID parse(String id) {
    try {
      return UUID.fromString(id);
    } catch (IllegalArgumentException e) {
      throw new NotFoundException();
    }
  }
}
