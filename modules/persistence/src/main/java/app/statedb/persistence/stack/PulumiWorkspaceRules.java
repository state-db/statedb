package app.statedb.persistence.stack;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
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
}
