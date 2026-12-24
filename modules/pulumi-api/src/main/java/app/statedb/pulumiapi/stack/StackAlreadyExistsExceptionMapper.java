package app.statedb.pulumiapi.stack;

import app.statedb.persistence.stack.StackAlreadyExistsException;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.ext.ExceptionMapper;
import jakarta.ws.rs.ext.Provider;
import java.util.Map;

@Provider
public class StackAlreadyExistsExceptionMapper
    implements ExceptionMapper<StackAlreadyExistsException> {

  @Override
  public Response toResponse(StackAlreadyExistsException e) {
    return Response.status(Response.Status.CONFLICT)
        .type(MediaType.APPLICATION_JSON)
        .entity(Map.of("code", 409, "message", e.getMessage(), "detail", e.qualifiedName()))
        .build();
  }
}
