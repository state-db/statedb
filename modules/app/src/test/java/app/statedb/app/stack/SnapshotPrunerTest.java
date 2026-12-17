package app.statedb.app.stack;

import static io.quarkus.narayana.jta.QuarkusTransaction.requiringNew;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.statedb.app.DatabaseTest;
import app.statedb.persistence.journal.JournalEntry;
import app.statedb.persistence.stack.CompactionJob;
import app.statedb.persistence.stack.CompactionJobEnqueuer;
import app.statedb.persistence.stack.CompactionWorker;
import app.statedb.persistence.stack.Snapshot;
import app.statedb.persistence.stack.SnapshotPruner;
import app.statedb.persistence.stack.SnapshotRetentionRow;
import app.statedb.persistence.stack.StackAssembler;
import app.statedb.persistence.stack.StackImporter;
import app.statedb.persistence.stack.StackState;
import app.statedb.persistence.update.StackUpdate;
import app.statedb.testsupport.pulumi.DeploymentNormalizer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Retention by journal-entry distance, update distance, recency, and import lineage. */
@QuarkusTest
class SnapshotPrunerTest extends DatabaseTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final SnapshotPruner.Policy JOURNAL_LADDER = new SnapshotPruner.Policy(2, 3, 0);
  private static final SnapshotPruner.Policy UPDATE_LADDER = new SnapshotPruner.Policy(1, 0, 2);

  @Inject StackAssembler assembler;
  @Inject StackImporter importer;
  @Inject CompactionJobEnqueuer enqueuer;
  @Inject CompactionWorker worker;
  @Inject SnapshotPruner pruner;

  private UUID stackId;
  private int updateVersion;
  private long sequence;

  @BeforeEach
  void seed() {
    stackId = db.seedStack("snapshot-pruner-org").stackId();
    updateVersion = 0;
    sequence = 0;
  }

  @Test
  void keepsAnchorLadderRungsAndRecencyAndDropsTheRest() {
    for (int i = 1; i <= 5; i++) {
      updateAndCompact("r" + i, JOURNAL_LADDER);
    }

    // Anchor at 1; ladder spacing 3 promotes 4; recency 2 keeps 4 and 5 (5 is also the live base).
    assertEquals(List.of(1L, 4L, 5L), snapshotBoundaries());
    assertEquals("COMPLETED", latestJob().status.name());
  }

  @Test
  void currentExportIsUnchangedByPruning() {
    updateAndCompact("a", JOURNAL_LADDER);
    updateAndCompact("b", JOURNAL_LADDER);
    JsonNode before = exportHead();

    for (int i = 3; i <= 5; i++) {
      updateAndCompact("r" + i, JOURNAL_LADDER);
    }

    assertTrue(snapshotBoundaries().size() < 5, "pruning must have removed something");
    assertEquals(
        before.required("resources").size() + 3, exportHead().required("resources").size());
  }

  @Test
  void historicalExportFallsBackWhenNearestSnapshotWasPruned() {
    updateAndCompact("a", JOURNAL_LADDER);
    updateAndCompact("b", JOURNAL_LADDER);
    long prunedBoundary = sequence;
    int prunedVersion = updateVersion;

    JsonNode before = exportAt(prunedBoundary, prunedVersion);

    for (int i = 3; i <= 5; i++) {
      updateAndCompact("r" + i, JOURNAL_LADDER);
    }

    assertFalse(snapshotBoundaries().contains(prunedBoundary), "the nearest rung must be gone");
    assertEquals(before, exportAt(prunedBoundary, prunedVersion));
  }

  @Test
  void importLineageBaseSurvivesAndItsVersionedExportIsUnchanged() {
    updateAndCompact("before-import", JOURNAL_LADDER);

    importDeployment("imported");
    long importBoundary = sequence;
    int importVersion = updateVersion;
    JsonNode before = exportAt(importBoundary, importVersion);

    for (int i = 3; i <= 7; i++) {
      updateAndCompact("r" + i, JOURNAL_LADDER);
    }

    // The imported checkpoint is not the fold of the journal prefix, so replaying across it from
    // an older rung would silently drop the replacement. It has to outlive the ladder.
    assertEquals(2, Collections.frequency(snapshotBoundaries(), importBoundary));
    assertEquals(before, exportAt(importBoundary, importVersion));
  }

  @Test
  void pruningIsIdempotent() {
    for (int i = 1; i <= 5; i++) {
      updateAndCompact("r" + i, JOURNAL_LADDER);
    }
    List<Long> afterFirst = snapshotBoundaries();

    assertEquals(0, pruneAgain(JOURNAL_LADDER), "a converged ladder must delete nothing");
    assertEquals(afterFirst, snapshotBoundaries());
  }

  @Test
  void keepsRungsByUpdateDistanceAndNeverStrandsTheLiveBase() {
    for (int i = 1; i <= 5; i++) {
      updateAndCompact("r" + i, UPDATE_LADDER);
      assertEquals(
          CompactionJob.Status.COMPLETED,
          latestJob().status,
          "compaction " + i + " failed: " + latestJob().errorMessage);
    }

    // Anchor at 1, then a rung every 2 updates; recency 1 keeps only the live base.
    assertEquals(List.of(1L, 3L, 5L), snapshotBoundaries());
  }

  private void updateAndCompact(String resourceName, SnapshotPruner.Policy policy) {
    int version = ++updateVersion;
    long seq = ++sequence;
    UUID updateId =
        requiringNew()
            .call(
                () -> {
                  StackUpdate update = new StackUpdate();
                  update.stackId = stackId;
                  update.version = version;
                  update.kind = StackUpdate.Kind.UPDATE;
                  update.status = StackUpdate.Status.SUCCEEDED;
                  update.startJournalSeq = seq - 1;
                  update.endJournalSeq = seq;
                  update.startedAt = Instant.now();
                  update.persistAndFlush();
                  return update.id;
                });

    requiringNew()
        .run(
            () -> {
              JournalEntry entry = new JournalEntry();
              entry.stackId = stackId;
              entry.updateId = updateId;
              entry.sequenceId = seq;
              entry.wireSequenceId = seq;
              entry.kind = (short) 1;
              entry.operationId = seq;
              entry.payload = readTree("{\"state\":" + resource(resourceName) + "}");
              entry.persistAndFlush();

              StackState state = StackState.find("stackId", stackId).<StackState>firstResult();
              state.journalSeq = Math.max(state.journalSeq, seq);
              state.journalEntriesSinceCompaction++;
            });

    requiringNew().run(() -> enqueuer.enqueue(stackId));
    worker.drainOnceWithPolicy(policy);
  }

  private void importDeployment(String resourceName) {
    JsonNode deployment =
        readTree("{\"resources\":[" + resource(resourceName) + "],\"pending_operations\":[]}");
    requiringNew().run(() -> importer.importDeployment(stackId, null, null, deployment));
    updateVersion++;
  }

  private int pruneAgain(SnapshotPruner.Policy policy) {
    return requiringNew()
        .call(
            () -> {
              StackState state = StackState.find("stackId", stackId).<StackState>firstResult();
              return pruner.prune(stackId, state.baseSnapshotId, policy);
            });
  }

  private CompactionJob latestJob() {
    return requiringNew()
        .call(
            () ->
                CompactionJob.<CompactionJob>find("stackId = ?1 order by createdAt desc", stackId)
                    .firstResult());
  }

  private List<Long> snapshotBoundaries() {
    return requiringNew()
        .call(
            () ->
                Snapshot.<Snapshot>find("stackId", stackId)
                    .project(SnapshotRetentionRow.class)
                    .list()
                    .stream()
                    .map(SnapshotRetentionRow::compactedFromJournalSeq)
                    .sorted()
                    .toList());
  }

  private JsonNode exportAt(long endJournalSeq, int version) {
    return DeploymentNormalizer.normalize(
        requiringNew()
            .call(() -> assembler.assembleAt(stackId, endJournalSeq, version).deployment()));
  }

  private JsonNode exportHead() {
    return DeploymentNormalizer.normalize(
        requiringNew().call(() -> assembler.assemble(stackId).deployment()));
  }

  private static String resource(String name) {
    String urn = "urn:pulumi:dev::proj::pkg:index:" + name + "::" + name;
    return "{\"urn\":\"" + urn + "\",\"type\":\"pkg:index:" + name + "\",\"custom\":true}";
  }

  private static JsonNode readTree(String json) {
    try {
      return MAPPER.readTree(json);
    } catch (Exception e) {
      throw new RuntimeException(e);
    }
  }
}
