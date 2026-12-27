package app.statedb.tofuapi;

import app.statedb.persistence.audit.AuditDetail;
import app.statedb.persistence.audit.AuditTarget;
import app.statedb.persistence.audit.DataAccessAction;
import app.statedb.persistence.audit.DataAccessLog;
import app.statedb.persistence.authz.Authorize;
import app.statedb.persistence.authz.AuthorizedResource;
import app.statedb.persistence.authz.CurrentPrincipal;
import app.statedb.persistence.authz.StackReadAuthorizer;
import app.statedb.persistence.authz.TofuWorkspaceEntityLoader;
import app.statedb.persistence.stack.StackRef;
import app.statedb.persistence.tofu.TofuIds;
import app.statedb.persistence.tofu.TofuStateDocument;
import app.statedb.persistence.tofu.TofuStateVersion;
import app.statedb.persistence.tofu.TofuStateVersionFinder;
import app.statedb.persistence.tofu.TofuWorkspaceLookup;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.util.ArrayList;
import java.util.List;

/** State versions and outputs; raw state and secrets need {@code stack:DecryptSecrets}. */
@Path("/tfe/api/v2")
public class TfeStateVersionsResource {

  @Inject TfeRepresentations representations;
  @Inject AuthorizedResource authorized;
  @Inject DataAccessLog dataAccess;
  @Inject TofuWorkspaceLookup lookup;
  @Inject TofuStateVersionFinder finder;
  @Inject StackReadAuthorizer readAuthorizer;
  @Inject CurrentPrincipal currentPrincipal;

  private static final int DEFAULT_PAGE_SIZE = 20;
  private static final int MAX_PAGE_SIZE = 100;

  /** A workspace's state versions, newest first: pending uploads, then finalized ones. */
  @GET
  @Path("state-versions")
  public Response list(
      @QueryParam("filter[organization][name]") String org,
      @QueryParam("filter[workspace][name]") String workspace,
      @QueryParam("filter[status]") String status,
      @QueryParam("page[number]") Integer pageNumber,
      @QueryParam("page[size]") Integer pageSize) {
    if (org == null || org.isBlank() || workspace == null || workspace.isBlank()) {
      throw JsonApi.failure(
          422, "invalid filters", "filter[organization][name] and filter[workspace][name]");
    }
    StackRef ref =
        lookup
            .byName(org, workspace)
            .filter(r -> readAuthorizer.permits(r, currentPrincipal.get(), "stack:Read"))
            .orElseThrow(NotFoundException::new);
    int size = pageSize == null ? DEFAULT_PAGE_SIZE : Math.clamp(pageSize, 1, MAX_PAGE_SIZE);
    int page = pageNumber == null ? 1 : Math.max(1, pageNumber);
    boolean any = status == null || status.isBlank();
    TofuStateVersionFinder.Page listed =
        finder.list(
            ref.stackId(),
            any || status.equals("pending"),
            any || status.equals("finalized"),
            (long) (page - 1) * size,
            size);
    List<ObjectNode> items = new ArrayList<>();
    for (TofuStateVersionFinder.Item item : listed.items()) {
      items.add(representations.stateVersion(ref.stackId(), item));
    }
    return JsonApi.list(items, page, size, listed.total());
  }

  @GET
  @Path("state-versions/{stateVersionId}")
  @Authorize(action = "stack:Read", loader = TofuWorkspaceEntityLoader.class)
  public Response stateVersion(@PathParam("stateVersionId") String id) {
    return JsonApi.document(representations.stateVersion(find(id)));
  }

  @GET
  @Path("state-versions/{stateVersionId}/download")
  @Authorize(action = "stack:DecryptSecrets", loader = TofuWorkspaceEntityLoader.class)
  public Response download(@PathParam("stateVersionId") String id) {
    TofuStateVersion version = find(id);
    StackRef ref = authorized.subject(StackRef.class);
    dataAccess.record(
        DataAccessAction.STATE_DOWNLOAD,
        AuditTarget.stack(ref),
        0,
        AuditDetail.of("stateVersions", version.version, "serials", version.serial));
    return Response.ok(version.state, MediaType.APPLICATION_JSON).build();
  }

  /** A state version's outputs; sensitive values are null, as HCP Terraform returns them. */
  @GET
  @Path("state-versions/{stateVersionId}/outputs")
  @Authorize(action = "stack:Read", loader = TofuWorkspaceEntityLoader.class)
  public Response outputs(
      @PathParam("stateVersionId") String id,
      @QueryParam("page[number]") Integer pageNumber,
      @QueryParam("page[size]") Integer pageSize) {
    List<ObjectNode> outputs = representations.outputs(find(id));
    int size = pageSize == null ? DEFAULT_PAGE_SIZE : Math.clamp(pageSize, 1, MAX_PAGE_SIZE);
    int page = pageNumber == null ? 1 : Math.max(1, pageNumber);
    List<ObjectNode> items = outputs.stream().skip((long) (page - 1) * size).limit(size).toList();
    return JsonApi.list(items, page, size, outputs.size());
  }

  @GET
  @Path("state-version-outputs/{outputId}")
  @Authorize(action = "stack:DecryptSecrets", loader = TofuWorkspaceEntityLoader.class)
  public Response output(@PathParam("outputId") String id) {
    TofuIds.OutputId outputId = TofuIds.parseOutput(id).orElseThrow(NotFoundException::new);
    TofuStateVersion version =
        TofuStateVersion.<TofuStateVersion>findByIdOptional(outputId.stateVersionId())
            .orElseThrow(NotFoundException::new);
    TofuStateDocument.Output output =
        version
            .document()
            .map(doc -> doc.outputs().get(outputId.name()))
            .orElseThrow(NotFoundException::new);
    if (output.sensitive()) {
      dataAccess.record(
          DataAccessAction.OUTPUT_READ_SENSITIVE,
          AuditTarget.stack(authorized.subject(StackRef.class)),
          1,
          AuditDetail.of("outputs", output.name(), "stateVersions", version.version));
    }
    return JsonApi.document(representations.output(version, output, true));
  }

  private static TofuStateVersion find(String id) {
    return TofuIds.parseStateVersion(id)
        .flatMap(uuid -> TofuStateVersion.<TofuStateVersion>findByIdOptional(uuid))
        .orElseThrow(NotFoundException::new);
  }
}
