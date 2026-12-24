package app.statedb.persistence.tofu;

import app.statedb.persistence.audit.AuditAction;
import app.statedb.persistence.audit.AuditDetail;
import app.statedb.persistence.audit.AuditEvent;
import app.statedb.persistence.audit.AuditLog;
import app.statedb.persistence.audit.AuditTarget;
import app.statedb.persistence.stack.Stack;
import app.statedb.persistence.stack.Workspace;
import app.statedb.persistence.stack.WorkspaceDirectoryFinder;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

/** Records a workspace's repository and directory as the {@code vcs:*} tags the console reads. */
@ApplicationScoped
public class TofuWorkspaceRepository {

  @Inject AuditLog audit;

  public static final String KIND = "vcs:kind";
  public static final String OWNER = "vcs:owner";
  public static final String REPO = "vcs:repo";
  public static final String ROOT = "vcs:root";
  public static final String GITHUB = "github.com";

  private static final Pattern REPOSITORY =
      Pattern.compile("[A-Za-z0-9](?:[A-Za-z0-9-]{0,38})/[A-Za-z0-9._-]{1,100}");

  /** Whether {@code repository} is {@code owner/name}. */
  public static boolean isRepository(String repository) {
    return repository != null && REPOSITORY.matcher(repository).matches();
  }

  /** Links the workspace to {@code owner/name} on {@code host} at {@code root}. */
  @Transactional
  public void link(UUID stackId, String host, String repository, String root) {
    if (!isRepository(repository)) {
      throw new IllegalArgumentException("repository must be owner/name");
    }
    String[] parts = repository.split("/", 2);
    Stack stack = workspace(stackId);
    Map<String, String> tags = tagsOf(stack);
    tags.put(KIND, host != null ? host : tags.getOrDefault(KIND, GITHUB));
    tags.put(OWNER, parts[0]);
    tags.put(REPO, parts[1]);
    String normalized = WorkspaceDirectoryFinder.normalizeVcsRoot(root);
    if (normalized == null) {
      tags.remove(ROOT);
    } else {
      tags.put(ROOT, normalized);
    }
    if (!tags.equals(tagsOf(stack))) {
      audit.record(
          AuditAction.REPOSITORY_SET,
          workspaceTarget(stack),
          AuditDetail.of("repository", repository, "root", normalized));
    }
    // Reassigned, not mutated in place, so the JSON column is dirty-checked.
    stack.tags = tags;
  }

  /** Clears the workspace's repository and directory. */
  @Transactional
  public void unlink(UUID stackId) {
    Stack stack = workspace(stackId);
    Map<String, String> tags = tagsOf(stack);
    List.of(KIND, OWNER, REPO, ROOT).forEach(tags::remove);
    if (!tags.equals(tagsOf(stack))) {
      audit.record(
          AuditAction.REPOSITORY_CLEAR,
          workspaceTarget(stack),
          AuditDetail.of(
              "repository",
              stack.tags.containsKey(OWNER)
                  ? stack.tags.get(OWNER) + "/" + stack.tags.get(REPO)
                  : null,
              "root",
              stack.tags.get(ROOT)));
    }
    stack.tags = tags;
  }

  private static AuditTarget workspaceTarget(Stack stack) {
    return new AuditTarget(
        AuditEvent.TargetKind.workspace, stack.id, stack.name, stack.orgId, null);
  }

  private static Stack workspace(UUID stackId) {
    Stack stack = Stack.findById(stackId);
    if (stack == null || stack.kind != Workspace.Kind.tofu) {
      throw new IllegalArgumentException("not a Terraform workspace");
    }
    return stack;
  }

  private static Map<String, String> tagsOf(Stack stack) {
    return stack.tags == null ? new HashMap<>() : new HashMap<>(stack.tags);
  }
}
