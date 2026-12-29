package app.statedb.app.console;

import static app.statedb.app.console.LocalGlassTestSupport.COOKIE;
import static app.statedb.app.console.LocalGlassTestSupport.PASSWORD;
import static app.statedb.app.console.LocalGlassTestSupport.login;
import static app.statedb.app.console.OidcConsoleSessionFixture.loginAs;
import static io.quarkus.narayana.jta.QuarkusTransaction.requiringNew;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.hasItems;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.statedb.app.DatabaseTest;
import app.statedb.app.audit.AccessRows;
import app.statedb.persistence.audit.AuditAction;
import app.statedb.persistence.audit.AuditActor;
import app.statedb.persistence.audit.AuditClient;
import app.statedb.persistence.audit.AuditDetail;
import app.statedb.persistence.audit.AuditEvent;
import app.statedb.persistence.audit.AuditTarget;
import app.statedb.persistence.audit.DataAccessAction;
import app.statedb.persistence.audit.DataAccessLog;
import app.statedb.persistence.identity.OrgMember;
import app.statedb.persistence.identity.User;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.oidc.server.OidcWiremockTestResource;
import io.restassured.http.Cookie;
import io.restassured.path.json.JsonPath;
import io.restassured.specification.RequestSpecification;
import jakarta.inject.Inject;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Owners read their organization's audit log; site administrators read every organization's. */
@QuarkusTest
@QuarkusTestResource(OidcWiremockTestResource.class)
class AuditReadTest extends DatabaseTest {
  private static final String ORG = "audit-read-org";
  private static final String OTHER_ORG = "audit-read-other";

  @Inject DataAccessLog dataAccess;

  private UUID orgId;
  private UUID otherOrgId;
  private UUID reader;
  private UUID devStack;

  @BeforeEach
  void seed() {
    orgId = db.seedOrg(ORG);
    otherOrgId = db.seedOrg(OTHER_ORG);
    record(orgId, ORG, AuditAction.STACK_RENAME, "app/dev", 2);
    record(orgId, ORG, AuditAction.LOCK_FORCE_UNLOCK, "app/prod", 1);
    record(otherOrgId, OTHER_ORG, AuditAction.STACK_RENAME, "other/dev", 1);
    reader = requiringNew().call(() -> user("audit-reader").id);
    devStack = UUID.randomUUID();
    read(orgId, ORG, devStack, "app/dev", DataAccessAction.STATE_EXPORT, "oidc_cli_token", 0);
    read(orgId, ORG, devStack, "app/dev", DataAccessAction.SECRETS_DECRYPT, "oidc_cli_token", 3);
    read(
        orgId,
        ORG,
        UUID.randomUUID(),
        "app/prod",
        DataAccessAction.STATE_EXPORT,
        "console_session",
        0);
    read(
        otherOrgId,
        OTHER_ORG,
        UUID.randomUUID(),
        "other/dev",
        DataAccessAction.STATE_DOWNLOAD,
        "service_account_token",
        0);
  }

  @Test
  void membersCannotReadTheAuditLog() {
    Cookie session = loginAs(ORG, OrgMember.Role.member);
    as(session).get("/api/orgs/" + ORG + "/audit").then().statusCode(403);
    as(session).get("/api/orgs/" + ORG + "/audit/access").then().statusCode(403);
    as(session).get("/api/admin/audit").then().statusCode(403);
    as(session).get("/api/admin/audit/access").then().statusCode(403);
  }

  @Test
  void ownersReadOnlyTheirOrganization() {
    Cookie session = loginAs(ORG, OrgMember.Role.owner);
    as(session)
        .get("/api/orgs/" + ORG + "/audit")
        .then()
        .statusCode(200)
        .body("total", is(3))
        .body("events", hasSize(3))
        .body("events.org", everyItem(is(ORG)))
        .body("nextCursor", nullValue());
    as(session)
        .queryParam("action", AuditAction.LOCK_FORCE_UNLOCK.wire())
        .get("/api/orgs/" + ORG + "/audit")
        .then()
        .statusCode(200)
        .body("total", is(1))
        .body("events[0].targetName", is("app/prod"));
    as(session).get("/api/orgs/" + OTHER_ORG + "/audit").then().statusCode(403);
    as(session).get("/api/admin/audit").then().statusCode(403);

    as(session)
        .get("/api/orgs/" + ORG + "/audit/access")
        .then()
        .statusCode(200)
        .body("total", is(3))
        .body("rows.org", everyItem(is(ORG)))
        .body("pageSize", is(50));
    as(session)
        .queryParam("targetId", devStack.toString())
        .queryParam("action", DataAccessAction.SECRETS_DECRYPT.wire())
        .get("/api/orgs/" + ORG + "/audit/access")
        .then()
        .statusCode(200)
        .body("total", is(1))
        .body("rows[0].targetName", is("app/dev"))
        .body("rows[0].requestCount", is(1))
        .body("rows[0].itemCount", is(3))
        .body("rows[0].clientIps", contains("203.0.113.7"))
        .body("rows[0].actorName", is("audit-reader@example.com"));
    as(session).get("/api/orgs/" + OTHER_ORG + "/audit/access").then().statusCode(403);
    as(session).get("/api/admin/audit/access").then().statusCode(403);
  }

  @Test
  void siteAdministratorsReadAndFilterEveryOrganization() {
    admin()
        .queryParam("action", AuditAction.STACK_RENAME.wire())
        .get("/api/admin/audit")
        .then()
        .statusCode(200)
        .body("total", is(3))
        .body("events.org", hasItems(ORG, OTHER_ORG));
    admin()
        .queryParam("org", OTHER_ORG)
        .get("/api/admin/audit")
        .then()
        .statusCode(200)
        .body("total", is(1))
        .body("events[0].targetName", is("other/dev"));
    admin()
        .queryParam("target", "PROD")
        .get("/api/admin/audit")
        .then()
        .statusCode(200)
        .body("total", is(1));
    admin()
        .queryParam("from", Instant.now().plusSeconds(3600).toString())
        .get("/api/admin/audit")
        .then()
        .statusCode(200)
        .body("total", is(0));
    admin().queryParam("action", "state.nope").get("/api/admin/audit").then().statusCode(400);
    admin().queryParam("cursor", "not-a-cursor").get("/api/admin/audit").then().statusCode(400);
    admin().get("/api/orgs/" + OTHER_ORG + "/audit").then().statusCode(200).body("total", is(1));
  }

  @Test
  void siteAdministratorsReadAndFilterAccessInEveryOrganization() {
    admin()
        .get("/api/admin/audit/access")
        .then()
        .statusCode(200)
        .body("total", is(4))
        .body("rows.org", hasItems(ORG, OTHER_ORG));
    admin()
        .queryParam("org", OTHER_ORG)
        .get("/api/admin/audit/access")
        .then()
        .statusCode(200)
        .body("total", is(1))
        .body("rows[0].action", is("state.download"));
    admin()
        .queryParam("credential", "console_session")
        .get("/api/admin/audit/access")
        .then()
        .statusCode(200)
        .body("total", is(1))
        .body("rows[0].targetName", is("app/prod"));
    admin()
        .queryParam("actor", "AUDIT-READER")
        .queryParam("target", "dev")
        .get("/api/admin/audit/access")
        .then()
        .statusCode(200)
        .body("total", is(3));
    admin()
        .queryParam("from", Instant.now().plusSeconds(3600).toString())
        .get("/api/admin/audit/access")
        .then()
        .statusCode(200)
        .body("total", is(0));
    admin()
        .queryParam("to", Instant.now().minusSeconds(3600).toString())
        .get("/api/admin/audit/access")
        .then()
        .statusCode(200)
        .body("total", is(0));
    admin()
        .queryParam("action", AuditAction.STACK_RENAME.wire())
        .get("/api/admin/audit/access")
        .then()
        .statusCode(400);
    admin()
        .queryParam("credential", "password")
        .get("/api/admin/audit/access")
        .then()
        .statusCode(400);
    admin()
        .queryParam("cursor", "not-a-cursor")
        .get("/api/admin/audit/access")
        .then()
        .statusCode(400);
  }

  @Test
  void accessTimeFiltersMatchRowsWhoseBucketOverlapsTheRange() throws Exception {
    AccessRows.awaitFreshBucket(em);
    UUID target = UUID.randomUUID();
    read(orgId, ORG, target, "app/late", DataAccessAction.STATE_EXPORT, "oidc_cli_token", 0);
    // After the read but inside its bucket, which awaitFreshBucket leaves at least 30s of.
    Instant afterRead = Instant.now().plusSeconds(5);
    admin()
        .queryParam("targetId", target.toString())
        .queryParam("from", afterRead.toString())
        .get("/api/admin/audit/access")
        .then()
        .statusCode(200)
        .body("total", is(1));
    admin()
        .queryParam("targetId", target.toString())
        .queryParam("from", afterRead.plus(DataAccessLog.BUCKET).toString())
        .get("/api/admin/audit/access")
        .then()
        .statusCode(200)
        .body("total", is(0));
  }

  @Test
  void accessPagesStayStableWhileReadsUpdateTheirRows() throws Exception {
    AccessRows.awaitFreshBucket(em);
    List<UUID> targets = new ArrayList<>();
    for (int i = 0; i < 55; i++) {
      targets.add(UUID.randomUUID());
      read(
          orgId,
          ORG,
          targets.getLast(),
          "bulk/" + i,
          DataAccessAction.STATE_DOWNLOAD,
          "oidc_cli_token",
          0);
    }
    JsonPath first =
        admin()
            .queryParam("action", DataAccessAction.STATE_DOWNLOAD.wire())
            .queryParam("org", ORG)
            .get("/api/admin/audit/access")
            .then()
            .statusCode(200)
            .body("total", is(55))
            .body("rows", hasSize(50))
            .extract()
            .jsonPath();
    // Every row is read again, so a page keyed on the last read would reorder all of them.
    for (int i = 0; i < 55; i++) {
      read(
          orgId,
          ORG,
          targets.get(i),
          "bulk/" + i,
          DataAccessAction.STATE_DOWNLOAD,
          "oidc_cli_token",
          0);
    }
    JsonPath second =
        admin()
            .queryParam("action", DataAccessAction.STATE_DOWNLOAD.wire())
            .queryParam("org", ORG)
            .queryParam("cursor", first.getString("nextCursor"))
            .get("/api/admin/audit/access")
            .then()
            .statusCode(200)
            .body("rows", hasSize(5))
            .body("rows.requestCount", everyItem(is(2)))
            .body("nextCursor", nullValue())
            .extract()
            .jsonPath();
    Set<String> ids = new HashSet<>(first.getList("rows.id"));
    ids.addAll(second.getList("rows.id"));
    assertEquals(55, ids.size());
  }

  @Test
  void accessPagesFollowTheCursorNewestBucketFirst() {
    for (int i = 0; i < 55; i++) {
      read(
          orgId,
          ORG,
          UUID.randomUUID(),
          "bulk/" + i,
          DataAccessAction.STATE_DOWNLOAD,
          "oidc_cli_token",
          0);
    }
    JsonPath first =
        admin()
            .queryParam("action", DataAccessAction.STATE_DOWNLOAD.wire())
            .queryParam("org", ORG)
            .get("/api/admin/audit/access")
            .then()
            .statusCode(200)
            .body("total", is(55))
            .body("rows", hasSize(50))
            .extract()
            .jsonPath();
    JsonPath second =
        admin()
            .queryParam("action", DataAccessAction.STATE_DOWNLOAD.wire())
            .queryParam("org", ORG)
            .queryParam("cursor", first.getString("nextCursor"))
            .get("/api/admin/audit/access")
            .then()
            .statusCode(200)
            .body("rows", hasSize(5))
            .body("nextCursor", nullValue())
            .extract()
            .jsonPath();
    Set<String> ids = new HashSet<>(first.getList("rows.id"));
    ids.addAll(second.getList("rows.id"));
    assertEquals(55, ids.size());
    List<String> buckets = first.getList("rows.bucketStart");
    for (int i = 1; i < buckets.size(); i++) {
      assertTrue(
          Instant.parse(buckets.get(i - 1)).compareTo(Instant.parse(buckets.get(i))) >= 0,
          "newest bucket first");
    }
  }

  @Test
  void pagesFollowTheCursorNewestFirst() {
    record(orgId, ORG, AuditAction.STACK_DELETE, "app/old", 55);
    JsonPath first =
        admin()
            .queryParam("action", AuditAction.STACK_DELETE.wire())
            .get("/api/admin/audit")
            .then()
            .statusCode(200)
            .body("total", is(55))
            .body("events", hasSize(50))
            .body("nextCursor", notNullValue())
            .extract()
            .jsonPath();
    JsonPath second =
        admin()
            .queryParam("action", AuditAction.STACK_DELETE.wire())
            .queryParam("cursor", first.getString("nextCursor"))
            .get("/api/admin/audit")
            .then()
            .statusCode(200)
            .body("events", hasSize(5))
            .body("nextCursor", nullValue())
            .extract()
            .jsonPath();
    Set<String> ids = new HashSet<>(first.getList("events.id"));
    ids.addAll(second.getList("events.id"));
    assertEquals(55, ids.size());
    List<String> times = first.getList("events.createdAt");
    for (int i = 1; i < times.size(); i++) {
      assertTrue(
          Instant.parse(times.get(i - 1)).compareTo(Instant.parse(times.get(i))) >= 0,
          "newest first");
    }
  }

  @Test
  void targetSearchesMatchWildcardCharactersLiterally() {
    for (String target : List.of("my_app", "myXapp", "100%", "1000", "a\\b", "ab")) {
      record(orgId, ORG, AuditAction.STACK_DELETE, target, 1);
      read(
          orgId,
          ORG,
          UUID.randomUUID(),
          target,
          DataAccessAction.STATE_DOWNLOAD,
          "oidc_cli_token",
          0);
    }
    for (String target : List.of("my_app", "100%", "a\\b")) {
      admin()
          .queryParam("target", target)
          .get("/api/admin/audit")
          .then()
          .statusCode(200)
          .body("total", is(1))
          .body("events.targetName", contains(target));
      admin()
          .queryParam("target", target)
          .get("/api/admin/audit/access")
          .then()
          .statusCode(200)
          .body("total", is(1))
          .body("rows.targetName", contains(target));
    }
  }

  @Test
  void actorSearchesMatchUnderscoresLiterally() {
    actAs("a_b", "Under_Score", "actor/literal");
    actAs("axb", "UnderXScore", "actor/wildcard");
    // The first term matches only an email, the second only a display name.
    for (String actor : List.of("a_b@example.com", "under_score")) {
      admin()
          .queryParam("actor", actor)
          .get("/api/admin/audit")
          .then()
          .statusCode(200)
          .body("total", is(1))
          .body("events.targetName", contains("actor/literal"));
      admin()
          .queryParam("actor", actor)
          .get("/api/admin/audit/access")
          .then()
          .statusCode(200)
          .body("total", is(1))
          .body("rows.targetName", contains("actor/literal"));
    }
  }

  private static void record(UUID orgId, String org, AuditAction action, String target, int n) {
    requiringNew()
        .run(
            () -> {
              for (int i = 0; i < n; i++) {
                AuditEvent event = new AuditEvent();
                event.orgId = orgId;
                event.orgName = org;
                event.action = action.wire();
                event.outcome = AuditEvent.Outcome.succeeded;
                event.targetKind = AuditEvent.TargetKind.stack;
                event.targetId = UUID.randomUUID();
                event.targetName = target;
                event.detail = AuditDetail.of();
                event.persist();
              }
            });
  }

  private void read(
      UUID org,
      String orgName,
      UUID target,
      String targetName,
      DataAccessAction action,
      String credential,
      int items) {
    requiringNew()
        .run(
            () ->
                dataAccess.upsert(
                    new AuditActor(reader, null, credential),
                    action,
                    new AuditTarget(AuditEvent.TargetKind.stack, target, targetName, org, orgName),
                    items,
                    null,
                    new AuditClient.Info("203.0.113.7", "pulumi-cli/1")));
  }

  private void actAs(String sub, String displayName, String targetName) {
    requiringNew()
        .run(
            () -> {
              User user = user(sub);
              user.displayName = displayName;
              AuditEvent event = new AuditEvent();
              event.orgId = orgId;
              event.orgName = ORG;
              event.action = AuditAction.STACK_RENAME.wire();
              event.outcome = AuditEvent.Outcome.succeeded;
              event.actorUserId = user.id;
              event.targetKind = AuditEvent.TargetKind.stack;
              event.targetId = UUID.randomUUID();
              event.targetName = targetName;
              event.detail = AuditDetail.of();
              event.persist();
              dataAccess.upsert(
                  new AuditActor(user.id, null, "oidc_cli_token"),
                  DataAccessAction.STATE_DOWNLOAD,
                  new AuditTarget(
                      AuditEvent.TargetKind.stack, event.targetId, targetName, orgId, ORG),
                  0,
                  null,
                  new AuditClient.Info("203.0.113.7", "pulumi-cli/1"));
            });
  }

  private static User user(String sub) {
    User user = new User();
    user.iss = "https://idp.example";
    user.sub = sub;
    user.email = sub + "@example.com";
    user.displayName = sub;
    user.persist();
    return user;
  }

  private static RequestSpecification as(Cookie session) {
    return given().cookie(session.getName(), session.getValue()).when();
  }

  private static RequestSpecification admin() {
    String cookie = login(PASSWORD).statusCode(200).extract().cookie(COOKIE);
    return given().cookie(COOKIE, cookie).when();
  }
}
