package app.statedb.persistence.tofu;

import app.statedb.persistence.PersistenceIds;
import app.statedb.persistence.lock.LeaseTokenHasher;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityNotFoundException;
import jakarta.persistence.LockModeType;
import jakarta.persistence.NoResultException;
import jakarta.transaction.Transactional;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** Two-step state uploads; the PUTs carry no API token, so each holds a single-use token. */
@ApplicationScoped
public class TofuStateUploads {

  private static final Duration LIFETIME = Duration.ofHours(1);

  @Inject TofuStateWriter writer;

  /** {@code token} is the secret embedded in the upload URLs; only its hash is stored. */
  public record Started(UUID uploadId, String token, UUID stateVersionId) {}

  /** {@code redacted} is the redacted rendering sent with the announcement, if any. */
  @Transactional
  public Started start(
      UUID stackId,
      UUID userId,
      UUID apiTokenId,
      TofuStateWriter.Metadata metadata,
      JsonNode redacted) {
    // The CLI reads back the id it is given, so a repeat of the current state reuses that id.
    UUID versionId = writer.check(stackId, userId, metadata).orElseGet(PersistenceIds::newId);
    TofuStateUpload.delete(
        "stackId = ?1 and (expiresAt < ?2 or stateVersionId = ?3)",
        stackId,
        Instant.now(),
        versionId);
    UUID token = UUID.randomUUID();
    TofuStateUpload upload = new TofuStateUpload();
    upload.stackId = stackId;
    upload.stateVersionId = versionId;
    upload.userId = userId;
    upload.apiTokenId = apiTokenId;
    upload.serial = metadata.serial();
    upload.lineage = metadata.lineage();
    upload.md5 = metadata.md5();
    upload.force = metadata.force();
    upload.client = metadata.client();
    upload.redactedState = redacted;
    upload.tokenHash = LeaseTokenHasher.hash(token);
    upload.expiresAt = Instant.now().plus(LIFETIME);
    upload.persist();
    return new Started(upload.id, token.toString(), upload.stateVersionId);
  }

  /** Writes the uploaded state. */
  @Transactional
  public Optional<TofuStateVersion> receiveState(UUID uploadId, String token, byte[] state) {
    Optional<TofuStateUpload> found = authorized(uploadId, token);
    if (found.isEmpty()) {
      return Optional.empty();
    }
    TofuStateUpload upload = found.get();
    if (upload.finalizedAt != null) {
      return TofuStateVersion.findByIdOptional(upload.stateVersionId);
    }
    TofuStateVersion version =
        writer.write(
            upload.stackId,
            upload.userId,
            upload.apiTokenId,
            upload.stateVersionId,
            new TofuStateWriter.Metadata(
                upload.serial, upload.lineage, upload.md5, upload.force, upload.client),
            state,
            upload.redactedState);
    upload.finalizedAt = Instant.now();
    upload.redactedState = null;
    return Optional.of(version);
  }

  /** Receives the {@code json-state} rendering, which arrives before or after the state. */
  @Transactional
  public boolean receiveJsonState(UUID uploadId, String token, byte[] jsonState) {
    Optional<TofuStateUpload> found = authorized(uploadId, token);
    if (found.isEmpty()) {
      return false;
    }
    TofuStateUpload upload = found.get();
    TofuRedactedState.fromJsonState(jsonState)
        .ifPresent(
            part -> {
              if (upload.finalizedAt == null) {
                if (TofuRedactedState.resourceCount(upload.redactedState) == null) {
                  upload.redactedState = TofuRedactedState.merge(upload.redactedState, part);
                }
              } else {
                writer.attachRedacted(upload.stackId, upload.stateVersionId, part);
              }
            });
    return true;
  }

  // State and rendering arrive concurrently, so the upload locks, after the locks writers take.
  private static Optional<TofuStateUpload> authorized(UUID uploadId, String token) {
    Optional<TofuStateUpload> found =
        parseToken(token)
            .map(LeaseTokenHasher::hash)
            .flatMap(
                hash ->
                    TofuStateUpload.<TofuStateUpload>findByIdOptional(uploadId)
                        .filter(u -> u.expiresAt.isAfter(Instant.now()))
                        .filter(u -> LeaseTokenHasher.constantTimeEquals(u.tokenHash, hash)));
    if (found.isEmpty()) {
      return found;
    }
    try {
      TofuStateWriter.lockForWrite(found.get().stackId);
      TofuStateUpload.getEntityManager().refresh(found.get(), LockModeType.PESSIMISTIC_WRITE);
    } catch (NoResultException | EntityNotFoundException e) {
      return Optional.empty();
    }
    return found;
  }

  private static Optional<UUID> parseToken(String token) {
    try {
      return Optional.of(UUID.fromString(token));
    } catch (IllegalArgumentException e) {
      return Optional.empty();
    }
  }
}
