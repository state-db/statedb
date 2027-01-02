package app.statedb.app.tofu;

import static io.quarkus.narayana.jta.QuarkusTransaction.requiringNew;
import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.statedb.app.DatabaseTest;
import app.statedb.app.Races;
import app.statedb.persistence.auth.AuthenticatedPrincipal;
import app.statedb.persistence.authz.AuthorizationDecision;
import app.statedb.persistence.authz.Authorizer;
import app.statedb.persistence.authz.CedarResource;
import app.statedb.persistence.identity.OrgMember;
import app.statedb.persistence.tofu.TofuStateUpload;
import app.statedb.persistence.tofu.TofuStateUploads;
import app.statedb.persistence.tofu.TofuStateVersion;
import io.quarkus.arc.ClientProxy;
import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import io.restassured.path.json.JsonPath;
import io.restassured.response.Response;
import io.restassured.specification.RequestSpecification;
import jakarta.inject.Inject;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Replays the requests the cloud backend makes, in the CLI's order (go-tfe v1.101.0, v1.112.0). */
@QuarkusTest
class TofuCloudBackendContractTest extends DatabaseTest {

  private static final String ORG = "tf-org";
  private static final String TOKEN = "tf-token";
  private static final String API = "/tfe/api/v2/";
  private static final String LINEAGE = "6f1c2c1e-1d8a-4a3b-9f3e-0c7d1f2a3b4c";

  @Inject TofuStateUploads uploads;

  @Inject Authorizer authorizer;

  @BeforeEach
  void seed() {
    db.seedOwner(ORG, TOKEN);
  }

  @Test
  void discoveryAndPingAdvertiseTheApi() {
    given()
        .when()
        .get("/.well-known/terraform.json")
        .then()
        .statusCode(200)
        .body("'tfe.v2'", org.hamcrest.Matchers.equalTo(API));

    given().when().get(API + "ping").then().statusCode(204).header("TFP-API-Version", "2.6");
  }

  @Test
  void requestsWithoutAValidTokenAreUnauthorized() {
    given().when().get(API + "organizations/" + ORG + "/entitlement-set").then().statusCode(401);
    given()
        .header("Authorization", "Bearer wrong")
        .when()
        .get(API + "organizations/" + ORG + "/entitlement-set")
        .then()
        .statusCode(401);
  }

  @Test
  void entitlementsForceLocalExecution() {
    JsonPath body = json(api().get(API + "organizations/" + ORG + "/entitlement-set"), 200);
    assertFalse(body.getBoolean("data.attributes.operations"));
    assertTrue(body.getBoolean("data.attributes.state-storage"));

    api().get(API + "organizations/unknown-org/entitlement-set").then().statusCode(404);
  }

  @Test
  void initPlanApplyOutputCycle() {
    // init: the workspace does not exist yet, so the CLI creates it and pins its version.
    api().get(API + "organizations/" + ORG + "/workspaces/app").then().statusCode(404);
    JsonPath created =
        json(
            jsonApi()
                .body(
                    Map.of(
                        "data", Map.of("type", "workspaces", "attributes", Map.of("name", "app"))))
                .post(API + "organizations/" + ORG + "/workspaces"),
            201);
    String id = created.getString("data.id");
    assertTrue(id.startsWith("ws-"));
    assertEquals("local", created.getString("data.attributes.execution-mode"));
    assertEquals("latest", created.getString("data.attributes.terraform-version"));
    jsonApi()
        .body(
            Map.of(
                "data",
                Map.of("type", "workspaces", "attributes", Map.of("terraform-version", "1.9.0"))))
        .patch(API + "workspaces/" + id)
        .then()
        .statusCode(200);

    // plan: lock, read current state (none yet), unlock.
    api().post(API + "workspaces/" + id + "/actions/lock").then().statusCode(200);
    api().post(API + "workspaces/" + id + "/actions/lock").then().statusCode(409);
    api().get(API + "workspaces/" + id + "/current-state-version").then().statusCode(404);
    api().post(API + "workspaces/" + id + "/actions/unlock").then().statusCode(200);
    api().post(API + "workspaces/" + id + "/actions/unlock").then().statusCode(409);

    // apply: the CLI announces the version, then PUTs the raw and JSON state without its token.
    api().post(API + "workspaces/" + id + "/actions/lock").then().statusCode(200);
    byte[] state = state(1);
    JsonPath pending =
        json(
            jsonApi()
                .header("User-Agent", "OpenTofu/1.9.0")
                .header("Terraform-Version", "1.9.0")
                .body(stateVersion(1, null))
                .post(API + "workspaces/" + id + "/state-versions"),
            201);
    assertEquals("pending", pending.getString("data.attributes.status"));
    String stateUrl = pending.getString("data.attributes.hosted-state-upload-url");
    String jsonUrl = pending.getString("data.attributes.hosted-json-state-upload-url");
    assertTrue(stateUrl.startsWith("http://localhost:"), stateUrl);
    given().body(state).put(path(stateUrl)).then().statusCode(200);
    given().body("{}").put(path(jsonUrl)).then().statusCode(200);
    // A retried PUT of the same upload is accepted without writing a second version.
    given().body(state).put(path(stateUrl)).then().statusCode(200);
    JsonPath uploaded =
        json(api().get(API + "state-versions/" + pending.getString("data.id")), 200);
    assertEquals("finalized", uploaded.getString("data.attributes.status"));
    api().post(API + "workspaces/" + id + "/actions/unlock").then().statusCode(200);

    // A later run reads the state back byte for byte.
    JsonPath current = json(api().get(API + "workspaces/" + id + "/current-state-version"), 200);
    assertEquals(uploaded.getString("data.id"), current.getString("data.id"));
    assertEquals(1, current.getInt("data.attributes.serial"));
    byte[] downloaded =
        api()
            .get(current.getString("data.attributes.hosted-state-download-url"))
            .then()
            .statusCode(200)
            .extract()
            .asByteArray();
    assertArrayEquals(state, downloaded);

    // output: sensitive values are fetched one by one.
    JsonPath outputs =
        json(api().get(API + "workspaces/" + id + "/current-state-version-outputs"), 200);
    assertEquals(List.of("endpoint", "password"), outputs.getList("data.attributes.name"));
    assertEquals("https://example.test", outputs.getString("data[0].attributes.value"));
    assertEquals("string", outputs.getString("data[0].attributes.detailed-type"));
    assertNull(outputs.get("data[1].attributes.value"));
    JsonPath secret =
        json(api().get(API + "state-version-outputs/" + outputs.getString("data[1].id")), 200);
    assertEquals("hunter2", secret.getString("data.attributes.value"));

    JsonPath workspace = json(api().get(API + "organizations/" + ORG + "/workspaces/app"), 200);
    assertEquals(1, workspace.getInt("data.attributes.resource-count"));
    assertFalse(workspace.getBoolean("data.attributes.locked"));

    Object[] update =
        (Object[])
            em.createNativeQuery(
                    "SELECT u.kind, u.status, u.runtime FROM stack_updates u"
                        + " JOIN tofu_state_versions v ON v.update_id = u.id")
                .getSingleResult();
    assertEquals("update", update[0]);
    assertEquals("succeeded", update[1]);
    assertEquals("opentofu 1.9.0", update[2]);
  }

  @Test
  void stateWritesRequireTheLockAndOrderedSerials() {
    String id = createWorkspace("ordered");
    jsonApi()
        .body(stateVersion(1, state(1)))
        .post(API + "workspaces/" + id + "/state-versions")
        .then()
        .statusCode(409);

    api().post(API + "workspaces/" + id + "/actions/lock").then().statusCode(200);
    jsonApi()
        .body(stateVersion(2, state(2)))
        .post(API + "workspaces/" + id + "/state-versions")
        .then()
        .statusCode(201);
    // An older serial is rejected unless forced.
    jsonApi()
        .body(stateVersion(1, state(1)))
        .post(API + "workspaces/" + id + "/state-versions")
        .then()
        .statusCode(409);
    Map<String, Object> forced = stateVersion(1, state(1));
    attributes(forced).put("force", true);
    jsonApi()
        .body(forced)
        .post(API + "workspaces/" + id + "/state-versions")
        .then()
        .statusCode(201);
    // The forced write is current although its serial is lower.
    assertEquals(
        1,
        json(api().get(API + "workspaces/" + id + "/current-state-version"), 200)
            .getInt("data.attributes.serial"));

    Map<String, Object> badMd5 = stateVersion(3, state(3));
    attributes(badMd5).put("md5", "0".repeat(32));
    jsonApi()
        .body(badMd5)
        .post(API + "workspaces/" + id + "/state-versions")
        .then()
        .statusCode(422);
  }

  @Test
  void forceUnlockReleasesTheCallersLock() {
    String id = createWorkspace("stuck");
    api().post(API + "workspaces/" + id + "/actions/lock").then().statusCode(200);
    api().post(API + "workspaces/" + id + "/actions/force-unlock").then().statusCode(200);
    api().post(API + "workspaces/" + id + "/actions/force-unlock").then().statusCode(409);
  }

  @Test
  void workspaceListAndProjects() {
    String projectId =
        json(
                jsonApi()
                    .body(
                        Map.of(
                            "data",
                            Map.of("type", "projects", "attributes", Map.of("name", "network"))))
                    .post(API + "organizations/" + ORG + "/projects"),
                201)
            .getString("data.id");
    jsonApi()
        .body(
            Map.of(
                "data",
                Map.of(
                    "type",
                    "workspaces",
                    "attributes",
                    Map.of("name", "vpc"),
                    "relationships",
                    Map.of(
                        "project", Map.of("data", Map.of("type", "projects", "id", projectId))))))
        .post(API + "organizations/" + ORG + "/workspaces")
        .then()
        .statusCode(201);
    createWorkspace("app-dev");
    createWorkspace("app-prod");

    JsonPath all = json(api().get(API + "organizations/" + ORG + "/workspaces"), 200);
    assertEquals(List.of("app-dev", "app-prod", "vpc"), all.getList("data.attributes.name"));
    assertEquals(1, all.getInt("meta.pagination.total-pages"));

    JsonPath prefixed =
        json(
            api()
                .queryParam("search[name]", "app-")
                .get(API + "organizations/" + ORG + "/workspaces"),
            200);
    assertEquals(List.of("app-dev", "app-prod"), prefixed.getList("data.attributes.name"));

    JsonPath inProject =
        json(
            api()
                .queryParam("filter[project][id]", projectId)
                .get(API + "organizations/" + ORG + "/workspaces"),
            200);
    assertEquals(List.of("vpc"), inProject.getList("data.attributes.name"));

    // Names are unique across projects, as the CLI addresses workspaces by name alone.
    jsonApi()
        .body(Map.of("data", Map.of("type", "workspaces", "attributes", Map.of("name", "vpc"))))
        .post(API + "organizations/" + ORG + "/workspaces")
        .then()
        .statusCode(422);
  }

  @Test
  void projectsAreManagedAndWorkspacesMoveBetweenThem() {
    String vpc = createWorkspace("vpc");
    String defaultId =
        json(api().get(API + "workspaces/" + vpc), 200)
            .getString("data.relationships.project.data.id");
    JsonPath defaultProject = json(api().get(API + "projects/" + defaultId), 200);
    assertEquals("default", defaultProject.getString("data.attributes.name"));
    assertFalse(defaultProject.getBoolean("data.attributes.permissions.can-destroy"));

    String network = createProject("network");
    jsonApi()
        .body(project("network"))
        .post(API + "organizations/" + ORG + "/projects")
        .then()
        .statusCode(422);
    JsonPath named =
        json(
            api()
                .queryParam("filter[names]", "NETWORK")
                .get(API + "organizations/" + ORG + "/projects"),
            200);
    assertEquals(List.of("network"), named.getList("data.attributes.name"));

    JsonPath moved = json(jsonApi().body(moveTo(network)).patch(API + "workspaces/" + vpc), 200);
    assertEquals(network, moved.getString("data.relationships.project.data.id"));
    assertEquals(
        vpc,
        json(api().get(API + "organizations/" + ORG + "/workspaces/vpc"), 200)
            .getString("data.id"));

    api().delete(API + "projects/" + network).then().statusCode(409);
    api().delete(API + "projects/" + defaultId).then().statusCode(409);

    JsonPath renamed =
        json(jsonApi().body(project("main")).patch(API + "projects/" + defaultId), 200);
    assertEquals("main", renamed.getString("data.attributes.name"));
    String app = createWorkspace("app");
    assertEquals(
        defaultId,
        json(api().get(API + "workspaces/" + app), 200)
            .getString("data.relationships.project.data.id"));

    jsonApi()
        .body(moveTo(defaultId))
        .patch(API + "organizations/" + ORG + "/workspaces/vpc")
        .then()
        .statusCode(200);
    api().delete(API + "projects/" + network).then().statusCode(204);
    api().get(API + "projects/" + network).then().statusCode(404);
  }

  @Test
  void aNewOrganizationListsItsDefaultProject() {
    JsonPath listed =
        json(
            api()
                .queryParam("filter[names]", "default")
                .get(API + "organizations/" + ORG + "/projects"),
            200);
    assertEquals(List.of("default"), listed.getList("data.attributes.name"));
    jsonApi()
        .body(project("default"))
        .post(API + "organizations/" + ORG + "/projects")
        .then()
        .statusCode(422);
  }

  @Test
  void anUnknownProjectListsNoWorkspaces() {
    createWorkspace("vpc");
    JsonPath listed =
        json(
            api()
                .queryParam("filter[project][id]", "prj-00000000-0000-0000-0000-000000000000")
                .get(API + "organizations/" + ORG + "/workspaces"),
            200);
    assertEquals(List.of(), listed.getList("data"));
  }

  @Test
  void viewersCannotManageProjectsOrMoveWorkspaces() {
    String vpc = createWorkspace("vpc");
    String network = createProject("network");
    db.seedMember(ORG, "tf-viewer", OrgMember.Role.viewer, "viewer-token");

    as("viewer-token")
        .contentType("application/vnd.api+json")
        .body(project("renamed"))
        .patch(API + "projects/" + network)
        .then()
        .statusCode(403);
    as("viewer-token").delete(API + "projects/" + network).then().statusCode(403);
    as("viewer-token")
        .contentType("application/vnd.api+json")
        .body(moveTo(network))
        .patch(API + "workspaces/" + vpc)
        .then()
        .statusCode(403);
  }

  @Test
  void safeDeleteRefusesWorkspacesWithResources() {
    String id = createWorkspace("busy");
    api().post(API + "workspaces/" + id + "/actions/lock").then().statusCode(200);
    jsonApi()
        .body(stateVersion(1, state(1)))
        .post(API + "workspaces/" + id + "/state-versions")
        .then()
        .statusCode(201);
    api().post(API + "workspaces/" + id + "/actions/unlock").then().statusCode(200);
    api().post(API + "workspaces/" + id + "/actions/safe-delete").then().statusCode(409);

    api().delete(API + "organizations/" + ORG + "/workspaces/busy").then().statusCode(204);
    api().get(API + "workspaces/" + id).then().statusCode(404);
  }

  @Test
  void uploadsRejectMalformedMetadata() {
    String id = createWorkspace("strict");
    api().post(API + "workspaces/" + id + "/actions/lock").then().statusCode(200);
    upload(id, stateVersion(1, state(1))).then().statusCode(201);

    Map<String, Object> noLineage = stateVersion(2, state(2));
    attributes(noLineage).remove("lineage");
    upload(id, noLineage).then().statusCode(422);

    Map<String, Object> wrongSerial = stateVersion(3, state(2));
    upload(id, wrongSerial).then().statusCode(422);

    Map<String, Object> negative = stateVersion(2, state(2));
    attributes(negative).put("serial", -1);
    upload(id, negative).then().statusCode(422);
  }

  @Test
  void uploadUrlsRequireTheirToken() {
    String id = createWorkspace("guarded");
    api().post(API + "workspaces/" + id + "/actions/lock").then().statusCode(200);
    String url =
        json(upload(id, stateVersion(1, null)), 201)
            .getString("data.attributes.hosted-state-upload-url");
    String forged = url.replaceAll("/[^/]+/state$", "/" + "x".repeat(32) + "/state");
    given().body(state(1)).put(path(forged)).then().statusCode(404);
    given().body(state(2)).put(path(url)).then().statusCode(422);
    given().body(state(1)).put(path(url)).then().statusCode(200);
  }

  @Test
  void unreadableStateCountsAsManagingResources() {
    String id = createWorkspace("encrypted");
    api().post(API + "workspaces/" + id + "/actions/lock").then().statusCode(200);
    byte[] encrypted =
        "{\"encrypted_data\":\"AAAA\",\"encryption_version\":\"v0\"}"
            .getBytes(StandardCharsets.UTF_8);
    Map<String, Object> body = stateVersion(1, encrypted);
    upload(id, body).then().statusCode(201);
    api().post(API + "workspaces/" + id + "/actions/unlock").then().statusCode(200);

    JsonPath workspace = json(api().get(API + "workspaces/" + id), 200);
    assertEquals(0, workspace.getInt("data.attributes.resource-count"));
    api().post(API + "workspaces/" + id + "/actions/safe-delete").then().statusCode(409);
    api()
        .post(API + "organizations/" + ORG + "/workspaces/encrypted/actions/safe-delete")
        .then()
        .statusCode(409);
    api().delete(API + "workspaces/" + id).then().statusCode(204);
    api().get(API + "workspaces/" + id).then().statusCode(404);
  }

  @Test
  void encryptedStateIsReadFromItsRedactedRenderings() {
    String id = createWorkspace("vault");
    api().post(API + "workspaces/" + id + "/actions/lock").then().statusCode(200);

    // Version 1: the JSON rendering arrives before the state.
    byte[] first = encrypted("AAAA");
    JsonPath pending = json(upload(id, announce(1, first)), 201);
    given()
        .body(jsonState("10.0.0.0/16"))
        .put(path(pending.getString("data.attributes.hosted-json-state-upload-url")))
        .then()
        .statusCode(200);
    given()
        .body(first)
        .put(path(pending.getString("data.attributes.hosted-state-upload-url")))
        .then()
        .statusCode(200);
    JsonPath workspace = json(api().get(API + "workspaces/" + id), 200);
    assertEquals(1, workspace.getInt("data.attributes.resource-count"));

    // Version 2: the JSON rendering arrives after the state; until then the count is unknown.
    byte[] second = encrypted("BBBB");
    pending = json(upload(id, announce(2, second)), 201);
    given()
        .body(second)
        .put(path(pending.getString("data.attributes.hosted-state-upload-url")))
        .then()
        .statusCode(200);
    assertNull(redactedCount(2));
    given()
        .body(jsonState("10.1.0.0/16"))
        .put(path(pending.getString("data.attributes.hosted-json-state-upload-url")))
        .then()
        .statusCode(200);
    assertEquals(1, redactedCount(2));
    api().post(API + "workspaces/" + id + "/actions/unlock").then().statusCode(200);

    // A replayed JSON PUT, even after unlock, cannot change the count.
    String jsonUrl = path(pending.getString("data.attributes.hosted-json-state-upload-url"));
    given().body("{\"format_version\":\"1.0\"}").put(jsonUrl).then().statusCode(200);
    given().body("{}").put(jsonUrl).then().statusCode(200);
    assertEquals(1, redactedCount(2));

    // The CLI still downloads its encrypted state unchanged.
    JsonPath current = json(api().get(API + "workspaces/" + id + "/current-state-version"), 200);
    byte[] downloaded =
        api()
            .get(current.getString("data.attributes.hosted-state-download-url"))
            .then()
            .statusCode(200)
            .extract()
            .asByteArray();
    assertArrayEquals(second, downloaded);

    // Outputs come from the redacted copy; sensitive values were never stored.
    JsonPath outputs =
        json(api().get(API + "workspaces/" + id + "/current-state-version-outputs"), 200);
    assertEquals(List.of("cidr", "password"), outputs.getList("data.attributes.name"));
    assertEquals("10.1.0.0/16", outputs.getString("data[0].attributes.value"));
    // No detailed-type sends the CLI to the state it can decrypt for output values.
    assertNull(outputs.get("data[0].attributes.detailed-type"));
    assertNull(outputs.get("data[1].attributes.detailed-type"));
    JsonPath secret =
        json(api().get(API + "state-version-outputs/" + outputs.getString("data[1].id")), 200);
    assertNull(secret.get("data.attributes.value"));
    String stored =
        (String)
            em.createNativeQuery(
                    "SELECT string_agg(redacted_state::text, '') FROM tofu_state_versions")
                .getSingleResult();
    assertTrue(stored.contains("10.1.0.0/16"), stored);
    assertFalse(stored.contains("hunter2"), stored);
    assertFalse(stored.contains("attr-secret"), stored);

    api().post(API + "workspaces/" + id + "/actions/safe-delete").then().statusCode(409);
  }

  @Test
  void readableStateKeepsNoRedactedCopy() {
    String id = createWorkspace("plain");
    api().post(API + "workspaces/" + id + "/actions/lock").then().statusCode(200);
    Map<String, Object> inline = stateVersion(1, state(1));
    attributes(inline).put("json-state", base64(jsonState("10.0.0.0/16")));
    upload(id, inline).then().statusCode(201);

    // Two-step, with both renderings arriving before the state.
    Map<String, Object> announced = announce(2, state(2));
    JsonPath pending = json(upload(id, announced), 201);
    given()
        .body(jsonState("10.0.0.0/16"))
        .put(path(pending.getString("data.attributes.hosted-json-state-upload-url")))
        .then()
        .statusCode(200);
    given()
        .body(state(2))
        .put(path(pending.getString("data.attributes.hosted-state-upload-url")))
        .then()
        .statusCode(200);
    assertEquals(
        0L,
        ((Number)
                em.createNativeQuery(
                        "SELECT (SELECT count(*) FROM tofu_state_versions"
                            + " WHERE redacted_state IS NOT NULL)"
                            + " + (SELECT count(*) FROM tofu_state_uploads"
                            + " WHERE redacted_state IS NOT NULL)")
                    .getSingleResult())
            .longValue());
  }

  @Test
  void aRetriedAnnouncementCompletesTheCurrentVersion() {
    String id = createWorkspace("retried");
    api().post(API + "workspaces/" + id + "/actions/lock").then().statusCode(200);
    byte[] state = encrypted("AAAA");
    JsonPath first = json(upload(id, announce(1, state)), 201);
    given()
        .body(state)
        .put(path(first.getString("data.attributes.hosted-state-upload-url")))
        .then()
        .statusCode(200);
    // The JSON PUT never arrived, so the CLI announces the same state again.
    JsonPath retry = json(upload(id, announce(1, state)), 201);
    assertEquals(first.getString("data.id"), retry.getString("data.id"));
    given()
        .body(jsonState("10.0.0.0/16"))
        .put(path(retry.getString("data.attributes.hosted-json-state-upload-url")))
        .then()
        .statusCode(200);
    given()
        .body(state)
        .put(path(retry.getString("data.attributes.hosted-state-upload-url")))
        .then()
        .statusCode(200);
    json(api().get(API + "state-versions/" + retry.getString("data.id")), 200);
    assertEquals(1, redactedCount(1));
    assertEquals(
        1L,
        ((Number)
                em.createNativeQuery("SELECT count(*) FROM tofu_state_versions").getSingleResult())
            .longValue());
  }

  @Test
  void concurrentStateAndJsonUploadsMergeWithoutLosingRedactedState() throws Exception {
    String id = createWorkspace("parallel");
    api().post(API + "workspaces/" + id + "/actions/lock").then().statusCode(200);

    // State holds the stack_state lock while PUT /json contends on it; after state commits,
    // PUT /json refreshes the upload row, sees finalizedAt, and attaches the redacted rendering.
    byte[] first = encrypted("AAAA");
    JsonPath pendingFirst = json(upload(id, announce(1, first)), 201);
    String firstStatePath = path(pendingFirst.getString("data.attributes.hosted-state-upload-url"));
    String firstJsonPath =
        path(pendingFirst.getString("data.attributes.hosted-json-state-upload-url"));
    UploadRef firstRef = parseUploadRef(firstStatePath);

    int lateJsonStatus =
        Races.holdThenContend(
            em,
            () ->
                assertTrue(
                    uploads.receiveState(firstRef.uploadId(), firstRef.token(), first).isPresent()),
            "%stack_state%",
            () -> given().body(jsonState("10.0.0.0/16")).put(firstJsonPath).statusCode());

    assertEquals(200, lateJsonStatus);
    assertEquals(1, redactedCount(1));
    assertEquals(
        1, json(api().get(API + "workspaces/" + id), 200).getInt("data.attributes.resource-count"));
    JsonPath firstOutputs =
        json(api().get(API + "workspaces/" + id + "/current-state-version-outputs"), 200);
    assertEquals(List.of("cidr", "password"), firstOutputs.getList("data.attributes.name"));
    assertEquals("10.0.0.0/16", firstOutputs.getString("data[0].attributes.value"));
    assertNull(firstOutputs.get("data[1].attributes.value"));
    String firstRedacted = redactedState(1);
    assertTrue(firstRedacted.contains("10.0.0.0/16"), firstRedacted);
    assertTrue(firstRedacted.contains("terraform_data"), firstRedacted);
    assertFalse(firstRedacted.contains("hunter2"), firstRedacted);
    assertFalse(firstRedacted.contains("attr-secret"), firstRedacted);

    // JSON holds the stack_state lock while PUT /state contends on it; after JSON commits,
    // PUT /state refreshes the upload row and writes the version with the merged redacted copy.
    byte[] second = encrypted("BBBB");
    JsonPath pendingSecond = json(upload(id, announce(2, second)), 201);
    String secondStatePath =
        path(pendingSecond.getString("data.attributes.hosted-state-upload-url"));
    UploadRef secondRef = parseUploadRef(secondStatePath);

    int lateStateStatus =
        Races.holdThenContend(
            em,
            () ->
                assertTrue(
                    uploads.receiveJsonState(
                        secondRef.uploadId(), secondRef.token(), jsonState("10.1.0.0/16"))),
            "%stack_state%",
            () -> given().body(second).put(secondStatePath).statusCode());

    assertEquals(200, lateStateStatus);
    assertEquals(1, redactedCount(2));
    assertEquals(
        1, json(api().get(API + "workspaces/" + id), 200).getInt("data.attributes.resource-count"));
    JsonPath secondOutputs =
        json(api().get(API + "workspaces/" + id + "/current-state-version-outputs"), 200);
    assertEquals(List.of("cidr", "password"), secondOutputs.getList("data.attributes.name"));
    assertEquals("10.1.0.0/16", secondOutputs.getString("data[0].attributes.value"));
    assertNull(secondOutputs.get("data[1].attributes.value"));
    String secondRedacted = redactedState(2);
    assertTrue(secondRedacted.contains("10.1.0.0/16"), secondRedacted);
    assertTrue(secondRedacted.contains("terraform_data"), secondRedacted);
    assertFalse(secondRedacted.contains("hunter2"), secondRedacted);
    assertFalse(secondRedacted.contains("attr-secret"), secondRedacted);

    JsonPath current = json(api().get(API + "workspaces/" + id + "/current-state-version"), 200);
    byte[] downloaded =
        api()
            .get(current.getString("data.attributes.hosted-state-download-url"))
            .then()
            .statusCode(200)
            .extract()
            .asByteArray();
    assertArrayEquals(second, downloaded);
    assertEquals(0L, TofuStateUpload.count("redactedState is not null"));
  }

  @Test
  void unlockingBetweenAnnounceAndUploadRejectsStaleStateWithConflict() {
    String id = createWorkspace("stale-upload");
    api().post(API + "workspaces/" + id + "/actions/lock").then().statusCode(200);
    JsonPath pending = json(upload(id, stateVersion(1, null)), 201);
    String stateUrl = path(pending.getString("data.attributes.hosted-state-upload-url"));

    api().post(API + "workspaces/" + id + "/actions/unlock").then().statusCode(200);
    assertEquals(
        "409", json(given().body(state(1)).put(stateUrl), 409).getString("errors[0].status"));

    // Another caller locking the workspace afterwards still leaves the original upload rejected.
    db.seedMember(ORG, "tf-member", OrgMember.Role.member, "member-token");
    as("member-token").post(API + "workspaces/" + id + "/actions/lock").then().statusCode(200);
    assertEquals(
        "409", json(given().body(state(1)).put(stateUrl), 409).getString("errors[0].status"));

    api().get(API + "workspaces/" + id + "/current-state-version").then().statusCode(404);
    assertEquals(0L, TofuStateVersion.count());
  }

  private Integer redactedCount(int serial) {
    return stateVersionBySerial(serial).resourceCount;
  }

  private String redactedState(int serial) {
    return stateVersionBySerial(serial).redactedState.toString();
  }

  private TofuStateVersion stateVersionBySerial(int serial) {
    return requiringNew()
        .call(
            () ->
                TofuStateVersion.<TofuStateVersion>find("serial", (long) serial)
                    .firstResultOptional()
                    .orElseThrow());
  }

  private record UploadRef(UUID uploadId, String token) {}

  private static UploadRef parseUploadRef(String uploadPath) {
    String[] parts = uploadPath.split("/");
    return new UploadRef(UUID.fromString(parts[3]), parts[4]);
  }

  private static byte[] encrypted(String data) {
    return ("{\"meta\":{},\"encrypted_data\":\"" + data + "\",\"encryption_version\":\"v0\"}")
        .getBytes(StandardCharsets.UTF_8);
  }

  /** An announcement of encrypted state, with the outputs rendering the CLI sends beside it. */
  private static Map<String, Object> announce(int serial, byte[] state) {
    Map<String, Object> body = stateVersion(serial, null);
    attributes(body).put("md5", md5(state));
    attributes(body)
        .put(
            "json-state-outputs",
            base64(
                """
                {"cidr": {"sensitive": false, "value": "ignored", "type": "string"},
                 "password": {"sensitive": true, "value": "hunter2", "type": "string"}}
                """
                    .getBytes(StandardCharsets.UTF_8)));
    return body;
  }

  private static byte[] jsonState(String cidr) {
    return ("""
    {
      "format_version": "1.0",
      "terraform_version": "1.9.0",
      "values": {
        "outputs": {
          "cidr": {"sensitive": false, "value": "%s", "type": "string"},
          "password": {"sensitive": true, "value": "hunter2", "type": "string"}
        },
        "root_module": {
          "resources": [{
            "address": "terraform_data.net",
            "mode": "managed",
            "type": "terraform_data",
            "name": "net",
            "provider_name": "terraform.io/builtin/terraform",
            "values": {"id": "n-1", "input": "attr-secret"},
            "sensitive_values": {"input": true}
          }]
        }
      }
    }
    """)
        .formatted(cidr)
        .getBytes(StandardCharsets.UTF_8);
  }

  private static String base64(byte[] bytes) {
    return Base64.getEncoder().encodeToString(bytes);
  }

  @Test
  void safeDeleteByNameRemovesAnEmptyWorkspace() {
    createWorkspace("empty");
    api()
        .post(API + "organizations/" + ORG + "/workspaces/empty/actions/safe-delete")
        .then()
        .statusCode(204);
    api().get(API + "organizations/" + ORG + "/workspaces/empty").then().statusCode(404);
  }

  @Test
  void breakingAnotherUsersLockRequiresUnlockPermission() {
    String id = createWorkspace("shared");
    db.seedMember(ORG, "tf-member", OrgMember.Role.member, "member-token");
    api().post(API + "workspaces/" + id + "/actions/lock").then().statusCode(200);

    // stack:Unlock is for platform administrators, so members and owners release only their own.
    as("member-token")
        .post(API + "workspaces/" + id + "/actions/force-unlock")
        .then()
        .statusCode(403);
    api().post(API + "workspaces/" + id + "/actions/force-unlock").then().statusCode(200);

    as("member-token").post(API + "workspaces/" + id + "/actions/lock").then().statusCode(200);
    api().post(API + "workspaces/" + id + "/actions/force-unlock").then().statusCode(403);
    as("member-token")
        .post(API + "workspaces/" + id + "/actions/force-unlock")
        .then()
        .statusCode(200);
  }

  @Test
  void permissionsReflectTheCallersRole() {
    String id = createWorkspace("perm");
    db.seedMember(ORG, "tf-viewer", OrgMember.Role.viewer, "viewer-token");
    JsonPath owner = json(api().get(API + "workspaces/" + id), 200);
    assertTrue(owner.getBoolean("data.attributes.permissions.can-update"));
    assertTrue(owner.getBoolean("data.attributes.permissions.can-force-delete"));
    assertFalse(owner.getBoolean("data.attributes.permissions.can-force-unlock"));

    JsonPath viewer = json(as("viewer-token").get(API + "workspaces/" + id), 200);
    assertTrue(viewer.getBoolean("data.attributes.permissions.can-read-state-versions"));
    assertFalse(viewer.getBoolean("data.attributes.permissions.can-update"));
    assertFalse(viewer.getBoolean("data.attributes.permissions.can-force-unlock"));
    assertFalse(viewer.getBoolean("data.attributes.permissions.can-force-delete"));
  }

  @Test
  void guestsSeeOnlyProjectsWithVisibleWorkspaces() {
    jsonApi()
        .body(Map.of("data", Map.of("type", "projects", "attributes", Map.of("name", "secret"))))
        .post(API + "organizations/" + ORG + "/projects")
        .then()
        .statusCode(201);
    db.seedMember(ORG, "tf-guest", OrgMember.Role.guest, "guest-token");

    JsonPath owner = json(api().get(API + "organizations/" + ORG + "/projects"), 200);
    assertTrue(owner.getList("data.attributes.name").contains("secret"));
    JsonPath guest = json(as("guest-token").get(API + "organizations/" + ORG + "/projects"), 200);
    assertFalse(guest.getList("data.attributes.name").contains("secret"));
  }

  @Test
  void workspaceSearchIgnoresCaseAndBlankProjectFilters() {
    createWorkspace("App-Dev");
    createWorkspace("other");
    JsonPath found =
        json(
            api()
                .queryParam("search[name]", "app-")
                .queryParam("filter[project][id]", "")
                .get(API + "organizations/" + ORG + "/workspaces"),
            200);
    assertEquals(List.of("App-Dev"), found.getList("data.attributes.name"));
  }

  @Test
  void pulumiRoutesDoNotSeeTerraformWorkspaces() {
    createWorkspace("hidden");
    given()
        .header("Authorization", "token " + TOKEN)
        .when()
        .get("/pulumi/api/stacks/" + ORG + "/default/hidden")
        .then()
        .statusCode(404);
    given()
        .header("Authorization", "token " + TOKEN)
        .when()
        .get("/pulumi/api/user/stacks")
        .then()
        .statusCode(200)
        .body("stacks", org.hamcrest.Matchers.empty());
  }

  /** The calls the tfe provider v0.84.0 (go-tfe v1.112.0) makes for its workspace resources. */
  @Test
  void tfeProviderWorkspaceAndOutputs() {
    String api = "/api/v2/";
    api().get(api + "ping").then().statusCode(204).header("TFP-API-Version", "2.6");
    given()
        .get(api + "organizations/" + ORG)
        .then()
        .statusCode(401)
        .body("errors[0].status", org.hamcrest.Matchers.equalTo("401"));
    jsonApi()
        .body(Map.of("data", Map.of("type", "organizations", "attributes", Map.of("name", "x"))))
        .post(api + "organizations")
        .then()
        .statusCode(422);

    // tfe_workspace sends its defaults on create and reads them back unchanged.
    Map<String, Object> defaults = new java.util.HashMap<>();
    defaults.put("name", "producer");
    defaults.put("allow-destroy-plan", true);
    defaults.put("auto-apply-run-trigger", false);
    defaults.put("file-triggers-enabled", true);
    defaults.put("queue-all-runs", true);
    defaults.put("speculative-enabled", true);
    defaults.put("structured-run-output-enabled", true);
    defaults.put("working-directory", "");
    defaults.put("setting-overwrites", Map.of("execution-mode", false, "agent-pool", false));
    String id =
        json(
                jsonApi()
                    .body(Map.of("data", Map.of("type", "workspaces", "attributes", defaults)))
                    .post(api + "organizations/" + ORG + "/workspaces"),
                201)
            .getString("data.id");
    JsonPath read =
        json(
            api().queryParam("include", "effective_tag_bindings").get(api + "workspaces/" + id),
            200);
    for (String name :
        List.of(
            "allow-destroy-plan",
            "file-triggers-enabled",
            "queue-all-runs",
            "speculative-enabled",
            "structured-run-output-enabled",
            "global-remote-state")) {
      assertTrue(read.getBoolean("data.attributes." + name), name);
    }
    assertEquals("", read.getString("data.attributes.working-directory"));
    assertEquals(
        "/console/" + ORG + "/-/workspaces/producer", read.getString("data.links.self-html"));

    JsonPath org = json(api().get(api + "organizations/" + ORG), 200);
    assertTrue(org.getString("data.attributes.external-id").startsWith("org-"));
    assertTrue(org.getString("data.relationships.default-project.data.id").startsWith("prj-"));
    // A guest who sees no workspace in the default project is not told its id.
    db.seedMember(ORG, "tf-guest", OrgMember.Role.guest, "guest-token");
    JsonPath hidden = json(as("guest-token").get(api + "organizations/" + ORG), 200);
    assertNull(hidden.get("data.relationships.default-project"));

    // Remote-run settings, legacy tags and renames are refused rather than dropped.
    for (Map<String, Object> data :
        List.<Map<String, Object>>of(
            Map.of("attributes", Map.of("execution-mode", "remote")),
            Map.of("attributes", Map.of("auto-apply", true)),
            Map.of("attributes", Map.of("vcs-repo", Map.of("identifier", "acme/infra"))),
            Map.of("attributes", Map.of("description", "network")),
            Map.of("attributes", Map.of("hyok-enabled", true)),
            Map.of("attributes", Map.of("name", "renamed")),
            Map.of(
                "relationships",
                Map.of("tags", Map.of("data", List.of(Map.of("type", "tags", "id", "prod"))))))) {
      Map<String, Object> body = new java.util.HashMap<>(data);
      body.put("type", "workspaces");
      Response refused = jsonApi().body(Map.of("data", body)).patch(api + "workspaces/" + id);
      String title = json(refused, 422).getString("errors[0].title");
      assertEquals("unsupported workspace setting", title, data::toString);
    }
    // The name the provider sends with every update is accepted unchanged.
    jsonApi()
        .body(
            Map.of(
                "data",
                Map.of(
                    "type",
                    "workspaces",
                    "attributes",
                    Map.of("name", "producer", "global-remote-state", true))))
        .patch(api + "workspaces/" + id)
        .then()
        .statusCode(200);
    for (String path :
        List.of(
            "workspaces/" + id + "/vars",
            "workspaces/" + id + "/relationships/tags",
            "organizations/" + ORG + "/agent-pools",
            "organizations/" + ORG + "/tasks",
            "runs/run-1",
            "teams/team-1")) {
      api().get(api + path).then().statusCode(422);
    }
    jsonApi().body("{}").post(api + "runs").then().statusCode(422);
    api()
        .queryParam("filter[tagged][0][key]", "env")
        .get(api + "organizations/" + ORG + "/workspaces")
        .then()
        .statusCode(422);
    jsonApi()
        .body(
            Map.of(
                "data",
                Map.of("type", "projects", "attributes", Map.of("name", "p", "description", "x"))))
        .post(api + "organizations/" + ORG + "/projects")
        .then()
        .statusCode(422);

    api().post(api + "workspaces/" + id + "/actions/lock").then().statusCode(200);
    JsonPath version = json(upload(id, stateVersion(1, state(1))), 201);
    api().post(api + "workspaces/" + id + "/actions/unlock").then().statusCode(200);

    // tfe_outputs reads the workspace with its outputs, then each sensitive value by id.
    JsonPath withOutputs =
        json(
            api()
                .queryParam("include", "outputs")
                .get(api + "organizations/" + ORG + "/workspaces/producer"),
            200);
    assertEquals(
        List.of("workspace-outputs", "workspace-outputs"),
        withOutputs.getList("data.relationships.outputs.data.type"));
    assertEquals(List.of("endpoint", "password"), withOutputs.getList("included.attributes.name"));
    assertEquals("https://example.test", withOutputs.getString("included[0].attributes.value"));
    assertEquals("string", withOutputs.getString("included[0].attributes.output-type"));
    assertTrue(withOutputs.getBoolean("included[1].attributes.sensitive"));
    Map<String, Object> masked = withOutputs.getMap("included[1].attributes");
    assertTrue(masked.containsKey("value") && masked.get("value") == null, masked::toString);
    String secretPath = api + "state-version-outputs/" + withOutputs.getString("included[1].id");
    assertEquals("hunter2", json(api().get(secretPath), 200).getString("data.attributes.value"));
    // Reading secrets is part of read access; a guest without a grant is not told it exists.
    db.seedMember(ORG, "tf-viewer", OrgMember.Role.viewer, "viewer-token");
    as("viewer-token").get(secretPath).then().statusCode(200);
    as("guest-token").get(secretPath).then().statusCode(404);

    JsonPath page =
        json(
            api()
                .queryParam("page[size]", 1)
                .queryParam("page[number]", 2)
                .get(api + "state-versions/" + version.getString("data.id") + "/outputs"),
            200);
    assertEquals(List.of("password"), page.getList("data.attributes.name"));
    assertTrue(page.getMap("data[0].attributes").containsKey("value"));
    assertNull(page.get("data[0].attributes.value"));
    assertEquals(2, page.getInt("meta.pagination.total-count"));
  }

  @Test
  void tfeOutputsReadsEncryptedWorkspaceAndEnforcesDecryptSecretsAccess() {
    String api = "/api/v2/";
    String id = createWorkspace("encrypted-producer");
    api().post(api + "workspaces/" + id + "/actions/lock").then().statusCode(200);
    byte[] ciphertext = encrypted("CCCC");
    JsonPath pending = json(upload(id, announce(1, ciphertext)), 201);
    given()
        .body(jsonState("10.0.0.0/16"))
        .put(path(pending.getString("data.attributes.hosted-json-state-upload-url")))
        .then()
        .statusCode(200);
    given()
        .body(ciphertext)
        .put(path(pending.getString("data.attributes.hosted-state-upload-url")))
        .then()
        .statusCode(200);
    api().post(api + "workspaces/" + id + "/actions/unlock").then().statusCode(200);

    // Authorized path: tfe_outputs loads redacted outputs, then reads each sensitive output by id.
    String workspacePath = api + "organizations/" + ORG + "/workspaces/encrypted-producer";
    JsonPath withOutputs = json(api().queryParam("include", "outputs").get(workspacePath), 200);
    assertEquals(
        List.of("workspace-outputs", "workspace-outputs"),
        withOutputs.getList("data.relationships.outputs.data.type"));
    assertEquals(List.of("cidr", "password"), withOutputs.getList("included.attributes.name"));
    assertEquals("10.0.0.0/16", withOutputs.getString("included[0].attributes.value"));
    assertFalse(withOutputs.getBoolean("included[0].attributes.sensitive"));
    assertEquals("string", withOutputs.getString("included[0].attributes.output-type"));
    assertTrue(withOutputs.getBoolean("included[1].attributes.sensitive"));
    Map<String, Object> masked = withOutputs.getMap("included[1].attributes");
    assertTrue(masked.containsKey("value") && masked.get("value") == null, masked::toString);

    String cidrPath = api + "state-version-outputs/" + withOutputs.getString("included[0].id");
    String secretPath = api + "state-version-outputs/" + withOutputs.getString("included[1].id");
    String downloadPath = api + "state-versions/" + pending.getString("data.id") + "/download";
    assertEquals("10.0.0.0/16", json(api().get(cidrPath), 200).getString("data.attributes.value"));
    JsonPath secret = json(api().get(secretPath), 200);
    assertEquals("password", secret.getString("data.attributes.name"));
    assertTrue(secret.getBoolean("data.attributes.sensitive"));
    Map<String, Object> secretAttrs = secret.getMap("data.attributes");
    assertTrue(
        secretAttrs.containsKey("value") && secretAttrs.get("value") == null,
        secretAttrs::toString);
    assertNull(secret.get("data.attributes.detailed-type"));

    // A caller who passes workspace visibility (stack:Read) can still read masked outputs from
    // ?include=outputs, while sensitive-output reads and raw state downloads require
    // stack:DecryptSecrets and return 403 when that action is denied.
    UUID viewerId = db.seedMember(ORG, "tf-viewer", OrgMember.Role.viewer, "viewer-token");
    Authorizer realAuthorizer = ClientProxy.unwrap(authorizer);
    QuarkusMock.installMockForType(
        new Authorizer() {
          @Override
          public AuthorizationDecision authorize(
              AuthenticatedPrincipal principal,
              OrgMember.Role role,
              String action,
              CedarResource resource) {
            if (viewerId.equals(principal.userId()) && "stack:DecryptSecrets".equals(action)) {
              return new AuthorizationDecision(false, Set.of());
            }
            return realAuthorizer.authorize(principal, role, action, resource);
          }
        },
        Authorizer.class);
    try {
      JsonPath viewerOutputs =
          json(as("viewer-token").queryParam("include", "outputs").get(workspacePath), 200);
      assertEquals("10.0.0.0/16", viewerOutputs.getString("included[0].attributes.value"));
      assertNull(viewerOutputs.get("included[1].attributes.value"));
      as("viewer-token").get(secretPath).then().statusCode(403);
      as("viewer-token").get(downloadPath).then().statusCode(403);
      api().get(secretPath).then().statusCode(200);
    } finally {
      QuarkusMock.installMockForType(realAuthorizer, Authorizer.class);
    }
  }

  private String createWorkspace(String name) {
    return json(
            jsonApi()
                .body(
                    Map.of(
                        "data", Map.of("type", "workspaces", "attributes", Map.of("name", name))))
                .post(API + "organizations/" + ORG + "/workspaces"),
            201)
        .getString("data.id");
  }

  private String createProject(String name) {
    Response created =
        jsonApi().body(project(name)).post(API + "organizations/" + ORG + "/projects");
    return json(created, 201).getString("data.id");
  }

  private static Map<String, Object> project(String name) {
    return Map.of("data", Map.of("type", "projects", "attributes", Map.of("name", name)));
  }

  private static Map<String, Object> moveTo(String projectId) {
    return Map.of(
        "data",
        Map.of(
            "type",
            "workspaces",
            "relationships",
            Map.of("project", Map.of("data", Map.of("type", "projects", "id", projectId)))));
  }

  private static Response upload(String workspaceId, Map<String, Object> body) {
    return jsonApi().body(body).post(API + "workspaces/" + workspaceId + "/state-versions");
  }

  private static RequestSpecification as(String token) {
    return given().header("Authorization", "Bearer " + token).when();
  }

  /** Upload URLs are absolute; RestAssured sends them to the test server by path. */
  private static String path(String url) {
    return java.net.URI.create(url).getRawPath();
  }

  private static RequestSpecification api() {
    return given().header("Authorization", "Bearer " + TOKEN).when();
  }

  private static RequestSpecification jsonApi() {
    return given()
        .header("Authorization", "Bearer " + TOKEN)
        .contentType("application/vnd.api+json")
        .when();
  }

  private static JsonPath json(Response response, int status) {
    response.then().statusCode(status);
    return JsonPath.from(response.asString());
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> attributes(Map<String, Object> body) {
    return (Map<String, Object>) ((Map<String, Object>) body.get("data")).get("attributes");
  }

  private static Map<String, Object> stateVersion(int serial, byte[] state) {
    Map<String, Object> attributes = new java.util.HashMap<>();
    attributes.put("serial", serial);
    attributes.put("lineage", LINEAGE);
    attributes.put("md5", md5(state == null ? state(serial) : state));
    if (state != null) {
      attributes.put("state", Base64.getEncoder().encodeToString(state));
    }
    return Map.of("data", Map.of("type", "state-versions", "attributes", attributes));
  }

  static byte[] state(int serial) {
    return ("""
    {
      "version": 4,
      "terraform_version": "1.9.0",
      "serial": %d,
      "lineage": "%s",
      "outputs": {
        "endpoint": {"value": "https://example.test", "type": "string"},
        "password": {"value": "hunter2", "type": "string", "sensitive": true}
      },
      "resources": [
        {
          "mode": "managed",
          "type": "random_pet",
          "name": "name",
          "provider": "provider[\\"registry.opentofu.org/hashicorp/random\\"]",
          "instances": [{"schema_version": 0, "attributes": {"id": "fond-cat"}}]
        }
      ],
      "check_results": null
    }
    """)
        .formatted(serial, LINEAGE)
        .getBytes(StandardCharsets.UTF_8);
  }

  private static String md5(byte[] bytes) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(bytes));
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }
}
