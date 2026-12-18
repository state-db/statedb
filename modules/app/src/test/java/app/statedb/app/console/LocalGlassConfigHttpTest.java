package app.statedb.app.console;

import static app.statedb.app.console.LocalGlassTestSupport.COOKIE;
import static app.statedb.app.console.LocalGlassTestSupport.PASSWORD;
import static app.statedb.app.console.LocalGlassTestSupport.login;
import static io.quarkus.narayana.jta.QuarkusTransaction.requiringNew;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import app.statedb.app.DatabaseTest;
import app.statedb.app.ManagedInstallerProfile;
import app.statedb.persistence.identity.OidcProvider;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

@QuarkusTest
@TestProfile(ManagedInstallerProfile.class)
class LocalGlassConfigHttpTest extends DatabaseTest {

  @Test
  void pbkdf2RejectsWrongPasswordWithoutSession() {
    assertNull(login("glass-recovery-pX").statusCode(401).extract().cookie(COOKIE));
  }

  @Test
  void pbkdf2HashMintsAdminSessionOverHttp() {
    String cookie = login(PASSWORD).statusCode(200).extract().cookie(COOKIE);
    given()
        .cookie(COOKIE, cookie)
        .when()
        .get("/api/user")
        .then()
        .statusCode(200)
        .body("siteAdmin", is(true))
        .body("organizations", empty());
  }

  @Test
  void envManagedOidcProviderNameCannotBeCreatedRenamedOrDeletedOverHttp() {
    String cookie = login(PASSWORD).statusCode(200).extract().cookie(COOKIE);
    UUID runtimeId =
        requiringNew()
            .call(
                () -> {
                  OidcProvider p = new OidcProvider();
                  p.name = "runtime-provider";
                  p.issuerUrl = "https://runtime-provider.invalid";
                  p.clientId = "runtime-client";
                  p.clientSecret = "runtime-secret";
                  p.scopes = List.of("openid");
                  p.enabled = false;
                  p.persist();
                  return p.id;
                });

    given()
        .cookie(COOKIE, cookie)
        .contentType("application/json")
        .body(
            Map.of(
                "name",
                "env-provider",
                "issuerUrl",
                "https://reserved-provider.invalid",
                "clientId",
                "reserved-client",
                "clientSecret",
                "reserved-secret",
                "enabled",
                false))
        .when()
        .post("/api/admin/providers")
        .then()
        .statusCode(403);
    assertEquals(0L, OidcProvider.count("name", "env-provider"));

    given()
        .cookie(COOKIE, cookie)
        .contentType("application/json")
        .body(Map.of("name", "env-provider"))
        .when()
        .patch("/api/admin/providers/" + runtimeId)
        .then()
        .statusCode(403);
    assertEquals(
        "runtime-provider",
        requiringNew().call(() -> OidcProvider.<OidcProvider>findById(runtimeId).name));

    UUID envId =
        requiringNew()
            .call(
                () -> {
                  OidcProvider p = new OidcProvider();
                  p.name = "env-provider";
                  p.issuerUrl = "https://env-provider.invalid";
                  p.clientId = "env-client";
                  p.clientSecret = "env-secret";
                  p.scopes = List.of("openid");
                  p.enabled = false;
                  p.persist();
                  return p.id;
                });

    given()
        .cookie(COOKIE, cookie)
        .contentType("application/json")
        .body(Map.of("clientId", "rotated-env-client"))
        .when()
        .patch("/api/admin/providers/" + envId)
        .then()
        .statusCode(403);

    given()
        .cookie(COOKIE, cookie)
        .when()
        .delete("/api/admin/providers/" + envId)
        .then()
        .statusCode(403);
    assertEquals(1L, OidcProvider.count("name", "env-provider"));
  }
}
