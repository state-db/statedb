package app.statedb.consoleapi.workspace;

import app.statedb.consoleapi.auth.SessionPrincipal;
import app.statedb.persistence.RequestValidationException;
import app.statedb.persistence.auth.AuthenticatedPrincipal;
import app.statedb.persistence.authz.Authorize;
import app.statedb.persistence.authz.AuthorizedResource;
import app.statedb.persistence.authz.Authorizer;
import app.statedb.persistence.authz.CurrentPrincipal;
import app.statedb.persistence.authz.LoadedResource;
import app.statedb.persistence.authz.OrgEntityLoader;
import app.statedb.persistence.identity.OrgMember;
import app.statedb.persistence.identity.Organization;
import app.statedb.persistence.stack.Project;
import app.statedb.persistence.stack.StackListFinder;
import app.statedb.persistence.stack.StackSummary;
import app.statedb.persistence.stack.Workspace;
import app.statedb.persistence.tofu.TofuProjectException;
import app.statedb.persistence.tofu.TofuProjectWriter;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.PATCH;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/** The console's Terraform projects. */
@Path("/api/orgs/{org}/terraform-projects")
@SessionPrincipal
@Produces(MediaType.APPLICATION_JSON)
public class TerraformProjectsResource {

  @Inject AuthorizedResource authorized;
  @Inject CurrentPrincipal currentPrincipal;
  @Inject OrgEntityLoader orgs;
  @Inject Authorizer authorizer;
  @Inject StackListFinder stackListFinder;
  @Inject TofuProjectWriter projectWriter;

  @GET
  public List<ProjectResponse> list(@PathParam("org") String orgName) {
    return list(orgName, currentPrincipal.get());
  }

  private List<ProjectResponse> list(String orgName, AuthenticatedPrincipal principal) {
    Organization org =
        Organization.<Organization>find("name", orgName)
            .firstResultOptional()
            .orElseThrow(NotFoundException::new);
    LoadedResource loaded = orgs.load(org, principal, org).orElseThrow(NotFoundException::new);
    boolean guest = loaded.role() == OrgMember.Role.guest;
    boolean manage =
        authorizer.authorize(principal, loaded.role(), "stack:Create", loaded.cedar()).allowed();
    Map<String, Long> workspaces =
        stackListFinder
            .findVisibleToUser(principal.userId(), org.name, Workspace.Kind.tofu, null)
            .stream()
            .collect(Collectors.groupingBy(StackSummary::projectName, Collectors.counting()));
    return TofuProjectWriter.list(org.id).stream()
        .filter(p -> !guest || workspaces.containsKey(p.name))
        .map(p -> ProjectResponse.of(p, workspaces.getOrDefault(p.name, 0L), manage))
        .toList();
  }

  @POST
  @Consumes(MediaType.APPLICATION_JSON)
  @Authorize(action = "stack:Create", loader = OrgEntityLoader.class)
  public Response create(NameRequest body) {
    Organization org = authorized.subject(Organization.class);
    Project project = write(() -> projectWriter.create(org.id, name(body)));
    return Response.status(201).entity(ProjectResponse.of(project, 0L, true)).build();
  }

  @PATCH
  @Path("/{project}")
  @Consumes(MediaType.APPLICATION_JSON)
  @Authorize(action = "stack:Create", loader = OrgEntityLoader.class)
  public ProjectResponse rename(@PathParam("project") String name, NameRequest body) {
    Organization org = authorized.subject(Organization.class);
    Project project = existing(org, name);
    Project renamed = write(() -> projectWriter.rename(org.id, project.id, name(body)));
    return ProjectResponse.of(renamed, null, true);
  }

  @DELETE
  @Path("/{project}")
  @Authorize(action = "stack:Create", loader = OrgEntityLoader.class)
  public Response delete(@PathParam("project") String name) {
    Organization org = authorized.subject(Organization.class);
    Project project = existing(org, name);
    write(
        () -> {
          projectWriter.delete(org.id, project.id);
          return project;
        });
    return Response.noContent().build();
  }

  private static Project existing(Organization org, String name) {
    return TofuProjectWriter.findByName(org.id, name).orElseThrow(NotFoundException::new);
  }

  private static String name(NameRequest body) {
    if (body == null || body.name() == null || body.name().isBlank()) {
      throw failure(Response.Status.BAD_REQUEST, "name is required");
    }
    return body.name().trim();
  }

  private static Project write(Supplier<Project> write) {
    try {
      return write.get();
    } catch (RequestValidationException e) {
      throw failure(Response.Status.BAD_REQUEST, e.getMessage());
    } catch (TofuProjectException e) {
      if (e.reason() == TofuProjectException.Reason.NOT_FOUND) {
        throw new NotFoundException();
      }
      throw failure(Response.Status.CONFLICT, e.getMessage());
    }
  }

  private static WebApplicationException failure(Response.Status status, String message) {
    return new WebApplicationException(
        Response.status(status).entity(Map.of("error", message)).build());
  }

  public record NameRequest(@JsonProperty("name") String name) {}

  /** {@code workspaces} is null when the response does not count them. */
  public record ProjectResponse(
      String name, boolean isDefault, Long workspaces, boolean canManage) {
    static ProjectResponse of(Project project, Long workspaces, boolean canManage) {
      return new ProjectResponse(project.name, project.isDefault, workspaces, canManage);
    }
  }
}
