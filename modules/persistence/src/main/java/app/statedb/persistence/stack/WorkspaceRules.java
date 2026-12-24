package app.statedb.persistence.stack;

import java.util.UUID;

/** Rules that differ between a Pulumi stack and a Terraform workspace. */
public interface WorkspaceRules {

  Workspace.Kind kind();

  /** Whether the state manages resources, or may: unreadable state counts as managing some. */
  boolean hasResources(StackRef ref);

  /** Whether an operation holds the stack, given its active update read under the state lock. */
  boolean lockedForDelete(StackRef ref, UUID activeUpdateId);
}
