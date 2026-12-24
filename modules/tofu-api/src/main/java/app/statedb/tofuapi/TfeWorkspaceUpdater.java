package app.statedb.tofuapi;

import app.statedb.persistence.auth.AuthenticatedPrincipal;
import app.statedb.persistence.authz.AuthorizationDeniedException;
import app.statedb.persistence.authz.CurrentPrincipal;
import app.statedb.persistence.authz.StackReadAuthorizer;
import app.statedb.persistence.stack.Project;
import app.statedb.persistence.stack.StackRef;
import app.statedb.persistence.stack.StackRefResolver;
import app.statedb.persistence.tofu.TofuIds;
import app.statedb.persistence.tofu.TofuProjectWriter;
import app.statedb.persistence.tofu.TofuWorkspaceMover;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import jakarta.ws.rs.NotFoundException;

/** Applies a workspace {@code PATCH}. */
@ApplicationScoped
public class TfeWorkspaceUpdater {

  @Inject CurrentPrincipal currentPrincipal;
  @Inject StackReadAuthorizer readAuthorizer;
  @Inject TofuWorkspaceMover mover;
  @Inject TofuProjectWriter projects;
  @Inject StackRefResolver resolver;

  @Transactional
  public StackRef update(StackRef loaded, String body) {
    JsonNode data = JsonApi.read(body).path("data");
    TfeWorkspaceSettings.check(data);
    // The tfe provider sends the name with every update; a different one would be a rename.
    String name = data.path("attributes").path("name").asText("");
    if (!name.isEmpty() && !name.equals(loaded.stackName())) {
      throw JsonApi.failure(
          422, "unsupported workspace setting", "renaming a workspace is not supported");
    }
    JsonNode project = data.path("relationships").path("project").path("data");
    String projectId = project.path("id").asText("");
    if (projectId.isBlank()) {
      return loaded;
    }
    // Authorize what the lock protects, so a concurrent move or rename cannot change it first.
    projects.lock(loaded.orgId());
    StackRef ref = resolver.resolveByStackId(loaded.stackId()).orElseThrow(NotFoundException::new);
    Project target =
        TofuIds.parseProject(projectId)
            .flatMap(id -> TofuProjectWriter.find(ref.orgId(), id))
            .orElseThrow(() -> JsonApi.failure(422, "project not found", projectId));
    // Compare names, not a loaded Stack, which the bulk move would leave stale for the response.
    if (target.name.equals(ref.projectName())) {
      return ref;
    }
    AuthenticatedPrincipal principal = currentPrincipal.get();
    if (!readAuthorizer.permits(ref, principal, "stack:Rename")
        || !principal.reaches(ref.projectName(), ref.stackName())
        || !principal.reaches(target.name, ref.stackName())) {
      throw new AuthorizationDeniedException("stack:Rename");
    }
    mover.move(ref, target);
    return resolver.resolveByStackId(ref.stackId()).orElseThrow();
  }
}
