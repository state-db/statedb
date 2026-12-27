package app.statedb.persistence.tofu;

import app.statedb.persistence.audit.AuditAction;
import app.statedb.persistence.audit.AuditDetail;
import app.statedb.persistence.audit.AuditLog;
import app.statedb.persistence.audit.AuditTarget;
import app.statedb.persistence.stack.Project;
import app.statedb.persistence.stack.Stack;
import app.statedb.persistence.stack.StackRef;
import app.statedb.persistence.stack.Workspace;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;

/** Moves a Terraform workspace to another Terraform project. */
@ApplicationScoped
public class TofuWorkspaceMover {

  @Inject TofuProjectWriter projects;
  @Inject AuditLog audit;

  /** Moves the workspace; a move to its own project changes nothing and records nothing. */
  @Transactional
  public void move(StackRef workspace, Project target) {
    if (workspace.kind() != Workspace.Kind.tofu
        || target.kind != Workspace.Kind.tofu
        || !target.orgId.equals(workspace.orgId())) {
      throw new IllegalArgumentException("a workspace moves only between its org's projects");
    }
    projects.lock(workspace.orgId());
    int moved =
        Stack.update(
            "projectId = ?1 where id = ?2 and projectId <> ?1", target.id, workspace.stackId());
    if (moved > 0) {
      audit.record(
          AuditAction.WORKSPACE_MOVE,
          AuditTarget.stack(workspace),
          AuditDetail.of("from", workspace.projectName(), "to", target.name));
    }
  }
}
