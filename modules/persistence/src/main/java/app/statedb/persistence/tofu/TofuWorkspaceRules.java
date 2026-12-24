package app.statedb.persistence.tofu;

import app.statedb.persistence.lock.StackLock;
import app.statedb.persistence.stack.StackRef;
import app.statedb.persistence.stack.Workspace;
import app.statedb.persistence.stack.WorkspaceRules;
import jakarta.enterprise.context.ApplicationScoped;
import java.util.UUID;

/** {@link WorkspaceRules} for a Terraform or OpenTofu workspace, whose state is its uploads. */
@ApplicationScoped
public class TofuWorkspaceRules implements WorkspaceRules {

  @Override
  public Workspace.Kind kind() {
    return Workspace.Kind.tofu;
  }

  @Override
  public boolean hasResources(StackRef ref) {
    // Unreadable (encrypted) state has no count and may still manage resources.
    return TofuStateVersion.currentHead(ref.stackId())
        .map(v -> v.resourceCount() == null || v.resourceCount() > 0)
        .orElse(false);
  }

  @Override
  public boolean lockedForDelete(StackRef ref, UUID activeUpdateId) {
    return activeUpdateId != null
        || StackLock.count("stackId = ?1 and expiresAt > current_timestamp", ref.stackId()) > 0;
  }
}
