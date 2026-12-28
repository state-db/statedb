package app.statedb.app.console;

import static app.statedb.app.console.LocalGlassTestSupport.COOKIE;
import static app.statedb.app.console.LocalGlassTestSupport.PASSWORD;
import static app.statedb.app.console.LocalGlassTestSupport.login;
import static io.quarkus.narayana.jta.QuarkusTransaction.requiringNew;
import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.statedb.app.DatabaseTest;
import app.statedb.persistence.bootstrap.BootstrapProvisioner;
import app.statedb.persistence.identity.OrgMember;
import app.statedb.persistence.identity.Organization;
import app.statedb.persistence.identity.User;
import app.statedb.persistence.tofu.TofuPlanTest;
import app.statedb.persistence.update.StackUpdate;
import io.quarkus.test.junit.QuarkusTest;
import io.restassured.path.json.JsonPath;
import io.restassured.specification.RequestSpecification;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Drift status from checks uploaded by CI, as the console lists and shows it. */
@QuarkusTest
class DriftConsoleTest extends DatabaseTest {

  private static final String ORG = "drift-console";
  private static final String TOKEN = "drift-console-token";
  private static final String API = "/tfe/api/v2/organizations/" + ORG + "/workspaces/";
  private static final String CLEAN =
      "{\"format_version\": \"1.2\", \"terraform_version\": \"1.9.0\"}";

  private String cookie;

  @BeforeEach
  void seed() {
    db.seedOwner(ORG, TOKEN);
    cookie = login(PASSWORD).statusCode(200).extract().cookie(COOKIE);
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
    createWorkspace("net");
    createWorkspace("edge");
  }

  @Test
  void aWorkspaceNeverCheckedIsUnknown() {
    JsonPath detail = detail("net");
    assertEquals("unknown", detail.getString("drift.status"));
    assertNull(detail.get("drift.checkedAt"));
    assertEquals(0, drifted().size());
  }

  @Test
  void aCheckThatFindsDriftListsTheDriftedResourcesAndOutputs() {
    JsonPath check = upload("net", TofuPlanTest.REFRESH_ONLY_PLAN, "run-1");
    assertTrue(check.getBoolean("data.attributes.drifted"));
    assertEquals(2, check.getInt("data.attributes.drifted-resources"));
    assertEquals(1, check.getInt("data.attributes.drifted-outputs"));
    String report = check.getString("data.attributes.report");
    assertTrue(report.contains("drift check"), report);
    assertTrue(report.contains("Drift on 1 stateful resource"), report);
    assertTrue(report.contains("The next `terraform apply` may revert the changes."), report);
    assertFalse(report.contains("plaintext"), report);

    JsonPath detail = detail("net");
    assertEquals("drifted", detail.getString("drift.status"));
    assertEquals(2, detail.getInt("drift.resources"));
    assertEquals(check.getString("data.id"), detail.getString("drift.checkId"));
    assertNull(detail.get("drift.checkVersion"));
    assertEquals(List.of("net"), drifted());
    assertEquals("unknown", detail("edge").getString("drift.status"));

    JsonPath drift = drift("net");
    assertEquals(Duration.ofDays(7).toSeconds(), drift.getLong("windowSeconds"));
    assertEquals(
        List.of("aws_db_instance.main", "aws_instance.web (deposed 00000001)"),
        drift.getList("resources.name"));
    assertEquals(List.of(true, false), drift.getList("resources.stateful"));
    assertEquals(List.of("arn", "password", "size"), drift.getList("resources[0].paths"));
    assertEquals(List.of("token"), drift.getList("outputs.name"));
    String body = console().get("/api/workspaces/" + ORG + "/-/net/drift").asString();
    assertFalse(body.contains("plaintext"), body);
    assertFalse(body.contains("-out"), body);

    JsonPath directory =
        JsonPath.from(
            console()
                .get("/api/workspaces/directory?org=" + ORG)
                .then()
                .statusCode(200)
                .extract()
                .asString());
    assertEquals(1, directory.getInt("overview.drifted"));
    assertEquals(1, directory.getInt("projects[0].driftedCount"));
    assertEquals(
        Set.of("net", "edge"), Set.copyOf(directory.getList("projects[0].workspaceNames")));
  }

  @Test
  void aLaterCleanCheckBringsTheWorkspaceInSync() {
    upload("net", TofuPlanTest.REFRESH_ONLY_PLAN, "run-1");
    JsonPath clean = upload("net", CLEAN, "run-2");
    assertFalse(clean.getBoolean("data.attributes.drifted"));
    assertTrue(clean.getString("data.attributes.report").contains("No resource drift."));

    assertEquals("in-sync", detail("net").getString("drift.status"));
    assertEquals(0, drifted().size());
    assertEquals(0, drift("net").getList("resources").size());
  }

  @Test
  void stateWrittenAfterADriftCheckLeavesTheWorkspaceUnknown() throws Exception {
    String id = upload("net", TofuPlanTest.REFRESH_ONLY_PLAN, "run-1").getString("data.id");
    assertEquals("drifted", detail("net").getString("drift.status"));

    writeState("net", 1);

    JsonPath detail = detail("net");
    assertEquals("unknown", detail.getString("drift.status"));
    assertEquals(id, detail.getString("drift.checkId"));
    assertEquals(0, drifted().size());
    assertEquals(0, drift("net").getInt("drift.resources"));
    // What the superseded check found is still listed, as for a check past the window.
    assertEquals(2, drift("net").getList("resources").size());

    upload("net", TofuPlanTest.REFRESH_ONLY_PLAN, "run-2");
    assertEquals("drifted", detail("net").getString("drift.status"));
    assertEquals(List.of("net"), drifted());
  }

  @Test
  void aForcedStateWriteAfterADriftCheckLeavesTheWorkspaceUnknown() throws Exception {
    writeState("net", 5);
    upload("net", TofuPlanTest.REFRESH_ONLY_PLAN, "run-1");
    assertEquals("drifted", detail("net").getString("drift.status"));

    writeState("net", 2, true);

    assertEquals("unknown", detail("net").getString("drift.status"));
  }

  @Test
  void aRestoreAfterADriftCheckLeavesTheWorkspaceUnknown() throws Exception {
    writeState("net", 1);
    writeState("net", 2);
    upload("net", TofuPlanTest.REFRESH_ONLY_PLAN, "run-1");
    assertEquals("drifted", detail("net").getString("drift.status"));
    String id =
        JsonPath.from(api().get(API + "net").then().statusCode(200).extract().asString())
            .getString("data.id");
    String first =
        api()
            .queryParam("filter[organization][name]", ORG)
            .queryParam("filter[workspace][name]", "net")
            .get("/tfe/api/v2/state-versions")
            .then()
            .statusCode(200)
            .extract()
            .jsonPath()
            .getList("data.id", String.class)
            .getLast();

    api().post("/tfe/api/v2/workspaces/" + id + "/actions/lock").then().statusCode(200);
    api()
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
                        Map.of("data", Map.of("type", "state-versions", "id", first))))))
        .patch("/tfe/api/v2/workspaces/" + id + "/state-versions")
        .then()
        .statusCode(201);
    api().post("/tfe/api/v2/workspaces/" + id + "/actions/unlock").then().statusCode(200);

    assertEquals("unknown", detail("net").getString("drift.status"));
  }

  @Test
  void stateWrittenAfterACleanCheckKeepsTheWorkspaceInSync() throws Exception {
    upload("net", CLEAN, "run-1");

    writeState("net", 1);

    assertEquals("in-sync", detail("net").getString("drift.status"));
  }

  @Test
  void aRetriedUploadForTheSameRunReturnsTheFirstCheck() {
    String first = upload("net", TofuPlanTest.REFRESH_ONLY_PLAN, "run-1").getString("data.id");
    String retried = upload("net", CLEAN, "run-1").getString("data.id");
    assertEquals(first, retried);
    assertEquals("drifted", detail("net").getString("drift.status"));
    assertEquals(
        1L,
        (long)
            requiringNew()
                .call(
                    () ->
                        StackUpdate.count(
                            "clientRequestId = ?1 and kind = ?2",
                            "drift:run-1",
                            StackUpdate.Kind.REFRESH)));
  }

  @Test
  void aRunNumberIsARetryOnlyWithinItsRepositoryAndHost() {
    String infra = "&repository=acme/infra&vcs-host=github.com";
    String first = upload("net", TofuPlanTest.REFRESH_ONLY_PLAN, "7-1", infra).getString("data.id");
    assertEquals(first, upload("net", CLEAN, "7-1", infra).getString("data.id"));
    assertNotEquals(
        first,
        upload("net", CLEAN, "7-1", "&repository=acme/other&vcs-host=github.com")
            .getString("data.id"));
    assertNotEquals(
        first,
        upload("net", CLEAN, "7-1", "&repository=acme/infra&vcs-host=ghe.example.com")
            .getString("data.id"));
    assertNotEquals(first, upload("net", CLEAN, "7-1").getString("data.id"));
    api()
        .contentType("application/json")
        .body(CLEAN)
        .post(API + "net/drift-checks?cli=terraform&run=7-1&repository=not-a-repository")
        .then()
        .statusCode(422);
  }

  @Test
  void aCheckOlderThanTheWindowLeavesTheWorkspaceUnknown() {
    String id = upload("net", TofuPlanTest.REFRESH_ONLY_PLAN, "run-1").getString("data.id");
    Instant old = Instant.now().minus(Duration.ofDays(8));
    requiringNew()
        .run(() -> StackUpdate.update("endedAt = ?1 where id = ?2", old, UUID.fromString(id)));

    JsonPath detail = detail("net");
    assertEquals("unknown", detail.getString("drift.status"));
    assertEquals(id, detail.getString("drift.checkId"));
    assertEquals(0, drifted().size());
    // What the stale check found is still listed, under its unknown status.
    assertEquals(2, drift("net").getList("resources").size());
  }

  @Test
  void theReportCountsDriftBeyondItsListedResources() {
    StringBuilder drift = new StringBuilder();
    for (int i = 0; i < 200; i++) {
      drift.append(driftEntry("local_file", "f" + i)).append(',');
    }
    drift.append(driftEntry("aws_db_instance", "main"));
    String plan =
        "{\"format_version\": \"1.2\", \"terraform_version\": \"1.9.0\", \"resource_drift\": ["
            + drift
            + "]}";
    String report = upload("net", plan, "run-wide").getString("data.attributes.report");
    assertTrue(report.contains("Drift on 1 stateful resource"), report);
    assertTrue(report.contains("aws_db_instance.main"), report);
  }

  private static String driftEntry(String type, String name) {
    return """
        {"address": "%1$s.%2$s", "mode": "managed", "type": "%1$s", "name": "%2$s",
         "provider_name": "registry.terraform.io/hashicorp/aws",
         "change": {"actions": ["update"], "before": {"size": 1}, "after": {"size": 2},
                    "before_sensitive": {}, "after_sensitive": {}}}
        """
        .formatted(type, name);
  }

  @Test
  void anInvalidCheckIsRefused() {
    api()
        .contentType("application/json")
        .body("{}")
        .post(API + "net/drift-checks")
        .then()
        .statusCode(422);
    api()
        .contentType("application/json")
        .body(CLEAN)
        .post(API + "net/drift-checks?run=" + "x".repeat(129))
        .then()
        .statusCode(422);
  }

  private static void writeState(String workspace, int serial) throws Exception {
    writeState(workspace, serial, false);
  }

  private static void writeState(String workspace, int serial, boolean force) throws Exception {
    String id =
        JsonPath.from(api().get(API + workspace).then().statusCode(200).extract().asString())
            .getString("data.id");
    String base = "/tfe/api/v2/workspaces/" + id;
    api().post(base + "/actions/lock").then().statusCode(200);
    byte[] state =
        ("{\"version\":4,\"terraform_version\":\"1.9.0\",\"serial\":"
                + serial
                + ",\"lineage\":\"drift-lineage\",\"outputs\":{},\"resources\":[]}")
            .getBytes(StandardCharsets.UTF_8);
    Map<String, Object> attributes = new LinkedHashMap<>();
    attributes.put("serial", serial);
    attributes.put("force", force);
    attributes.put("lineage", "drift-lineage");
    attributes.put("md5", HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(state)));
    attributes.put("state", Base64.getEncoder().encodeToString(state));
    api()
        .contentType("application/vnd.api+json")
        .header("User-Agent", "OpenTofu/1.9.0")
        .header("Terraform-Version", "1.9.0")
        .body(Map.of("data", Map.of("type", "state-versions", "attributes", attributes)))
        .post(base + "/state-versions")
        .then()
        .statusCode(201);
    api().post(base + "/actions/unlock").then().statusCode(200);
  }

  private List<String> drifted() {
    return JsonPath.from(
            console()
                .get("/api/workspaces?org=" + ORG + "&status=drifted")
                .then()
                .statusCode(200)
                .extract()
                .asString())
        .getList("items.stack");
  }

  private JsonPath detail(String workspace) {
    return JsonPath.from(
        console()
            .get("/api/workspaces/" + ORG + "/-/" + workspace)
            .then()
            .statusCode(200)
            .extract()
            .asString());
  }

  private JsonPath drift(String workspace) {
    return JsonPath.from(
        console()
            .get("/api/workspaces/" + ORG + "/-/" + workspace + "/drift")
            .then()
            .statusCode(200)
            .extract()
            .asString());
  }

  private static JsonPath upload(String workspace, String plan, String run) {
    return upload(workspace, plan, run, "");
  }

  private static JsonPath upload(String workspace, String plan, String run, String query) {
    return JsonPath.from(
        api()
            .contentType("application/json")
            .body(plan)
            .post(API + workspace + "/drift-checks?cli=terraform&run=" + run + query)
            .then()
            .statusCode(201)
            .extract()
            .asString());
  }

  private RequestSpecification console() {
    return given().cookie(COOKIE, cookie).when();
  }

  private static RequestSpecification api() {
    return given().header("Authorization", "Bearer " + TOKEN);
  }

  private static void createWorkspace(String name) {
    given()
        .header("Authorization", "Bearer " + TOKEN)
        .contentType("application/vnd.api+json")
        .body(Map.of("data", Map.of("type", "workspaces", "attributes", Map.of("name", name))))
        .post("/tfe/api/v2/organizations/" + ORG + "/workspaces")
        .then()
        .statusCode(201);
  }
}
