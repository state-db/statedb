package app.statedb.app.console;

import static app.statedb.app.console.LocalGlassTestSupport.COOKIE;
import static app.statedb.app.console.LocalGlassTestSupport.PASSWORD;
import static app.statedb.app.console.LocalGlassTestSupport.login;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertEquals;

import app.statedb.app.DatabaseTest;
import io.quarkus.test.junit.QuarkusTest;
import io.restassured.http.Cookie;
import io.restassured.response.Response;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** HTTP contract and destructive guards for site-admin organization lifecycle operations. */
@QuarkusTest
class AdminOrganizationsResourceTest extends DatabaseTest {
  private static final List<String> TEST_ORGS = List.of("empty-admin-org", "populated-admin-org");

  @Test
  void createsAndDeletesOnlyEmptyOrganizations() {
    String cookie = login(PASSWORD).statusCode(200).extract().cookie(COOKIE);
    String emptyId = createOrg(cookie, TEST_ORGS.get(0));
    String populatedId = createOrg(cookie, TEST_ORGS.get(1));
    db.seedStack(TEST_ORGS.get(1), "project", "stack");

    given()
        .cookie(COOKIE, cookie)
        .when()
        .delete("/api/admin/orgs/" + populatedId)
        .then()
        .statusCode(409);
    given()
        .cookie(COOKIE, cookie)
        .when()
        .delete("/api/admin/orgs/" + emptyId)
        .then()
        .statusCode(200);
  }

  @Test
  void aSiteAdminWhoIsNotAMemberSeesAnEmptyDirectoryThatSaysMembershipIsNeeded() {
    String cookie = login(PASSWORD).statusCode(200).extract().cookie(COOKIE);
    createOrg(cookie, "no-member-admin-org");

    given()
        .cookie(COOKIE, cookie)
        .when()
        .get("/api/workspaces/directory?org=no-member-admin-org")
        .then()
        .statusCode(200)
        .body("membershipRequired", is(true))
        .body("projects.size()", is(0));
    given()
        .cookie(COOKIE, cookie)
        .when()
        .get("/api/workspaces/directory?org=no-such-admin-org")
        .then()
        .statusCode(404);
  }

  @Test
  void aNonAdminNonMemberGetsTheSame404ForAnExistingAndAMissingOrganization() {
    String admin = login(PASSWORD).statusCode(200).extract().cookie(COOKIE);
    createOrg(admin, "no-member-user-org");
    OidcConsoleSessionFixture.seedProvider();
    Cookie session = OidcConsoleSessionFixture.login();

    Response existing =
        given().cookie(session).when().get("/api/workspaces/directory?org=no-member-user-org");
    Response missing =
        given().cookie(session).when().get("/api/workspaces/directory?org=no-such-user-org");
    existing.then().statusCode(404);
    assertEquals(existing.statusCode(), missing.statusCode());
    assertEquals(existing.asString(), missing.asString());
  }

  @Test
  void rejectsReservedAndInvalidNames() {
    String cookie = login(PASSWORD).statusCode(200).extract().cookie(COOKIE);
    for (String name : List.of("console", "contains spaces")) {
      given()
          .cookie(COOKIE, cookie)
          .contentType("application/json")
          .body(Map.of("name", name, "displayName", "Rejected"))
          .when()
          .post("/api/admin/orgs")
          .then()
          .statusCode(400);
    }
  }

  private static String createOrg(String cookie, String name) {
    return given()
        .cookie(COOKIE, cookie)
        .contentType("application/json")
        .body(Map.of("name", name, "displayName", name))
        .when()
        .post("/api/admin/orgs")
        .then()
        .statusCode(200)
        .body("members", is(0))
        .body("stacks", is(0))
        .extract()
        .path("id");
  }
}
