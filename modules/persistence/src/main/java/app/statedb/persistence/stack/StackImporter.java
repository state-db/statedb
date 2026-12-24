package app.statedb.persistence.stack;

import static java.nio.charset.StandardCharsets.UTF_8;

import app.statedb.persistence.RequestValidationException;
import app.statedb.persistence.audit.AuditAction;
import app.statedb.persistence.audit.AuditDetail;
import app.statedb.persistence.audit.AuditLog;
import app.statedb.persistence.lock.StackLockedException;
import app.statedb.persistence.update.StackUpdate;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.quarkus.panache.common.Sort;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Replaces a stack's current deployment with an operator-supplied import checkpoint.
 *
 * <p>This write locks the stack and stack state rows because import is a cross-table state
 * transition: it must serialize with live updates, create an update record, install a new base
 * snapshot, and move the stack head atomically.
 */
@ApplicationScoped
public class StackImporter {

  @Inject AuditLog audit;

  @Inject StackAssembler assembler;

  @Transactional
  public UUID importDeployment(
      UUID stackId, UUID startedByUserId, UUID startedByApiTokenId, JsonNode deployment) {
    if (deployment == null || !deployment.isObject()) {
      throw new RequestValidationException("import request must contain a deployment object");
    }
    // Pulumi stack import does not run the normal update lease protocol: the CLI POSTs the whole
    // checkpoint, gets an updateId, then polls that already-completed update. Since there is no
    // cloud work between start and finish, the backend protects the operation with row locks and an
    // active-update guard instead of requiring an update-token lease.
    StackRowLocks.Locked locked = StackRowLocks.lockIdle(stackId).orElseThrow();
    StackUpdate update = install(locked, startedByUserId, startedByApiTokenId, deployment, null);
    audit.record(
        AuditAction.STATE_IMPORT,
        audit.stack(stackId),
        AuditDetail.of(
            "updateId", update.id,
            "version", update.version,
            "resources", deployment.path("resources").size()));
    return update.id;
  }

  /** Installs the checkpoint of applied version {@code version} as an import of it would. */
  @Transactional
  public StackUpdate restoreVersion(
      UUID stackId, UUID startedByUserId, int version, String expectedState) {
    StackRowLocks.Locked locked;
    try {
      locked = StackRowLocks.lockIdle(stackId).orElseThrow();
    } catch (StackLockedException e) {
      throw new StateRollbackException(
          StateRollbackException.Reason.BUSY,
          "an update is running on the stack; restore it after the update ends");
    }
    StackUpdate source = restorable(stackId, version);
    int currentVersion = currentVersion(stackId);
    AssembledDeployment current = assembler.assemble(stackId);
    StateRollbackException.requireReviewed(
        expectedState, stateToken(stackId, currentVersion, current), currentVersion);
    AssembledDeployment restored = assembler.assembleAt(stackId, source.endJournalSeq, version);
    Optional<String> refusal = restoreRefusal(stackId, version, currentVersion, current, restored);
    if (refusal.isPresent()) {
      throw refused(refusal.get());
    }
    StackUpdate update =
        install(
            locked,
            startedByUserId,
            null,
            restored.deployment(),
            Map.of(RESTORED_FROM, Map.of("version", version)));
    ObjectNode detail = AuditDetail.of("version", update.version, "updateId", update.id);
    detail.put("fromVersion", currentVersion).put("toVersion", version);
    audit.record(AuditAction.STATE_ROLLBACK, audit.stack(stackId), detail);
    return update;
  }

  /** Why the assembled version cannot replace {@code current}, if it cannot. */
  public static Optional<String> restoreRefusal(
      UUID stackId,
      int version,
      int currentVersion,
      AssembledDeployment current,
      AssembledDeployment restored) {
    if (currentVersion == version) {
      return Optional.of("version " + version + " is already the current state");
    }
    if (!restored.features().isEmpty()) {
      return Optional.of(
          "version " + version + " uses deployment features that stack import does not accept");
    }
    if (StackUpdate.count(
            "stackId = ?1 and kind = ?2 and version > ?3",
            stackId,
            StackUpdate.Kind.RENAME,
            version)
        > 0) {
      return Optional.of(
          "the stack was renamed after version "
              + version
              + ", so its resource URNs name the old stack");
    }
    // A checkpoint without a provider holds no ciphertext, so any current provider reads it.
    JsonNode provider = restored.deployment().path("secrets_providers");
    if (!provider.isMissingNode()
        && !provider.isNull()
        && !provider.equals(current.deployment().path("secrets_providers"))) {
      return Optional.of(
          "the stack's secrets provider changed after version "
              + version
              + ", so its secrets would not decrypt with the current provider");
    }
    return Optional.empty();
  }

  /** Names the current state for a restore to confirm: stack, version and deployment digest. */
  public static String stateToken(UUID stackId, int currentVersion, AssembledDeployment current) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      for (Map.Entry<String, JsonNode> field : current.deployment().properties()) {
        if (!field.getKey().equals("manifest")) {
          digest.update((field.getKey() + "=" + field.getValue() + "\n").getBytes(UTF_8));
        }
      }
      return stackId + ":" + currentVersion + ":" + HexFormat.of().formatHex(digest.digest());
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 unavailable", e);
    }
  }

  /** Update metadata naming the version a restore installed again. */
  public static final String RESTORED_FROM = "restoredFrom";

  /** The version of the update that ended at the latest journal position. */
  public static int currentVersion(UUID stackId) {
    return StackUpdate.<StackUpdate>find(
            "stackId = ?1 and dryRun = false and endJournalSeq is not null",
            Sort.descending("endJournalSeq", "version"),
            stackId)
        .firstResultOptional()
        .map(u -> u.version)
        .orElse(0);
  }

  /** The completed applied update {@code version}, whose checkpoint export can rebuild. */
  public static StackUpdate restorable(UUID stackId, int version) {
    return StackUpdate.<StackUpdate>find(
            "stackId = ?1 and version = ?2 and dryRun = false", stackId, version)
        .firstResultOptional()
        .filter(u -> u.endJournalSeq != null)
        .orElseThrow(
            () ->
                new StateRollbackException(
                    StateRollbackException.Reason.NOT_FOUND, "no such state version"));
  }

  private static StateRollbackException refused(String message) {
    return new StateRollbackException(StateRollbackException.Reason.REFUSED, message);
  }

  private StackUpdate install(
      StackRowLocks.Locked locked,
      UUID startedByUserId,
      UUID startedByApiTokenId,
      JsonNode deployment,
      Map<String, Object> metadata) {
    StackState state = locked.state();
    Stack stack = locked.stack();
    UUID stackId = state.stackId;

    int nextUpdateVersion = StackUpdate.nextAppliedVersionForLockedStack(stackId);
    Instant now = Instant.now();
    int snapshotVersion = state.baseSnapshotVersion + 1;

    StackUpdate update = new StackUpdate();
    update.stackId = stackId;
    update.kind = StackUpdate.Kind.IMPORT;
    update.status = StackUpdate.Status.SUCCEEDED;
    update.version = nextUpdateVersion;
    update.startJournalSeq = state.journalSeq;
    update.endJournalSeq = state.journalSeq;
    // Lineage fence for historical export: the imported snapshot is not a fold of the prior
    // journal, so versioned assembly must not use it (or anything after it) as a base for
    // earlier versions sharing this journal boundary.
    update.baseSnapshotVersion = snapshotVersion;
    update.metadata = metadata;
    update.startedByUserId = startedByUserId;
    update.startedByApiTokenId = startedByApiTokenId;
    update.startedAt = now;
    update.endedAt = now;
    update.persistAndFlush();

    Snapshot snapshot = new Snapshot();
    snapshot.stackId = stackId;
    snapshot.version = snapshotVersion;
    snapshot.checkpoint = deployment.deepCopy();
    snapshot.compactedFromJournalSeq = state.journalSeq;
    snapshot.resourceCount = snapshot.checkpoint.path("resources").size();
    snapshot.persistAndFlush();

    state.baseSnapshotId = snapshot.id;
    state.baseSnapshotVersion = snapshotVersion;
    state.journalEntriesSinceCompaction = 0;

    stack.version++;
    return update;
  }
}
