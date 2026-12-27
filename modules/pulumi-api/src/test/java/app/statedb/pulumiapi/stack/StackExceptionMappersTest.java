package app.statedb.pulumiapi.stack;

import static org.junit.jupiter.api.Assertions.assertEquals;

import app.statedb.persistence.stack.StackAlreadyExistsException;
import app.statedb.persistence.stack.StackNotEmptyException;
import app.statedb.persistence.stack.StackNotFoundException;
import app.statedb.persistence.stack.Workspace;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Pins the stack-error body {@code {code, message, detail}}; the CLI reads status from code. */
class StackExceptionMappersTest {

  private static final String ORG = "acme";
  private static final String PROJECT = "infra";
  private static final String STACK = "dev";
  private static final String QUALIFIED = ORG + "/" + PROJECT + "/" + STACK;

  @Test
  void notFoundMapperReturns404WithMessageAndDetail() {
    Response response =
        new StackNotFoundExceptionMapper()
            .toResponse(new StackNotFoundException(ORG, PROJECT, STACK));
    assertEnvelope(response, Response.Status.NOT_FOUND, "stack not found");
  }

  @Test
  void alreadyExistsMapperReturns409WithMessageAndDetail() {
    Response response =
        new StackAlreadyExistsExceptionMapper()
            .toResponse(new StackAlreadyExistsException(ORG, PROJECT, STACK));
    assertEnvelope(response, Response.Status.CONFLICT, "stack already exists");
  }

  @Test
  void notEmptyMapperReturnsTheBadRequestTheCliRecognizes() {
    Response response =
        new StackNotEmptyExceptionMapper()
            .toResponse(new StackNotEmptyException(ORG, PROJECT, STACK, Workspace.Kind.pulumi));
    assertEnvelope(
        response, Response.Status.BAD_REQUEST, "Bad Request: Stack still contains resources.");
  }

  @Test
  void notEmptyMapperNamesATerraformWorkspaceAWorkspace() {
    Response response =
        new StackNotEmptyExceptionMapper()
            .toResponse(new StackNotEmptyException(ORG, PROJECT, STACK, Workspace.Kind.tofu));
    assertEnvelope(response, Response.Status.BAD_REQUEST, "workspace is not empty");
  }

  private static void assertEnvelope(Response response, Response.Status status, String message) {
    assertEquals(status.getStatusCode(), response.getStatus());
    assertEquals(MediaType.APPLICATION_JSON_TYPE, response.getMediaType());
    assertEquals(
        Map.of("code", status.getStatusCode(), "message", message, "detail", QUALIFIED),
        response.getEntity());
  }
}
