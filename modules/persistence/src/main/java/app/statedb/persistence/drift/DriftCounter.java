package app.statedb.persistence.drift;

import app.statedb.persistence.events.StoredEvent;
import app.statedb.persistence.events.UpdateEventReader;
import app.statedb.persistence.report.ReportLimits;
import app.statedb.persistence.report.RunChangeDeriver;
import app.statedb.persistence.report.RunChanges;
import app.statedb.persistence.update.StackUpdate;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Counts what a Pulumi refresh found changed outside Pulumi, which makes it a drift check. */
@ApplicationScoped
public class DriftCounter {

  private static final int MAX_EVENTS = 50_000;

  /** CLI flags, as Pulumi records them in the update's environment, that refresh only part. */
  private static final Set<String> PARTIAL_FLAGS =
      Set.of("pulumi.flag.target", "pulumi.flag.exclude");

  @Inject UpdateEventReader events;
  @Inject RunChangeDeriver deriver;

  /** Sets the drift counts of a whole-stack refresh that ends in {@code terminal} with success. */
  public void countIfCheck(StackUpdate update, StackUpdate.Status terminal) {
    if (update.kind != StackUpdate.Kind.REFRESH
        || terminal != StackUpdate.Status.SUCCEEDED
        || partial(update.metadata)) {
      return;
    }
    if (!update.dryRun) {
      update.driftedResources = 0;
      update.driftedOutputs = 0;
      return;
    }
    UpdateEventReader.EventStream stream = events.stream(update.stackId, update.id, MAX_EVENTS);
    // A failed event upload is only logged, so a cut-off or gapped stream could miss drift.
    if (stream.truncated() || !complete(stream.events())) {
      return;
    }
    RunChanges changes =
        deriver.derive(stream.events(), ReportLimits.defaults().maxSecretScanDepth(), true);
    update.driftedResources = changes.changed().size();
    update.driftedOutputs = changedOutputs(changes);
  }

  /** Outputs whose value changed. */
  public static int changedOutputs(RunChanges changes) {
    return (int) changes.outputs().stream().filter(o -> !"same".equals(o.kind())).count();
  }

  private static boolean partial(Map<String, Object> metadata) {
    return metadata != null
        && metadata.get("environment") instanceof Map<?, ?> environment
        && PARTIAL_FLAGS.stream().anyMatch(environment::containsKey);
  }

  /** Every event from the first, which the CLI numbers 0, through the closing summary. */
  static boolean complete(List<StoredEvent> stream) {
    boolean summarized = false;
    for (int i = 0; i < stream.size(); i++) {
      if (stream.get(i).sequence() != i) {
        return false;
      }
      summarized |= "summary".equals(stream.get(i).kind());
    }
    return summarized;
  }
}
