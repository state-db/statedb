package app.statedb.persistence.stack;

import app.statedb.persistence.report.RunChanges;
import app.statedb.persistence.update.StackUpdate;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** {@link WorkspaceRules} for a Pulumi stack, whose state is its journal and snapshots. */
@ApplicationScoped
public class PulumiWorkspaceRules implements WorkspaceRules {

  private static final String ROOT_STACK_TYPE = "pulumi:pulumi:Stack";

  @Inject StackAssembler assembler;

  @Override
  public Workspace.Kind kind() {
    return Workspace.Kind.pulumi;
  }

  @Override
  public boolean hasResources(StackRef ref) {
    JsonNode resources = assembler.assemble(ref.stackId()).deployment().required("resources");
    for (JsonNode resource : resources) {
      if (!ROOT_STACK_TYPE.equals(resource.path("type").asText())) {
        return true;
      }
    }
    return false;
  }

  @Override
  public boolean lockedForDelete(StackRef ref, UUID activeUpdateId) {
    return activeUpdateId != null;
  }

  @Override
  public CurrentState currentState(UUID stackId, String stackName) {
    JsonNode deployment = assembler.assemble(stackId).deployment();
    return new CurrentState(
        deployment.path("resources"),
        deployment.path("manifest").path("version").textValue(),
        true);
  }

  @Override
  public Optional<StateExport> export(UUID stackId) {
    AssembledDeployment assembled = assembler.assemble(stackId);
    return Optional.of(new StateExport(assembled.version(), assembled.deployment()));
  }

  @Override
  public Optional<RunChanges> stateChanges(
      StackRef ref, StackUpdate update, int maxSecretScanDepth) {
    return Optional.empty();
  }

  @Override
  public String clientLabel(String runtime) {
    return runtime;
  }

  @Override
  public Map<String, Object> runMetadata(StackUpdate update) {
    return update.metadata == null ? Map.of() : update.metadata;
  }

  @Override
  public String reportTool(StackUpdate update) {
    return "Pulumi";
  }

  @Override
  public String reportRunKind(StackUpdate update) {
    return update.kind.wireValue();
  }

  @Override
  public String consolePath(StackRef ref) {
    return String.join("/", "", "console", ref.orgName(), ref.projectName(), ref.stackName());
  }

  @Override
  public String runConsolePath(StackRef ref, StackUpdate update) {
    return consolePath(ref)
        + (update.dryRun ? "/previews/" + update.id : "/updates/" + update.version);
  }
}
