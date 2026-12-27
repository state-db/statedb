package app.statedb.tofuapi;

import app.statedb.persistence.RequestValidationException;
import app.statedb.persistence.authz.AuthorizationDeniedException;
import app.statedb.persistence.authz.Authorize;
import app.statedb.persistence.authz.AuthorizedResource;
import app.statedb.persistence.authz.TofuProjectEntityLoader;
import app.statedb.persistence.identity.Organization;
import app.statedb.persistence.stack.Project;
import app.statedb.persistence.stack.Workspace;
import app.statedb.persistence.tofu.TofuIds;
import app.statedb.persistence.tofu.TofuProjectException;
import app.statedb.persistence.tofu.TofuProjectWriter;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.PATCH;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.util.List;

/** Project routes addressed by project id. */
@Path("/tfe/api/v2/projects/{projectId}")
public class TfeProjectsResource {

  @Inject AuthorizedResource authorized;
  @Inject TfeProjectAccess projectAccess;
  @Inject TofuProjectWriter projectWriter;

  @GET
  public Response project(@PathParam("projectId") String projectId) {
    Project project =
        TofuIds.parseProject(projectId)
            .flatMap(id -> Project.<Project>findByIdOptional(id))
            .filter(p -> p.kind == Workspace.Kind.tofu)
            .orElseThrow(NotFoundException::new);
    Organization organization = Organization.findById(project.orgId);
    if (!projectAccess.isMember(organization)
        || projectAccess.visible(organization, List.of(project)).isEmpty()) {
      throw new NotFoundException();
    }
    return JsonApi.document(projectAccess.representation(project, organization));
  }

  /** Renames the project; settings state-db does not store are refused. */
  @PATCH
  @Consumes(MediaType.WILDCARD)
  @Authorize(action = "stack:Create", loader = TofuProjectEntityLoader.class)
  public Response update(String body) {
    Project project = authorized.subject(Project.class);
    Organization organization = requireManage(project);
    JsonNode data = JsonApi.read(body).path("data");
    TfeWorkspaceSettings.checkProject(data);
    JsonNode name = data.path("attributes").path("name");
    if (name.isMissingNode() || name.isNull()) {
      return JsonApi.document(projectAccess.representation(project, organization));
    }
    try {
      Project renamed = projectWriter.rename(organization.id, project.id, name.asText(""));
      return JsonApi.document(projectAccess.representation(renamed, organization));
    } catch (RequestValidationException e) {
      throw JsonApi.failure(422, "invalid project name", e.getMessage());
    } catch (TofuProjectException e) {
      if (e.reason() == TofuProjectException.Reason.NOT_FOUND) {
        throw new NotFoundException();
      }
      throw JsonApi.failure(422, "Name has already been taken", e.getMessage());
    }
  }

  /** Deletes an empty project other than the organization's default. */
  @DELETE
  @Authorize(action = "stack:Create", loader = TofuProjectEntityLoader.class)
  public Response delete() {
    Project project = authorized.subject(Project.class);
    requireManage(project);
    try {
      projectWriter.delete(project.orgId, project.id);
    } catch (TofuProjectException e) {
      if (e.reason() == TofuProjectException.Reason.NOT_FOUND) {
        throw new NotFoundException();
      }
      throw JsonApi.failure(409, "project cannot be deleted", e.getMessage());
    }
    return Response.noContent().build();
  }

  @GET
  @Path("{feature: varsets}{rest: (/.*)?}")
  public Response unsupportedGet(@PathParam("feature") String feature) {
    throw JsonApi.unsupported(feature);
  }

  @POST
  @Path("{feature: varsets}{rest: (/.*)?}")
  @Consumes(MediaType.WILDCARD)
  public Response unsupportedPost(@PathParam("feature") String feature) {
    throw JsonApi.unsupported(feature);
  }

  @PATCH
  @Path("{feature: varsets}{rest: (/.*)?}")
  @Consumes(MediaType.WILDCARD)
  public Response unsupportedPatch(@PathParam("feature") String feature) {
    throw JsonApi.unsupported(feature);
  }

  @DELETE
  @Path("{feature: varsets}{rest: (/.*)?}")
  public Response unsupportedDelete(@PathParam("feature") String feature) {
    throw JsonApi.unsupported(feature);
  }

  private Organization requireManage(Project project) {
    Organization organization = Organization.findById(project.orgId);
    if (!projectAccess.mayManage(organization, false)) {
      throw new AuthorizationDeniedException("stack:Create");
    }
    return organization;
  }
}
