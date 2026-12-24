package app.statedb.persistence.tofu;

import app.statedb.persistence.lock.StackLock;
import app.statedb.persistence.report.RunChanges;
import app.statedb.persistence.stack.StackRef;
import app.statedb.persistence.stack.Workspace;
import app.statedb.persistence.stack.WorkspaceRules;
import app.statedb.persistence.update.StackUpdate;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import jakarta.enterprise.context.ApplicationScoped;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** {@link WorkspaceRules} for a Terraform or OpenTofu workspace, whose state is its uploads. */
@ApplicationScoped
public class TofuWorkspaceRules implements WorkspaceRules {

  @Override
  public Workspace.Kind kind() {
    return Workspace.Kind.tofu;
  }

  @Override
  public boolean hasResources(StackRef ref) {
    // Unreadable (encrypted) state has no count and may still manage resources.
    return TofuStateVersion.currentHead(ref.stackId())
        .map(v -> v.resourceCount() == null || v.resourceCount() > 0)
        .orElse(false);
  }

  @Override
  public boolean lockedForDelete(StackRef ref, UUID activeUpdateId) {
    return activeUpdateId != null
        || StackLock.count("stackId = ?1 and expiresAt > current_timestamp", ref.stackId()) > 0;
  }

  @Override
  public CurrentState currentState(UUID stackId, String stackName) {
    Optional<TofuStateVersion> current = TofuStateVersion.current(stackId);
    Optional<TofuStateDocument> document = current.flatMap(TofuStateVersion::document);
    return new CurrentState(
        document
            .<JsonNode>map(d -> d.consoleResources(stackName))
            .orElse(JsonNodeFactory.instance.arrayNode()),
        current
            .map(version -> StackUpdate.<StackUpdate>findById(version.updateId))
            .map(update -> clientLabel(update.runtime))
            .orElse(null),
        document.isPresent());
  }

  @Override
  public Optional<StateExport> export(UUID stackId) {
    Optional<TofuStateVersion> current = TofuStateVersion.current(stackId);
    return current
        .flatMap(TofuStateVersion::document)
        .map(d -> new StateExport(current.get().version, d.redacted()));
  }

  // An applied run records no events; its changes are its state against the previous one.
  @Override
  public Optional<RunChanges> stateChanges(
      StackRef ref, StackUpdate update, int maxSecretScanDepth) {
    Optional<TofuStateVersion> version =
        TofuStateVersion.<TofuStateVersion>find("updateId", update.id).firstResultOptional();
    Optional<TofuStateVersion> previous =
        version.flatMap(
            v ->
                TofuStateVersion.<TofuStateVersion>find(
                        "stackId = ?1 and version < ?2 order by version desc", v.stackId, v.version)
                    .firstResultOptional());
    return Optional.of(
        TofuRunChanges.between(
            previous.flatMap(TofuStateVersion::document),
            version.flatMap(TofuStateVersion::document),
            ref.stackName(),
            maxSecretScanDepth));
  }

  /** "OpenTofu 1.9.0" or "Terraform 1.10.5", from the runtime the state upload recorded. */
  @Override
  public String clientLabel(String runtime) {
    if (runtime == null || runtime.isBlank()) {
      return null;
    }
    String[] parts = runtime.split(" ", 2);
    String name = "opentofu".equals(parts[0]) ? "OpenTofu" : "Terraform";
    return parts.length > 1 ? name + " " + parts[1] : name;
  }

  @Override
  public Map<String, Object> runMetadata(StackUpdate update) {
    return update.metadata == null ? Map.of() : update.metadata;
  }

  @Override
  public String reportTool(StackUpdate update) {
    return update.runtime != null && update.runtime.startsWith("opentofu")
        ? "OpenTofu"
        : "Terraform";
  }

  @Override
  public String reportRunKind(StackUpdate update) {
    return update.kind.wireValue();
  }

  @Override
  public String consolePath(StackRef ref) {
    return String.join(
        "/", "", "console", ref.orgName(), ref.pathProject(), "workspaces", ref.stackName());
  }

  @Override
  public String runConsolePath(StackRef ref, StackUpdate update) {
    return consolePath(ref) + (update.dryRun ? "/plans/" + update.id : "/runs/" + update.version);
  }
}
