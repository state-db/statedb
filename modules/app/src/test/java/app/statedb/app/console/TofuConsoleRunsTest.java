package app.statedb.app.console;

import static app.statedb.app.console.LocalGlassTestSupport.COOKIE;
import static app.statedb.app.console.LocalGlassTestSupport.PASSWORD;
import static app.statedb.app.console.LocalGlassTestSupport.login;
import static io.quarkus.narayana.jta.QuarkusTransaction.requiringNew;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.statedb.app.DatabaseTest;
import app.statedb.app.TerraformStates;
import app.statedb.persistence.DatabaseClock;
import app.statedb.persistence.bootstrap.BootstrapProvisioner;
import app.statedb.persistence.identity.OrgMember;
import app.statedb.persistence.identity.Organization;
import app.statedb.persistence.identity.User;
import app.statedb.persistence.lock.StackLock;
import app.statedb.persistence.report.SecretSentinel;
import app.statedb.persistence.tofu.TofuIds;
import app.statedb.persistence.tofu.TofuPlanTest;
import app.statedb.persistence.tofu.TofuStateVersion;
import app.statedb.persistence.vcs.ReportDeliveryWorker;
import app.statedb.persistence.vcs.VcsConnection;
import app.statedb.testsupport.InMemoryVcs;
import io.quarkus.test.junit.QuarkusTest;
import io.restassured.path.json.JsonPath;
import io.restassured.specification.RequestSpecification;
import jakarta.inject.Inject;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The console's view of Terraform runs, which the CLIs record only as state versions. */
@QuarkusTest
class TofuConsoleRunsTest extends DatabaseTest {

  private static final String ORG = "tf-console";
  private static final String TOKEN = "tf-console-token";
  private static final String API = "/tfe/api/v2/";
  private static final String RUNS = "/api/pulumi/stacks/" + ORG + "/-/net/updates/";
  private static final String LINEAGE = "0b7a8c4e-2f1d-4e5a-9c3b-7d6e5f4a3b2c";
  private static final String COMMIT = "3333333333333333333333333333333333333333";

  @Inject InMemoryVcs vcs;
  @Inject ReportDeliveryWorker reports;

  private String cookie;

  @BeforeEach
  void seed() {
    db.seedOwner(ORG, TOKEN);
    cookie = login(PASSWORD).statusCode(200).extract().cookie(COOKIE);
    // Stack pages list only the workspaces of the viewer's organizations.
    requiringNew()
        .run(
            () -> {
              OrgMember member = new OrgMember();
              member.orgId = Organization.<Organization>find("name", ORG).singleResult().id;
              member.userId =
                  User.<User>find(
                          "iss = ?1 and sub = ?2",
                          BootstrapProvisioner.BOOTSTRAP_ISS,
                          BootstrapProvisioner.BOOTSTRAP_SUB)
                      .singleResult()
                      .id;
              member.role = OrgMember.Role.member;
              member.persistAndFlush();
            });
  }

  @Test
  void aRunShowsTheChangesBetweenItsStateAndThePreviousOne() throws Exception {
    String workspace = createWorkspace();
    write(workspace, state(1, "fond-cat", "old-key", "hunter1", false));
    // Fixed times stand in for a lock held across a run.
    UUID stackId = TofuIds.parseWorkspace(workspace).orElseThrow();
    Instant previous = Instant.parse("2026-01-01T00:00:00Z");
    Instant locked = previous.plus(Duration.ofHours(1));
    // Native SQL: created_at is not updatable through the entity.
    requiringNew()
        .run(
            () ->
                em.createNativeQuery(
                        "UPDATE tofu_state_versions SET created_at = ?1 WHERE stack_id = ?2")
                    .setParameter(1, previous)
                    .setParameter(2, stackId)
                    .executeUpdate());
    lock(workspace);
    requiringNew().run(() -> StackLock.update("lockedAt = ?1 where stackId = ?2", locked, stackId));
    // The lock and the write are stamped by Postgres, so the test reads the same clock.
    Instant beforeWrite = requiringNew().call(DatabaseClock::now);
    upload(workspace, state(2, "bold-dog", "new-key", "hunter2", true));
    Instant afterWrite = requiringNew().call(DatabaseClock::now);
    unlock(workspace);

    JsonPath first = run(1);
    assertEquals("tofu", first.getString("workspaceKind"));
    assertEquals("OpenTofu 1.9.0", first.getString("runtime"));
    assertEquals(List.of("create"), first.getList("changes.changed.op"));

    JsonPath second = run(2);
    assertEquals(List.of("update", "create"), second.getList("changes.changed.op"));
    assertEquals(
        "urn:tofu:net::random:random_pet::random_pet.name",
        second.getString("changes.changed[0].urn"));
    assertEquals(List.of("id", "key"), second.getList("changes.changed[0].properties.path"));
    assertEquals("fond-cat", second.getString("changes.changed[0].properties[0].oldValue"));
    assertEquals("bold-dog", second.getString("changes.changed[0].properties[0].newValue"));
    // A changed sensitive attribute is reported, masked on both sides.
    assertTrue(second.getBoolean("changes.changed[0].properties[1].secret"));
    assertEquals("[secret]", second.getString("changes.changed[0].properties[1].oldValue"));
    assertEquals("[secret]", second.getString("changes.changed[0].properties[1].newValue"));
    assertEquals("random_pet.extra", second.getString("changes.changed[1].name"));
    assertEquals("update", second.getString("changes.outputs.find { it.key == 'password' }.kind"));
    assertEquals("same", second.getString("changes.outputs.find { it.key == 'endpoint' }.kind"));
    assertEquals(
        locked,
        Instant.parse(second.getString("startedAt")),
        "a run spans from its lock to its state write");
    Instant ended = Instant.parse(second.getString("endedAt"));
    assertFalse(ended.isBefore(beforeWrite) || ended.isAfter(afterWrite), ended::toString);
    assertEquals(
        ended,
        requiringNew().call(() -> TofuStateVersion.currentHead(stackId).orElseThrow().createdAt()),
        "the run ends when its state version is written");

    String body = console().get(RUNS + "2").asString();
    assertFalse(body.contains("hunter"), body);
    assertFalse(body.contains("-key"), body);
  }

  @Test
  void aForcedWriteStartsWhereThePreviousWriteUnderItsLockEnded() throws Exception {
    String workspace = createWorkspace();
    UUID stackId = TofuIds.parseWorkspace(workspace).orElseThrow();
    lock(workspace);
    // The lock and the writes are stamped by Postgres, so the test reads the same clock.
    Instant locked =
        requiringNew()
            .call(() -> StackLock.<StackLock>find("stackId", stackId).firstResult().lockedAt);
    upload(workspace, state(1, "fond-cat", "old-key", "hunter1", false), false);
    Instant firstWritten =
        requiringNew().call(() -> TofuStateVersion.currentHead(stackId).orElseThrow().createdAt());
    upload(workspace, state(2, "bold-dog", "new-key", "hunter2", true), true);
    unlock(workspace);

    assertEquals(locked, Instant.parse(run(1).getString("startedAt")));
    assertEquals(
        firstWritten,
        Instant.parse(run(2).getString("startedAt")),
        "a forced write starts where the write before it under the lock ended");
  }

  @Test
  void aSensitiveChildOfAnAttributeThatChangesAsAWholeStaysMasked() throws Exception {
    String workspace = createWorkspace();
    write(workspace, nested(1, "old-nested-secret", "db.old"));
    write(workspace, nested(2, "new-nested-secret", "db.new"));

    String body = console().get(RUNS + "2").then().statusCode(200).extract().asString();
    assertFalse(body.contains("nested-secret"), body);
    JsonPath second = JsonPath.from(body);
    assertEquals("settings", second.getString("changes.changed[0].properties[0].path"));
    assertEquals("db.old", second.getString("changes.changed[0].properties[0].oldValue.host"));
    assertEquals("[secret]", second.getString("changes.changed[0].properties[0].oldValue.token"));
    assertEquals("db.new", second.getString("changes.changed[0].properties[0].newValue.host"));
    assertEquals("[secret]", second.getString("changes.changed[0].properties[0].newValue.token"));
  }

  @Test
  void aPlanFromCiShowsAsAPreviewAndReportsToItsPullRequest() {
    createWorkspace();
    vcs.reset();
    vcs.addPullRequest("repo-1", 7, COMMIT, true);
    requiringNew()
        .run(
            () -> {
              VcsConnection connection = new VcsConnection();
              connection.orgId = Organization.<Organization>find("name", ORG).singleResult().id;
              connection.kind = "memory";
              connection.host = "github.com";
              connection.persistAndFlush();
            });

    JsonPath uploaded = uploadPlan(TofuPlanTest.PLAN, 201);
    String id = uploaded.getString("data.id");
    assertEquals(
        "/console/" + ORG + "/-/workspaces/net/plans/" + id,
        uploaded.getString("data.links.console"));
    // CI retries the same upload.
    assertEquals(id, uploadPlan(TofuPlanTest.PLAN, 201).getString("data.id"));

    String body =
        console()
            .get(RUNS.replace("/updates/", "/previews/") + id)
            .then()
            .statusCode(200)
            .extract()
            .asString();
    JsonPath preview = JsonPath.from(body);
    assertEquals("preview", preview.getString("kind"));
    assertNull(preview.get("version"));
    assertEquals("tofu", preview.getString("workspaceKind"));
    assertEquals("OpenTofu 1.9.0", preview.getString("runtime"));
    assertEquals(
        List.of("replace", "update", "create", "delete"), preview.getList("changes.changed.op"));
    assertFalse(body.contains("plaintext"), body);

    assertEquals(1, reports.deliverOnce());
    String comment = vcs.comments().getFirst().body;
    assertTrue(comment.contains("OpenTofu `plan`"), comment);
    assertTrue(comment.contains("random_pet.name"), comment);
    assertFalse(comment.contains("plaintext"), comment);
    vcs.reset();
  }

  @Test
  void aMergePlanMustMatchTheReviewedPlanIncludingSensitiveValues() {
    createWorkspace();
    JsonPath reviewed = uploadPlan(TofuPlanTest.PLAN, 201);
    assertTrue(reviewed.getString("data.attributes.report").contains("OpenTofu `plan`"));
    assertFalse(reviewed.getString("data.attributes.report").contains("plaintext"));

    JsonPath same = verify(TofuPlanTest.PLAN, 201);
    assertTrue(same.getBoolean("data.attributes.matches"));
    assertEquals(
        "/console/" + ORG + "/-/workspaces/net/plans/" + reviewed.getString("data.id"),
        same.getString("data.links.reviewed"));

    // Only the sensitive password differs, and it is masked in both plans.
    JsonPath rotated =
        verify(TofuPlanTest.PLAN.replace("\"new-plaintext\"", "\"other-plaintext\""), 409);
    assertEquals(
        "the plan differs from the plan reviewed on pull request #7",
        rotated.getString("errors[0].detail"));
    assertFalse(rotated.getBoolean("data.attributes.matches"));

    api()
        .contentType("application/json")
        .body(TofuPlanTest.PLAN)
        .post(API + "organizations/" + ORG + "/workspaces/net/plans?verify=true&pull-request=8")
        .then()
        .statusCode(409);
    // No apply was made after the plan, so there is none to link.
    api()
        .post(
            API
                + "organizations/"
                + ORG
                + "/workspaces/net/plans/"
                + same.getString("data.id")
                + "/apply?prior-state-version=none")
        .then()
        .statusCode(409);
  }

  @Test
  void anUploadMustBeAPlan() {
    createWorkspace();
    uploadPlan("{\"version\": 4}", 422);
    api()
        .contentType("application/json")
        .body(TofuPlanTest.PLAN)
        .post(API + "organizations/" + ORG + "/workspaces/net/plans?commit=abc")
        .then()
        .statusCode(422);
  }

  @Test
  void theConsoleAddressesAWorkspaceByTheDashSegment() {
    createWorkspace();
    console()
        .get("/api/workspaces/" + ORG + "/-/net")
        .then()
        .statusCode(200)
        .body("kind", equalTo("tofu"))
        .body("project", equalTo("default"));
    console().get("/api/workspaces/" + ORG + "/default/net").then().statusCode(404);
  }

  @Test
  void theConsoleDeletesAnEmptyWorkspaceButNotOneWithState() throws Exception {
    String workspace = createWorkspace();
    String path = "/api/pulumi/stacks/" + ORG + "/-/net";
    write(workspace, state(1, "fond-cat", "old-key", "hunter1", false));
    console()
        .delete(path)
        .then()
        .statusCode(400)
        .body("message", equalTo("workspace is not empty"));
    console()
        .get("/api/workspaces/directory?org=" + ORG)
        .then()
        .statusCode(200)
        .body("projects[0].unknownCount", equalTo(0));

    String empty = "idle";
    api()
        .contentType("application/vnd.api+json")
        .body(Map.of("data", Map.of("type", "workspaces", "attributes", Map.of("name", empty))))
        .post(API + "organizations/" + ORG + "/workspaces")
        .then()
        .statusCode(201);
    console().delete("/api/pulumi/stacks/" + ORG + "/-/" + empty).then().statusCode(204);
    console().get("/api/workspaces/" + ORG + "/-/" + empty).then().statusCode(404);
  }

  @Test
  void aWorkspaceWithEncryptedStateHasNoResourceCountAndNothingToExport() throws Exception {
    String workspace = createWorkspace();
    lock(workspace);
    uploadEncrypted(workspace, 1);
    unlock(workspace);

    console()
        .get("/api/workspaces/" + ORG + "/-/net")
        .then()
        .statusCode(200)
        .body("resourceCount", nullValue())
        .body("stateExportable", equalTo(false));
    console()
        .get("/api/workspaces?org=" + ORG + "&kind=tofu")
        .then()
        .statusCode(200)
        .body("items[0].resourceCount", nullValue());
    console()
        .get("/api/workspaces/directory?org=" + ORG)
        .then()
        .statusCode(200)
        .body("projects[0].resourceCount", equalTo(0))
        .body("projects[0].unknownCount", equalTo(1));
    console().delete("/api/pulumi/stacks/" + ORG + "/-/net").then().statusCode(400);
    console().get("/api/workspaces/" + ORG + "/-/net/export").then().statusCode(404);
  }

  @Test
  void aWorkspaceWithOnlyPlansHasNoStateToExport() {
    createWorkspace();
    uploadPlan(TofuPlanTest.PLAN, 201);

    console()
        .get("/api/workspaces/" + ORG + "/-/net")
        .then()
        .statusCode(200)
        .body("resourceCount", equalTo(0))
        .body("stateExportable", equalTo(false));
    console().get("/api/workspaces/" + ORG + "/-/net/export").then().statusCode(404);
  }

  @Test
  void aWorkspaceWithReadableStateCanExportIt() throws Exception {
    String workspace = createWorkspace();
    write(workspace, state(1, "fond-cat", "old-key", "hunter1", false));

    console()
        .get("/api/workspaces/" + ORG + "/-/net")
        .then()
        .statusCode(200)
        .body("stateExportable", equalTo(true));
  }

  @Test
  void theConsoleDownloadsRedactedState() throws Exception {
    String workspace = createWorkspace();
    write(workspace, state(1, "fond-cat", "old-key", "hunter1", false));

    String body =
        console()
            .get("/api/workspaces/" + ORG + "/-/net/export")
            .then()
            .statusCode(200)
            .extract()
            .asString();
    JsonPath export = JsonPath.from(body);
    assertEquals(1, export.getInt("version"));
    assertEquals(
        "fond-cat", export.getString("deployment.resources[0].instances[0].attributes.id"));
    assertEquals(
        SecretSentinel.SECRET,
        export.getString("deployment.outputs.password.value." + SecretSentinel.SIG_KEY));
    assertFalse(body.contains("hunter"), body);
    assertFalse(body.contains("old-key"), body);
  }

  @Test
  void aRecordedApplyLinksTheWorkspaceToItsRepositoryButAPlanDoesNot() throws Exception {
    String workspace = createWorkspace();
    String plan = uploadPlan(TofuPlanTest.PLAN, 201).getString("data.id");
    assertNull(tag("vcs:repo"), "a plan must not place the workspace in the tree");

    write(workspace, state(1, "fond-cat", "old-key", "hunter1", false));
    api().post(applyPath(plan) + "&repository=not-a-repo").then().statusCode(422);
    api().post(applyPath(plan) + "&repository=Acme/infra&root=cloud/net/").then().statusCode(201);

    assertEquals("github.com", tag("vcs:kind"));
    assertEquals("Acme", tag("vcs:owner"));
    assertEquals("infra", tag("vcs:repo"));
    assertEquals("cloud/net", tag("vcs:root"));
  }

  @Test
  void theConsoleSetsAndClearsAWorkspacesRepository() {
    createWorkspace();
    console()
        .get("/api/workspaces/" + ORG + "/-/net")
        .then()
        .statusCode(200)
        .body("canRename", equalTo(true));
    putRepository(Map.of("repository", "acme/infra", "directory", "network"), 204);
    assertEquals("infra", tag("vcs:repo"));
    assertEquals("network", tag("vcs:root"));

    putRepository(Map.of("repository", "acme/infra", "directory", ""), 204);
    assertEquals("infra", tag("vcs:repo"));
    assertNull(tag("vcs:root"));

    putRepository(Map.of("repository", "not a repo"), 400);
    putRepository(Map.of("repository", ""), 204);
    assertNull(tag("vcs:owner"));
    assertNull(tag("vcs:kind"));

    db.seedStack(ORG, "app", "dev");
    console()
        .contentType("application/json")
        .body(Map.of("repository", "acme/infra"))
        .put("/api/workspaces/" + ORG + "/app/dev/repository")
        .then()
        .statusCode(400);
  }

  @Test
  void theConsoleManagesTerraformProjectsAndMovesWorkspacesBetweenThem() {
    createWorkspace();
    String projects = "/api/orgs/" + ORG + "/terraform-projects";
    console()
        .contentType("application/json")
        .body(Map.of("name", "platform"))
        .post(projects)
        .then()
        .statusCode(201)
        .body("name", equalTo("platform"))
        .body("isDefault", equalTo(false));
    console()
        .contentType("application/json")
        .body(Map.of("name", "platform"))
        .post(projects)
        .then()
        .statusCode(409);
    console()
        .contentType("application/json")
        .body(Map.of("name", "bad name!"))
        .post(projects)
        .then()
        .statusCode(400);

    JsonPath listed =
        JsonPath.from(console().get(projects).then().statusCode(200).extract().asString());
    assertEquals(List.of("default", "platform"), listed.getList("name"));
    assertEquals(1, listed.getInt("find { it.name == 'default' }.workspaces"));
    assertTrue(listed.getBoolean("find { it.name == 'default' }.isDefault"));

    console()
        .contentType("application/json")
        .body(Map.of("project", "platform"))
        .put("/api/workspaces/" + ORG + "/-/net/project")
        .then()
        .statusCode(204);
    console()
        .get("/api/workspaces/" + ORG + "/-/net")
        .then()
        .statusCode(200)
        .body("project", equalTo("platform"));
    console()
        .contentType("application/json")
        .body(Map.of("project", "missing"))
        .put("/api/workspaces/" + ORG + "/-/net/project")
        .then()
        .statusCode(400);

    console().delete(projects + "/platform").then().statusCode(409);
    console().delete(projects + "/default").then().statusCode(409);
    console()
        .contentType("application/json")
        .body(Map.of("name", "shared"))
        .patch(projects + "/platform")
        .then()
        .statusCode(200)
        .body("name", equalTo("shared"));
    console()
        .get("/api/workspaces/" + ORG + "/-/net")
        .then()
        .statusCode(200)
        .body("project", equalTo("shared"));

    console()
        .contentType("application/json")
        .body(Map.of("project", "default"))
        .put("/api/workspaces/" + ORG + "/-/net/project")
        .then()
        .statusCode(204);
    console().delete(projects + "/shared").then().statusCode(204);
    console().delete(projects + "/shared").then().statusCode(404);
  }

  private void putRepository(Map<String, String> body, int status) {
    console()
        .contentType("application/json")
        .body(body)
        .put("/api/workspaces/" + ORG + "/-/net/repository")
        .then()
        .statusCode(status);
  }

  private String tag(String key) {
    return console()
        .get("/api/workspaces/" + ORG + "/-/net")
        .then()
        .statusCode(200)
        .extract()
        .path("tags['" + key + "']");
  }

  private static String applyPath(String plan) {
    return API
        + "organizations/"
        + ORG
        + "/workspaces/net/plans/"
        + plan
        + "/apply?pull-request=7&prior-state-version=none";
  }

  @Test
  void loginReadsTheTokensUser() {
    JsonPath account =
        JsonPath.from(
            given()
                .header("Authorization", "Bearer " + TOKEN)
                .get(API + "account/details")
                .then()
                .statusCode(200)
                .extract()
                .asString());
    assertEquals("users", account.getString("data.type"));
    assertFalse(account.getString("data.attributes.username").isBlank());
    assertTrue(account.getBoolean("data.attributes.is-service-account"));

    given()
        .header("Authorization", "Bearer wrong")
        .get(API + "account/details")
        .then()
        .statusCode(401);
  }

  private static JsonPath verify(String plan, int status) {
    return JsonPath.from(
        api()
            .contentType("application/json")
            .body(plan)
            .post(
                API
                    + "organizations/"
                    + ORG
                    + "/workspaces/net/plans?cli=opentofu&verify=true&pull-request=7"
                    + "&repository=acme/infra&commit="
                    + "4".repeat(40))
            .then()
            .statusCode(status)
            .extract()
            .asString());
  }

  private static JsonPath uploadPlan(String plan, int status) {
    return JsonPath.from(
        api()
            .contentType("application/json")
            .body(plan)
            .post(
                API
                    + "organizations/"
                    + ORG
                    + "/workspaces/net/plans?cli=opentofu&pull-request=7"
                    + "&repository=acme/infra&commit="
                    + COMMIT)
            .then()
            .statusCode(status)
            .extract()
            .asString());
  }

  private JsonPath run(int version) {
    return JsonPath.from(console().get(RUNS + version).then().statusCode(200).extract().asString());
  }

  private RequestSpecification console() {
    return given().cookie(COOKIE, cookie).when();
  }

  private static String createWorkspace() {
    return JsonPath.from(
            api()
                .contentType("application/vnd.api+json")
                .body(
                    Map.of(
                        "data", Map.of("type", "workspaces", "attributes", Map.of("name", "net"))))
                .post(API + "organizations/" + ORG + "/workspaces")
                .then()
                .statusCode(201)
                .extract()
                .asString())
        .getString("data.id");
  }

  private static void write(String workspace, byte[] state) throws Exception {
    lock(workspace);
    upload(workspace, state);
    unlock(workspace);
  }

  private static void lock(String workspace) {
    api().post(API + "workspaces/" + workspace + "/actions/lock").then().statusCode(200);
  }

  private static void unlock(String workspace) {
    api().post(API + "workspaces/" + workspace + "/actions/unlock").then().statusCode(200);
  }

  private static void upload(String workspace, byte[] state) throws Exception {
    upload(workspace, state, false);
  }

  private static void upload(String workspace, byte[] state, boolean force) throws Exception {
    JsonPath parsed = JsonPath.from(new String(state, StandardCharsets.UTF_8));
    api()
        .contentType("application/vnd.api+json")
        .header("User-Agent", "OpenTofu/1.9.0")
        .header("Terraform-Version", "1.9.0")
        .body(
            TerraformStates.stateVersion(state, parsed.getInt("serial"), LINEAGE, force, Map.of()))
        .post(API + "workspaces/" + workspace + "/state-versions")
        .then()
        .statusCode(201);
  }

  private static void uploadEncrypted(String workspace, int serial) throws Exception {
    byte[] state =
        "{\"meta\":{},\"encrypted_data\":\"AAAA\",\"encryption_version\":\"v0\"}"
            .getBytes(StandardCharsets.UTF_8);
    api()
        .contentType("application/vnd.api+json")
        .header("User-Agent", "OpenTofu/1.9.0")
        .header("Terraform-Version", "1.9.0")
        .body(TerraformStates.stateVersion(state, serial, LINEAGE, false, Map.of()))
        .post(API + "workspaces/" + workspace + "/state-versions")
        .then()
        .statusCode(201);
  }

  private static RequestSpecification api() {
    return given().header("Authorization", "Bearer " + TOKEN);
  }

  private static byte[] state(int serial, String pet, String key, String password, boolean extra) {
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
      "outputs": {
        "endpoint": {"value": "https://example.test", "type": "string"},
        "password": {"value": "%s", "type": "string", "sensitive": true}
      },
      "resources": [
        {
          "mode": "managed", "type": "random_pet", "name": "name",
          "provider": "provider[\\"registry.opentofu.org/hashicorp/random\\"]",
          "instances": [{
            "schema_version": 0,
            "attributes": {"id": "%s", "key": "%s"},
            "sensitive_attributes": [[{"type": "get_attr", "value": "key"}]]
          }]
        }%s
      ]
    }
    """)
        .formatted(serial, LINEAGE, password, pet, key, extraResource)
        .getBytes(StandardCharsets.UTF_8);
  }

  // One resource whose attribute holds a sensitive token inside an object.
  private static byte[] nested(int serial, String token, String host) {
    return ("""
        {
          "version": 4, "terraform_version": "1.9.0", "serial": %d, "lineage": "%s",
          "outputs": {},
          "resources": [{
            "mode": "managed", "type": "app_config", "name": "main",
            "provider": "provider[\\"registry.opentofu.org/acme/app\\"]",
            "instances": [{
              "schema_version": 0,
              "attributes": {"id": "main", "settings": {"host": "%s", "token": "%s"}},
              "sensitive_attributes": [[
                {"type": "get_attr", "value": "settings"},
                {"type": "get_attr", "value": "token"}
              ]]
            }]
          }]
        }
        """)
        .formatted(serial, LINEAGE, host, token)
        .getBytes(StandardCharsets.UTF_8);
  }
}
