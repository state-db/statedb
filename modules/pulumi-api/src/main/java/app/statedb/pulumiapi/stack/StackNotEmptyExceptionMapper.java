package app.statedb.pulumiapi.stack;

import app.statedb.persistence.stack.StackNotEmptyException;
import app.statedb.persistence.stack.Workspace;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.ext.ExceptionMapper;
import jakarta.ws.rs.ext.Provider;
import java.util.Map;

@Provider
public class StackNotEmptyExceptionMapper implements ExceptionMapper<StackNotEmptyException> {

  // The CLI offers --force only for a 400 with exactly this message (isStackHasResourcesError).
  static final String STACK_HAS_RESOURCES = "Bad Request: Stack still contains resources.";

  @Override
  public Response toResponse(StackNotEmptyException e) {
    return Response.status(Response.Status.BAD_REQUEST)
        .type(MediaType.APPLICATION_JSON)
        .entity(Map.of("code", 400, "message", message(e), "detail", e.qualifiedName()))
        .build();
  }

  // Only a Pulumi stack gets the CLI's exact text; a deleted workspace is named a workspace.
  private static String message(StackNotEmptyException e) {
    return e.kind() == Workspace.Kind.tofu ? e.getMessage() : STACK_HAS_RESOURCES;
  }
}
