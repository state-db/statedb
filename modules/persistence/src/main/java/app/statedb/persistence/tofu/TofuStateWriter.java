package app.statedb.persistence.tofu;

import app.statedb.persistence.DatabaseClock;
import app.statedb.persistence.PersistenceIds;
import app.statedb.persistence.audit.AuditAction;
import app.statedb.persistence.audit.AuditActor;
import app.statedb.persistence.audit.AuditDetail;
import app.statedb.persistence.audit.AuditEvent;
import app.statedb.persistence.audit.AuditLog;
import app.statedb.persistence.stack.Stack;
import app.statedb.persistence.stack.StackRowLocks;
import app.statedb.persistence.stack.StackState;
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
    update.startedByUserId = userId;
    update.startedByApiTokenId = apiTokenId;
    update.startedAt = startedAt(stackId, head, now);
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
  private Instant startedAt(UUID stackId, Optional<TofuStateVersion.Head> head, Instant now) {
    Instant start = locks.current(stackId).map(lock -> lock.lockedAt).orElse(now);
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
