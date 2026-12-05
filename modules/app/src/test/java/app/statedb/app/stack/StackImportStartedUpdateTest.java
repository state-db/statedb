package app.statedb.app.stack;

import static org.junit.jupiter.api.Assertions.assertThrows;

import app.statedb.app.DatabaseTest;
import app.statedb.persistence.lock.StackLockedException;
import app.statedb.persistence.stack.StackImporter;
import app.statedb.persistence.update.StackUpdate;
import app.statedb.persistence.update.StackUpdateStarter;
import app.statedb.persistence.update.StartUpdateRequest;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

@QuarkusTest
class StackImportStartedUpdateTest extends DatabaseTest {

  @Inject StackUpdateStarter starter;
  @Inject StackImporter importer;
  @Inject ObjectMapper mapper;

  // The started update takes the lower version but would apply after the import, so the import's
  // version would no longer export the stack's latest state.
  @Test
  void importWaitsForAStartedUpdateThatHasNoLeaseYet() throws Exception {
    UUID stackId = db.seedStack("import-started-org").stackId();
    starter.start(
        stackId,
        StackUpdate.Kind.UPDATE,
        null,
        null,
        UUID.randomUUID().toString(),
        new StartUpdateRequest(Map.of(), Map.of(), Map.of(), "test", "yaml", "v3.242.0", "test"));

    assertThrows(
        StackLockedException.class,
        () ->
            importer.importDeployment(stackId, null, null, mapper.readTree("{\"resources\":[]}")));
  }
}
