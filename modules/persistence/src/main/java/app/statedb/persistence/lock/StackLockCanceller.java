package app.statedb.persistence.lock;

import app.statedb.persistence.audit.AuditAction;
import app.statedb.persistence.audit.AuditDetail;
import app.statedb.persistence.audit.AuditLog;
import app.statedb.persistence.stack.Stack;
import app.statedb.persistence.stack.StackRowLocks;
import app.statedb.persistence.update.StackUpdate;
import app.statedb.persistence.vcs.ReportDeliveryWorker;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import java.time.Instant;
import java.util.UUID;

/**
 * Releases stack update locks, transitions live updates to {@code cancelled}, and clears
 * active_update_id.
 *
 * <p>The public methods preserve the caller's identity boundary: graceful cancellation must name
 * the authenticated lease row, while forced cancellation names the update or displayed lock
 * selected by an authorized non-holder. Each takes the {@code stack_state} row lock first, as every
 * other update writer does, so it never acts on a status another writer is changing.
 */
@ApplicationScoped
public class StackLockCanceller {

  @Inject ReportDeliveryWorker reportDeliveryWorker;
  @Inject AuditLog audit;

  @Transactional
  public void gracefulCancel(UUID leaseId, UUID stackId, UUID updateId) {
    StackRowLocks.lockState(stackId);
    long deleted =
        StackLock.delete("id = ?1 and stackId = ?2 and updateId = ?3", leaseId, stackId, updateId);
    if (deleted == 0) {
      throw new StackLockedException(stackId);
    }

    markCancelled(stackId, updateId);
  }

  @Transactional
  public boolean forceCancelUpdate(UUID stackId, UUID updateId) {
    StackRowLocks.lockState(stackId);
    StackUpdate u = StackUpdate.findById(updateId);
    if (u == null || !stackId.equals(u.stackId)) {
      return false;
    }

    StackLock.delete("stackId = ?1 and updateId = ?2", stackId, updateId);
    audit.record(
        AuditAction.UPDATE_CANCEL,
        audit.stack(stackId),
        AuditDetail.of(
            "updateId", updateId, "kind", u.kind.wireValue(), "status", u.status.wireValue()));
    markCancelled(u, stackId, updateId);
    return true;
  }

  @Transactional
  public boolean forceCancelLock(UUID stackId, UUID lockId) {
    StackRowLocks.lockState(stackId);
    StackLock lock =
        StackLock.<StackLock>find("id = ?1 and stackId = ?2", lockId, stackId).firstResult();
    if (lock == null) {
      return false;
    }

    UUID updateId = lock.updateId;
    StackLock.delete("id = ?1 and stackId = ?2", lockId, stackId);
    audit.record(
        AuditAction.LOCK_FORCE_UNLOCK,
        audit.stack(stackId),
        AuditDetail.of("lockId", lockId, "lockedBy", lock.lockedBy, "updateId", updateId));
    // A Terraform workspace lock has no update to cancel.
    if (updateId != null) {
      markCancelled(stackId, updateId);
    }
    return true;
  }

  private void markCancelled(UUID stackId, UUID updateId) {
    StackUpdate u = StackUpdate.findById(updateId);
    if (u == null || !stackId.equals(u.stackId)) {
      return;
    }
    markCancelled(u, stackId, updateId);
  }

  private void markCancelled(StackUpdate u, UUID stackId, UUID updateId) {
    if (u.status == StackUpdate.Status.IN_PROGRESS) {
      u.status = StackUpdate.Status.CANCELLED;
      u.endedAt = Instant.now();
      reportDeliveryWorker.enqueue(u);
    }
    Stack.clearActiveUpdate(stackId, updateId, false);
  }
}
