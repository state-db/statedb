package app.statedb.app.console;

import static app.statedb.app.console.LocalGlassTestSupport.COOKIE;
import static app.statedb.app.console.LocalGlassTestSupport.PASSWORD;
import static app.statedb.app.console.LocalGlassTestSupport.login;
import static io.quarkus.narayana.jta.QuarkusTransaction.requiringNew;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.statedb.app.DatabaseTest;
import app.statedb.app.Races;
import app.statedb.app.TestDb;
import app.statedb.app.audit.AccessRows;
import app.statedb.app.audit.AuditEvents;
import app.statedb.persistence.audit.AuditAction;
import app.statedb.persistence.audit.AuditEvent;
import app.statedb.persistence.audit.DataAccess;
import app.statedb.persistence.audit.DataAccessAction;
import app.statedb.persistence.journal.JournalAppender;
import app.statedb.persistence.lock.StackLockCanceller;
import app.statedb.persistence.stack.PulumiWorkspaceRules;
import app.statedb.persistence.stack.StackRef;
import app.statedb.persistence.stack.StackRowLocks;
import app.statedb.persistence.stack.StackState;
import app.statedb.persistence.update.StackUpdate;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.quarkus.test.junit.QuarkusTest;
import io.restassured.path.json.JsonPath;
import io.restassured.specification.RequestSpecification;
import jakarta.inject.Inject;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Restoring an earlier Pulumi checkpoint from the console, through the import path. */
@QuarkusTest
class PulumiStateRollbackTest extends DatabaseTest {

  private static final String ORG = "pulumi-rollback";
  private static final String TOKEN = "pulumi-rollback-token";
  private static final String STACK = "/pulumi/api/stacks/" + ORG + "/app/dev/";
  private static final String CONSOLE = "/api/workspaces/" + ORG + "/app/dev/state-versions";
  private static final String ROOT = "urn:pulumi:dev::app::pulumi:pulumi:Stack::app-dev";
  private static final String PET = "urn:pulumi:dev::app::random:index/randomPet:RandomPet::";
  private static final String KEPT = PET + "kept";
  private static final String LATER = PET + "later";

  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String SECRET_SIG = "4dabf18193072939515e22adb298388d";

  @Inject PulumiWorkspaceRules rules;
  @Inject StackLockCanceller canceller;
  @Inject JournalAppender appender;

  private StackRef ref;
  private UUID stackId;
  private String cookie;

  @BeforeEach
  void seed() {
    TestDb.SeededStackOwner owner = db.seedOwnerWithStack(ORG, TOKEN, "app", "dev");
    ref = owner.stack();
    stackId = ref.stackId();
    cookie = login(PASSWORD).statusCode(200).extract().cookie(COOKIE);
  }

  @Test
  void aRestoreInstallsTheOldCheckpointWithItsSecrets() {
    String ciphertext = encrypt("hunter2");
    importDeployment(deployment(provider("dev"), resource(KEPT, secret(ciphertext))));
    importDeployment(deployment(provider("dev"), resource(LATER, Map.of("id", "later"))));

    JsonPath preview =
        console().get(CONSOLE + "/1/restore-preview").then().statusCode(200).extract().jsonPath();
    assertEquals(1, preview.getInt("added"));
    assertEquals(1, preview.getInt("removed"));
    assertEquals(0, preview.getInt("changed"));
    assertNull(preview.getString("refusal"));

    console()
        .post(CONSOLE + "/1/restore?current=" + preview.getString("currentState"))
        .then()
        .statusCode(200)
        .body("version", equalTo(3));

    JsonPath export = pulumi().get(STACK + "export").then().statusCode(200).extract().jsonPath();
    assertEquals(List.of(ROOT, KEPT), export.getList("deployment.resources.urn"));
    String restored = export.getString("deployment.resources[1].outputs.password.ciphertext");
    assertEquals(ciphertext, restored);
    pulumi()
        .contentType("application/json")
        .body(Map.of("ciphertext", restored))
        .post(STACK + "decrypt")
        .then()
        .statusCode(200)
        .body("plaintext", equalTo("hunter2"));

    JsonPath history = console().get(CONSOLE).then().statusCode(200).extract().jsonPath();
    assertEquals(List.of(3, 2, 1), history.getList("versions.version"));
    assertEquals(List.of(2, 2, 2), history.getList("versions.resourceCount"));
    assertEquals(List.of(true, true, true), history.getList("versions.downloadable"));
    assertEquals(1, history.getInt("versions[0].restoredFrom"));

    AuditEvent event = AuditEvents.only(AuditAction.STATE_ROLLBACK);
    assertEquals(2, event.detail.path("fromVersion").asInt());
    assertEquals(1, event.detail.path("toVersion").asInt());
    assertEquals(3, event.detail.path("version").asInt());
  }

  @Test
  void aRestoreIsRefusedWhileAnUpdateRuns() {
    importDeployment(deployment(provider("dev"), resource(KEPT, Map.of("id", "kept"))));
    importDeployment(deployment(provider("dev"), resource(LATER, Map.of("id", "later"))));
    String reviewed = reviewed(1);
    db.seedActiveUpdate(stackId, StackUpdate.Kind.UPDATE);

    console()
        .post(CONSOLE + "/1/restore?current=" + reviewed)
        .then()
        .statusCode(409)
        .body(containsString("an update is running"));
    assertTrue(AuditEvents.of(AuditAction.STATE_ROLLBACK).isEmpty());
  }

  @Test
  void aRestoreAcrossASecretsProviderChangeIsRefused() {
    importDeployment(deployment(provider("dev"), resource(KEPT, Map.of("id", "kept"))));
    importDeployment(deployment(passphrase(), resource(KEPT, Map.of("id", "kept"))));

    assertEquals(
        "the stack's secrets provider changed after version 1,"
            + " so its secrets would not decrypt with the current provider",
        console().get(CONSOLE + "/1/restore-preview").then().extract().path("refusal"));
    String reviewed = reviewed(1);
    console().post(CONSOLE + "/1/restore?current=" + reviewed).then().statusCode(422);
    console().post(CONSOLE + "/2/restore?current=" + reviewed).then().statusCode(422);
    console().post(CONSOLE + "/9/restore?current=" + reviewed).then().statusCode(404);
    assertTrue(AuditEvents.of(AuditAction.STATE_ROLLBACK).isEmpty());
  }

  @Test
  void downloadingAnOldVersionIsRecordedWithSecretsMasked() throws Exception {
    String ciphertext = encrypt("hunter2");
    importDeployment(deployment(provider("dev"), resource(KEPT, secret(ciphertext))));
    importDeployment(deployment(provider("dev"), resource(LATER, Map.of("id", "later"))));

    AccessRows.awaitFreshBucket(em);
    String download =
        console().get(CONSOLE + "/1/download").then().statusCode(200).extract().asString();
    assertFalse(download.contains(ciphertext));
    JsonPath body = JsonPath.from(download);
    assertEquals(3, body.getInt("version"));
    assertEquals(List.of(ROOT, KEPT), body.getList("deployment.resources.urn"));
    assertEquals("[secret]", body.getString("deployment.resources[1].outputs.password"));
    assertEquals("[secret]", body.getString("deployment.secrets_providers"));
    DataAccess row = AccessRows.only(DataAccessAction.STATE_DOWNLOAD);
    assertEquals(1, row.detail.path("versions").path(0).asInt());
    assertEquals("console", row.detail.path("via").path(0).asText());
  }

  @Test
  void aRestoreConfirmedAgainstAnOlderStateIsRefused() {
    importDeployment(deployment(provider("dev"), resource(KEPT, Map.of("id", "kept"))));
    importDeployment(deployment(provider("dev"), resource(LATER, Map.of("id", "later"))));
    String reviewed = reviewed(1);
    importDeployment(deployment(provider("dev"), resource(LATER, Map.of("id", "newer"))));

    console()
        .post(CONSOLE + "/1/restore?current=" + reviewed)
        .then()
        .statusCode(409)
        .body(containsString("version 3 is the current state"));
    console().post(CONSOLE + "/1/restore").then().statusCode(400);
    assertTrue(AuditEvents.of(AuditAction.STATE_ROLLBACK).isEmpty());
  }

  // Journal entries of a cancelled or out-of-order update change state without a new version.
  @Test
  void aJournalEntryAfterTheReviewInvalidatesARestore() {
    importDeployment(deployment(provider("dev"), resource(KEPT, Map.of("id", "kept"))));
    importDeployment(deployment(provider("dev"), resource(LATER, Map.of("id", "later"))));
    TestDb.ActiveUpdate active = db.seedActiveUpdate(stackId, StackUpdate.Kind.UPDATE);
    appender.append(
        stackId,
        active.updateId(),
        active.leaseId(),
        List.of(entry(1, 0, 1, Map.of("operation", Map.of())), entry(3, 0, 2, Map.of())));
    String reviewed = reviewed(1);
    long journalSeq = journalSeq();
    appender.append(
        stackId,
        active.updateId(),
        active.leaseId(),
        List.of(entry(2, 1, 1, Map.of("state", resource(PET + "late", Map.of("id", "late"))))));
    assertEquals(journalSeq, journalSeq());
    assertTrue(canceller.forceCancelLock(stackId, active.leaseId()));

    console()
        .post(CONSOLE + "/1/restore?current=" + reviewed)
        .then()
        .statusCode(409)
        .body(containsString("the stack's state changed since the restore was reviewed"));
    assertTrue(AuditEvents.of(AuditAction.STATE_ROLLBACK).isEmpty());
  }

  // Versions are assigned before the lease, so a later version can end before an earlier one.
  @Test
  void theCurrentVersionIsTheUpdateThatEndedLast() {
    importDeployment(deployment(provider("dev"), resource(KEPT, Map.of("id", "kept"))));
    requiringNew()
        .run(
            () -> {
              StackState.<StackState>find("stackId", stackId).singleResult().journalSeq = 4;
              succeeded(2, 4, null);
              succeeded(3, 2, Map.of("restoredFrom", Map.of("version", 1)));
            });

    JsonPath history = console().get(CONSOLE).then().statusCode(200).extract().jsonPath();
    assertEquals(List.of(2, 3, 1), history.getList("versions.version"));
    assertNull(history.get("versions[1].restoredFrom"));
    assertEquals(
        "version 2 is already the current state",
        console().get(CONSOLE + "/2/restore-preview").then().extract().path("refusal"));
    JsonPath preview =
        console().get(CONSOLE + "/3/restore-preview").then().statusCode(200).extract().jsonPath();
    assertNull(preview.getString("refusal"));
    assertEquals(2, preview.getInt("currentVersion"));
  }

  @Test
  void anUpdateThatFailedBeforeWritingStateIsNotTheCurrentVersion() {
    importDeployment(deployment(provider("dev"), resource(KEPT, Map.of("id", "kept"))));
    importDeployment(deployment(provider("dev"), resource(LATER, Map.of("id", "later"))));
    requiringNew()
        .run(
            () -> {
              StackUpdate failed = new StackUpdate();
              failed.stackId = stackId;
              failed.kind = StackUpdate.Kind.UPDATE;
              failed.status = StackUpdate.Status.FAILED;
              failed.version = 3;
              failed.startedAt = Instant.now();
              failed.endedAt = Instant.now();
              failed.persist();
            });

    JsonPath preview =
        console().get(CONSOLE + "/2/restore-preview").then().statusCode(200).extract().jsonPath();
    assertEquals("version 2 is already the current state", preview.getString("refusal"));
    assertEquals(2, preview.getInt("currentVersion"));
    console()
        .post(CONSOLE + "/1/restore?current=" + preview.getString("currentState"))
        .then()
        .statusCode(200)
        .body("version", equalTo(4));
    assertEquals(
        2, AuditEvents.only(AuditAction.STATE_ROLLBACK).detail.path("fromVersion").asInt());
  }

  @Test
  void aVersionWrittenBeforeARenameIsNotRestored() {
    importDeployment(deployment(provider("dev"), resource(KEPT, Map.of("id", "kept"))));
    importDeployment(deployment(provider("dev"), resource(LATER, Map.of("id", "later"))));
    pulumi()
        .contentType("application/json")
        .body(Map.of("newName", "prod", "newProject", ""))
        .post(STACK + "rename")
        .then()
        .statusCode(200);

    String renamed = "/api/workspaces/" + ORG + "/app/prod/state-versions";
    assertEquals(
        "the stack was renamed after version 1, so its resource URNs name the old stack",
        console().get(renamed + "/1/restore-preview").then().extract().path("refusal"));
    String reviewed =
        console().get(renamed + "/1/restore-preview").then().extract().path("currentState");
    console().post(renamed + "/1/restore?current=" + reviewed).then().statusCode(422);
    assertTrue(AuditEvents.of(AuditAction.STATE_ROLLBACK).isEmpty());
  }

  // Historical reads replay snapshots that compaction prunes and imports add, so they wait for it.
  @Test
  void historicalReadsWaitForTheStackStateLock() throws Exception {
    importDeployment(deployment(provider("dev"), resource(KEPT, Map.of("id", "kept"))));
    importDeployment(deployment(provider("dev"), resource(LATER, Map.of("id", "later"))));

    Races.holdThenContend(
        em,
        () -> StackRowLocks.lockState(stackId),
        "%stack_state%for share%",
        () -> requiringNew().call(() -> rules.export(stackId, 1).orElseThrow()));
    Races.holdThenContend(
        em,
        () -> StackRowLocks.lockState(stackId),
        "%stack_state%for share%",
        () -> requiringNew().call(() -> rules.restorePreview(ref, 1)));
  }

  private void succeeded(int version, long endJournalSeq, Map<String, Object> metadata) {
    StackUpdate update = new StackUpdate();
    update.stackId = stackId;
    update.kind = StackUpdate.Kind.UPDATE;
    update.status = StackUpdate.Status.SUCCEEDED;
    update.version = version;
    update.startJournalSeq = 0L;
    update.endJournalSeq = endJournalSeq;
    update.metadata = metadata;
    update.startedAt = Instant.now();
    update.endedAt = Instant.now();
    update.persist();
  }

  private static JsonNode entry(long wireSeq, int kind, long operationId, Map<String, ?> payload) {
    ObjectNode node = JSON.valueToTree(payload);
    node.put("sequenceID", wireSeq).put("kind", kind).put("operationID", operationId);
    return node;
  }

  private long journalSeq() {
    return requiringNew()
        .call(() -> StackState.<StackState>find("stackId", stackId).singleResult().journalSeq);
  }

  private String reviewed(int version) {
    return console()
        .get(CONSOLE + "/" + version + "/restore-preview")
        .then()
        .statusCode(200)
        .extract()
        .path("currentState");
  }

  private String encrypt(String plaintext) {
    return pulumi()
        .contentType("application/json")
        .body(Map.of("plaintext", plaintext))
        .post(STACK + "encrypt")
        .then()
        .statusCode(200)
        .extract()
        .path("ciphertext");
  }

  private void importDeployment(Map<String, Object> deployment) {
    pulumi()
        .contentType("application/json")
        .body(Map.of("version", 3, "deployment", deployment))
        .post(STACK + "import")
        .then()
        .statusCode(200);
  }

  private static Map<String, Object> deployment(
      Map<String, Object> provider, Map<String, Object> resource) {
    return Map.of(
        "manifest",
        Map.of("time", "2026-01-01T00:00:00Z", "magic", "", "version", "v3.242.0"),
        "secrets_providers",
        provider,
        "resources",
        List.of(Map.of("urn", ROOT, "custom", false, "type", "pulumi:pulumi:Stack"), resource));
  }

  private static Map<String, Object> resource(String urn, Map<String, Object> outputs) {
    return Map.of(
        "urn",
        urn,
        "custom",
        true,
        "type",
        "random:index/randomPet:RandomPet",
        "parent",
        ROOT,
        "outputs",
        outputs);
  }

  private static Map<String, Object> secret(String ciphertext) {
    Map<String, Object> value =
        Map.of(SECRET_SIG, "1b47061264138c4ac30d75fd1eb44270", "ciphertext", ciphertext);
    return Map.of("password", value);
  }

  private static Map<String, Object> provider(String stack) {
    return Map.of(
        "type",
        "service",
        "state",
        Map.of("url", "https://statedb.test", "owner", ORG, "project", "app", "stack", stack));
  }

  private static Map<String, Object> passphrase() {
    return Map.of("type", "passphrase", "state", Map.of("salt", "v1:abc"));
  }

  private RequestSpecification console() {
    return given().cookie(COOKIE, cookie).when();
  }

  private static RequestSpecification pulumi() {
    return given().header("Authorization", "token " + TOKEN).when();
  }
}
