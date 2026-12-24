package app.statedb.tofuapi;

import app.statedb.persistence.RequestValidationException;
import app.statedb.persistence.authz.AuthorizationDeniedException;
import app.statedb.persistence.authz.Authorize;
import app.statedb.persistence.authz.AuthorizedResource;
import app.statedb.persistence.authz.CurrentPrincipal;
import app.statedb.persistence.authz.OrgEntityLoader;
import app.statedb.persistence.authz.TofuWorkspaceEntityLoader;
import app.statedb.persistence.identity.Organization;
import app.statedb.persistence.stack.Project;
import app.statedb.persistence.stack.StackAlreadyExistsException;
import app.statedb.persistence.stack.StackDeleter;
import app.statedb.persistence.stack.StackRef;
import app.statedb.persistence.stack.StackRefResolver;
import app.statedb.persistence.stack.StackSummary;
import app.statedb.persistence.tofu.TofuIds;
import app.statedb.persistence.tofu.TofuProjectException;
import app.statedb.persistence.tofu.TofuProjectWriter;
import app.statedb.persistence.tofu.TofuWorkspaceCreator;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.PATCH;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.UriInfo;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/** Organization-scoped Terraform API routes. A state-db organization is an HCP Terraform one. */
@Path("/tfe/api/v2/organizations/{org}")
public class TfeOrganizationsResource {

  private static final int DEFAULT_PAGE_SIZE = 20;
  private static final int MAX_PAGE_SIZE = 100;

  // Organization features for remote runs, VCS, and access that state-db does not model.
  static final String UNSUPPORTED =
      "agent-pools|oauth-clients|oauth-tokens|policy-sets|registry-modules|registry-providers"
          + "|run-tasks|ssh-keys|tasks|teams|varsets";

  @Inject CurrentPrincipal currentPrincipal;
  @Inject AuthorizedResource authorized;
  @Inject StackRefResolver stackRefResolver;
  @Inject TofuWorkspaceCreator workspaceCreator;
  @Inject StackDeleter stackDeleter;
  @Inject TofuProjectWriter projectWriter;
  @Inject TfeProjectAccess projectAccess;
  @Inject TfeWorkspaceUpdater workspaceUpdater;
  @Inject TfeRepresentations representations;

  @GET
  public Response organization(@PathParam("org") String org) {
    Organization organization = memberOrg(org);
    ObjectNode node = JsonApi.resource("organizations", organization.name);
    ObjectNode a = JsonApi.attributes(node);
    a.put("name", organization.name);
    // The tfe_organization data source uses it as its id.
    a.put("external-id", "org-" + organization.id);
    a.put("default-execution-mode", "local");
    a.put("cost-estimation-enabled", false);
    JsonApi.timestamp(a, "created-at", organization.createdAt);
    // Related only when the caller can see it, as the project list and project read decide.
    TofuProjectWriter.findDefault(organization.id)
        .filter(p -> !projectAccess.visible(organization, List.of(p)).isEmpty())
        .ifPresent(p -> JsonApi.relate(node, "default-project", "projects", TofuIds.project(p.id)));
    return JsonApi.document(node);
  }

  /** Reports state storage only, so both CLIs run every operation locally. */
  @GET
  @Path("entitlement-set")
  public Response entitlements(@PathParam("org") String org) {
    Organization organization = memberOrg(org);
    ObjectNode node = JsonApi.resource("entitlement-sets", "org-" + organization.name);
    ObjectNode a = JsonApi.attributes(node);
    for (String feature :
        List.of(
            "agents",
            "audit-logging",
            "cost-estimation",
            "global-run-tasks",
            "operations",
            "private-module-registry",
            "private-run-tasks",
            "run-tasks",
            "sso",
            "sentinel",
            "teams",
            "vcs-integrations")) {
      a.put(feature, false);
    }
    a.put("state-storage", true);
    return JsonApi.document(node);
  }

  /** Terraform projects in the organization, filtered as HCP Terraform filters them. */
  @GET
  @Path("projects")
  public Response projects(
      @PathParam("org") String org,
      @QueryParam("filter[names]") String names,
      @QueryParam("q") String query,
      @QueryParam("page[number]") Integer pageNumber,
      @QueryParam("page[size]") Integer pageSize) {
    Organization organization = memberOrg(org);
    // HCP Terraform organizations always have a default project, so a CLI looking for it finds it.
    projectWriter.defaultProject(organization.id);
    // Names match case-insensitively, and q is ignored when filter[names] is given.
    Set<String> wanted =
        names == null || names.isBlank()
            ? null
            : Arrays.stream(names.split(","))
                .map(n -> n.trim().toLowerCase(Locale.ROOT))
                .collect(Collectors.toSet());
    String needle = wanted != null || query == null ? null : query.toLowerCase(Locale.ROOT);
    List<Project> matching =
        projectAccess.visible(organization, TofuProjectWriter.list(organization.id)).stream()
            .filter(p -> wanted == null || wanted.contains(p.name.toLowerCase(Locale.ROOT)))
            .filter(p -> needle == null || p.name.toLowerCase(Locale.ROOT).contains(needle))
            .toList();
    int size = pageSize == null ? DEFAULT_PAGE_SIZE : Math.clamp(pageSize, 1, MAX_PAGE_SIZE);
    int page = pageNumber == null ? 1 : Math.max(1, pageNumber);
    List<ObjectNode> items =
        matching.stream()
            .skip((long) (page - 1) * size)
            .limit(size)
            .map(p -> projectAccess.representation(p, organization))
            .toList();
    return JsonApi.list(items, page, size, matching.size());
  }

  @POST
  @Path("projects")
  @Consumes(MediaType.WILDCARD)
  @Authorize(action = "stack:Create", loader = OrgEntityLoader.class)
  public Response createProject(@PathParam("org") String org, String body) {
    Organization organization = authorized.subject(Organization.class);
    JsonNode data = JsonApi.read(body).path("data");
    TfeWorkspaceSettings.checkProject(data);
    String name = data.path("attributes").path("name").asText("");
    // Refuse before any lookup, so a project outside the token's scope is not revealed to exist.
    if (!currentPrincipal.get().reachesProject(name)) {
      throw new AuthorizationDeniedException("stack:Create");
    }
    try {
      Project project = projectWriter.create(organization.id, name);
      return JsonApi.document(201, projectAccess.representation(project, organization));
    } catch (RequestValidationException e) {
      throw JsonApi.failure(422, "invalid project name", e.getMessage());
    } catch (TofuProjectException e) {
      // The CLI creates a project it did not find listed, so a hidden one is returned instead.
      Optional<Project> hidden =
          TofuProjectWriter.findByName(organization.id, name)
              .filter(p -> projectAccess.visible(organization, List.of(p)).isEmpty());
      if (hidden.isPresent()) {
        return JsonApi.document(201, projectAccess.representation(hidden.get(), organization));
      }
      throw JsonApi.failure(422, "Name has already been taken", e.getMessage());
    }
  }

  @GET
  @Path("workspaces")
  public Response workspaces(
      @PathParam("org") String org,
      @QueryParam("search[name]") String search,
      @QueryParam("search[tags]") String tags,
      @QueryParam("filter[project][id]") String projectId,
      @QueryParam("page[number]") Integer pageNumber,
      @QueryParam("page[size]") Integer pageSize,
      @Context UriInfo uriInfo) {
    Organization organization = memberOrg(org);
    Set<String> query = uriInfo.getQueryParameters().keySet();
    boolean tagged = query.stream().anyMatch(k -> k.startsWith("filter[tagged]"));
    if ((tags != null && !tags.isBlank()) || tagged) {
      throw JsonApi.failure(
          422, "workspace tags are not supported", "select workspaces by name or prefix");
    }
    String project = null;
    if (projectId != null && !projectId.isBlank()) {
      Optional<Project> named =
          TofuIds.parseProject(projectId)
              .flatMap(id -> TofuProjectWriter.find(organization.id, id));
      if (named.isEmpty()) {
        // An unknown project lists no workspaces, like a project whose workspaces are all hidden.
        return JsonApi.list(List.of(), 1, DEFAULT_PAGE_SIZE, 0);
      }
      project = named.get().name;
    }
    List<StackSummary> visible = projectAccess.visibleWorkspaces(organization, project);
    // HCP Terraform matches search[name] case-insensitively.
    String needle = search == null ? null : search.toLowerCase(Locale.ROOT);
    List<StackSummary> matching =
        visible.stream()
            .filter(s -> needle == null || s.stackName().toLowerCase(Locale.ROOT).contains(needle))
            .sorted((x, y) -> x.stackName().compareTo(y.stackName()))
            .toList();

    int size = pageSize == null ? DEFAULT_PAGE_SIZE : Math.clamp(pageSize, 1, MAX_PAGE_SIZE);
    int page = pageNumber == null ? 1 : Math.max(1, pageNumber);
    List<ObjectNode> items =
        matching.stream()
            .skip((long) (page - 1) * size)
            .limit(size)
            .map(s -> stackRefResolver.resolveByStackId(s.stackId()))
            .flatMap(Optional::stream)
            .map(representations::workspace)
            .toList();
    return JsonApi.list(items, page, size, matching.size());
  }

  @GET
  @Path("workspaces/{workspace}")
  @Authorize(action = "stack:Read", loader = TofuWorkspaceEntityLoader.class)
  public Response workspace(@QueryParam("include") String include) {
    return TfeRepresentations.includes(include, "outputs")
        ? representations.workspaceWithOutputs(authorized.subject(StackRef.class))
        : JsonApi.document(representations.workspace(authorized.subject(StackRef.class)));
  }

  @POST
  @Path("workspaces")
  @Consumes(MediaType.WILDCARD)
  @Authorize(action = "stack:Create", loader = OrgEntityLoader.class)
  public Response createWorkspace(@PathParam("org") String org, String body) {
    Organization organization = authorized.subject(Organization.class);
    JsonNode data = JsonApi.read(body).path("data");
    JsonNode attributes = data.path("attributes");
    String name = attributes.path("name").asText("");
    if (!attributes.path("tag-names").isEmpty()
        || !data.path("relationships").path("tag-bindings").path("data").isEmpty()) {
      throw JsonApi.failure(
          422, "workspace tags are not supported", "select workspaces by name or prefix");
    }
    TfeWorkspaceSettings.check(data);
    String projectId =
        data.path("relationships").path("project").path("data").path("id").asText(null);
    Project project = projectId == null ? null : project(projectId, organization);
    try {
      StackRef ref =
          workspaceCreator.create(
              organization.id,
              organization.name,
              project,
              name,
              currentPrincipal.get().credential().stackScope());
      return JsonApi.document(201, representations.workspace(ref));
    } catch (StackAlreadyExistsException e) {
      throw JsonApi.failure(422, "Name has already been taken", e.qualifiedName());
    } catch (RequestValidationException e) {
      throw JsonApi.failure(422, "invalid workspace name", e.getMessage());
    } catch (TofuProjectException e) {
      throw JsonApi.failure(422, "project not found", projectId);
    }
  }

  /** Updates settings by name; see {@link TfeWorkspacesResource#update}. */
  @PATCH
  @Path("workspaces/{workspace}")
  @Consumes(MediaType.WILDCARD)
  @Authorize(action = "stack:Lock", loader = TofuWorkspaceEntityLoader.class)
  public Response updateWorkspace(String body) {
    StackRef updated = workspaceUpdater.update(authorized.subject(StackRef.class), body);
    return JsonApi.document(representations.workspace(updated));
  }

  /** Force delete, used by {@code workspace delete -force}. */
  @DELETE
  @Path("workspaces/{workspace}")
  @Authorize(action = "stack:Delete", loader = TofuWorkspaceEntityLoader.class)
  public Response deleteWorkspace() {
    stackDeleter.delete(authorized.subject(StackRef.class), true);
    return Response.noContent().build();
  }

  /** Safe delete, used by {@code workspace delete} without {@code -force}. */
  @POST
  @Path("workspaces/{workspace}/actions/safe-delete")
  @Consumes(MediaType.WILDCARD)
  @Authorize(action = "stack:Delete", loader = TofuWorkspaceEntityLoader.class)
  public Response safeDeleteWorkspace() {
    return TfeWorkspacesResource.safeDelete(stackDeleter, authorized.subject(StackRef.class));
  }

  /** Organizations are managed in the state-db console. */
  @PATCH
  @Consumes(MediaType.WILDCARD)
  public Response updateOrganization(@PathParam("org") String org) {
    memberOrg(org);
    throw JsonApi.failure(
        422, "not supported by state-db", "organizations are managed in the state-db console");
  }

  @DELETE
  public Response deleteOrganization(@PathParam("org") String org) {
    memberOrg(org);
    throw JsonApi.failure(
        422, "not supported by state-db", "organizations are managed in the state-db console");
  }

  @GET
  @Path("{feature: " + UNSUPPORTED + "}{rest: (/.*)?}")
  public Response unsupportedGet(@PathParam("feature") String feature) {
    throw JsonApi.unsupported(feature);
  }

  @POST
  @Path("{feature: " + UNSUPPORTED + "}{rest: (/.*)?}")
  @Consumes(MediaType.WILDCARD)
  public Response unsupportedPost(@PathParam("feature") String feature) {
    throw JsonApi.unsupported(feature);
  }

  @PATCH
  @Path("{feature: " + UNSUPPORTED + "}{rest: (/.*)?}")
  @Consumes(MediaType.WILDCARD)
  public Response unsupportedPatch(@PathParam("feature") String feature) {
    throw JsonApi.unsupported(feature);
  }

  @DELETE
  @Path("{feature: " + UNSUPPORTED + "}{rest: (/.*)?}")
  public Response unsupportedDelete(@PathParam("feature") String feature) {
    throw JsonApi.unsupported(feature);
  }

  private Organization memberOrg(String name) {
    Organization organization = Organization.find("name", name).firstResult();
    if (organization == null || !projectAccess.isMember(organization)) {
      throw new NotFoundException();
    }
    return organization;
  }

  private static Project project(String projectId, Organization organization) {
    return TofuIds.parseProject(projectId)
        .flatMap(id -> TofuProjectWriter.find(organization.id, id))
        .orElseThrow(() -> JsonApi.failure(422, "project not found", projectId));
  }
}
