package app.statedb.pulumiapi.stack;

import app.statedb.persistence.RequestValidationException;
import app.statedb.persistence.authz.AuthorizationDeniedException;
import app.statedb.persistence.authz.Authorize;
import app.statedb.persistence.authz.AuthorizedResource;
import app.statedb.persistence.authz.CurrentPrincipal;
import app.statedb.persistence.authz.OrgEntityLoader;
import app.statedb.persistence.identity.Organization;
import app.statedb.persistence.stack.StackCreator;
import app.statedb.pulumiapi.wire.StackDto;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import java.util.Map;

@Path("/pulumi/api/stacks/{org}/{project}")
public class StacksResource {

  @Inject StackCreator stackCreator;

  @Inject AuthorizedResource authorized;

  @Inject CurrentPrincipal currentPrincipal;

  @POST
  @Authorize(action = "stack:Create", loader = OrgEntityLoader.class)
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  public StackDto create(
      @PathParam("org") String org, @PathParam("project") String project, CreateStackRequest body) {
    if (body == null || body.stackName == null || body.stackName.isBlank()) {
      throw new RequestValidationException("stackName is required");
    }

    // Refuse before the name check, so a stack hidden from the token is not revealed as taken.
    if (!currentPrincipal.get().reaches(project, body.stackName)) {
      throw new AuthorizationDeniedException("stack:Create");
    }
    Organization targetOrg = authorized.subject(Organization.class);
    stackCreator.create(targetOrg.id, org, project, body.stackName, body.tags);
    return new StackDto("", null, org, project, body.stackName, body.tags);
  }

  public static class CreateStackRequest {
    @JsonProperty("stackName")
    public String stackName;

    @JsonProperty("tags")
    public Map<String, String> tags;
  }
}
