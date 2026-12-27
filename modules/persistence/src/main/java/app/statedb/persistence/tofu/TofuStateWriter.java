package app.statedb.persistence.tofu;

import app.statedb.persistence.DatabaseClock;
import app.statedb.persistence.PersistenceIds;
import app.statedb.persistence.audit.AuditAction;
import app.statedb.persistence.audit.AuditActor;
import app.statedb.persistence.audit.AuditDetail;
import app.statedb.persistence.audit.AuditEvent;
import app.statedb.persistence.audit.AuditLog;
import app.statedb.persistence.lock.StackLock;
import app.statedb.persistence.stack.Stack;
import app.statedb.persistence.stack.StackRowLocks;
import app.statedb.persistence.stack.StackState;
import app.statedb.persistence.stack.StateRollbackException;
import app.statedb.persistence.update.StackUpdate;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.NoResultException;
import jakarta.transaction.Transactional;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Records an uploaded state as the workspace's current state, with a completed update. */
@ApplicationScoped
public class TofuStateWriter {

  @Inject TofuWorkspaceLock locks;
  @Inject AuditLog audit;

  /** The metadata the CLI sends with a state file. */
  public record Metadata(long serial, String lineage, String md5, boolean force, String client) {}

  /** Checks an announced upload before its state arrives, so the CLI learns of a conflict early. */
  @Transactional
  public Optional<UUID> check(UUID stackId, UUID userId, Metadata metadata) {
    requireValid(metadata);
    lockForWrite(stackId);
    return checkAgainstCurrent(stackId, userId, metadata)
        .filter(head -> !metadata.force() && head.serial() == metadata.serial())
        .map(TofuStateVersion.Head::id);
  }

  /** Writes {@code state} as state version {@code versionId}. */
  @Transactional
  public TofuStateVersion write(
      UUID stackId,
      UUID userId,
      UUID apiTokenId,
      UUID versionId,
      Metadata metadata,
      byte[] state,
      JsonNode redacted) {
    return write(stackId, userId, apiTokenId, versionId, metadata, state, redacted, null);
  }

  private TofuStateVersion write(
      UUID stackId,
      UUID userId,
      UUID apiTokenId,
      UUID versionId,
      Metadata metadata,
      byte[] state,
      JsonNode redacted,
      Map<String, Object> updateMetadata) {
    requireValid(metadata);
    if (!md5Hex(state).equals(metadata.md5())) {
      throw invalid("state does not match its md5");
    }
    JsonNode tree = TofuStateDocument.tree(state);
    Optional<TofuStateDocument.Header> header = TofuStateDocument.header(tree);
    if (header.isPresent()
        && (header.get().serial() != metadata.serial()
            || !header.get().lineage().equals(metadata.lineage()))) {
      throw invalid("serial and lineage do not match the state file");
    }
    lockForWrite(stackId);
    Optional<TofuStateVersion.Head> head = checkAgainstCurrent(stackId, userId, metadata);
    if (!metadata.force() && head.isPresent() && head.get().serial() == metadata.serial()) {
      TofuStateVersion existing = TofuStateVersion.findById(head.get().id());
      addRedacted(existing, redacted);
      return existing;
    }

    if (metadata.force()) {
      auditForcedWrite(stackId, userId, apiTokenId, metadata, head);
    }

    StackState stackState = StackState.find("stackId", stackId).singleResult();
    Optional<StackLock> lock = locks.current(stackId);
    // Postgres stamps the lock, so the run's other times come from the same clock.
    Instant now = DatabaseClock.now();
    StackUpdate update = new StackUpdate();
    update.stackId = stackId;
    update.kind = StackUpdate.Kind.UPDATE;
    update.status = StackUpdate.Status.SUCCEEDED;
    update.version = StackUpdate.nextAppliedVersionForLockedStack(stackId);
    update.startJournalSeq = stackState.journalSeq;
    update.endJournalSeq = stackState.journalSeq;
    update.runtime = metadata.client();
    // Only a restore passes metadata; off the lock, it ends the writes of the apply before it.
    update.metadata =
        updateMetadata != null
            ? updateMetadata
            : lock.<Map<String, Object>>map(l -> Map.of(WRITE_LOCK, l.id.toString())).orElse(null);
    update.startedByUserId = userId;
    update.startedByApiTokenId = apiTokenId;
    update.startedAt = startedAt(lock, head, now);
    update.endedAt = now;
    update.persistAndFlush();

    TofuStateVersion version = new TofuStateVersion();
    version.id = versionId == null ? PersistenceIds.newId() : versionId;
    version.stackId = stackId;
    version.createdAt = now;
    version.updateId = update.id;
    version.version = update.version;
    version.serial = metadata.serial();
    version.lineage = metadata.lineage();
    version.md5 = metadata.md5();
    version.state = state;
    Optional<TofuStateDocument> readable = TofuStateDocument.of(tree);
    if (readable.isPresent()) {
      version.resourceCount = readable.get().managedResourceCount();
    } else {
      version.redactedState = redacted;
      version.resourceCount = TofuRedactedState.resourceCount(redacted);
    }
    version.persistAndFlush();

    Stack.<Stack>findById(stackId).version++;
    return version;
  }

  /** Writes state version {@code sourceId} again as current, with the next serial. */
  @Transactional
  public TofuStateVersion restore(
      UUID stackId, UUID userId, UUID apiTokenId, UUID sourceId, String expectedState) {
    lockForWrite(stackId);
    TofuStateVersion source = TofuStateVersion.findById(sourceId);
    if (source == null || !source.stackId.equals(stackId)) {
      throw new StateRollbackException(
          StateRollbackException.Reason.NOT_FOUND, "no such state version");
    }
    if (!locks.heldBy(stackId, userId)) {
      throw new StateRollbackException(
          StateRollbackException.Reason.BUSY,
          "the workspace must be locked by the caller to restore a state version");
    }
    TofuStateVersion.Head current = TofuStateVersion.currentHead(stackId).orElseThrow();
    if (expectedState != null) {
      StateRollbackException.requireReviewed(
          expectedState, stateToken(stackId, current.version()), current.version());
    }
    Optional<String> refusal =
        restoreRefusal(source, current, TofuStateVersion.findById(current.id()));
    if (refusal.isPresent()) {
      throw refused(refusal.get());
    }
    long serial = current.serial() + 1;
    byte[] state =
        TofuStateDocument.withSerial(source.state, serial)
            .orElseThrow(() -> refused(unreadable(source)));
    StackUpdate sourceUpdate = StackUpdate.findById(source.updateId);
    TofuStateVersion restored =
        write(
            stackId,
            userId,
            apiTokenId,
            null,
            new Metadata(serial, source.lineage, md5Hex(state), false, sourceUpdate.runtime),
            state,
            null,
            Map.of(RESTORED_FROM, Map.of("version", source.version)));
    ObjectNode detail = AuditDetail.of("version", restored.version, "serial", restored.serial);
    detail.put("fromVersion", current.version()).put("fromSerial", current.serial());
    detail.put("toVersion", source.version).put("toSerial", source.serial);
    audit.record(AuditAction.STATE_ROLLBACK, audit.stack(stackId), detail);
    return restored;
  }

  /** {@link #restore} on an unlocked workspace, locked within the transaction. */
  @Transactional
  public TofuStateVersion restoreTakingLock(
      UUID stackId, UUID userId, UUID sourceId, String expectedState) {
    lockForWrite(stackId);
    if (!locks.lock(stackId, userId)) {
      throw new StateRollbackException(
          StateRollbackException.Reason.BUSY,
          "the workspace is locked or an update is running; restore it after the lock is released");
    }
    TofuStateVersion restored = restore(stackId, userId, null, sourceId, expectedState);
    locks.unlock(stackId, userId);
    return restored;
  }

  /** Why {@code source} cannot be restored over {@code current}, if it cannot. */
  public static Optional<String> restoreRefusal(
      TofuStateVersion source, TofuStateVersion.Head current, TofuStateVersion currentState) {
    if (current.id().equals(source.id)) {
      return Optional.of("version " + source.version + " is already the current state");
    }
    if (!source.lineage.equals(current.lineage())) {
      return Optional.of(
          "version "
              + source.version
              + " has lineage "
              + source.lineage
              + " but the current state has lineage "
              + current.lineage()
              + "; state-db does not restore across lineages");
    }
    if (TofuStateDocument.parse(source.state).isEmpty()) {
      return Optional.of(unreadable(source));
    }
    // Restoring readable state over encrypted state would store the workspace unencrypted.
    if (TofuStateDocument.parse(currentState.state).isEmpty()) {
      return Optional.of(
          "the current state is encrypted or not readable, so restoring version "
              + source.version
              + " would store the workspace unencrypted; a forced state-versions upload does"
              + " that until the next encrypted write");
    }
    return Optional.empty();
  }

  private static String unreadable(TofuStateVersion source) {
    return "version "
        + source.version
        + " is encrypted or not readable, so state-db cannot set its serial;"
        + " restore it with a forced state-versions upload instead";
  }

  /** Names the current state for a restore to confirm: the workspace and its version. */
  public static String stateToken(UUID stackId, int currentVersion) {
    return stackId + ":" + currentVersion;
  }

  /** Update metadata naming the state version a restore wrote again. */
  public static final String RESTORED_FROM = "restoredFrom";

  /** Update metadata naming the workspace lock of a write; one apply's snapshots share one lock. */
  public static final String WRITE_LOCK = "lock";

  private static StateRollbackException refused(String message) {
    return new StateRollbackException(StateRollbackException.Reason.REFUSED, message);
  }

  /** Adds a redacted rendering that arrived after its state. */
  @Transactional
  public void attachRedacted(UUID stackId, UUID versionId, ObjectNode part) {
    lockForWrite(stackId);
    TofuStateVersion version = TofuStateVersion.findById(versionId);
    if (version != null) {
      addRedacted(version, part);
    }
  }

  // Readable state keeps no copy. The first full rendering stays: a replay cannot change the count.
  private static void addRedacted(TofuStateVersion version, JsonNode part) {
    if (!(part instanceof ObjectNode object)
        || TofuRedactedState.resourceCount(version.redactedState) != null
        || TofuStateDocument.parse(version.state).isPresent()) {
      return;
    }
    version.redactedState = TofuRedactedState.merge(version.redactedState, object);
    version.resourceCount = TofuRedactedState.resourceCount(version.redactedState);
  }

  // The CLI writes state when it finishes, so a run spans from its lock or the previous write.
  private static Instant startedAt(
      Optional<StackLock> lock, Optional<TofuStateVersion.Head> head, Instant now) {
    Instant start = lock.map(l -> l.lockedAt).orElse(now);
    Instant previous = head.map(TofuStateVersion.Head::createdAt).orElse(null);
    if (previous != null && previous.isAfter(start)) {
      start = previous;
    }
    return start.isAfter(now) ? now : start;
  }

  // A forced write skips the lineage and serial checks; going back or across lineages is audited.
  private void auditForcedWrite(
      UUID stackId,
      UUID userId,
      UUID apiTokenId,
      Metadata metadata,
      Optional<TofuStateVersion.Head> head) {
    head.filter(prior -> overrides(prior, metadata))
        .ifPresent(
            prior ->
                audit.record(
                    AuditActor.viaToken(userId, apiTokenId),
                    AuditAction.STATE_FORCE_WRITE,
                    AuditEvent.Outcome.succeeded,
                    audit.stack(stackId),
                    AuditDetail.of(
                        "serial", metadata.serial(),
                        "previousSerial", prior.serial(),
                        "lineageChanged", lineageChanged(prior, metadata))));
  }

  private static boolean overrides(TofuStateVersion.Head prior, Metadata metadata) {
    return lineageChanged(prior, metadata)
        || metadata.serial() < prior.serial()
        || (metadata.serial() == prior.serial() && !prior.md5().equals(metadata.md5()));
  }

  // An unknown current lineage matches any, as in checkAgainstCurrent.
  private static boolean lineageChanged(TofuStateVersion.Head prior, Metadata metadata) {
    return !prior.lineage().isEmpty() && !prior.lineage().equals(metadata.lineage());
  }

  private static void requireValid(Metadata metadata) {
    if (metadata.serial() < 0) {
      throw invalid("serial must not be negative");
    }
    if (metadata.md5() == null || !metadata.md5().matches("[0-9a-f]{32}")) {
      throw invalid("md5 must be 32 lowercase hex characters");
    }
  }

  static void lockForWrite(UUID stackId) {
    StackRowLocks.lockStateThenStack(stackId).orElseThrow(NoResultException::new);
  }

  private Optional<TofuStateVersion.Head> checkAgainstCurrent(
      UUID stackId, UUID userId, Metadata metadata) {
    if (!locks.heldBy(stackId, userId)) {
      throw new TofuStateRejectedException(
          TofuStateRejectedException.Reason.NOT_LOCKED,
          "the workspace must be locked by the caller to create a state version");
    }
    Optional<TofuStateVersion.Head> current = TofuStateVersion.currentHead(stackId);
    if (current.isEmpty() || metadata.force()) {
      return current;
    }
    TofuStateVersion.Head head = current.get();
    if (!head.lineage().isEmpty() && !head.lineage().equals(metadata.lineage())) {
      throw new TofuStateRejectedException(
          TofuStateRejectedException.Reason.CONFLICT,
          "lineage " + metadata.lineage() + " does not match current lineage " + head.lineage());
    }
    if (metadata.serial() < head.serial()
        || (metadata.serial() == head.serial() && !head.md5().equals(metadata.md5()))) {
      throw new TofuStateRejectedException(
          TofuStateRejectedException.Reason.CONFLICT,
          "serial " + metadata.serial() + " does not follow current serial " + head.serial());
    }
    return current;
  }

  private static TofuStateRejectedException invalid(String message) {
    return new TofuStateRejectedException(TofuStateRejectedException.Reason.INVALID, message);
  }

  static String md5Hex(byte[] bytes) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(bytes));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
