package app.statedb.persistence.authz;

import app.statedb.persistence.auth.AuthenticatedPrincipal;
import app.statedb.persistence.stack.StackRef;
import app.statedb.persistence.tofu.TofuIds;
import app.statedb.persistence.tofu.TofuStateVersion;
import app.statedb.persistence.tofu.TofuWorkspaceLookup;
import jakarta.enterprise.context.RequestScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.NotFoundException;
import java.util.Optional;
import java.util.UUID;

/** Resolves Terraform routes to the workspace's stack under the same read-visibility check. */
@RequestScoped
public class TofuWorkspaceEntityLoader implements EntityLoader<StackRef> {

  public static final String WORKSPACE_ID = "workspaceId";
  public static final String WORKSPACE_NAME = "workspace";
  public static final String STATE_VERSION_ID = "stateVersionId";
  public static final String OUTPUT_ID = "outputId";

  @Inject TofuWorkspaceLookup lookup;

  @Inject StackReadAuthorizer readAuthorizer;

  @Override
  public Optional<LoadedResource> load(AuthorizationPath path, AuthenticatedPrincipal principal) {
    return resolve(path).flatMap(ref -> readAuthorizer.visibleResource(ref, principal));
  }

  private Optional<StackRef> resolve(AuthorizationPath path) {
    if (path.has(WORKSPACE_ID)) {
      return TofuIds.parseWorkspace(path.value(WORKSPACE_ID)).flatMap(lookup::byStackId);
    }
    if (path.has(WORKSPACE_NAME)) {
      return lookup.byName(path.org(), path.value(WORKSPACE_NAME));
    }
    if (path.has(STATE_VERSION_ID)) {
      return TofuIds.parseStateVersion(path.value(STATE_VERSION_ID)).flatMap(this::byStateVersion);
    }
    return TofuIds.parseOutput(path.value(OUTPUT_ID))
        .flatMap(id -> byStateVersion(id.stateVersionId()));
  }

  private Optional<StackRef> byStateVersion(UUID stateVersionId) {
    return TofuStateVersion.stackOf(stateVersionId).flatMap(lookup::byStackId);
  }

  @Override
  public RuntimeException notFound() {
    return new NotFoundException();
  }
}
