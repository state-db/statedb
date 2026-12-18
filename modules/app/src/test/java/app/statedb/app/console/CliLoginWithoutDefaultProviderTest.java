package app.statedb.app.console;

import static app.statedb.app.console.LocalGlassTestSupport.COOKIE;
import static app.statedb.app.console.LocalGlassTestSupport.PASSWORD;
import static app.statedb.app.console.LocalGlassTestSupport.login;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertNull;

import app.statedb.app.DatabaseTest;
import app.statedb.app.NoDefaultProviderProfile;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.quarkus.test.oidc.server.OidcWiremockTestResource;
import org.junit.jupiter.api.Test;

/**
 * With several providers and no {@code statedb.oidc.default-provider}, the server cannot pick an
 * IdP, so an anonymous {@code pulumi login} navigation goes to the console sign-in screen. Choosing
 * a provider completes SSO and preserves the CLI request through to approval.
 */
@QuarkusTest
@QuarkusTestResource(OidcWiremockTestResource.class)
@TestProfile(NoDefaultProviderProfile.class)
class CliLoginWithoutDefaultProviderTest extends DatabaseTest {

  @Test
  void disabledBreakGlassHidesFormAndRejectsLoginOverHttp() {
    given()
        .when()
        .get("/api/auth/providers")
        .then()
        .statusCode(200)
        .body("providers", empty())
        .body("breakGlass", is(false));

    String cookie = login(PASSWORD).statusCode(401).extract().cookie(COOKIE);
    assertNull(cookie);
  }

  @Test
  void directLoginRequiresADefaultProvider() {
    given().redirects().follow(false).when().get("/api/auth/login").then().statusCode(503);
  }

  @Test
  void choosingProviderWithoutDefaultReturnsToCliApproval() {
    CliLoginFlowTest.assertProviderChoiceReturnsToCliApproval();
  }
}
