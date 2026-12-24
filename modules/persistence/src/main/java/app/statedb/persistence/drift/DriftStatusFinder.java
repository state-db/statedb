package app.statedb.persistence.drift;

import app.statedb.persistence.events.UpdateEventReader;
import app.statedb.persistence.report.ReportLimits;
import app.statedb.persistence.report.RunChangeDeriver;
import app.statedb.persistence.report.RunChanges;
import app.statedb.persistence.update.StackUpdate;
import io.quarkus.panache.common.Parameters;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Reads each stack's latest drift check and the {@link DriftStatus} it gives. */
@ApplicationScoped
public class DriftStatusFinder {

  /** Native SQL for drifted stack {@code s}, binding {@code :driftSince}. */
  public static final String DRIFTED_SQL =
      """
      EXISTS (
        SELECT 1 FROM (
          SELECT d.dry_run, d.ended_at, d.drifted_resources, d.drifted_outputs
          FROM stack_updates d
          WHERE d.stack_id = s.id AND d.kind = 'refresh' AND d.status = 'succeeded'
            AND d.drifted_resources IS NOT NULL
          ORDER BY d.ended_at DESC, d.created_at DESC
          LIMIT 1
        ) ld
        WHERE ld.dry_run AND ld.ended_at >= :driftSince
          AND ld.drifted_resources + ld.drifted_outputs > 0
          AND NOT EXISTS (
            SELECT 1 FROM stack_updates w
            WHERE w.stack_id = s.id AND NOT w.dry_run AND w.status = 'succeeded'
              AND w.kind IN ('update', 'destroy', 'import', 'refresh')
              AND w.ended_at > ld.ended_at
          )
      )
      """;

  // A refresh without counts covered part of the stack, lost events, or predates drift checks.
  private static String check(String u) {
    return "%1$s.kind = :kind and %1$s.status = :status and %1$s.driftedResources is not null"
        .formatted(u);
  }

  @Inject DriftConfig config;
  @Inject UpdateEventReader events;
  @Inject RunChangeDeriver deriver;

  /** A stack's drift with what its latest check found, listed even once the check is stale. */
  public record DriftDetails(
      DriftStatus status, Duration window, RunChanges changes, boolean truncated) {}

  private static final int MAX_EVENTS = 50_000;

  /** The oldest check end time that still stands. */
  public Instant since(Instant now) {
    return now.minus(config.window());
  }

  public DriftStatus forStack(UUID stackId) {
    return forStacks(List.of(stackId)).getOrDefault(stackId, DriftStatus.NEVER_CHECKED);
  }

  /** Statuses by stack id; a stack never checked is absent. */
  public Map<UUID, DriftStatus> forStacks(Collection<UUID> stackIds) {
    Instant now = Instant.now();
    Map<UUID, DriftStatus> statuses = new HashMap<>();
    Map<UUID, Instant> writes = lastWrites(stackIds);
    latestChecks(stackIds)
        .forEach(
            (id, check) ->
                statuses.put(id, DriftStatus.of(check, now, config.window(), writes.get(id))));
    return statuses;
  }

  public DriftDetails details(UUID stackId) {
    Optional<StackUpdate> check = latestCheck(stackId);
    DriftStatus status =
        DriftStatus.of(
            check.orElse(null),
            Instant.now(),
            config.window(),
            lastWrites(List.of(stackId)).get(stackId));
    RunChanges changes = new RunChanges(List.of(), List.of(), List.of(), List.of());
    boolean truncated = false;
    if (check.isPresent() && found(check.get())) {
      UpdateEventReader.EventStream stream = events.stream(stackId, check.get().id, MAX_EVENTS);
      RunChanges all =
          deriver.derive(stream.events(), ReportLimits.defaults().maxSecretScanDepth(), true);
      changes =
          new RunChanges(
              all.changed(),
              List.of(),
              List.of(),
              all.outputs().stream().filter(o -> !"same".equals(o.kind())).toList());
      truncated = stream.truncated();
    }
    return new DriftDetails(status, config.window(), changes, truncated);
  }

  private static boolean found(StackUpdate check) {
    return check.dryRun
        && check.driftedResources != null
        && check.driftedResources + check.driftedOutputs > 0;
  }

  /** The stack's latest drift check, stale or not. */
  public Optional<StackUpdate> latestCheck(UUID stackId) {
    return Optional.ofNullable(latestChecks(List.of(stackId)).get(stackId));
  }

  /** When an applied run last wrote each stack's state; never-written stacks are absent. */
  private Map<UUID, Instant> lastWrites(Collection<UUID> stackIds) {
    Map<UUID, Instant> writes = new HashMap<>();
    if (stackIds.isEmpty()) {
      return writes;
    }
    // A projection keeps whole updates out of a listing that needs a stack and a time.
    StackUpdate.getEntityManager()
        .createQuery(
            "select u.stackId, max(u.endedAt) from StackUpdate u where u.stackId in :ids"
                + " and u.dryRun = false and u.status = :status and u.kind in :kinds"
                + " and u.endedAt is not null group by u.stackId",
            Object[].class)
        .setParameter("ids", stackIds)
        .setParameter("status", StackUpdate.Status.SUCCEEDED)
        .setParameter(
            "kinds",
            List.of(
                StackUpdate.Kind.UPDATE,
                StackUpdate.Kind.DESTROY,
                StackUpdate.Kind.IMPORT,
                StackUpdate.Kind.REFRESH))
        .getResultList()
        .forEach(r -> writes.put((UUID) r[0], (Instant) r[1]));
    return writes;
  }

  private Map<UUID, StackUpdate> latestChecks(Collection<UUID> stackIds) {
    Map<UUID, StackUpdate> latest = new HashMap<>();
    if (stackIds.isEmpty()) {
      return latest;
    }
    StackUpdate.<StackUpdate>find(
            "from StackUpdate u where u.stackId in :ids and "
                + check("u")
                + " and (u.stackId, u.endedAt) in (select u2.stackId, max(u2.endedAt)"
                + " from StackUpdate u2 where u2.stackId in :ids and "
                + check("u2")
                + " group by u2.stackId)",
            Parameters.with("ids", stackIds)
                .and("kind", StackUpdate.Kind.REFRESH)
                .and("status", StackUpdate.Status.SUCCEEDED))
        .list()
        .forEach(
            u -> latest.merge(u.stackId, u, (a, b) -> b.createdAt.isAfter(a.createdAt) ? b : a));
    return latest;
  }
}
