package app.statedb.tofuapi;

import app.statedb.persistence.auth.AuthenticatedPrincipal;
import app.statedb.persistence.authz.AuthorizationDeniedException;
import app.statedb.persistence.authz.Authorize;
import app.statedb.persistence.authz.AuthorizedResource;
import app.statedb.persistence.authz.CurrentPrincipal;
import app.statedb.persistence.authz.StackReadAuthorizer;
import app.statedb.persistence.authz.TofuWorkspaceEntityLoader;
import app.statedb.persistence.lock.StackLockedException;
import app.statedb.persistence.stack.StackDeleter;
import app.statedb.persistence.stack.StackNotEmptyException;
import app.statedb.persistence.stack.StackRef;
import app.statedb.persistence.stack.StateRollbackException;
import app.statedb.persistence.tofu.TofuIds;
import app.statedb.persistence.tofu.TofuRedactedState;
import app.statedb.persistence.tofu.TofuStateRejectedException;
import app.statedb.persistence.tofu.TofuStateUploads;
import app.statedb.persistence.tofu.TofuStateVersion;
import app.statedb.persistence.tofu.TofuStateWriter;
import app.statedb.persistence.tofu.TofuWorkspaceLock;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.PATCH;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.UriInfo;
import java.util.Base64;
import java.util.UUID;

/** Workspace routes addressed by workspace id: locking, state versions, and outputs. */
@Path("/tfe/api/v2/workspaces/{workspaceId}")
public class TfeWorkspacesResource {

  // Workspace features for remote runs and variables that state-db does not model.
  static final String UNSUPPORTED =
      "configuration-versions|notification-configurations|relationships/remote-state-consumers"
          + "|relationships/ssh-key|relationships/tags|run-triggers|runs|tasks|varsets|vars";

  @Inject AuthorizedResource authorized;
  @Inject CurrentPrincipal currentPrincipal;
  @Inject StackReadAuthorizer readAuthorizer;
  @Inject TofuWorkspaceLock locks;
  @Inject TofuStateWriter stateWriter;
  @Inject TofuStateUploads uploads;
  @Inject StackDeleter stackDeleter;
  @Inject TfeRepresentations representations;
  @Inject TfeWorkspaceUpdater workspaceUpdater;

  @GET
  @Authorize(action = "stack:Read", loader = TofuWorkspaceEntityLoader.class)
  public Response workspace(@QueryParam("include") String include) {
    return TfeRepresentations.includes(include, "outputs")
        ? representations.workspaceWithOutputs(authorized.subject(StackRef.class))
        : JsonApi.document(representations.workspace(authorized.subject(StackRef.class)));
  }

  /** Updates settings; see {@link TfeWorkspaceUpdater}. */
  @PATCH
  @Consumes(MediaType.WILDCARD)
  @Authorize(action = "stack:Lock", loader = TofuWorkspaceEntityLoader.class)
  public Response update(String body) {
    StackRef updated = workspaceUpdater.update(authorized.subject(StackRef.class), body);
    return JsonApi.document(representations.workspace(updated));
  }

  @POST
  @Path("actions/lock")
  @Consumes(MediaType.WILDCARD)
  @Authorize(action = "stack:Lock", loader = TofuWorkspaceEntityLoader.class)
  public Response lock() {
    StackRef ref = authorized.subject(StackRef.class);
    if (!locks.lock(ref.stackId(), currentPrincipal.get().userId())) {
      throw JsonApi.failure(409, "workspace already locked", null);
    }
    return JsonApi.document(representations.workspace(ref));
  }

  @POST
  @Path("actions/unlock")
  @Consumes(MediaType.WILDCARD)
  @Authorize(action = "stack:Lock", loader = TofuWorkspaceEntityLoader.class)
  public Response unlock() {
    StackRef ref = authorized.subject(StackRef.class);
    return switch (locks.unlock(ref.stackId(), currentPrincipal.get().userId())) {
      case UNLOCKED -> JsonApi.document(representations.workspace(ref));
      case NOT_LOCKED -> throw JsonApi.failure(409, "workspace already unlocked", null);
      // go-tfe matches "is locked by User" to report who holds the lock.
      case HELD_BY_OTHER ->
          throw JsonApi.failure(
              409,
              "Unable to unlock workspace. The workspace is locked by User "
                  + locks.current(ref.stackId()).map(l -> l.lockedBy).orElse("unknown")
                  + ".",
              null);
    };
  }

  /** Anyone who can lock may break their own lock; another user's lock needs stack:Unlock. */
  @POST
  @Path("actions/force-unlock")
  @Consumes(MediaType.WILDCARD)
  @Authorize(action = "stack:Lock", loader = TofuWorkspaceEntityLoader.class)
  public Response forceUnlock() {
    StackRef ref = authorized.subject(StackRef.class);
    AuthenticatedPrincipal principal = currentPrincipal.get();
    boolean mayBreakOthers = readAuthorizer.permits(ref, principal, "stack:Unlock");
    return switch (locks.forceUnlock(ref.stackId(), principal.userId(), mayBreakOthers)) {
      case UNLOCKED -> JsonApi.document(representations.workspace(ref));
      case NOT_LOCKED -> throw JsonApi.failure(409, "workspace already unlocked", null);
      case FORBIDDEN ->
          throw JsonApi.failure(
              403, "forbidden", "breaking another user's lock requires stack:Unlock");
    };
  }

  /** Deletes the workspace only when it is unlocked and its state tracks no resources. */
  @POST
  @Path("actions/safe-delete")
  @Consumes(MediaType.WILDCARD)
  @Authorize(action = "stack:Delete", loader = TofuWorkspaceEntityLoader.class)
  public Response safeDelete() {
    return safeDelete(stackDeleter, authorized.subject(StackRef.class));
  }

  /** Force delete by workspace id. */
  @DELETE
  @Authorize(action = "stack:Delete", loader = TofuWorkspaceEntityLoader.class)
  public Response delete() {
    stackDeleter.delete(authorized.subject(StackRef.class), true);
    return Response.noContent().build();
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

  static Response safeDelete(StackDeleter deleter, StackRef ref) {
    try {
      deleter.delete(ref, false);
    } catch (StackLockedException e) {
      throw JsonApi.failure(409, "workspace is locked", null);
    } catch (StackNotEmptyException e) {
      throw JsonApi.failure(409, "workspace still manages resources", null);
    }
    return Response.noContent().build();
  }

  /** Creates a state version, announced without {@code state} or written from the inline body. */
  @POST
  @Path("state-versions")
  @Consumes(MediaType.WILDCARD)
  @Authorize(action = "stack:Lock", loader = TofuWorkspaceEntityLoader.class)
  public Response createStateVersion(
      String body,
      @HeaderParam(HttpHeaders.USER_AGENT) String userAgent,
      @HeaderParam("Terraform-Version") String terraformVersion,
      @Context UriInfo uriInfo) {
    StackRef ref = authorized.subject(StackRef.class);
    JsonNode attributes = JsonApi.read(body).path("data").path("attributes");
    if (!attributes.path("serial").canConvertToLong()
        || attributes.path("serial").asLong() < 0
        || !attributes.path("md5").isTextual()) {
      throw JsonApi.failure(422, "serial and md5 are required; serial must not be negative", null);
    }
    TofuStateWriter.Metadata metadata =
        new TofuStateWriter.Metadata(
            attributes.path("serial").asLong(),
            attributes.path("lineage").asText(""),
            attributes.path("md5").asText(),
            attributes.path("force").asBoolean(false),
            client(userAgent, terraformVersion));
    AuthenticatedPrincipal principal = currentPrincipal.get();
    String encoded = attributes.path("state").asText("");
    ObjectNode redacted = redacted(attributes);
    try {
      if (encoded.isEmpty()) {
        TofuStateUploads.Started started =
            uploads.start(
                ref.stackId(), principal.userId(), principal.apiTokenId(), metadata, redacted);
        return JsonApi.document(
            201,
            representations.pendingStateVersion(
                ref, started, metadata, uriInfo.getBaseUri().getRawAuthority()));
      }
      byte[] state;
      try {
        state = Base64.getDecoder().decode(encoded);
      } catch (IllegalArgumentException e) {
        throw JsonApi.failure(422, "state is not valid base64", null);
      }
      TofuStateVersion version =
          stateWriter.write(
              ref.stackId(),
              principal.userId(),
              principal.apiTokenId(),
              null,
              metadata,
              state,
              redacted);
      return JsonApi.document(201, representations.stateVersion(version));
    } catch (TofuStateRejectedException e) {
      throw rejected(e);
    }
  }

  /** HCP Terraform's rollback: writes the named state version again as the current state. */
  @PATCH
  @Path("state-versions")
  @Consumes(MediaType.WILDCARD)
  @Authorize(action = "stack:Rollback", loader = TofuWorkspaceEntityLoader.class)
  public Response rollback(String body) {
    StackRef ref = authorized.subject(StackRef.class);
    AuthenticatedPrincipal principal = currentPrincipal.get();
    if (!readAuthorizer.permits(ref, principal, "stack:Lock")) {
      throw new AuthorizationDeniedException("stack:Lock");
    }
    JsonNode data = JsonApi.read(body).path("data");
    String sourceId = data.at("/relationships/rollback-state-version/data/id").asText("");
    if (!"state-versions".equals(data.path("type").asText()) || sourceId.isEmpty()) {
      throw JsonApi.failure(
          422, "invalid rollback", "data.relationships.rollback-state-version is required");
    }
    UUID source = TofuIds.parseStateVersion(sourceId).orElseThrow(NotFoundException::new);
    try {
      TofuStateVersion restored =
          stateWriter.restore(
              ref.stackId(), principal.userId(), principal.apiTokenId(), source, null);
      ObjectNode node = representations.stateVersion(restored);
      JsonApi.relate(node, "rollback-state-version", "state-versions", sourceId);
      return JsonApi.document(201, node);
    } catch (StateRollbackException e) {
      throw switch (e.reason()) {
        case NOT_FOUND -> new NotFoundException();
        case BUSY -> JsonApi.failure(409, "conflict", e.getMessage());
        case REFUSED -> JsonApi.failure(422, "rollback refused", e.getMessage());
      };
    }
  }

  // The plaintext renderings the CLI sends beside the state; malformed ones are dropped.
  private static ObjectNode redacted(JsonNode attributes) {
    ObjectNode redacted = null;
    for (String name : new String[] {"json-state-outputs", "json-state"}) {
      byte[] rendering = decode(attributes.path(name).asText(""));
      var part =
          name.equals("json-state")
              ? TofuRedactedState.fromJsonState(rendering)
              : TofuRedactedState.fromOutputs(rendering);
      if (part.isPresent()) {
        redacted = TofuRedactedState.merge(redacted, part.get());
      }
    }
    return redacted;
  }

  private static byte[] decode(String base64) {
    try {
      return Base64.getDecoder().decode(base64);
    } catch (IllegalArgumentException e) {
      return new byte[0];
    }
  }

  static RuntimeException rejected(TofuStateRejectedException e) {
    int status = e.reason() == TofuStateRejectedException.Reason.INVALID ? 422 : 409;
    return JsonApi.failure(status, e.getMessage(), null);
  }

  @GET
  @Path("current-state-version")
  @Authorize(action = "stack:Read", loader = TofuWorkspaceEntityLoader.class)
  public Response currentStateVersion() {
    return JsonApi.document(representations.stateVersion(current()));
  }

  @GET
  @Path("current-state-version-outputs")
  @Authorize(action = "stack:Read", loader = TofuWorkspaceEntityLoader.class)
  public Response currentOutputs() {
    var outputs = representations.outputs(current());
    return JsonApi.list(outputs, 1, Math.max(outputs.size(), 1), outputs.size());
  }

  private TofuStateVersion current() {
    return TofuStateVersion.current(authorized.subject(StackRef.class).stackId())
        .orElseThrow(NotFoundException::new);
  }

  /** The CLI and version, recorded as the runtime of the update that wrote the state. */
  static String client(String userAgent, String terraformVersion) {
    String version = terraformVersion == null ? "" : " " + terraformVersion;
    if (userAgent != null && userAgent.startsWith("OpenTofu/")) {
      return "opentofu" + version;
    }
    return "terraform" + version;
  }
}
