package app.statedb.app.console;

import static app.statedb.app.console.LocalGlassTestSupport.COOKIE;
import static app.statedb.app.console.LocalGlassTestSupport.PASSWORD;
import static app.statedb.app.console.LocalGlassTestSupport.login;
import static io.quarkus.narayana.jta.QuarkusTransaction.requiringNew;
import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.statedb.app.DatabaseTest;
import app.statedb.app.TerraformStates;
import app.statedb.persistence.bootstrap.BootstrapProvisioner;
import app.statedb.persistence.identity.OrgMember;
import app.statedb.persistence.identity.Organization;
import app.statedb.persistence.identity.User;
import app.statedb.persistence.stack.Stack;
import app.statedb.persistence.stack.StackRef;
import app.statedb.persistence.tofu.TofuIds;
import app.statedb.persistence.tofu.TofuPlanTest;
import app.statedb.persistence.tofu.TofuStateWriter;
import app.statedb.persistence.update.StackUpdate;
import app.statedb.persistence.vcs.CiRunLinks;
import app.statedb.persistence.vcs.VcsConnection;
import io.quarkus.test.junit.QuarkusTest;
import io.restassured.path.json.JsonPath;
import io.restassured.specification.RequestSpecification;
import jakarta.inject.Inject;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Applying a Terraform plan without a merged pull request, and linking runs to their CI run. */
@QuarkusTest
class TofuPlanPromotionTest extends DatabaseTest {

  private static final String ORG = "tf-promote";
  private static final String TOKEN = "tf-promote-token";
  private static final String OTHER = "tf-promote-other";
  private static final String API = "/tfe/api/v2/organizations/" + ORG + "/workspaces/";
  private static final String LINEAGE = "1c4f8d2e-7a3b-4c5d-8e9f-0a1b2c3d4e5f";
  private static final String HEAD = "a".repeat(40);
  private static final String RUN = "https://github.com/acme/infra/actions/runs/42/attempts/2";
  private static final String ROTATED =
      TofuPlanTest.PLAN.replace("\"new-plaintext\"", "\"other-plaintext\"");

  // Forgets terraform_data.legacy and deletes terraform_data.gone.
  private static final String FORGET_PLAN =
      """
      {"format_version": "1.2", "terraform_version": "1.9.0", "resource_changes": [
        {"address": "terraform_data.legacy", "mode": "managed", "type": "terraform_data",
         "name": "legacy", "provider_name": "terraform.io/builtin/terraform",
         "change": {"actions": ["forget"], "before": {}, "after": null}},
        {"address": "terraform_data.gone", "mode": "managed", "type": "terraform_data",
         "name": "gone", "provider_name": "terraform.io/builtin/terraform",
         "change": {"actions": ["delete"], "before": {}, "after": null}}],
       "output_changes": {}}
      """;

  // Every action a plan names: replaces swap, adopts, forgets legacy, deletes gone, updates tweak
  // and creates fresh.
  private static final String MIXED_PLAN =
      """
      {"format_version": "1.2", "terraform_version": "1.9.0", "resource_changes": [
        {"address": "terraform_data.swap", "mode": "managed", "type": "terraform_data",
         "name": "swap", "provider_name": "terraform.io/builtin/terraform",
         "change": {"actions": ["delete", "create"], "before": {"input": "a"},
                    "after": {"input": "b"}, "replace_paths": [["input"]]}},
        {"address": "terraform_data.adopted", "mode": "managed", "type": "terraform_data",
         "name": "adopted", "provider_name": "terraform.io/builtin/terraform",
         "change": {"actions": ["no-op"], "before": {"input": "a"}, "after": {"input": "a"},
                    "importing": {"id": "x"}}},
        {"address": "terraform_data.legacy", "mode": "managed", "type": "terraform_data",
         "name": "legacy", "provider_name": "terraform.io/builtin/terraform",
         "change": {"actions": ["forget"], "before": {}, "after": null}},
        {"address": "terraform_data.gone", "mode": "managed", "type": "terraform_data",
         "name": "gone", "provider_name": "terraform.io/builtin/terraform",
         "change": {"actions": ["delete"], "before": {}, "after": null}},
        {"address": "terraform_data.tweak", "mode": "managed", "type": "terraform_data",
         "name": "tweak", "provider_name": "terraform.io/builtin/terraform",
         "change": {"actions": ["update"], "before": {"input": "a"}, "after": {"input": "b"}}},
        {"address": "terraform_data.fresh", "mode": "managed", "type": "terraform_data",
         "name": "fresh", "provider_name": "terraform.io/builtin/terraform",
         "change": {"actions": ["create"], "before": null, "after": {"input": "a"}}}],
       "output_changes": {}}
      """;

  private String cookie;
  private UUID ownerId;

  @Inject TofuStateWriter writer;

  @BeforeEach
  void seed() {
    ownerId = db.seedOwner(ORG, TOKEN).userId();
    db.seedMember(ORG, "tf-promote-member", OrgMember.Role.member, OTHER);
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
  }

  @Test
  void aPromotedPlanMustBeAReviewedPlanOfTheWorkspaceNotYetApplied() throws Exception {
    String net = createWorkspace("net");
    createWorkspace("edge");
    String elsewhere = upload("edge", TofuPlanTest.PLAN, "").getString("data.id");
    String reviewed = upload("net", TofuPlanTest.PLAN, "").getString("data.id");

    JsonPath foreign = upload("net", TofuPlanTest.PLAN, "verify=true&plan=" + elsewhere, 409);
    assertEquals(
        "plan " + elsewhere + " is not a plan reviewed on this workspace",
        foreign.getString("errors[0].detail"));
    upload("net", TofuPlanTest.PLAN, "verify=true&plan=" + reviewed + "&pull-request=7", 422);
    upload("net", TofuPlanTest.PLAN, "plan=" + reviewed, 422);
    // An apply plan is not itself a reviewed plan.
    JsonPath differs = upload("net", ROTATED, "verify=true&plan=" + reviewed, 409);
    assertEquals("the plan differs from plan " + reviewed, differs.getString("errors[0].detail"));
    upload("net", TofuPlanTest.PLAN, "verify=true&plan=" + differs.getString("data.id"), 409);

    JsonPath verified = upload("net", TofuPlanTest.PLAN, "verify=true&plan=" + reviewed);
    assertTrue(verified.getBoolean("data.attributes.matches"));
    write(net, TOKEN, 1);
    link(verified.getString("data.id"), "none", "", TOKEN, 201);

    JsonPath again = upload("net", TofuPlanTest.PLAN, "verify=true&plan=" + reviewed, 409);
    assertEquals("plan already applied", again.getString("errors[0].title"));
    assertEquals("plan " + reviewed + " was already applied", again.getString("errors[0].detail"));
  }

  @Test
  void anApplyLinksOnlyToTheCallersOwnApplyAndAPlanAppliesOnce() throws Exception {
    String net = createWorkspace("net");
    String reviewed = upload("net", TofuPlanTest.PLAN, "").getString("data.id");
    String first =
        upload("net", TofuPlanTest.PLAN, "verify=true&plan=" + reviewed).getString("data.id");

    String others = write(net, OTHER, 1);
    JsonPath refused = link(first, "none", "", TOKEN, 409);
    assertEquals(
        "the apply after the prior state version was made by another identity",
        refused.getString("errors[0].detail"));

    String mine = write(net, TOKEN, 2);
    link(first, others, "", TOKEN, 201);
    // A second apply cannot claim the same reviewed plan through an earlier apply plan.
    write(net, TOKEN, 3);
    JsonPath twice = link(first, mine, "", TOKEN, 409);
    assertEquals(
        "the plan, or the reviewed plan it was checked against, was applied",
        twice.getString("errors[0].detail"));
  }

  @Test
  void anApplyBeforeMergeMatchesThePlanForThePullRequestsHead() throws Exception {
    String net = createWorkspace("net");
    upload("net", TofuPlanTest.PLAN, "pull-request=7&commit=" + HEAD);

    String moved = "b".repeat(40);
    JsonPath stale =
        upload("net", TofuPlanTest.PLAN, "verify=true&pull-request=7&head=" + moved, 409);
    assertEquals(
        "no plan was reviewed for commit bbbbbbb, the head of pull request #7;"
            + " the head moved after the last review",
        stale.getString("errors[0].detail"));
    JsonPath none =
        upload("net", TofuPlanTest.PLAN, "verify=true&pull-request=9&head=" + moved, 409);
    assertEquals("no plan was reviewed on pull request #9", none.getString("errors[0].detail"));
    upload(
        "net", TofuPlanTest.PLAN, "verify=true&head=" + HEAD + "&plan=" + UUID.randomUUID(), 422);
    upload("net", TofuPlanTest.PLAN, "verify=true&pull-request=7&head=abc", 422);

    JsonPath verified =
        upload(
            "net",
            TofuPlanTest.PLAN,
            "verify=true&pull-request=7&commit=" + HEAD + "&head=" + HEAD);
    write(net, TOKEN, 1);
    link(verified.getString("data.id"), "none", "pull-request=7&commit=" + HEAD, TOKEN, 201);
    JsonPath applied =
        upload("net", TofuPlanTest.PLAN, "verify=true&pull-request=7&head=" + HEAD, 409);
    assertEquals(
        "the plan reviewed on pull request #7 was already applied",
        applied.getString("errors[0].detail"));
    // The merge's verification names the apply made before merge.
    JsonPath merged =
        upload(
            "net", TofuPlanTest.PLAN, "verify=true&pull-request=7&commit=" + "c".repeat(40), 409);
    assertEquals("plan already applied", merged.getString("errors[0].title"));
    assertEquals(1, merged.getInt("data.attributes.applied-version"));
    assertEquals(HEAD, merged.getString("data.attributes.applied-commit"));
    assertEquals(
        "/console/" + ORG + "/-/workspaces/net/runs/1", merged.getString("data.links.applied"));
  }

  @Test
  void aRepositoryOnAConnectedEnterpriseHostTagsTheWorkspace() throws Exception {
    String net = createWorkspace("net");
    String host = "ghe.acme.test";
    String run = "https://" + host + "/acme/infra/actions/runs/5";
    String query = "repository=acme/infra&vcs-host=" + host + "&run-url=" + encode(run);
    // Without a connection to the host, the repository and run link are dropped.
    String dropped = upload("net", TofuPlanTest.PLAN, query).getString("data.id");
    assertNull(updateTags(dropped));
    assertNull(preview("-", "net", dropped).get("ciRun"));

    requiringNew()
        .run(
            () -> {
              VcsConnection connection = new VcsConnection();
              connection.orgId = Organization.<Organization>find("name", ORG).singleResult().id;
              connection.kind = "github";
              connection.host = host;
              connection.persistAndFlush();
            });
    String plan = upload("net", ROTATED, query).getString("data.id");
    assertEquals(host, updateTags(plan).get("vcs:kind"));
    assertNull(preview("-", "net", plan).get("githubRepository"));
    assertEquals(run, preview("-", "net", plan).getString("ciRun.url"));

    String verified = upload("net", ROTATED, "verify=true&plan=" + plan).getString("data.id");
    write(net, TOKEN, 1);
    link(verified, "none", query + "&root=net", TOKEN, 201);
    UUID stackId = TofuIds.parseWorkspace(net).orElseThrow();
    Map<String, String> tags = requiringNew().call(() -> Stack.<Stack>findById(stackId).tags);
    assertEquals(host, tags.get("vcs:kind"));
    assertEquals("acme", tags.get("vcs:owner"));
  }

  private static Map<String, Object> updateTags(String id) {
    return requiringNew().call(() -> StackUpdate.<StackUpdate>findById(UUID.fromString(id)).tags);
  }

  @Test
  void aPlanThatOnlyMovesAResourceReportsTheMove() throws Exception {
    createWorkspace("net");
    String moved =
        TofuPlanTest.NO_CHANGES.replace(
            "\"change\"", "\"previous_address\": \"terraform_data.old\", \"change\"");
    String report = upload("net", moved, "").getString("data.attributes.report");
    assertTrue(report.contains("terraform_data.net"), report);
    assertTrue(report.contains("moved from terraform_data.old"), report);
    assertFalse(report.contains("No resource changes."), report);
  }

  @Test
  void anAppliedPlanThatMovedAResourceShowsOneMoveInTheRunOfItsState() throws Exception {
    String net = createWorkspace("net");
    String before = write(net, TOKEN, 1, terraformData("old"));
    String moved =
        TofuPlanTest.NO_CHANGES.replace(
            "\"change\"", "\"previous_address\": \"terraform_data.old\", \"change\"");
    String reviewed = upload("net", moved, "").getString("data.id");
    String applied = upload("net", moved, "verify=true&plan=" + reviewed).getString("data.id");
    write(net, TOKEN, 2, terraformData("net"));
    link(applied, before, "", TOKEN, 201);

    JsonPath run =
        JsonPath.from(
            console()
                .get("/api/pulumi/stacks/" + ORG + "/-/net/updates/2")
                .then()
                .statusCode(200)
                .extract()
                .asString());
    assertEquals(List.of("move"), run.getList("changes.changed.op"));
    assertEquals("terraform_data.net", run.getString("changes.changed[0].name"));
    assertEquals(
        "urn:tofu:net::terraform:terraform_data::terraform_data.old",
        run.getString("changes.changed[0].movedFrom"));
  }

  @Test
  void anAppliedPlanThatForgotAResourceShowsAForgetNotADeleteInTheRunOfItsState() throws Exception {
    String net = createWorkspace("net");
    String before = write(net, TOKEN, 1, terraformData("legacy", "gone"));
    String reviewed = upload("net", FORGET_PLAN, "").getString("data.id");
    String applied =
        upload("net", FORGET_PLAN, "verify=true&plan=" + reviewed).getString("data.id");
    write(net, TOKEN, 2, "[]");
    link(applied, before, "", TOKEN, 201);

    JsonPath run =
        JsonPath.from(
            console()
                .get("/api/pulumi/stacks/" + ORG + "/-/net/updates/2")
                .then()
                .statusCode(200)
                .extract()
                .asString());
    assertEquals(
        "discard", run.getString("changes.changed.find { it.name == 'terraform_data.legacy' }.op"));
    assertEquals(
        "delete", run.getString("changes.changed.find { it.name == 'terraform_data.gone' }.op"));
  }

  @Test
  void anAppliedPlanShowsEachPlannedActionItsStateShowsInTheRunOfItsState() throws Exception {
    String net = createWorkspace("net");
    String old = inputs("swap", "a", "legacy", "a", "gone", "a", "tweak", "a", "same", "a");
    String before = write(net, TOKEN, 1, old);
    String reviewed = upload("net", MIXED_PLAN, "").getString("data.id");
    String applied = upload("net", MIXED_PLAN, "verify=true&plan=" + reviewed).getString("data.id");
    String now = inputs("swap", "b", "adopted", "a", "tweak", "b", "fresh", "a", "same", "a");
    write(net, TOKEN, 2, now);
    link(applied, before, "", TOKEN, 201);

    JsonPath run = run(2);
    assertAll(
        () -> assertEquals("replace", op(run, "swap")),
        () -> assertEquals("import", op(run, "adopted")),
        () -> assertEquals("discard", op(run, "legacy")),
        () -> assertEquals("delete", op(run, "gone")),
        () -> assertEquals("update", op(run, "tweak")),
        () -> assertEquals("create", op(run, "fresh")),
        () ->
            assertEquals(
                List.of("input"),
                run.getList(
                    "changes.changed.find { it.name == 'terraform_data.swap' }.replaceReasons")),
        () ->
            assertEquals(
                "update-replace",
                run.getString(
                    "changes.changed.find { it.name == 'terraform_data.swap' }"
                        + ".properties.find { it.path == 'input' }.kind")),
        () -> assertEquals(1, run.getList("changes.unchanged").size()));
  }

  private static String op(JsonPath run, String name) {
    return run.getString("changes.changed.find { it.name == 'terraform_data." + name + "' }.op");
  }

  @Test
  void aForgetInAnEarlierSnapshotOfTheAppliedPlanIsStillAForget() throws Exception {
    String net = createWorkspace("net");
    String before = write(net, TOKEN, 1, terraformData("legacy", "gone"));
    String reviewed = upload("net", FORGET_PLAN, "").getString("data.id");
    String applied =
        upload("net", FORGET_PLAN, "verify=true&plan=" + reviewed).getString("data.id");
    // One apply persists two states; only the last is linked to the plan.
    String ws = "/tfe/api/v2/workspaces/" + net;
    as(TOKEN).post(ws + "/actions/lock").then().statusCode(200);
    put(net, TOKEN, 2, "[]");
    put(net, TOKEN, 3, terraformData("added"));
    as(TOKEN).post(ws + "/actions/unlock").then().statusCode(200);
    link(applied, before, "", TOKEN, 201);

    JsonPath first =
        JsonPath.from(
            console()
                .get("/api/pulumi/stacks/" + ORG + "/-/net/updates/2")
                .then()
                .statusCode(200)
                .extract()
                .asString());
    assertEquals(
        "discard",
        first.getString("changes.changed.find { it.name == 'terraform_data.legacy' }.op"));
    assertEquals(
        "delete", first.getString("changes.changed.find { it.name == 'terraform_data.gone' }.op"));
  }

  @Test
  void aWriteBeforeARestoreIsNotMatchedToThePlanOfTheWritesAfterIt() throws Exception {
    String net = createWorkspace("net");
    String first = write(net, TOKEN, 1, terraformData("legacy", "gone"));
    String reviewed = upload("net", FORGET_PLAN, "").getString("data.id");
    String applied =
        upload("net", FORGET_PLAN, "verify=true&plan=" + reviewed).getString("data.id");
    String lock = "/tfe/api/v2/workspaces/" + net + "/actions/";
    as(TOKEN).post(lock + "lock").then().statusCode(200);
    put(net, TOKEN, 2, "[]");
    String restored = rollback(net, TOKEN, first);
    put(net, TOKEN, 4, "[]");
    as(TOKEN).post(lock + "unlock").then().statusCode(200);
    link(applied, restored, "", TOKEN, 201);

    String legacy = "changes.changed.find { it.name == 'terraform_data.legacy' }.op";
    assertEquals("delete", run(2).getString(legacy));
    assertEquals("discard", run(4).getString(legacy));
  }

  @Test
  void activityLinksTheReviewAndRunDetailsIdentifyItsActor() {
    createWorkspace("net");
    String query = "repository=acme/infra&pull-request=7&commit=" + HEAD;
    String plan = upload("net", TofuPlanTest.PLAN, query).getString("data.id");
    JsonPath details = preview("-", "net", plan);
    String actor = details.getString("actor.principalId");
    assertNotNull(actor);
    JsonPath history =
        console()
            .get("/api/workspaces/" + ORG + "/-/net/updates")
            .then()
            .statusCode(200)
            .extract()
            .jsonPath();
    JsonPath stack =
        console()
            .get("/api/workspaces/" + ORG + "/-/net")
            .then()
            .statusCode(200)
            .extract()
            .jsonPath();
    assertEquals("acme/infra", stack.getString("lastUpdate.githubRepository"));
    assertEquals(HEAD, stack.getMap("lastUpdate.source").get("git.head"));
    assertEquals(actor, history.getString("updates[0].actor.principalId"));
    assertEquals("acme/infra", history.getString("updates[0].githubRepository"));
    assertEquals("7", history.getMap("updates[0].source").get("ci.pr.number"));
    assertEquals(HEAD, history.getMap("updates[0].source").get("git.head"));
    assertNull(history.get("updates[0].metadata"));
  }

  @Test
  void runsLinkTheirCiRunOnlyWhenItIsAnHttpsRunOnTheVcsHost() throws Exception {
    String net = createWorkspace("net");
    String ci = "run-url=" + encode(RUN) + "&workflow=deploy&job=plan";
    String plan = upload("net", TofuPlanTest.PLAN, ci).getString("data.id");
    JsonPath preview = preview("-", "net", plan);
    assertEquals("acme/infra", preview.getString("githubRepository"));
    assertEquals(RUN, preview.getString("ciRun.url"));
    assertEquals("deploy", preview.getString("ciRun.workflow"));
    assertEquals("plan", preview.getString("ciRun.job"));
    String report = upload("net", ROTATED, ci).getString("data.attributes.report");
    assertTrue(report.contains("[CI run](" + RUN + ")"), report);

    String[] rejected = {
      "http://github.com/acme/infra/actions/runs/42",
      "https://evil.example/acme/infra/actions/runs/42",
      "https://github.com/acme/infra/pulls/42",
      "https://user@github.com/acme/infra/actions/runs/42",
      "https://github.com/acme/infra/actions/runs/42?x=1",
      "https://github.com/acme/" + "r".repeat(600) + "/actions/runs/42"
    };
    for (int i = 0; i < rejected.length; i++) {
      // Each upload names its own commit, so none is a retry of another.
      String query = "commit=" + String.valueOf(i).repeat(40) + "&run-url=" + encode(rejected[i]);
      String id = upload("net", ROTATED, query + "&workflow=w").getString("data.id");
      assertNull(preview("-", "net", id).get("ciRun"), rejected[i]);
    }

    JsonPath drift =
        JsonPath.from(
            api()
                .contentType("application/json")
                .body(TofuPlanTest.REFRESH_ONLY_PLAN)
                .post(API + "net/drift-checks?" + ci)
                .then()
                .statusCode(201)
                .extract()
                .asString());
    assertEquals(RUN, preview("-", "net", drift.getString("data.id")).getString("ciRun.url"));

    String verified =
        upload("net", TofuPlanTest.PLAN, "verify=true&plan=" + plan).getString("data.id");
    write(net, TOKEN, 1);
    link(verified, "none", ci, TOKEN, 201);
    JsonPath run =
        JsonPath.from(
            console()
                .get("/api/pulumi/stacks/" + ORG + "/-/net/updates/1")
                .then()
                .statusCode(200)
                .extract()
                .asString());
    assertEquals(RUN, run.getString("ciRun.url"));
  }

  @Test
  void oneCiRunAppliesAReviewedPlan() {
    createWorkspace("net");
    String reviewed = upload("net", TofuPlanTest.PLAN, "").getString("data.id");
    String promote = "verify=true&plan=" + reviewed + "&run-url=";
    upload("net", TofuPlanTest.PLAN, promote + encode(RUN));
    // Another attempt of the same run may apply it; another run or a job without one may not.
    upload("net", TofuPlanTest.PLAN, promote + encode(RUN.replace("/attempts/2", "/attempts/3")));
    JsonPath other =
        upload("net", TofuPlanTest.PLAN, promote + encode(RUN.replace("/42/", "/43/")), 409);
    assertEquals("plan already approved", other.getString("errors[0].title"));
    assertEquals(
        "plan " + reviewed + " was approved for another CI run; record a new plan to apply it",
        other.getString("errors[0].detail"));
    upload("net", TofuPlanTest.PLAN, "verify=true&plan=" + reviewed, 409);
  }

  @Test
  void concurrentRunsCannotBothApproveAReviewedPlan() throws Exception {
    createWorkspace("net");
    String reviewed = upload("net", TofuPlanTest.PLAN, "").getString("data.id");
    ExecutorService pool = Executors.newFixedThreadPool(4);
    try {
      List<Future<Integer>> statuses = new ArrayList<>();
      for (int run = 100; run < 104; run++) {
        String url = encode("https://github.com/acme/infra/actions/runs/" + run);
        statuses.add(
            pool.submit(
                () ->
                    api()
                        .contentType("application/json")
                        .body(TofuPlanTest.PLAN)
                        .post(API + "net/plans?verify=true&plan=" + reviewed + "&run-url=" + url)
                        .statusCode()));
      }
      List<Integer> codes = new ArrayList<>();
      for (Future<Integer> status : statuses) {
        codes.add(status.get(60, TimeUnit.SECONDS));
      }
      codes.sort(null);
      assertEquals(List.of(201, 409, 409, 409), codes);
    } finally {
      pool.shutdownNow();
    }
  }

  @Test
  void anApplyLinksTheWritesItsLockMadeAfterThePriorState() throws Exception {
    String net = createWorkspace("net");
    String reviewed = upload("net", TofuPlanTest.PLAN, "").getString("data.id");
    String otherReviewed = upload("net", ROTATED, "").getString("data.id");
    String verified =
        upload("net", TofuPlanTest.PLAN, "verify=true&plan=" + reviewed).getString("data.id");
    String otherVerified =
        upload("net", ROTATED, "verify=true&plan=" + otherReviewed).getString("data.id");
    // This job's apply persists two snapshots under one lock; another job's apply follows it.
    String mine = write(net, TOKEN, 1, 2);
    write(net, TOKEN, 3);

    link(verified, "sv-" + UUID.randomUUID(), "", TOKEN, 422);
    link(verified, "", "", TOKEN, 422);
    assertEquals(2, link(verified, "none", "", TOKEN, 201).getInt("data.attributes.version"));
    assertEquals(3, link(otherVerified, mine, "", TOKEN, 201).getInt("data.attributes.version"));
  }

  @Test
  void aRestoreIsNeverLinkedAsAnApply() throws Exception {
    String net = createWorkspace("net");
    String lock = "/tfe/api/v2/workspaces/" + net + "/actions/";
    String reviewed = upload("net", TofuPlanTest.PLAN, "").getString("data.id");
    String verified =
        upload("net", TofuPlanTest.PLAN, "verify=true&plan=" + reviewed).getString("data.id");
    String first = write(net, TOKEN, 1);
    String second = write(net, TOKEN, 2);

    as(TOKEN).post(lock + "lock").then().statusCode(200);
    String restored = rollback(net, TOKEN, first);
    as(TOKEN).post(lock + "unlock").then().statusCode(200);
    assertEquals(
        "the write after the prior state version restored an earlier version",
        link(verified, second, "", TOKEN, 409).getString("errors[0].detail"));

    // A restore under the lock of an apply ends that apply's writes.
    as(TOKEN).post(lock + "lock").then().statusCode(200);
    put(net, TOKEN, 4);
    rollback(net, TOKEN, first);
    as(TOKEN).post(lock + "unlock").then().statusCode(200);
    assertEquals(4, link(verified, restored, "", TOKEN, 201).getInt("data.attributes.version"));
  }

  @Test
  void anApplyLinksItsLastSnapshotHoweverManyItPersists() throws Exception {
    String net = createWorkspace("net");
    String reviewed = upload("net", TofuPlanTest.PLAN, "").getString("data.id");
    String verified =
        upload("net", TofuPlanTest.PLAN, "verify=true&plan=" + reviewed).getString("data.id");
    UUID stackId = TofuIds.parseWorkspace(net).orElseThrow();
    String ws = "/tfe/api/v2/workspaces/" + net;
    as(TOKEN).post(ws + "/actions/lock").then().statusCode(200);
    put(net, TOKEN, 1);
    // Seeded through the writer: 1,000 HTTP writes take seconds, and the lookup reads only them.
    requiringNew()
        .run(
            () -> {
              for (int serial = 2; serial <= 1000; serial++) {
                byte[] state = state(serial, "[]");
                writer.write(
                    stackId,
                    ownerId,
                    null,
                    null,
                    new TofuStateWriter.Metadata(
                        serial, LINEAGE, TerraformStates.md5(state), false, "OpenTofu 1.9.0"),
                    state,
                    null);
              }
            });
    put(net, TOKEN, 1001);
    as(TOKEN).post(ws + "/actions/unlock").then().statusCode(200);
    assertEquals(1001, link(verified, "none", "", TOKEN, 201).getInt("data.attributes.version"));
  }

  @Test
  void aRefusedCheckIsNeverLinked() throws Exception {
    String net = createWorkspace("net");
    String reviewed = upload("net", TofuPlanTest.PLAN, "").getString("data.id");
    String differs =
        upload("net", ROTATED, "verify=true&plan=" + reviewed, 409).getString("data.id");
    String unreviewed =
        upload("net", TofuPlanTest.PLAN, "verify=true&pull-request=9", 409).getString("data.id");
    write(net, TOKEN, 1);
    for (String plan : List.of(differs, unreviewed)) {
      JsonPath refused = link(plan, "none", "", TOKEN, 409);
      assertEquals(
          "the plan was refused when it was checked against the reviewed plan",
          refused.getString("errors[0].detail"));
    }
  }

  @Test
  void aPullRequestPlanIsAppliedThroughItsPullRequestNotPromoted() {
    createWorkspace("net");
    String plan =
        upload("net", TofuPlanTest.PLAN, "pull-request=7&commit=" + HEAD).getString("data.id");
    JsonPath refused = upload("net", TofuPlanTest.PLAN, "verify=true&plan=" + plan, 409);
    assertEquals(
        "plan " + plan + " was reviewed on pull request #7; apply it through the pull request",
        refused.getString("errors[0].detail"));
  }

  @Test
  void theSamePlanOnTwoPullRequestsIsRecordedForEach() {
    createWorkspace("net");
    String seven =
        upload("net", TofuPlanTest.PLAN, "pull-request=7&commit=" + HEAD).getString("data.id");
    String eight =
        upload("net", TofuPlanTest.PLAN, "pull-request=8&commit=" + HEAD).getString("data.id");
    assertNotEquals(seven, eight);
    assertEquals(
        seven,
        upload("net", TofuPlanTest.PLAN, "pull-request=7&commit=" + HEAD).getString("data.id"));
  }

  @Test
  void concurrentLinksLinkAReviewedPlanToOneApply() throws Exception {
    String net = createWorkspace("net");
    String reviewed = upload("net", TofuPlanTest.PLAN, "").getString("data.id");
    String verified =
        upload("net", TofuPlanTest.PLAN, "verify=true&plan=" + reviewed).getString("data.id");
    String first = write(net, TOKEN, 1);
    write(net, TOKEN, 2);
    ExecutorService pool = Executors.newFixedThreadPool(2);
    try {
      List<Future<Integer>> statuses = new ArrayList<>();
      for (String prior : List.of("none", first)) {
        statuses.add(
            pool.submit(
                () ->
                    as(TOKEN)
                        .post(API + "net/plans/" + verified + "/apply?prior-state-version=" + prior)
                        .statusCode()));
      }
      List<Integer> codes = new ArrayList<>();
      for (Future<Integer> status : statuses) {
        codes.add(status.get(60, TimeUnit.SECONDS));
      }
      codes.sort(null);
      assertEquals(List.of(201, 409), codes);
    } finally {
      pool.shutdownNow();
    }
  }

  @Test
  void onlyTheRunThatCheckedAPlanLinksIt() throws Exception {
    String net = createWorkspace("net");
    String reviewed = upload("net", TofuPlanTest.PLAN, "").getString("data.id");
    String verified =
        upload("net", TofuPlanTest.PLAN, "verify=true&plan=" + reviewed + "&run-url=" + encode(RUN))
            .getString("data.id");
    write(net, TOKEN, 1);
    JsonPath other =
        link(verified, "none", "run-url=" + encode(RUN.replace("/42/", "/43/")), TOKEN, 409);
    assertEquals("the plan was recorded by another CI run", other.getString("errors[0].detail"));
    link(verified, "none", "", TOKEN, 409);
    String retried = RUN.replace("/attempts/2", "/attempts/5");
    link(verified, "none", "run-url=" + encode(retried), TOKEN, 201);
  }

  @Test
  void aPullRequestPlanIsCheckedOnlyAgainstItsOwnRepository() {
    createWorkspace("net");
    upload("net", TofuPlanTest.PLAN, "pull-request=7&repository=acme/infra");
    JsonPath other =
        upload("net", TofuPlanTest.PLAN, "verify=true&pull-request=7&repository=acme/other", 409);
    assertEquals("no plan was reviewed on pull request #7", other.getString("errors[0].detail"));
    upload("net", TofuPlanTest.PLAN, "verify=true&pull-request=7", 409);
    upload("net", TofuPlanTest.PLAN, "verify=true&pull-request=7&repository=acme/infra");
  }

  @Test
  void aPullRequestPlanIsCheckedOnItsOwnHostAndRunEvenWithoutAConnection() {
    createWorkspace("net");
    upload("net", TofuPlanTest.PLAN, "pull-request=7&repository=acme/infra");
    String check = "verify=true&pull-request=7&repository=acme/infra&vcs-host=";
    JsonPath elsewhere = upload("net", TofuPlanTest.PLAN, check + "ghe.acme.test", 409);
    assertEquals(
        "no plan was reviewed on pull request #7", elsewhere.getString("errors[0].detail"));
    // The run is not linked on a host without a connection, but a retry is still the same run.
    for (String host : List.of("ghe.acme.test", "ghe.acme.test:8443")) {
      upload(
          "net",
          TofuPlanTest.PLAN,
          "pull-request=7&commit=" + HEAD + "&repository=acme/infra&vcs-host=" + host);
      String run = "https://" + host + "/acme/infra/actions/runs/5/attempts/1";
      String before = check + host + "&head=" + HEAD + "&run-url=";
      upload("net", TofuPlanTest.PLAN, before + encode(run));
      upload("net", TofuPlanTest.PLAN, before + encode(run.replace("/attempts/1", "/attempts/2")));
      upload("net", TofuPlanTest.PLAN, before + encode(run.replace("/runs/5/", "/runs/6/")), 409);
    }
    upload("net", TofuPlanTest.PLAN, check + "ghe.other.test", 409);
  }

  @Test
  void anApprovalBeforeMergeDoesNotHoldBackTheMerge() {
    createWorkspace("net");
    upload("net", TofuPlanTest.PLAN, "pull-request=7&commit=" + HEAD);
    String check = "verify=true&pull-request=7&run-url=";
    upload("net", TofuPlanTest.PLAN, check + encode(RUN) + "&head=" + HEAD);
    String other = encode(RUN.replace("/42/", "/43/"));
    upload("net", TofuPlanTest.PLAN, check + other + "&head=" + HEAD, 409);
    upload("net", TofuPlanTest.PLAN, check + other);
  }

  @Test
  void aNewRunRecordsANewPlanForTheSameChanges() {
    createWorkspace("net");
    String query = "commit=" + HEAD + "&run-url=";
    String first = upload("net", TofuPlanTest.PLAN, query + encode(RUN)).getString("data.id");
    String retried = RUN.replace("/attempts/2", "/attempts/3");
    assertEquals(
        first, upload("net", TofuPlanTest.PLAN, query + encode(retried)).getString("data.id"));
    String next = RUN.replace("/42/", "/43/");
    assertNotEquals(
        first, upload("net", TofuPlanTest.PLAN, query + encode(next)).getString("data.id"));
  }

  @Test
  void aCheckOfAPlanWithoutChangesClaimsNothing() {
    createWorkspace("net");
    String reviewed = upload("net", TofuPlanTest.NO_CHANGES, "").getString("data.id");
    String promote = "verify=true&plan=" + reviewed + "&run-url=";
    upload("net", TofuPlanTest.NO_CHANGES, promote + encode(RUN));
    upload("net", TofuPlanTest.NO_CHANGES, promote + encode(RUN.replace("/42/", "/43/")));
  }

  @Test
  void aPulumiRunLinksTheCiRunTheCliReported() {
    StackRef stack = db.seedStack(ORG, "app", "dev");
    UUID linked = pulumiPreview(stack, "https://github.com/acme/app/actions/runs/7");
    UUID other = pulumiPreview(stack, "https://ci.example/builds/7");

    JsonPath preview = preview("app", "dev", linked.toString());
    assertEquals("https://github.com/acme/app/actions/runs/7", preview.getString("ciRun.url"));
    assertEquals("GitHub Actions", preview.getString("ciRun.system"));
    assertEquals("acme/app", preview.getString("githubRepository"));
    assertNull(preview("app", "dev", other.toString()).get("githubRepository"));
    assertNull(preview("app", "dev", other.toString()).get("ciRun"));
  }

  @Test
  void githubLinksRequireARepositoryOnGitHub() {
    Map<String, Object> tags =
        Map.of("vcs:kind", "github.com", "vcs:owner", "acme", "vcs:repo", "infra");
    assertEquals("acme/infra", CiRunLinks.githubRepository(tags, null));
    assertEquals(
        "acme/app",
        CiRunLinks.githubRepository(Map.of("gitHub:owner", "acme", "gitHub:repo", "app"), null));
    for (String repo : List.of(".", "..", "a/b", "repo?redirect", "repo#fragment")) {
      assertNull(
          CiRunLinks.githubRepository(
              Map.of("vcs:kind", "github.com", "vcs:owner", "acme", "vcs:repo", repo), null));
    }
  }

  @Test
  void aRunUrlIsRebuiltFromAGitHubActionsRunOnAnAllowedHost() {
    Set<String> hosts = Set.of("github.com");
    assertEquals(
        Optional.of(URI.create("https://github.com/acme/infra/actions/runs/42")),
        CiRunLinks.parse("https://GitHub.com:443/acme/infra/actions/runs/42", hosts));
    assertEquals(
        Optional.empty(),
        CiRunLinks.parse("https://github.com/acme/infra/actions/runs/42#x", hosts));
    assertEquals(
        Optional.empty(),
        CiRunLinks.parse("https://github.com:8443/acme/infra/actions/runs/42", hosts));
    assertEquals(Optional.empty(), CiRunLinks.parse("javascript:alert(1)", hosts));
    assertEquals(
        Optional.empty(), CiRunLinks.parse("https://github.com/acme/../actions/runs/42", hosts));
    assertEquals(
        Optional.empty(), CiRunLinks.parse("https://github.com/acme/./actions/runs/42", hosts));
  }

  private UUID pulumiPreview(StackRef stack, String url) {
    return requiringNew()
        .call(
            () -> {
              StackUpdate update = new StackUpdate();
              update.stackId = stack.stackId();
              update.dryRun = true;
              update.version = 0;
              update.kind = StackUpdate.Kind.PREVIEW;
              update.status = StackUpdate.Status.SUCCEEDED;
              update.startedAt = Instant.now();
              update.endedAt = update.startedAt;
              update.metadata =
                  Map.of(
                      "environment",
                      Map.of(CiRunLinks.URL, url, CiRunLinks.SYSTEM, "GitHub Actions"));
              update.persistAndFlush();
              return update.id;
            });
  }

  private JsonPath preview(String project, String stack, String id) {
    return JsonPath.from(
        console()
            .get("/api/pulumi/stacks/" + ORG + "/" + project + "/" + stack + "/previews/" + id)
            .then()
            .statusCode(200)
            .extract()
            .asString());
  }

  private static JsonPath upload(String workspace, String plan, String query) {
    return upload(workspace, plan, query, 201);
  }

  private static JsonPath upload(String workspace, String plan, String query, int status) {
    return JsonPath.from(
        api()
            .contentType("application/json")
            .body(plan)
            .post(API + workspace + "/plans?cli=opentofu&" + query)
            .then()
            .statusCode(status)
            .extract()
            .asString());
  }

  // The prior state version is the one the apply started from, or none.
  private static JsonPath link(String plan, String prior, String query, String token, int status) {
    String params = "prior-state-version=" + prior + (query.isEmpty() ? "" : "&" + query);
    return JsonPath.from(
        as(token)
            .post(API + "net/plans/" + plan + "/apply?" + params)
            .then()
            .statusCode(status)
            .extract()
            .asString());
  }

  private static String createWorkspace(String name) {
    return JsonPath.from(
            api()
                .contentType("application/vnd.api+json")
                .body(
                    Map.of(
                        "data", Map.of("type", "workspaces", "attributes", Map.of("name", name))))
                .post("/tfe/api/v2/organizations/" + ORG + "/workspaces")
                .then()
                .statusCode(201)
                .extract()
                .asString())
        .getString("data.id");
  }

  // An apply as the token's identity: lock, write each serial, unlock; returns the last version.
  private static String write(String workspace, String token, int... serials) throws Exception {
    String ws = "/tfe/api/v2/workspaces/" + workspace;
    as(token).post(ws + "/actions/lock").then().statusCode(200);
    String version = null;
    for (int serial : serials) {
      version = put(workspace, token, serial);
    }
    as(token).post(ws + "/actions/unlock").then().statusCode(200);
    return version;
  }

  // An apply that writes one state holding a single terraform_data resource named name.
  private static String write(String workspace, String token, int serial, String resources)
      throws Exception {
    String ws = "/tfe/api/v2/workspaces/" + workspace;
    as(token).post(ws + "/actions/lock").then().statusCode(200);
    String version = put(workspace, token, serial, resources);
    as(token).post(ws + "/actions/unlock").then().statusCode(200);
    return version;
  }

  private JsonPath run(int version) {
    return JsonPath.from(
        console()
            .get("/api/pulumi/stacks/" + ORG + "/-/net/updates/" + version)
            .then()
            .statusCode(200)
            .extract()
            .asString());
  }

  // Resources named and valued in turn: terraform_data.<name> with that input.
  private static String inputs(String... namesAndInputs) {
    List<String> resources = new ArrayList<>();
    for (int i = 0; i < namesAndInputs.length; i += 2) {
      resources.add(
          """
          {"mode": "managed", "type": "terraform_data", "name": "%s",
           "provider": "provider[\\"terraform.io/builtin/terraform\\"]",
           "instances": [{"schema_version": 0,
                          "attributes": {"id": "x", "input": "%s"}}]}"""
              .formatted(namesAndInputs[i], namesAndInputs[i + 1]));
    }
    return "[" + String.join(",", resources) + "]";
  }

  private static String terraformData(String... names) {
    return Arrays.stream(names)
        .map(
            name ->
                """
                {"mode": "managed", "type": "terraform_data", "name": "%s",
                 "provider": "provider[\\"terraform.io/builtin/terraform\\"]",
                 "instances": [{"schema_version": 0, "attributes": {"id": "x"}}]}"""
                    .formatted(name))
        .collect(Collectors.joining(",", "[", "]"));
  }

  private static byte[] state(int serial, String resources) {
    return ("{\"version\": 4, \"terraform_version\": \"1.9.0\", \"serial\": %d,"
            + " \"lineage\": \"%s\", \"outputs\": {}, \"resources\": %s}")
        .formatted(serial, LINEAGE, resources)
        .getBytes(StandardCharsets.UTF_8);
  }

  // One state write under a lock the token already holds; returns the state version id.
  private static String put(String workspace, String token, int serial) throws Exception {
    return put(workspace, token, serial, "[]");
  }

  private static String put(String workspace, String token, int serial, String resources)
      throws Exception {
    byte[] state = state(serial, resources);
    return as(token)
        .contentType("application/vnd.api+json")
        .body(TerraformStates.stateVersion(state, serial, LINEAGE, false, Map.of()))
        .post("/tfe/api/v2/workspaces/" + workspace + "/state-versions")
        .then()
        .statusCode(201)
        .extract()
        .path("data.id");
  }

  // HCP Terraform's rollback to state version source, under a lock the token already holds.
  private static String rollback(String workspace, String token, String source) {
    Map<String, Object> relationship =
        Map.of("data", Map.of("type", "state-versions", "id", source));
    return as(token)
        .contentType("application/vnd.api+json")
        .body(
            Map.of(
                "data",
                Map.of(
                    "type",
                    "state-versions",
                    "relationships",
                    Map.of("rollback-state-version", relationship))))
        .patch("/tfe/api/v2/workspaces/" + workspace + "/state-versions")
        .then()
        .statusCode(201)
        .extract()
        .path("data.id");
  }

  private static RequestSpecification api() {
    return as(TOKEN);
  }

  // Queries are built already encoded.
  private static RequestSpecification as(String token) {
    return given().urlEncodingEnabled(false).header("Authorization", "Bearer " + token);
  }

  private RequestSpecification console() {
    return given().cookie(COOKIE, cookie).when();
  }

  private static String encode(String value) {
    return URLEncoder.encode(value, StandardCharsets.UTF_8);
  }
}
