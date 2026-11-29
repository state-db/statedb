package app.statedb.app.update;

import static io.quarkus.narayana.jta.QuarkusTransaction.requiringNew;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.statedb.app.DatabaseTest;
import app.statedb.app.Races;
import app.statedb.app.TestDb;
import app.statedb.persistence.journal.JournalAppender;
import app.statedb.persistence.lock.StackLock;
import app.statedb.persistence.lock.StackLockAcquirer;
import app.statedb.persistence.lock.StackLockCanceller;
import app.statedb.persistence.stack.CompactionJob;
import app.statedb.persistence.stack.Stack;
import app.statedb.persistence.stack.StackState;
import app.statedb.persistence.stack.StackTagWriter;
import app.statedb.persistence.update.AbandonedUpdateReaper;
import app.statedb.persistence.update.StackUpdate;
import app.statedb.persistence.update.StackUpdateStarter;
import app.statedb.persistence.update.StartUpdateRequest;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import jakarta.persistence.LockModeType;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** A CLI killed mid-run (e.g. a cancelled CI job) must not leave its stack in progress forever. */
@QuarkusTest
class AbandonedUpdateReaperTest extends DatabaseTest {

  private static final String ORG_NAME = "reaper-org";
  // Past the 5m lease TTL, so the started-at grace no longer protects the update.
  private static final Duration LONG_AGO = Duration.ofHours(2);

  @Inject StackUpdateStarter starter;
  @Inject StackLockAcquirer acquirer;
  @Inject AbandonedUpdateReaper reaper;
  @Inject StackLockCanceller canceller;
  @Inject JournalAppender journalAppender;
  @Inject StackTagWriter tagWriter;

  private UUID stackId;

  @BeforeEach
  void seed() {
    stackId = db.seedStack(ORG_NAME).stackId();
  }

  @Test
  void previewWhoseLeaseExpiredIsFailedAndReleasesTheStack() {
    UUID updateId = leasedPreview();
    backdate(updateId);
    expireLease();

    reaper.reapOnce();

    assertEquals(StackUpdate.Status.FAILED, update(updateId).status);
    assertNotNull(update(updateId).endedAt);
    assertEquals(0L, leaseCount());
    assertNull(stack().activeUpdateId);
  }

  @Test
  void updateThatNeverTookItsLeaseIsFailed() {
    UUID updateId = startPreview("k-never-started");
    backdate(updateId);

    reaper.reapOnce();

    assertEquals(StackUpdate.Status.FAILED, update(updateId).status);
    assertNull(update(updateId).endJournalSeq);
  }

  @Test
  void unstartedApplyBesideARunningUpdateLeavesTheStackAlone() {
    UUID orphanId = start(StackUpdate.Kind.UPDATE, "k-orphan");
    backdate(orphanId);
    UUID runningId = db.seedActiveUpdate(stackId, StackUpdate.Kind.UPDATE).updateId();

    reaper.reapOnce();

    StackUpdate orphan = update(orphanId);
    assertEquals(StackUpdate.Status.FAILED, orphan.status);
    // Stamping a boundary here would make `--version` export another update's state.
    assertNull(orphan.endJournalSeq);
    assertEquals(0, stack().version);
    assertEquals(runningId, stack().activeUpdateId);
    assertEquals(0L, compactionJobCount());
  }

  @Test
  void recentUnstartedUpdateIsLeftAlone() {
    UUID updateId = startPreview("k-just-created");

    reaper.reapOnce();

    assertEquals(StackUpdate.Status.IN_PROGRESS, update(updateId).status);
  }

  @Test
  void longRunningUpdateWithLiveLeaseIsLeftAlone() {
    UUID updateId = leasedPreview();
    backdate(updateId);

    reaper.reapOnce();

    assertEquals(StackUpdate.Status.IN_PROGRESS, update(updateId).status);
    assertEquals(updateId, stack().activeUpdateId);
  }

  @Test
  void reapedUpdateCannotTakeALeaseAndTheStackStaysUsable() {
    UUID reapedId = startPreview("k-late-start");
    backdate(reapedId);
    reaper.reapOnce();

    assertTrue(acquirer.acquire(stackId, reapedId, "user:ci", 1, null).isEmpty());
    assertNull(stack().activeUpdateId);

    UUID nextId = startPreview("k-next");
    assertTrue(acquirer.acquire(stackId, nextId, "user:ci", 1, null).isPresent());
    assertEquals(nextId, stack().activeUpdateId);
  }

  @Test
  void killedApplyIsFinalizedLikeAFailedCompletion() throws Exception {
    TestDb.ActiveUpdate apply = db.seedActiveUpdate(stackId, StackUpdate.Kind.UPDATE);
    journalAppender.append(
        stackId,
        apply.updateId(),
        apply.leaseId(),
        List.of(
            new ObjectMapper()
                .readTree(
                    "{\"sequenceID\":1,\"kind\":0,\"operationID\":1,\"operation\":"
                        + "{\"resource\":{\"urn\":\"urn:a\",\"type\":\"t:a\"},"
                        + "\"type\":\"creating\"}}")));
    backdate(apply.updateId());
    expireLease();

    reaper.reapOnce();

    StackUpdate reaped = update(apply.updateId());
    assertEquals(StackUpdate.Status.FAILED, reaped.status);
    // A null boundary would make `pulumi stack export --version 1` a 404.
    assertEquals(journalSeq(), reaped.endJournalSeq);
    assertEquals(1, stack().version);
    assertTrue(compactionJobCount() > 0);
  }

  @Test
  void leaseRenewedWhileTheReaperWaitsSurvives() throws Exception {
    UUID updateId = leasedPreview();
    backdate(updateId);
    expireLease();

    // The holder stands in for StackLockRenewer: the row is renewed but not yet committed.
    Races.holdThenContend(
        em,
        () ->
            StackLock.update(
                "expiresAt = ?1 where updateId = ?2",
                Instant.now().plus(Duration.ofMinutes(5)),
                updateId),
        "%delete%from%stack_locks%",
        () -> reaper.reapOnce());

    assertEquals(StackUpdate.Status.IN_PROGRESS, update(updateId).status);
    assertEquals(1L, leaseCount());
    assertEquals(updateId, stack().activeUpdateId);
  }

  @Test
  void tagEditCommittedWhileTheReaperWaitsIsKept() throws Exception {
    UUID updateId = db.seedActiveUpdate(stackId, StackUpdate.Kind.UPDATE).updateId();
    backdate(updateId);
    expireLease();

    Races.holdThenContend(
        em,
        () -> tagWriter.replaceTags(stackId, Map.of("team", "infra")),
        "%update%stacks%set%",
        () -> reaper.reapOnce());

    assertEquals(StackUpdate.Status.FAILED, update(updateId).status);
    assertEquals(Map.of("team", "infra"), stack().tags);
    assertEquals(1, stack().version);
  }

  @Test
  void forcedCancelWaitingOnAReapLeavesTheUpdateFailed() throws Exception {
    UUID updateId = leasedPreview();

    // The holder stands in for a reap that has failed the update but not yet committed.
    boolean cancelled =
        Races.holdThenContend(
            em,
            () -> {
              StackState.find("stackId", stackId)
                  .withLock(LockModeType.PESSIMISTIC_WRITE)
                  .firstResult();
              StackLock.delete("updateId", updateId);
              StackUpdate u = StackUpdate.findById(updateId);
              u.status = StackUpdate.Status.FAILED;
              u.endedAt = Instant.now();
            },
            "%select%from %stack_state%for%update%",
            () -> canceller.forceCancelUpdate(stackId, updateId));

    assertTrue(cancelled);
    assertEquals(StackUpdate.Status.FAILED, update(updateId).status);
  }

  // --- setup

  private UUID leasedPreview() {
    return db.seedActiveUpdate(stackId, StackUpdate.Kind.PREVIEW).updateId();
  }

  private UUID startPreview(String key) {
    return start(StackUpdate.Kind.PREVIEW, key);
  }

  private UUID start(StackUpdate.Kind kind, String key) {
    StartUpdateRequest req =
        new StartUpdateRequest(Map.of(), Map.of(), Map.of(), "desc", "yaml", "v3.234.0", "msg");
    return starter.start(stackId, kind, null, null, key, req).updateId();
  }

  private void backdate(UUID updateId) {
    requiringNew()
        .run(
            () ->
                StackUpdate.update(
                    "startedAt = ?1 where id = ?2", Instant.now().minus(LONG_AGO), updateId));
  }

  private void expireLease() {
    requiringNew()
        .run(
            () ->
                StackLock.update(
                    "expiresAt = ?1 where stackId = ?2", Instant.now().minusSeconds(1), stackId));
  }

  // --- entity reads use a fresh session so they see what other transactions committed

  private StackUpdate update(UUID updateId) {
    return requiringNew().call(() -> StackUpdate.findById(updateId));
  }

  private Stack stack() {
    return requiringNew().call(() -> Stack.findById(stackId));
  }

  private long journalSeq() {
    return requiringNew()
        .call(() -> StackState.<StackState>find("stackId", stackId).firstResult().journalSeq);
  }

  private long leaseCount() {
    return StackLock.count("stackId", stackId);
  }

  private long compactionJobCount() {
    return CompactionJob.count("stackId", stackId);
  }
}
