package app.statedb.persistence.drift;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import app.statedb.persistence.events.StoredEvent;
import app.statedb.persistence.events.UpdateEventReader;
import app.statedb.persistence.report.RunChangeDeriver;
import app.statedb.persistence.update.StackUpdate;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class DriftCounterTest {

  private static final StoredEvent PRELUDE = event(0, "prelude");
  private static final StoredEvent SUMMARY = event(1, "summary");

  @Test
  void aCompleteCheckIsCounted() {
    StackUpdate check = refresh(true);
    counter(false, PRELUDE, SUMMARY).countIfCheck(check, StackUpdate.Status.SUCCEEDED);
    assertEquals(0, check.driftedResources);
    assertEquals(0, check.driftedOutputs);
  }

  @Test
  void aCheckWhoseEventsWereCutOffIsNotCounted() {
    StackUpdate check = refresh(true);
    counter(true, PRELUDE, SUMMARY).countIfCheck(check, StackUpdate.Status.SUCCEEDED);
    assertNull(check.driftedResources);
    assertNull(check.driftedOutputs);
  }

  @Test
  void aCheckMissingAnEventBatchIsNotCounted() {
    for (List<StoredEvent> stream :
        List.of(List.of(PRELUDE), List.of(SUMMARY), List.of(PRELUDE, event(2, "summary")))) {
      StackUpdate check = refresh(true);
      counter(false, stream.toArray(StoredEvent[]::new))
          .countIfCheck(check, StackUpdate.Status.SUCCEEDED);
      assertNull(check.driftedResources, stream.toString());
    }
  }

  @Test
  void aPartialRefreshIsNotCounted() {
    for (String flag : List.of("pulumi.flag.target", "pulumi.flag.exclude")) {
      for (boolean dryRun : List.of(true, false)) {
        StackUpdate check = refresh(dryRun);
        check.metadata = Map.of("environment", Map.of(flag, "set"));
        counter(false, PRELUDE, SUMMARY).countIfCheck(check, StackUpdate.Status.SUCCEEDED);
        assertNull(check.driftedResources, flag);
      }
    }
  }

  @Test
  void anAppliedRefreshCountsAsNoDrift() {
    StackUpdate refresh = refresh(false);
    counter(true).countIfCheck(refresh, StackUpdate.Status.SUCCEEDED);
    assertEquals(0, refresh.driftedResources);
    assertEquals(0, refresh.driftedOutputs);
  }

  @Test
  void aFailedRefreshIsNotCounted() {
    StackUpdate check = refresh(true);
    counter(false, PRELUDE, SUMMARY).countIfCheck(check, StackUpdate.Status.FAILED);
    assertNull(check.driftedResources);
  }

  private static StackUpdate refresh(boolean dryRun) {
    StackUpdate update = new StackUpdate();
    update.id = UUID.randomUUID();
    update.stackId = UUID.randomUUID();
    update.kind = StackUpdate.Kind.REFRESH;
    update.dryRun = dryRun;
    return update;
  }

  private static StoredEvent event(int sequence, String kind) {
    return new StoredEvent(sequence, kind, null, JsonNodeFactory.instance.objectNode());
  }

  private static DriftCounter counter(boolean truncated, StoredEvent... stream) {
    DriftCounter counter = new DriftCounter();
    counter.deriver = new RunChangeDeriver();
    counter.events =
        new UpdateEventReader() {
          @Override
          public EventStream stream(UUID stackId, UUID updateId, int maxEvents) {
            return new EventStream(List.of(stream), false, truncated);
          }
        };
    return counter;
  }
}
