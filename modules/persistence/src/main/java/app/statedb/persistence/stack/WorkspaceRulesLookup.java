package app.statedb.persistence.stack;

import app.statedb.persistence.tofu.TofuWorkspaceRules;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

/** Resolves the {@link WorkspaceRules} for a workspace kind. */
@ApplicationScoped
public class WorkspaceRulesLookup {

  @Inject PulumiWorkspaceRules pulumi;
  @Inject TofuWorkspaceRules tofu;

  public WorkspaceRules forKind(Workspace.Kind kind) {
    return switch (kind) {
      case pulumi -> pulumi;
      case tofu -> tofu;
    };
  }

  /** The rules for a stack's workspace. */
  public WorkspaceRules forStack(StackRef ref) {
    return forKind(ref.kind());
  }
}
