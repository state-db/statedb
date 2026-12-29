package app.statedb.app.report;

import static io.quarkus.narayana.jta.QuarkusTransaction.requiringNew;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.statedb.app.DatabaseTest;
import app.statedb.persistence.lock.Lease;
import app.statedb.persistence.lock.StackLockAcquirer;
import app.statedb.persistence.lock.StackLockCanceller;
import app.statedb.persistence.stack.StackRef;
import app.statedb.persistence.update.StackUpdate;
import app.statedb.persistence.update.StackUpdateCompleter;
import app.statedb.persistence.update.StackUpdateStarter;
import app.statedb.persistence.update.StartUpdateRequest;
import app.statedb.persistence.update.StartedUpdate;
import app.statedb.persistence.vcs.ReportDelivery;
import app.statedb.persistence.vcs.ReportDeliveryWorker;
import app.statedb.persistence.vcs.VcsAppRegistration;
import app.statedb.persistence.vcs.VcsConnection;
import app.statedb.testsupport.InMemoryVcs;
import io.micrometer.core.instrument.MeterRegistry;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

@QuarkusTest
class ReportDeliveryLifecycleTest extends DatabaseTest {

  private static final String ORG_NAME = "report-delivery-org";
  private static final String HOST = "github.test";
  private static final String OWNER = "acme";
  private static final String REPOSITORY = "infra";
  private static final String REPOSITORY_ID = "repo-42";
  private static final String HEAD_1 = "1111111111111111111111111111111111111111";
  private static final String HEAD_2 = "2222222222222222222222222222222222222222";

  @Inject StackUpdateStarter starter;
  @Inject StackLockAcquirer lockAcquirer;
  @Inject StackUpdateCompleter completer;
  @Inject StackLockCanceller canceller;
  @Inject ReportDeliveryWorker worker;
  @Inject InMemoryVcs vcs;
  @Inject MeterRegistry metrics;

  private StackRef stack;

  @BeforeEach
  void seed() {
    vcs.reset();
    stack = db.seedStack(ORG_NAME, "project", "dev");
    requiringNew()
        .run(
            () -> {
              VcsConnection connection = new VcsConnection();
              connection.orgId = stack.orgId();
              connection.kind = "memory";
              connection.host = HOST;
              connection.persistAndFlush();
            });
  }

  @AfterEach
  void resetVcs() {
    vcs.reset();
  }

  @Test
  void enqueuesOnlyWhenTheRunEnds() {
    vcs.addPullRequest(REPOSITORY_ID, 17, HEAD_1, true);
    Running run = running("waiting", HEAD_1);
    assertEquals(0, ReportDelivery.count("updateId", run.update().updateId()));
    assertEquals(0, worker.deliverOnce());
    complete(run);
    assertEquals(1, worker.deliverOnce());
    assertEquals("delivered", delivery(run.update().updateId()).state);
    assertTrue(vcs.comments().getFirst().body.contains("http://statedb.test/console/"));
  }

  @Test
  void allTerminalPathsUseTheSameQueue() {
    vcs.addPullRequest(REPOSITORY_ID, 17, HEAD_1, true);
    Running completed = running("complete", HEAD_1);
    complete(completed);
    Running graceful = running("graceful", HEAD_1);
    canceller.gracefulCancel(
        graceful.lease().leaseId(), stack.stackId(), graceful.update().updateId());
    Running forced = running("forced", HEAD_1);
    assertTrue(canceller.forceCancelUpdate(stack.stackId(), forced.update().updateId()));
    Running unlocked = running("unlocked", HEAD_1);
    assertTrue(canceller.forceCancelLock(stack.stackId(), unlocked.lease().leaseId()));
    assertEquals(4, worker.deliverOnce());
    assertEquals(4, vcs.comments().size());
    assertEquals(1, vcs.comments().stream().filter(c -> !c.minimized).count());
  }

  @Test
  void retryAfterRemotePostKeepsBodyAndFrozenTargetEvenAfterHeadChanges() {
    vcs.addPullRequest(REPOSITORY_ID, 17, HEAD_1, true);
    Running first = running("first", HEAD_1);
    complete(first);
    assertEquals(1, worker.deliverOnce());
    String original = vcs.comments().getFirst().body;
    Running next = running("next", HEAD_1);
    complete(next);
    vcs.failAfterNextPost();
    assertEquals(0, worker.deliverOnce());
    ReportDelivery pending = delivery(next.update().updateId());
    assertEquals("pending", pending.state);
    assertEquals(1, pending.attempts);
    assertTrue(pending.body != null);
    assertEquals(2, vcs.comments().size());
    vcs.addPullRequest(REPOSITORY_ID, 17, HEAD_2, false);
    due(next.update().updateId());
    assertEquals(1, worker.deliverOnce());
    assertEquals(2, vcs.comments().size());
    assertTrue(vcs.comments().getFirst().minimized);
    assertEquals(original, vcs.comments().getFirst().body);
  }

  @Test
  void definitiveFailureDoesNotRetry() {
    vcs.addPullRequest(REPOSITORY_ID, 17, HEAD_1, true);
    Running run = running("forbidden", HEAD_1);
    complete(run);
    vcs.forbidPublication();
    assertEquals(0, worker.deliverOnce());
    ReportDelivery row = delivery(run.update().updateId());
    assertEquals("failed", row.state);
    assertEquals("permission denied", row.lastError);
    due(run.update().updateId());
    worker.deliverOnce();
    assertEquals(1, delivery(run.update().updateId()).attempts);
  }

  @Test
  void unmatchedCommitFailsDuringPreparationWithoutPosting() {
    vcs.addPullRequest(REPOSITORY_ID, 17, HEAD_2, true);
    Running run = running("unmatched", HEAD_1);
    complete(run);
    assertEquals(0, worker.deliverOnce());
    ReportDelivery row = delivery(run.update().updateId());
    assertEquals("failed", row.state);
    assertEquals("no unique open PR matching the run commit", row.lastError);
    assertNull(row.body);
    assertTrue(vcs.comments().isEmpty());
  }

  @Test
  void disconnectAfterEnqueueFailsWithoutPublication() {
    vcs.addPullRequest(REPOSITORY_ID, 17, HEAD_1, true);
    Running run = running("disconnected", HEAD_1);
    complete(run);
    requiringNew().run(() -> VcsConnection.update("enabled = false where host = ?1", HOST));
    assertEquals(0, worker.deliverOnce());
    ReportDelivery row = delivery(run.update().updateId());
    assertEquals("failed", row.state);
    assertEquals("connection is disabled or deleted", row.lastError);
    assertTrue(vcs.comments().isEmpty());
  }

  @Test
  void failureThatDoomsTheTransactionIsStillRecorded() {
    useGitHubAppWithUndecryptableCredentials();
    Running run = running("undecryptable", HEAD_1);
    requiringNew()
        .run(
            () ->
                StackUpdate.<StackUpdate>findById(run.update().updateId()).tags =
                    Map.of("vcs:kind", "github.com", "vcs:owner", OWNER, "vcs:repo", REPOSITORY));
    complete(run);
    double attempts = metrics.counter("statedb.reports.attempts").count();
    Instant before = Instant.now();
    assertEquals(0, worker.deliverOnce());
    ReportDelivery pending = delivery(run.update().updateId());
    assertEquals("pending", pending.state);
    assertEquals(1, pending.attempts);
    assertEquals("Could not decrypt VCS App credentials", pending.lastError);
    assertTrue(pending.nextAttemptAt.isAfter(before));
    assertEquals(attempts + 1, metrics.counter("statedb.reports.attempts").count());
  }

  @Test
  void missingCommitDoesNotAllocateAddonStorage() {
    Running run = running("no-commit", null);
    complete(run);
    assertEquals(0, ReportDelivery.count("updateId", run.update().updateId()));
  }

  @Test
  void orgWithoutConnectionCompletesWithoutQueueing() {
    requiringNew()
        .run(() -> VcsConnection.update("enabled = false where orgId = ?1", stack.orgId()));
    Running run = running("no-connection", HEAD_1);
    complete(run);
    assertEquals(StackUpdate.Status.SUCCEEDED, status(run.update().updateId()));
    assertEquals(0, ReportDelivery.count("updateId", run.update().updateId()));
  }

  @Test
  void concurrentWorkersPublishOneComment() throws Exception {
    vcs.addPullRequest(REPOSITORY_ID, 17, HEAD_1, true);
    Running run = running("concurrent", HEAD_1);
    complete(run);
    ExecutorService pool = Executors.newFixedThreadPool(2);
    try {
      Future<Integer> a = pool.submit(worker::deliverOnce);
      Future<Integer> b = pool.submit(worker::deliverOnce);
      a.get(5, TimeUnit.SECONDS);
      b.get(5, TimeUnit.SECONDS);
      assertEquals(1, vcs.comments().size());
      assertEquals("delivered", delivery(run.update().updateId()).state);
    } finally {
      pool.shutdownNow();
    }
  }

  @Test
  void retentionDeletesOnlySettledAddonRows() {
    vcs.addPullRequest(REPOSITORY_ID, 17, HEAD_1, true);
    Running run = running("retention", HEAD_1);
    complete(run);
    worker.deliverOnce();
    requiringNew()
        .run(
            () ->
                ReportDelivery.update(
                    "settledAt = ?1 where updateId = ?2", Instant.EPOCH, run.update().updateId()));
    worker.deliverOnce();
    assertEquals(0, ReportDelivery.count("updateId", run.update().updateId()));
    assertEquals(1L, StackUpdate.count("id", run.update().updateId()));
  }

  @Test
  void lostDatabaseCommitReconcilesAlreadyPublishedComment() {
    vcs.addPullRequest(REPOSITORY_ID, 17, HEAD_1, true);
    Running run = running("commit-lost", HEAD_1);
    complete(run);
    worker.deliverOnce();
    String commentId = vcs.comments().getFirst().id;
    // Simulate rollback of the final database transaction after GitHub accepted its writes.
    requiringNew()
        .run(
            () ->
                ReportDelivery.update(
                    "state = 'pending', externalId = null, settledAt = null, nextAttemptAt = ?1"
                        + " where updateId = ?2",
                    Instant.EPOCH,
                    run.update().updateId()));
    assertEquals(1, worker.deliverOnce());
    assertEquals(1, vcs.comments().size());
    assertEquals(commentId, delivery(run.update().updateId()).externalId);
  }

  @Test
  void connectionWithoutPublisherCompletesWithoutQueueing() {
    requiringNew()
        .run(() -> VcsConnection.update("kind = 'unpublished' where orgId = ?1", stack.orgId()));
    Running run = running("no-publisher", HEAD_1);
    complete(run);
    assertEquals(StackUpdate.Status.SUCCEEDED, status(run.update().updateId()));
    assertEquals(0, ReportDelivery.count("updateId", run.update().updateId()));
  }

  @Test
  void leaseTagsAreReadAtCompletionAndEnqueueIsIdempotent() {
    StartedUpdate run =
        starter.start(
            stack.stackId(),
            StackUpdate.Kind.PREVIEW,
            null,
            null,
            "lease-tags",
            new StartUpdateRequest(
                Map.of(),
                Map.of("environment", Map.of("git.head", HEAD_1)),
                Map.of(),
                null,
                "yaml",
                null,
                "lease-tags"));
    Lease lease =
        lockAcquirer
            .acquire(
                stack.stackId(),
                run.updateId(),
                "test",
                null,
                Map.of("vcs:kind", HOST, "vcs:owner", OWNER, "vcs:repo", REPOSITORY))
            .orElseThrow();
    assertEquals(0, ReportDelivery.count("updateId", run.updateId()));
    complete(new Running(run, lease));
    requiringNew().run(() -> worker.enqueue(StackUpdate.findById(run.updateId())));
    assertEquals(1, ReportDelivery.count("updateId", run.updateId()));
    assertEquals(REPOSITORY, delivery(run.updateId()).repositoryName);
  }

  private void useGitHubAppWithUndecryptableCredentials() {
    requiringNew()
        .run(
            () -> {
              VcsAppRegistration registration = new VcsAppRegistration();
              registration.host = "github.com";
              registration.appId = 1;
              registration.slug = "state-db";
              registration.owner = OWNER;
              registration.htmlUrl = "https://github.com/apps/state-db";
              registration.privateKeyCiphertext = new byte[] {1};
              registration.clientId = "client";
              registration.clientSecretCiphertext = new byte[] {1};
              registration.persist();
              VcsConnection.update(
                  "kind = 'github', host = 'github.com', installationId = 1L where orgId = ?1",
                  stack.orgId());
            });
  }

  private void complete(Running run) {
    completer.complete(
        run.lease().leaseId(),
        stack.stackId(),
        run.update().updateId(),
        StackUpdate.Status.SUCCEEDED);
  }

  private void due(UUID update) {
    requiringNew()
        .run(
            () ->
                ReportDelivery.update(
                    "nextAttemptAt = ?1 where updateId = ?2", Instant.EPOCH, update));
  }

  private StackUpdate.Status status(UUID update) {
    return requiringNew().call(() -> StackUpdate.<StackUpdate>findById(update).status);
  }

  private ReportDelivery delivery(UUID update) {
    return requiringNew()
        .call(() -> ReportDelivery.<ReportDelivery>find("updateId", update).singleResult());
  }

  private Running running(String key, String head) {
    StartedUpdate update = start(key, head, 17L);
    Lease lease =
        lockAcquirer.acquire(stack.stackId(), update.updateId(), "test", null, null).orElseThrow();
    return new Running(update, lease);
  }

  private StartedUpdate start(String key, String head, Long prNumber) {
    Map<String, Object> environment = new java.util.HashMap<>();
    if (head != null) {
      environment.put("ci.pr.headSHA", head);
    }
    if (prNumber != null) {
      environment.put("ci.pr.number", Long.toString(prNumber));
    }
    StartedUpdate started =
        starter.start(
            stack.stackId(),
            StackUpdate.Kind.PREVIEW,
            null,
            null,
            key,
            new StartUpdateRequest(
                Map.of(), Map.of("environment", environment), Map.of(), null, "yaml", null, key));
    requiringNew()
        .run(
            () -> {
              StackUpdate update = StackUpdate.findById(started.updateId());
              update.tags = Map.of("vcs:kind", HOST, "vcs:owner", OWNER, "vcs:repo", REPOSITORY);
            });
    return started;
  }

  private record Running(StartedUpdate update, Lease lease) {}
}
