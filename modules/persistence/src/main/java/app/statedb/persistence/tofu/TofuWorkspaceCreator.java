package app.statedb.persistence.tofu;

import app.statedb.persistence.auth.StackScope;
import app.statedb.persistence.authz.AuthorizationDeniedException;
import app.statedb.persistence.stack.Project;
import app.statedb.persistence.stack.StackCreator;
import app.statedb.persistence.stack.StackRef;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;
import java.util.UUID;

/** Creates a Terraform workspace as a {@code tofu} stack in a Terraform project. */
@ApplicationScoped
public class TofuWorkspaceCreator {

  @Inject StackCreator stackCreator;

  @Inject TofuProjectWriter projects;

  @Inject EntityManager em;

  /** Creates the workspace in {@code project}, or the organization's default project when null. */
  @Transactional
  public StackRef create(
      UUID orgId, String orgName, Project project, String workspaceName, StackScope scope) {
    projects.lock(orgId);
    Project target = project == null ? projects.defaultProject(orgId) : current(orgId, project.id);
    // Refuse before the name check, so a workspace hidden from the token is not revealed as taken.
    if (!scope.includes(target.name, workspaceName)) {
      throw new AuthorizationDeniedException("stack:Create");
    }
    return stackCreator.createInProject(target, orgName, workspaceName);
  }

  private Project current(UUID orgId, UUID projectId) {
    Project found =
        TofuProjectWriter.find(orgId, projectId)
            .orElseThrow(
                () ->
                    new TofuProjectException(
                        TofuProjectException.Reason.NOT_FOUND, "project not found"));
    // The caller's transaction may hold the row as it was read before the lock.
    em.refresh(found);
    return found;
  }
}
