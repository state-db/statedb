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
import app.statedb.consoleapi.auth.LocalGlass;
import app.statedb.consoleapi.provider.BootstrapOidcProviderName;
import app.statedb.persistence.bootstrap.BootstrapProvisioner;
import app.statedb.persistence.identity.OidcProvider;
import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * End-to-end HTTP contracts for non-default {@link LocalGlass} and {@link
 * BootstrapOidcProviderName} configurations without booting extra Quarkus test profiles.
 */
@QuarkusTest
class LocalGlassConfigHttpTest extends DatabaseTest {

  /** As produced by the bootstrap Lambda in {@code deploy/aws/cloudformation.yaml}. */
  private static final String PBKDF2_HASH =
      "$pbkdf2-sha256$600000$c3RhdGVkYi1maXh0dXJlMA==$p/OYbkEBUe4q5qlL9mh8CCCbJJ95ZRGFIiAJlE7qQFo=";

  @Inject BootstrapProvisioner provisioner;

  @Test
  void disabledBreakGlassHidesFormAndRejectsLoginOverHttp() {
    QuarkusMock.installMockForType(
        LocalGlass.forConfig(provisioner, Optional.empty(), false), LocalGlass.class);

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
  void pbkdf2HashMintsAdminSessionOverHttp() {
    QuarkusMock.installMockForType(
        LocalGlass.forConfig(provisioner, Optional.of(PBKDF2_HASH), false), LocalGlass.class);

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
    QuarkusMock.installMockForType(
        BootstrapOidcProviderName.of(Optional.of("env-provider")), BootstrapOidcProviderName.class);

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
