package app.statedb.persistence.stack;

import app.statedb.persistence.report.RunChanges;
import app.statedb.persistence.update.StackUpdate;
import app.statedb.persistence.vcs.CiRunLinks;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Rules that differ between a Pulumi stack and a Terraform workspace. */
public interface WorkspaceRules {

  Workspace.Kind kind();

  /** Whether the state manages resources, or may: unreadable state counts as managing some. */
  boolean hasResources(StackRef ref);

  /** Whether an operation holds the stack, given its active update read under the state lock. */
  boolean lockedForDelete(StackRef ref, UUID activeUpdateId);

  /** The current state in the console's resource shape, and the tool version that wrote it. */
  CurrentState currentState(UUID stackId, String stackName);

  /** The current state as the console downloads it; empty when there is none to export. */
  Optional<StateExport> export(UUID stackId);

  /** A page of the stack's state versions, newest first. */
  StateHistory stateHistory(UUID stackId, int page, int pageSize);

  /** State version {@code version} as the console downloads it, secrets masked; empty if none. */
  Optional<StateExport> export(UUID stackId, int version);

  /** What restoring {@code version} would change, and why the restore would be refused. */
  RestorePreview restorePreview(StackRef ref, int version);

  /** Restores {@code version} as a new current version and returns it. */
  int restore(StackRef ref, UUID userId, int version, String expectedState);

  /** The changes of a run that recorded no events, read from its state instead. */
  Optional<RunChanges> stateChanges(StackRef ref, StackUpdate update, int maxSecretScanDepth);

  /** The client a run's recorded runtime names, as the console shows it. */
  String clientLabel(String runtime);

  /** The run metadata the console may show. */
  Map<String, Object> runMetadata(StackUpdate update);

  /** The CI run that recorded the run, when it sent an acceptable link. */
  Optional<CiRunLinks.CiRun> ciRun(StackRef ref, StackUpdate update);

  /** The tool a change report names: Pulumi, Terraform or OpenTofu. */
  String reportTool(StackUpdate update);

  /** The run kind a change report names. */
  String reportRunKind(StackUpdate update);

  /** The console path of the stack, unencoded. */
  String consolePath(StackRef ref);

  /** The console path of a run: applied runs by version, previews and plans by update id. */
  String runConsolePath(StackRef ref, StackUpdate update);

  /** {@code exportable} is whether {@link #export(UUID)} has state to give. */
  record CurrentState(JsonNode resources, String toolVersion, boolean exportable) {}

  /** The downloadable state: Pulumi's export version, or a Terraform version and serial. */
  record StateExport(int version, Long serial, JsonNode deployment) {}

  /** One state version; {@code resourceCount} is null when unknown. */
  record HistoryEntry(
      int version,
      Long serial,
      Instant createdAt,
      UUID updateId,
      Integer resourceCount,
      Integer restoredFrom,
      boolean downloadable) {}

  record StateHistory(List<HistoryEntry> versions, long total) {}

  /** Resources restoring a version adds, removes and changes; {@code refusal} when refused. */
  record RestorePreview(
      int added,
      int removed,
      int changed,
      String refusal,
      int currentVersion,
      String currentState) {}
}
