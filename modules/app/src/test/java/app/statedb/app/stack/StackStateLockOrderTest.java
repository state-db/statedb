package app.statedb.app.stack;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import app.statedb.app.DatabaseTest;
import app.statedb.app.Races;
import app.statedb.persistence.stack.Stack;
import app.statedb.persistence.stack.StackImporter;
import app.statedb.persistence.stack.StackRef;
import app.statedb.persistence.stack.StackRenamer;
import app.statedb.persistence.stack.StackState;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import jakarta.persistence.LockModeType;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Lease-less stack writers must lock {@code stack_state} before {@code stacks}, like lease
 * acquisition, or the two deadlock.
 */
@QuarkusTest
class StackStateLockOrderTest extends DatabaseTest {

  private static final String ORG = "lock-order-org";

  @Inject StackImporter importer;
  @Inject StackRenamer renamer;
  @Inject ObjectMapper mapper;

  @Test
  void importDoesNotDeadlockWithStateThenStackWriter() throws Exception {
    StackRef ref = db.seedStack(ORG);

    UUID updateId =
        Races.holdThenContend(
            em,
            () -> lockState(ref.stackId()),
            "%stack_state%",
            () ->
                importer.importDeployment(
                    ref.stackId(), null, null, mapper.readTree("{\"resources\":[]}")),
            () -> touchStack(ref.stackId()));

    assertNotNull(updateId);
  }

  @Test
  void renameDoesNotDeadlockWithStateThenStackWriter() throws Exception {
    StackRef ref = db.seedStack(ORG);

    Races.holdThenContend(
        em,
        () -> lockState(ref.stackId()),
        "%stack_state%",
        () -> renamer.rename(ref, "renamed", null, null, null),
        () -> touchStack(ref.stackId()));

    assertEquals("renamed", Stack.<Stack>findById(ref.stackId()).name);
  }

  private static void lockState(UUID stackId) {
    StackState.find("stackId", stackId).withLock(LockModeType.PESSIMISTIC_WRITE).singleResult();
  }

  // The stacks write lease acquisition makes after taking the stack_state lock.
  private static void touchStack(UUID stackId) {
    Stack.update("activeUpdateId = null where id = ?1", stackId);
  }
}
