package app.statedb.app.console;

import static app.statedb.app.console.OidcConsoleSessionFixture.loginAs;
import static io.quarkus.narayana.jta.QuarkusTransaction.requiringNew;
import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import app.statedb.app.DatabaseTest;
import app.statedb.persistence.identity.OrgMember;
import app.statedb.persistence.identity.User;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.oidc.server.OidcWiremockTestResource;
import io.restassured.http.Cookie;
import io.restassured.response.Response;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * End-to-end console lifecycle of a CI service account: an org owner mints one from their SSO
 * session, the returned token drives the Pulumi surface, and revoking kills it. Session
 * establishment mirrors {@link CliLoginFlowTest}.
 */
@QuarkusTest
@QuarkusTestResource(OidcWiremockTestResource.class)
class ServiceAccountsResourceTest extends DatabaseTest {

  private static final String ORG = "svc-console-org";
  private static final String SA_PATH = "/api/orgs/" + ORG + "/service-accounts";

  @BeforeEach
  void seed() {
    db.seedOrg(ORG, "Service Console Test");
  }

  @Test
  void ownerMintsListsAndRevokes() {
    Cookie session = establishSession(OrgMember.Role.owner);

    // Mint: the raw token appears exactly once, in this response.
    Response created =
        given()
            .cookie(session.getName(), session.getValue())
            .contentType("application/json")
            .body(
                Map.of(
                    "name",
                    "GitHub Actions deploy",
                    "expiresInDays",
                    90,
                    "accessProfile",
                    "stack-lifecycle"))
            .when()
            .post(SA_PATH);
    created.then().statusCode(200);
    String accountId = created.path("id");
    String token = created.path("token");
    assertNotNull(token, "create response carries the raw token");
    created.then().body("accessProfile", org.hamcrest.Matchers.equalTo("stack-lifecycle"));

    // The minted token drives the Pulumi surface.
    given()
        .header("Authorization", "token " + token)
        .when()
        .get("/pulumi/api/user")
        .then()
        .statusCode(200)
        .body("githubLogin", org.hamcrest.Matchers.equalTo("GitHub Actions deploy"));

    given()
        .cookie(session.getName(), session.getValue())
        .when()
        .get(SA_PATH)
        .then()
        .statusCode(200)
        .body("size()", org.hamcrest.Matchers.is(1))
        .body("[0].id", org.hamcrest.Matchers.equalTo(accountId))
        .body("[0].name", org.hamcrest.Matchers.equalTo("GitHub Actions deploy"))
        .body("[0].accessProfile", org.hamcrest.Matchers.equalTo("stack-lifecycle"))
        .body("[0].token", org.hamcrest.Matchers.nullValue())
        .body("[0].createdByName", org.hamcrest.Matchers.equalTo("Alice Example"));

    // Revoke: 204, the token dies, and repeated revocation is idempotent.
    given()
        .cookie(session.getName(), session.getValue())
        .when()
        .delete(SA_PATH + "/" + accountId)
        .then()
        .statusCode(204);
    given()
        .header("Authorization", "token " + token)
        .when()
        .get("/pulumi/api/user")
        .then()
        .statusCode(401);
    given()
        .cookie(session.getName(), session.getValue())
        .when()
        .delete(SA_PATH + "/" + accountId)
        .then()
        .statusCode(204);

    given()
        .cookie(session.getName(), session.getValue())
        .when()
        .get("/api/service-accounts?status=inactive")
        .then()
        .statusCode(200)
        .body("[0].id", org.hamcrest.Matchers.equalTo(accountId))
        .body("[0].tokenRevokedAt", org.hamcrest.Matchers.notNullValue())
        .body("[0].accountDeactivatedAt", org.hamcrest.Matchers.notNullValue())
        .body("[0].revokedByName", org.hamcrest.Matchers.equalTo("Alice Example"));
  }

  @Test
  void ownerMintsAPreviewTokenKeptOffProduction() {
    db.seedStack(ORG, "app", "dev");
    db.seedStack(ORG, "app", "prod");
    db.seedStack(ORG, "api", "prod-eu");
    Cookie session = establishSession(OrgMember.Role.owner);
    Map<String, Object> scope =
        Map.of("stackScope", "except", "stackPatterns", List.of("prod, prod-*"));

    given()
        .cookie(session.getName(), session.getValue())
        .contentType("application/json")
        .body(scope)
        .post(SA_PATH + "/reach")
        .then()
        .statusCode(200)
        .body("reached", org.hamcrest.Matchers.is(1))
        .body("total", org.hamcrest.Matchers.is(3))
        .body("excluded", org.hamcrest.Matchers.contains("api/prod-eu", "app/prod"));

    Map<String, Object> body = new java.util.HashMap<>(scope);
    body.putAll(Map.of("name", "PR previews", "expiresInDays", 30, "accessProfile", "preview"));
    Response created =
        given()
            .cookie(session.getName(), session.getValue())
            .contentType("application/json")
            .body(body)
            .post(SA_PATH);
    created
        .then()
        .statusCode(200)
        .body("accessProfile", org.hamcrest.Matchers.equalTo("preview"))
        .body("stackScope", org.hamcrest.Matchers.equalTo("except"))
        .body("stackPatterns", org.hamcrest.Matchers.contains("prod", "prod-*"));
    String token = created.path("token");

    given()
        .cookie(session.getName(), session.getValue())
        .get(SA_PATH)
        .then()
        .statusCode(200)
        .body("[0].stackScope", org.hamcrest.Matchers.equalTo("except"))
        .body("[0].stackPatterns", org.hamcrest.Matchers.contains("prod", "prod-*"));
    given()
        .header("Authorization", "token " + token)
        .get("/pulumi/api/user/stacks")
        .then()
        .statusCode(200)
        .body("stacks.stackName", org.hamcrest.Matchers.contains("dev"));
  }

  @Test
  void aScopeNeedsValidPatterns() {
    Cookie session = establishSession(OrgMember.Role.owner);
    for (Map<String, Object> scope :
        List.<Map<String, Object>>of(
            Map.of("stackScope", "only", "stackPatterns", List.of()),
            Map.of("stackScope", "except", "stackPatterns", List.of("a/b/c")),
            Map.of("stackScope", "except", "stackPatterns", List.of("/prod")),
            Map.of("stackScope", "only", "stackPatterns", List.of("prod%")),
            Map.of("stackScope", "all", "stackPatterns", List.of("prod")))) {
      given()
          .cookie(session.getName(), session.getValue())
          .contentType("application/json")
          .body(scope)
          .post(SA_PATH + "/reach")
          .then()
          .statusCode(400);
    }
  }

  @Test
  void nonOwnerCannotManageServiceAccounts() {
    Cookie session = establishSession(OrgMember.Role.member);

    given()
        .cookie(session.getName(), session.getValue())
        .contentType("application/json")
        .body(Map.of("name", "sneaky", "expiresInDays", 90))
        .when()
        .post(SA_PATH)
        .then()
        .statusCode(403);

    given()
        .cookie(session.getName(), session.getValue())
        .when()
        .get(SA_PATH)
        .then()
        .statusCode(403);

    given()
        .cookie(session.getName(), session.getValue())
        .when()
        .get("/api/service-accounts")
        .then()
        .statusCode(403);
  }

  @Test
  void organizationOwnerCannotUseSiteAdministrationActions() {
    Cookie session = establishSession(OrgMember.Role.owner);

    for (String path :
        List.of(
            "/api/admin/providers", "/api/admin/orgs", "/api/admin/users", "/api/admin/locks")) {
      given().cookie(session.getName(), session.getValue()).when().get(path).then().statusCode(403);
    }
  }

  @Test
  void mintRequiresOneOfTheSupportedExpiries() {
    Cookie session = establishSession(OrgMember.Role.owner);

    given()
        .cookie(session.getName(), session.getValue())
        .contentType("application/json")
        .body(Map.of("name", "unsupported", "expiresInDays", 7))
        .when()
        .post(SA_PATH)
        .then()
        .statusCode(400);

    given()
        .cookie(session.getName(), session.getValue())
        .contentType("application/json")
        .body(Map.of("name", "missing expiry"))
        .when()
        .post(SA_PATH)
        .then()
        .statusCode(400);
  }

  @Test
  void omittedProfileDefaultsToDeployAndDuplicateActiveNamesAreAllowed() {
    Cookie session = establishSession(OrgMember.Role.owner);
    Map<String, Object> request = Map.of("name", "rotation-name", "expiresInDays", 30);

    for (int i = 0; i < 2; i++) {
      given()
          .cookie(session.getName(), session.getValue())
          .contentType("application/json")
          .body(request)
          .when()
          .post(SA_PATH)
          .then()
          .statusCode(200)
          .body("accessProfile", org.hamcrest.Matchers.equalTo("deploy"));
    }

    given()
        .cookie(session.getName(), session.getValue())
        .when()
        .get(SA_PATH)
        .then()
        .statusCode(200)
        .body("size()", org.hamcrest.Matchers.is(2))
        .body(
            "name",
            org.hamcrest.Matchers.everyItem(org.hamcrest.Matchers.equalTo("rotation-name")));
  }

  @Test
  void anonymousIsChallengedNotServed() {
    given()
        .contentType("application/json")
        .body(Map.of("name", "nope", "expiresInDays", 90))
        .when()
        .post(SA_PATH)
        .then()
        .statusCode(401);
  }

  @Test
  void deactivatedHumanSessionCannotManageAccounts() {
    Cookie session = establishSession(OrgMember.Role.owner);
    requiringNew()
        .run(
            () ->
                User.update(
                    "deactivatedAt = ?1 where iss = ?2 and sub = ?3",
                    Instant.now(),
                    OidcConsoleSessionFixture.FIXTURE_ISS,
                    OidcConsoleSessionFixture.FIXTURE_SUB));

    given()
        .cookie(session.getName(), session.getValue())
        .when()
        .get("/api/service-accounts")
        .then()
        .statusCode(401);
    given()
        .cookie(session.getName(), session.getValue())
        .when()
        .get("/api/user")
        .then()
        .statusCode(401);
    given()
        .cookie(session.getName(), session.getValue())
        .when()
        .get("/api/admin/users")
        .then()
        .statusCode(401);
  }

  private Cookie establishSession(OrgMember.Role role) {
    Cookie session = loginAs(ORG, role);
    requiringNew()
        .run(
            () ->
                User.update(
                    "displayName = ?1 where iss = ?2 and sub = ?3",
                    "Alice Example",
                    OidcConsoleSessionFixture.FIXTURE_ISS,
                    OidcConsoleSessionFixture.FIXTURE_SUB));
    return session;
  }
}
