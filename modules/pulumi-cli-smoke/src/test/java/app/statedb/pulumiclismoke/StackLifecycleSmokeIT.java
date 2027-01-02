package app.statedb.pulumiclismoke;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.statedb.testsupport.pulumi.PulumiDeploymentAssert;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.quarkus.test.junit.QuarkusTest;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Smoke coverage for stack lifecycle and whole-checkpoint state I/O:
 *
 * <pre>
 *   stack init / ls / rm      createsListsAndRemovesAnEmptyStack
 *   stack select --create     selectCreateMakesAMissingStackAndReusesAnExistingOne
 *   stack rm (--force)        removesAStackWithResourcesOnlyWithForce
 *   stack export / import     importsAndExportsAStackCheckpoint
 *   stack export --version    exportsAPriorVersionAfterTheStackIsEmptied
 *   v4 replaceWith export     loadsV4ReplaceWithExportOnSubsequentPreview
 * </pre>
 */
@QuarkusTest
class StackLifecycleSmokeIT extends PulumiSmokeBase {

  private static final String PET_TYPE = "random:index/randomPet:RandomPet";
  private static final String QUALIFIED_STACK = ORG + "/recorder-test/" + STACK;
  private static final String V4_PROJECT = "v4-features";
  private static final String V4_STACK = ORG + "/" + V4_PROJECT + "/" + STACK;

  @Override
  protected boolean useServiceAccountLifecycleCredential() {
    return true;
  }

  @Test
  void createsListsAndRemovesAnEmptyStack() throws Exception {
    String backendUrl = exposeBackend();
    pulumi = recorderProjectContainer();
    pulumi.start();

    execResult("pulumi login " + backendUrl);
    assertEquals("Acme Test User", execResult("pulumi whoami").getStdout().trim());
    execResult("pulumi stack init " + QUALIFIED_STACK);

    // The CLI elides the default org from listed names; qualify them so the owner is asserted.
    JsonNode stacksAfterInit = execJson("pulumi stack ls --json --fully-qualify-stack-names");
    assertTrue(
        stackNames(stacksAfterInit).contains(QUALIFIED_STACK),
        () -> "stack ls should include " + QUALIFIED_STACK + ":\n" + stacksAfterInit);

    execResult("pulumi stack rm " + QUALIFIED_STACK + " --yes");

    JsonNode stacksAfterRemove = execJson("pulumi stack ls --json --fully-qualify-stack-names");
    assertFalse(
        stackNames(stacksAfterRemove).contains(QUALIFIED_STACK),
        () -> "stack ls should not include " + QUALIFIED_STACK + ":\n" + stacksAfterRemove);
  }

  /** The CLI reads status from the body's {@code code}: 404 creates, 409 rejects a duplicate. */
  @Test
  void selectCreateMakesAMissingStackAndReusesAnExistingOne() throws Exception {
    String backendUrl = exposeBackend();
    pulumi = recorderProjectContainer();
    pulumi.start();

    execResult("pulumi login " + backendUrl);
    execResult("pulumi stack select --create " + QUALIFIED_STACK);
    JsonNode stacks = execJson("pulumi stack ls --json --fully-qualify-stack-names");
    assertTrue(
        stackNames(stacks).contains(QUALIFIED_STACK),
        () -> "stack ls should include " + QUALIFIED_STACK + ":\n" + stacks);

    execResult("pulumi stack select --create " + QUALIFIED_STACK);
    var duplicate = execAllowingFailure("pulumi stack init " + QUALIFIED_STACK);
    assertTrue(duplicate.getExitCode() != 0, "init of an existing stack should fail");
    assertContains(duplicate.getStderr(), "stack '" + QUALIFIED_STACK + "' already exists");
  }

  /** The CLI offers {@code --force} only for a 400 carrying Pulumi's exact message. */
  @Test
  void removesAStackWithResourcesOnlyWithForce() throws Exception {
    String backendUrl = exposeBackend();
    pulumi = recorderProjectContainer();
    pulumi.start();

    execResult("pulumi login " + backendUrl);
    execResult("pulumi stack init " + QUALIFIED_STACK);
    execResult("pulumi up --yes --non-interactive --skip-preview");

    var rejected = execAllowingFailure("pulumi stack rm " + QUALIFIED_STACK + " --yes");
    assertTrue(rejected.getExitCode() != 0, "rm of a stack with resources should fail");
    assertContains(rejected.getStderr(), "still has resources; removal rejected");
    assertContains(rejected.getStderr(), "pulumi stack rm --force");

    execResult("pulumi stack rm " + QUALIFIED_STACK + " --force --yes");
    JsonNode stacks = execJson("pulumi stack ls --json --fully-qualify-stack-names");
    assertFalse(
        stackNames(stacks).contains(QUALIFIED_STACK),
        () -> "stack ls should not include " + QUALIFIED_STACK + ":\n" + stacks);
  }

  @Test
  void importsAndExportsAStackCheckpoint() throws Exception {
    String backendUrl = exposeBackend();
    pulumi = recorderProjectContainer();
    pulumi.start();

    execResult("pulumi login " + backendUrl);
    execResult("pulumi stack init " + QUALIFIED_STACK);
    execResult("pulumi stack export --file /workspace/import.json");
    JsonNode before = execJson("cat /workspace/import.json");

    execResult("pulumi stack import --file /workspace/import.json");

    JsonNode after = execJson("pulumi stack export");
    assertEquals(normalizeExport(before), normalizeExport(after));
  }

  /**
   * {@code pulumi stack export --version N} reads a completed update by version number. The stack
   * is destroyed first so the historical answer cannot come from the head state: after the destroy
   * the current export is empty, while version 1 still has to carry everything the {@code up}
   * created.
   */
  @Test
  void exportsAPriorVersionAfterTheStackIsEmptied() throws Exception {
    String backendUrl = exposeBackend();
    pulumi = recorderProjectContainer();
    pulumi.start();

    execResult("pulumi login " + backendUrl);
    execResult("pulumi stack init " + QUALIFIED_STACK);
    execResult("pulumi up --yes --non-interactive --skip-preview");

    JsonNode atVersionOne = execJson("pulumi stack export --version 1");
    requireResource(atVersionOne, PET_TYPE, "pet");
    // The manifest names the CLI that wrote the state, not a version the server pins.
    String cliVersion = execResult("pulumi version").getStdout().trim();
    assertEquals(cliVersion, atVersionOne.at("/deployment/manifest/version").asText());

    execResult("pulumi destroy --yes --non-interactive --skip-preview");

    JsonNode head = execJson("pulumi stack export");
    assertTrue(
        head.required("deployment").required("resources").isEmpty(),
        () -> "the destroy should leave the head export empty:\n" + head);

    // The same version still assembles to the same deployment: the export replays the journal up
    // to version 1's boundary, so the destroy that came after it must not show through. Only the
    // manifest differs — its timestamp is stamped when the deployment is assembled.
    JsonNode afterDestroy = execJson("pulumi stack export --version 1");
    assertEquals(normalizeExport(atVersionOne), normalizeExport(afterDestroy));

    // The destroy is itself a version; addressing it returns the emptied state, and there is no
    // version 3 to address.
    JsonNode atVersionTwo = execJson("pulumi stack export --version 2");
    assertTrue(
        atVersionTwo.required("deployment").required("resources").isEmpty(),
        () -> "version 2 is the destroy, so its export should be empty:\n" + atVersionTwo);
    assertFalse(
        execAllowingFailure("pulumi stack export --version 3").getExitCode() == 0,
        "there is no version 3 to export");
  }

  /**
   * {@code replaceWith} promotes the assembled checkpoint to deployment schema v4. A follow-up
   * {@code pulumi preview} loads that v4 export back into the CLI and fails if the feature name
   * does not match Pulumi's wire spelling.
   */
  @Test
  void loadsV4ReplaceWithExportOnSubsequentPreview() throws Exception {
    String backendUrl = exposeBackend();
    pulumi = singleProjectContainer(replaceWithProject());
    pulumi.start();

    execResult("pulumi login " + backendUrl);
    execResult("pulumi stack init " + V4_STACK);
    execResult("pulumi up --yes --non-interactive --skip-preview");

    JsonNode exported = execJson("pulumi stack export");
    assertEquals(4, exported.required("version").asInt(), () -> "expected v4 export:\n" + exported);
    List<String> features = new ArrayList<>();
    exported.required("features").forEach(feature -> features.add(feature.asText()));
    assertEquals(List.of("replaceWith"), features, () -> "unexpected v4 features:\n" + exported);
    String triggerUrn = requireResource(exported, PET_TYPE, "trigger").required("urn").asText();
    JsonNode dependent = requireResource(exported, PET_TYPE, "dependent");
    assertEquals(triggerUrn, dependent.required("replaceWith").get(0).asText());
    PulumiDeploymentAssert.assertIntegrityPasses(exported);

    execResult("pulumi preview --expect-no-changes --non-interactive");
  }

  private static String replaceWithProject() {
    return """
        name: %s
        runtime: yaml
        description: Smoke project exercising deployment v4 replaceWith feature export.
        resources:
          trigger:
            type: random:RandomPet
            properties:
              length: 2
          dependent:
            type: random:RandomPet
            properties:
              length: 2
            options:
              replaceWith:
                - ${trigger}
        """
        .formatted(V4_PROJECT);
  }

  private static JsonNode normalizeExport(JsonNode exported) {
    ObjectNode normalized = exported.deepCopy();
    JsonNode deployment = normalized.get("deployment");
    if (deployment instanceof ObjectNode object) {
      object.remove("manifest");
      JsonNode metadata = object.get("metadata");
      if (metadata != null && metadata.isObject() && metadata.isEmpty()) {
        object.remove("metadata");
      }
    }
    return normalized;
  }
}
