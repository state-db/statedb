package app.statedb.persistence.stack;

import app.statedb.persistence.audit.AuditAction;
import app.statedb.persistence.audit.AuditDetail;
import app.statedb.persistence.audit.AuditLog;
import app.statedb.persistence.audit.AuditTarget;
import app.statedb.persistence.lock.StackLockedException;
import app.statedb.persistence.policy.PolicySetCache;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;
import java.util.UUID;

/** Deletes a stack by deleting its workspace row and relying on DB-side cascade for child rows. */
@ApplicationScoped
public class StackDeleter {

  @Inject EntityManager em;
  @Inject PolicySetCache policySetCache;
  @Inject WorkspaceRulesLookup workspaceRules;
  @Inject AuditLog audit;

  @Transactional
  public void delete(StackRef ref, boolean force) {
    // Stack deletion cascades through snapshots and every other state table. Serialize it at the
    // same row used by lease acquisition and compaction, then inspect active_update_id while that
    // lock is held so a new update cannot start between the guard and the workspace delete.
    if (StackRowLocks.lockState(ref.stackId()).isEmpty()) {
      return;
    }

    // Keep Stack out of the persistence context: hydrating its read-only Workspace association
    // before the bulk parent delete makes Hibernate reject the DB-side cascade at flush time.
    UUID activeUpdateId =
        em.createQuery("select s.activeUpdateId from Stack s where s.id = :stackId", UUID.class)
            .setParameter("stackId", ref.stackId())
            .getSingleResult();
    // Pulumi's forced removal is the explicit escape hatch for abandoning managed resources and
    // an active operation. The state-row lock still serializes its cascading delete with lease
    // acquisition and compaction.
    WorkspaceRules rules = workspaceRules.forStack(ref);
    if (!force && rules.lockedForDelete(ref, activeUpdateId)) {
      throw new StackLockedException(ref.stackId());
    }

    if (!force && rules.hasResources(ref)) {
      throw new StackNotEmptyException(
          ref.orgName(), ref.projectName(), ref.stackName(), rules.kind());
    }

    policySetCache.reloadAfterCommit();
    Workspace.deleteById(ref.workspaceId());
    audit.record(AuditAction.STACK_DELETE, AuditTarget.stack(ref), AuditDetail.of("force", force));
  }
}
