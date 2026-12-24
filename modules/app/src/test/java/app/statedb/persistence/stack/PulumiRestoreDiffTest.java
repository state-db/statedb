package app.statedb.persistence.stack;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

class PulumiRestoreDiffTest {

  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String PET = "urn:pulumi:dev::app::random:index/randomPet:RandomPet::pet";

  // A replacement leaves the old resource pending deletion under the same URN as its successor.
  @Test
  void aPendingDeleteCopyCountsApartFromTheLiveResource() throws Exception {
    JsonNode current =
        JSON.readTree(
            """
            [{"urn": "%1$s", "outputs": {"id": "new"}},
             {"urn": "%1$s", "delete": true, "outputs": {"id": "old"}}]
            """
                .formatted(PET));
    JsonNode restored =
        JSON.readTree(
            """
            [{"urn": "%1$s", "outputs": {"id": "new"}, "created": "2026-01-01T00:00:00Z"}]
            """
                .formatted(PET));

    WorkspaceRules.RestorePreview preview =
        PulumiWorkspaceRules.diff(current, restored, null, 2, "2:0");
    assertEquals(0, preview.added());
    assertEquals(1, preview.removed());
    assertEquals(0, preview.changed());

    WorkspaceRules.RestorePreview back =
        PulumiWorkspaceRules.diff(restored, current, null, 2, "2:0");
    assertEquals(1, back.added());
    assertEquals(0, back.removed());
    assertEquals(0, back.changed());
  }
}
