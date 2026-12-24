package app.statedb.persistence.tofu;

import app.statedb.persistence.PersistenceIds;
import app.statedb.persistence.audit.AuditAction;
import app.statedb.persistence.audit.AuditDetail;
import app.statedb.persistence.audit.AuditEvent;
import app.statedb.persistence.audit.AuditLog;
import app.statedb.persistence.lock.LeaseTokenHasher;
import app.statedb.persistence.lock.StackLock;
import app.statedb.persistence.stack.StackState;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.transaction.Transactional;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** Terraform workspace locks: a {@code stack_locks} row with no update and no practical expiry. */
@ApplicationScoped
public class TofuWorkspaceLock {

  @Inject AuditLog audit;

  public enum UnlockOutcome {
    UNLOCKED,
    NOT_LOCKED,
    HELD_BY_OTHER
  }

  public enum ForceUnlockOutcome {
    UNLOCKED,
    NOT_LOCKED,
    FORBIDDEN
  }

  @Inject EntityManager em;

  public static String holder(UUID userId) {
    return "user:" + userId;
  }

  /** Returns false when the workspace already holds a live lock or an active Pulumi update. */
  @Transactional
  public boolean lock(UUID stackId, UUID userId) {
    lockStackState(stackId);
    UUID activeUpdate =
        em.createQuery("select s.activeUpdateId from Stack s where s.id = :id", UUID.class)
            .setParameter("id", stackId)
            .getSingleResult();
    if (activeUpdate != null) {
      return false;
    }
    // ON CONFLICT is not expressible in HQL; an expired lease is replaced in place.
    return !em.createNativeQuery(
            """
            INSERT INTO stack_locks (
                id, stack_id, update_id, locked_by,
                lock_token_hash, locked_at, expires_at, max_expires_at, heartbeat_at)
            VALUES (?1, ?2, NULL, ?3, ?4, now(),
                    now() + interval '100 years', now() + interval '100 years', now())
            ON CONFLICT (stack_id) DO UPDATE
               SET id = EXCLUDED.id,
                   update_id = NULL,
                   locked_by = EXCLUDED.locked_by,
                   lock_token_hash = EXCLUDED.lock_token_hash,
                   locked_at = EXCLUDED.locked_at,
                   expires_at = EXCLUDED.expires_at,
                   max_expires_at = EXCLUDED.max_expires_at,
                   heartbeat_at = EXCLUDED.heartbeat_at
             WHERE stack_locks.expires_at < now()
            RETURNING id
            """)
        .setParameter(1, PersistenceIds.newId())
        .setParameter(2, stackId)
        .setParameter(3, holder(userId))
        .setParameter(4, LeaseTokenHasher.hash(UUID.randomUUID()))
        .getResultList()
        .isEmpty();
  }

  @Transactional
  public UnlockOutcome unlock(UUID stackId, UUID userId) {
    lockStackState(stackId);
    Optional<StackLock> lock = current(stackId);
    if (lock.isEmpty()) {
      return UnlockOutcome.NOT_LOCKED;
    }
    if (!holder(userId).equals(lock.get().lockedBy)) {
      return UnlockOutcome.HELD_BY_OTHER;
    }
    lock.get().delete();
    return UnlockOutcome.UNLOCKED;
  }

  /** Removes the live Terraform lock. */
  @Transactional
  public ForceUnlockOutcome forceUnlock(UUID stackId, UUID userId, boolean mayBreakOthers) {
    lockStackState(stackId);
    Optional<StackLock> lock = current(stackId);
    if (lock.isEmpty()) {
      return ForceUnlockOutcome.NOT_LOCKED;
    }
    boolean own = holder(userId).equals(lock.get().lockedBy);
    var detail =
        AuditDetail.of("lockId", lock.get().id, "lockedBy", lock.get().lockedBy, "own", own);
    if (!own && !mayBreakOthers) {
      audit.record(
          audit.actor(),
          AuditAction.LOCK_FORCE_UNLOCK,
          AuditEvent.Outcome.denied,
          audit.stack(stackId),
          detail);
      return ForceUnlockOutcome.FORBIDDEN;
    }
    StackLock.delete("id", lock.get().id);
    audit.record(AuditAction.LOCK_FORCE_UNLOCK, audit.stack(stackId), detail);
    return ForceUnlockOutcome.UNLOCKED;
  }

  /** The live Terraform lock, if any. Pulumi leases are not Terraform locks. */
  public Optional<StackLock> current(UUID stackId) {
    return StackLock.<StackLock>find(
            "stackId = ?1 and updateId is null and expiresAt > ?2", stackId, Instant.now())
        .firstResultOptional();
  }

  public boolean isLocked(UUID stackId) {
    return StackLock.count("stackId = ?1 and expiresAt > ?2", stackId, Instant.now()) > 0;
  }

  // Same serialization point as lease acquisition, compaction, and state writes.
  private static void lockStackState(UUID stackId) {
    StackState.find("stackId", stackId).withLock(LockModeType.PESSIMISTIC_WRITE).firstResult();
  }

  /** Used by state writes, which must run while the caller holds the lock. */
  boolean heldBy(UUID stackId, UUID userId) {
    return current(stackId).map(l -> holder(userId).equals(l.lockedBy)).orElse(false);
  }
}
