package app.statedb.persistence.tofu;

import app.statedb.persistence.DatabaseClock;
import app.statedb.persistence.events.UpdateEvent;
import app.statedb.persistence.events.UpdateEventView;
import app.statedb.persistence.update.StackUpdate;
import app.statedb.persistence.vcs.CiRunLinks;
import app.statedb.persistence.vcs.ReportDeliveryWorker;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.transaction.Transactional;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Records CI plans as previews, checks an apply's plan against the reviewed one, links applies. */
@ApplicationScoped
public class TofuPlanRecorder {

  @Inject ReportDeliveryWorker reports;
  @Inject TofuPlanDigest digests;
  @Inject EntityManager em;

  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String APPROVED = "approved";
  private static final String RUN = "run";
  private static final String SCOPE = "repository";

  /** Where the plan came from, all optional. */
  public record Source(
      String cli,
      String commit,
      Long pullRequest,
      String repository,
      String vcsHost,
      String message,
      CiRunLinks.CiRun ci,
      String scope,
      String run) {}

  /** The reviewed plan an apply plan is checked against: {@code plan}, else the PR's newest. */
  public record Target(UUID plan, String head) {}

  /** Why a plan made before an apply may not be applied. */
  public enum VerifyRefusal {
    NOT_REVIEWED,
    PULL_REQUEST_PLAN,
    HEAD_MOVED,
    ALREADY_APPLIED,
    DIFFERS,
    CLAIMED
  }

  /** A recorded plan. */
  public record Recorded(
      StackUpdate update,
      boolean reportQueued,
      Optional<StackUpdate> reviewed,
      boolean matches,
      VerifyRefusal refusal,
      Optional<StackUpdate> appliedBy) {}

  /** Records {@code plan} for review. */
  @Transactional
  public Recorded record(
      UUID stackId, String workspace, UUID userId, UUID apiTokenId, TofuPlan plan, Source source) {
    String digest = digests.of(plan);
    // A new CI run records a new plan, so a plan claimed by a failed run can be replaced.
    String run = source.run();
    String requestId = requestId("plan", digest, source) + (run == null ? "" : ":" + run);
    Optional<StackUpdate> existing = byRequestId(stackId, requestId);
    if (existing.isPresent()) {
      return new Recorded(existing.get(), false, Optional.empty(), false, null, Optional.empty());
    }
    Map<String, Object> details = new LinkedHashMap<>();
    details.put("digest", digest);
    if (source.scope() != null) {
      details.put(SCOPE, source.scope());
    }
    if (run != null) {
      details.put(RUN, run);
    }
    Map<String, Object> tags = null;
    if (source.repository() != null) {
      String[] parts = source.repository().split("/", 2);
      tags = Map.of("vcs:kind", source.vcsHost(), "vcs:owner", parts[0], "vcs:repo", parts[1]);
    }
    StackUpdate update =
        persist(stackId, workspace, userId, apiTokenId, plan, source, requestId, details, tags);
    boolean queued = reports.enqueue(update);
    return new Recorded(update, queued, Optional.empty(), false, null, Optional.empty());
  }

  /** Records {@code plan} made before an apply and checks it against the reviewed plan. */
  @Transactional
  public Recorded verify(
      UUID stackId,
      String workspace,
      UUID userId,
      UUID apiTokenId,
      TofuPlan plan,
      Source source,
      Target target) {
    Optional<StackUpdate> reviewed =
        target.plan() != null
            ? reviewedPlan(stackId, target.plan())
            : reviewed(stackId, source.pullRequest(), source.scope(), target.head());
    // Checks against one reviewed plan serialize on its row, so concurrent runs see each other.
    reviewed.ifPresent(
        r -> StackUpdate.find("id", r.id).withLock(LockModeType.PESSIMISTIC_WRITE).firstResult());
    String digest = digests.of(plan);
    String run = source.run();
    boolean matches =
        reviewed.isPresent()
            && planDetails(reviewed.get()).get("digest") instanceof String reviewedDigest
            && MessageDigest.isEqual(
                digest.getBytes(StandardCharsets.US_ASCII),
                reviewedDigest.getBytes(StandardCharsets.US_ASCII));
    VerifyRefusal refusal;
    Optional<StackUpdate> appliedBy = reviewed.flatMap(r -> appliedBy(stackId, r.id));
    if (reviewed.isEmpty()) {
      boolean headMoved =
          target.plan() == null
              && target.head() != null
              && reviewed(stackId, source.pullRequest(), source.scope(), null).isPresent();
      refusal = headMoved ? VerifyRefusal.HEAD_MOVED : VerifyRefusal.NOT_REVIEWED;
    } else if (target.plan() != null && pullRequestOf(reviewed.get()) != null) {
      refusal = VerifyRefusal.PULL_REQUEST_PLAN;
    } else if (appliedBy.isPresent()) {
      refusal = VerifyRefusal.ALREADY_APPLIED;
    } else if (!matches) {
      refusal = VerifyRefusal.DIFFERS;
    } else {
      // The merge's check is not held back by a run before merge that stopped short of applying.
      boolean merge = target.plan() == null && target.head() == null;
      refusal =
          !merge && plan.makesChanges() && approvedForAnotherRun(stackId, reviewed.get().id, run)
              ? VerifyRefusal.CLAIMED
              : null;
    }
    // Without a run, a repeated check is not known to be a retry, so each is recorded.
    String requestId =
        run == null
            ? null
            : requestId("verify", digest, source)
                + reviewed.map(r -> ":" + r.id).orElse("")
                + ":"
                + run;
    Optional<StackUpdate> existing =
        requestId == null ? Optional.empty() : byRequestId(stackId, requestId);
    if (existing.isPresent()) {
      return new Recorded(existing.get(), false, reviewed, matches, refusal, appliedBy);
    }
    Map<String, Object> details = new LinkedHashMap<>();
    details.put("digest", digest);
    reviewed.ifPresent(r -> details.put("verifies", r.id.toString()));
    details.put("matches", matches);
    // A plan without changes is never applied or linked, so approving it would only block others.
    if (refusal == null && plan.makesChanges()) {
      details.put(APPROVED, true);
    }
    if (run != null) {
      details.put(RUN, run);
    }
    StackUpdate update =
        persist(stackId, workspace, userId, apiTokenId, plan, source, requestId, details, null);
    return new Recorded(update, false, reviewed, matches, refusal, appliedBy);
  }

  /** Why {@link #linkApply} did not link an apply. */
  public enum ApplyRefusal {
    NOT_A_PLAN,
    NOT_APPROVED,
    OTHER_PULL_REQUEST,
    OTHER_RUN,
    NO_APPLY,
    RESTORED,
    NOT_THE_CALLERS,
    BEFORE_THE_PLAN,
    ALREADY_LINKED,
    PLAN_APPLIED;

    public String detail(Long pullRequest) {
      return switch (this) {
        case NOT_A_PLAN -> "the plan is not a plan uploaded for this workspace";
        case NOT_APPROVED -> "the plan was refused when it was checked against the reviewed plan";
        case OTHER_PULL_REQUEST ->
            pullRequest == null
                ? "the plan was recorded for a pull request; name it"
                : "the plan was not recorded for pull request #" + pullRequest;
        case OTHER_RUN -> "the plan was recorded by another CI run";
        case NO_APPLY -> "the workspace has no apply after the prior state version";
        case RESTORED -> "the write after the prior state version restored an earlier version";
        case NOT_THE_CALLERS ->
            "the apply after the prior state version was made by another identity";
        case BEFORE_THE_PLAN -> "the apply after the prior state version finished before the plan";
        case ALREADY_LINKED ->
            "the apply after the prior state version is already linked to a plan";
        case PLAN_APPLIED -> "the plan, or the reviewed plan it was checked against, was applied";
      };
    }
  }

  /** The linked apply, or the reason none was linked. */
  public record ApplyLink(Optional<StackUpdate> apply, ApplyRefusal refusal) {
    static ApplyLink refused(ApplyRefusal refusal) {
      return new ApplyLink(Optional.empty(), refusal);
    }
  }

  /** Links the apply after state version {@code priorVersion} to plan {@code planId}. */
  @Transactional
  public ApplyLink linkApply(
      UUID stackId,
      UUID userId,
      UUID planId,
      int priorVersion,
      String commit,
      Long pullRequest,
      CiRunLinks.CiRun ci,
      String run) {
    StackUpdate plan =
        StackUpdate.<StackUpdate>find("id = ?1 and stackId = ?2 and dryRun = true", planId, stackId)
            .firstResult();
    if (plan == null || !planDetails(plan).containsKey("digest")) {
      return ApplyLink.refused(ApplyRefusal.NOT_A_PLAN);
    }
    if (planDetails(plan).containsKey("matches")
        && !Boolean.TRUE.equals(planDetails(plan).get(APPROVED))) {
      return ApplyLink.refused(ApplyRefusal.NOT_APPROVED);
    }
    Object planPullRequest = environmentOf(plan).get("ci.pr.number");
    String requested = pullRequest == null ? null : String.valueOf(pullRequest);
    if (!Objects.equals(planPullRequest, requested)) {
      return ApplyLink.refused(ApplyRefusal.OTHER_PULL_REQUEST);
    }
    // Only the run that checked or recorded the plan links it, so no other job applies it.
    Object planRun = planDetails(plan).get(RUN);
    if (planRun != null && !planRun.equals(run)) {
      return ApplyLink.refused(ApplyRefusal.OTHER_RUN);
    }
    Optional<StackUpdate> after = applyAfter(stackId, priorVersion);
    if (after.isEmpty() || after.get().endedAt == null) {
      return ApplyLink.refused(ApplyRefusal.NO_APPLY);
    }
    StackUpdate apply = after.get();
    if (apply.metadata != null && apply.metadata.containsKey(TofuStateWriter.RESTORED_FROM)) {
      return ApplyLink.refused(ApplyRefusal.RESTORED);
    }
    if (!Objects.equals(userId, apply.startedByUserId)) {
      return ApplyLink.refused(ApplyRefusal.NOT_THE_CALLERS);
    }
    if (apply.endedAt.isBefore(plan.endedAt)) {
      return ApplyLink.refused(ApplyRefusal.BEFORE_THE_PLAN);
    }
    if (planDetails(apply).containsKey("applied")) {
      return ApplyLink.refused(ApplyRefusal.ALREADY_LINKED);
    }
    Object verifies = planDetails(plan).get("verifies");
    UUID reviewed = verifies instanceof String id ? UUID.fromString(id) : plan.id;
    // Links of one reviewed plan serialize on its row, so two applies cannot both be linked to it.
    StackUpdate.find("id", reviewed).withLock(LockModeType.PESSIMISTIC_WRITE).firstResult();
    if (appliedBy(stackId, reviewed).isPresent()) {
      return ApplyLink.refused(ApplyRefusal.PLAN_APPLIED);
    }
    Map<String, Object> details = new LinkedHashMap<>();
    details.put("applied", plan.id.toString());
    Object matches = planDetails(plan).get("matches");
    if (matches != null) {
      details.put("matches", matches);
    }
    String metadata;
    try {
      metadata = JSON.writeValueAsString(metadata(environment(commit, pullRequest, ci), details));
    } catch (JsonProcessingException e) {
      throw new IllegalStateException(e);
    }
    // Native SQL sets metadata alone: an entity update writes status, which the trigger refuses.
    int linked =
        em.createNativeQuery(
                """
                UPDATE stack_updates
                SET metadata = COALESCE(metadata, '{}'::jsonb) || CAST(?1 AS jsonb),
                    updated_at = now()
                WHERE id = ?2 AND (metadata -> 'plan' ->> 'applied') IS NULL
                """)
            .setParameter(1, metadata)
            .setParameter(2, apply.id)
            .executeUpdate();
    return linked == 1
        ? new ApplyLink(Optional.of(apply), null)
        : ApplyLink.refused(ApplyRefusal.ALREADY_LINKED);
  }

  // The writes after the prior version, up to the last made under the first write's lock.
  private Optional<StackUpdate> applyAfter(UUID stackId, int priorVersion) {
    StackUpdate first =
        StackUpdate.<StackUpdate>find(
                "stackId = ?1 and dryRun = false and version > ?2 order by version",
                stackId,
                priorVersion)
            .firstResult();
    if (first == null || lockOf(first) == null) {
      return Optional.ofNullable(first);
    }
    // Native SQL for jsonb; one statement, so another job's write committing meanwhile is not read.
    @SuppressWarnings("unchecked")
    List<UUID> last =
        em.createNativeQuery(
                """
                SELECT id FROM stack_updates
                WHERE stack_id = ?1 AND NOT dry_run AND version >= ?2
                  AND metadata ->> 'lock' = ?3
                  AND version < COALESCE(
                    (SELECT min(version) FROM stack_updates
                     WHERE stack_id = ?1 AND NOT dry_run AND version > ?2
                       AND metadata ->> 'lock' IS DISTINCT FROM ?3),
                    2147483647)
                ORDER BY version DESC LIMIT 1
                """)
            .setParameter(1, stackId)
            .setParameter(2, first.version)
            .setParameter(3, lockOf(first).toString())
            .getResultList();
    return last.stream().findFirst().map(id -> StackUpdate.<StackUpdate>findById(id));
  }

  /**
   * The plan linked to {@code write}, or to a later write under the same lock: an apply persists
   * several states and only its last carries the link. A restore under the lock ends the group.
   */
  public Optional<UUID> linkedPlan(StackUpdate write) {
    if (planDetails(write).get("applied") instanceof String planId) {
      return Optional.of(UUID.fromString(planId));
    }
    Object lock = lockOf(write);
    if (lock == null) {
      return Optional.empty();
    }
    // Native SQL: Panache cannot filter on jsonb members.
    @SuppressWarnings("unchecked")
    List<String> linked =
        em.createNativeQuery(
                """
                SELECT metadata -> 'plan' ->> 'applied' FROM stack_updates
                WHERE stack_id = ?1 AND NOT dry_run AND version > ?2
                  AND metadata ->> 'lock' = ?3 AND metadata -> 'plan' ->> 'applied' IS NOT NULL
                  AND version < COALESCE(
                    (SELECT min(version) FROM stack_updates
                     WHERE stack_id = ?1 AND NOT dry_run AND version > ?2
                       AND metadata ->> 'lock' IS DISTINCT FROM ?3),
                    2147483647)
                ORDER BY version LIMIT 1
                """)
            .setParameter(1, write.stackId)
            .setParameter(2, write.version)
            .setParameter(3, lock.toString())
            .getResultList();
    return linked.stream().findFirst().map(UUID::fromString);
  }

  private static Object lockOf(StackUpdate write) {
    return write.metadata == null ? null : write.metadata.get(TofuStateWriter.WRITE_LOCK);
  }

  /** The pull request {@code update} was recorded for, or null. */
  public static String pullRequestOf(StackUpdate update) {
    return environmentOf(update).get("ci.pr.number") instanceof String number ? number : null;
  }

  // Whether an apply plan of a CI run other than run, or of any job when run is null, was approved.
  private boolean approvedForAnotherRun(UUID stackId, UUID reviewed, String run) {
    // Native SQL: Panache cannot filter on jsonb members.
    String sql =
        """
        SELECT count(*) FROM stack_updates v
        WHERE v.stack_id = ?1 AND v.dry_run
          AND v.metadata -> 'plan' ->> 'verifies' = ?2
          AND v.metadata -> 'plan' ->> 'approved' = 'true'
        """
            + (run == null ? "" : " AND v.metadata -> 'plan' ->> 'run' IS DISTINCT FROM ?3");
    var query =
        em.createNativeQuery(sql).setParameter(1, stackId).setParameter(2, reviewed.toString());
    if (run != null) {
      query.setParameter(3, run);
    }
    return ((Number) query.getSingleResult()).longValue() > 0;
  }

  @SuppressWarnings("unchecked")
  static Map<String, Object> environmentOf(StackUpdate update) {
    return update.metadata != null && update.metadata.get("environment") instanceof Map<?, ?> env
        ? (Map<String, Object>) env
        : Map.of();
  }

  /** The plan details of {@code update}, or an empty map. */
  @SuppressWarnings("unchecked")
  public static Map<String, Object> planDetails(StackUpdate update) {
    return update.metadata != null && update.metadata.get("plan") instanceof Map<?, ?> plan
        ? (Map<String, Object>) plan
        : Map.of();
  }

  // The newest review plan on the pull request of repository scope, or of no repository.
  private Optional<StackUpdate> reviewed(
      UUID stackId, Long pullRequest, String scope, String head) {
    if (pullRequest == null) {
      return Optional.empty();
    }
    // Native SQL: Panache cannot filter on jsonb members.
    String sql =
        """
        SELECT id FROM stack_updates
        WHERE stack_id = :stack AND dry_run
          AND metadata -> 'environment' ->> 'ci.pr.number' = :pr
          AND metadata -> 'plan' ->> 'digest' IS NOT NULL
          AND metadata -> 'plan' ->> 'verifies' IS NULL
          AND metadata -> 'plan' ->> 'matches' IS NULL
        """
            + (head == null ? "" : " AND metadata -> 'environment' ->> 'ci.pr.headSHA' = :head")
            + (scope == null
                ? " AND metadata -> 'plan' ->> 'repository' IS NULL"
                : " AND metadata -> 'plan' ->> 'repository' = :scope")
            + " ORDER BY started_at DESC, created_at DESC LIMIT 1";
    var query =
        em.createNativeQuery(sql)
            .setParameter("stack", stackId)
            .setParameter("pr", String.valueOf(pullRequest));
    if (head != null) {
      query.setParameter("head", head);
    }
    if (scope != null) {
      query.setParameter("scope", scope);
    }
    @SuppressWarnings("unchecked")
    List<UUID> ids = query.getResultList();
    return ids.stream().findFirst().map(id -> StackUpdate.<StackUpdate>findById(id));
  }

  // A plan uploaded for review on this workspace, not an apply plan or a drift check.
  private static Optional<StackUpdate> reviewedPlan(UUID stackId, UUID planId) {
    return StackUpdate.<StackUpdate>find(
            "id = ?1 and stackId = ?2 and dryRun = true and kind = ?3",
            planId,
            stackId,
            StackUpdate.Kind.PREVIEW)
        .firstResultOptional()
        .filter(
            p ->
                planDetails(p).containsKey("digest")
                    && !planDetails(p).containsKey("verifies")
                    && !planDetails(p).containsKey("matches"));
  }

  /** The first apply linked to reviewed plan {@code reviewed} or a plan checked against it. */
  private Optional<StackUpdate> appliedBy(UUID stackId, UUID reviewed) {
    // Native SQL: Panache cannot filter on jsonb members.
    List<?> ids =
        em.createNativeQuery(
                """
                SELECT a.id FROM stack_updates a
                WHERE a.stack_id = ?1 AND NOT a.dry_run
                  AND a.metadata -> 'plan' ->> 'applied' IN (
                    SELECT ?2
                    UNION ALL
                    SELECT v.id::text FROM stack_updates v
                    WHERE v.stack_id = ?1 AND v.dry_run
                      AND v.metadata -> 'plan' ->> 'verifies' = ?2)
                ORDER BY a.version
                LIMIT 1
                """)
            .setParameter(1, stackId)
            .setParameter(2, reviewed.toString())
            .getResultList();
    return ids.stream().findFirst().map(id -> StackUpdate.<StackUpdate>findById(id));
  }

  private StackUpdate persist(
      UUID stackId,
      String workspace,
      UUID userId,
      UUID apiTokenId,
      TofuPlan plan,
      Source source,
      String requestId,
      Map<String, Object> details,
      Map<String, Object> tags) {
    StackUpdate update = newRun(stackId, userId, apiTokenId, plan, source, requestId);
    update.kind = StackUpdate.Kind.PREVIEW;
    update.metadata =
        metadata(environment(source.commit(), source.pullRequest(), source.ci()), details);
    update.tags = tags;
    update.persistAndFlush();
    persistEvents(update, plan.events(workspace));
    return update;
  }

  /** Records a refresh-only plan as a drift check; a repeated run returns the first. */
  @Transactional
  public StackUpdate recordDriftCheck(
      UUID stackId,
      String workspace,
      UUID userId,
      UUID apiTokenId,
      TofuPlan plan,
      Source source,
      String run) {
    String requestId = run == null ? null : "drift:" + run;
    if (requestId != null) {
      Optional<StackUpdate> existing = byRequestId(stackId, requestId);
      if (existing.isPresent()) {
        return existing.get();
      }
    }
    StackUpdate update = newRun(stackId, userId, apiTokenId, plan, source, requestId);
    update.kind = StackUpdate.Kind.REFRESH;
    Map<String, Object> metadata = new LinkedHashMap<>();
    metadata.put("environment", environment(source.commit(), null, source.ci()));
    update.metadata = metadata;
    update.driftedResources = plan.driftedResources();
    update.driftedOutputs = plan.changedOutputs();
    update.persistAndFlush();
    persistEvents(update, plan.driftEvents(workspace));
    return update;
  }

  private static StackUpdate newRun(
      UUID stackId, UUID userId, UUID apiTokenId, TofuPlan plan, Source source, String requestId) {
    // Compared with the apply's end, which the state writer takes from the database clock.
    Instant now = DatabaseClock.now();
    StackUpdate update = new StackUpdate();
    update.stackId = stackId;
    update.dryRun = true;
    update.version = 0;
    update.status = StackUpdate.Status.SUCCEEDED;
    update.clientRequestId = requestId;
    String version = plan.cliVersion();
    update.runtime = version.isEmpty() ? source.cli() : source.cli() + " " + version;
    update.message = source.message();
    update.startedByUserId = userId;
    update.startedByApiTokenId = apiTokenId;
    update.startedAt = now;
    update.endedAt = now;
    return update;
  }

  private static void persistEvents(StackUpdate update, List<ObjectNode> events) {
    for (ObjectNode raw : events) {
      UpdateEventView view = new UpdateEventView(raw);
      UpdateEvent event = new UpdateEvent();
      event.stackId = update.stackId;
      event.updateId = update.id;
      event.sequence = view.sequence();
      event.kind = view.kind();
      event.severity = view.severity();
      event.payload = view.payload();
      event.persist();
    }
  }

  // The keys the report queue and console read, as the Pulumi CLI sends them.
  private static Map<String, Object> environment(
      String commit, Long pullRequest, CiRunLinks.CiRun ci) {
    Map<String, Object> environment = new LinkedHashMap<>();
    if (commit != null) {
      environment.put("git.head", commit);
      environment.put("ci.pr.headSHA", commit);
    }
    if (pullRequest != null) {
      environment.put("ci.pr.number", String.valueOf(pullRequest));
    }
    if (ci != null) {
      environment.put(CiRunLinks.URL, ci.url());
      if (ci.workflow() != null) {
        environment.put(CiRunLinks.WORKFLOW, ci.workflow());
      }
      if (ci.job() != null) {
        environment.put(CiRunLinks.JOB, ci.job());
      }
    }
    return environment;
  }

  private static Map<String, Object> metadata(
      Map<String, Object> environment, Map<String, Object> details) {
    Map<String, Object> metadata = new LinkedHashMap<>();
    metadata.put("environment", environment);
    metadata.put("plan", details);
    return metadata;
  }

  private static Optional<StackUpdate> byRequestId(UUID stackId, String requestId) {
    return StackUpdate.<StackUpdate>find(
            "stackId = ?1 and clientRequestId = ?2", stackId, requestId)
        .firstResultOptional();
  }

  // Keyed on the digest, not the body: an unkeyed hash of the plan would fingerprint its secrets.
  private static String requestId(String purpose, String digest, Source source) {
    return purpose
        + ":"
        + digest
        + ":"
        + (source.commit() == null ? "" : source.commit())
        + ":"
        + (source.pullRequest() == null ? "" : source.pullRequest())
        + ":"
        + (source.scope() == null ? "" : source.scope());
  }
}
