package app.statedb.persistence.drift;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import app.statedb.persistence.update.StackUpdate;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class DriftStatusTest {

  private static final Instant NOW = Instant.parse("2026-12-18T12:00:00Z");
  private static final Duration WEEK = Duration.ofDays(7);

  @Test
  void noCheckIsUnknown() {
    DriftStatus status = DriftStatus.of(null, NOW, WEEK, null);
    assertEquals(DriftStatus.State.UNKNOWN, status.state());
    assertNull(status.checkedAt());
  }

  @Test
  void aCheckThatFoundNothingIsInSync() {
    DriftStatus status = DriftStatus.of(check(true, 0, 0, Duration.ofHours(1)), NOW, WEEK, null);
    assertEquals(DriftStatus.State.IN_SYNC, status.state());
  }

  @Test
  void aCheckThatFoundResourcesOrOutputsIsDrifted() {
    DriftStatus resources = DriftStatus.of(check(true, 3, 0, Duration.ofHours(1)), NOW, WEEK, null);
    assertEquals(DriftStatus.State.DRIFTED, resources.state());
    assertEquals(3, resources.resources());
    assertNull(resources.checkVersion());
    DriftStatus outputs = DriftStatus.of(check(true, 0, 1, Duration.ofHours(1)), NOW, WEEK, null);
    assertEquals(DriftStatus.State.DRIFTED, outputs.state());
    assertEquals(1, outputs.outputs());
  }

  @Test
  void aCheckOlderThanTheWindowIsUnknown() {
    StackUpdate stale = check(true, 3, 0, WEEK.plusMinutes(1));
    DriftStatus status = DriftStatus.of(stale, NOW, WEEK, null);
    assertEquals(DriftStatus.State.UNKNOWN, status.state());
    assertEquals(stale.endedAt, status.checkedAt());
    assertEquals(stale.id, status.checkId());
  }

  @Test
  void anAppliedRefreshWritesWhatItFoundSoTheStackIsInSync() {
    StackUpdate applied = check(false, 0, 0, Duration.ofHours(1));
    applied.driftedResources = null;
    applied.driftedOutputs = null;
    applied.version = 4;
    DriftStatus status = DriftStatus.of(applied, NOW, WEEK, null);
    assertEquals(DriftStatus.State.IN_SYNC, status.state());
    assertEquals(4, status.checkVersion());
  }

  @Test
  void aCheckThatFoundDriftIsUnknownOnceLaterStateWasWritten() {
    StackUpdate found = check(true, 3, 0, Duration.ofHours(2));
    DriftStatus status = DriftStatus.of(found, NOW, WEEK, NOW.minus(Duration.ofHours(1)));
    assertEquals(DriftStatus.State.UNKNOWN, status.state());
    assertEquals(found.id, status.checkId());
    assertEquals(0, status.resources());
    DriftStatus before = DriftStatus.of(found, NOW, WEEK, NOW.minus(Duration.ofHours(3)));
    assertEquals(DriftStatus.State.DRIFTED, before.state());
  }

  @Test
  void aCleanCheckStaysInSyncAfterLaterStateWasWritten() {
    DriftStatus status =
        DriftStatus.of(
            check(true, 0, 0, Duration.ofHours(2)), NOW, WEEK, NOW.minus(Duration.ofHours(1)));
    assertEquals(DriftStatus.State.IN_SYNC, status.state());
  }

  private static StackUpdate check(boolean dryRun, int resources, int outputs, Duration age) {
    StackUpdate update = new StackUpdate();
    update.id = UUID.randomUUID();
    update.kind = StackUpdate.Kind.REFRESH;
    update.status = StackUpdate.Status.SUCCEEDED;
    update.dryRun = dryRun;
    update.driftedResources = resources;
    update.driftedOutputs = outputs;
    update.endedAt = NOW.minus(age);
    return update;
  }
}
