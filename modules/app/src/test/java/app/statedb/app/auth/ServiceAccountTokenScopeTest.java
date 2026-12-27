package app.statedb.app.auth;

import static io.quarkus.narayana.jta.QuarkusTransaction.requiringNew;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.notNullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import app.statedb.app.DatabaseTest;
import app.statedb.app.TerraformStates;
import app.statedb.persistence.auth.ApiToken.AccessProfile;
import app.statedb.persistence.auth.StackScope;
import app.statedb.persistence.auth.StackScope.Mode;
import app.statedb.persistence.authz.AuthorizationDeniedException;
import app.statedb.persistence.drift.DriftStatus;
import app.statedb.persistence.drift.DriftStatusFinder;
import app.statedb.persistence.identity.ServiceAccountCreator;
import app.statedb.persistence.stack.Project;
import app.statedb.persistence.stack.Stack;
import app.statedb.persistence.stack.StackRef;
import app.statedb.persistence.tofu.TofuPlanTest;
import app.statedb.persistence.tofu.TofuProjectWriter;
import app.statedb.persistence.tofu.TofuWorkspaceCreator;
import app.statedb.persistence.update.StackUpdate;
import io.quarkus.test.junit.QuarkusTest;
import io.restassured.path.json.JsonPath;
import io.restassured.response.ExtractableResponse;
import io.restassured.response.Response;
import io.restassured.response.ValidatableResponse;
import io.restassured.specification.RequestSpecification;
import jakarta.inject.Inject;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Service-account tokens narrowed when minted, on both CLI surfaces. */
@QuarkusTest
class ServiceAccountTokenScopeTest extends DatabaseTest {

  private static final String ORG = "scoped-ci";
  private static final String OWNER_TOKEN = "scoped-ci-owner";
  private static final String TFE = "/tfe/api/v2/";
  private static final String PULUMI = "/pulumi/api/stacks/" + ORG + "/app/";
  private static final String LINEAGE = "9a1b2c3d-4e5f-4a6b-8c7d-0e1f2a3b4c5d";

  @Inject ServiceAccountCreator creator;

  @Inject DriftStatusFinder driftStatusFinder;

  @Inject TofuProjectWriter projects;

  @Inject TofuWorkspaceCreator workspaceCreator;

  private UUID orgId;
  private String net;
  private String netProd;
  private int serial;
  // The state version before the latest apply, and the latest; an apply link names the former.
  private String prior = "none";
  private String latest = "none";

  @BeforeEach
  void seed() {
    orgId = db.seedOwner(ORG, OWNER_TOKEN).orgId();
    db.seedStack(ORG, "app", "dev");
    db.seedStack(ORG, "app", "prod");
    net = createWorkspace("net");
    netProd = createWorkspace("net-prod");
    serial = 0;
  }

  @Test
  void aPulumiTokenReachesOnlyTheStacksItsScopeIncludes() {
    String token = token(AccessProfile.stack_lifecycle, Mode.except, "prod", "*-prod");

    pulumi(token).get(PULUMI + "dev").then().statusCode(200);
    startUpdate(token, "dev", "update").statusCode(200).body("updateID", notNullValue());
    pulumi(token).get(PULUMI + "prod").then().statusCode(404);
    startUpdate(token, "prod", "update").statusCode(404);
    pulumi(token)
        .get("/pulumi/api/user/stacks")
        .then()
        .statusCode(200)
        .body("stacks.stackName", containsInAnyOrder("dev"));

    // A hidden name is refused before the uniqueness check, so its existence does not leak.
    createStack(token, "prod").statusCode(403);
    createStack(token, "staging").statusCode(200);

    String unscoped =
        requiringNew().call(() -> creator.create(orgId, "legacy", 30, null).rawToken());
    pulumi(unscoped).get(PULUMI + "prod").then().statusCode(200);
  }

  @Test
  void aTerraformTokenReachesOnlyTheWorkspacesItsScopeIncludes() {
    String token = token(AccessProfile.stack_lifecycle, Mode.only, "net", "net-*");

    tfe(token).get(TFE + "organizations/" + ORG + "/workspaces/net").then().statusCode(200);
    apply(token, net);
    tfe(token)
        .get(TFE + "organizations/" + ORG + "/workspaces")
        .then()
        .statusCode(200)
        .body("data.attributes.name", containsInAnyOrder("net", "net-prod"));

    String devOnly = token(AccessProfile.stack_lifecycle, Mode.except, "*-prod");
    tfe(devOnly).get(TFE + "organizations/" + ORG + "/workspaces/net-prod").then().statusCode(404);
    tfe(devOnly).post(TFE + "workspaces/" + netProd + "/actions/lock").then().statusCode(404);
    createWorkspace(devOnly, "net-prod").statusCode(403);
    createWorkspace(devOnly, "net-dev").statusCode(201);
    tfe(devOnly)
        .get(TFE + "organizations/" + ORG + "/workspaces")
        .then()
        .statusCode(200)
        .body("data.attributes.name", containsInAnyOrder("net", "net-dev"));
  }

  @Test
  void aScopedTokenCannotMoveWorkspacesOrRenameProjects() {
    String project =
        tfe(OWNER_TOKEN)
            .contentType("application/vnd.api+json")
            .body(TerraformStates.project("network"))
            .post(TFE + "organizations/" + ORG + "/projects")
            .then()
            .statusCode(201)
            .extract()
            .path("data.id");
    String token = token(AccessProfile.stack_lifecycle, Mode.only, "default/*");

    tfe(token)
        .get(TFE + "organizations/" + ORG + "/projects")
        .then()
        .statusCode(200)
        .body("data.attributes.name", containsInAnyOrder("default"));
    tfe(token)
        .contentType("application/vnd.api+json")
        .body(TerraformStates.moveTo(project))
        .patch(TFE + "workspaces/" + net)
        .then()
        .statusCode(403);
    tfe(token)
        .contentType("application/vnd.api+json")
        .body(TerraformStates.project("renamed"))
        .patch(TFE + "projects/" + project)
        .then()
        .statusCode(403);
    // The CLI creates a project it does not see listed; one in scope comes back.
    String network = token(AccessProfile.stack_lifecycle, Mode.only, "network/*");
    createProject(network, "network").statusCode(201).body("data.id", equalTo(project));
  }

  // The scope check on a new workspace sees the project as it is under the organization's lock.
  @Test
  void aProjectRenamedAfterItWasReadIsCheckedUnderItsNewName() {
    // Read before the rename, as the request reads the project it names.
    Project stale = requiringNew().call(() -> projects.create(orgId, "allowed"));
    requiringNew().run(() -> projects.rename(orgId, stale.id, "blocked"));

    StackScope allowed = StackScope.parse(Mode.only, List.of("allowed/*"));
    assertThrows(
        AuthorizationDeniedException.class,
        () -> workspaceCreator.create(orgId, ORG, stale, "created", allowed));
    assertEquals(0, requiringNew().call(() -> Stack.count("projectId", stale.id)));

    StackScope blocked = StackScope.parse(Mode.only, List.of("blocked/*"));
    StackRef ref = workspaceCreator.create(orgId, ORG, stale, "created", blocked);
    assertEquals("blocked", ref.projectName());
  }

  @Test
  void aProjectOutsideTheScopeIsRefusedWhetherOrNotItExists() {
    createProject(OWNER_TOKEN, "network").statusCode(201);
    String token = token(AccessProfile.stack_lifecycle, Mode.only, "default/*");

    ExtractableResponse<Response> existing = createProject(token, "network").extract();
    ExtractableResponse<Response> absent = createProject(token, "absent").extract();
    assertEquals(403, existing.statusCode());
    assertEquals(existing.statusCode(), absent.statusCode());
    assertEquals(existing.asString(), absent.asString());
    tfe(OWNER_TOKEN)
        .get(TFE + "organizations/" + ORG + "/projects")
        .then()
        .body("data.attributes.name", containsInAnyOrder("default", "network"));
  }

  @Test
  void aPreviewTokenRunsAPulumiPreviewButCannotUpdate() {
    String token = token(AccessProfile.preview, Mode.all);

    String updateId =
        startUpdate(token, "dev", "preview").statusCode(200).extract().path("updateID");
    String lease = lease(token, updateId).statusCode(200).extract().path("token");
    given()
        .header("Authorization", "update-token " + lease)
        .contentType("application/json")
        .body(Map.of("status", "succeeded"))
        .post(PULUMI + "dev/update/" + updateId + "/complete")
        .then()
        .statusCode(200);
    pulumi(token)
        .contentType("application/json")
        .body(Map.of("plaintext", "hunter2"))
        .post(PULUMI + "dev/encrypt")
        .then()
        .statusCode(200);

    startUpdate(token, "dev", "update").statusCode(403);
    startUpdate(token, "dev", "refresh").statusCode(403);
    startUpdate(token, "dev", "destroy").statusCode(403);
    createStack(token, "staging").statusCode(403);

    // A preview token cannot lease an update it did not start, even a preview.
    String deploy = token(AccessProfile.deploy, Mode.all);
    String other = startUpdate(deploy, "dev", "preview").statusCode(200).extract().path("updateID");
    lease(token, other).statusCode(403);
    String real = startUpdate(deploy, "dev", "update").statusCode(200).extract().path("updateID");
    lease(token, real).statusCode(403);
  }

  @Test
  void aPreviewTokenRunsAPulumiDriftCheck() {
    String token = token(AccessProfile.preview, Mode.except, "prod");

    // pulumi refresh --preview-only: a dry-run refresh, leased and completed like a preview.
    String updateId = startRefresh(token, "dev", true).statusCode(200).extract().path("updateID");
    String lease = lease(token, updateId).statusCode(200).extract().path("token");
    String pet = "urn:pulumi:dev::app::random:index/randomPet:RandomPet::pet";
    Map<String, Object> step =
        Map.of("urn", pet, "type", "random:index/randomPet:RandomPet", "op", "refresh");
    Map<String, Object> drifted =
        Map.of(
            "urn",
            pet,
            "type",
            "random:index/randomPet:RandomPet",
            "op",
            "update",
            "old",
            Map.of("inputs", Map.of("length", 2)),
            "new",
            Map.of("inputs", Map.of("length", 3)),
            "detailedDiff",
            Map.of("length", Map.of("diffKind", "update", "inputDiff", true)));
    given()
        .header("Authorization", "update-token " + lease)
        .contentType("application/json")
        .body(
            Map.of(
                "events",
                List.of(
                    Map.of(
                        "sequence",
                        0,
                        "timestamp",
                        0,
                        "resourcePreEvent",
                        Map.of("metadata", step, "planning", true)),
                    Map.of(
                        "sequence",
                        1,
                        "timestamp",
                        0,
                        "resOutputsEvent",
                        Map.of("metadata", drifted, "planning", true)),
                    Map.of(
                        "sequence",
                        2,
                        "timestamp",
                        0,
                        "summaryEvent",
                        Map.of("resourceChanges", Map.of("update", 1))))))
        .post(PULUMI + "dev/update/" + updateId + "/events/batch")
        .then()
        .statusCode(200);
    given()
        .header("Authorization", "update-token " + lease)
        .contentType("application/json")
        .body(Map.of("status", "succeeded"))
        .post(PULUMI + "dev/update/" + updateId + "/complete")
        .then()
        .statusCode(200);

    StackUpdate check =
        requiringNew().call(() -> StackUpdate.<StackUpdate>findById(UUID.fromString(updateId)));
    assertEquals(1, check.driftedResources);
    assertEquals(0, check.driftedOutputs);
    DriftStatus status = requiringNew().call(() -> driftStatusFinder.forStack(check.stackId));
    assertEquals(DriftStatus.State.DRIFTED, status.state());
    assertEquals(1, status.resources());

    // An applied refresh writes state, and a scope still hides production.
    startRefresh(token, "dev", false).statusCode(403);
    startRefresh(token, "prod", true).statusCode(404);
  }

  @Test
  void aPreviewTokenRecordsDriftChecksOnlyInItsScope() {
    String token = token(AccessProfile.preview, Mode.except, "*-prod");
    String path = TFE + "organizations/" + ORG + "/workspaces/";

    String first =
        tfe(token)
            .contentType("application/json")
            .body(TofuPlanTest.REFRESH_ONLY_PLAN)
            .post(path + "net/drift-checks?run=42-1")
            .then()
            .statusCode(201)
            .extract()
            .path("data.id");
    String retried =
        tfe(token)
            .contentType("application/json")
            .body(TofuPlanTest.REFRESH_ONLY_PLAN)
            .post(path + "net/drift-checks?run=42-1")
            .then()
            .statusCode(201)
            .extract()
            .path("data.id");
    assertEquals(first, retried);

    tfe(token)
        .contentType("application/json")
        .body(TofuPlanTest.REFRESH_ONLY_PLAN)
        .post(path + "net-prod/drift-checks?run=42-1")
        .then()
        .statusCode(404);
    // A drift check is not a plan an apply could link to.
    apply(OWNER_TOKEN, net);
    link(OWNER_TOKEN, first, null).statusCode(409);
  }

  @Test
  void aPreviewTokenRecordsPlansButCannotWrite() {
    String reader = token(AccessProfile.preview, Mode.all);
    String plan = uploadPlan(reader, 7).getString("data.id");

    JsonPath workspace =
        JsonPath.from(
            tfe(reader)
                .get(TFE + "organizations/" + ORG + "/workspaces/net")
                .then()
                .statusCode(200)
                .extract()
                .asString());
    assertEquals(false, workspace.getBoolean("data.attributes.permissions.can-lock"));
    tfe(reader).post(TFE + "workspaces/" + net + "/actions/lock").then().statusCode(403);
    stateVersion(reader, net).statusCode(403);
    tfe(reader)
        .contentType("application/json")
        .body(TofuPlanTest.PLAN)
        .post(plans() + "?verify=true&pull-request=7")
        .then()
        .statusCode(403);

    apply(OWNER_TOKEN, net);
    tfe(reader).post(plans() + "/" + plan + "/apply?pull-request=7").then().statusCode(403);
  }

  @Test
  void anApplyLinksToAPlanRecordedWithAnotherToken() {
    String reader = token(AccessProfile.preview, Mode.all);
    String writer = token(AccessProfile.deploy, Mode.only, "net");
    String plan = uploadPlan(reader, 7).getString("data.id");
    apply(writer, net);

    link(writer, plan, 8)
        .statusCode(409)
        .body("errors[0].detail", equalTo("the plan was not recorded for pull request #8"));
    link(writer, plan, null).statusCode(409);
    link(writer, plan, 7).statusCode(201).body("data.type", equalTo("applies"));
    link(writer, plan, 7)
        .statusCode(409)
        .body(
            "errors[0].detail",
            equalTo("the apply after the prior state version is already linked to a plan"));
  }

  @Test
  void anApplyLinksOnlyTheCallersApplyMadeAfterThePlan() {
    String writer = token(AccessProfile.deploy, Mode.all);
    apply(writer, net);
    String plan = uploadPlan(writer, 7).getString("data.id");
    link(writer, plan, 7)
        .statusCode(409)
        .body(
            "errors[0].detail",
            equalTo("the apply after the prior state version finished before the plan"));

    apply(OWNER_TOKEN, net);
    link(writer, plan, 7)
        .statusCode(409)
        .body(
            "errors[0].detail",
            equalTo("the apply after the prior state version was made by another identity"));

    link(writer, UUID.randomUUID().toString(), 7)
        .statusCode(409)
        .body("errors[0].detail", equalTo("the plan is not a plan uploaded for this workspace"));
  }

  // --- helpers ---

  private String token(AccessProfile profile, Mode mode, String... patterns) {
    StackScope scope = StackScope.parse(mode, List.of(patterns));
    return requiringNew()
        .call(() -> creator.create(orgId, "ci-" + profile, 30, profile, scope, null).rawToken());
  }

  private static ValidatableResponse startUpdate(String token, String stack, String kind) {
    return pulumi(token)
        .contentType("application/json")
        .body(Map.of("name", "app", "runtime", "yaml", "config", Map.of()))
        .post(PULUMI + stack + "/" + kind)
        .then();
  }

  private static ValidatableResponse startRefresh(String token, String stack, boolean dryRun) {
    return pulumi(token)
        .contentType("application/json")
        .body(
            Map.of(
                "name",
                "app",
                "runtime",
                "yaml",
                "config",
                Map.of(),
                "options",
                Map.of("dryRun", dryRun)))
        .post(PULUMI + stack + "/refresh")
        .then();
  }

  private static ValidatableResponse lease(String token, String updateId) {
    return pulumi(token)
        .contentType("application/json")
        .body(Map.of("journalVersion", 1))
        .post(PULUMI + "dev/update/" + updateId)
        .then();
  }

  private static ValidatableResponse createStack(String token, String stack) {
    return pulumi(token)
        .contentType("application/json")
        .body(Map.of("stackName", stack))
        .post("/pulumi/api/stacks/" + ORG + "/app")
        .then();
  }

  private static RequestSpecification pulumi(String token) {
    return given().header("Authorization", "token " + token);
  }

  private static RequestSpecification tfe(String token) {
    return given().header("Authorization", "Bearer " + token);
  }

  private static String plans() {
    return TFE + "organizations/" + ORG + "/workspaces/net/plans";
  }

  private static JsonPath uploadPlan(String token, int pullRequest) {
    return JsonPath.from(
        tfe(token)
            .contentType("application/json")
            .body(TofuPlanTest.PLAN)
            .post(plans() + "?cli=opentofu&pull-request=" + pullRequest)
            .then()
            .statusCode(201)
            .extract()
            .asString());
  }

  private ValidatableResponse link(String token, String plan, Integer pullRequest) {
    String query = pullRequest == null ? "" : "&pull-request=" + pullRequest;
    return tfe(token)
        .post(plans() + "/" + plan + "/apply?prior-state-version=" + prior + query)
        .then();
  }

  private static ValidatableResponse createProject(String token, String name) {
    return tfe(token)
        .contentType("application/vnd.api+json")
        .body(TerraformStates.project(name))
        .post(TFE + "organizations/" + ORG + "/projects")
        .then();
  }

  private static String createWorkspace(String name) {
    return JsonPath.from(createWorkspace(OWNER_TOKEN, name).statusCode(201).extract().asString())
        .getString("data.id");
  }

  private static ValidatableResponse createWorkspace(String token, String name) {
    return tfe(token)
        .contentType("application/vnd.api+json")
        .body(TerraformStates.workspace(name))
        .post(TFE + "organizations/" + ORG + "/workspaces")
        .then();
  }

  // What the CLI sends for an apply: lock, write the state version, unlock.
  private void apply(String token, String workspace) {
    tfe(token).post(TFE + "workspaces/" + workspace + "/actions/lock").then().statusCode(200);
    prior = latest;
    latest = stateVersion(token, workspace).statusCode(201).extract().path("data.id");
    tfe(token).post(TFE + "workspaces/" + workspace + "/actions/unlock").then().statusCode(200);
  }

  private ValidatableResponse stateVersion(String token, String workspace) {
    int next = ++serial;
    byte[] state =
        ("{\"version\": 4, \"terraform_version\": \"1.9.0\", \"serial\": %d, \"lineage\": \"%s\","
                + " \"outputs\": {}, \"resources\": []}")
            .formatted(next, LINEAGE)
            .getBytes(StandardCharsets.UTF_8);
    return tfe(token)
        .contentType("application/vnd.api+json")
        .header("User-Agent", "OpenTofu/1.9.0")
        .header("Terraform-Version", "1.9.0")
        .body(TerraformStates.stateVersion(state, next, LINEAGE, false, Map.of()))
        .post(TFE + "workspaces/" + workspace + "/state-versions")
        .then();
  }
}
