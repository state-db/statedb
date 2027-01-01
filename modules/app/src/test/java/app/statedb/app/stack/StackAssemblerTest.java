package app.statedb.app.stack;

import static io.quarkus.narayana.jta.QuarkusTransaction.requiringNew;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.statedb.app.DatabaseTest;
import app.statedb.persistence.journal.JournalEntry;
import app.statedb.persistence.stack.AssembledDeployment;
import app.statedb.persistence.stack.Snapshot;
import app.statedb.persistence.stack.StackAssembler;
import app.statedb.persistence.stack.StackImporter;
import app.statedb.persistence.stack.StackState;
import app.statedb.persistence.update.StackUpdate;
import app.statedb.testsupport.pulumi.PulumiDeploymentAssert;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@QuarkusTest
class StackAssemblerTest extends DatabaseTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final String CLI_VERSION = "v3.250.1";
  private static final String IMPORT_CLI_VERSION = "v3.251.0";
  private static final String ORG_NAME = "assembler-org";

  private enum JournalKind {
    BEGIN(0),
    SUCCESS(1),
    FAILURE(2),
    REFRESH_SUCCESS(3),
    OUTPUTS(4),
    WRITE(5),
    SECRETS_MANAGER(6),
    REBUILT_BASE_STATE(7),
    UNKNOWN(99);

    private final int wireValue;

    JournalKind(int wireValue) {
      this.wireValue = wireValue;
    }
  }

  @Inject StackAssembler assembler;
  @Inject StackImporter importer;

  private UUID stackId;
  private int updateVersion;
  private int snapshotVersion;
  private long sequence;

  @BeforeEach
  void seed() {
    stackId = db.seedStack(ORG_NAME).stackId();
  }

  // Every assembled export must be a deployment Pulumi itself would load; routing all assembly
  // through this wrapper makes each reducer test double as an integrity regression test.
  private AssembledDeployment assemble() {
    AssembledDeployment assembled = assembler.assemble(stackId);
    PulumiDeploymentAssert.assertIntegrityPasses(assembled.deployment());
    return assembled;
  }

  // Empty export

  @Test
  void emptyStackReturnsEmptyDeployment() {
    AssembledDeployment assembled = assemble();

    // Empty stacks still export as Pulumi DeploymentV3.
    assertEquals(3, assembled.version());
    // Feature flags are only present when resources use v4-only fields.
    assertTrue(assembled.features().isEmpty());
    assertEquals(0, assembled.deployment().required("resources").size());
    // No CLI has written state, so the manifest names none; Pulumi accepts an empty version only
    // with an empty magic.
    assertManifest(assembled.deployment(), "");
  }

  // Manifest version

  @Test
  void manifestNamesTheCliOfTheLatestAppliedUpdate() throws Exception {
    UUID first = update("v3.248.0");
    success(first, 1L, res("a"));
    long v1Boundary = boundaryAfterLastEntry();
    UUID second = update("v3.250.1");
    success(second, 1L, res("b"));

    assertManifest(assemble().deployment(), "v3.250.1");
    assertManifest(assembleAt(v1Boundary, 1).deployment(), "v3.248.0");
  }

  @Test
  void manifestSkipsDryRunsRenamesAndUpdatesWithoutACliVersion() throws Exception {
    UUID applied = update("v3.248.0");
    success(applied, 1L, res("a"));
    insertUpdate(0, true, StackUpdate.Kind.PREVIEW, "v3.252.0");
    insertUpdate(2, false, StackUpdate.Kind.RENAME, "v3.253.0");
    insertUpdate(3, false, StackUpdate.Kind.UPDATE, " \t");
    insertUpdate(4, false, StackUpdate.Kind.UPDATE, null);

    assertManifest(assemble().deployment(), "v3.248.0");
  }

  @Test
  void manifestSkipsAnUpdateThatNeverWroteState() throws Exception {
    UUID applied = update("v3.248.0");
    success(applied, 1L, res("a"));
    insertUpdate(2, false, StackUpdate.Kind.UPDATE, StackUpdate.Status.FAILED, "v3.252.0");

    assertManifest(assemble().deployment(), "v3.248.0");
  }

  @Test
  void manifestNamesTheCliOfAFailedUpdateThatWroteState() throws Exception {
    UUID applied = update("v3.248.0");
    success(applied, 1L, res("a"));
    UUID failed =
        insertUpdate(2, false, StackUpdate.Kind.UPDATE, StackUpdate.Status.FAILED, "v3.252.0");
    success(failed, 2L, res("b"));

    assertManifest(assemble().deployment(), "v3.252.0");
  }

  @Test
  void manifestIgnoresTheVersionStoredInASnapshot() throws Exception {
    installBase("[]", "v3.242.0");
    assertManifest(assemble().deployment(), "");

    UUID update = update("v3.250.1");
    success(update, 1L, res("a"));

    assertManifest(assemble().deployment(), "v3.250.1");
  }

  @Test
  void manifestNamesTheCliBehindAnImportedCheckpoint() throws Exception {
    UUID update = update("v3.250.1");
    success(update, 1L, res("a"));
    long v1Boundary = boundaryAfterLastEntry();
    snapshotInstallingUpdate(v1Boundary, "[" + res("b") + "]", IMPORT_CLI_VERSION);

    JsonNode imported = assemble().deployment();
    assertManifest(imported, IMPORT_CLI_VERSION);
    assertEquals(1, countUrn(imported.required("resources"), urn("b")));
    assertManifest(assembleAt(v1Boundary, 1).deployment(), "v3.250.1");
  }

  @Test
  void manifestNamesTheCliThatWroteTheRestoredVersion() throws Exception {
    UUID first = runningUpdate("v3.248.0");
    success(first, 1L, res("a"));
    endUpdate(first, boundaryAfterLastEntry());
    UUID second = runningUpdate("v3.250.1");
    success(second, 1L, res("b"));
    endUpdate(second, boundaryAfterLastEntry());
    assertManifest(assemble().deployment(), "v3.250.1");

    String reviewed =
        requiringNew()
            .call(() -> StackImporter.stateToken(stackId, 2, assembler.assemble(stackId)));
    importer.restoreVersion(stackId, null, 1, reviewed);

    JsonNode restored = assemble().deployment();
    assertManifest(restored, "v3.248.0");
    assertEquals(1, restored.required("resources").size());
    assertEquals(1, countUrn(restored.required("resources"), urn("a")));
  }

  @Test
  void manifestIsEmptyWhenTheImportedCheckpointNamesNoCli() throws Exception {
    UUID update = update("v3.250.1");
    success(update, 1L, res("a"));
    snapshotInstallingUpdate(boundaryAfterLastEntry(), "[" + res("b") + "]");

    JsonNode imported = assemble().deployment();
    assertManifest(imported, "");
    assertEquals(1, countUrn(imported.required("resources"), urn("b")));
  }

  // Pulumi derives magic from the version, so the two must agree.
  private static void assertManifest(JsonNode deployment, String version) {
    JsonNode manifest = deployment.required("manifest");
    assertEquals(version, manifest.required("version").asText());
    assertEquals(version.isEmpty() ? "" : sha256Hex(version), manifest.required("magic").asText());
  }

  private static String sha256Hex(String value) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
    } catch (java.security.NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  // Basic resource journal replay

  @Test
  void successAppendsState() throws Exception {
    UUID update = update();
    begin(update, 1L, "creating", res("a"));
    entry(update, JournalKind.SUCCESS, 1L, "{\"state\":" + res("a") + "}");

    JsonNode resources = assemble().deployment().required("resources");

    assertEquals(1, resources.size());
    assertEquals(urn("a"), resources.get(0).required("urn").asText());
  }

  @Test
  void writeEntryUsesNewSnapshotAsBaseForFollowingReplay() throws Exception {
    UUID update = update();
    entry(
        update,
        JournalKind.WRITE,
        0L,
        "{\"newSnapshot\":{"
            + "\"secrets_providers\":{\"type\":\"service\",\"state\":{\"url\":\"u\"}},"
            + "\"metadata\":{\"tag\":\"from-write\"},"
            + "\"resources\":["
            + resource("base", "\"sourcePosition\":\"project:///old.ts#1,1\"")
            + "]}}");
    successReplaceOld(
        update, 1L, 0L, resource("base", "\"sourcePosition\":\"project:///new.ts#2,1\""));

    JsonNode deployment = assemble().deployment();
    JsonNode resources = deployment.required("resources");

    assertEquals(1, resources.size());
    assertEquals(1, countUrn(resources, urn("base")));
    assertEquals(
        "project:///new.ts#2,1", find(resources, "base").required("sourcePosition").asText());
    assertEquals("from-write", deployment.required("metadata").required("tag").asText());
    assertEquals("service", deployment.required("secrets_providers").required("type").asText());
  }

  @Test
  void successRemoveOldDropsBaseAtIndex() throws Exception {
    UUID update = update();
    write(update, "[" + res("a") + "," + res("b") + "," + res("c") + "," + res("d") + "]");
    entry(update, JournalKind.SUCCESS, 1L, "remove_old", 1L, "{}");

    JsonNode resources = assemble().deployment().required("resources");

    assertEquals(3, resources.size());
    assertEquals(urn("a"), resources.get(0).required("urn").asText());
    assertEquals(urn("c"), resources.get(1).required("urn").asText());
    assertEquals(urn("d"), resources.get(2).required("urn").asText());
  }

  @Test
  void successRemoveNewDropsNewByOpId() throws Exception {
    UUID update = update();
    success(update, 1L, res("a"));
    success(update, 2L, res("b"));
    success(update, 3L, res("c"));
    success(update, 4L, res("d"));
    entry(update, JournalKind.SUCCESS, 5L, "remove_new", 2L, "{}");

    JsonNode resources = assemble().deployment().required("resources");

    assertEquals(3, resources.size());
    assertEquals(urn("a"), resources.get(0).required("urn").asText());
    assertEquals(urn("c"), resources.get(1).required("urn").asText());
    assertEquals(urn("d"), resources.get(2).required("urn").asText());
  }

  @Test
  void successDeleteAndPendingReplacementMutateResources() throws Exception {
    UUID update = update();
    write(update, "[" + res("base-delete") + "," + res("base-pending") + "]");
    success(update, 1L, res("new-delete"));
    success(update, 2L, res("new-pending"));
    // delete marks a resource as delete=true in export; remove actually drops it from export.
    entry(update, JournalKind.SUCCESS, 3L, "delete_old", 0L, "{}");
    entry(update, JournalKind.SUCCESS, 4L, "pending_replacement_old", 1L, "{}");
    entry(update, JournalKind.SUCCESS, 5L, "delete_new", 1L, "{}");
    entry(update, JournalKind.SUCCESS, 6L, "pending_replacement_new", 2L, "{}");

    JsonNode resources = assemble().deployment().required("resources");

    assertTrue(find(resources, "new-delete").required("delete").asBoolean());
    assertTrue(find(resources, "new-pending").required("pendingReplacement").asBoolean());
    assertTrue(find(resources, "base-delete").required("delete").asBoolean());
    assertTrue(find(resources, "base-pending").required("pendingReplacement").asBoolean());
  }

  @Test
  void failureClearsOnlyMatchingPendingOp() throws Exception {
    UUID update = update();
    begin(update, 1L, "creating", res("a"));
    begin(update, 2L, "creating", res("b"));
    entry(update, JournalKind.FAILURE, 1L, "{}");

    JsonNode pending = assemble().deployment().required("pending_operations");

    assertEquals(1, pending.size());
    assertEquals(urn("b"), pending.get(0).required("resource").required("urn").asText());
  }

  @Test
  void failedCreateLeavesNoResourceAndNoPendingOp() throws Exception {
    UUID update = update();
    begin(update, 1L, "creating", res("orphan"));
    entry(update, JournalKind.FAILURE, 1L, "{}");

    JsonNode deployment = assemble().deployment();

    assertEquals(0, deployment.required("resources").size());
    assertFalse(deployment.has("pending_operations"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"creating", "updating", "deleting", "reading", "importing"})
  void allBeginOpTypesSurfaceAsPendingOperations(String opType) throws Exception {
    UUID update = update();
    begin(update, 1L, opType, res("r"));

    JsonNode pending = assemble().deployment().required("pending_operations");

    assertEquals(1, pending.size());
    assertEquals(opType, pending.get(0).required("type").asText());
    assertEquals(urn("r"), pending.get(0).required("resource").required("urn").asText());
  }

  // Refresh and dependency repair

  @Test
  void refreshSuccessClearsPendingOperation() throws Exception {
    UUID update = update();
    begin(update, 1L, "reading", res("r"));
    entry(update, JournalKind.REFRESH_SUCCESS, 1L, "{}");

    JsonNode deployment = assemble().deployment();

    assertFalse(deployment.has("pending_operations"));
  }

  @Test
  void refreshSuccessRemoveOldWithStateReplacesBaseAtIndex() throws Exception {
    UUID update = update();
    write(update, "[" + resource("a", "\"sourcePosition\":\"project:///old.ts#1,1\"") + "]");

    entry(
        update,
        JournalKind.REFRESH_SUCCESS,
        1L,
        "remove_old",
        0L,
        "{\"state\":" + resource("a", "\"sourcePosition\":\"project:///refreshed.ts#2,1\"") + "}");

    JsonNode resources = assemble().deployment().required("resources");

    assertEquals(1, resources.size());
    assertEquals(1, countUrn(resources, urn("a")));
    assertEquals(
        "project:///refreshed.ts#2,1", find(resources, "a").required("sourcePosition").asText());
  }

  @Test
  void refreshSuccessRemoveOldWithoutStateDeletesBaseAtIndex() throws Exception {
    UUID update = update();
    write(update, "[" + res("removed") + "," + res("survivor") + "]");

    entry(update, JournalKind.REFRESH_SUCCESS, 1L, "remove_old", 0L, "{}");

    JsonNode resources = assemble().deployment().required("resources");

    assertEquals(1, resources.size());
    assertEquals(urn("survivor"), resources.get(0).required("urn").asText());
  }

  @Test
  void refreshSuccessRemoveNewReplacesNewResourceByOperationId() throws Exception {
    UUID update = update();
    success(update, 1L, resource("a", "\"sourcePosition\":\"project:///old.ts#1,1\""));

    entry(
        update,
        JournalKind.REFRESH_SUCCESS,
        1L,
        "remove_new",
        1L,
        "{\"state\":" + resource("a", "\"sourcePosition\":\"project:///refreshed.ts#2,1\"") + "}");

    JsonNode resources = assemble().deployment().required("resources");

    assertEquals(1, resources.size());
    assertEquals(1, countUrn(resources, urn("a")));
    assertEquals(
        "project:///refreshed.ts#2,1", find(resources, "a").required("sourcePosition").asText());
  }

  @Test
  void refreshSuccessRemoveNewWithoutStateRemovesNewResourceByOperationId() throws Exception {
    UUID update = update();
    success(update, 1L, res("removed"));
    success(update, 2L, res("survivor"));

    entry(update, JournalKind.REFRESH_SUCCESS, 1L, "remove_new", 1L, "{}");

    JsonNode resources = assemble().deployment().required("resources");

    assertEquals(1, resources.size());
    assertEquals(urn("survivor"), resources.get(0).required("urn").asText());
  }

  @ParameterizedTest
  @ValueSource(strings = {"updating", "reading", "deleting", "importing"})
  void nonCreatingBasePendingOperationsAreDropped(String opType) throws Exception {
    UUID update = update();
    entry(
        update,
        JournalKind.WRITE,
        0L,
        "{\"newSnapshot\":{\"resources\":[],\"pending_operations\":["
            + "{\"type\":\""
            + opType
            + "\",\"resource\":"
            + res("x")
            + "}]}}");

    JsonNode deployment = assemble().deployment();

    assertFalse(deployment.has("pending_operations"));
  }

  @Test
  void refreshSuccessRebuildsAllDanglingReferencesTogether() throws Exception {
    UUID update = update();
    write(
        update,
        "["
            + res("parent")
            + ","
            + res("keeper")
            + ","
            + resource(
                "child",
                "\"parent\":\""
                    + urn("parent")
                    + "\",\"dependencies\":[\""
                    + urn("parent")
                    + "\"],\"propertyDependencies\":{\"input\":[\""
                    + urn("parent")
                    + "\",\""
                    + urn("keeper")
                    + "\"]},\"replaceWith\":[\""
                    + urn("parent")
                    + "\"],\"deletedWith\":\""
                    + urn("parent")
                    + "\"")
            + "]");
    entry(update, JournalKind.REFRESH_SUCCESS, 1L, "remove_old", 0L, "{}");

    JsonNode child = find(assemble().deployment().required("resources"), "child");
    JsonNode inputDeps = child.required("propertyDependencies").required("input");

    assertFalse(child.required("dependencies").elements().hasNext());
    assertEquals(1, inputDeps.size());
    assertEquals(urn("keeper"), inputDeps.get(0).asText());
    assertEquals("", child.required("replaceWith").get(0).asText());
    assertEquals("", child.required("deletedWith").asText());
    assertEquals("", child.required("parent").asText());
  }

  // Stack outputs and secrets

  @Test
  void outputsReplacesNewByOpId() throws Exception {
    UUID update = update();
    success(update, 1L, resource("stack", "\"type\":\"pulumi:pulumi:Stack\""));
    entry(
        update,
        JournalKind.OUTPUTS,
        1L,
        "remove_new",
        1L,
        "{\"state\":"
            + resource(
                "stack", "\"type\":\"pulumi:pulumi:Stack\",\"outputs\":{\"petName\":\"spot\"}")
            + "}");

    JsonNode stack = find(assemble().deployment().required("resources"), "stack");

    assertEquals("spot", stack.required("outputs").required("petName").asText());
  }

  @Test
  void secretsManagerSetsProviderAndElidesNoOp() throws Exception {
    UUID update = update();
    entry(
        update,
        JournalKind.SECRETS_MANAGER,
        0L,
        "{\"secretsProvider\":{\"type\":\"service\",\"state\":{\"url\":\"u\"}}}");
    // Second entry has matching type+state but adds an extraneous field. The
    // elide branch (sameSecretsProvider) compares only type+state, so a working
    // elision keeps the first provider node verbatim and the extra field never
    // makes it into the assembled output. Without elision, the second entry
    // wholesale-replaces secrets_providers and `extra` would leak through.
    entry(
        update,
        JournalKind.SECRETS_MANAGER,
        0L,
        "{\"secretsProvider\":{\"type\":\"service\",\"state\":{\"url\":\"u\"},\"extra\":\"x\"}}");

    JsonNode provider = assemble().deployment().required("secrets_providers");

    assertEquals("service", provider.required("type").asText());
    assertFalse(provider.has("extra"));
  }

  @Test
  void secretsManagerReplacesChangedProviderAndCanClearIt() throws Exception {
    UUID update = update();
    entry(
        update,
        JournalKind.SECRETS_MANAGER,
        0L,
        "{\"secretsProvider\":{\"type\":\"service\",\"state\":{\"url\":\"service-a\"}}}");
    entry(
        update,
        JournalKind.SECRETS_MANAGER,
        0L,
        "{\"secretsProvider\":{\"type\":\"service\",\"state\":{\"url\":\"service-b\"}}}");

    JsonNode replaced = assemble().deployment().required("secrets_providers");

    assertEquals("service", replaced.required("type").asText());
    assertEquals("service-b", replaced.required("state").required("url").asText());

    entry(
        update,
        JournalKind.SECRETS_MANAGER,
        0L,
        "{\"secretsProvider\":{\"type\":\"passphrase\",\"state\":{\"salt\":\"abc\"}}}");

    JsonNode changedType = assemble().deployment().required("secrets_providers");

    assertEquals("passphrase", changedType.required("type").asText());
    assertEquals("abc", changedType.required("state").required("salt").asText());

    entry(update, JournalKind.SECRETS_MANAGER, 0L, "{\"secretsProvider\":null}");

    assertFalse(assemble().deployment().has("secrets_providers"));
  }

  @Test
  void encryptedSecretValuesArePreservedInJournalStateEntries() throws Exception {
    JsonNode expected = MAPPER.readTree(secretValue("ciphertext-1"));
    UUID update = update();

    success(update, 1L, resource("component", "\"inputs\":{\"password\":" + expected + "}"));
    success(update, 2L, resource("stack", "\"type\":\"pulumi:pulumi:Stack\""));
    entry(
        update,
        JournalKind.OUTPUTS,
        2L,
        "remove_new",
        2L,
        "{\"state\":"
            + resource(
                "stack",
                "\"type\":\"pulumi:pulumi:Stack\",\"outputs\":{\"password\":" + expected + "}")
            + "}");

    JsonNode beforeWrite = assemble().deployment().required("resources");
    assertEquals(expected, find(beforeWrite, "component").required("inputs").required("password"));
    assertEquals(expected, find(beforeWrite, "stack").required("outputs").required("password"));

    write(
        update, "[" + resource("from-write", "\"outputs\":{\"password\":" + expected + "}") + "]");

    JsonNode afterWrite = assemble().deployment().required("resources");

    assertEquals(expected, find(afterWrite, "from-write").required("outputs").required("password"));
  }

  // Journal boundaries and update isolation

  @Test
  void rebuiltBaseStatePromotesNewToBase() throws Exception {
    UUID update = update();
    success(update, 1L, res("a"));
    entry(update, JournalKind.REBUILT_BASE_STATE, 0L, "{}");
    success(update, 2L, res("b"));

    JsonNode resources = assemble().deployment().required("resources");

    assertEquals(2, resources.size());
    assertEquals(urn("b"), resources.get(0).required("urn").asText());
    assertEquals(urn("a"), resources.get(1).required("urn").asText());
  }

  @Test
  void outOfOrderRebuiltBaseStateWithLaterRemoveNewDoesNotCrashExport() throws Exception {
    UUID update = update();
    success(update, 1L, res("a"));
    entry(update, JournalKind.REBUILT_BASE_STATE, 0L, "{}");
    entry(
        update,
        JournalKind.REFRESH_SUCCESS,
        2L,
        "remove_new",
        1L,
        "{\"state\":" + res("a-refreshed") + "}");

    JsonNode resources = assemble().deployment().required("resources");

    assertEquals(1, resources.size());
    assertEquals(urn("a"), resources.get(0).required("urn").asText());
  }

  @Test
  void postRebuildMutationsAddressPostRebuildResourcesByResetIndex() throws Exception {
    UUID update = update();
    // Pre-rebuild additions advance the new-resource list before RebuiltBaseState clears it.
    success(update, 1L, res("pre-a"));
    success(update, 2L, res("pre-b"));
    entry(update, JournalKind.REBUILT_BASE_STATE, 0L, "{}");

    // Post-rebuild additions must start at index 0 of the reset newResources list.
    success(update, 10L, resource("stack", "\"type\":\"pulumi:pulumi:Stack\""));
    success(update, 11L, resource("refreshed", "\"sourcePosition\":\"project:///old.ts#1,1\""));
    success(update, 12L, res("deleted"));
    success(update, 13L, res("pending-repl"));
    success(update, 14L, res("removed-by-success"));
    success(update, 15L, res("removed-by-refresh"));

    entry(
        update,
        JournalKind.OUTPUTS,
        10L,
        "remove_new",
        10L,
        "{\"state\":"
            + resource("stack", "\"type\":\"pulumi:pulumi:Stack\",\"outputs\":{\"answer\":\"42\"}")
            + "}");
    entry(
        update,
        JournalKind.REFRESH_SUCCESS,
        11L,
        "remove_new",
        11L,
        "{\"state\":"
            + resource("refreshed", "\"sourcePosition\":\"project:///refreshed.ts#2,1\"")
            + "}");
    entry(update, JournalKind.SUCCESS, 20L, "delete_new", 12L, "{}");
    entry(update, JournalKind.SUCCESS, 21L, "pending_replacement_new", 13L, "{}");
    entry(update, JournalKind.SUCCESS, 22L, "remove_new", 14L, "{}");
    entry(update, JournalKind.REFRESH_SUCCESS, 23L, "remove_new", 15L, "{}");

    JsonNode resources = assemble().deployment().required("resources");

    assertEquals(6, resources.size());
    assertEquals("42", find(resources, "stack").required("outputs").required("answer").asText());
    assertEquals(
        "project:///refreshed.ts#2,1",
        find(resources, "refreshed").required("sourcePosition").asText());
    assertTrue(find(resources, "deleted").required("delete").asBoolean());
    assertTrue(find(resources, "pending-repl").required("pendingReplacement").asBoolean());
    assertEquals(0, countUrn(resources, urn("removed-by-success")));
    assertEquals(0, countUrn(resources, urn("removed-by-refresh")));
    assertEquals(1, countUrn(resources, urn("pre-a")));
    assertEquals(1, countUrn(resources, urn("pre-b")));
  }

  @Test
  void malformedStoredJournalPayloadsAreIgnoredWithoutCorruptingState() throws Exception {
    UUID update = update();
    success(update, 1L, res("valid"));
    entry(update, JournalKind.BEGIN, 2L, "{\"operation\":\"not-an-object\"}");
    entry(update, JournalKind.SUCCESS, 3L, "remove_new", 1L, "{\"state\":\"not-an-object\"}");
    entry(update, JournalKind.REFRESH_SUCCESS, 4L, "remove_new", 1L, "{\"state\":123}");
    entry(update, JournalKind.OUTPUTS, 5L, "remove_new", 1L, "{\"state\":[\"not-an-object\"]}");
    entry(update, JournalKind.WRITE, 0L, "{\"newSnapshot\":\"not-an-object\"}");
    entry(update, JournalKind.SECRETS_MANAGER, 0L, "{\"secretsProvider\":\"not-an-object\"}");

    JsonNode resources = assemble().deployment().required("resources");

    assertEquals(1, resources.size());
    assertEquals(urn("valid"), resources.get(0).required("urn").asText());
  }

  @Test
  void crossUpdateOpIdReuseIsolated() throws Exception {
    UUID first = update();
    success(first, 1L, res("first"));
    UUID second = update();
    success(second, 1L, res("second"));

    JsonNode resources = assemble().deployment().required("resources");

    assertEquals(2, resources.size());
    assertEquals(urn("second"), resources.get(0).required("urn").asText());
    assertEquals(urn("first"), resources.get(1).required("urn").asText());
  }

  @Test
  void normalizeUrnReferencesFollowsAliasesAndSetsFeatures() throws Exception {
    UUID update = update();
    success(
        update,
        1L,
        resource("a", "\"aliases\":[\"" + urn("old-a") + "\"],\"viewOf\":\"" + urn("view") + "\""));
    success(update, 2L, resource("c", "\"dependencies\":[\"" + urn("old-a") + "\"]"));

    AssembledDeployment assembled = assemble();
    JsonNode resources = assembled.deployment().required("resources");

    // viewOf is a v4-only deployment feature, so it upgrades the export shape.
    assertEquals(4, assembled.version());
    assertEquals("views", assembled.features().get(0));
    assertEquals(urn("a"), find(resources, "c").required("dependencies").get(0).asText());
    assertFalse(find(resources, "a").has("aliases"));
  }

  // Same-step and replacement behavior captured from Pulumi journal shape

  // A same-step success can carry updated checkpoint metadata; remove_old must make that state
  // replace the base row instead of appending a duplicate resource with the same URN.
  @Test
  void sameSuccessReplacesBaseResourceMetadataWithoutDuplicatingResource() throws Exception {
    UUID update = update();
    write(update, "[" + resource("a", "\"sourcePosition\":\"project:///old.ts#1,1\"") + "]");

    // Pulumi SameStep is represented here as Begin followed by Success(remove_old).
    entry(update, JournalKind.BEGIN, 1L, "{}");
    successReplaceOld(
        update, 1L, 0L, resource("a", "\"sourcePosition\":\"project:///new.ts#2,1\""));

    JsonNode resources = assemble().deployment().required("resources");

    assertEquals(1, resources.size());
    assertEquals(1, countUrn(resources, urn("a")));
    assertEquals(urn("a"), resources.get(0).required("urn").asText());
    assertEquals("project:///new.ts#2,1", resources.get(0).required("sourcePosition").asText());
  }

  // Even if a run only has elidable same-step writes, replay must still produce a normal final
  // deployment with no leftover pending operations or duplicate base/new resources.
  @Test
  void onlyElidedSameEntriesStillProduceValidFinalExport() throws Exception {
    UUID update = update();
    write(update, "[" + res("a") + "," + res("b") + "]");

    entry(update, JournalKind.BEGIN, 1L, "{}");
    successReplaceOld(update, 1L, 0L, res("a"));
    entry(update, JournalKind.BEGIN, 2L, "{}");
    successReplaceOld(update, 2L, 1L, res("b"));

    JsonNode deployment = assemble().deployment();
    JsonNode resources = deployment.required("resources");

    assertEquals(2, resources.size());
    assertFalse(deployment.has("pending_operations"));
    assertEquals(1, countUrn(resources, urn("a")));
    assertEquals(1, countUrn(resources, urn("b")));
    assertManifest(deployment, CLI_VERSION);
  }

  // Dependency-only same changes are real checkpoint changes: each success replaces its old base
  // index, and the merged export must preserve Pulumi's final topological order.
  @Test
  void sameDependencyChangesReplaceBaseAndPreserveFinalOrder() throws Exception {
    UUID update = update();
    write(
        update,
        "[" + res("a") + "," + resource("b", "\"dependencies\":[\"" + urn("a") + "\"]") + "]");

    // Each SameStep is represented as Begin followed by Success(remove_old).
    entry(update, JournalKind.BEGIN, 2L, "{}");
    successReplaceOld(update, 2L, 1L, res("b"));
    entry(update, JournalKind.BEGIN, 1L, "{}");
    successReplaceOld(update, 1L, 0L, resource("a", "\"dependencies\":[\"" + urn("b") + "\"]"));

    JsonNode resources = assemble().deployment().required("resources");

    assertEquals(2, resources.size());
    assertEquals(urn("b"), resources.get(0).required("urn").asText());
    assertFalse(resources.get(0).has("dependencies"));
    assertEquals(urn("a"), resources.get(1).required("urn").asText());
    assertEquals(urn("b"), resources.get(1).required("dependencies").get(0).asText());
  }

  // Pulumi's vexing deployment merge keeps both versions of a replaced URN: the live replacement
  // appears in the current-plan DAG, while the old base resource is preserved as delete=true after
  // untouched base-only dependencies that it still references.
  @Test
  void vexingReplacementMergePreservesTopologicalOrderAndDeletionState() throws Exception {
    UUID update = update();
    write(
        update,
        "["
            + res("a")
            + ","
            + resource("b", "\"dependencies\":[\"" + urn("a") + "\"]")
            + ","
            + resource("c", "\"dependencies\":[\"" + urn("a") + "\",\"" + urn("b") + "\"]")
            + ","
            + resource("d", "\"dependencies\":[\"" + urn("c") + "\"]")
            + ","
            + resource("e", "\"dependencies\":[\"" + urn("c") + "\"]")
            + "]");

    // SameStep for b removes its dependency on a.
    entry(update, JournalKind.BEGIN, 1L, "{}");
    successReplaceOld(update, 1L, 1L, res("b"));

    // CreateReplacement for c creates the new c and marks old c as pending deletion.
    begin(update, 2L, "creating", resource("c", "\"dependencies\":[\"" + urn("b") + "\"]"));
    entry(
        update,
        JournalKind.SUCCESS,
        2L,
        "delete_old",
        2L,
        "{\"state\":" + resource("c", "\"dependencies\":[\"" + urn("b") + "\"]") + "}");

    // Replace itself produces no journal row; the old c remains until a later delete step.

    // Update d points at the replacement c in the current-plan DAG.
    begin(update, 3L, "updating", resource("d", "\"dependencies\":[\"" + urn("c") + "\"]"));
    successReplaceOld(update, 3L, 3L, resource("d", "\"dependencies\":[\"" + urn("c") + "\"]"));

    JsonNode deployment = assemble().deployment();
    JsonNode resources = deployment.required("resources");

    assertEquals(6, resources.size());
    assertEquals(urn("b"), resources.get(0).required("urn").asText());
    assertEquals(urn("c"), resources.get(1).required("urn").asText());
    assertEquals(urn("d"), resources.get(2).required("urn").asText());
    assertEquals(urn("a"), resources.get(3).required("urn").asText());
    assertEquals(urn("c"), resources.get(4).required("urn").asText());
    assertEquals(urn("e"), resources.get(5).required("urn").asText());

    assertFalse(resources.get(0).has("dependencies"));
    assertEquals(urn("b"), resources.get(1).required("dependencies").get(0).asText());
    assertEquals(urn("c"), resources.get(2).required("dependencies").get(0).asText());
    assertFalse(resources.get(3).has("dependencies"));
    assertTrue(resources.get(4).required("delete").asBoolean());
    assertEquals(urn("a"), resources.get(4).required("dependencies").get(0).asText());
    assertEquals(urn("b"), resources.get(4).required("dependencies").get(1).asText());
    assertEquals(urn("c"), resources.get(5).required("dependencies").get(0).asText());
    assertFalse(deployment.has("pending_operations"));
    assertReferencesPointToPriorResources(resources);
  }

  // Non-dependency same changes should be carried by the replacement state, not lost because the
  // engine called the step "same". The engine processes providers and parents topologically before
  // their consumers, so the update replays same-steps for provider2 and parent ahead of "a" —
  // otherwise "a" would jump ahead of its references in the merged export.
  @Test
  void meaningfulSameChangesReplaceBaseResource() throws Exception {
    UUID update = update();
    String provider1Urn = "urn:pulumi:dev::proj::pulumi:providers:pkg::provider1";
    String provider2Urn = "urn:pulumi:dev::proj::pulumi:providers:pkg::provider2";
    String provider1 = provider1Urn + "::id1";
    String provider2 = provider2Urn + "::id2";
    write(
        update,
        "["
            + resourceWithUrn(
                provider1Urn, "pulumi:providers:pkg", "\"custom\":true,\"id\":\"id1\"")
            + ","
            + resourceWithUrn(urn("parent"), "pkg:index:Parent", "\"custom\":true")
            + ","
            + resource("a", "\"provider\":\"" + provider1 + "\"")
            + "]");

    entry(update, JournalKind.BEGIN, 1L, "{}");
    success(
        update,
        1L,
        resourceWithUrn(provider2Urn, "pulumi:providers:pkg", "\"custom\":true,\"id\":\"id2\""));
    successReplaceOld(
        update, 2L, 1L, resourceWithUrn(urn("parent"), "pkg:index:Parent", "\"custom\":true"));
    successReplaceOld(
        update,
        3L,
        2L,
        resourceWithUrn(
            urn("a"),
            "pkg:index:a",
            "\"custom\":false,\"provider\":\""
                + provider2
                + "\",\"parent\":\""
                + urn("parent")
                + "\",\"protect\":true,\"outputs\":{\"name\":\"changed\"}"));

    JsonNode resources = assemble().deployment().required("resources");
    JsonNode a = find(resources, "a");

    assertEquals(4, resources.size());
    assertFalse(a.required("custom").asBoolean());
    assertEquals(provider2, a.required("provider").asText());
    assertEquals(urn("parent"), a.required("parent").asText());
    assertTrue(a.required("protect").asBoolean());
    assertEquals("changed", a.required("outputs").required("name").asText());
  }

  // A same-step alias/URN change must flow through the normal Pulumi reference-normalization path
  // so dependents point at the canonical URN and transient aliases do not leak into export.
  @Test
  void sameAliasChangesRewriteUrnReferences() throws Exception {
    UUID update = update();
    String oldUrn = urn("old-a");
    String newUrn = urn("a");
    write(
        update,
        "["
            + resourceWithUrn(oldUrn, "pkg:index:a", "\"custom\":true")
            + ","
            + resource("dependent", "\"dependencies\":[\"" + oldUrn + "\"]")
            + "]");

    entry(update, JournalKind.BEGIN, 1L, "{}");
    successReplaceOld(
        update,
        1L,
        0L,
        resourceWithUrn(newUrn, "pkg:index:a", "\"custom\":true,\"aliases\":[\"" + oldUrn + "\"]"));

    JsonNode resources = assemble().deployment().required("resources");
    JsonNode a = find(resources, "a");
    JsonNode dependent = find(resources, "dependent");

    assertEquals(2, resources.size());
    assertEquals(newUrn, a.required("urn").asText());
    assertFalse(a.has("aliases"));
    assertEquals(newUrn, dependent.required("dependencies").get(0).asText());
  }

  // Source-position-only edits should not force an intermediate replacement; the metadata changes
  // only when Pulumi's close flush writes the final snapshot.
  @Test
  void sourcePositionOnlySameDoesNotReplaceBaseUntilCloseFlush() throws Exception {
    UUID update = update();
    write(update, "[" + resource("a", "\"sourcePosition\":\"project:///old.ts#1,1\"") + "]");

    JsonNode beforeFlush = assemble().deployment().required("resources");
    assertEquals(1, beforeFlush.size());
    assertEquals(
        "project:///old.ts#1,1", find(beforeFlush, "a").required("sourcePosition").asText());

    write(update, "[" + resource("a", "\"sourcePosition\":\"project:///new.ts#1,1\"") + "]");

    JsonNode afterFlush = assemble().deployment().required("resources");
    assertEquals(1, afterFlush.size());
    assertEquals(1, countUrn(afterFlush, urn("a")));
    assertEquals(
        "project:///new.ts#1,1", find(afterFlush, "a").required("sourcePosition").asText());
  }

  // Historical (per-version) bounded replay

  @Test
  void assembleAtReturnsStateAsOfBoundary() throws Exception {
    UUID first = update();
    success(first, 1L, res("a"));
    long v1Boundary = boundaryAfterLastEntry();
    UUID second = update();
    success(second, 1L, res("b"));

    JsonNode historical = assembleAt(v1Boundary, 1).deployment().required("resources");
    assertEquals(1, historical.size());
    assertEquals(urn("a"), historical.get(0).required("urn").asText());

    JsonNode current = assemble().deployment().required("resources");
    assertEquals(2, current.size());
  }

  // assembleAt must find its base snapshot by boundary position, not via
  // stack_state.base_snapshot_id (which is never set here).
  @Test
  void assembleAtUsesNearestSnapshotAtOrBelowBoundary() throws Exception {
    long snapshotBoundary = boundaryAfterLastEntry();
    persistSnapshot(snapshotBoundary, "[" + res("from-snapshot") + "]");
    UUID update = update();
    success(update, 1L, res("after"));
    long boundary = boundaryAfterLastEntry();

    JsonNode resources = assembleAt(boundary, 1).deployment().required("resources");

    assertEquals(2, resources.size());
    assertEquals(urn("after"), resources.get(0).required("urn").asText());
    assertEquals(urn("from-snapshot"), resources.get(1).required("urn").asText());
  }

  @Test
  void assembleAtIgnoresSnapshotsBeyondBoundary() throws Exception {
    UUID first = update();
    success(first, 1L, res("a"));
    long v1Boundary = boundaryAfterLastEntry();
    UUID second = update();
    success(second, 1L, res("b"));
    persistSnapshot(boundaryAfterLastEntry(), "[" + res("newer-state") + "]");

    JsonNode resources = assembleAt(v1Boundary, 1).deployment().required("resources");

    assertEquals(1, resources.size());
    assertEquals(urn("a"), resources.get(0).required("urn").asText());
  }

  // Import and rename install snapshots without advancing the journal, so a later version's
  // snapshot can sit exactly on an earlier version's boundary. The baseSnapshotVersion fence
  // must keep it from serving as that earlier version's base.
  @Test
  void assembleAtFencesSnapshotsInstalledByLaterVersions() throws Exception {
    UUID first = update();
    success(first, 1L, res("a"));
    long v1Boundary = boundaryAfterLastEntry();
    snapshotInstallingUpdate(v1Boundary, "[" + res("imported") + "]");

    JsonNode v1 = assembleAt(v1Boundary, 1).deployment().required("resources");
    assertEquals(1, v1.size());
    assertEquals(urn("a"), v1.get(0).required("urn").asText());

    JsonNode v2 = assembleAt(v1Boundary, 2).deployment().required("resources");
    assertEquals(1, v2.size());
    assertEquals(urn("imported"), v2.get(0).required("urn").asText());
  }

  @Test
  void assembleAtResolvesSameBoundaryImportsByVersionOrder() throws Exception {
    snapshotInstallingUpdate(0L, "[" + res("first-import") + "]");
    snapshotInstallingUpdate(0L, "[" + res("second-import") + "]");

    JsonNode v1 = assembleAt(0L, 1).deployment().required("resources");
    assertEquals(urn("first-import"), v1.get(0).required("urn").asText());

    JsonNode v2 = assembleAt(0L, 2).deployment().required("resources");
    assertEquals(urn("second-import"), v2.get(0).required("urn").asText());
  }

  // Error handling

  @Test
  void unknownKindThrowsWithContext() throws Exception {
    UUID update = update();
    entry(update, JournalKind.UNKNOWN, 0L, "{}");

    IllegalStateException e = assertThrows(IllegalStateException.class, () -> assemble());

    assertTrue(e.getMessage().contains("stack=" + stackId));
    assertTrue(e.getMessage().contains("update=" + update));
    assertTrue(e.getMessage().contains("kind=" + JournalKind.UNKNOWN.wireValue));
  }

  private AssembledDeployment assembleAt(long endJournalSeq, int version) {
    AssembledDeployment assembled = assembler.assembleAt(stackId, endJournalSeq, version);
    PulumiDeploymentAssert.assertIntegrityPasses(assembled.deployment());
    return assembled;
  }

  // Mirrors production sequencing: JournalAppender advances journal_seq to last-entry+1, so a
  // completed update's end_journal_seq (and a snapshot boundary) sits in a gap no entry occupies.
  private long boundaryAfterLastEntry() {
    return ++sequence;
  }

  private void persistSnapshot(long boundary, String resources) throws Exception {
    persistSnapshot(boundary, resources, null);
  }

  // Makes a snapshot the live base, as compaction and stack creation do.
  private void installBase(String resources, String manifestVersion) throws Exception {
    installBase(0L, resources, manifestVersion);
  }

  private void installBase(long boundary, String resources, String manifestVersion)
      throws Exception {
    UUID snapshotId = persistSnapshot(boundary, resources, manifestVersion);
    int version = snapshotVersion;
    requiringNew()
        .run(
            () -> {
              StackState state = StackState.find("stackId", stackId).firstResult();
              state.baseSnapshotId = snapshotId;
              state.baseSnapshotVersion = version;
              state.persistAndFlush();
            });
  }

  private UUID persistSnapshot(long boundary, String resources, String manifestVersion)
      throws Exception {
    ObjectNode checkpoint = (ObjectNode) MAPPER.readTree("{\"resources\":" + resources + "}");
    if (manifestVersion != null) {
      checkpoint
          .putObject("manifest")
          .put("magic", sha256Hex(manifestVersion))
          .put("version", manifestVersion);
    }
    int version = ++snapshotVersion;
    return requiringNew()
        .call(
            () -> {
              Snapshot snapshot = new Snapshot();
              snapshot.stackId = stackId;
              snapshot.version = version;
              snapshot.checkpoint = checkpoint;
              snapshot.compactedFromJournalSeq = boundary;
              snapshot.resourceCount = checkpoint.path("resources").size();
              snapshot.persistAndFlush();
              return snapshot.id;
            });
  }

  // Mirrors StackImporter/StackRenamer: an applied version that installs a snapshot at the
  // current boundary without writing journal entries, stamping the baseSnapshotVersion fence.
  private void snapshotInstallingUpdate(long boundary, String resources) throws Exception {
    snapshotInstallingUpdate(boundary, resources, null);
  }

  private void snapshotInstallingUpdate(long boundary, String resources, String manifestVersion)
      throws Exception {
    installBase(boundary, resources, manifestVersion);
    int version = ++updateVersion;
    int installedSnapshotVersion = snapshotVersion;
    requiringNew()
        .run(
            () -> {
              StackUpdate update = new StackUpdate();
              update.stackId = stackId;
              update.version = version;
              update.kind = StackUpdate.Kind.IMPORT;
              update.status = StackUpdate.Status.SUCCEEDED;
              update.startJournalSeq = boundary;
              update.endJournalSeq = boundary;
              update.baseSnapshotVersion = installedSnapshotVersion;
              update.startedAt = Instant.now();
              update.persistAndFlush();
            });
  }

  private UUID runningUpdate(String pulumiVersion) {
    return insertUpdate(
        ++updateVersion,
        false,
        StackUpdate.Kind.UPDATE,
        StackUpdate.Status.IN_PROGRESS,
        pulumiVersion);
  }

  // Ends an update at the journal position a restore reads, as the appender and lease do.
  private void endUpdate(UUID updateId, long boundary) {
    requiringNew()
        .run(
            () -> {
              StackUpdate update = StackUpdate.findById(updateId);
              update.status = StackUpdate.Status.SUCCEEDED;
              update.endJournalSeq = boundary;
              update.endedAt = Instant.now();
              StackState.<StackState>find("stackId", stackId).firstResult().journalSeq = boundary;
            });
  }

  private UUID update() {
    return update(CLI_VERSION);
  }

  private UUID update(String pulumiVersion) {
    return insertUpdate(++updateVersion, false, StackUpdate.Kind.UPDATE, pulumiVersion);
  }

  private UUID insertUpdate(
      int version, boolean dryRun, StackUpdate.Kind kind, String pulumiVersion) {
    return insertUpdate(version, dryRun, kind, StackUpdate.Status.SUCCEEDED, pulumiVersion);
  }

  private UUID insertUpdate(
      int version,
      boolean dryRun,
      StackUpdate.Kind kind,
      StackUpdate.Status status,
      String pulumiVersion) {
    if (version > updateVersion) {
      updateVersion = version;
    }
    return requiringNew()
        .call(
            () -> {
              StackUpdate update = new StackUpdate();
              update.stackId = stackId;
              update.version = version;
              update.dryRun = dryRun;
              update.kind = kind;
              update.status = status;
              update.pulumiVersion = pulumiVersion;
              update.startJournalSeq = sequence;
              update.startedAt = Instant.now();
              update.persistAndFlush();
              return update.id;
            });
  }

  private void begin(UUID updateId, long operationId, String operationType, String resource)
      throws Exception {
    entry(
        updateId,
        JournalKind.BEGIN,
        operationId,
        "{\"operation\":{\"resource\":" + resource + ",\"type\":\"" + operationType + "\"}}");
  }

  private void success(UUID updateId, long operationId, String resource) throws Exception {
    entry(updateId, JournalKind.SUCCESS, operationId, "{\"state\":" + resource + "}");
  }

  private void successReplaceOld(UUID updateId, long operationId, long removeOld, String resource)
      throws Exception {
    entry(
        updateId,
        JournalKind.SUCCESS,
        operationId,
        "remove_old",
        removeOld,
        "{\"state\":" + resource + "}");
  }

  private void write(UUID updateId, String resources) throws Exception {
    entry(updateId, JournalKind.WRITE, 0L, "{\"newSnapshot\":{\"resources\":" + resources + "}}");
  }

  private void entry(UUID updateId, JournalKind kind, long operationId, String payload)
      throws Exception {
    entry(updateId, kind, operationId, null, (Long) null, payload);
  }

  private void entry(
      UUID updateId,
      JournalKind kind,
      long operationId,
      String promoted,
      Long value,
      String payload)
      throws Exception {
    long seq = ++sequence;
    JsonNode parsed = MAPPER.readTree(payload);
    requiringNew()
        .run(
            () -> {
              JournalEntry entry = new JournalEntry();
              entry.stackId = stackId;
              entry.updateId = updateId;
              entry.sequenceId = seq;
              entry.wireSequenceId = seq;
              entry.kind = (short) kind.wireValue;
              entry.operationId = operationId;
              entry.payload = parsed;
              setPromotedField(entry, promoted, value);
              entry.persistAndFlush();
            });
  }

  private static void setPromotedField(JournalEntry entry, String promoted, Long value) {
    if (promoted == null) return;
    switch (promoted) {
      case "remove_old" -> entry.removeOld = value;
      case "remove_new" -> entry.removeNew = value;
      case "delete_old" -> entry.deleteOld = value;
      case "delete_new" -> entry.deleteNew = value;
      case "pending_replacement_old" -> entry.pendingReplacementOld = value;
      case "pending_replacement_new" -> entry.pendingReplacementNew = value;
      default -> throw new IllegalArgumentException("unknown promoted journal field: " + promoted);
    }
  }

  private JsonNode find(JsonNode resources, String name) {
    String urn = urn(name);
    for (JsonNode resource : resources) {
      if (urn.equals(resource.required("urn").asText())) return resource;
    }
    throw new AssertionError("resource not found: " + urn);
  }

  private int countUrn(JsonNode resources, String urn) {
    int count = 0;
    for (JsonNode resource : resources) {
      if (urn.equals(resource.required("urn").asText())) count++;
    }
    return count;
  }

  private void assertReferencesPointToPriorResources(JsonNode resources) {
    java.util.Set<String> seen = new java.util.HashSet<>();
    for (JsonNode resource : resources) {
      String urn = resource.required("urn").asText();
      assertUrnArrayReferencesSeen(resource, "dependencies", seen);
      assertUrnArrayReferencesSeen(resource, "replaceWith", seen);

      String parent = resource.path("parent").asText("");
      if (!parent.isEmpty()) assertTrue(seen.contains(parent), "parent not seen before " + urn);

      String provider = resource.path("provider").asText("");
      if (!provider.isEmpty()) {
        int sep = provider.lastIndexOf("::");
        String providerUrn = sep < 0 ? provider : provider.substring(0, sep);
        assertTrue(seen.contains(providerUrn), "provider not seen before " + urn);
      }

      seen.add(urn);
    }
  }

  private void assertUrnArrayReferencesSeen(
      JsonNode resource, String field, java.util.Set<String> seen) {
    JsonNode values = resource.get(field);
    if (values == null || !values.isArray()) return;
    for (JsonNode value : values) {
      String urn = value.asText("");
      if (!urn.isEmpty()) {
        assertTrue(
            seen.contains(urn),
            field + " reference not seen before " + resource.required("urn").asText() + ": " + urn);
      }
    }
  }

  private String res(String name) {
    return resource(name, "");
  }

  private String resource(String name, String extra) {
    String fields =
        "\"urn\":\"" + urn(name) + "\",\"type\":\"pkg:index:" + name + "\",\"custom\":true";
    if (!extra.isBlank()) fields += "," + extra;
    return "{" + fields + "}";
  }

  private String resourceWithUrn(String urn, String type, String extra) {
    String fields = "\"urn\":\"" + urn + "\",\"type\":\"" + type + "\"";
    if (!extra.isBlank()) fields += "," + extra;
    return "{" + fields + "}";
  }

  private String urn(String name) {
    return "urn:pulumi:dev::proj::pkg:index:" + name + "::" + name;
  }

  private String secretValue(String ciphertext) {
    return "{\"4dabf18193072939515e22adb298388d\":\"1b47061264138c4ac30d75fd1eb44270\","
        + "\"ciphertext\":\""
        + ciphertext
        + "\"}";
  }
}
