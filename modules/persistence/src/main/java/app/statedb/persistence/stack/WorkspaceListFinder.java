package app.statedb.persistence.stack;

import app.statedb.persistence.drift.DriftStatus;
import app.statedb.persistence.drift.DriftStatusFinder;
import app.statedb.persistence.lock.StackLock;
import app.statedb.persistence.update.StackUpdate;
import app.statedb.persistence.update.UpdateActorAttribution;
import app.statedb.persistence.update.UpdateActorAttributionFinder;
import app.statedb.persistence.vcs.CiRunLinks;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Lists console workspace rows readable by a principal.
 *
 * <p>The base stack tree comes from {@link StackListFinder} (which owns the read-visibility
 * predicate), keeping tenant-isolation joins in one place. Optional status details are batch-loaded
 * by stack id so this endpoint can grow without changing Pulumi's own list DTO shape.
 *
 * <p>Resource counts come from the base snapshot's materialized {@code resource_count}, so listing
 * never assembles a checkpoint. A snapshot is installed after every completed update, import, and
 * rename; a stack with no snapshot yet has no completed update and counts as zero.
 */
@ApplicationScoped
public class WorkspaceListFinder {

  @Inject StackListFinder stackListFinder;

  @Inject WorkspaceDirectoryFinder directoryFinder;

  @Inject UpdateActorAttributionFinder actorAttributionFinder;

  @Inject DriftStatusFinder driftStatusFinder;

  @Inject EntityManager em;

  public List<WorkspaceSummary> findVisibleToUser(UUID userId) {
    return findVisibleToUser(userId, null, null, null);
  }

  public List<WorkspaceSummary> findVisibleToUser(
      UUID userId, String org, Workspace.Kind kind, String project) {
    return assemble(stackListFinder.findVisibleToUser(userId, org, kind, project));
  }

  public PagedWorkspaces findVisibleToUserPaged(
      UUID userId, String org, String search, String status, int page, int pageSize) {
    StackListFinder.PagedStacks paged =
        stackListFinder.findVisibleToUserPaged(userId, org, search, status, page, pageSize);
    return new PagedWorkspaces(assemble(paged.items()), paged.total(), paged.page());
  }

  /** One page of a Terraform leaf's workspaces; {@link WorkspaceDirectoryFinder#terraformLeaf}. */
  public PagedWorkspaces terraformLeafPaged(
      UUID userId,
      String org,
      String vcsKind,
      String vcsOwner,
      String vcsRepo,
      String vcsRoot,
      String project,
      String status,
      int page,
      int pageSize) {
    // Status is read for the whole leaf so the first page holds its running and failed rows.
    List<WorkspaceSummary> leaf =
        assemble(
                directoryFinder.terraformLeaf(
                    userId, org, vcsKind, vcsOwner, vcsRepo, vcsRoot, project))
            .stream()
            .filter(w -> matchesStatus(w, status))
            .sorted(URGENCY)
            .toList();
    int size = Math.max(1, pageSize);
    int lastPage = leaf.isEmpty() ? 1 : (leaf.size() - 1) / size + 1;
    int effective = Math.min(Math.max(1, page), lastPage);
    int from = (effective - 1) * size;
    return new PagedWorkspaces(
        leaf.subList(from, Math.min(leaf.size(), from + size)), leaf.size(), effective);
  }

  // The console tree's order: running, failed, drifted, then most recently updated, then name.
  private static final Comparator<WorkspaceSummary> URGENCY =
      Comparator.comparingInt(WorkspaceListFinder::urgency)
          .thenComparing(
              (WorkspaceSummary w) -> w.lastUpdate() == null ? null : w.lastUpdate().startedAt(),
              Comparator.nullsLast(Comparator.reverseOrder()))
          .thenComparing(WorkspaceSummary::stackName);

  private static boolean matchesStatus(WorkspaceSummary w, String status) {
    if (status == null) {
      return true;
    }
    return switch (status) {
      case "running" -> urgency(w) == 0;
      case "failed" -> w.failed();
      case "drifted" -> w.drift() != null && w.drift().state() == DriftStatus.State.DRIFTED;
      default -> false;
    };
  }

  private static int urgency(WorkspaceSummary w) {
    if (w.lock() != null
        || (w.lastUpdate() != null && "in-progress".equals(w.lastUpdate().status()))) {
      return 0;
    }
    if (w.failed()) {
      return 1;
    }
    return w.drift() != null && w.drift().state() == DriftStatus.State.DRIFTED ? 2 : 3;
  }

  /** Adds console status details to one stack row already authorized by {@link StackListFinder}. */
  public WorkspaceSummary detailsFor(StackSummary stack) {
    return assemble(List.of(stack)).get(0);
  }

  public WorkspaceOverview overview(UUID userId, String org) {
    return directoryFinder.find(userId, org).overview();
  }

  private List<WorkspaceSummary> assemble(List<StackSummary> stacks) {
    if (stacks.isEmpty()) {
      return List.of();
    }

    List<UUID> stackIds = stacks.stream().map(StackSummary::stackId).toList();
    Map<UUID, WorkspaceSummary.LastUpdate> updates = latestUpdates(stackIds);
    Map<UUID, WorkspaceSummary.Lock> locks = liveLocks(stackIds);
    Map<UUID, Long> resourceCounts = resourceCounts(stackIds);
    java.util.Set<UUID> failedStacks = failedAppliedStacks(stackIds);
    Map<UUID, DriftStatus> drift = driftStatusFinder.forStacks(stackIds);

    return stacks.stream()
        .map(
            s ->
                new WorkspaceSummary(
                    s.stackId(),
                    s.orgName(),
                    s.projectName(),
                    s.projectCreatedAt(),
                    s.stackName(),
                    s.workspaceKind(),
                    s.version(),
                    resourceCounts.containsKey(s.stackId())
                        ? resourceCounts.get(s.stackId())
                        : Long.valueOf(0),
                    updates.get(s.stackId()),
                    locks.get(s.stackId()),
                    failedStacks.contains(s.stackId()),
                    drift.getOrDefault(s.stackId(), DriftStatus.NEVER_CHECKED)))
        .toList();
  }

  public record PagedWorkspaces(List<WorkspaceSummary> items, long total, int page) {}

  public record WorkspaceOverview(
      long stacks, long projects, long resources, long failed, long running, long drifted) {}

  private Map<UUID, WorkspaceSummary.LastUpdate> latestUpdates(List<UUID> stackIds) {
    // Compute the latest timestamp once per visible stack, then load only those update rows.
    List<StackUpdate> updates =
        StackUpdate.<StackUpdate>find(
                "from StackUpdate u where u.stackId in ?1 and (u.stackId, u.startedAt) in "
                    + "(select u2.stackId, max(u2.startedAt) from StackUpdate u2 "
                    + "where u2.stackId in ?1 group by u2.stackId)",
                stackIds)
            .list();
    Map<UUID, StackUpdate> latestRows = new HashMap<>();
    updates.forEach(
        u ->
            latestRows.merge(
                u.stackId,
                u,
                (existing, candidate) ->
                    candidate.createdAt.isAfter(existing.createdAt) ? candidate : existing));

    Map<UUID, WorkspaceSummary.LastUpdate> latest = new HashMap<>();
    Map<UUID, UpdateActorAttribution> actors = actorAttributionFinder.forUpdates(updates);
    latestRows
        .values()
        .forEach(
            u ->
                latest.put(
                    u.stackId,
                    new WorkspaceSummary.LastUpdate(
                        u.id,
                        u.kind.wireValue(),
                        statusWireValue(u.status),
                        u.startedAt,
                        u.dryRun ? null : u.version,
                        actors.get(u.id),
                        CiRunLinks.githubRepository(u.tags, u.metadata),
                        CiRunLinks.source(u.metadata))));
    return latest;
  }

  private java.util.Set<UUID> failedAppliedStacks(List<UUID> stackIds) {
    List<StackUpdate> applied =
        StackUpdate.<StackUpdate>find(
                "from StackUpdate u where u.stackId in ?1 and u.dryRun = false and (u.stackId,"
                    + " u.version) in (select u2.stackId, max(u2.version) from StackUpdate u2 where"
                    + " u2.stackId in ?1 and u2.dryRun = false group by u2.stackId)",
                stackIds)
            .list();
    java.util.Set<UUID> failed = new java.util.HashSet<>();
    for (StackUpdate u : applied) {
      if (u.status == StackUpdate.Status.FAILED) {
        failed.add(u.stackId);
      }
    }
    return failed;
  }

  private Map<UUID, WorkspaceSummary.Lock> liveLocks(List<UUID> stackIds) {
    Map<UUID, WorkspaceSummary.Lock> locks = new HashMap<>();
    StackLock.<StackLock>find("stackId in ?1 and expiresAt > current_timestamp", stackIds)
        .list()
        .forEach(
            l -> locks.put(l.stackId, new WorkspaceSummary.Lock(l.id, l.lockedBy, l.lockedAt)));
    return locks;
  }

  private Map<UUID, Long> resourceCounts(List<UUID> stackIds) {
    Map<UUID, Long> counts = new HashMap<>();
    // Terraform workspaces have no snapshots; the count is the current version's, or null.
    em.createQuery(
            "select v.stackId, v.resourceCount from TofuStateVersion v where v.stackId in :ids"
                + " and v.version = (select max(v2.version) from TofuStateVersion v2"
                + " where v2.stackId = v.stackId)",
            Object[].class)
        .setParameter("ids", stackIds)
        .getResultList()
        .forEach(
            row ->
                counts.put((UUID) row[0], row[1] == null ? null : ((Number) row[1]).longValue()));
    List<UUID> snapshotIds =
        StackState.<StackState>list("stackId in ?1 and baseSnapshotId is not null", stackIds)
            .stream()
            .map(state -> state.baseSnapshotId)
            .toList();
    if (snapshotIds.isEmpty()) {
      return counts;
    }
    Snapshot.find("id in ?1", snapshotIds)
        .project(SnapshotResourceCount.class)
        .list()
        .forEach(c -> counts.put(c.stackId(), (long) c.resourceCount()));
    return counts;
  }

  private static String statusWireValue(StackUpdate.Status status) {
    return switch (status) {
      case IN_PROGRESS -> "in-progress";
      case SUCCEEDED -> "succeeded";
      case FAILED -> "failed";
      case CANCELLED -> "cancelled";
    };
  }
}
