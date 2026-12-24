package app.statedb.persistence.stack;

import app.statedb.persistence.lock.StackLockedException;
import app.statedb.persistence.update.StackUpdate;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;

/**
 * Takes a stack's row locks in the order every stack writer uses: {@code stack_state}, then {@code
 * stacks}. See design/pulumi-state-lifecycle.md.
 */
public final class StackRowLocks {

  public record Locked(StackState state, Stack stack) {}

  private StackRowLocks() {}

  /** Locks the stack's {@code stack_state} row; empty if the stack is gone. */
  public static Optional<StackState> lockState(UUID stackId) {
    return StackState.<StackState>find("stackId", stackId)
        .withLock(LockModeType.PESSIMISTIC_WRITE)
        .firstResultOptional();
  }

  /** Share-locks {@code stack_state}, so a historical read waits out the writers it replays. */
  public static Optional<StackState> shareState(UUID stackId) {
    return StackState.<StackState>find("stackId", stackId)
        .withLock(LockModeType.PESSIMISTIC_READ)
        .firstResultOptional();
  }

  /** Locks the {@code stack_state} row and returns its {@code journal_seq} without loading it. */
  public static long lockJournalSeq(UUID stackId) {
    // Native: journal appends are the hot path and update stack_state with native SQL afterwards.
    return ((Number)
            StackState.getEntityManager()
                .createNativeQuery(
                    "SELECT journal_seq FROM stack_state WHERE stack_id = ?1 FOR UPDATE")
                .setParameter(1, stackId)
                .getSingleResult())
        .longValue();
  }

  /** Locks {@code stack_state}, then {@code stacks}; empty if the stack is gone. */
  public static Optional<Locked> lockStateThenStack(UUID stackId) {
    return lockState(stackId)
        .map(
            state ->
                new Locked(
                    state,
                    Stack.<Stack>find("id", stackId)
                        .withLock(LockModeType.PESSIMISTIC_WRITE)
                        .singleResult()));
  }

  /**
   * {@link #lockStateThenStack}, rejecting a stack with an update that is active or started but not
   * yet leased.
   */
  public static Optional<Locked> lockIdle(UUID stackId) {
    Optional<Locked> locked = lockStateThenStack(stackId);
    if (locked.isPresent()
        && (locked.get().stack().activeUpdateId != null
            || StackUpdate.count(
                    "stackId = ?1 and status = ?2", stackId, StackUpdate.Status.IN_PROGRESS)
                > 0)) {
      throw new StackLockedException(stackId);
    }
    return locked;
  }
}
