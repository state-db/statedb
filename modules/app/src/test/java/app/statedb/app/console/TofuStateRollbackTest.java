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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.statedb.app.DatabaseTest;
import app.statedb.app.TerraformStates;
import app.statedb.app.TestDb;
import app.statedb.app.audit.AccessRows;
import app.statedb.app.audit.AuditEvents;
import app.statedb.persistence.audit.AuditAction;
import app.statedb.persistence.audit.AuditEvent;
import app.statedb.persistence.audit.DataAccess;
import app.statedb.persistence.audit.DataAccessAction;
import app.statedb.persistence.auth.ApiToken.AccessProfile;
import app.statedb.persistence.auth.StackScope;
import app.statedb.persistence.identity.OrgMember;
import app.statedb.persistence.identity.ServiceAccountCreator;
import app.statedb.persistence.stack.StateRollbackException;
import app.statedb.persistence.tofu.TofuIds;
import app.statedb.persistence.tofu.TofuStateWriter;
import io.quarkus.test.junit.QuarkusTest;
import io.restassured.path.json.JsonPath;
import io.restassured.specification.RequestSpecification;
import jakarta.inject.Inject;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Restoring an earlier Terraform state version through the rollback route and the console. */
@QuarkusTest
class TofuStateRollbackTest extends DatabaseTest {

  private static final String ORG = "tf-rollback";
  private static final String OWNER = "tf-rollback-owner";
  private static final String MEMBER = "tf-rollback-member";
  private static final String TFE = "/tfe/api/v2/";
  private static final String CONSOLE = "/api/workspaces/" + ORG + "/-/net/state-versions";
  private static final String LINEAGE = "5f0c1d2e-3a4b-4c5d-8e9f-0a1b2c3d4e5f";

  @Inject ServiceAccountCreator creator;
  @Inject TofuStateWriter writer;

  private UUID orgId;
  private UUID ownerId;
  private String workspace;
  private String cookie;

  @BeforeEach
  void seed() {
    TestDb.SeededOwner owner = db.seedOwner(ORG, OWNER);
    orgId = owner.orgId();
    ownerId = owner.userId();
    db.seedMember(ORG, "tf-rollback-dev", OrgMember.Role.member, MEMBER);
    workspace = createWorkspace("net");
    cookie = login(PASSWORD).statusCode(200).extract().cookie(COOKIE);
  }

  @Test
  void aRollbackWritesTheOldStateWithTheNextSerialAndTheSameLineage() {
    write(state(1, LINEAGE, "fond-cat"), false);
    write(state(2, LINEAGE, "bold-dog"), false);
    String first = stateVersionIds().get(1);

    lock(OWNER);
    JsonPath restored = rollback(OWNER, first).then().statusCode(201).extract().jsonPath();
    assertEquals(3, restored.getInt("data.attributes.serial"));
    assertEquals(LINEAGE, restored.getString("data.attributes.lineage"));
    assertEquals(first, restored.getString("data.relationships.rollback-state-version.data.id"));
    unlock(OWNER);

    String current = currentStateVersion();
    byte[] state = download(current);
    JsonPath body = JsonPath.from(new String(state, StandardCharsets.UTF_8));
    assertEquals(3, body.getInt("serial"));
    assertEquals(LINEAGE, body.getString("lineage"));
    assertEquals("fond-cat", body.getString("resources[0].instances[0].attributes.id"));
    JsonPath version =
        tfe(OWNER).get(TFE + "state-versions/" + current).then().extract().jsonPath();
    assertEquals(TerraformStates.md5(state), version.getString("data.attributes.md5"));
    assertEquals(
        List.of(3, 2, 1),
        tfe(OWNER)
            .queryParam("filter[organization][name]", ORG)
            .queryParam("filter[workspace][name]", "net")
            .get(TFE + "state-versions")
            .then()
            .statusCode(200)
            .extract()
            .jsonPath()
            .getList("data.attributes.serial"));

    AuditEvent event = AuditEvents.only(AuditAction.STATE_ROLLBACK);
    assertEquals(2, event.detail.path("fromVersion").asInt());
    assertEquals(2, event.detail.path("fromSerial").asInt());
    assertEquals(1, event.detail.path("toVersion").asInt());
    assertEquals(1, event.detail.path("toSerial").asInt());
    assertEquals(3, event.detail.path("version").asInt());
    assertEquals(3, event.detail.path("serial").asInt());
  }

  @Test
  void aRollbackNeedsTheCallersLock() {
    write(state(1, LINEAGE, "fond-cat"), false);
    write(state(2, LINEAGE, "bold-dog"), false);
    String first = stateVersionIds().get(1);

    rollback(OWNER, first).then().statusCode(409);
    lock(MEMBER);
    rollback(OWNER, first).then().statusCode(409).body(containsString("locked by the caller"));
    console()
        .post(CONSOLE + "/1/restore?current=" + current(2))
        .then()
        .statusCode(409)
        .body(containsString("locked"));
    unlock(MEMBER);
    assertTrue(AuditEvents.of(AuditAction.STATE_ROLLBACK).isEmpty());

    // The console locks an unlocked workspace for the restore and leaves it unlocked.
    console()
        .post(CONSOLE + "/1/restore?current=" + current(2))
        .then()
        .statusCode(200)
        .body("version", equalTo(3));
    assertFalse(
        tfe(OWNER)
            .get(TFE + "workspaces/" + workspace)
            .then()
            .extract()
            .jsonPath()
            .getBoolean("data.attributes.locked"));
  }

  @Test
  void aRollbackAcrossLineagesOrOfUnreadableStateIsRefused() {
    write(state(1, LINEAGE, "fond-cat"), false);
    write(encrypted(2, LINEAGE), false);
    write(state(1, UUID.randomUUID().toString(), "new-pet"), true);
    List<String> ids = stateVersionIds();

    lock(OWNER);
    rollback(OWNER, ids.get(2))
        .then()
        .statusCode(422)
        .body(containsString("does not restore across lineages"));
    unlock(OWNER);

    write(state(1, LINEAGE, "fond-cat"), true);
    lock(OWNER);
    rollback(OWNER, stateVersionIds().get(2))
        .then()
        .statusCode(422)
        .body(containsString("cannot set its serial"));
    unlock(OWNER);
    assertEquals(
        "version 2 is encrypted or not readable, so state-db cannot set its serial;"
            + " restore it with a forced state-versions upload instead",
        console()
            .get(CONSOLE + "/2/restore-preview")
            .then()
            .statusCode(200)
            .extract()
            .path("refusal"));
    assertTrue(AuditEvents.of(AuditAction.STATE_ROLLBACK).isEmpty());
  }

  @Test
  void onlyCallersWithRollbackAndLockMayRestore() {
    write(state(1, LINEAGE, "fond-cat"), false);
    write(state(2, LINEAGE, "bold-dog"), false);
    String first = stateVersionIds().get(1);

    lock(MEMBER);
    rollback(MEMBER, first).then().statusCode(403);
    unlock(MEMBER);

    String deploy = token(AccessProfile.deploy, StackScope.Mode.all);
    String preview = token(AccessProfile.preview, StackScope.Mode.all);
    String elsewhere = token(AccessProfile.deploy, StackScope.Mode.only, "other");
    lock(deploy);
    rollback(deploy, first).then().statusCode(403);
    unlock(deploy);
    rollback(preview, first).then().statusCode(403);
    rollback(elsewhere, first).then().statusCode(404);
    tfe(elsewhere)
        .queryParam("filter[organization][name]", ORG)
        .queryParam("filter[workspace][name]", "net")
        .get(TFE + "state-versions")
        .then()
        .statusCode(404);
    assertTrue(AuditEvents.of(AuditAction.STATE_ROLLBACK).isEmpty());
  }

  @Test
  void theConsoleListsDownloadsAndPreviewsVersions() throws Exception {
    write(state(1, LINEAGE, "fond-cat"), false);
    write(state(2, LINEAGE, "bold-dog", true), false);

    JsonPath preview =
        console().get(CONSOLE + "/1/restore-preview").then().statusCode(200).extract().jsonPath();
    assertEquals(0, preview.getInt("added"));
    assertEquals(1, preview.getInt("removed"));
    assertEquals(1, preview.getInt("changed"));
    assertNull(preview.getString("refusal"));
    console().get(CONSOLE + "/9/restore-preview").then().statusCode(404);

    console().post(CONSOLE + "/1/restore?current=" + current(2)).then().statusCode(200);
    JsonPath history = console().get(CONSOLE).then().statusCode(200).extract().jsonPath();
    assertEquals(List.of(3, 2, 1), history.getList("versions.version"));
    assertEquals(List.of(3, 2, 1), history.getList("versions.serial"));
    assertEquals(List.of(1, 2, 1), history.getList("versions.resourceCount"));
    assertEquals(1, history.getInt("versions[0].restoredFrom"));
    assertTrue(history.getBoolean("canRestore"));
    assertEquals(3, history.getInt("total"));

    AccessRows.awaitFreshBucket(em);
    String download =
        console().get(CONSOLE + "/1/download").then().statusCode(200).extract().asString();
    assertTrue(download.contains("fond-cat"));
    DataAccess row = AccessRows.only(DataAccessAction.STATE_DOWNLOAD);
    assertEquals("console", row.detail.path("via").path(0).asText());
    assertEquals(1, row.detail.path("versions").path(0).asInt());
    assertEquals(1, row.detail.path("serials").path(0).asInt());
    console().get(CONSOLE + "/9/download").then().statusCode(404);
  }

  @Test
  void aConsoleRestoreRefusesALockItsCallerAlreadyHolds() {
    write(state(1, LINEAGE, "fond-cat"), false);
    write(state(2, LINEAGE, "bold-dog"), false);
    UUID first = TofuIds.parseStateVersion(stateVersionIds().get(1)).orElseThrow();
    UUID stackId = TofuIds.parseWorkspace(workspace).orElseThrow();

    // The caller's own lock may be an apply in progress, whose next write the restore would take.
    lock(OWNER);
    StateRollbackException busy =
        assertThrows(
            StateRollbackException.class,
            () -> writer.restoreTakingLock(stackId, ownerId, first, current(2)));
    assertEquals(StateRollbackException.Reason.BUSY, busy.reason());
    unlock(OWNER);
    assertEquals(2, stateVersionIds().size());
  }

  @Test
  void aReadableVersionIsNotRestoredOverEncryptedState() {
    write(state(1, LINEAGE, "fond-cat"), false);
    write(encrypted(2, LINEAGE), false);

    lock(OWNER);
    rollback(OWNER, stateVersionIds().get(1))
        .then()
        .statusCode(422)
        .body(containsString("the current state is encrypted"));
    unlock(OWNER);
    assertEquals(
        "the current state is encrypted or not readable, so restoring version 1 would store the"
            + " workspace unencrypted; a forced state-versions upload does that until the next"
            + " encrypted write",
        console()
            .get(CONSOLE + "/1/restore-preview")
            .then()
            .statusCode(200)
            .extract()
            .path("refusal"));
    assertTrue(AuditEvents.of(AuditAction.STATE_ROLLBACK).isEmpty());
    JsonPath history = console().get(CONSOLE).then().statusCode(200).extract().jsonPath();
    assertEquals(List.of(false, true), history.getList("versions.downloadable"));
    console().get(CONSOLE + "/2/download").then().statusCode(404);

    // An encrypted version over encrypted state is not a plaintext restore.
    write(encrypted(3, LINEAGE), false);
    assertEquals(
        "version 2 is encrypted or not readable, so state-db cannot set its serial;"
            + " restore it with a forced state-versions upload instead",
        console()
            .get(CONSOLE + "/2/restore-preview")
            .then()
            .statusCode(200)
            .extract()
            .path("refusal"));
  }

  @Test
  void encryptedStateWithAnOutputsCopyCanBeDownloaded() {
    write(state(1, LINEAGE, "fond-cat"), false);
    String outputs =
        """
        {"cidr": {"sensitive": false, "value": "10.0.0.0/16", "type": "string"}}
        """;
    write(
        encrypted(2, LINEAGE),
        false,
        Map.of(
            "json-state-outputs",
            Base64.getEncoder().encodeToString(outputs.getBytes(StandardCharsets.UTF_8))));

    JsonPath history = console().get(CONSOLE).then().statusCode(200).extract().jsonPath();
    assertEquals(List.of(true, true), history.getList("versions.downloadable"));
    console().get(CONSOLE + "/2/download").then().statusCode(200);
  }

  @Test
  void aConsoleRestoreConfirmedAgainstAnOlderStateIsRefused() {
    write(state(1, LINEAGE, "fond-cat"), false);
    write(state(2, LINEAGE, "bold-dog"), false);
    JsonPath preview =
        console().get(CONSOLE + "/1/restore-preview").then().statusCode(200).extract().jsonPath();
    assertEquals(2, preview.getInt("currentVersion"));
    assertEquals(current(2), preview.getString("currentState"));
    write(state(3, LINEAGE, "new-cat"), false);

    console()
        .post(CONSOLE + "/1/restore?current=" + current(2))
        .then()
        .statusCode(409)
        .body(containsString("version 3 is the current state"));
    console().post(CONSOLE + "/1/restore").then().statusCode(400);
    // A token names its workspace, so one reviewed on another workspace of that name is refused.
    console()
        .post(CONSOLE + "/1/restore?current=" + UUID.randomUUID() + ":3")
        .then()
        .statusCode(409)
        .body(containsString("changed since the restore was reviewed"));
    assertTrue(AuditEvents.of(AuditAction.STATE_ROLLBACK).isEmpty());
    console()
        .post(CONSOLE + "/1/restore?current=" + current(3))
        .then()
        .statusCode(200)
        .body("version", equalTo(4));
  }

  @Test
  void theStatusFilterListsPendingUploads() {
    write(state(1, LINEAGE, "fond-cat"), false);
    String finalized = stateVersionIds().get(0);

    lock(OWNER);
    String pending = announce(2, state(2, LINEAGE, "bold-dog"));

    JsonPath pendingOnly = list("pending");
    assertEquals(List.of(pending), pendingOnly.getList("data.id"));
    assertEquals(List.of("pending"), pendingOnly.getList("data.attributes.status"));
    assertEquals(List.of(finalized), list("finalized").getList("data.id"));
    JsonPath all = list(null);
    assertEquals(List.of(pending, finalized), all.getList("data.id"));
    assertEquals(2, all.getInt("meta.pagination.total-count"));
    assertTrue(list("discarded").getList("data").isEmpty());
    unlock(OWNER);
  }

  @Test
  void theListingPagesPendingUploadsBeforeStoredVersions() {
    write(state(1, LINEAGE, "fond-cat"), false);
    write(state(2, LINEAGE, "bold-dog"), false);
    List<String> stored = stateVersionIds();

    lock(OWNER);
    String pending = announce(3, state(3, LINEAGE, "new-cat"));
    JsonPath first = list(null, 1, 2);
    assertEquals(List.of(pending, stored.get(0)), first.getList("data.id"));
    assertEquals(3, first.getInt("meta.pagination.total-count"));
    assertEquals(List.of(stored.get(1)), list(null, 2, 2).getList("data.id"));
    JsonPath beyond = list(null, 3, 2);
    assertTrue(beyond.getList("data").isEmpty());
    assertEquals(3, beyond.getInt("meta.pagination.total-count"));
    assertEquals(List.of(stored.get(1)), list("finalized", 2, 1).getList("data.id"));
    unlock(OWNER);
  }

  private String current(int version) {
    return TofuIds.parseWorkspace(workspace).orElseThrow() + ":" + version;
  }

  private String announce(int serial, byte[] state) {
    return tfe(OWNER)
        .contentType("application/vnd.api+json")
        .body(
            Map.of(
                "data",
                Map.of(
                    "type",
                    "state-versions",
                    "attributes",
                    Map.of(
                        "serial", serial, "lineage", LINEAGE, "md5", TerraformStates.md5(state)))))
        .post(TFE + "workspaces/" + workspace + "/state-versions")
        .then()
        .statusCode(201)
        .extract()
        .path("data.id");
  }

  private static JsonPath list(String status) {
    return list(status, null, null);
  }

  private static JsonPath list(String status, Integer page, Integer size) {
    RequestSpecification request =
        tfe(OWNER)
            .queryParam("filter[organization][name]", ORG)
            .queryParam("filter[workspace][name]", "net");
    if (status != null) {
      request = request.queryParam("filter[status]", status);
    }
    if (page != null) {
      request = request.queryParam("page[number]", page).queryParam("page[size]", size);
    }
    return request.get(TFE + "state-versions").then().statusCode(200).extract().jsonPath();
  }

  private String token(AccessProfile profile, StackScope.Mode mode, String... patterns) {
    StackScope scope = StackScope.parse(mode, List.of(patterns));
    String name = "ci-" + profile + "-" + mode;
    return requiringNew()
        .call(() -> creator.create(orgId, name, 30, profile, scope, null).rawToken());
  }

  private io.restassured.response.Response rollback(String token, String source) {
    return tfe(token)
        .contentType("application/vnd.api+json")
        .body(
            Map.of(
                "data",
                Map.of(
                    "type",
                    "state-versions",
                    "relationships",
                    Map.of(
                        "rollback-state-version",
                        Map.of("data", Map.of("type", "state-versions", "id", source))))))
        .patch(TFE + "workspaces/" + workspace + "/state-versions");
  }

  private List<String> stateVersionIds() {
    return tfe(OWNER)
        .queryParam("filter[organization][name]", ORG)
        .queryParam("filter[workspace][name]", "net")
        .get(TFE + "state-versions")
        .then()
        .statusCode(200)
        .extract()
        .jsonPath()
        .getList("data.id");
  }

  private String currentStateVersion() {
    return tfe(OWNER)
        .get(TFE + "workspaces/" + workspace + "/current-state-version")
        .then()
        .statusCode(200)
        .extract()
        .path("data.id");
  }

  private static byte[] download(String stateVersion) {
    return tfe(OWNER)
        .get(TFE + "state-versions/" + stateVersion + "/download")
        .then()
        .statusCode(200)
        .extract()
        .asByteArray();
  }

  private void write(byte[] state, boolean force) {
    write(state, force, Map.of());
  }

  private void write(byte[] state, boolean force, Map<String, Object> extra) {
    lock(OWNER);
    JsonPath header = JsonPath.from(new String(state, StandardCharsets.UTF_8));
    tfe(OWNER)
        .contentType("application/vnd.api+json")
        .body(
            TerraformStates.stateVersion(
                state, header.getInt("serial"), header.getString("lineage"), force, extra))
        .post(TFE + "workspaces/" + workspace + "/state-versions")
        .then()
        .statusCode(201);
    unlock(OWNER);
  }

  private void lock(String token) {
    tfe(token).post(TFE + "workspaces/" + workspace + "/actions/lock").then().statusCode(200);
  }

  private void unlock(String token) {
    tfe(token).post(TFE + "workspaces/" + workspace + "/actions/unlock").then().statusCode(200);
  }

  private static String createWorkspace(String name) {
    return tfe(OWNER)
        .contentType("application/vnd.api+json")
        .body(Map.of("data", Map.of("type", "workspaces", "attributes", Map.of("name", name))))
        .post(TFE + "organizations/" + ORG + "/workspaces")
        .then()
        .statusCode(201)
        .extract()
        .path("data.id");
  }

  private RequestSpecification console() {
    return given().cookie(COOKIE, cookie).when();
  }

  private static RequestSpecification tfe(String token) {
    return given().header("Authorization", "Bearer " + token).when();
  }

  private static byte[] state(int serial, String lineage, String pet) {
    return state(serial, lineage, pet, false);
  }

  private static byte[] state(int serial, String lineage, String pet, boolean extra) {
    String extraResource =
        extra
            ? """
            ,{
              "mode": "managed", "type": "random_pet", "name": "extra",
              "provider": "provider[\\"registry.opentofu.org/hashicorp/random\\"]",
              "instances": [{"schema_version": 0, "attributes": {"id": "new-pet"}}]
            }\
            """
            : "";
    return ("""
    {
      "version": 4,
      "terraform_version": "1.9.0",
      "serial": %d,
      "lineage": "%s",
      "outputs": {},
      "resources": [
        {
          "mode": "managed", "type": "random_pet", "name": "name",
          "provider": "provider[\\"registry.opentofu.org/hashicorp/random\\"]",
          "instances": [{"schema_version": 0, "attributes": {"id": "%s"}}]
        }%s
      ]
    }
    """)
        .formatted(serial, lineage, pet, extraResource)
        .getBytes(StandardCharsets.UTF_8);
  }

  // OpenTofu's encrypted envelope: serial and lineage in the clear, the state itself unreadable.
  private static byte[] encrypted(int serial, String lineage) {
    return ("""
    {"serial": %d, "lineage": "%s", "encrypted_data": "AAAA", "encryption_version": "v0"}
    """)
        .formatted(serial, lineage)
        .getBytes(StandardCharsets.UTF_8);
  }
}
