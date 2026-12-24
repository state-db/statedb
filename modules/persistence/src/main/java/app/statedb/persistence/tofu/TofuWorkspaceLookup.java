package app.statedb.persistence.tofu;

import app.statedb.persistence.stack.StackRef;
import app.statedb.persistence.stack.StackRefResolver;
import app.statedb.persistence.stack.Workspace;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.util.Optional;
import java.util.UUID;

/** Resolves Terraform workspaces. */
@ApplicationScoped
public class TofuWorkspaceLookup {

  @Inject StackRefResolver resolver;

  public Optional<StackRef> byName(String orgName, String workspaceName) {
    return resolver.resolve(orgName, Workspace.TOFU_PATH_PROJECT, workspaceName);
  }

  /** The stack behind a workspace id, only when it is a Terraform workspace. */
  public Optional<StackRef> byStackId(UUID stackId) {
    return resolver.resolveByStackId(stackId).filter(ref -> ref.kind() == Workspace.Kind.tofu);
  }
}
