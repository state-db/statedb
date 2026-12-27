package app.statedb.persistence.stack;

import app.statedb.persistence.report.RunChanges;
import app.statedb.persistence.update.StackUpdate;
import com.fasterxml.jackson.databind.JsonNode;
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

  /** The changes of a run that recorded no events, read from its state instead. */
  Optional<RunChanges> stateChanges(StackRef ref, StackUpdate update, int maxSecretScanDepth);

  /** The client a run's recorded runtime names, as the console shows it. */
  String clientLabel(String runtime);

  /** The run metadata the console may show. */
  Map<String, Object> runMetadata(StackUpdate update);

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

  record StateExport(int version, JsonNode deployment) {}
}
