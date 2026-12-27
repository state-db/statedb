package app.statedb.tofuapi;

import app.statedb.persistence.audit.AuditDetail;
import app.statedb.persistence.audit.AuditTarget;
import app.statedb.persistence.audit.DataAccessAction;
import app.statedb.persistence.audit.DataAccessLog;
import app.statedb.persistence.authz.Authorize;
import app.statedb.persistence.authz.AuthorizedResource;
import app.statedb.persistence.authz.TofuWorkspaceEntityLoader;
import app.statedb.persistence.stack.StackRef;
import app.statedb.persistence.tofu.TofuIds;
import app.statedb.persistence.tofu.TofuStateDocument;
import app.statedb.persistence.tofu.TofuStateVersion;
import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

/** State versions and outputs; raw state and secrets need {@code stack:DecryptSecrets}. */
@Path("/tfe/api/v2")
public class TfeStateVersionsResource {

  @Inject TfeRepresentations representations;
  @Inject AuthorizedResource authorized;
  @Inject DataAccessLog dataAccess;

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
