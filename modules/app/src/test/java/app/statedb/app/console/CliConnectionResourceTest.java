package app.statedb.app.console;

import static app.statedb.app.console.LocalGlassTestSupport.COOKIE;
import static app.statedb.app.console.LocalGlassTestSupport.PASSWORD;
import static app.statedb.app.console.LocalGlassTestSupport.login;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.is;

import app.statedb.app.DatabaseTest;
import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.Test;

@QuarkusTest
class CliConnectionResourceTest extends DatabaseTest {

  @Test
  void returnsConfiguredPublicBaseUrlToSignedInUsers() {
    String cookie = login(PASSWORD).statusCode(200).extract().cookie(COOKIE);

    given()
        .cookie(COOKIE, cookie)
        .when()
        .get("/api/cli-connection")
        .then()
        .statusCode(200)
        .body("publicBaseUrl", is("http://statedb.test/"));
  }

  @Test
  void requiresConsoleSession() {
    given().redirects().follow(false).when().get("/api/cli-connection").then().statusCode(401);
  }
}
