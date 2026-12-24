package app.statedb.persistence.drift;

import app.statedb.persistence.update.StackUpdate;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/** A stack's drift, from its latest whole-stack refresh that has counts. */
public record DriftStatus(
    State state,
    int resources,
    int outputs,
    Instant checkedAt,
    UUID checkId,
    Integer checkVersion) {

  public enum State {
    IN_SYNC("in-sync"),
    DRIFTED("drifted"),
    UNKNOWN("unknown");

    private final String wireValue;

    State(String wireValue) {
      this.wireValue = wireValue;
    }

    public String wireValue() {
      return wireValue;
    }
  }

  public static final DriftStatus NEVER_CHECKED =
      new DriftStatus(State.UNKNOWN, 0, 0, null, null, null);

  /** The status {@code latest} gives at {@code now}; stale past the window or a later write. */
  public static DriftStatus of(
      StackUpdate latest, Instant now, Duration window, Instant lastWriteAt) {
    if (latest == null || latest.endedAt == null) {
      return NEVER_CHECKED;
    }
    Integer version = latest.dryRun ? null : latest.version;
    if (latest.endedAt.isBefore(now.minus(window))) {
      return new DriftStatus(State.UNKNOWN, 0, 0, latest.endedAt, latest.id, version);
    }
    if (!latest.dryRun) {
      return new DriftStatus(State.IN_SYNC, 0, 0, latest.endedAt, latest.id, version);
    }
    int resources = latest.driftedResources == null ? 0 : latest.driftedResources;
    int outputs = latest.driftedOutputs == null ? 0 : latest.driftedOutputs;
    if (resources + outputs > 0 && lastWriteAt != null && lastWriteAt.isAfter(latest.endedAt)) {
      return new DriftStatus(State.UNKNOWN, 0, 0, latest.endedAt, latest.id, null);
    }
    return new DriftStatus(
        resources + outputs > 0 ? State.DRIFTED : State.IN_SYNC,
        resources,
        outputs,
        latest.endedAt,
        latest.id,
        null);
  }
}
