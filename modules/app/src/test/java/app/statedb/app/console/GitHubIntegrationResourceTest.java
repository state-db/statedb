package app.statedb.app.console;

import static app.statedb.app.console.LocalGlassTestSupport.COOKIE;
import static app.statedb.app.console.LocalGlassTestSupport.PASSWORD;
import static app.statedb.app.console.LocalGlassTestSupport.login;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertEquals;

import app.statedb.app.DatabaseTest;
import app.statedb.persistence.vcs.VcsAuthFlow;
import app.statedb.persistence.vcs.VcsPublicUrl;
import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import java.util.Optional;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Without a public URL, GitHub setup is disabled over HTTP and writes no auth-flow rows. */
@QuarkusTest
class GitHubIntegrationResourceTest extends DatabaseTest {

  @BeforeAll
  static void disablePublicUrl() {
    QuarkusMock.installMockForType(
        VcsPublicUrl.forConfigured(Optional.empty()), VcsPublicUrl.class);
  }

  @Test
  void setupIsDisabledOverHttpWhenPublicUrlIsUnset() {
    String cookie = login(PASSWORD).statusCode(200).extract().cookie(COOKIE);

    given()
        .cookie(COOKIE, cookie)
        .when()
        .get("/api/admin/vcs/github")
        .then()
        .statusCode(200)
        .body("setupEnabled", is(false));

    given()
        .cookie(COOKIE, cookie)
        .contentType("application/json")
        .body("{}")
        .when()
        .post("/api/admin/vcs/github/manifest")
        .then()
        .statusCode(404);

    assertEquals(0L, VcsAuthFlow.count());
  }
}
